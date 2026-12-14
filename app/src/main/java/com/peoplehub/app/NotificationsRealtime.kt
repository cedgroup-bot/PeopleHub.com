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
 * This version uses the schema-wide Insert flow API supported by the current
 * SDK signature. Supabase authorization/RLS remains responsible for access.
 * Refreshing the notification list performs the user-specific query.
 */
object NotificationsRealtime {
    fun start(profileId: String, scope: CoroutineScope, onChange: () -> Unit) {
        scope.launch {
            val channel = SupabaseClientProvider.client.realtime.channel(
                "peoplehub-notifications-$profileId"
            )
            val inserts = channel.postgresChangeFlow<PostgresAction.Insert>(
                schema = "public"
            )

            inserts.onEach { onChange() }.launchIn(this)
            channel.subscribe()
        }
    }
}
