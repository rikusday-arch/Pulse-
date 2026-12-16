package com.day.auraglass.core.liveactivities

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.LiveActivity
import com.day.auraglass.settings.AuraSettings
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Plug in → the island expands with a liquid-fill battery, the measured charging tier
 * (Super Fast Charging 2.0 / 45W, Super Fast / 25W, Fast / 15W, wireless) and time to full.
 * Power is measured from battery voltage × current; the peak of the session picks the tier
 * because the first seconds are spent negotiating with the charger.
 */
class ChargingAdapter(context: Context, private val orchestrator: ActivityOrchestrator) {

    private data class Tier(val name: String, val watts: String, val superFast2: Boolean)

    private val app = context.applicationContext
    private val battery = app.getSystemService(BatteryManager::class.java)!!
    private val handler = Handler(Looper.getMainLooper())
    private var registered = false
    private var plugged = false
    private var sessionStart = 0L
    private var showUntil = 0L
    private var peakWatts = 0f
    private var lastIntent: Intent? = null
    private var announce = true
    private var protectShown: Boolean? = null
    private var protectWant = false
    private var protectSince = 0L

    private val poll = object : Runnable {
        override fun run() {
            lastIntent?.let { publish(it) }
            if (plugged && visible()) handler.postDelayed(this, 2_000L)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_BATTERY_CHANGED -> onBattery(i)
                Intent.ACTION_POWER_DISCONNECTED -> unplugged()
            }
        }
    }

    /** Re-draw now (One UI's protection notice came or went). */
    fun refresh() { lastIntent?.let { if (plugged) publish(it) } }

    fun start() {
        BatteryProtect.onChange = { handler.post { refresh() } }
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        val sticky = app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        registered = true
        // Already charging when the service starts: stay quiet, no announcement.
        plugged = sticky?.let { isPlugged(it) } ?: false
        lastIntent = sticky
        if (plugged && AuraSettings.config.value.keepChargingPill) {
            // Already on the charger: show the charging animation right away, without the big card.
            sessionStart = SystemClock.elapsedRealtime()
            announce = false
            sticky?.let { publish(it) }
            handler.removeCallbacks(poll)
            handler.postDelayed(poll, 2_000L)
        }
    }

    fun stop() {
        if (!registered) return
        runCatching { app.unregisterReceiver(receiver) }
        registered = false
        handler.removeCallbacks(poll)
        orchestrator.remove(ID)
    }

    private fun isPlugged(i: Intent) = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0

    private fun visible() =
        AuraSettings.config.value.keepChargingPill || SystemClock.elapsedRealtime() < showUntil

    private fun onBattery(i: Intent) {
        lastIntent = i
        val nowPlugged = isPlugged(i)
        val now = SystemClock.elapsedRealtime()
        when {
            nowPlugged && !plugged -> {
                plugged = true
                protectShown = null
                announce = true
                sessionStart = now
                showUntil = now + SHOW_MS
                peakWatts = 0f
                publish(i)
                handler.removeCallbacks(poll)
                handler.postDelayed(poll, 1_500L)
            }
            !nowPlugged && plugged -> unplugged()
            plugged && visible() -> publish(i)
        }
    }

    private fun unplugged() {
        plugged = false
        protectShown = null
        handler.removeCallbacks(poll)
        orchestrator.remove(ID)
    }

    private fun publish(i: Intent) {
        if (!plugged || !visible()) {
            orchestrator.remove(ID)
            return
        }
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val fraction = (level.toFloat() / scale).coerceIn(0f, 1f)
        val watts = measureWatts(i)
        if (watts > peakWatts) peakWatts = watts
        val plugType = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val tier = tierFor(peakWatts, plugType)

        val remaining = battery.computeChargeTimeRemaining()
        // Samsung "Protect battery" (Basic / Adaptive / Maximum): whatever mode is chosen, the island
        // shows the shield exactly when One UI itself says charging is paused to protect the battery,
        // using the limit One UI states ("limited to 80%"). Settings are only a fallback.
        val protectSetting = runCatching { android.provider.Settings.Global.getInt(app.contentResolver, "protect_battery", 0) > 0 }.getOrDefault(false)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
        val holding = status != BatteryManager.BATTERY_STATUS_CHARGING && fraction < 0.995f
        // One UI tops up between 79 % and 80 % while protecting, flipping between "charging" and
        // "stopped": treat anything within 1 % of the stated limit as protected, so it doesn't flicker.
        val lim = BatteryProtect.limit
        val nearLimit = lim != null && (BatteryProtect.mentioned || protectSetting) && (fraction * 100f) >= lim - 1.5f
        // Shield only when charging is really held back: One UI says it's paused, the battery sits at
        // its limit, or the phone is plugged in but not charging with Protect battery on. While it is
        // still filling up (below the limit) it's a normal charge, even with Protect battery on.
        // The real test: is current actually flowing INTO the battery? If it is, the phone is charging
        // and is never shown as protected, whatever the setting or an old notice says.
        val inMa = currentIntoBatteryMa()
        val flowing = inMa >= (if (nearLimit) 500 else 250)
        val charging = flowing || (status == BatteryManager.BATTERY_STATUS_CHARGING && !nearLimit)
        val rawProtect = !charging && (BatteryProtect.active || nearLimit || holding && (protectSetting || BatteryProtect.mentioned))
        // At the limit One UI tops the battery up in short bursts, so the raw answer flickers every
        // few seconds. Only switch once the new answer has held: 15 s to start showing "Protected",
        // 30 s of real charging to stop. Plugging in starts from the raw answer.
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (protectShown == null) { protectShown = rawProtect; protectSince = nowMs }
        if (rawProtect != protectWant) { protectWant = rawProtect; protectSince = nowMs }
        if (protectWant != protectShown && nowMs - protectSince >= (if (protectWant) 15_000L else 30_000L)) protectShown = protectWant
        val protect = protectShown == true
        val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        val eta = when {
            protect -> BatteryProtect.limit?.let { "Protected · stops at $it%" } ?: "Protected"
            fraction >= 0.995f -> "Fully charged"
            remaining > 3 * 60 * 60_000L -> {
                // Overnight: say when it'll be full instead of a long countdown.
                val at = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(System.currentTimeMillis() + remaining))
                "Full by $at"
            }
            remaining > 0 -> "Full in ${formatEta(remaining)}"
            else -> ""
        }.let { if (temp >= 41f) "$it · ${"%.0f".format(temp)}°C, cooling" .trimStart(' ', '·') else it }
        val keep = AuraSettings.config.value.keepChargingPill
        orchestrator.upsert(
            LiveActivity(
                id = ID,
                kind = ActivityKind.CHARGING,
                glyph = Glyph.BOLT,
                title = tier.name,
                subtitle = listOf(tier.watts, eta).filter { it.isNotBlank() }.joinToString(" · "),
                compactTrailing = "${(fraction * 100).roundToInt()}%",
                accent = GREEN,
                accent2 = if (tier.superFast2) CYAN else 0xFFA6F4C5.toInt(),
                batteryLevel = fraction,
                announceKey = if (announce) "plug:$sessionStart" else null,
                forceAnnounce = announce,
                variant = if (plugType == BatteryManager.BATTERY_PLUGGED_WIRELESS) "wireless" else "wired",
                autoDismissAtElapsed = if (keep) null else showUntil,
            ),
        )
    }

    /** Signed charge current in mA (positive = into the battery), or Int.MIN_VALUE if unknown. */
    private fun currentIntoBatteryMa(): Int {
        val raw = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (raw == Int.MIN_VALUE || raw == 0) return Int.MIN_VALUE
        val ma = if (abs(raw) >= 20_000) raw / 1000 else raw
        return ma
    }

    private fun measureWatts(i: Intent): Float {
        val mv = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        if (mv <= 0) return 0f
        val raw = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (raw == Int.MIN_VALUE || raw == 0) return 0f
        val a = abs(raw).toFloat()
        // Most kernels report µA; several Samsung builds report mA.
        val amps = if (a >= 20_000f) a / 1_000_000f else a / 1_000f
        return amps * (mv / 1000f)
    }

    private fun tierFor(w: Float, plugType: Int): Tier = when {
        plugType == BatteryManager.BATTERY_PLUGGED_WIRELESS ->
            Tier(if (w >= 9f) "Fast wireless charging" else "Wireless charging", if (w > 0.5f) "${w.roundToInt()}W" else "", false)
        w >= 30f -> Tier("Super Fast Charging 2.0", "45W", true)
        w >= 17f -> Tier("Super Fast Charging", "25W", false)
        w >= 9f -> Tier("Fast charging", "15W", false)
        w > 0.5f -> Tier("Charging", "${w.roundToInt()}W", false)
        else -> Tier("Charging", "", false)
    }

    private fun formatEta(ms: Long): String {
        val min = (ms / 60_000L).toInt().coerceAtLeast(1)
        return if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
    }

    private companion object {
        const val ID = "charging"
        const val SHOW_MS = 6_000L
    }
}


