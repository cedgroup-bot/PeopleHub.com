package com.peoplehub.app

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Minimal Firebase-to-Supabase profile bridge.
 *
 * Requests are authenticated with the signed-in Firebase user's ID token.
 * Never place a Supabase service-role/secret key in the Android app.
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

        val uid = user.uid
        val displayName = user.displayName?.trim().takeUnless { it.isNullOrBlank() }
            ?: user.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
            ?: "PeopleHub member"

        val encodedUid = java.net.URLEncoder.encode(uid, Charsets.UTF_8.name())
        val query = "profiles?select=id,username,display_name,bio,avatar_url,cover_url,firebase_uid&firebase_uid=eq.$encodedUid"
        val existing = request("GET", query, idToken, null)
        val rows = JSONArray(existing)
        if (rows.length() > 0) return rows.getJSONObject(0)

        val payload = JSONObject()
            .put("id", UUID.randomUUID().toString())
            .put("firebase_uid", uid)
            .put("display_name", displayName)
            .put("bio", "")

        val created = JSONArray(request("POST", "profiles?select=id,username,display_name,bio,avatar_url,cover_url,firebase_uid", idToken, payload))
        if (created.length() > 0) return created.getJSONObject(0)

        // A concurrent request may have created the row after our initial lookup.
        val retry = JSONArray(request("GET", query, idToken, null))
        if (retry.length() > 0) return retry.getJSONObject(0)
        throw IllegalStateException("Supabase did not return the PeopleHub profile.")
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
                setRequestProperty("Prefer", "return=representation")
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
                val detail = runCatching { JSONObject(response).optString("message") }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: response.take(240)
                throw IllegalStateException("Supabase profile request failed ($status): $detail")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }
}
