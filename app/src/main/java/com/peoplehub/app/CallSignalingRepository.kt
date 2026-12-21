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

/** Authenticated HTTP facade for creating calls and persisting signaling messages. */
object CallSignalingRepository {
    private fun request(payload: JSONObject, functionName: String = "firebase-call-signaling"): JSONObject {
        val user = FirebaseAuth.getInstance().currentUser
            ?: throw IllegalStateException("Sign in to use calls.")
        if (!user.isEmailVerified) throw IllegalStateException("Verify your email to use calls.")
        val token = Tasks.await(user.getIdToken(false)).token
            ?: throw IllegalStateException("Firebase did not provide an ID token.")
        val endpoint = BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/" + functionName
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val response = runCatching { JSONObject(body) }.getOrElse { JSONObject() }
            if (status !in 200..299) {
                throw IllegalStateException(response.optString("error").ifBlank { "Call request failed ($status)." })
            }
            return response
        } finally {
            connection.disconnect()
        }
    }

    fun create(conversationId: String, callType: String = "audio"): JSONObject {
        require(callType == "audio" || callType == "video") { "Call type must be audio or video." }
        return request(JSONObject().put("action", "call_create")
            .put("conversation_id", conversationId).put("call_type", callType))
            .optJSONObject("call") ?: throw IllegalStateException("Call service returned no call session.")
    }

    fun sendSignal(callId: String, type: String, payload: JSONObject): JSONObject {
        require(type in setOf("offer", "answer", "ice_candidate")) { "Unsupported call signal." }
        return request(JSONObject().put("action", "call_signal").put("call_id", callId)
            .put("signal_type", type).put("payload", payload))
            .optJSONObject("signal") ?: throw IllegalStateException("Call service returned no signal.")
    }

    fun turnCredentials(callId: String): JSONObject {
        return request(JSONObject().put("call_id", callId), "messenger-turn-credentials")
    }

    fun accept(callId: String) = request(JSONObject().put("action", "call_accept").put("call_id", callId))
    fun reject(callId: String) = request(JSONObject().put("action", "call_reject").put("call_id", callId))
    fun end(callId: String) = request(JSONObject().put("action", "call_end").put("call_id", callId))
}

/** Realtime listeners for incoming calls, call-state changes, and SDP/ICE signals. */
object CallSignalingRealtime {
    fun listenSignals(callId: String, scope: CoroutineScope, onSignal: (JSONObject) -> Unit): Job =
        listen("facehub-call-signals-$callId", "call_signals", "call_id", callId, scope, onSignal)

    fun listenCallState(callId: String, scope: CoroutineScope, onChange: (JSONObject) -> Unit): Job =
        listen("facehub-call-state-$callId", "call_sessions", "id", callId, scope, onChange)

    fun listenIncomingCalls(profileId: String, scope: CoroutineScope, onCall: (JSONObject) -> Unit): Job =
        listen("facehub-incoming-calls-$profileId", "call_sessions", "callee_id", profileId, scope, onCall)

    private fun listen(
        topic: String,
        tableName: String,
        filterColumn: String,
        filterValue: String,
        scope: CoroutineScope,
        callback: (JSONObject) -> Unit,
    ): Job {
        require(filterValue.matches(Regex("^[0-9a-fA-F-]{36}$"))) { "A valid call or profile ID is required." }
        return scope.launch {
            val client = SupabaseClientProvider.client
            var collector: Job? = null
            var renewer: Job? = null
            var channel: io.github.jan.supabase.realtime.RealtimeChannel? = null
            try {
                client.realtime.setAuth(withContext(Dispatchers.IO) { RealtimeTokenRepository.fetch() })
                val activeChannel = client.realtime.channel(topic) {}
                channel = activeChannel
                val changes = activeChannel.postgresChangeFlow<PostgresAction>(schema = "public") {
                    table = tableName
                    filter(filterColumn, FilterOperator.EQ, filterValue)
                }
                collector = launch {
                    changes.collect { event ->
                        val record = when (event) {
                            is PostgresAction.Insert -> event.record.toString()
                            is PostgresAction.Update -> event.record.toString()
                            else -> return@collect
                        }
                        val json = runCatching { JSONObject(record) }.getOrNull() ?: return@collect
                        withContext(Dispatchers.Main) { callback(json) }
                    }
                }
                activeChannel.subscribe(blockUntilSubscribed = true)
                renewer = launch {
                    while (isActive) {
                        delay(5 * 60 * 1000L)
                        client.realtime.setAuth(withContext(Dispatchers.IO) { RealtimeTokenRepository.fetch() })
                    }
                }
                awaitCancellation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                renewer?.cancelAndJoin()
                collector?.cancelAndJoin()
                channel?.let { runCatching { client.realtime.removeChannel(it) } }
            }
        }
    }
}
