package com.peoplehub.app

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * Minimal Supabase PostgREST transport authenticated with the signed-in Firebase ID token.
 *
 * Call from a background thread. This helper deliberately does not cache ID tokens;
 * FirebaseAuthSession obtains a current token for every request.
 */
object SupabaseRest {
    private const val BASE_URL = BuildConfig.SUPABASE_URL
    private const val API_KEY = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    /**
     * Executes a request against Supabase REST.
     *
     * endpoint examples: "profiles?select=id,display_name" or "posts?select=*"
     * method: GET, POST, PATCH, DELETE
     * body: optional JSON request body
     *
     * Returns the raw response body (typically a JSON array/object).
     * Throws IllegalStateException with HTTP status and response text for non-2xx.
     */
    fun request(
        endpoint: String,
        method: String = "GET",
        body: JSONObject? = null,
        prefer: String? = null
    ): String {
        require(endpoint.isNotBlank()) { "Supabase endpoint cannot be blank." }
        require(!endpoint.startsWith("http", ignoreCase = true)) {
            "Pass a PostgREST endpoint path, not a full URL."
        }
        val normalizedMethod = method.uppercase()
        require(normalizedMethod in setOf("GET", "POST", "PATCH", "DELETE")) {
            "Unsupported Supabase HTTP method: $method"
        }

        val token = FirebaseAuthSession.getFirebaseIdToken(forceRefresh = false)
        val connection = (URL("$BASE_URL/rest/v1/$endpoint").openConnection() as HttpURLConnection).apply {
            requestMethod = normalizedMethod
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("apikey", API_KEY)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                doOutput = true
            }
            if (!prefer.isNullOrBlank()) setRequestProperty("Prefer", prefer)
        }

        try {
            if (body != null) {
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body.toString())
                }
            }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { reader ->
                    reader.readText()
                }
            }.orEmpty()

            if (status !in 200..299) {
                throw IllegalStateException("Supabase request failed (HTTP $status): $response")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }
}
