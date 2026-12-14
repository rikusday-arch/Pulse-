package com.day.auraglass.core.liveactivities

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ArtStyle
import com.day.auraglass.core.orchestrator.LiveActivity
import java.util.Calendar
import java.util.Locale

private val CI = setOf(RegexOption.IGNORE_CASE)

/**
 * Screenshot taken: the thumbnail drops into the island for a few seconds with Share / Edit,
 * straight from One UI's (or Android's) "Screenshot saved" notification.
 */
object ScreenshotParser : NotificationParser {
    private val WORDS = Regex("""screenshot|skermskoot|video saved|recording saved""", CI)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val pkg = sbn.packageName
        val n = sbn.notification
        val t = NotifText(sbn)
        val known = "smartcapture" in pkg || pkg == "com.android.systemui" || "screenshot" in pkg
        if (!known || !WORDS.containsMatchIn(t.title + " " + t.text)) return null
        if (sbn.isOngoingish) return null
        @Suppress("DEPRECATION")
        val pic = (n.extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap::class.java))
            ?: n.getLargeIcon()?.renderBitmap(context, 256)
        return LiveActivity(
            id = "shot:${sbn.key}",
            kind = ActivityKind.SYSTEM_EVENT,
            glyph = Glyph.SCREENSHOT,
            title = if (Regex("""video|recording""", CI).containsMatchIn(t.title)) "Recording saved" else "Screenshot saved",
            subtitle = "Tap to view",
            compactTrailing = "Saved",
            art = pic,
            artStyle = ArtStyle.COVER,
            actions = mapActions(context, n, 3),
            variant = "shot",
            sourcePackage = pkg,
            contentIntent = n.contentIntent,
            announceKey = "shot:${sbn.postTime}",
            autoDismissAtElapsed = SystemClock.elapsedRealtime() + 7_000L,
        )
    }
}

/**
 * Loadshedding (EskomSePush and similar alerts): "Loadshedding in 14 min" with a draining ring,
 * the stage and the slot. When power goes off it shows how long until it's back.
 */
object LoadsheddingParser : NotificationParser {
    private val WORDS = Regex("""load ?-?shedding|beurtkrag|stage \d|outage""", CI)
    private val STAGE = Regex("""stage\s?(\d)""", CI)
    private val IN_MIN = Regex("""in\s+(\d{1,3})\s?(?:min|minutes|mins)""", CI)
    private val IN_HR = Regex("""in\s+(\d{1,2})\s?(?:h|hr|hour)s?""", CI)
    private val SLOT = Regex("""(\d{1,2}:\d{2})\s?(?:-|–|to|tot)\s?(\d{1,2}:\d{2})""", CI)
    private val UNTIL = Regex("""until\s+(\d{1,2}:\d{2})""", CI)
    private val ACTIVE = Regex("""\b(?:now|started|has begun|in progress|power is off|currently)\b""", CI)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val pkg = sbn.packageName.lowercase(Locale.US)
        val t = NotifText(sbn)
        val app = "eskomsepush" in pkg || "esp" == pkg.substringAfterLast('.') || "loadshed" in pkg || "eskom" in pkg
        if (!app && !(WORDS.containsMatchIn(t.all) && Regex("""load ?-?shedding|beurtkrag""", CI).containsMatchIn(t.all))) return null
        if (sbn.isMessaging) return null
        val now = SystemClock.elapsedRealtime()
        val stage = STAGE.find(t.all)?.groupValues?.get(1)
        val slot = SLOT.find(t.all)
        val active = ACTIVE.containsMatchIn(t.all)
        // Minutes until it starts (or until power is back, if it's on now).
        val mins: Long? = IN_MIN.find(t.all)?.groupValues?.get(1)?.toLongOrNull()
            ?: IN_HR.find(t.all)?.groupValues?.get(1)?.toLongOrNull()?.times(60)
            ?: run {
                val target = if (active) (UNTIL.find(t.all)?.groupValues?.get(1) ?: slot?.groupValues?.get(2)) else slot?.groupValues?.get(1)
                target?.let { minutesUntil(it) }
            }
        if (mins == null && stage == null) return null
        val end = mins?.let { now + it * 60_000L }
        val total = if (active) 150L * 60_000L else 60L * 60_000L
        return LiveActivity(
            id = "loadshedding",
            kind = ActivityKind.TIMER,
            glyph = Glyph.BOLT,
            title = if (active) "Loadshedding now" else "Loadshedding",
            subtitle = listOfNotNull(stage?.let { "Stage $it" }, slot?.let { "${it.groupValues[1]}–${it.groupValues[2]}" }).joinToString(" · ")
                .ifBlank { appLabel(context, sbn.packageName) },
            compactTrailing = if (end == null) stage?.let { "Stage $it" }.orEmpty() else "",
            countdownEndElapsed = end,
            countdownTotalMs = total,
            accent = ORANGE,
            accent2 = YELLOW,
            urgent = mins != null && mins <= 5,
            variant = if (active) "loadshedding-on" else "loadshedding",
            sourcePackage = sbn.packageName,
            contentIntent = sbn.notification.contentIntent,
            announceKey = "ls:$stage:${slot?.value}:$active",
            autoDismissAtElapsed = (end ?: now) + 5 * 60_000L,
        )
    }

    private fun minutesUntil(hhmm: String): Long? {
        val (h, m) = hhmm.split(':').map { it.toIntOrNull() ?: return null }
        val cal = Calendar.getInstance()
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        var diff = h * 60 + m - nowMin
        if (diff < -5) diff += 24 * 60
        return diff.coerceAtLeast(0).toLong()
    }
}

