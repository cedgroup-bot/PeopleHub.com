package com.peoplehub.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object SupabaseAuth {
    private const val PREFS = "peoplehub_secure_session"
    private const val SESSION = "encrypted_session"
    private const val KEY_ALIAS = "peoplehub_session_key"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val TAG_LENGTH = 128

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val existing = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun saveSession(context: Context, json: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(json.toString().toByteArray(StandardCharsets.UTF_8))
        val packed = cipher.iv + encrypted
        preferences(context).edit()
            .putString(SESSION, Base64.encodeToString(packed, Base64.NO_WRAP))
            .apply()
    }

    private fun readSession(context: Context): JSONObject? = try {
        val packed = Base64.decode(preferences(context).getString(SESSION, null), Base64.NO_WRAP)
        if (packed.size <= 12) {
            null
        } else {
            val iv = packed.copyOfRange(0, 12)
            val encrypted = packed.copyOfRange(12, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_LENGTH, iv))
            JSONObject(String(cipher.doFinal(encrypted), StandardCharsets.UTF_8))
        }
    } catch (_: Exception) {
        clearSession(context)
        null
    }

    fun hasSession(context: Context): Boolean =
        !readSession(context)?.optString("access_token").isNullOrBlank()

    fun currentAccessToken(context: Context): String? =
        readSession(context)?.optString("access_token")?.takeIf { it.isNotBlank() }

    fun clearSession(context: Context) {
        preferences(context).edit().remove(SESSION).apply()
    }

    fun signUp(context: Context, email: String, password: String, displayName: String): JSONObject {
        val body = JSONObject()
            .put("email", email)
            .put("password", password)
            .put("data", JSONObject().put("display_name", displayName))
        val response = request("/auth/v1/signup", "POST", body, null)
        if (response.has("access_token")) saveSession(context, response)
        return response
    }

    fun resendSignupConfirmation(email: String): JSONObject {
        val body = JSONObject()
            .put("type", "signup")
            .put("email", email.trim())
        return request("/auth/v1/resend", "POST", body, null)
    }

    fun signIn(context: Context, email: String, password: String): JSONObject {
        val body = JSONObject().put("email", email).put("password", password)
        val response = request("/auth/v1/token?grant_type=password", "POST", body, null)
        if (response.has("access_token")) saveSession(context, response)
        return response
    }

    fun signOut(context: Context) {
        val token = currentAccessToken(context)
        try {
            if (token != null) request("/auth/v1/logout", "POST", JSONObject(), token)
        } catch (_: Exception) {
            // Always clear the local session, even if the revoke request cannot reach Supabase.
        } finally {
            clearSession(context)
        }
    }

    private fun request(path: String, method: String, body: JSONObject, bearer: String?): JSONObject {
        val connection = (URL(BuildConfig.SUPABASE_URL.trimEnd('/') + path).openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            connection.setRequestProperty("Content-Type", "application/json")
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            if (method != "GET") {
                connection.doOutput = true
                connection.outputStream.use {
                    it.write(body.toString().toByteArray(StandardCharsets.UTF_8))
                }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val payload = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = if (payload.isBlank()) JSONObject() else JSONObject(payload)
            if (status !in 200..299) {
                val message = json.optString("msg")
                    .ifBlank { json.optString("message") }
                    .ifBlank { json.optString("error_description") }
                    .ifBlank { json.optString("error") }
                    .ifBlank { "Request failed (HTTP $status)." }
                throw IllegalStateException(message)
            }
            return json
        } finally {
            connection.disconnect()
        }
    }
}
