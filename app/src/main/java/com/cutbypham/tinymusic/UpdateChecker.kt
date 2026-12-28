package com.cutbypham.tinymusic

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object UpdateChecker {
    private const val PREFS = "tinymusic_prefs"
    private const val KEY_LAST_CHECK = "update_last_check_ms"
    private const val KEY_NOTIFIED_TAG = "update_notified_tag"
    private const val CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours
    private const val CHANNEL_ID = "tinymusic_updates"
    private const val NOTIF_ID = 202
    private const val API_URL = "https://api.github.com/repos/cutbypham/tiny-music/releases/latest"

    private val executor = Executors.newSingleThreadExecutor()

    fun checkAsync(context: Context, force: Boolean = false) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL_MS) {
            return
        }

        executor.execute {
            try {
                val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "tiny-music-android")
                }

                val code = conn.responseCode
                if (code != HttpURLConnection.HTTP_OK) {
                    conn.disconnect()
                    return@execute
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                prefs.edit().putLong(KEY_LAST_CHECK, now).apply()

                val json = JSONObject(body)
                val tag = json.optString("tag_name", "").trim()
                val htmlUrl = json.optString("html_url", "https://github.com/cutbypham/tiny-music/releases/latest")
                if (tag.isEmpty()) return@execute

                val current = getCurrentVersionName(appCtx)
                if (!isNewerVersion(tag, current)) return@execute

                val alreadyNotified = prefs.getString(KEY_NOTIFIED_TAG, "")
                if (!force && alreadyNotified == tag) return@execute

                prefs.edit().putString(KEY_NOTIFIED_TAG, tag).apply()
                postUpdateNotification(appCtx, tag, htmlUrl)
            } catch (_: Throwable) {
                // Silent fail when offline or rate-limited.
            }
        }
    }

    private fun getCurrentVersionName(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.0.0"
        } catch (_: Throwable) {
            "0.0.0"
        }
    }

    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val r = parseParts(remoteTag)
        val c = parseParts(currentVersion)
        val maxLen = maxOf(r.size, c.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun parseParts(version: String): List<Int> {
        return version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .split('.')
            .map { it.toIntOrNull() ?: 0 }
    }

    private fun postUpdateNotification(context: Context, tag: String, releaseUrl: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Updates",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "New tiny-music GitHub releases"
            }
            nm.createNotificationChannel(ch)
        }

        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(releaseUrl))
        val pending = PendingIntent.getActivity(
            context,
            NOTIF_ID,
            viewIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("tiny-music $tag available")
            .setContentText("Tap to download the latest GitHub release")
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setColor(0xFF000000.toInt())
            .build()

        nm.notify(NOTIF_ID, notif)
    }
}
