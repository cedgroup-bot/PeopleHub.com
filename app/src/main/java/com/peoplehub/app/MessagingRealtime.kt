package com.peoplehub.app

import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.realtime
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.postgrest.query.filter.FilterOperator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Requests a short-lived, least-privilege Supabase JWT using the Firebase session. */
internal object RealtimeTokenRepository {
    private var cachedToken: String? = null
    private var cachedExpirySeconds: Long = 0L
    private var cachedFirebaseUid: String? = null

    @Synchronized
    fun fetch(): String {
        val user = FirebaseAuth.getInstance().currentUser
            ?: run {
                cachedToken = null
                cachedExpirySeconds = 0L
                cachedFirebaseUid = null
                throw IllegalStateException("Sign in to connect Messenger.")
            }
        // Never reuse a Realtime JWT across Firebase accounts in the same process.
        if (cachedFirebaseUid != user.uid) {
            cachedToken = null
            cachedExpirySeconds = 0L
            cachedFirebaseUid = null
        }
        if (!user.isEmailVerified) throw IllegalStateException("Verify your email to connect Messenger.")
        val now = System.currentTimeMillis() / 1000L
        cachedToken?.takeIf { cachedFirebaseUid == user.uid && cachedExpirySeconds > now + 5 * 60 }?.let { return it }
        val firebaseToken = Tasks.await(user.getIdToken(true)).token
            ?: throw IllegalStateException("Firebase did not provide an ID token.")

        val endpoint = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/firebase-realtime-token"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $firebaseToken")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                throw IllegalStateException(detail.ifBlank { "Realtime authorization failed ($status)." })
            }
            val response = JSONObject(body)
            val token = response.optString("access_token").takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Realtime authorization returned no access token.")
            val expiry = response.optLong("expires_at", 0L)
            if (expiry <= now) throw IllegalStateException("Realtime authorization returned an expired token.")
            cachedToken = token
            cachedExpirySeconds = expiry
            cachedFirebaseUid = user.uid
            return token
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * Subscribes to message inserts for one conversation using a short-lived JWT
 * whose sub is the linked Supabase profile UUID. Database RLS remains the
 * authorization boundary; the filter only reduces delivered events.
 */
object MessagingRealtime {
    fun subscribe(
        conversationId: String,
        scope: CoroutineScope,
        onError: (String) -> Unit = {},
        onMessage: (JSONObject) -> Unit,
    ): Job {
        require(conversationId.matches(Regex("^[0-9a-fA-F-]{36}$"))) { "A valid conversation ID is required." }
        return scope.launch {
            val client = SupabaseClientProvider.client
            var collector: Job? = null
            var refreshJob: Job? = null
            var channel: io.github.jan.supabase.realtime.RealtimeChannel? = null
            try {
                val initialToken = withContext(Dispatchers.IO) { RealtimeTokenRepository.fetch() }
                client.realtime.setAuth(initialToken)

                val activeChannel = client.realtime.channel("facehub-messages-$conversationId") {}
                channel = activeChannel
                val messageChanges = activeChannel.postgresChangeFlow<PostgresAction.Insert>(schema = "public") {
                    table = "messages"
                    filter("conversation_id", FilterOperator.EQ, conversationId)
                }
                collector = launch {
                    messageChanges.collect { event ->
                        val message = runCatching { JSONObject(event.record.toString()) }.getOrNull() ?: return@collect
                        withContext(Dispatchers.Main) { onMessage(message) }
                    }
                }

                activeChannel.subscribe(blockUntilSubscribed = true)
                refreshJob = launch {
                    while (isActive) {
                        delay(5 * 60 * 1000L)
                        val renewed = withContext(Dispatchers.IO) { RealtimeTokenRepository.fetch() }
                        client.realtime.setAuth(renewed)
                    }
                }
                awaitCancellation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) { onError(error.message ?: "Messenger Realtime connection failed.") }
            } finally {
                refreshJob?.cancelAndJoin()
                collector?.cancelAndJoin()
                channel?.let { runCatching { client.realtime.removeChannel(it) } }
            }
        }
    }
}
