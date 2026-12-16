package com.day.auraglass.studio

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app update check. The only network request Pulse makes: it reads a tiny JSON file from
 * the GitHub repository and compares its version code with the installed one.
 */
object Updates {
    /** github.com/…/raw/… follows the repository if it is ever renamed. */
    private const val MANIFEST = "https://github.com/rikusday-arch/Pulse-/raw/main/update.json"
    private const val PREFS = "pulse_updates"
    /** Opening the app re-checks after 15 minutes; the background check runs every 3 hours. */
    private const val EVERY_MS = 15 * 60 * 1000L
    private const val BACKGROUND_MS = 60 * 60 * 1000L       // at most once an hour
    private const val CHANNEL = "pulse_updates"
    private const val NOTIFY_ID = 7301

    class Info(val versionCode: Long, val versionName: String, val notes: String, val apk: String, val video: String = "")

    private fun installedCode(context: Context): Long =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }.getOrDefault(0L)

    /** Calls [done] on the main thread with the newer version, or null when up to date / offline. */
    fun check(context: Context, force: Boolean, done: (Info?) -> Unit) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val main = Handler(Looper.getMainLooper())
        if (!force && now - prefs.getLong("last", 0L) < EVERY_MS) {
            // Recently checked: reuse the stored answer without touching the network.
            main.post { done(cached(app)) }
            return
        }
        Thread {
            val info = runCatching { fetch() }.getOrNull()
            if (info != null) {
                prefs.edit()
                    .putLong("last", now)
                    .putLong("code", info.versionCode).putString("name", info.versionName)
                    .putString("notes", info.notes).putString("apk", info.apk)
                    .putString("video", info.video)
                    .apply()
            }
            val newer = info?.takeIf { it.versionCode > installedCode(app) }
            main.post { done(newer) }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Called from the always-running island service. At most every 3 hours it fetches the manifest
     * and, once per new version, posts a normal Android notification: "Pulse 4.5.1 is available".
     */
    fun backgroundCheck(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("bg", 0L) < BACKGROUND_MS) return
        prefs.edit().putLong("bg", now).apply()
        check(app, force = true) { info ->
            if (info == null) return@check
            if (prefs.getLong("notified", 0L) >= info.versionCode) return@check
            if (notify(app, info)) prefs.edit().putLong("notified", info.versionCode).apply()
        }
    }

    private fun notify(context: Context, info: Info): Boolean {
        val nm = context.getSystemService(android.app.NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        nm.createNotificationChannel(
            android.app.NotificationChannel(CHANNEL, "App updates", android.app.NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Tells you when a new version of Pulse is out" },
        )
        val open = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(info.apk))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = android.app.PendingIntent.getActivity(context, 0, open,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val n = android.app.Notification.Builder(context, CHANNEL)
            .setSmallIcon(context.resources.getIdentifier("ic_launcher_monochrome", "drawable", context.packageName).takeIf { it != 0 } ?: android.R.drawable.stat_sys_download_done)
            .setContentTitle(if (isMajor(context, info)) "Major update · Pulse ${info.versionName} is here" else "Pulse ${info.versionName} is available")
            .setContentText(info.notes.ifBlank { "Tap to download the update." })
            .setStyle(android.app.Notification.BigTextStyle().bigText(info.notes.ifBlank { "Tap to download the update." }))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .apply {
                // "Watch the video": the release video, when update.json has one.
                if (info.video.startsWith("http")) {
                    val watch = android.app.PendingIntent.getActivity(context, 1,
                        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(info.video)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
                    addAction(android.app.Notification.Action.Builder(null, "Watch the video", watch).build())
                    addAction(android.app.Notification.Action.Builder(null, "Download", pi).build())
                }
            }
            .build()
        return runCatching { nm.notify(NOTIFY_ID, n); true }.getOrDefault(false)
    }

    /** A new first number (4.x → 5.0) is a major update. */
    fun isMajor(context: Context, info: Info): Boolean {
        val installed = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
        return info.versionName.substringBefore('.') != installed.substringBefore('.')
    }

    /** The "what's new" video for the current release, set remotely in update.json ("video"). */
    fun video(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("video", null)?.takeIf { it.startsWith("http") }

    /** True when the stored video belongs to a newer release than the one installed. */
    fun videoIsNewer(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("code", 0L) > installedCode(context)

    private fun cached(context: Context): Info? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val code = p.getLong("code", 0L)
        if (code <= installedCode(context)) return null
        return Info(code, p.getString("name", "").orEmpty(), p.getString("notes", "").orEmpty(), p.getString("apk", "").orEmpty())
    }

    private fun fetch(): Info? {
        var url = URL(MANIFEST)
        repeat(5) {
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.setRequestProperty("Cache-Control", "no-cache")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: return null
                    url = URL(url, loc)
                    return@repeat
                }
                if (code != 200) return null
                val body = c.inputStream.bufferedReader().use { it.readText() }
                val j = JSONObject(body)
                return Info(j.getLong("versionCode"), j.optString("versionName"), j.optString("notes"), j.optString("apk"), j.optString("video"))
            } finally {
                c.disconnect()
            }
        }
        return null
    }
}
