package com.day.auraglass.core.liveactivities

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.view.Display
import com.day.auraglass.core.ValueStream
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.ArtStyle
import com.day.auraglass.core.orchestrator.LiveActivity
import java.util.Locale

/** Mic / camera in use right now (iPhone-style privacy dots beside the island). */
object Privacy {
    val mic = ValueStream(false)
    val camera = ValueStream(false)
}

/**
 * Things that are really happening on the phone, beyond notifications:
 *  • mic / camera in use → privacy dot
 *  • internet lost / back
 *  • phone getting too hot
 *  • Smart View / screen casting / external display
 *  • a new app finished installing
 */
class LiveSignals(context: Context, private val orchestrator: ActivityOrchestrator) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var started = false

    fun start() {
        if (started) return
        started = true
        runCatching { startPrivacy() }
        runCatching { startNetwork() }
        runCatching { startThermal() }
        runCatching { startDisplays() }
        runCatching { startPackages() }
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { audio?.unregisterAudioRecordingCallback(recCallback) }
        runCatching { cameras?.unregisterAvailabilityCallback(camCallback) }
        runCatching { connectivity?.unregisterNetworkCallback(netCallback) }
        runCatching { power?.removeThermalStatusListener(thermalListener) }
        runCatching { app.unregisterReceiver(batteryTemp) }
        handler.removeCallbacks(hotspotTick)
        runCatching { displays?.unregisterDisplayListener(displayListener) }
        runCatching { app.unregisterReceiver(pkgReceiver) }
        handler.removeCallbacksAndMessages(null)
        Privacy.mic.value = false
        Privacy.camera.value = false
    }

    // ── Privacy ────────────────────────────────────────────────────────
    private val audio = app.getSystemService(AudioManager::class.java)
    private val cameras = app.getSystemService(CameraManager::class.java)
    private val camerasBusy = HashSet<String>()
    private val recCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            Privacy.mic.value = micInUse(configs)
        }
    }
    private val camCallback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(id: String) {
            camerasBusy.add(id)
            Privacy.camera.value = true
        }
        override fun onCameraAvailable(id: String) {
            camerasBusy.remove(id)
            Privacy.camera.value = camerasBusy.isNotEmpty()
        }
    }

    /** Real recording only: ignore "Hey Google" / Bixby wake-word listening and silenced clients. */
    private fun micInUse(configs: List<AudioRecordingConfiguration>?): Boolean =
        configs.orEmpty().any { !it.isClientSilenced && it.clientAudioSource != 1999 }

    private fun startPrivacy() {
        audio?.registerAudioRecordingCallback(recCallback, handler)
        Privacy.mic.value = micInUse(audio?.activeRecordingConfigurations)
        cameras?.registerAvailabilityCallback(camCallback, handler)
        // The first round of callbacks reports every camera as available: start clean.
        camerasBusy.clear()
        Privacy.camera.value = false
    }

    // ── Internet ───────────────────────────────────────────────────────
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private var online: Boolean? = null
    private var wentOffline = false
    private val confirmOffline = Runnable {
        if (online == false) {
            wentOffline = true
            flash("net-off", Glyph.CLOUD, "No internet", 4_000L)
        }
    }
    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val ok = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            handler.post { setOnline(ok) }
        }
        override fun onLost(network: Network) {
            handler.post { setOnline(false) }
        }
    }

    private fun setOnline(ok: Boolean) {
        val was = online
        online = ok
        if (was == null) return                    // first reading = current state
        if (!ok && was) {
            handler.removeCallbacks(confirmOffline)
            handler.postDelayed(confirmOffline, 5_000L)   // ignore Wi-Fi ↔ mobile hand-overs
        } else if (ok) {
            handler.removeCallbacks(confirmOffline)
            if (wentOffline) {
                wentOffline = false
                flash("net-on", Glyph.CLOUD, "Back online", 3_200L)
            }
        }
    }

    private fun startNetwork() {
        val cm = connectivity ?: return
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        cm.registerDefaultNetworkCallback(netCallback, handler)
    }

    // ── Thermal ────────────────────────────────────────────────────────
    private val power = app.getSystemService(PowerManager::class.java)
    private var lastThermal = PowerManager.THERMAL_STATUS_NONE
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        val was = lastThermal
        lastThermal = status
        if (status >= PowerManager.THERMAL_STATUS_SEVERE && was < PowerManager.THERMAL_STATUS_SEVERE) {
            flash("hot", Glyph.THERMO, "Phone is hot", 5_000L, urgent = true)
        }
        updateHeat(status)
    }

    /**
     * While the phone is warm (moderate or worse) a "Cooling down" pill stays up with the battery
     * temperature and a bar from 35 °C to 50 °C, until it's back to normal.
     */
    private var heatShown = false

    private fun updateHeat(status: Int) {
        val i = app.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val temp = (i?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        // Warm = the system says so, or the battery itself is at 40 °C+ (off again below 38 °C).
        // Only when it's really hot: battery at 47 °C or more (clears below 44 °C), or Android
        // itself says the phone is severely hot. Mild "moderate" warnings and warm-but-fine
        // temperatures (e.g. 41 °C while charging) no longer show anything.
        val hot = status >= PowerManager.THERMAL_STATUS_SEVERE || temp >= 47f || (heatShown && temp >= 44f)
        if (!hot) {
            if (heatShown) orchestrator.remove(HEAT_ID)
            heatShown = false
            handler.removeCallbacks(heatTick)
            return
        }
        heatShown = true
        orchestrator.upsert(
            LiveActivity(
                id = HEAT_ID, kind = ActivityKind.SYSTEM_EVENT, glyph = Glyph.THERMO,
                title = "Phone is hot",
                subtitle = "Some features may slow down until it cools",
                compactTrailing = if (temp > 0f) "${temp.toInt()}°" else "Warm",
                progress = ((temp - 40f) / 15f).coerceIn(0.05f, 1f),
                accent = 0xFFFF9F0A.toInt(),
            ),
        )
        handler.removeCallbacks(heatTick)
        handler.postDelayed(heatTick, 30_000L)
    }

    private var lastTempCheck = 0L
    private val batteryTemp = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, i: android.content.Intent?) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastTempCheck < 15_000L) return
            lastTempCheck = now
            updateHeat(power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE)
        }
    }

    private var hotspotOn = false
    private val hotspotTick = object : Runnable {
        override fun run() {
            val on = runCatching {
                java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { ni ->
                    val n = ni.name.lowercase(java.util.Locale.US)
                    ni.isUp && (n.startsWith("swlan") || n.startsWith("ap") || n.startsWith("softap") || n == "wlan1")
                }
            }.getOrDefault(false)
            if (on != hotspotOn) {
                hotspotOn = on
                if (on) {
                    orchestrator.upsert(
                        LiveActivity(
                            id = "hotspot", kind = ActivityKind.CAST, glyph = Glyph.HOTSPOT, title = "Mobile hotspot",
                            subtitle = "Sharing your connection", compactTrailing = "On", variant = "hotspot",
                            accent = 0xFF64D2FF.toInt(), announceKey = "hotspot-on",
                        ),
                    )
                } else {
                    orchestrator.remove("hotspot")
                }
            }
            handler.postDelayed(this, 8_000L)
        }
    }

    private val heatTick = Runnable { updateHeat(power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) }

    private fun startThermal() {
        lastThermal = power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        power?.addThermalStatusListener(app.mainExecutor, thermalListener)
        updateHeat(lastThermal)
        handler.removeCallbacks(hotspotTick)
        handler.post(hotspotTick)
        // The battery broadcast fires on every temperature change: re-check heat cheaply.
        runCatching {
            app.registerReceiver(batteryTemp, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        }
    }

    // ── Smart View / external displays ─────────────────────────────────
    private val displays = app.getSystemService(DisplayManager::class.java)
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = refreshCast()
        override fun onDisplayRemoved(id: Int) = refreshCast()
        override fun onDisplayChanged(id: Int) = Unit
    }

    private fun refreshCast() {
        val ext = displays?.displays?.firstOrNull { d ->
            d.displayId != Display.DEFAULT_DISPLAY && d.isValid &&
                ((d.flags and Display.FLAG_PRESENTATION) != 0 || CAST_NAME.containsMatchIn(d.name.orEmpty()))
        }
        if (ext == null) {
            orchestrator.remove(CAST_ID)
            return
        }
        val name = ext.name.orEmpty().ifBlank { "External display" }
        orchestrator.upsert(
            LiveActivity(
                id = CAST_ID, kind = ActivityKind.CAST, glyph = Glyph.CAST,
                title = if (name.contains("dex", ignoreCase = true)) "Samsung DeX" else "Smart View",
                subtitle = name, compactTrailing = "", variant = "cast", accent = 0xFFFFFFFF.toInt(),
            ),
        )
    }

    private fun startDisplays() {
        displays?.registerDisplayListener(displayListener, handler)
        refreshCast()
    }

    // ── New app installed ──────────────────────────────────────────────
    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action != Intent.ACTION_PACKAGE_ADDED) return
            if (i.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return        // updates are too frequent
            val pkg = i.data?.schemeSpecificPart ?: return
            // A download card for it is already showing its own tick.
            if (orchestrator.state.value.stack.any { it.kind == ActivityKind.DOWNLOAD }) return
            val label = appLabel(app, pkg)
            val now = SystemClock.elapsedRealtime()
            orchestrator.upsert(
                LiveActivity(
                    id = "installed:$pkg", kind = ActivityKind.DOWNLOAD, glyph = Glyph.DOWNLOAD,
                    title = label, subtitle = "Installed", compactTrailing = "",
                    progress = 1f, variant = "done",
                    art = DownloadParser.appIconOf(app, pkg), artStyle = ArtStyle.COVER,
                    accent = 0xFFFFFFFF.toInt(), sourcePackage = pkg,
                    contentIntent = app.packageManager.getLaunchIntentForPackage(pkg)?.let {
                        android.app.PendingIntent.getActivity(app, pkg.hashCode(), it, android.app.PendingIntent.FLAG_IMMUTABLE)
                    },
                    autoDismissAtElapsed = now + 4_000L,
                ),
            )
        }
    }

    private fun startPackages() {
        val f = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") }
        app.registerReceiver(pkgReceiver, f, Context.RECEIVER_EXPORTED)
    }

    // ── helpers ────────────────────────────────────────────────────────
    private val clear = Runnable { orchestrator.remove(EVENT_ID) }

    private fun flash(variant: String, glyph: Glyph, label: String, ms: Long, urgent: Boolean = false) {
        orchestrator.upsert(
            LiveActivity(
                id = EVENT_ID, kind = ActivityKind.SYSTEM_EVENT, glyph = glyph, title = label,
                compactTrailing = "", variant = variant, urgent = urgent,
                announceKey = "$variant:${SystemClock.elapsedRealtime()}", accent = 0xFFFFFFFF.toInt(),
            ),
        )
        handler.removeCallbacks(clear)
        handler.postDelayed(clear, ms)
    }

    private companion object {
        const val EVENT_ID = "system-event"
        const val HEAT_ID = "heat"
        const val CAST_ID = "cast"
        val CAST_NAME = Regex("smart ?view|wireless|miracast|hdmi|dex|cast|chromecast", RegexOption.IGNORE_CASE)
    }
}

