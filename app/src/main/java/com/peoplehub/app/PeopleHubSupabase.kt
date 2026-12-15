package com.peoplehub.app

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Minimal authenticated Supabase PostgREST client.
 *
 * All methods perform network I/O and MUST be called from a worker thread.
 * Firebase ID tokens are forwarded as bearer tokens; the Supabase project must
 * have Firebase third-party authentication configured and the migration's
 * Firebase UID -> profile UUID mapping applied before data operations succeed.
 */
object PeopleHubSupabase {
    private const val BASE_URL = BuildConfig.SUPABASE_URL
    private const val API_KEY = BuildConfig.SUPABASE_PUBLISHABLE_KEY
    private const val TIMEOUT_MS = 15_000

    private fun firebaseIdToken(): String {
        val user = FirebaseAuth.getInstance().currentUser
            ?: throw IllegalStateException("Please log in before connecting to PeopleHub.")
        return Tasks.await(user.getIdToken(false)).token
            ?: throw IllegalStateException("Firebase did not provide an ID token.")
    }

    private fun request(
        context: Context,
        path: String,
        method: String = "GET",
        query: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
        prefer: String? = null
    ): String {
        val encodedQuery = query.entries.joinToString("&") { (key, value) ->
            "${encode(key)}=${encode(value)}"
        }
        val target = BASE_URL.trimEnd('/') + "/rest/v1/" + path +
            if (encodedQuery.isNotEmpty()) "?$encodedQuery" else ""
        val connection = (URL(target).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("apikey", API_KEY)
            setRequestProperty("Authorization", "Bearer ${firebaseIdToken()}")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
            }
            if (prefer != null) setRequestProperty("Prefer", prefer)
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = try { JSONObject(response).optString("message", response) } catch (_: Exception) { response }
                throw IllegalStateException("Supabase request failed ($code): $detail")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }

    /** Creates or retrieves the mapped UUID profile for the Firebase UID. */
    fun ensureProfile(context: Context): String {
        val response = request(context, "rpc/peoplehub_ensure_firebase_profile", "POST", body = JSONObject())
        return try {
            JSONObject(response).optString("profile_id").takeIf { it.isNotBlank() }
                ?: response.trim().trim('"')
        } catch (_: Exception) {
            response.trim().trim('"')
        }
    }

    /** Reads newest visible posts. RLS controls which rows are returned. */
    fun fetchFeed(context: Context, limit: Int = 30): JSONArray {
        val response = request(
            context,
            "posts",
            query = mapOf(
                "select" to "id,author_id,body,visibility,created_at",
                "deleted_at" to "is.null",
                "order" to "created_at.desc",
                "limit" to limit.coerceIn(1, 100).toString()
            )
        )
        return JSONArray(response)
    }

    /** Creates a text post; RLS verifies the mapped profile is the author. */
    fun createPost(context: Context, body: String, visibility: String = "friends"): JSONArray {
        val text = body.trim()
        require(text.isNotEmpty()) { "Post cannot be empty." }
        require(visibility in setOf("public", "friends")) { "Unsupported post visibility." }
        return JSONArray(
            request(
                context,
                "posts",
                "POST",
                body = JSONObject().put("body", text).put("visibility", visibility),
                prefer = "return=representation"
            )
        )
    }

    /** Adds a like. The table's composite key makes duplicate likes conflict. */
    fun likePost(context: Context, postId: String): JSONArray =
        JSONArray(
            request(
                context,
                "post_reactions",
                "POST",
                body = JSONObject().put("post_id", postId).put("reaction", "like"),
                prefer = "return=representation"
            )
        )

    /** Removes the current user's like; RLS and profile mapping scope ownership. */
    fun unlikePost(context: Context, postId: String) {
        request(
            context,
            "post_reactions",
            "DELETE",
            query = mapOf("post_id" to "eq.$postId", "reaction" to "eq.like")
        )
    }

    /** Adds a comment to a post. */
    fun addComment(context: Context, postId: String, body: String): JSONArray {
        val text = body.trim()
        require(text.isNotEmpty()) { "Comment cannot be empty." }
        return JSONArray(
            request(
                context,
                "post_comments",
                "POST",
                body = JSONObject().put("post_id", postId).put("body", text),
                prefer = "return=representation"
            )
        )
    }

    /** Lists non-deleted comments in chronological order. */
    fun fetchComments(context: Context, postId: String, limit: Int = 100): JSONArray =
        JSONArray(
            request(
                context,
                "post_comments",
                query = mapOf(
                    "select" to "id,post_id,author_id,body,created_at",
                    "post_id" to "eq.$postId",
                    "deleted_at" to "is.null",
                    "order" to "created_at.asc",
                    "limit" to limit.coerceIn(1, 200).toString()
                )
            )
        )

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