/** Mobile hotspot: how many devices are connected; a new one joining pops in. */
object HotspotParser : NotificationParser {
    private val COUNT = Regex("""(\d{1,2})\s+(?:connected\s+)?(?:devices?|toestelle?)(?:\s+connected)?""", CI)
    private val WORDS = Regex("""hotspot|tethering|warmkol""", CI)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val pkg = sbn.packageName
        val t = NotifText(sbn)
        val system = pkg == "com.android.settings" || "hotspot" in pkg || "tether" in pkg || pkg == "com.android.systemui" ||
            pkg == "com.samsung.android.net.wifi.wifiguider" || pkg == "com.android.networkstack.tethering"
        if (!system || !WORDS.containsMatchIn(t.all)) return null
        val count = COUNT.find(t.all)?.groupValues?.get(1)?.toIntOrNull()
            ?: if (Regex("""no devices|0 devices|geen toestelle""", CI).containsMatchIn(t.all)) 0 else null
        return LiveActivity(
            id = "hotspot",
            kind = ActivityKind.CAST,
            glyph = Glyph.HOTSPOT,
            title = "Mobile hotspot",
            subtitle = when (count) {
                null -> "On"
                0 -> "No devices connected"
                1 -> "1 device connected"
                else -> "$count devices connected"
            },
            compactTrailing = count?.toString() ?: "On",
            variant = "hotspot",
            accent = CYAN,
            sourcePackage = pkg,
            contentIntent = sbn.notification.contentIntent,
            announceKey = "hs:$count",
        )
    }
}

/** Galaxy AI Live Translate / Interpreter running: a live two-language moment. */
object TranslateParser : NotificationParser {
    private val WORDS = Regex("""live translate|interpreter|real-?time translation|regstreekse vertaling""", CI)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val pkg = sbn.packageName.lowercase(Locale.US)
        val t = NotifText(sbn)
        val app = "livetranslat" in pkg || "interpreter" in pkg || "translation" in pkg
        if (!(app || WORDS.containsMatchIn(t.title + " " + t.text))) return null
        if (!sbn.isOngoingish) return null
        val pair = Regex("""([A-Z][a-z]+)\s?(?:→|->|to|↔)\s?([A-Z][a-z]+)""").find(t.all)
        return LiveActivity(
            id = "translate:${sbn.packageName}",
            kind = ActivityKind.CAST,
            glyph = Glyph.CHAT,
            title = if ("interpreter" in t.all.lowercase(Locale.US)) "Interpreter" else "Live Translate",
            subtitle = pair?.let { "${it.groupValues[1]} ↔ ${it.groupValues[2]}" } ?: "Translating live",
            compactTrailing = "Live",
            variant = "translate",
            accent = PURPLE,
            actions = mapActions(context, sbn.notification, 2),
            sourcePackage = sbn.packageName,
            contentIntent = sbn.notification.contentIntent,
        )
    }
}
