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
 * Realtime row access is governed by Supabase authorization and RLS policies.
 */
object NotificationsRealtime {
    fun start(profileId: String, scope: CoroutineScope, onChange: () -> Unit) {
        scope.launch {
            val channel = SupabaseClientProvider.client.realtime.channel(
                "peoplehub-notifications-$profileId"
            )
            val inserts = channel.postgresChangeFlow<PostgresAction.Insert>(
                schema = "public"
            ) {
                table = "notifications"
            }

            inserts.onEach { onChange() }.launchIn(this)
            channel.subscribe()
        }
    }
}
