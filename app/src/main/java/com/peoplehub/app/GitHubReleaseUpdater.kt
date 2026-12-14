package com.peoplehub.app

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** GitHub Releases updater. Release notes must include versionCode: N and mandatory: true|false. */
object GitHubReleaseUpdater {
    private const val RELEASE_API = "https://api.github.com/repos/cedgroup-bot/PeopleHub-Releases/releases?per_page=10"
    private const val APK_ASSET = "PeopleHub.apk"
    private const val PREFS = "peoplehub_update_prefs"
    private const val KEY_DISMISSED = "dismissed_version"
    private const val KEY_DOWNLOAD_ID = "active_download_id"
    private const val KEY_PENDING_INSTALL_URI = "pending_install_uri"
    private const val KEY_EXPECTED_SHA256 = "expected_apk_sha256"
    private const val KEY_INSTALL_SESSION_PENDING = "install_session_pending"
    private const val KEY_WAITING_FOR_INSTALL_PERMISSION = "waiting_for_install_permission"
    private val mainHandler = Handler(Looper.getMainLooper())
    // Prevent duplicate dynamic receivers when check()/onResume() repeatedly reconcile one active download.
    private val completionReceivers = ConcurrentHashMap<Long, BroadcastReceiver>()
    // MainActivity and AuthActivity can both request a check during lifecycle transitions.
    // Only one network request may run at a time; this prevents duplicate dialogs and wasted API calls.
    private val checkInFlight = AtomicBoolean(false)

    fun check(context: Context, force: Boolean = false) {
        recoverDownload(context.applicationContext)
        if (force) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val pendingUri = prefs.getString(KEY_PENDING_INSTALL_URI, null)
            val sessionPending = prefs.getBoolean(KEY_INSTALL_SESSION_PENDING, false)
            if (pendingUri != null && !sessionPending) {
                showPendingInstallRetry(context, Uri.parse(pendingUri))
                return
            }
        }
        if (!checkInFlight.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        Thread {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 6000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "PeopleHub-Android-Updater")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    if (force) showCheckMessage(appContext, "Couldn't check for updates. Please check your internet connection and try again.")
                    return@Thread
                }
                val releases = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
                @Suppress("DEPRECATION")
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                val installed = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

                // GitHub's /releases/latest can select the wrong release when imported
                // releases share the same created_at timestamp. Select by app versionCode.
                val eligible = (0 until releases.length()).mapNotNull { index ->
                    val release = releases.optJSONObject(index) ?: return@mapNotNull null
                    if (release.optBoolean("draft") || release.optBoolean("prerelease")) return@mapNotNull null
                    val releaseBody = release.optString("body", "")
                    val code = Regex("(?im)^\\s*versionCode\\s*:\\s*(\\d+)\\s*$")
                        .find(releaseBody)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
                    val assets = release.optJSONArray("assets") ?: return@mapNotNull null
                    var assetUrl: String? = null
                    var assetSha256: String? = null
                    for (assetIndex in 0 until assets.length()) {
                        val asset = assets.optJSONObject(assetIndex) ?: continue
                        if (asset.optString("name") == APK_ASSET &&
                            asset.optLong("size", 0L) > 0L) {
                            assetUrl = asset.optString("browser_download_url")
                            assetSha256 = asset.optString("digest").removePrefix("sha256:")
                            break
                        }
                    }
                    val safeUrl = assetUrl?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
                    val safeDigest = assetSha256?.takeIf { it.matches(Regex("(?i)^[a-f0-9]{64}$")) } ?: return@mapNotNull null
                    Triple(code, release, Pair(safeUrl, safeDigest.lowercase()))
                }.filter { it.first.toLong() > installed }
                    .maxByOrNull { it.first }
                if (eligible == null) {
                    if (force) showCheckMessage(context, "You're using the latest version of PeopleHub.")
                    return@Thread
                }

