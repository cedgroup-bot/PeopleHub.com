package com.peoplehub.app

import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.tasks.await
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.realtime.Realtime

/**
 * Supabase Data API client authenticated with the current Firebase ID token.
 * Firebase remains the source of truth for login/session management.
 */
object SupabaseClientProvider {
    val client by lazy {
        createSupabaseClient(
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        ) {
            accessToken = {
                val user = FirebaseAuth.getInstance().currentUser
                    ?: throw IllegalStateException("A signed-in Firebase user is required.")
                user.getIdToken(false).await().token
                    ?: throw IllegalStateException("Firebase did not provide an ID token.")
            }
            install(Postgrest)
            install(Realtime)
        }
    }
}
