package com.peoplehub.app

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Firebase-authenticated client for the PeopleHub video-gateway Edge Function.
 * Firebase ID tokens are sent per request; privileged Supabase credentials remain server-side.
 */
object VideoRepository {
    private val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }
    private val maxVideoBytes = 50L * 1024L * 1024L
    private val allowedMimeTypes = setOf("video/mp4", "video/webm", "video/quicktime")

    private fun idToken(): String {
        val user = auth.currentUser ?: throw IllegalStateException("Sign in to PeopleHub first.")
        if (!user.isEmailVerified) throw IllegalStateException("Verify your email before uploading videos.")
        return Tasks.await(user.getIdToken(true)).token
            ?: throw IllegalStateException("Firebase could not provide an ID token.")
    }

    private fun gateway(action: String, payload: JSONObject = JSONObject()): JSONObject {
        val token = idToken()
        val body = JSONObject(payload.toString()).put("action", action)
        val endpoint = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/video-gateway"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 30000
            doOutput = true
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val result = runCatching { JSONObject(raw) }.getOrElse {
                throw IllegalStateException("Video service returned an invalid response (HTTP $status).")
            }
            if (status !in 200..299) {
                throw IllegalStateException(result.optString("error").ifBlank { "Video service returned HTTP $status." })
            }
            return result
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Uploads a selected local video URI using the gateway's short-lived signed upload grant,
     * then publishes metadata. The caller should invoke this on an IO/background thread.
     */
    fun upload(contentUri: android.net.Uri, title: String, description: String = "",
               mimeType: String, sizeBytes: Long, durationMs: Long? = null): JSONObject {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty() || cleanTitle.length > 120) {
            throw IllegalArgumentException("Video title must be 1–120 characters.")
        }
        if (description.length > 2000) throw IllegalArgumentException("Description must be 2,000 characters or fewer.")
        if (mimeType !in allowedMimeTypes) throw IllegalArgumentException("Choose an MP4, WebM, or QuickTime video.")
        if (sizeBytes <= 0 || sizeBytes > maxVideoBytes) throw IllegalArgumentException("Video must be smaller than 50 MB.")

        val prepared = gateway("prepare_upload", JSONObject()
            .put("title", cleanTitle)
            .put("description", description.trim())
            .put("mime_type", mimeType)
            .put("size_bytes", sizeBytes)
            .put("duration_ms", durationMs ?: JSONObject.NULL))
        val signedUrl = prepared.optString("signed_upload_url").ifBlank {
            prepared.optString("signed_url").ifBlank { prepared.optString("signedUrl") }
        }
        val uploadToken = prepared.optString("upload_token")
        val storagePath = prepared.optString("storage_path").ifBlank {
            prepared.optString("path")
        }
        if (signedUrl.isBlank() || storagePath.isBlank() || uploadToken.isBlank()) {
            throw IllegalStateException("Video service did not return a signed upload URL and storage path.")
        }

        // Supabase's signed-upload REST endpoint requires the one-time token as
        // the token query parameter. createSignedUploadUrl returns the URL and token separately.
        val uploadBase = resolveStorageUrl(signedUrl)
        val separator = if (uploadBase.contains("?")) "&" else "?"
        val authorizedUploadUrl = uploadBase + separator + "token=" +
            java.net.URLEncoder.encode(uploadToken, Charsets.UTF_8.name())
        val uploadConnection = (URL(authorizedUploadUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = 20000
            readTimeout = 120000
            doOutput = true
            setRequestProperty("Content-Type", mimeType)
        }
        try {
            val resolver = auth.app.applicationContext.contentResolver
            resolver.openInputStream(contentUri)?.use { input ->
                uploadConnection.outputStream.use { output -> copyStream(input, output) }
            } ?: throw IllegalStateException("Could not open the selected video.")
            val status = uploadConnection.responseCode
            if (status !in 200..299) {
                val detail = uploadConnection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Video upload failed (HTTP $status). " + detail.take(240))
            }
        } finally {
            uploadConnection.disconnect()
        }

        return gateway("publish", JSONObject()
            .put("storage_path", storagePath)
            .put("title", cleanTitle)
            .put("description", description.trim())
            .put("mime_type", mimeType)
            .put("size_bytes", sizeBytes)
            .put("duration_seconds", durationMs?.let { (it / 1000L) } ?: JSONObject.NULL))
    }

    fun listVideos(): JSONArray = gateway("list").optJSONArray("videos") ?: JSONArray()

    fun playbackUrl(videoId: String): String {
        require(videoId.isNotBlank()) { "Video ID is required." }
        val result = gateway("playback", JSONObject().put("video_id", videoId))
        return result.optString("playback_url").ifBlank { result.optString("signed_url").ifBlank { result.optString("url") } }
            .takeIf { it.isNotBlank() } ?: throw IllegalStateException("Video service did not return a playback URL.")
    }

    fun deleteVideo(videoId: String): JSONObject {
        require(videoId.isNotBlank()) { "Video ID is required." }
        return gateway("delete", JSONObject().put("video_id", videoId))
    }

    private fun resolveStorageUrl(signedUrl: String): String {
        if (signedUrl.startsWith("https://") || signedUrl.startsWith("http://")) return signedUrl
        return BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1" +
            (if (signedUrl.startsWith("/")) signedUrl else "/$signedUrl")
    }

    private fun copyStream(input: java.io.InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxVideoBytes) throw IllegalArgumentException("Video exceeds the 50 MB upload limit.")
            output.write(buffer, 0, read)
        }
        output.flush()
    }
}
