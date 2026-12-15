package com.peoplehub.app

import android.content.Context
import android.net.Uri
import com.google.firebase.auth.FirebaseAuth
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Private media uploads use a short-lived signed Storage URL.
 * Firebase ID tokens are sent only to the profile gateway; service-role
 * credentials are never embedded in the Android client.
 */
object VideoRepository {
    private const val MAX_BYTES = 262144000L

    fun list(): List<JSONObject> {
        val response = ProfileRepository.gateway("video_list")
        val videos = response.optJSONArray("videos") ?: return emptyList()
        return (0 until videos.length()).mapNotNull { videos.optJSONObject(it) }
    }

    fun upload(context: Context, uri: Uri, title: String, visibility: String = "public"): JSONObject {
        val mime = context.contentResolver.getType(uri)?.lowercase()
            ?: throw IllegalStateException("Could not determine the video file type.")
        if (mime != "video/mp4" && mime != "video/webm") {
            throw IllegalStateException("Choose an MP4 or WebM video.")
        }
        val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            ?: -1L
        if (size < 1 || size > MAX_BYTES) {
            throw IllegalStateException("Video must be larger than 0 bytes and no bigger than 250 MiB.")
        }
        val safeTitle = title.trim().take(120)
        if (safeTitle.isBlank()) throw IllegalStateException("Enter a video title.")

        val prepared = ProfileRepository.gateway("video_upload_prepare", JSONObject()
            .put("title", safeTitle).put("description", "").put("mime_type", mime)
            .put("size_bytes", size).put("visibility", visibility))
        val upload = prepared.optJSONObject("upload")
            ?: throw IllegalStateException("PeopleHub could not prepare the upload.")
        val storagePath = upload.optString("path")
        val signedUrl = upload.optString("signed_url")
        if (storagePath.isBlank() || signedUrl.isBlank()) {
            throw IllegalStateException("PeopleHub returned an incomplete upload URL.")
        }

        val connection = (URL(signedUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = 20000
            readTimeout = 120000
            doOutput = true
            setRequestProperty("Content-Type", mime)
            setRequestProperty("Content-Length", size.toString())
            setRequestProperty("x-upsert", "false")
        }
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                connection.outputStream.use { output -> input.copyTo(output, 64 * 1024) }
            } ?: throw IllegalStateException("Could not read the selected video.")
            val status = connection.responseCode
            if (status !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Video upload failed (HTTP $status). " + detail.take(240))
            }
        } finally {
            connection.disconnect()
        }

        return ProfileRepository.gateway("video_publish", JSONObject()
            .put("storage_path", storagePath).put("title", safeTitle)
            .put("description", "").put("mime_type", mime)
            .put("size_bytes", size).put("visibility", visibility))
    }
}
