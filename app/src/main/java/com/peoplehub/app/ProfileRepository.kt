package com.peoplehub.app

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Resolves the signed-in Firebase identity through the server-side verified
 * Edge Function. The Firebase ID token is verified there before any profile
 * lookup or creation; no Supabase service-role key is shipped in the app.
 */
object ProfileRepository {
    private val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }

    fun ensureCurrentProfile(): JSONObject {
        val user = auth.currentUser
            ?: throw IllegalStateException("You must be logged in to load your profile.")
        if (!user.isEmailVerified) {
            throw IllegalStateException("Verify your email before creating your PeopleHub profile.")
        }

        val idToken = Tasks.await(user.getIdToken(true)).token
            ?: throw IllegalStateException("Firebase could not provide an ID token.")

        val endpoint = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/firebase-profile"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $idToken")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }

        try {
            val payload = JSONObject().put("action", "profile_get")
            connection.outputStream.use {
                it.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = runCatching {
                    JSONObject(response).optString("error").ifBlank {
                        JSONObject(response).optString("message")
                    }
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: response.take(240)
                throw IllegalStateException("PeopleHub profile request failed ($status): $detail")
            }
            val profile = JSONObject(response).optJSONObject("profile")
                ?: throw IllegalStateException("PeopleHub did not return a profile.")
            return profile
        } finally {
            connection.disconnect()
        }
    }
}
