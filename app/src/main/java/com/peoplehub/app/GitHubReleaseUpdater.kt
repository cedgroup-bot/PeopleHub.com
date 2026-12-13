package com.peoplehub.app

import android.app.AlertDialog
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** GitHub Releases APK updater. Release body must contain versionCode: N and mandatory: true|false. */
object GitHubReleaseUpdater {
    private const val RELEASE_API = "https://api.github.com/repos/cedgroup-bot/PeopleHub.com/releases/latest"
    private const val APK_ASSET = "PeopleHub.apk"
    private const val PREFS = "peoplehub_update_prefs"
    private const val KEY_DISMISSED = "dismissed_version"

    fun check(context: Context) {
        Thread {
            try {
                val connection = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "PeopleHub-Android-Updater")
                }
                val response = connection.inputStream.bufferedReader().use { it.readText() }
                connection.disconnect()
                val release = JSONObject(response)
                if (release.optBoolean("draft") || release.optBoolean("prerelease")) return@Thread
                val body = release.optString("body", "")
                val versionCode = Regex("(?im)^\\s*versionCode\\s*:\\s*(\\d+)\\s*$")
                    .find(body)?.groupValues?.get(1)?.toIntOrNull() ?: return@Thread
                val mandatory = Regex("(?im)^\\s*mandatory\\s*:\\s*true\\s*$").containsMatchIn(body)
                @Suppress("DEPRECATION")
                val currentCode = context.packageManager.getPackageInfo(context.packageName, 0).versionCode
                if (versionCode <= currentCode) return@Thread
                if (!mandatory && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getInt(KEY_DISMISSED, -1) == versionCode) return@Thread
                val assets = release.optJSONArray("assets") ?: return@Thread
                var apkUrl: String? = null
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    if (asset.optString("name") == APK_ASSET) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
                val url = apkUrl?.takeIf { it.startsWith("https://") } ?: return@Thread
                val title = release.optString("name").ifBlank { release.optString("tag_name") }
                val notes = body.substringBefore("versionCode:").trim()
                (context as? android.app.Activity)?.runOnUiThread {
                    showUpdate(context, versionCode, title, notes, mandatory, url)
                }
            } catch (_: Exception) {
                // Network failures must never prevent the app from launching.
            }
        }.start()
    }

    private fun showUpdate(context: Context, code: Int, title: String, notes: String, mandatory: Boolean, url: String) {
        if ((context as? android.app.Activity)?.isFinishing == true) return
        val message = "New PeopleHub version: $title" +
            (if (notes.isNotBlank()) "\\n\\n$notes" else "") +
            "\\n\\nDownload the update from the official PeopleHub GitHub Release."
        val dialog = AlertDialog.Builder(context)
            .setTitle(if (mandatory) "Required PeopleHub update" else "Update PeopleHub")
            .setMessage(message)
            .setPositiveButton("Update now") { _, _ -> download(context, url) }
        if (mandatory) {
            dialog.setCancelable(false)
        } else {
            dialog.setNegativeButton("Remind me later", null)
            dialog.setNeutralButton("Skip this version") { _, _ ->
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putInt(KEY_DISMISSED, code).apply()
            }
        }
        dialog.show()
    }

    private fun download(context: Context, apkUrl: String) {
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(Uri.parse(apkUrl))
            .setTitle("PeopleHub update")
            .setDescription("Downloading latest APK")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, APK_ASSET)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
        val id = manager.enqueue(request)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) != id) return
                try { context.unregisterReceiver(this) } catch (_: Exception) {}
                manager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                    if (!cursor.moveToFirst() ||
                        cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) != DownloadManager.STATUS_SUCCESSFUL) {
                        showError(context, "Download failed. Please retry.")
                        return
                    }
                }
                val uri = manager.getUriForDownloadedFile(id)
                if (uri == null) showError(context, "The downloaded APK could not be located.")
                else install(context, uri)
            }
        }
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        AlertDialog.Builder(context).setTitle("Downloading update")
            .setMessage("The download runs in Android's download manager. A notification appears when it finishes.")
            .setPositiveButton("OK", null).show()
    }

    private fun install(context: Context, uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(context).setTitle("Allow APK installation")
                .setMessage("Android needs permission to install PeopleHub updates from this app.")
                .setPositiveButton("Open settings") { _, _ ->
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")))
                }.setNegativeButton("Cancel", null).show()
            return
        }
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Exception) {
            showError(context, "Android could not launch the package installer.")
        }
    }

    private fun showError(context: Context, text: String) {
        (context as? android.app.Activity)?.runOnUiThread {
            AlertDialog.Builder(context).setTitle("PeopleHub update").setMessage(text)
                .setPositiveButton("OK", null).show()
        }
    }
}
