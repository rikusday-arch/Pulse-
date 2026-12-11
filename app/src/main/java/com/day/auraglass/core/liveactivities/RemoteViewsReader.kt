package com.day.auraglass.core.liveactivities

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Some apps (Samsung Clock especially) draw their timer in a custom notification layout, so the
 * time isn't in the notification text. We inflate that layout off-screen exactly like the shade
 * does, and read the live Chronometer (its base and direction) plus any visible text.
 */
internal object RemoteViewsReader {
    class Found(val chronoBase: Long?, val countDown: Boolean, val chronoText: String?, val texts: List<String>)

    private class Cached(val stamp: String, val at: Long, val found: Found?)
    private val cache = HashMap<String, Cached>()

    /**
     * Inflating a layout is expensive and Samsung Clock re-posts every second, so the result is
     * reused until the notification's buttons/text change (pause, resume, lap…) or 20 s pass.
     */
    fun read(context: Context, sbn: StatusBarNotification): Found? {
        val n = sbn.notification
        val stamp = buildString {
            append(n.`when`).append('|')
            append(n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)).append('|')
            append(n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)).append('|')
            n.actions?.forEach { append(it.title).append(',') }
        }
        val now = android.os.SystemClock.elapsedRealtime()
        cache[sbn.key]?.let { if (it.stamp == stamp && now - it.at < 20_000L) return it.found }
        val found = inflateAndRead(context, sbn)
        if (cache.size > 16) cache.clear()
        cache[sbn.key] = Cached(stamp, now, found)
        return found
    }

    const val SAMSUNG_CHRONO = "android.ongoingActivityNoti.chronometerRemoteView"

    private fun inflateAndRead(context: Context, sbn: StatusBarNotification): Found? {
        val n = sbn.notification
        // One UI Live Notifications keep their running timer in a tiny layout of its own.
        val samsungChrono = runCatching {
            n.extras.getParcelable(SAMSUNG_CHRONO, android.widget.RemoteViews::class.java)
        }.getOrNull()
        @Suppress("DEPRECATION")
        val candidates = listOfNotNull(samsungChrono, n.contentView, n.bigContentView, n.headsUpContentView)
        for (rv in candidates) {
            val found = try {
                val root = rv.apply(context, FrameLayout(context))
                var base: Long? = null
                var down = false
                var chronoText: String? = null
                val texts = ArrayList<String>()
                fun walk(v: View) {
                    if (v.visibility != View.VISIBLE) return
                    when (v) {
                        is Chronometer -> {
                            base = v.base
                            down = v.isCountDown
                            chronoText = v.text?.toString()
                        }
                        is TextView -> v.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { texts += it }
                    }
                    if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
                }
                walk(root)
                Found(base, down, chronoText, texts)
            } catch (e: Exception) {
                null
            }
            if (found != null && (found.chronoBase != null || found.texts.isNotEmpty())) return found
        }
        return null
    }
}
