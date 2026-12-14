package com.day.auraglass.core.liveactivities

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.service.notification.StatusBarNotification
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.IslandAction

internal const val GREEN = 0xFF30D158.toInt()
internal const val RED = 0xFFFF453A.toInt()
internal const val ORANGE = 0xFFFF9F0A.toInt()
internal const val BLUE = 0xFF0A84FF.toInt()
internal const val CYAN = 0xFF64D2FF.toInt()
internal const val PURPLE = 0xFFBF5AF2.toInt()
internal const val YELLOW = 0xFFFFD60A.toInt()

object PendingIntents {
    /** Fires a PendingIntent from the overlay, allowed to bring an activity to the front. */
    /**
     * Opens [pi]. With [from] + [bounds] the app "blooms" out of those exact on-screen bounds
     * (clip-reveal). Android may skip the reveal when launching from an overlay; it still opens.
     */
    fun send(context: Context, pi: PendingIntent?, from: android.view.View? = null, bounds: android.graphics.Rect? = null): Boolean {
        if (pi == null) return false
        return try {
            val base = if (from != null && bounds != null) {
                ActivityOptions.makeClipRevealAnimation(from, bounds.left, bounds.top, bounds.width(), bounds.height())
            } else {
                ActivityOptions.makeBasic()
            }
            val options = if (Build.VERSION.SDK_INT >= 34) {
                base
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    .toBundle()
            } else {
                base.toBundle()
            }
            pi.send(context, 0, null, null, null, null, options)
            true
        } catch (e: Exception) {
            false
        }
    }
}

/** Flattened text of a notification. */
internal class NotifText(sbn: StatusBarNotification) {
    private val extras = sbn.notification.extras
    val title: String = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
    val text: String = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
    val big: String = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
    val sub: String = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
    val body: String get() = big.ifBlank { text }
    /** For One UI Live Notifications the real words live in Samsung's extras. */
    val live: List<String> = if (title == "Ongoing Activity" || (title.isBlank() && text.isBlank())) SamsungLive.strings(sbn) else emptyList()
    val all: String = (listOf(title.takeIf { it != "Ongoing Activity" }.orEmpty(), text, big, sub) + live)
        .filter { it.isNotBlank() }.distinct().joinToString("  ")
}

/**
 * One UI "Live Notifications" (Now Bar): apps like SmartThings and Samsung Clock post a bare
 * "Ongoing Activity" notification and keep the real content in Samsung's own extras.
 * Collects every readable string from extras that aren't Android's standard ones.
 */
internal object SamsungLive {
    private val STANDARD = setOf(
        "android.title", "android.title.big", "android.text", "android.subText", "android.bigText", "android.summaryText",
        "android.infoText", "android.template", "android.appInfo", "android.showWhen", "android.reduced.images",
        "android.progress", "android.progressMax", "android.progressIndeterminate", "android.showChronometer",
        "android.chronometerCountDown", "android.mediaSession", "android.compactActions",
    )

    fun strings(sbn: StatusBarNotification): List<String> {
        val out = ArrayList<String>()
        collect(sbn.notification.extras, out, 0)
        return out.map { it.trim() }.filter { it.isNotBlank() && it.length < 120 && !it.contains("android.") && !it.startsWith("com.") }.distinct()
    }

    /** First number under a key mentioning progress (0..1), if Samsung put one there. */
    fun progress(sbn: StatusBarNotification): Float? {
        val e = sbn.notification.extras
        // Samsung's own key first: a percentage unless a max is given.
        val exact = e.getInt("android.ongoingActivityNoti.progress", -1)
        if (exact >= 0) {
            val mx = e.getInt("android.ongoingActivityNoti.progressMax", 100).takeIf { it > 0 } ?: 100
            return (exact.toFloat() / mx).coerceIn(0f, 1f)
        }
        var value: Int? = null
        var max: Int? = null
        fun walk(b: android.os.Bundle?, depth: Int) {
            if (b == null || depth > 3) return
            for (k in b.keySet()) {
                if (k in STANDARD) continue
                val v = runCatching { b.get(k) }.getOrNull()
                val lk = k.lowercase(java.util.Locale.US)
                if (v is Int && "progress" in lk) { if ("max" in lk) max = v else if (value == null) value = v }
                if (v is android.os.Bundle) walk(v, depth + 1)
            }
        }
        walk(sbn.notification.extras, 0)
        val m = max ?: 100
        return value?.let { if (m > 0) (it.toFloat() / m).coerceIn(0f, 1f) else null }
    }

