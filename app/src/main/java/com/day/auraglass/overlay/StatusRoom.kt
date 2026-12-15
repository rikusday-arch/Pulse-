package com.day.auraglass.overlay

import android.app.AlarmManager
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.util.TypedValue
import java.util.Date
import kotlin.math.max

/**
 * Works out how much of the status bar is free around the camera, from what is actually showing:
 * the clock on the left; signal, 5G/Wi-Fi, Bluetooth, alarm, silent/vibrate, Do Not Disturb and
 * battery on the right. Uses only system state (no screen reading), the real font scale and
 * display zoom. Re-checked every few seconds, so the island grows when icons go away.
 */
class StatusRoom(private val context: Context) {
    private var checkedAt = 0L
    private var cachedHalf = 0f
    private var cachedKey = 0f
    private val probe = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }

    /** Free half-width (px) from the screen centre to the nearest status-bar item, minus a margin. */
    fun freeHalf(screenWidth: Float, cameraX: Float = screenWidth / 2f): Float {
        val res = context.resources
        val dm = res.displayMetrics
        val key = res.configuration.fontScale * 1000f + dm.density + screenWidth + cameraX * 3f
        val now = SystemClock.elapsedRealtime()
        if (key == cachedKey && now - checkedAt < 400L) return cachedHalf
        compute(screenWidth, cameraX)
        cachedKey = key
        checkedAt = now
        return cachedHalf
    }

    private var lastHotspot = false
    private var lastIfaces = ""
    private var lastFlags = ""
    var lastInfo = ""
        private set

    /** Room from the camera to the clock (left) and to the first status icon (right), in px. */
    var leftRoom = 0f
        private set
    var rightRoom = 0f
        private set

    /** Make sure [leftRoom] / [rightRoom] are fresh. */
    fun refresh(screenWidth: Float, cameraX: Float) { freeHalf(screenWidth, cameraX) }

    private fun compute(screenWidth: Float, cameraX: Float) {
        val res = context.resources
        val dm = res.displayMetrics
        fun dp(v: Float) = v * dm.density
        probe.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15f, dm)

        val clock = probe.measureText(DateFormat.getTimeFormat(context).format(Date()))
        // Left of the camera: the clock, then app notification icons, then (One UI 7) Samsung's
        // live "Now" chip for timers, recordings, calls and navigation, which can't be turned off.
        val (notifIcons, chipText) = runCatching { leftItems() }.getOrDefault(0 to null)
        probe.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, dm)
        val chip = if (chipText != null) dp(30f) + probe.measureText(chipText) else 0f
        val notifW = if (notifIcons > 0) dp(4f) + minOf(notifIcons, 3) * dp(15.5f) + (if (notifIcons > 3) dp(8f) else 0f) else 0f
        val left = dp(16f) + clock + notifW + (if (chip > 0f) chip + dp(4f) else 0f)
        leftExtra = "notifIcons=$notifIcons chip=${chipText != null}"

        val cx = screenWidth / 2f
        // Estimate: clock on the left; signal, network and battery % on the right.
        // Calibrated on a Galaxy S25 Ultra (One UI 8): ~11 dp edge padding, ~15.5 dp per status
        // icon including its gap, battery % about as wide as 12.5 sp bold text.
        probe.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, dm)
        // The battery reading as it really is ("70%" is much narrower than "100%").
        val level = runCatching {
            context.getSystemService(android.os.BatteryManager::class.java)
                ?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }.getOrNull()?.takeIf { it in 0..100 } ?: 100
        val battery = probe.measureText("$level%") + dp(4f)
        // Signal + 5G/Wi-Fi always; plus the icons One UI shows by default when they're on:
        // silent/vibrate and Do Not Disturb.
        val icons = 2 + runCatching { extraIcons() }.getOrDefault(0)
        // Samsung's battery-protection shield sits right after the battery number.
        val shield = runCatching { Settings.Global.getInt(context.contentResolver, "protect_battery", 0) > 0 }.getOrDefault(false)
        val right = dp(11f) + icons * dp(15.5f) + battery + (if (shield) dp(11f) else 0f)
        lastInfo = "$leftExtra icons=$icons $lastFlags battery=$level% shield=$shield hotspot=$lastHotspot up=[$lastIfaces]"
        // Punch-holes aren't always centred: measure each side from the camera itself.
        leftRoom = max(cameraX - left - dp(8f), dp(56f))
        rightRoom = max(screenWidth - right - cameraX - dp(7f), dp(56f))
        cachedHalf = minOf(leftRoom, rightRoom)
    }

    /** Room left by the items that are always there (clock; signal, network, battery), ignoring optional icons. */
    fun hardHalf(screenWidth: Float, cameraX: Float = screenWidth / 2f): Float {
        val dm = context.resources.displayMetrics
        fun dp(v: Float) = v * dm.density
        probe.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, dm)
        val right = dp(14f) + 2 * dp(14f) + probe.measureText("88%") + dp(4f)
        probe.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15f, dm)
        val left = dp(16f) + probe.measureText("00:00")
        return max(minOf(cameraX - left, screenWidth - right - cameraX) - dp(4f), dp(56f))
    }

    private var leftExtra = ""

    private val samsungChip = android.os.Build.MANUFACTURER.equals("samsung", true) &&
        android.os.Build.VERSION.SDK_INT == 35

    /**
     * App notification icons One UI shows next to the clock (distinct apps with alerting
     * notifications), and the text of Samsung's One UI 7 live chip if one is showing.
     */
    private fun leftItems(): Pair<Int, String?> {
        val l = com.day.auraglass.overlay.IslandNotificationListener.instance ?: return 0 to null
        val active = l.activeNotifications ?: return 0 to null
        val ranking = l.currentRanking
        val r = android.service.notification.NotificationListenerService.Ranking()
        val pkgs = HashSet<String>()
        var chip: String? = null
        for (sbn in active) {
            val n = sbn.notification
            val ongoing = sbn.isOngoing || (n.flags and android.app.Notification.FLAG_FOREGROUND_SERVICE) != 0
            val important = runCatching { ranking.getRanking(sbn.key, r) && r.importance >= NotificationManager.IMPORTANCE_DEFAULT }.getOrDefault(true)
            if (important && sbn.packageName != context.packageName && (n.flags and android.app.Notification.FLAG_GROUP_SUMMARY) == 0) pkgs += sbn.packageName
            if (samsungChip && ongoing && chip == null) {
                val pkg = sbn.packageName
                val e = n.extras
                val text = (e.getCharSequence(android.app.Notification.EXTRA_TEXT) ?: "").toString()
                val title = (e.getCharSequence(android.app.Notification.EXTRA_TITLE) ?: "").toString()
                val live = pkg == "com.sec.android.app.clockpackage" && Regex("timer|stopwatch|stophorlosie|tydhouer", RegexOption.IGNORE_CASE).containsMatchIn(title) ||
                    pkg == "com.samsung.android.app.smartcapture" && Regex("stop recording", RegexOption.IGNORE_CASE).containsMatchIn(title + " " + text) ||
                    pkg.contains("voicenote") ||
                    n.category == android.app.Notification.CATEGORY_CALL ||
                    (n.category == android.app.Notification.CATEGORY_NAVIGATION && pkg != "com.samsung.android.app.smartcapture")
                if (live) chip = Regex("""\d{1,2}:\d{2}(:\d{2})?""").find(text)?.value ?: "00:00"
            }
        }
        return pkgs.size to chip
    }

    private fun extraIcons(): Int {
        var n = 0
        val audio = context.getSystemService(AudioManager::class.java)
        val silent = audio != null && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL
        if (silent) n++
        val nm = context.getSystemService(NotificationManager::class.java)
        val dnd = nm != null && nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        if (dnd) n++
        lastFlags = "silent=$silent dnd=$dnd"
        // Mobile hotspot (best effort: the call is hidden on some builds).
        // Mobile hotspot: its own network interface comes up (Samsung "swlan0", others "ap0"/"wlan1").
        val sticky = runCatching {
            val i = context.applicationContext.registerReceiver(
                null, android.content.IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"), Context.RECEIVER_EXPORTED,
            )
            val st = i?.getIntExtra("wifi_state", 0) ?: 0
            st == 13 || st == 12
        }.getOrDefault(false)
        val iface = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { ni ->
                val nm0 = ni.name.lowercase(java.util.Locale.US)
                ni.isUp && (nm0.startsWith("swlan") || nm0.startsWith("ap") || nm0.startsWith("softap") || nm0 == "wlan1" || nm0.startsWith("rndis") || nm0.startsWith("ncm"))
            }
        }.getOrDefault(false)
        val hotspot = sticky || iface
        lastIfaces = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }.joinToString(",") { it.name }
        }.getOrDefault("?")
        lastHotspot = hotspot
        if (hotspot) n++
        // VPN key/shield.
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // Only a VPN that actually carries the phone's traffic shows a key icon.
        val vpn = runCatching {
            cm?.activeNetwork?.let { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) } == true
        }.getOrDefault(false)
        if (vpn) n++
        lastFlags += " vpn=$vpn"
        return n
    }

    private fun iconCount(): Int {
        var n = 0
        val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        if (airplane) n++ else n++                    // airplane icon, or the signal bars
        if (wifi) n++
        if (cell) n++                                 // "5G" / "LTE" with arrows
        val bt = context.getSystemService(BluetoothManager::class.java)?.adapter
        val btOn = runCatching {
            bt != null && bt.isEnabled && (
                bt.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED ||
                    bt.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
                )
        }.getOrDefault(false)
        if (btOn) n++
        if (context.getSystemService(AlarmManager::class.java)?.nextAlarmClock != null) n++
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio != null && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) n++
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm != null && nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL) n++
        return n
    }
}
