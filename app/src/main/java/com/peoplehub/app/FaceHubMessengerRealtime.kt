package com.peoplehub.app

import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.realtime
import io.github.jan.supabase.postgrest.query.filter.FilterOperator
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

/**
 * Owns one authenticated, conversation-scoped Messenger Postgres Changes channel.
 * Firebase remains the identity provider; tokens are refreshed on app resume.
 */
class FaceHubMessengerRealtime(
    private val conversationId: String,
    private val scope: CoroutineScope,
    private val onMessage: (JSONObject) -> Unit,
    private val onError: (Throwable) -> Unit = {},
) {
    private val auth = FirebaseAuth.getInstance()
    private val client = SupabaseClientProvider.client
    private var channel: io.github.jan.supabase.realtime.RealtimeChannel? = null
    private var collector: Job? = null
    private var started = false
    private var ownerFirebaseUid: String? = null

    init {
        require(conversationId.isNotBlank()) { "A conversation ID is required." }
    }

    suspend fun start() {
        if (started) return
        val user = auth.currentUser ?: error("A signed-in Firebase account is required.")
        ownerFirebaseUid = user.uid
        applyFirebaseToken(user, forceRefresh = false)

        val activeChannel = client.channel("facehub-messages-$conversationId")
        val changes = activeChannel.postgresChangeFlow<PostgresAction.Insert>(schema = "public") {
            table = "messages"
            filter("conversation_id", FilterOperator.EQ, conversationId)
        }

        channel = activeChannel
        collector = scope.launch {
            changes.collect { change ->
                try {
                    onMessage(JSONObject(change.record.toString()))
                } catch (error: Throwable) {
                    onError(error)
                }
            }
        }

        try {
            activeChannel.subscribe(blockUntilSubscribed = true)
            started = true
        } catch (error: Throwable) {
            collector?.cancel()
            collector = null
            client.realtime.removeChannel(activeChannel)
            channel = null
            ownerFirebaseUid = null
            throw error
        }
    }

    /** Refresh the Firebase token and update the active channel before reconnecting/resuming. */
    suspend fun refreshAuth() {
        val user = auth.currentUser ?: run {
            stop()
            error("No signed-in Firebase account.")
        }
        if (user.uid != ownerFirebaseUid) {
            stop()
            error("Firebase account changed; the previous conversation channel was closed.")
        }
        applyFirebaseToken(user, forceRefresh = true)
    }

    private suspend fun applyFirebaseToken(user: FirebaseUser, forceRefresh: Boolean) {
        val token = user.getIdToken(forceRefresh).await().token
            ?: error("Firebase did not return an ID token.")
        client.realtime.setAuth(token)
    }

    suspend fun stop() {
        collector?.cancel()
        collector = null
        val activeChannel = channel
        channel = null
        started = false
        ownerFirebaseUid = null
        if (activeChannel != null) {
            client.realtime.removeChannel(activeChannel)
        }
    }
}