/** Alarm ringing (Samsung Clock / Google Clock): swinging bell, the time, Snooze / Dismiss. */
object AlarmParser : NotificationParser {
    private val WORDS = Regex("""alarm|wekker|snooze|sluimer""", setOf(RegexOption.IGNORE_CASE))
    private val BUTTONS = Regex("snooze|dismiss|sluimer|maak toe", RegexOption.IGNORE_CASE)
    private val TIMERISH = Regex("""timer|tydhouer|time's up|tyd is om""", RegexOption.IGNORE_CASE)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val n = sbn.notification
        val pkg = sbn.packageName.lowercase(Locale.US)
        val clock = "clock" in pkg
        val t = NotifText(sbn)
        val buttons = n.actions.orEmpty().joinToString(" ") { it.title?.toString().orEmpty() }
        val alarmish = n.category == Notification.CATEGORY_ALARM ||
            (clock && n.fullScreenIntent != null) ||
            (clock && WORDS.containsMatchIn(t.all + " " + buttons) && BUTTONS.containsMatchIn(buttons))
        if (!alarmish) return null
        // Timers that hit zero also use the alarm category: leave those to the timer.
        if (TIMERISH.containsMatchIn(t.all)) return null
        if (!clock && !WORDS.containsMatchIn(t.all)) return null
        val now = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        return LiveActivity(
            id = "alarm:${sbn.key}",
            kind = ActivityKind.ALARM,
            glyph = Glyph.BELL,
            title = "Alarm",
            subtitle = t.title.takeIf { it.isNotBlank() && !it.equals("alarm", true) } ?: t.text.ifBlank { now },
            compactTrailing = now,
            variant = "alarm",
            urgent = true,
            forceAnnounce = true,
            announceKey = "alarm:${sbn.key}:${sbn.postTime}",
            accent = 0xFFFFFFFF.toInt(),
            actions = mapActions(context, n, 2),
            sourcePackage = sbn.packageName,
            contentIntent = n.contentIntent,
        )
    }
}
