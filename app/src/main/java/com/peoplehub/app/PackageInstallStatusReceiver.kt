package com.peoplehub.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import android.widget.Toast

/**
 * Receives PackageInstaller status callbacks.
 * Pending user approval is forwarded to Android's own installer confirmation screen.
 */
class PackageInstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_INSTALL_STATUS) return

        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE
        )
        val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        // Use the documented extra key string directly for SDK compatibility.
        val legacyStatus = intent.getIntExtra(EXTRA_LEGACY_STATUS, 0)

        Log.i(TAG, "Install callback: status=$status, legacyStatus=$legacyStatus, sessionId=$sessionId, message=$statusMessage")

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirmation != null) {
                    confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirmation)
                    } catch (error: Exception) {
                        Log.e(TAG, "Unable to launch installer confirmation for session $sessionId", error)
                        Toast.makeText(
                            context,
                            "Android's install confirmation could not be opened. Return to PeopleHub and retry.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    Log.e(TAG, "Pending-user-action callback has no confirmation intent; session=$sessionId")
                    Toast.makeText(
                        context,
                        "Android requires confirmation to finish the PeopleHub update.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove(KEY_PENDING_INSTALL_URI)
                    .putBoolean(KEY_INSTALL_SESSION_PENDING, false)
                    .putBoolean(KEY_WAITING_FOR_INSTALL_PERMISSION, false)
                    .apply()
                Log.i(TAG, "PeopleHub update succeeded for session $sessionId")
                Toast.makeText(context, "PeopleHub update installed successfully.", Toast.LENGTH_LONG).show()
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_INSTALL_SESSION_PENDING, false).apply()
                Log.w(TAG, "Installation was aborted or its session was closed; session=$sessionId, message=$statusMessage")
                Toast.makeText(
                    context,
                    "Installation was cancelled or the session closed. Retry the update from PeopleHub. Details: $statusMessage",
                    Toast.LENGTH_LONG
                ).show()
            }

            else -> {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_INSTALL_SESSION_PENDING, false).apply()
                val detail = statusMessage.ifBlank { "No installer detail was provided by Android." }
                Log.e(TAG, "Install failed: status=$status, legacyStatus=$legacyStatus, session=$sessionId, detail=$detail")
                Toast.makeText(
                    context,
                    "PeopleHub update failed (status $status, legacy $legacyStatus): $detail",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    companion object {
        private const val TAG = "PeopleHubInstaller"
        private const val PREFS = "peoplehub_update_prefs"
        private const val KEY_PENDING_INSTALL_URI = "pending_install_uri"
        private const val KEY_INSTALL_SESSION_PENDING = "install_session_pending"
        private const val KEY_WAITING_FOR_INSTALL_PERMISSION = "waiting_for_install_permission"
        private const val EXTRA_LEGACY_STATUS = "android.content.pm.extra.LEGACY_STATUS"
        const val ACTION_INSTALL_STATUS = "com.peoplehub.app.ACTION_INSTALL_STATUS"
    }
}
