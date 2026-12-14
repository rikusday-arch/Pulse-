package com.day.auraglass.overlay

import android.content.Context
import android.os.SystemClock
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.LiveActivity
import com.day.auraglass.settings.AuraSettings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

/**
 * Holiday themes that switch themselves on and off by the phone's date — nothing to download:
 *   Christmas  20–30 December
 *   New Year   31 December – 2 January
 * A tiny theme.json on GitHub can also force a theme ("christmas", "newyear", "none") or leave it on
 * "auto", so future holidays can be switched remotely without a new version.
 */
object Season {
    enum class Theme { NONE, CHRISTMAS, NEWYEAR }

    private const val REMOTE = "https://github.com/rikusday-arch/Pulse-/raw/main/config.json"
    @Volatile private var remote = "auto"
    @Volatile private var checkedAt = 0L

    fun current(): Theme {
        when (AuraSettings.config.value.styles["holiday"]) {
            "off" -> return Theme.NONE
            "christmas" -> return Theme.CHRISTMAS      // try it any day
            "newyear" -> return Theme.NEWYEAR
        }
        when (remote) {
            "christmas" -> return Theme.CHRISTMAS
            "newyear" -> return Theme.NEWYEAR
            "none" -> return Theme.NONE
        }
        val cal = Calendar.getInstance()
        val m = cal.get(Calendar.MONTH)
        val d = cal.get(Calendar.DAY_OF_MONTH)
        return when {
            m == Calendar.DECEMBER && d in 20..30 -> Theme.CHRISTMAS
            m == Calendar.DECEMBER && d == 31 -> Theme.NEWYEAR
            m == Calendar.JANUARY && d in 1..2 -> Theme.NEWYEAR
            else -> Theme.NONE
        }
    }

    /** Fetch theme.json at most every 3 hours (off the main thread). */
    fun refreshRemote(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (checkedAt != 0L && now - checkedAt < 3 * 60 * 60_000L) return
        checkedAt = now
        val prefs = context.applicationContext.getSharedPreferences("pulse_season", Context.MODE_PRIVATE)
        remote = prefs.getString("remote", "auto") ?: "auto"
        Thread {
            runCatching {
                var url = URL(REMOTE)
                repeat(5) {
                    val c = url.openConnection() as HttpURLConnection
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 8000
                    c.readTimeout = 8000
                    try {
                        val code = c.responseCode
                        if (code in 300..399) { url = URL(url, c.getHeaderField("Location") ?: return@runCatching); return@repeat }
                        if (code != 200) return@runCatching
                        val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                        val v = j.optString("theme", "auto").lowercase()
                        remote = v
                        prefs.edit().putString("remote", v).apply()
                        return@runCatching
                    } finally { c.disconnect() }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Once a day, on the first unlock: a short festive moment in the island —
     * "5 days to Christmas", "Merry Christmas", "New Year in 3h 12m", "Happy New Year 2027".
     */
    fun maybeGreet(context: Context, orchestrator: ActivityOrchestrator) {
        val theme = current()
        if (theme == Theme.NONE) return
        val cal = Calendar.getInstance()
        val day = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        val prefs = context.applicationContext.getSharedPreferences("pulse_season", Context.MODE_PRIVATE)
        if (prefs.getInt("greeted", 0) == day) return
        prefs.edit().putInt("greeted", day).apply()
        val m = cal.get(Calendar.MONTH)
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val (title, trailing, variant) = when {
            theme == Theme.CHRISTMAS && m == Calendar.DECEMBER && d < 25 -> Triple("Christmas is coming", "${25 - d} day${if (25 - d == 1) "" else "s"}", "xmas")
            theme == Theme.CHRISTMAS -> Triple("Merry Christmas", "🎄", "xmas")
            m == Calendar.DECEMBER && d == 31 -> {
                val minsLeft = (24 * 60) - (cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE))
                Triple("New Year in", if (minsLeft >= 60) "${minsLeft / 60}h ${minsLeft % 60}m" else "$minsLeft min", "newyear")
            }
            else -> Triple("Happy New Year", "${if (m == Calendar.JANUARY) cal.get(Calendar.YEAR) else cal.get(Calendar.YEAR) + 1}", "newyear")
        }
        orchestrator.upsert(
            LiveActivity(
                id = "season", kind = ActivityKind.SYSTEM_EVENT, glyph = Glyph.SPARK, title = title,
                compactTrailing = trailing, variant = variant, accent = 0xFFFFFFFF.toInt(),
                announceKey = "season:$day", autoDismissAtElapsed = SystemClock.elapsedRealtime() + 4_500L,
            ),
        )
    }
}
