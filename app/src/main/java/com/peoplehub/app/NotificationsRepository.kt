package com.peoplehub.app

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Loads and marks notifications for the signed-in Firebase identity.
 * Profile UUID resolution uses the existing PeopleHub profile bridge.
 * All methods are synchronous; call them off the Android main thread.
 */
object NotificationsRepository {
    private val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }

    fun loadLatest(limit: Int = 100): JSONArray {
        require(limit in 1..100) { "Notification limit must be between 1 and 100." }
        val profile = ProfileRepository.ensureCurrentProfile()
        val profileId = profile.getString("id")
        val encodedUser = URLEncoder.encode(profileId, Charsets.UTF_8.name())
        val query = "notifications?select=id,user_id,actor_id,notification_type,entity_type,entity_id,title,body,metadata,created_at,read_at&user_id=eq.$encodedUser&order=created_at.desc&limit=$limit"
        return JSONArray(request("GET", query, currentToken(), null))
    }

    fun markRead(notificationId: String) {
        require(notificationId.matches(Regex("^[0-9a-fA-F-]{36}$"))) {
            "A valid notification ID is required."
        }
        val profileId = ProfileRepository.ensureCurrentProfile().getString("id")
        val encodedId = URLEncoder.encode(notificationId, Charsets.UTF_8.name())
        val encodedUser = URLEncoder.encode(profileId, Charsets.UTF_8.name())
        val payload = JSONObject().put("read_at", java.time.Instant.now().toString())
        request("PATCH", "notifications?id=eq.$encodedId&user_id=eq.$encodedUser", currentToken(), payload)
    }

    fun markAllRead() {
        val profileId = ProfileRepository.ensureCurrentProfile().getString("id")
        val encodedUser = URLEncoder.encode(profileId, Charsets.UTF_8.name())
        val payload = JSONObject().put("read_at", java.time.Instant.now().toString())
        request("PATCH", "notifications?user_id=eq.$encodedUser&read_at=is.null", currentToken(), payload)
    }

    private fun currentToken(): String {
        val user = auth.currentUser ?: throw IllegalStateException("Sign in to view notifications.")
        if (!user.isEmailVerified) throw IllegalStateException("Verify your email to view notifications.")
        return Tasks.await(user.getIdToken(false)).token
            ?: throw IllegalStateException("Firebase did not provide an ID token.")
    }

    private fun request(method: String, path: String, firebaseIdToken: String, body: JSONObject?): String {
        val endpoint = BuildConfig.SUPABASE_URL.trimEnd('/') + "/rest/v1/" + path
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $firebaseIdToken")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Prefer", "return=minimal")
            }
        }
        try {
            if (body != null) {
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = runCatching { JSONObject(response).optString("message") }
                    .getOrNull()?.takeIf { it.isNotBlank() } ?: response.take(240)
                throw IllegalStateException("Notifications request failed ($status): $detail")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }
}