    fun isLive(sbn: StatusBarNotification): Boolean {
        val e = sbn.notification.extras
        return e.keySet().any { "ongoingactivity" in it.lowercase(java.util.Locale.US) || "nowbar" in it.lowercase(java.util.Locale.US) } ||
            e.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Ongoing Activity"
    }

    private fun collect(b: android.os.Bundle?, out: MutableList<String>, depth: Int) {
        if (b == null || depth > 3) return
        for (k in b.keySet()) {
            if (depth == 0 && k in STANDARD) continue
            when (val v = runCatching { b.get(k) }.getOrNull()) {
                is CharSequence -> out += v.toString()
                is Array<*> -> v.forEach { if (it is CharSequence) out += it.toString() }
                is android.os.Bundle -> collect(v, out, depth + 1)
            }
        }
    }
}

internal val StatusBarNotification.isOngoingish: Boolean
    get() = isOngoing || (notification.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0

internal fun Notification.progressFraction(): Float? {
    val max = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
    val progress = extras.getInt(Notification.EXTRA_PROGRESS, 0)
    val indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
    return if (max > 0 && !indeterminate) (progress.toFloat() / max).coerceIn(0f, 1f) else null
}

internal fun Icon.renderBitmap(context: Context, size: Int): Bitmap? {
    val drawable = try { loadDrawable(context) } catch (e: RuntimeException) { null } ?: return null
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(canvas)
    return bmp
}

internal fun appLabel(context: Context, pkg: String): String = try {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
} catch (e: Exception) {
    pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
}

/** Notification buttons → island buttons, with glyphs chosen from the button text. */
internal fun mapActions(context: Context, n: Notification, limit: Int): List<IslandAction> {
    val app = context.applicationContext
    // Reply buttons need typed text, which the island can't collect: skip them.
    return n.actions.orEmpty().filter { it.actionIntent != null && it.remoteInputs.isNullOrEmpty() }.take(limit).mapIndexed { i, a ->
        val label = a.title?.toString().orEmpty()
        val l = label.lowercase()
        val (glyph, bg) = when {
            "answer" in l || "accept" in l -> Glyph.PHONE to GREEN
            "decline" in l || "reject" in l || "hang" in l || "end call" in l || l == "end" -> Glyph.CALL_END to RED
            "mute" in l -> Glyph.MIC to 0x33FFFFFF
            "speaker" in l -> Glyph.SPEAKER to 0x33FFFFFF
            "pause" in l -> Glyph.PAUSE to 0x33FFFFFF
            "resume" in l || "start" in l || "play" in l || "continue" in l -> Glyph.PLAY to 0x33FFFFFF
            "stop" in l || "cancel" in l || "dismiss" in l || "reset" in l || "delete" in l -> Glyph.CLOSE to 0x33FFFFFF
            "done" in l || "complete" in l || "mark" in l || "got it" in l -> Glyph.CHECK to 0x33FFFFFF
            "share" in l || "deel" in l || "send" in l || "stuur" in l -> Glyph.SHARE to 0x33FFFFFF
            "edit" in l || "bewerk" in l || "crop" in l || "markup" in l || "draw" in l -> Glyph.PEN to 0x33FFFFFF
            "copy" in l || "kopieer" in l -> Glyph.COPY to 0x33FFFFFF
            "lap" in l || "rondte" in l -> Glyph.TIMER to 0x33FFFFFF
            "snooze" in l || "sluimer" in l -> Glyph.BELL_OFF to 0x33FFFFFF
            "navigat" in l || "direction" in l || "route" in l -> Glyph.NAV to 0x33FFFFFF
            "message" in l || "text" in l || "chat" in l -> Glyph.CHAT to 0x33FFFFFF
            "call" in l || "bel" == l -> Glyph.PHONE to 0x33FFFFFF
            "download" in l || "install" in l || "update" in l -> Glyph.DOWNLOAD to 0x33FFFFFF
            "open" in l || "view" in l || "see" in l || "show" in l || "bekyk" in l -> Glyph.PLUS to 0x33FFFFFF
            else -> Glyph.DOT to 0x33FFFFFF
        }
        val pi = a.actionIntent
        IslandAction("n$i", glyph, label, Color.WHITE, bg) { PendingIntents.send(app, pi) }
    }
}

/** Chats and SMS: never parsed by the generic (any-app) adapters. */
internal val StatusBarNotification.isMessaging: Boolean
    get() = notification.category == Notification.CATEGORY_MESSAGE ||
        notification.category == Notification.CATEGORY_EMAIL ||
        notification.extras.containsKey(Notification.EXTRA_MESSAGES)
