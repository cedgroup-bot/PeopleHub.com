package com.peoplehub.app

import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.postgresChangeFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.net.URLEncoder

/**
 * Foreground notification stream scoped to the signed-in profile.
 * Database RLS remains the authorization boundary; the Realtime filter
 * reduces unrelated events sent to this client.
 */
object NotificationsRealtime {
    fun start(profileId: String, scope: CoroutineScope, onChange: () -> Unit) {
        require(profileId.isNotBlank()) { "A profile ID is required for notifications." }

        scope.launch {
            val channel = SupabaseClientProvider.client.channel(
                "peoplehub-notifications-$profileId"
            ) {}

            val encodedProfileId = URLEncoder.encode(profileId, Charsets.UTF_8.name())
            val inserts = channel.postgresChangeFlow<PostgresAction.Insert>(schema = "public") {
                table = "notifications"
                filter = "user_id=eq.$encodedProfileId"
            }

            inserts.onEach { onChange() }.launchIn(this)
            channel.subscribe()
        }
    }
}
