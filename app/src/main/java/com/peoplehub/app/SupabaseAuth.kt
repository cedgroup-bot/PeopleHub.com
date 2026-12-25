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

        // Force-refresh the ID token after email verification. This is required to
        // pick up updated Firebase custom claims (for example Supabase role claims).
        Tasks.await(user.getIdToken(true))

        return JSONObject().put("user", JSONObject().put("uid", user.uid).put("email", user.email))
    }

    /**
     * Retrieves a Firebase ID token for authenticated API calls.
     * Set forceRefresh=true when a newly assigned custom claim must be picked up.
     * Never log or persist the returned token outside the Firebase SDK.
     */
    fun getFirebaseIdToken(forceRefresh: Boolean = false): String {
        val user = auth.currentUser
            ?: throw IllegalStateException("No Firebase user is signed in.")
        if (!user.isEmailVerified) {
            throw IllegalStateException("Please verify your email before accessing PeopleHub data.")
        }
        val tokenResult = Tasks.await(user.getIdToken(forceRefresh))
        return tokenResult.token
            ?: throw IllegalStateException("Firebase did not return an ID token.")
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

    fun signOut(context: Context) {
        auth.signOut()
    }
}
