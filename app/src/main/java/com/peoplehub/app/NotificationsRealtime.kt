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
 * Supabase Row Level Security restricts visible notification rows to the
 * authenticated user's current PeopleHub profile.
 */
object NotificationsRealtime {
    fun start(profileId: String, scope: CoroutineScope, onChange: () -> Unit) {
        scope.launch {
            val channel = SupabaseClientProvider.client.realtime.createChannel(
                "peoplehub-notifications-$profileId"
            ) {}

            val inserts = channel.postgresChangeFlow<PostgresAction.Insert>(schema = "public") {
                table = "notifications"
            }

            inserts.onEach { onChange() }.launchIn(this)
            channel.join()
        }
    }
}
