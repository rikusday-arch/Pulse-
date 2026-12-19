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
    enum class Theme { NONE, CHRISTMAS, NEWYEAR, VALENTINE, EASTER, HALLOWEEN, LUNAR, DIWALI }

    // Dates that move every year (lunar calendars), month is 1-based.
    private val LUNAR_NEW_YEAR = mapOf(2027 to (2 to 6), 2028 to (1 to 26), 2029 to (2 to 13), 2030 to (2 to 3), 2031 to (1 to 23), 2032 to (2 to 11))
    private val DIWALI = mapOf(2027 to (10 to 29), 2028 to (10 to 17), 2029 to (11 to 5), 2030 to (10 to 26), 2031 to (11 to 14), 2032 to (11 to 2))

    /** Easter Sunday (Gregorian, "anonymous" algorithm) as day of year. */
    private fun easterDayOfYear(year: Int): Int {
        val a = year % 19; val b = year / 100; val c = year % 100
        val d = b / 4; val e = b % 4; val f = (b + 8) / 25; val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30; val i = c / 4; val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7; val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31; val day = ((h + l - 7 * m + 114) % 31) + 1
        return Calendar.getInstance().apply { clear(); set(year, month - 1, day) }.get(Calendar.DAY_OF_YEAR)
    }

    private fun dayOfYear(year: Int, monthDay: Pair<Int, Int>?): Int? = monthDay?.let { (mo, d) ->
        Calendar.getInstance().apply { clear(); set(year, mo - 1, d) }.get(Calendar.DAY_OF_YEAR)
    }

    private const val REMOTE = "https://github.com/rikusday-arch/Pulse-/raw/main/config.json"
    @Volatile private var remote = "auto"
    @Volatile private var checkedAt = 0L

    fun current(): Theme {
        val forced = AuraSettings.config.value.styles["holiday"]
        if (forced == "off") return Theme.NONE
        Theme.entries.firstOrNull { it.name.equals(forced, true) && it != Theme.NONE }?.let { return it }   // try any one
        if (remote == "none") return Theme.NONE
        Theme.entries.firstOrNull { it.name.equals(remote, true) && it != Theme.NONE }?.let { return it }
        val cal = Calendar.getInstance()
        val m = cal.get(Calendar.MONTH)
        val d = cal.get(Calendar.DAY_OF_MONTH)
        return when {
            m == Calendar.DECEMBER && d in 20..30 -> Theme.CHRISTMAS
            m == Calendar.DECEMBER && d == 31 -> Theme.NEWYEAR
            m == Calendar.JANUARY && d in 1..2 -> Theme.NEWYEAR
            m == Calendar.FEBRUARY && d == 14 -> Theme.VALENTINE
            m == Calendar.OCTOBER && d in 30..31 -> Theme.HALLOWEEN
            else -> {
                val y = cal.get(Calendar.YEAR)
                val doy = cal.get(Calendar.DAY_OF_YEAR)
                val easter = easterDayOfYear(y)
                val lunar = dayOfYear(y, LUNAR_NEW_YEAR[y])
                val diwali = dayOfYear(y, DIWALI[y])
                when {
                    doy in (easter - 2)..(easter + 1) -> Theme.EASTER          // Good Friday – Easter Monday
                    lunar != null && doy in lunar..(lunar + 2) -> Theme.LUNAR
                    diwali != null && doy in (diwali - 1)..diwali -> Theme.DIWALI
                    else -> Theme.NONE
                }
            }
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
            theme == Theme.NEWYEAR -> Triple("Happy New Year", "${if (m == Calendar.JANUARY) cal.get(Calendar.YEAR) else cal.get(Calendar.YEAR) + 1}", "newyear")
            theme == Theme.VALENTINE -> Triple("Happy Valentine's Day", "♥", "valentine")
            theme == Theme.EASTER -> Triple("Happy Easter", "Easter", "easter")
            theme == Theme.HALLOWEEN -> Triple("Happy Halloween", "Boo!", "halloween")
            theme == Theme.LUNAR -> Triple("Happy Lunar New Year", "Gong Xi", "lunar")
            else -> Triple("Happy Diwali", "Diwali", "diwali")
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
