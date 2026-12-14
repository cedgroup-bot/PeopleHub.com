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
        val legacyStatus = intent.getIntExtra(EXTRA_LEGACY_STATUS, LEGACY_STATUS_UNKNOWN)
        val blockingPackage = intent.getStringExtra(PackageInstaller.EXTRA_OTHER_PACKAGE_NAME)
        // Added on newer Android releases. Read by key to remain compatible with older SDKs.
        val verificationReason = intent.getIntExtra(
            EXTRA_DEVELOPER_VERIFICATION_FAILURE_REASON,
            VERIFICATION_REASON_NOT_REPORTED
        )

        Log.i(
            TAG,
            "Install callback: status=$status, legacyStatus=$legacyStatus, " +
                "sessionId=$sessionId, blockingPackage=$blockingPackage, " +
                "verificationReason=$verificationReason, message=$statusMessage"
        )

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

            PackageInstaller.STATUS_FAILURE_BLOCKED -> {
                // A blocked session is terminal. Preserve the verified APK URI for retry, but
                // clear the pending-session flag so Menu > Check for updates can offer it again.
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_INSTALL_SESSION_PENDING, false).apply()
                val blocker = blockingPackage?.let { " Blocking package: $it." }.orEmpty()
                val detail = statusMessage.ifBlank {
                    "Android's package verifier or a device policy blocked the installation."
                }
                Log.e(TAG, "Install blocked: session=$sessionId, blocker=$blockingPackage, detail=$detail")
                Toast.makeText(
                    context,
                    "Android blocked the PeopleHub installation.$blocker Details: $detail",
                    Toast.LENGTH_LONG
                ).show()
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_INSTALL_SESSION_PENDING, false).apply()
                val detail = when {
                    verificationReason != VERIFICATION_REASON_NOT_REPORTED ->
                        "Android developer verification failed (reason code $verificationReason)."
                    legacyStatus == LEGACY_INSTALL_FAILED_VERIFICATION_FAILURE ->
                        "Android's package verification rejected this installation."
                    statusMessage.isNotBlank() -> statusMessage
                    else -> "Android aborted the installation. This does not necessarily mean you cancelled it."
                }
                Log.w(
                    TAG,
                    "Install aborted: session=$sessionId, legacyStatus=$legacyStatus, " +
                        "verificationReason=$verificationReason, detail=$detail"
                )
                Toast.makeText(
                    context,
                    "Android stopped the PeopleHub installation. $detail Check your device's app-install security prompt, then retry.",
                    Toast.LENGTH_LONG
                ).show()
            }

            else -> {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_INSTALL_SESSION_PENDING, false).apply()
                val detail = statusMessage.ifBlank { "No installer detail was provided by Android." }
                Log.e(
                    TAG,
                    "Install failed: status=$status, legacyStatus=$legacyStatus, " +
                        "session=$sessionId, blocker=$blockingPackage, detail=$detail"
                )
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
        private const val EXTRA_DEVELOPER_VERIFICATION_FAILURE_REASON =
            "android.content.pm.extra.DEVELOPER_VERIFICATION_FAILURE_REASON"
        private const val LEGACY_STATUS_UNKNOWN = Int.MIN_VALUE
        private const val LEGACY_INSTALL_FAILED_VERIFICATION_FAILURE = -22
        private const val VERIFICATION_REASON_NOT_REPORTED = Int.MIN_VALUE
        const val ACTION_INSTALL_STATUS = "com.peoplehub.app.ACTION_INSTALL_STATUS"
    }
}
