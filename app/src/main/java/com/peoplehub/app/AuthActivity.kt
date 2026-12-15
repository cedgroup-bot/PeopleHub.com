package com.peoplehub.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class AuthActivity : Activity() {
    private val blue = Color.rgb(24, 119, 242)
    private val ink = Color.rgb(28, 30, 33)
    private val muted = Color.rgb(101, 103, 107)
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var displayName: EditText
    private lateinit var email: EditText
    private lateinit var password: EditText
    private lateinit var submit: Button
    private lateinit var switchMode: TextView
    private lateinit var forgotPassword: TextView
    private lateinit var message: TextView
    private lateinit var resendConfirmation: TextView
    private var isSignUp = false

    override fun onResume() {
        super.onResume()
        // Resume a verified update if the user returns from Android's unknown-app installation settings.
        GitHubReleaseUpdater.onHostResume(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hasVerifiedSession = FirebaseAuthSession.hasSession(this)
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        val scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Color.WHITE) }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(26), dp(54), dp(26), dp(36))
        }
        scroll.addView(content)
        content.addView(TextView(this).apply {
            text = "PeopleHub"
            textSize = 34f
            setTextColor(blue)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        content.addView(TextView(this).apply {
            text = "Connect with your community."
            textSize = 15f
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(32))
        })

        displayName = field("Your name").apply { visibility = View.GONE }
        email = field("Email address").apply { inputType = 33 }
        password = field("Password").apply { inputType = 129 }
        content.addView(displayName)
        content.addView(email)
        content.addView(password)
        submit = Button(this).apply {
            text = "Log in"
            isAllCaps = false
            textSize = 16f
            setTextColor(Color.WHITE)
            background = rounded(blue, 10)
            setOnClickListener { authenticate() }
        }
        content.addView(submit, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        forgotPassword = TextView(this).apply {
            text = "Forgot password?"
            textSize = 14f
            setTextColor(blue)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(4))
            setOnClickListener { sendPasswordReset() }
        }
        content.addView(forgotPassword)
        switchMode = TextView(this).apply {
            text = "Create a new account"
            textSize = 14f
            setTextColor(blue)
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(16))
            setOnClickListener { toggleMode() }
        }
        content.addView(switchMode)
        message = TextView(this).apply {
            textSize = 13f
            setTextColor(muted)
            gravity = Gravity.CENTER
        }
        content.addView(message, LinearLayout.LayoutParams(-1, -2))
        resendConfirmation = TextView(this).apply {
            text = "Resend confirmation email"
            textSize = 14f
            setTextColor(blue)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
            visibility = View.GONE
            setOnClickListener { resendConfirmationEmail() }
        }
        content.addView(resendConfirmation)
        setContentView(scroll)
        val profileSetupError = intent.getStringExtra("profile_setup_error")
        if (!profileSetupError.isNullOrBlank()) {
            message.text = "Your Firebase account is signed in, but PeopleHub could not finish profile setup: $profileSetupError"
        }
        if (FirebaseAuthSession.hasUnverifiedSession()) {
            message.text = "Your email is not verified yet. Open the verification link, then log in again."
            resendConfirmation.visibility = View.VISIBLE
        }
        if (hasVerifiedSession) {
            submit.isEnabled = false
            submit.text = "Restoring session…"
            worker.execute {
                val profileResult = runCatching { ProfileRepository.ensureCurrentProfile() }
                runOnUiThread {
                    if (profileResult.isSuccess) {
                        openApp()
                    } else {
                        submit.isEnabled = true
                        submit.text = "Log in"
                        message.text = "Your account is signed in, but PeopleHub profile setup failed: " +
                            (profileResult.exceptionOrNull()?.message ?: "Please log in again to retry.")
                    }
                }
            }
        }
        // Keep signed-out users eligible for security and feature updates too.
        GitHubReleaseUpdater.check(this)
    }

    private fun field(hintText: String) = EditText(this).apply {
        hint = hintText
        textSize = 16f
        setSingleLine(true)
        setTextColor(ink)
        setHintTextColor(muted)
        setPadding(dp(15), 0, dp(15), 0)
        background = rounded(Color.rgb(245, 247, 250), 10)
        layoutParams = LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(12) }
    }

    private fun toggleMode() {
        isSignUp = !isSignUp
        displayName.visibility = if (isSignUp) View.VISIBLE else View.GONE
        submit.text = if (isSignUp) "Create account" else "Log in"
        forgotPassword.visibility = if (isSignUp) View.GONE else View.VISIBLE
        switchMode.text = if (isSignUp) "Already have an account? Log in" else "Create a new account"
        message.text = ""
        resendConfirmation.visibility = View.GONE
    }

    private fun authenticate() {
        val address = email.text.toString().trim()
        val secret = password.text.toString()
        val name = displayName.text.toString().trim()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches()) {
            message.text = "Enter a valid email address."
            return
        }
        if (secret.length < 6) {
            message.text = "Password must be at least 6 characters."
            return
        }
        if (isSignUp && name.isBlank()) {
            message.text = "Enter your name."
            return
        }

        submit.isEnabled = false
        submit.text = "Please wait…"
        message.text = ""
        resendConfirmation.visibility = View.GONE
        worker.execute {
            try {
                val result = if (isSignUp) {
                    FirebaseAuthSession.signUp(this, address, secret, name)
                } else {
                    FirebaseAuthSession.signIn(this, address, secret)
                }
                // Resolve the verified Firebase identity to a PeopleHub profile before entry.
                val profileError = if (!isSignUp && result.has("user")) {
                    try {
                        ProfileRepository.ensureCurrentProfile()
                        null
                    } catch (profileException: Exception) {
                        profileException.message ?: "Profile setup could not be completed."
                    }
                } else null
                runOnUiThread {
                    submit.isEnabled = true
                    submit.text = if (isSignUp) "Create account" else "Log in"
                    if (!isSignUp && result.has("user")) {
                        // signIn() already refreshed the Firebase user and enforced email verification.
                        // Do not perform a second network refresh before opening the app.
                        if (profileError != null) {
                            // Do not enter the app until the verified Firebase identity
                            // is linked to a PeopleHub profile. Retrying login safely
                            // repeats the idempotent profile_get operation.
                            message.text = "Your account is authenticated, but PeopleHub profile setup failed: $profileError Please try logging in again."
                            return@runOnUiThread
                        }
                        openApp()
                    } else if (isSignUp && result.has("user")) {
                        message.text = "Account created. Check your inbox and Spam folder for the confirmation email."
                        resendConfirmation.visibility = View.VISIBLE
                    } else if (FirebaseAuthSession.hasSession(this)) {
                        openApp()
                    } else {
                        message.text = "We could not confirm your login. Please try again."
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    submit.isEnabled = true
                    submit.text = if (isSignUp) "Create account" else "Log in"
                    message.text = error.message ?: "Unable to connect. Please try again."
                    if (FirebaseAuthSession.hasUnverifiedSession()) {
                        resendConfirmation.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun sendPasswordReset() {
        val address = email.text.toString().trim()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches()) {
            message.text = "Enter your registered email address first."
            email.requestFocus()
            return
        }

        forgotPassword.isEnabled = false
        message.text = "Sending password reset email…"
        worker.execute {
            try {
                FirebaseAuthSession.sendPasswordResetEmail(address)
                runOnUiThread {
                    forgotPassword.isEnabled = true
                    message.text = "If an account exists for that email, a password reset link has been sent. Check your Inbox and Spam folder."
                }
            } catch (error: Exception) {
                runOnUiThread {
                    forgotPassword.isEnabled = true
                    message.text = error.message ?: "Could not send the password reset email. Please try again."
                }
            }
        }
    }

    private fun resendConfirmationEmail() {
        val address = email.text.toString().trim()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches()) {
            message.text = "Enter a valid email address first."
            return
        }
        resendConfirmation.isEnabled = false
        message.text = "Requesting another confirmation email…"
        worker.execute {
            try {
                FirebaseAuthSession.resendSignupConfirmation(address)
                runOnUiThread {
                    resendConfirmation.isEnabled = true
                    message.text = "Verification email requested. Check Inbox and Spam. If it does not arrive, check Firebase Authentication email templates and sending limits."
                }
            } catch (error: Exception) {
                runOnUiThread {
                    resendConfirmation.isEnabled = true
                    message.text = error.message ?: "Could not resend confirmation email."
                }
            }
        }
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).setData(intent.data))
        finish()
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
