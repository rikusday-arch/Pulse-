package com.day.auraglass.core.liveactivities

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.LiveActivity

/**
 * Short iPhone-style system flashes in the island:
 *  • Silent / Vibrate / Ring when the ringer mode changes
 *  • Bluetooth device connected / disconnected (Galaxy Buds, watch, car) with battery when known
 *  • Low battery at 20 % and 10 %
 */
class SystemEvents(context: Context, private val orchestrator: ActivityOrchestrator) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var registered = false
    private var lastRinger = -1
    private var lowWarned = 101
    private val clear = Runnable { orchestrator.remove(ID) }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try {
                when (i.action) {
                    AudioManager.RINGER_MODE_CHANGED_ACTION -> onRinger(i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1))
                    BluetoothDevice.ACTION_ACL_CONNECTED -> onBluetooth(i, connected = true)
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> onBluetooth(i, connected = false)
                    BATTERY_LEVEL_CHANGED -> onBudsBattery(i)
                    Intent.ACTION_BATTERY_CHANGED -> onBattery(i)
                    android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> onDnd()
                    Intent.ACTION_AIRPLANE_MODE_CHANGED -> onAirplane(i.getBooleanExtra("state", false))
                    android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> onPowerSave()
                    AudioManager.ACTION_HEADSET_PLUG -> onHeadset(i)
                    PEN_INSERT -> onPen(i.getBooleanExtra("penInsert", true))
                }
            } catch (e: RuntimeException) {
                // Never let a system broadcast crash the island.
            }
        }
    }

    fun start() {
        if (registered) return
        val f = IntentFilter().apply {
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BATTERY_LEVEL_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction(PEN_INSERT)                       // Samsung S Pen out / back in its slot
        }
        startedAt = android.os.SystemClock.elapsedRealtime()
        app.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED)
        registered = true
        lastRinger = app.getSystemService(AudioManager::class.java)?.ringerMode ?: -1
        lastDnd = app.getSystemService(android.app.NotificationManager::class.java)?.currentInterruptionFilter ?: -1
        lastSaver = app.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode
    }

    fun stop() {
        if (!registered) return
        runCatching { app.unregisterReceiver(receiver) }
        registered = false
        handler.removeCallbacks(clear)
        handler.removeCallbacks(hotspotPoll)
        orchestrator.remove(ID)
    }

    private fun flash(a: LiveActivity, ms: Long) {
        orchestrator.upsert(a)
        handler.removeCallbacks(clear)
        handler.postDelayed(clear, ms)
    }

    private fun onRinger(mode: Int) {
        if (mode == lastRinger || mode < 0) return
        lastRinger = mode
        when (mode) {
            AudioManager.RINGER_MODE_SILENT -> pill("silent", Glyph.BELL_OFF, "Silent", RED, HOLD)
            AudioManager.RINGER_MODE_VIBRATE -> pill("vibrate", Glyph.VIBRATE, "Vibrate", ORANGE, HOLD)
            else -> pill("ring", Glyph.BELL, "Ring", 0xFFFFFFFF.toInt(), HOLD)
        }
    }

    private var lastDnd = -1
    private var lastSaver: Boolean? = null
    private var headsetSticky = true

    /**
     * Wordless event: the island plays a little animation for [variant] (plane flying, bell
     * swinging, radio waves…) instead of spelling out what happened.
     */
    private fun pill(variant: String, glyph: Glyph, label: String, color: Int, ms: Long) = flash(
        LiveActivity(
            id = ID, kind = ActivityKind.SYSTEM_EVENT, glyph = glyph,
            title = label, compactTrailing = "", accent = color, accent2 = color,
            variant = variant, announceKey = "$variant:${android.os.SystemClock.elapsedRealtime()}",
        ),
        ms,
    )

    /** Focus / Do Not Disturb on or off (like iOS Focus changes). */
    private fun onDnd() {
        val f = app.getSystemService(android.app.NotificationManager::class.java)?.currentInterruptionFilter ?: return
        if (f == lastDnd) return
        lastDnd = f
        val on = f != android.app.NotificationManager.INTERRUPTION_FILTER_ALL
        pill(if (on) "dnd-on" else "dnd-off", Glyph.MOON, if (on) "Do Not Disturb" else "DND off", if (on) 0xFF5E5CE6.toInt() else 0xFF8E8E93.toInt(), HOLD)
    }

    private fun onAirplane(on: Boolean) =
        pill(if (on) "air-on" else "air-off", Glyph.PLANE, if (on) "Airplane mode" else "Airplane off", if (on) ORANGE else 0xFF8E8E93.toInt(), HOLD)

    private fun onPowerSave() {
        val on = app.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode ?: return
        if (on == lastSaver) return
        lastSaver = on
        pill(if (on) "saver-on" else "saver-off", Glyph.BOLT, if (on) "Power saving" else "Power saving off", if (on) YELLOW else 0xFF8E8E93.toInt(), HOLD)
    }

    private fun onHeadset(i: Intent) {
        if (headsetSticky) { headsetSticky = false; return }   // first delivery is the current state
        val plugged = i.getIntExtra("state", 0) == 1
        if (!plugged) return
        pill("headset", Glyph.OUTPUT, "Headphones", 0xFFFFFFFF.toInt(), HOLD)
    }

    private fun onHotspot(state: Int) {
        // 13 = WIFI_AP_STATE_ENABLED, 11 = DISABLED (often not delivered to apps on One UI)
        when (state) {
            13 -> hotspotChanged(true)
            11 -> hotspotChanged(false)
        }
    }

    // One UI doesn't send the hotspot broadcast to normal apps, so also watch for the hotspot's
    // own network interface (swlan0 / ap0 / softap…) coming up with an address.
    private var hotspotOn: Boolean? = null
    private val hotspotPoll = object : Runnable {
        override fun run() {
            hotspotChanged(hotspotInterfaceUp())
            val awake = app.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
            handler.postDelayed(this, if (awake) 2_500L else 15_000L)
        }
    }

    private fun hotspotChanged(on: Boolean) {
        val was = hotspotOn
        hotspotOn = on
        if (was == null || was == on) return               // first reading is the current state: stay quiet
        if (on) pill("hotspot-on", Glyph.HOTSPOT, "Hotspot on", GREEN, HOLD)
        else pill("hotspot-off", Glyph.HOTSPOT, "Hotspot off", 0xFF8E8E93.toInt(), HOLD)
    }

    private fun hotspotInterfaceUp(): Boolean = try {
        val all = java.net.NetworkInterface.getNetworkInterfaces()
        var found = false
        while (all != null && all.hasMoreElements()) {
            val n = all.nextElement()
            val name = n.name.lowercase(java.util.Locale.US)
            if (!AP_NAME.matches(name)) continue
            if (!n.isUp) continue
            val addrs = n.inetAddresses
            while (addrs.hasMoreElements()) {
                if (addrs.nextElement() is java.net.Inet4Address) { found = true; break }
            }
            if (found) break
        }
        found
    } catch (e: Exception) {
        hotspotOn ?: false
    }


    private fun deviceName(i: Intent): String {
        val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        return try { d?.alias ?: d?.name } catch (e: SecurityException) { null } ?: "Bluetooth device"
    }

    private val lastShown = HashMap<String, Long>()

    /** Buds that just connected (case opened) and when: their first battery report becomes a ring. */
    private var budsJustConnected: String? = null
    private var budsConnectedAt = 0L
    private var watchLostAt = HashMap<String, Long>()

    private fun onBluetooth(i: Intent, connected: Boolean) {
        if (!com.day.auraglass.settings.AuraSettings.config.value.bluetoothPopups) return
        val device = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        val major = try { device?.bluetoothClass?.majorDeviceClass } catch (e: SecurityException) { null }
        if (major == android.bluetooth.BluetoothClass.Device.Major.WEARABLE) {
            onWatch(i, connected)
            return
        }
        if (!connected) return                                   // no disconnect pop-ups for audio
        // Audio gear only (Buds, headphones, speakers, car) — never phones or PCs.
        if (major != android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO) return
        val name = deviceName(i)
        budsJustConnected = name
        budsConnectedAt = android.os.SystemClock.elapsedRealtime()
        val now = android.os.SystemClock.elapsedRealtime()
        val last = lastShown[name]
        if (last != null && now - last < 15 * 60_000L) return    // reconnect storms stay quiet
        lastShown[name] = now
        flash(
            LiveActivity(
                id = ID, kind = ActivityKind.SYSTEM_EVENT, glyph = if (name.contains("bud", true)) Glyph.OUTPUT else Glyph.BLUETOOTH,
                title = name, subtitle = "Connected",
                compactTrailing = "", variant = "bt",
                accent = BLUE, accent2 = CYAN,
                announceKey = "bt:$budsConnectedAt",
            ),
            HOLD,
        )
    }

    private var startedAt = 0L
    private var lastPen: Boolean? = null

    /** S Pen pulled out or clicked home: a short wordless moment. */
    private fun onPen(inserted: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        val changed = lastPen != null && lastPen != inserted
        lastPen = inserted
        if (now - startedAt < 2_000L || !changed) return      // sticky replay on start
        val awake = app.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: false
        if (!awake) return
        flash(
            LiveActivity(
                id = ID, kind = ActivityKind.SYSTEM_EVENT, glyph = Glyph.PEN,
                title = "S Pen", subtitle = if (inserted) "Attached" else "Detached", compactTrailing = "",
                variant = if (inserted) "pen-in" else "pen-out",
                accent = 0xFFFFFFFF.toInt(), announceKey = "pen:$now",
            ),
            2_600L,
        )
    }

    /** Watch link dropped while the phone is in use: a quiet "left behind?" nudge. */
    private fun onWatch(i: Intent, connected: Boolean) {
        val name = deviceName(i)
        val now = android.os.SystemClock.elapsedRealtime()
        if (connected) return
        val awake = app.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: false
        if (!awake) return
        val last = watchLostAt[name]
        if (last != null && now - last < 10 * 60_000L) return
        watchLostAt[name] = now
        flash(
            LiveActivity(
                id = ID, kind = ActivityKind.SYSTEM_EVENT, glyph = Glyph.WATCH,
                title = name, subtitle = "Disconnected", compactTrailing = "", variant = "watch-off",
                accent = 0xFFFFFFFF.toInt(), announceKey = "watch:$now",
            ),
            HOLD,
        )
    }

    private fun onBudsBattery(i: Intent) {
        val level = i.getIntExtra(EXTRA_BATTERY_LEVEL, -1)
        if (level < 0) return
        if (!com.day.auraglass.settings.AuraSettings.config.value.bluetoothPopups) return
        val name = deviceName(i)
        val now = android.os.SystemClock.elapsedRealtime()
        if (budsJustConnected == name && now - budsConnectedAt < 12_000L) {
            // Case just opened: the connect animation gains a battery ring.
            budsJustConnected = null
            flash(
                LiveActivity(
                    id = ID, kind = ActivityKind.SYSTEM_EVENT, glyph = Glyph.OUTPUT,
                    title = name, subtitle = "Connected · $level%", compactTrailing = "",
                    variant = "bt", batteryLevel = level / 100f,
                    accent = 0xFFFFFFFF.toInt(), announceKey = "bt:$budsConnectedAt",
                ),
                HOLD,
            )
            return
        }
        if (level > 20) return                                   // otherwise only warn when Buds run low
        flash(
            LiveActivity(
                id = ID, kind = ActivityKind.SYSTEM_EVENT, glyph = Glyph.OUTPUT,
                title = name, subtitle = "Battery $level%", compactTrailing = "$level%",
                accent = if (level <= 20) RED else GREEN, accent2 = CYAN,
                batteryLevel = level / 100f,
            ),
            HOLD,
        )
    }

    private fun onBattery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val pct = level * 100 / scale
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (plugged || pct > 20) {
            if (pct > 25) lowWarned = 101
            return
        }
        val threshold = if (pct <= 10) 10 else 20
        if (lowWarned <= threshold) return
        lowWarned = threshold
        flash(
            LiveActivity(
                id = ID, kind = ActivityKind.SYSTEM_EVENT, glyph = Glyph.BOLT,
                title = "Low battery", subtitle = "$pct% remaining", compactTrailing = "$pct%",
                accent = RED, accent2 = ORANGE, batteryLevel = pct / 100f, urgent = true,
                announceKey = "low:$threshold",
            ),
            4_000L,
        )
    }

    private companion object {
        const val ID = "system-event"
        const val BATTERY_LEVEL_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        const val EXTRA_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"
        const val HOTSPOT_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        /** How long an event animation stays in the island. */
        const val HOLD = 3_800L
        const val PEN_INSERT = "com.samsung.pen.INSERT"
        val AP_NAME = Regex("^(swlan\\d*|ap\\d*|ap_br.*|softap\\d*|wlan[1-9]|wifi_ap.*|mhs\\d*)$")
    }
}
