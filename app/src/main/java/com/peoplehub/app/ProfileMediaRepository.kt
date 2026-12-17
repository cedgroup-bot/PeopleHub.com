package com.peoplehub.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Profile and cover photo uploads using Firebase-verified, short-lived Supabase grants. */
object ProfileMediaRepository {
    private const val MAX_BYTES = 8L * 1024L * 1024L
    private val allowed = setOf("image/jpeg", "image/png", "image/webp")

    fun upload(context: Context, uri: Uri, kind: String): JSONObject {
        require(kind == "avatar" || kind == "cover") { "Unsupported profile image type." }
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)?.lowercase()?.substringBefore(';')
            ?: throw IllegalArgumentException("Could not identify this photo's format.")
        require(mime in allowed) { "Choose a JPEG, PNG, or WebP photo." }
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) size = cursor.getLong(0)
        }
        // Some document providers (notably cloud-backed pickers) do not report SIZE.
        // Measure those streams before requesting an upload grant instead of rejecting valid photos.
        if (size < 0L) {
            size = resolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(48 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_BYTES) { "Choose a photo no larger than 8 MB." }
                }
                total
            } ?: throw IllegalArgumentException("Could not open the selected photo.")
        }
        require(size in 1..MAX_BYTES) { "Choose a photo no larger than 8 MB." }

        val prepared = ProfileRepository.gateway("profile_media_upload_prepare", JSONObject()
            .put("media_kind", kind).put("mime_type", mime).put("size_bytes", size))
        val path = prepared.optString("storage_path")
        val signedUrl = prepared.optString("signed_upload_url")
        val token = prepared.optString("upload_token")
        require(path.isNotBlank() && signedUrl.isNotBlank() && token.isNotBlank()) {
            "PeopleHub did not return a secure profile photo upload grant."
        }
        try {
            val resolved = if (signedUrl.startsWith("https://") || signedUrl.startsWith("http://")) signedUrl
                else BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1" +
                    (if (signedUrl.startsWith("/")) signedUrl else "/$signedUrl")
            // Supabase signed upload URLs accept PUT; the signed URL already contains the upload token.
            val connection = (URL(resolved).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                connectTimeout = 20000
                readTimeout = 90000
                doOutput = true
                setRequestProperty("Content-Type", mime)
                setRequestProperty("x-upsert", "false")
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
                            require(total <= MAX_BYTES) { "Photo exceeds the 8 MB limit." }
                            output.write(buffer, 0, count)
                        }
                        output.flush()
                    }
                } ?: throw IllegalStateException("Could not open the selected photo.")
                val status = connection.responseCode
                if (status !in 200..299) throw IllegalStateException("Profile photo upload failed (HTTP $status).")
            } finally {
                connection.disconnect()
            }
            return ProfileRepository.gateway("profile_media_update", JSONObject()
                .put("media_kind", kind).put("storage_path", path))
                .optJSONObject("profile")
                ?: throw IllegalStateException("PeopleHub did not return the updated profile.")
        } catch (error: Exception) {
            runCatching {
                ProfileRepository.gateway("profile_media_discard", JSONObject()
                    .put("storage_path", path).put("media_kind", kind))
            }
            throw error
        }
    }
}
