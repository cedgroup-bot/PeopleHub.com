package com.peoplehub.app

import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.postgresChangeFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Foreground notification listener.
 *
 * supabase-kt 3.5.0 does not expose the newer Realtime filter DSL.
 * RLS must enforce row access on the server; this client-side check only
 * avoids refreshing the UI for an event belonging to another profile.
 */
object NotificationsRealtime {
    fun start(profileId: String, scope: CoroutineScope, onChange: () -> Unit) {
        require(profileId.isNotBlank()) { "A profile ID is required for notifications." }

        scope.launch {
            val channel = SupabaseClientProvider.client.channel(
                "peoplehub-notifications-$profileId"
            ) {}

            val inserts = channel.postgresChangeFlow<PostgresAction.Insert>(schema = "public") {
                table = "notifications"
            }

            inserts
                .onEach { action ->
                    val eventProfileId = action.record["user_id"]?.toString()?.trim('"')
                    if (eventProfileId == profileId) onChange()
                }
                .launchIn(this)

            channel.subscribe()
        }
    }
}
