package com.day.auraglass.overlay

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityEvent
import com.day.auraglass.LiveIsland
import com.day.auraglass.core.liveactivities.ChargingAdapter
import com.day.auraglass.core.liveactivities.MediaAdapter
import com.day.auraglass.core.liveactivities.NotificationRouter
import com.day.auraglass.core.liveactivities.SystemEvents
import com.day.auraglass.settings.AuraSettings

/** Hosts the overlay window, the charging adapter and pinned reminders. */
class IslandAccessibilityService : AccessibilityService() {
    private var overlay: OverlayController? = null
    private var charging: ChargingAdapter? = null
    private var events: SystemEvents? = null
    private var signals: com.day.auraglass.core.liveactivities.LiveSignals? = null
    private var accessories: com.day.auraglass.core.liveactivities.AccessoryDetector? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        AuraSettings.init(this)
        LiveIsland.bind()
        // Update check in the background: a minute after start, then every hour (the checker
        // itself only goes online every 3 hours and notifies once per new version).
        main.removeCallbacks(updateTick)
        main.postDelayed(updateTick, 60_000L)
        main.removeCallbacks(healthTick)
        main.postDelayed(healthTick, 20_000L)
        overlay = OverlayController(this).also {
            it.start()
            OverlayController.current = it
        }
        charging = ChargingAdapter(this, LiveIsland.orchestrator).also { it.start() }
        events = SystemEvents(this, LiveIsland.orchestrator).also { runCatching { it.start() } }
        signals = com.day.auraglass.core.liveactivities.LiveSignals(this, LiveIsland.orchestrator).also { runCatching { it.start() } }
        accessories = com.day.auraglass.core.liveactivities.AccessoryDetector(this, LiveIsland.orchestrator) { name, color, type, on, detail ->
            runCatching { AccessoryRing.show(this, name, color, type, on, detail) }
        }.also { runCatching { it.start() } }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            overlay?.onForegroundPackage(pkg)
        }
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigChanged()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        tearDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        tearDown()
        super.onDestroy()
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val updateTick: Runnable = object : Runnable {
        override fun run() {
            runCatching { com.day.auraglass.studio.Updates.backgroundCheck(this@IslandAccessibilityService) }
            main.postDelayed(this, 60 * 60_000L)
        }
    }

    /** Finished Galaxy Watch workouts from Health Connect: checked every 2 minutes. */
    private val healthTick: Runnable = object : Runnable {
        override fun run() {
            runCatching { com.day.auraglass.core.liveactivities.HealthWorkouts.check(this@IslandAccessibilityService, LiveIsland.orchestrator) }
            main.postDelayed(this, 120_000L)
        }
    }

    private fun tearDown() {
        main.removeCallbacks(updateTick)
        main.removeCallbacks(healthTick)
        OverlayController.current = null
        overlay?.stop()
        overlay = null
        charging?.stop()
        charging = null
        events?.stop()
        events = null
        signals?.stop()
        signals = null
        accessories?.stop()
        accessories = null
    }
}

/** Feeds notifications and media sessions into the orchestrator. */
class IslandNotificationListener : NotificationListenerService() {
    private var media: MediaAdapter? = null
    private var router: NotificationRouter? = null

