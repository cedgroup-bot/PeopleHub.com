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
 * Supabase Realtime authorization is enforced by the database policies for the
 * Firebase-authenticated profile. Keep the subscription scoped to the user's
 * profile channel; no client-side filter builder is available in this SDK API.
 */
object NotificationsRealtime {
    fun start(profileId: String, scope: CoroutineScope, onChange: () -> Unit) {
        scope.launch {
            val channel = SupabaseClientProvider.client.realtime.channel(
                "peoplehub-notifications-$profileId"
            )
            val inserts = channel.postgresChangeFlow<PostgresAction.Insert>(
                schema = "public",
                builder = { table = "notifications" }
            )

            // Start collection before subscribing to avoid missing the first event.
            inserts.onEach { onChange() }.launchIn(this)
            channel.subscribe()
        }
    }
}
