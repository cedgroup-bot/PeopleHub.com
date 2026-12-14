package com.peoplehub.app

import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Foreground notification stream.
 *
 * The Firebase ID token is supplied by SupabaseClientProvider. Database
 * authorization/RLS scopes changes to the authenticated profile; no client-side
 * PostgresChangeFilter setter is used because it is not public in supabase-kt 3.5.0.
 */
object NotificationsRealtime {
    fun start(profileId: String, scope: CoroutineScope, onChange: () -> Unit) {
        scope.launch {
            val channel = SupabaseClientProvider.client.realtime.channel(
                "peoplehub-notifications-$profileId"
            )
            val inserts = channel.postgresChangeFlow<PostgresAction.Insert>(schema = "public") {
                table = "notifications"
            }

            // Collect before subscribing to avoid missing the first event.
            inserts.onEach { onChange() }.launchIn(this)
            channel.subscribe()
        }
    }
}
