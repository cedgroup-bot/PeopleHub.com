package com.peoplehub.app

import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.postgresChangeFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Foreground notification stream. Database RLS scopes delivery to the profile
 * belonging to the Firebase JWT; the explicit server filter reduces unrelated events.
 */
object NotificationsRealtime {
    fun start(profileId: String, scope: CoroutineScope, onChange: () -> Unit) {
        scope.launch {
            val channel = SupabaseClientProvider.client.channel("peoplehub-notifications-$profileId")
            val inserts = channel.postgresChangeFlow<PostgresAction.Insert>(schema = "public") {
                table = "notifications"
                filter = "user_id=eq.$profileId"
            }

            // Start collecting before subscribing so the first event cannot be missed.
            inserts.onEach { onChange() }.launchIn(this)
            channel.subscribe()
        }
    }
}
