package com.peoplehub.app

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.postgrest.query.filter.FilterOperator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

/**
 * Owns exactly one authenticated, conversation-scoped Messenger Realtime channel.
 *
 * Firebase remains the identity provider. The Supabase Kotlin client's Realtime
 * access-token callback is the source of truth for heartbeat refreshes; setAuth()
 * also pushes a newly observed Firebase ID token to already-subscribed channels.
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

    private val idTokenListener = FirebaseAuth.IdTokenListener { firebaseAuth ->
        val user = firebaseAuth.currentUser
        scope.launch {
            try {
                if (user == null || user.uid != ownerFirebaseUid) {
                    // Never carry a conversation subscription across account changes.
                    stop()
                } else {
                    applyFirebaseToken(user, forceRefresh = false)
                }
            } catch (error: Throwable) {
                onError(error)
            }
        }
    }

    init {
        require(conversationId.isNotBlank()) { "A conversation ID is required." }
    }

    suspend fun start() {
        if (started) return
        val user = auth.currentUser ?: error("A signed-in Firebase account is required.")
        ownerFirebaseUid = user.uid
        applyFirebaseToken(user, forceRefresh = false)

        val activeChannel = client.channel("facehub-messages-$conversationId") {
            isPrivate = false
        }
        val changes = activeChannel.postgresChangeFlow<PostgresAction.Insert>(schema = "public") {
            table = "messages"
            filter("conversation_id", FilterOperator.EQ, conversationId)
        }

        channel = activeChannel
        collector = scope.launch {
            changes.collect { change ->
                val payload = change.record.toString()
                try {
                    onMessage(JSONObject(payload))
                } catch (error: Throwable) {
                    onError(error)
                }
            }
        }

        try {
            activeChannel.subscribe(blockUntilSubscribed = true)
            started = true
            auth.addIdTokenListener(idTokenListener)
        } catch (error: Throwable) {
            collector?.cancel()
            collector = null
            client.realtime.removeChannel(activeChannel)
            channel = null
            throw error
        }
    }

    /** Force a Firebase refresh and immediately re-authorize active Realtime channels. */
    suspend fun refreshAuth() {
        val user = auth.currentUser ?: error("No signed-in Firebase account.")
        applyFirebaseToken(user, forceRefresh = true)
    }

    private suspend fun applyFirebaseToken(user: FirebaseUser, forceRefresh: Boolean) {
        val token = user.getIdToken(forceRefresh).await().token
            ?: error("Firebase did not return an ID token.")
        client.realtime.setAuth(token)
    }

    suspend fun stop() {
        auth.removeIdTokenListener(idTokenListener)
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
