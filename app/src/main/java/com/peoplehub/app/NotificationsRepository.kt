package com.peoplehub.app

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Loads and marks notifications for the signed-in Firebase identity.
 * All public methods are synchronous; call them off the Android main thread.
 */
object NotificationsRepository {
    private val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }

    private val repository: NotificationsRepositoryCore by lazy {
        NotificationsRepositoryCore(
            profileIdProvider = {
                ProfileRepository.ensureCurrentProfile().getString("id")
            },
            accessTokenProvider = { currentToken() },
            httpExecutor = { method, path, token, body ->
                executeRequest(method, path, token, body)
            }
        )
    }

    fun loadLatest(limit: Int = 100): JSONArray = repository.loadLatest(limit)

    fun markRead(notificationId: String) = repository.markRead(notificationId)

    fun markAllRead() = repository.markAllRead()

    private fun currentToken(): String {
        val user = auth.currentUser
            ?: throw IllegalStateException("Sign in to view notifications.")
        if (!user.isEmailVerified) {
            throw IllegalStateException("Verify your email to view notifications.")
        }
        return Tasks.await(user.getIdToken(false)).token
            ?: throw IllegalStateException("Firebase did not provide an ID token.")
    }

    private fun executeRequest(
        method: String,
        path: String,
        firebaseIdToken: String,
        body: JSONObject?
    ): String {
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
                connection.outputStream.use {
                    it.write(body.toString().toByteArray(Charsets.UTF_8))
                }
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

/**
 * Testable repository core. Firebase/profile lookup and HTTP are injected so
 * unit tests can verify the exact authenticated REST requests without network
 * access or a Firebase emulator.
 */
internal class NotificationsRepositoryCore(
    private val profileIdProvider: () -> String,
    private val accessTokenProvider: () -> String,
    private val httpExecutor: (String, String, String, JSONObject?) -> String
) {
    fun loadLatest(limit: Int = 100): JSONArray {
        require(limit in 1..100) { "Notification limit must be between 1 and 100." }
        val profileId = currentProfileId()
        val query = "notifications?select=id,user_id,actor_id,notification_type,entity_type,entity_id,title,body,metadata,created_at,read_at" +
            "&user_id=eq.$profileId&order=created_at.desc&limit=$limit"
        return JSONArray(httpExecutor("GET", query, accessTokenProvider(), null))
    }

    fun markRead(notificationId: String) {
        NotificationInputValidator.requireValidNotificationId(notificationId)
        val profileId = currentProfileId()
        val payload = JSONObject().put("read_at", java.time.Instant.now().toString())
        val path = "notifications?id=eq.$notificationId&user_id=eq.$profileId"
        httpExecutor("PATCH", path, accessTokenProvider(), payload)
    }

    fun markAllRead() {
        val profileId = currentProfileId()
        val payload = JSONObject().put("read_at", java.time.Instant.now().toString())
        val path = "notifications?user_id=eq.$profileId&read_at=is.null"
        httpExecutor("PATCH", path, accessTokenProvider(), payload)
    }

    private fun currentProfileId(): String {
        val id = profileIdProvider()
        require(id.isNotBlank()) { "A PeopleHub profile ID is required." }
        return id
    }
}
