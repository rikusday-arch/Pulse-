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
    private const val EVERY_MS = 6 * 60 * 60 * 1000L

    class Info(val versionCode: Long, val versionName: String, val notes: String, val apk: String)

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
                    .apply()
            }
            val newer = info?.takeIf { it.versionCode > installedCode(app) }
            main.post { done(newer) }
        }.apply { isDaemon = true }.start()
    }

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
                return Info(j.getLong("versionCode"), j.optString("versionName"), j.optString("notes"), j.optString("apk"))
            } finally {
                c.disconnect()
            }
        }
        return null
    }
}
