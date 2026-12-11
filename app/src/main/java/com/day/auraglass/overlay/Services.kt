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

    override fun onServiceConnected() {
        super.onServiceConnected()
        AuraSettings.init(this)
        LiveIsland.bind()
        overlay = OverlayController(this).also {
            it.start()
            OverlayController.current = it
        }
        charging = ChargingAdapter(this, LiveIsland.orchestrator).also { it.start() }
        events = SystemEvents(this, LiveIsland.orchestrator).also { runCatching { it.start() } }
        signals = com.day.auraglass.core.liveactivities.LiveSignals(this, LiveIsland.orchestrator).also { runCatching { it.start() } }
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

    private fun tearDown() {
        OverlayController.current = null
        overlay?.stop()
        overlay = null
        charging?.stop()
        charging = null
        events?.stop()
        events = null
        signals?.stop()
        signals = null
    }
}

/** Feeds notifications and media sessions into the orchestrator. */
class IslandNotificationListener : NotificationListenerService() {
    private var media: MediaAdapter? = null
    private var router: NotificationRouter? = null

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
