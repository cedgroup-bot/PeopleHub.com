package com.peoplehub.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Secure photo upload client. The signed upload grant is short-lived and account-scoped. */
object PostMediaRepository {
    private const val MAX_IMAGE_BYTES = 8L * 1024L * 1024L
    private val allowedMimeTypes = setOf("image/jpeg", "image/png", "image/webp")

    fun upload(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)?.lowercase()?.substringBefore(';')
            ?: throw IllegalArgumentException("Could not identify this photo's format.")
        require(mime in allowedMimeTypes) { "Choose a JPEG, PNG, or WebP photo." }
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) size = cursor.getLong(0)
        }
        require(size in 1..MAX_IMAGE_BYTES) { "Each photo must be no larger than 8 MB." }

        val prepared = ProfileRepository.gateway("media_upload_prepare", JSONObject()
            .put("mime_type", mime).put("size_bytes", size))
        val path = prepared.optString("storage_path")
        val signedUrl = prepared.optString("signed_upload_url")
        val token = prepared.optString("upload_token")
        require(path.isNotBlank() && signedUrl.isNotBlank() && token.isNotBlank()) {
            "PeopleHub did not return a secure photo upload grant."
        }
        try {
            val resolvedUrl = if (signedUrl.startsWith("https://") || signedUrl.startsWith("http://")) signedUrl
                else BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1" +
                    (if (signedUrl.startsWith("/")) signedUrl else "/$signedUrl")
            val separator = if (resolvedUrl.contains("?")) "&" else "?"
            val uploadUrl = resolvedUrl + separator + "token=" + URLEncoder.encode(token, "UTF-8")
            val connection = (URL(uploadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                connectTimeout = 20000
                readTimeout = 90000
                doOutput = true
                setRequestProperty("Content-Type", mime)
            }
            try {
                resolver.openInputStream(uri)?.use { input ->
                    connection.outputStream.use { output ->
                        val buffer = ByteArray(48 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= MAX_IMAGE_BYTES) { "Photo exceeds the 8 MB limit." }
                            output.write(buffer, 0, count)
                        }
                        output.flush()
                    }
                } ?: throw IllegalStateException("Could not open the selected photo.")
                val status = connection.responseCode
                if (status !in 200..299) {
                    val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IllegalStateException("Photo upload failed (HTTP $status). " + detail.take(180))
                }
            } finally {
                connection.disconnect()
            }
            return path
        } catch (error: Exception) {
            runCatching {
                ProfileRepository.gateway("media_upload_discard", JSONObject()
                    .put("media_paths", JSONArray().put(path)))
            }
            throw error
        }
    }
}
