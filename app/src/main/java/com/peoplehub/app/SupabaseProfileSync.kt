package com.peoplehub.app

import android.util.Base64
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Creates or refreshes the signed-in user's PeopleHub profile through the
 * Supabase RPC. Firebase remains the identity provider; no service-role key
 * or Firebase service-account credential is shipped in the APK.
 *
 * Call from a background thread. A newly-created Firebase user's custom role
 * claim is assigned asynchronously by the Firebase Auth onCreate trigger.
 */
object SupabaseProfileSync {
    private const val TAG = "PeopleHubProfileSync"
    private const val MAX_CLAIM_ATTEMPTS = 8
    private const val RETRY_DELAY_MS = 1500L
    private const val CONNECT_TIMEOUT_MS = 10000
    private const val READ_TIMEOUT_MS = 15000

    fun syncCurrentUser() {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        var idToken: String? = null
        var hasAuthenticatedRole = false

        for (attempt in 0 until MAX_CLAIM_ATTEMPTS) {
            val tokenResult = Tasks.await(user.getIdToken(true))
            val token = tokenResult.token
                ?: throw IllegalStateException("Firebase did not return an ID token.")
            val payload = decodeJwtPayload(token)
            if (payload.optString("role") == "authenticated") {
                idToken = token
                hasAuthenticatedRole = true
                break
            }
            if (attempt < MAX_CLAIM_ATTEMPTS - 1) Thread.sleep(RETRY_DELAY_MS)
        }

        if (!hasAuthenticatedRole || idToken.isNullOrBlank()) {
            throw IllegalStateException(
                "Firebase authenticated role is not available yet. Profile sync can be retried after the account-claim trigger is deployed."
            )
        }

        val displayName = user.displayName?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: user.email?.substringBefore("@")
            ?: "PeopleHub member"

        val body = JSONObject().put("p_display_name", displayName).toString()
        val connection = (URL(
            BuildConfig.SUPABASE_URL.trimEnd('/') + "/rest/v1/rpc/ensure_my_profile"
        ).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $idToken")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }

        try {
            connection.outputStream.use { output ->
                output.write(body.toByteArray(Charsets.UTF_8))
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            }.orEmpty()
            if (status !in 200..299) {
                Log.w(TAG, "Supabase profile sync failed with HTTP $status: $response")
                throw IllegalStateException("Supabase profile sync failed (HTTP $status).")
            }
            Log.i(TAG, "Supabase profile sync completed for Firebase UID " + user.uid + ".")
        } finally {
            connection.disconnect()
        }
    }

    private fun decodeJwtPayload(token: String): JSONObject {
        val parts = token.split(".")
        if (parts.size != 3) throw IllegalStateException("Firebase returned an invalid ID token.")
        val decoded = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return JSONObject(String(decoded, Charsets.UTF_8))
    }
}