                val versionCode = eligible.first
                val json = eligible.second
                val apkUrl = eligible.third.first
                val apkSha256 = eligible.third.second
                val body = json.optString("body", "")
                val mandatory = Regex("(?im)^\\s*mandatory\\s*:\\s*true\\s*$").containsMatchIn(body)
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (!force && !mandatory && prefs.getInt(KEY_DISMISSED, -1) == versionCode) return@Thread
                if (prefs.getLong(KEY_DOWNLOAD_ID, -1L) != -1L) return@Thread
                val title = json.optString("name").ifBlank { json.optString("tag_name") }
                val notes = body.lineSequence()
                    .takeWhile { !it.trim().startsWith("versionCode:", ignoreCase = true) }
                    .joinToString("\n").trim()
                (context as? Activity)?.runOnUiThread {
                    val activity = context as? Activity
                    if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                        showUpdate(activity, versionCode, title, notes, mandatory, apkUrl, apkSha256)
                    }
                }
            } catch (_: Exception) {
                if (force) showCheckMessage(context, "Couldn't check for updates. Please try again later.")
                // Automatic update checks fail softly and never block normal app startup.
            } finally {
                connection?.disconnect()
                checkInFlight.set(false)
            }
        }.start()
    }

    private fun showCheckMessage(context: Context, message: String) {
        mainHandler.post {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun showUpdate(activity: Activity, code: Int, title: String, notes: String, mandatory: Boolean, url: String, sha256: String) {
        val message = buildString {
            append("A new PeopleHub version is available: ").append(title)
            if (notes.isNotBlank()) append("\n\n").append(notes)
            append("\n\nYour account and posts stay safe and are not removed by this update.")
        }
        val builder = AlertDialog.Builder(activity)
            .setTitle(if (mandatory) "Required PeopleHub update" else "Update PeopleHub")
            .setMessage(message)
            .setPositiveButton("Update now") { _, _ -> download(activity, url, sha256) }
        if (mandatory) builder.setCancelable(false)
        else {
            builder.setNegativeButton("Remind me later", null)
            builder.setNeutralButton("Skip this version") { _, _ ->
                activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putInt(KEY_DISMISSED, code).apply()
            }
        }
        builder.show()
    }

    private fun download(context: Context, apkUrl: String, expectedSha256: String) {
        try {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val request = DownloadManager.Request(Uri.parse(apkUrl))
                .setTitle("PeopleHub update")
                .setDescription("Downloading the latest PeopleHub APK")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, APK_ASSET)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
            val id = manager.enqueue(request)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_DOWNLOAD_ID, id)
                .putString(KEY_EXPECTED_SHA256, expectedSha256)
                .apply()
            registerCompletionReceiver(context, manager, id)
            showDownloadProgress(context, manager, id)
        } catch (_: Exception) {
            showError(context, "PeopleHub could not start the download. Please try again.")
        }
    }

    private fun showDownloadProgress(context: Context, manager: DownloadManager, id: Long) {
        val activity = context as? Activity ?: return
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 12, 48, 8)
        }
        val status = TextView(activity).apply { text = "Preparing download…" }
        val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 100
        }
        layout.addView(status, ViewGroup.LayoutParams(-1, -2))
        layout.addView(progress, LinearLayout.LayoutParams(-1, 24).apply { topMargin = 18 })
        val dialog = AlertDialog.Builder(activity).setTitle("Downloading PeopleHub")
            .setView(layout).setCancelable(false)
            .setNegativeButton("Continue in background", null).create()
        dialog.show()
        val poll = object : Runnable {
            override fun run() {
                if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return
                try {
                    manager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                        if (!cursor.moveToFirst()) return
                        when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                            DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING -> {
                                val done = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                                val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                                if (total > 0L) {
                                    progress.isIndeterminate = false
                                    progress.progress = ((done * 100L) / total).toInt().coerceIn(0, 100)
                                    status.text = "Downloaded " + progress.progress + "%"
                                } else status.text = "Downloading…"
                            }
                            DownloadManager.STATUS_SUCCESSFUL -> { dialog.dismiss(); return }
                            DownloadManager.STATUS_FAILED -> {
                                dialog.dismiss()
                                clearDownload(context)
                                manager.remove(id)
                                showError(context, "Download failed. Check your connection or available storage, then try again.")
                                return
                            }
                        }
                    }
                } catch (_: Exception) { dialog.dismiss(); return }
                mainHandler.postDelayed(this, 500L)
            }
        }
        dialog.setOnDismissListener { mainHandler.removeCallbacks(poll) }
        mainHandler.post(poll)
    }

    private fun registerCompletionReceiver(context: Context, manager: DownloadManager, id: Long) {
        if (completionReceivers.containsKey(id)) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) != id) return
                completionReceivers.remove(id, this)
                try { context.unregisterReceiver(this) } catch (_: Exception) {}
                completeDownload(context, manager, id)
            }
        }
        if (completionReceivers.putIfAbsent(id, receiver) != null) return
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        try {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter)
            }
        } catch (error: Exception) {
            completionReceivers.remove(id, receiver)
            throw error
        }
    }

    /** DownloadManager survives process death; reconcile its persisted ID on the next app launch. */
    private fun recoverDownload(context: Context) {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_DOWNLOAD_ID, -1L)
        if (id == -1L) return
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        try {
            manager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                if (!cursor.moveToFirst()) { clearDownload(context); return }
                when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                    DownloadManager.STATUS_SUCCESSFUL -> completeDownload(context, manager, id)
                    DownloadManager.STATUS_FAILED -> { clearDownload(context); manager.remove(id) }
                    DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING -> {
                        // Dynamic receivers are lost when Android kills the app process.
                        // Re-register on the next launch so an in-flight download can finish installation.
                        registerCompletionReceiver(context, manager, id)
                    }
                }
            }
        } catch (_: Exception) { clearDownload(context) }
    }

    private fun completeDownload(context: Context, manager: DownloadManager, id: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val expectedSha256 = prefs.getString(KEY_EXPECTED_SHA256, null)
        val uri = manager.getUriForDownloadedFile(id)
        clearDownload(context)
        if (uri == null) {
            showError(context, "The downloaded APK could not be found. Please retry.")
            return
        }
        if (expectedSha256.isNullOrBlank()) {
            manager.remove(id)
            showError(context, "PeopleHub couldn't verify this update's integrity. Please try again later.")
            return
        }
        try {
            val actualSha256 = context.contentResolver.openInputStream(uri)?.use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
            if (actualSha256 == null || !actualSha256.equals(expectedSha256, ignoreCase = true)) {
                manager.remove(id)
                showError(context, "The downloaded update failed its security check and was deleted. Please try again.")
                return
            }
            install(context, uri)
        } catch (_: Exception) {
            manager.remove(id)
            showError(context, "PeopleHub couldn't verify the downloaded update. Please try again.")
        }
    }

    private fun clearDownload(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_DOWNLOAD_ID)
            .remove(KEY_EXPECTED_SHA256)
            .apply()
    }

    /** Retry permission-gated staging only after the user returns from Android settings. */
    fun onHostResume(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_WAITING_FOR_INSTALL_PERMISSION, false)) return
        val saved = prefs.getString(KEY_PENDING_INSTALL_URI, null) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) return
        prefs.edit().putBoolean(KEY_WAITING_FOR_INSTALL_PERMISSION, false).apply()
        install(context, Uri.parse(saved))
    }

    private fun showPendingInstallRetry(context: Context, uri: Uri) {
        val activity = context as? Activity ?: return
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            AlertDialog.Builder(activity)
                .setTitle("Finish PeopleHub update")
                .setMessage("A verified update is already downloaded. Retry installation without downloading the APK again?")
                .setPositiveButton("Retry install") { _, _ -> install(activity, uri) }
                .setNegativeButton("Not now", null)
                .show()
        }
    }

    /**
     * Stage the verified APK in Android's PackageInstaller session.
     * Android owns the final approval/install UI; PeopleHub never attempts to bypass it.
     */
    private fun install(context: Context, uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_PENDING_INSTALL_URI, uri.toString())
                .putBoolean(KEY_WAITING_FOR_INSTALL_PERMISSION, true)
                .putBoolean(KEY_INSTALL_SESSION_PENDING, false)
                .apply()
            AlertDialog.Builder(context).setTitle("Allow APK installation")
                .setMessage("Allow PeopleHub to install its update. Android may still ask you to confirm the installation.")
                .setPositiveButton("Open settings") { _, _ ->
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                        data = Uri.parse("package:" + context.packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }.setNegativeButton("Cancel", null).show()
            return
        }

        var createdSessionId: Int? = null
        try {
            val packageInstaller = context.packageManager.packageInstaller
            val params = android.content.pm.PackageInstaller.SessionParams(
                android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                setAppPackageName(context.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Be explicit: Android must request user action when its policy requires it.
                    setRequireUserAction(android.content.pm.PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }
            val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            if (size > 0L) params.setSize(size)

            val sessionId = packageInstaller.createSession(params)
            createdSessionId = sessionId
            packageInstaller.openSession(sessionId).use { session ->
                context.contentResolver.openInputStream(uri)?.use { input ->
                    session.openWrite(APK_ASSET, 0, if (size > 0L) size else -1L).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                        session.fsync(output)
                    }
                } ?: throw IllegalStateException("Unable to open the verified APK content.")
                val callbackIntent = Intent(context, PackageInstallStatusReceiver::class.java)
                    .setAction(PackageInstallStatusReceiver.ACTION_INSTALL_STATUS)
                    .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, sessionId)
                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    callbackIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                session.commit(pendingIntent.intentSender)
            }
            // Retain the verified APK until PackageInstaller confirms success.
            // If the user cancels, Menu > Check for updates can retry without downloading again.
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_PENDING_INSTALL_URI, uri.toString())
                .putBoolean(KEY_WAITING_FOR_INSTALL_PERMISSION, false)
                .putBoolean(KEY_INSTALL_SESSION_PENDING, true)
                .apply()
        } catch (error: Exception) {
            createdSessionId?.let { sessionId ->
                try { context.packageManager.packageInstaller.abandonSession(sessionId) } catch (_: Exception) {}
            }
            android.util.Log.e("PeopleHubUpdater", "PackageInstaller staging/commit failed", error)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_PENDING_INSTALL_URI, uri.toString())
                .putBoolean(KEY_WAITING_FOR_INSTALL_PERMISSION, false)
                .putBoolean(KEY_INSTALL_SESSION_PENDING, false)
                .apply()
            showError(context, "Android couldn't start the in-app update session. The verified update is saved; use Menu > Check for updates to retry.")
        }
    }

    private fun showError(context: Context, message: String) {
        val activity = context as? Activity ?: return
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                AlertDialog.Builder(activity).setTitle("PeopleHub update")
                    .setMessage(message).setPositiveButton("OK", null).show()
            }
        }
    }
}
