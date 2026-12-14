package com.peoplehub.app

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Loads or creates a PeopleHub profile through the Firebase-authenticated Edge Function.
 * The Supabase service-role key is never shipped in the Android application.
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
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $idToken")
            setRequestProperty("Accept", "application/json")
        }

        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = runCatching { JSONObject(response).optString("error") }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: "Profile service returned HTTP $status."
                throw IllegalStateException(detail)
            }
            val profile = JSONObject(response).optJSONObject("profile")
                ?: throw IllegalStateException("Profile service returned an invalid response.")
            return profile
        } finally {
            connection.disconnect()
        }
    }
}