/** One UI's own "Charging stopped to protect your battery · limited to 80%" notice, as seen by the router. */
object BatteryProtect {
    @Volatile var active = false
    @Volatile var limit: Int? = null
    /** One UI has said protection is on ("will stop at 80%"), even while still topping up. */
    @Volatile var mentioned = false
    @Volatile var onChange: (() -> Unit)? = null
    private var key: String? = null
    private val NOTICE = Regex("""protect(?:ing)? (?:your )?battery|battery protection|beskerm""", RegexOption.IGNORE_CASE)
    private val STOPPED = Regex("""stopped|limited|paused|gestop|beperk""", RegexOption.IGNORE_CASE)
    private val LIMIT = Regex("""(\d{2,3})\s?%""")

    fun onPosted(sbn: android.service.notification.StatusBarNotification) {
        if (sbn.packageName != "com.android.systemui") return
        val e = sbn.notification.extras
        val all = "${e.getCharSequence(android.app.Notification.EXTRA_TITLE)} ${e.getCharSequence(android.app.Notification.EXTRA_TEXT)}"
        if (!NOTICE.containsMatchIn(all)) return
        val was = active
        val wasMentioned = mentioned
        mentioned = true
        active = STOPPED.containsMatchIn(all)
        limit = LIMIT.findAll(all).mapNotNull { it.groupValues[1].toIntOrNull() }.filter { it in 50..100 }.lastOrNull() ?: limit
        key = sbn.key
        if (was != active || !wasMentioned) onChange?.invoke()
    }

    fun onRemoved(sbn: android.service.notification.StatusBarNotification) {
        if (sbn.key != key) return
        key = null
        if (active) { active = false; onChange?.invoke() }
    }
}
