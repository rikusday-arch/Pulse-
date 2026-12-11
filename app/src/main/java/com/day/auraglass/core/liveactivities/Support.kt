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
    val all: String = listOf(title, text, big, sub).filter { it.isNotBlank() }.distinct().joinToString("  ")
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