    /**
     * Hidden diagnostics (Settings → tap the version 5×): what each live notification contains
     * and which reader took it, so a broken app can be fixed from a pasted report.
     */
    fun diagnose(): String {
        val r = router ?: return "Notification access is off."
        val list = runCatching { activeNotifications?.toList() }.getOrNull().orEmpty()
            .sortedByDescending { (if ("oneconnect" in it.packageName || "smartthings" in it.packageName || "share" in it.packageName || "nearby" in it.packageName) 2 else 0) + (if (it.isOngoing) 1 else 0) }
        val sb = StringBuilder("Pulse diagnostics · ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}\n")
        sb.append(OverlayController.current?.debugLayout() ?: "Layout: overlay not running").append("\n")
        sb.append("\nRecent (newest first):\n").append(com.day.auraglass.core.liveactivities.NotifHistory.dump()).append("\n")
        val rank = android.service.notification.NotificationListenerService.Ranking()
        for (sbn in list) {
            val n = sbn.notification
            val e = n.extras
            val imp = if (currentRanking?.getRanking(sbn.key, rank) == true) rank.importance else -1
            sb.append("\n■ ").append(sbn.packageName)
            sb.append("\n ongoing=").append(sbn.isOngoing).append(" category=").append(n.category)
            sb.append(" template=").append(e.getString(android.app.Notification.EXTRA_TEMPLATE)?.substringAfterLast('$'))
            sb.append(" customView=").append(n.contentView != null || n.bigContentView != null)
            sb.append("\n title='").append(e.getCharSequence(android.app.Notification.EXTRA_TITLE)).append("'")
            sb.append(" text='").append(e.getCharSequence(android.app.Notification.EXTRA_TEXT)).append("'")
            e.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT)?.let { sb.append(" sub='").append(it).append("'") }
            e.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)?.let { sb.append(" big='").append(it).append("'") }
            val pm = e.getInt(android.app.Notification.EXTRA_PROGRESS_MAX, 0)
            if (pm > 0) sb.append(" progress=").append(e.getInt(android.app.Notification.EXTRA_PROGRESS, 0)).append("/").append(pm)
            if (e.getBoolean(android.app.Notification.EXTRA_SHOW_CHRONOMETER)) sb.append(" chrono countdown=").append(e.getBoolean(android.app.Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
            // Every extra key (Samsung Live Notifications hide the real content here).
            fun dump(b: android.os.Bundle?, indent: String, depth: Int) {
                if (b == null || depth > 3) return
                for (k in b.keySet().sorted()) {
                    if (k in setOf("android.appInfo", "android.reduced.images", "android.largeIcon", "android.icon")) continue
                    val v = runCatching { b.get(k) }.getOrNull()
                    val shown = when (v) {
                        null -> "null"
                        is android.os.Bundle -> "{bundle}"
                        is CharSequence -> "'" + v.toString().take(80) + "'"
                        is Array<*> -> v.take(6).joinToString(prefix = "[", postfix = "]") { it?.toString()?.take(40) ?: "null" }
                        is android.graphics.Bitmap, is android.graphics.drawable.Icon -> "(image)"
                        is android.os.Parcelable -> v.javaClass.simpleName
                        else -> v.toString().take(60)
                    }
                    sb.append("\n").append(indent).append(k).append(" = ").append(shown)
                    if (v is android.os.Bundle) dump(v, "$indent  ", depth + 1)
                }
            }
            if (sbn.isOngoing || "oneconnect" in sbn.packageName || "share" in sbn.packageName) dump(e, "   · ", 0)
            runCatching { com.day.auraglass.core.liveactivities.RemoteViewsReader.read(this, sbn) }.getOrNull()?.let { f ->
                if (f.texts.isNotEmpty()) sb.append("\n layout texts=").append(f.texts.take(8))
            }
            val (who, act) = runCatching { r.dryRun(sbn, imp) }.getOrElse { "error: ${it.message}" to null }
            sb.append("\n → ").append(who).append(act?.let { " · kind=${it.kind} title='${it.title}' sub='${it.subtitle}' trailing='${it.compactTrailing}'" } ?: "")
            sb.append('\n')
        }
        if (list.isEmpty()) sb.append("\n(no notifications right now)")
        return sb.toString()
    }

    companion object {
        /** The connected listener (same process), used by other parts of the app. */
        @Volatile
        var instance: IslandNotificationListener? = null
    }


    override fun onListenerConnected() {
        super.onListenerConnected()
        AuraSettings.init(this)
        LiveIsland.bind()
        val r = NotificationRouter(this, LiveIsland.orchestrator)
        router = r
        // Existing notifications: pick up live activities only (no pop-ups for old messages).
        runCatching { activeNotifications }.getOrNull()?.forEach { r.onPosted(it, android.app.NotificationManager.IMPORTANCE_MIN) }
        media = MediaAdapter(this, ComponentName(this, IslandNotificationListener::class.java), LiveIsland.orchestrator)
            .also { it.start() }
        instance = this
    }

    override fun onListenerDisconnected() {
        instance = null
        media?.stop()
        media = null
        router?.clear()
        router = null
        NotificationListenerService.requestRebind(ComponentName(this, IslandNotificationListener::class.java))
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val importance = try {
            val r = Ranking()
            if (currentRanking?.getRanking(sbn.key, r) == true) r.importance else android.app.NotificationManager.IMPORTANCE_DEFAULT
        } catch (e: RuntimeException) {
            android.app.NotificationManager.IMPORTANCE_DEFAULT
        }
        router?.onPosted(sbn, importance)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) router?.onRemoved(sbn)
    }
}
