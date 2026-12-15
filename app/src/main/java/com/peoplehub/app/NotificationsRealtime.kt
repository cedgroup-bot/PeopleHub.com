package com.peoplehub.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground notification refresh loop.
 *
 * Firebase ID tokens are verified by the firebase-profile Edge Function.
 * Supabase Realtime currently cannot be relied on for Firebase JWTs that do
 * not carry a Supabase role claim, so this uses the authenticated Edge
 * Function as a safe near-real-time fallback instead of opening an
 * unauthenticated Realtime subscription.
 */
object NotificationsRealtime {
    private const val POLL_INTERVAL_MS = 30_000L

    fun start(profileId: String, scope: CoroutineScope, onChange: () -> Unit) {
        require(profileId.isNotBlank()) { "A profile ID is required for notifications." }

        scope.launch {
            var previousSnapshot: Set<String>? = null

            while (isActive) {
                runCatching {
                    NotificationsRepository.loadLatest(100).let { items ->
                        buildSet {
                            for (index in 0 until items.length()) {
                                val item = items.optJSONObject(index) ?: continue
                                val id = item.optString("id")
                                if (id.isBlank()) continue
                                val readAt = if (item.isNull("read_at")) "" else item.optString("read_at")
                                add("$id:$readAt")
                            }
                        }
                    }
                }.onSuccess { snapshot ->
                    val previous = previousSnapshot
                    if (previous != null && snapshot != previous) onChange()
                    previousSnapshot = snapshot
                }

                delay(POLL_INTERVAL_MS)
            }
        }
    }
}
