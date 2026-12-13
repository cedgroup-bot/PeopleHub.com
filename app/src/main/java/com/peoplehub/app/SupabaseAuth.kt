package com.peoplehub.app

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.UserProfileChangeRequest
import org.json.JSONObject

/**
 * Firebase Authentication adapter. Supabase remains reserved for application data APIs.
 */
object FirebaseAuthSession {
    private val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }

    @Suppress("UNUSED_PARAMETER")
    fun hasSession(context: Context): Boolean {
        // signIn() refreshes Firebase and verifies the account before returning.
        // Avoid a second network refresh during activity routing.
        return auth.currentUser?.isEmailVerified == true
    }

    fun hasUnverifiedSession(): Boolean {
        val user = auth.currentUser ?: return false
        return try {
            Tasks.await(user.reload())
            !user.isEmailVerified
        } catch (_: Exception) {
            false
        }
    }

    fun signUp(context: Context, email: String, password: String, displayName: String): JSONObject {
        val result = Tasks.await(auth.createUserWithEmailAndPassword(email.trim(), password))
        val user = result.user ?: throw IllegalStateException("Firebase did not return a created user.")
        val profile = UserProfileChangeRequest.Builder()
            .setDisplayName(displayName.trim())
            .build()
        Tasks.await(user.updateProfile(profile))
        Tasks.await(user.sendEmailVerification())
        return JSONObject().put("user", JSONObject().put("uid", user.uid).put("email", user.email))
    }

    fun signIn(context: Context, email: String, password: String): JSONObject {
        val result = Tasks.await(auth.signInWithEmailAndPassword(email.trim(), password))
        val user = result.user ?: throw IllegalStateException("Firebase did not return a signed-in user.")
        Tasks.await(user.reload())
        if (!user.isEmailVerified) {
            throw IllegalStateException("Please verify your email before logging in. Check your Inbox and Spam folder. You can resend the verification email below.")
        }
        return JSONObject().put("user", JSONObject().put("uid", user.uid).put("email", user.email))
    }

    fun sendPasswordResetEmail(email: String): JSONObject {
        val address = email.trim()
        if (address.isBlank()) {
            throw IllegalArgumentException("Enter your registered email address.")
        }
        Tasks.await(auth.sendPasswordResetEmail(address))
        return JSONObject().put("passwordResetEmailRequested", true)
    }

    fun resendSignupConfirmation(email: String): JSONObject {
        val user = auth.currentUser
            ?: throw IllegalStateException("Log in to the account first before requesting a verification email.")
        if (!user.email.equals(email.trim(), ignoreCase = true)) {
            throw IllegalStateException("The signed-in account does not match this email address.")
        }
        Tasks.await(user.sendEmailVerification())
        return JSONObject().put("verificationEmailSent", true)
    }

    /**
     * Returns the Firebase ID token accepted by Supabase Third-Party Auth.
     *
     * Supabase requires the Firebase token to contain role=authenticated.
     * This deliberately fails closed when the Firebase Admin claim rollout
     * has not been completed; callers must not silently fall back to anon access.
     */
    fun getSupabaseAccessToken(forceRefresh: Boolean = false): String {
        val user = auth.currentUser
            ?: throw IllegalStateException("You must be logged in to connect to PeopleHub services.")

        val tokenResult = Tasks.await(user.getIdToken(forceRefresh))
        val token = tokenResult.token
            ?: throw IllegalStateException("Firebase did not provide an access token.")

        val parts = token.split(".")
        if (parts.size != 3) {
            throw IllegalStateException("Firebase returned an invalid access token.")
        }

        val payload = try {
            val decoded = android.util.Base64.decode(
                parts[1],
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
            )
            JSONObject(String(decoded, Charsets.UTF_8))
        } catch (_: Exception) {
            throw IllegalStateException("Firebase returned an unreadable access token.")
        }

        val audience = payload.optString("aud")
        if (audience != "peoplehub-bdc03") {
            throw IllegalStateException("This account token is not issued by the PeopleHub Firebase project.")
        }
        if (payload.optString("role") != "authenticated") {
            // A scheduled Firebase Admin claim sync may have updated this account
            // after the SDK cached its previous ID token. Refresh once before failing.
            if (!forceRefresh) {
                return getSupabaseAccessToken(forceRefresh = true)
            }
            throw IllegalStateException(
                "Your account is not yet enabled for PeopleHub data services. Please try again after account access has been updated."
            )
        }
        return token
    }

    fun signOut(context: Context) {
        auth.signOut()
    }
}
