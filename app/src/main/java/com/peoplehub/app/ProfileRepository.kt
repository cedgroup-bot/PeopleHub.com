package com.peoplehub.app

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Firebase-authenticated client for the PeopleHub Supabase Edge Function.
 * The Supabase service-role key is never shipped in the Android application.
 */
object ProfileRepository {
    private val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }

    fun ensureCurrentProfile(): JSONObject = gateway("profile_get").optJSONObject("profile")
        ?: throw IllegalStateException("PeopleHub did not return the signed-in profile.")

    fun gateway(action: String, payload: JSONObject = JSONObject()): JSONObject {
        val user = auth.currentUser
            ?: throw IllegalStateException("You must be logged in to use PeopleHub.")
        if (!user.isEmailVerified) {
            throw IllegalStateException("Verify your email before using PeopleHub social features.")
        }

        val idToken = Tasks.await(user.getIdToken(true)).token
            ?: throw IllegalStateException("Firebase could not provide an ID token.")
        val requestBody = JSONObject(payload.toString()).put("action", action)
        val endpoint = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/firebase-profile"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $idToken")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }

        try {
            connection.outputStream.use {
                it.write(requestBody.toString().toByteArray(Charsets.UTF_8))
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val result = runCatching { JSONObject(response) }.getOrElse {
                throw IllegalStateException("PeopleHub data service returned an invalid response.")
            }
            if (status !in 200..299) {
                val detail = result.optString("error").takeIf { it.isNotBlank() }
                    ?: "PeopleHub data service returned HTTP $status."
                throw IllegalStateException(detail)
            }
            return result
        } finally {
            connection.disconnect()
        }
    }
}
