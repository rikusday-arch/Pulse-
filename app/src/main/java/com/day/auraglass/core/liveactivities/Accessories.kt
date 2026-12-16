package com.day.auraglass.core.liveactivities

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.LiveActivity
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Magnetic accessories without NFC tags: every accessory's magnets change the field at the
 * phone's magnetometer by their own amount and direction. Pulse learns that "fingerprint" once
 * and recognises the accessory each time it snaps on, then plays an iPhone-style MagSafe ring.
 */
enum class AccessoryType(val key: String, val label: String) {
    WALLET("wallet", "Wallet"),
    COOLER("cooler", "Cooler"),
    CHARGER("charger", "Charger"),
    MOUNT("mount", "Car mount"),
    OTHER("other", "Other");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: OTHER
    }
}

/**
 * A learned accessory. The fingerprint is the field change when it snaps on, split into the part
 * across the phone ([xy], µT) and through it ([z], µT, signed): that stays the same however the
 * accessory is turned on the ring.
 */
data class Accessory(
    val id: String,
    val name: String,
    val type: AccessoryType,
    val color: Int,
    val xy: Float,
    val z: Float,
    val jitter: Float,
) {
    val strength: Float get() = sqrt(xy * xy + z * z)
}

/** One sudden, settled change in the magnetic field (an accessory snapping on or coming off). */
class MagStep(val dx: Float, val dy: Float, val dz: Float, val jitter: Float) {
    val xy: Float get() = sqrt(dx * dx + dy * dy)
    val strength: Float get() = sqrt(dx * dx + dy * dy + dz * dz)
}

object AccessoryStore {
    private const val PREFS = "pulse_accessories"
    private var prefs: android.content.SharedPreferences? = null

    @Volatile var list: List<Accessory> = emptyList()
        private set
    /** Master switch for the ring animations. */
    @Volatile var enabled = true
        private set
    /** Play a plain white ring for magnets Pulse hasn't learned. */
    @Volatile var generic = true
        private set
    /** Studio is learning a new accessory: the detector stays quiet meanwhile. */
    @Volatile var learning = false

    val COLORS = intArrayOf(
        0xFF64D2FF.toInt(), 0xFF0A84FF.toInt(), 0xFFBF5AF2.toInt(), 0xFFFF375F.toInt(),
        0xFFFF9F0A.toInt(), 0xFFFFD60A.toInt(), 0xFF30D158.toInt(), 0xFFFFFFFF.toInt(),
    )

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        enabled = p.getBoolean("enabled", true)
        generic = p.getBoolean("generic", true)
        list = runCatching {
            val arr = JSONArray(p.getString("list", "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Accessory(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    type = AccessoryType.of(o.optString("type")),
                    color = o.getInt("color"),
                    xy = o.getDouble("xy").toFloat(),
                    z = o.getDouble("z").toFloat(),
                    jitter = o.optDouble("jitter", 0.0).toFloat(),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun add(a: Accessory) { list = list.filter { it.id != a.id } + a; save() }
    fun remove(id: String) { list = list.filter { it.id != id }; save() }
    fun setEnabled(on: Boolean) { enabled = on; save(); onChange?.invoke() }
    /** The island service re-checks its sensor when settings change. */
    @Volatile var onChange: (() -> Unit)? = null
    fun setGeneric(on: Boolean) { generic = on; save() }

    private fun save() {
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(
                JSONObject().put("id", a.id).put("name", a.name).put("type", a.type.key).put("color", a.color)
                    .put("xy", a.xy.toDouble()).put("z", a.z.toDouble()).put("jitter", a.jitter.toDouble()),
            )
        }
        prefs?.edit()?.putString("list", arr.toString())?.putBoolean("enabled", enabled)?.putBoolean("generic", generic)?.apply()
    }

    /** How different a step is from an accessory: 0 = identical, 1 = nothing alike. */
    fun distance(a: Accessory, xy: Float, z: Float, jitter: Float): Float {
        val scale = max(max(a.strength, sqrt(xy * xy + z * z)), 1f)
        var d = sqrt((a.xy - xy) * (a.xy - xy) + (a.z - z) * (a.z - z)) / scale
        // A spinning fan makes the field buzz; a wallet never does.
        val fanA = a.jitter > FAN_JITTER
        val fanB = jitter > FAN_JITTER
        if (fanA != fanB) d += 0.08f
        return d
    }

    /** Best learned accessory for this step, or null. */
    fun match(xy: Float, z: Float, jitter: Float): Accessory? =
        list.map { it to distance(it, xy, z, jitter) }.filter { it.second < MATCH }.minByOrNull { it.second }?.first

    const val MATCH = 0.34f
    const val FAN_JITTER = 2.5f
}

/**
 * Watches the raw (uncalibrated) magnetometer for steps. Android's calibrated compass slowly
 * "learns away" a magnet that stays on the phone, so only the raw values keep it visible.
 * A step must be sudden (well under a second), settle afterwards, and happen while the phone
 * isn't being turned (gyroscope), so waving the phone around never counts.
 */
class MagSense(context: Context, private val onStep: (MagStep) -> Unit) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val mag: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)
        ?: sm?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val gyro: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    val available: Boolean get() = mag != null
    var running = false
        private set

    private val n = 128
    private val ts = LongArray(n)
    private val xs = FloatArray(n)
    private val ys = FloatArray(n)
    private val zs = FloatArray(n)
    private var head = 0
    private var count = 0
    private var cooldownUntil = 0L
    private var lastGyroNs = 0L
    // Recent turning of the phone, as (time ms, radians turned in that sample).
    private val gyT = LongArray(64)
    private val gyA = FloatArray(64)
    private var gyHead = 0

    /** Latest raw field, for Studio's live meter. */
    @Volatile var lastStrength = 0f
        private set

    fun start(fast: Boolean = true) {
        if (mag == null) return
        if (running) sm?.unregisterListener(this)
        val rate = if (fast) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_UI
        sm?.registerListener(this, mag, rate, Handler(Looper.getMainLooper()))
        gyro?.let { sm?.registerListener(this, it, rate, Handler(Looper.getMainLooper())) }
        running = true
        reset()
    }

    fun stop() {
        if (!running) return
        runCatching { sm?.unregisterListener(this) }
        running = false
    }

    fun reset() {
        count = 0
        head = 0
        cooldownUntil = SystemClock.elapsedRealtime() + 600L
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(e: SensorEvent) {
        // The sample's own time (not delivery time): readings batched while the screen is off
        // still line up correctly.
        val now = e.timestamp / 1_000_000L
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
            if (lastGyroNs != 0L) {
                val dt = ((e.timestamp - lastGyroNs) / 1e9f).coerceIn(0f, 0.1f)
                val w = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                gyT[gyHead] = now
                gyA[gyHead] = w * dt
                gyHead = (gyHead + 1) % gyT.size
            }
            lastGyroNs = e.timestamp
            return
        }
        ts[head] = now
        xs[head] = e.values[0]
        ys[head] = e.values[1]
        zs[head] = e.values[2]
        head = (head + 1) % n
        if (count < n) count++
        lastStrength = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        if (now >= cooldownUntil) detect(now)
    }

    private class Win(val x: Float, val y: Float, val z: Float, val spread: Float, val jitter: Float, val n: Int)

    /** Mean, spread and sample-to-sample buzz of the samples between [from] and [to] ms. */
    private fun window(from: Long, to: Long): Win? {
        var sx = 0f; var sy = 0f; var sz = 0f; var k = 0
        for (i in 0 until count) {
            val j = (head - 1 - i + n) % n
            val t = ts[j]
            if (t < from) break
            if (t > to) continue
            sx += xs[j]; sy += ys[j]; sz += zs[j]; k++
        }
        if (k < 3) return null
        val mx = sx / k; val my = sy / k; val mz = sz / k
        var spread = 0f
        var buzz = 0f
        var prev = Float.NaN
        var bk = 0
        for (i in count - 1 downTo 0) {
            val j = (head - 1 - i + n) % n
            val t = ts[j]
            if (t < from || t > to) continue
            val dx = xs[j] - mx; val dy = ys[j] - my; val dz = zs[j] - mz
            spread = max(spread, sqrt(dx * dx + dy * dy + dz * dz))
            val m = sqrt(xs[j] * xs[j] + ys[j] * ys[j] + zs[j] * zs[j])
            if (!prev.isNaN()) { buzz += abs(m - prev); bk++ }
            prev = m
        }
        return Win(mx, my, mz, spread, if (bk > 0) buzz / bk else 0f, k)
    }

    private fun turnedSince(from: Long): Float {
        var s = 0f
        for (i in gyT.indices) if (gyT[i] >= from) s += gyA[i]
        return s
    }

    private fun detect(now: Long) {
        val before = window(now - 1_000L, now - 550L) ?: return
        val after = window(now - 180L, now) ?: return
        val dx = after.x - before.x
        val dy = after.y - before.y
        val dz = after.z - before.z
        val d = sqrt(dx * dx + dy * dy + dz * dz)
        if (d < THRESHOLD) return
        // Both sides settled (a fan's buzz is allowed), and the phone wasn't being turned.
        val calm = max(12f, d * 0.18f)
        if (before.spread > calm || after.spread > calm + after.jitter * 2f) return
        if (gyro != null && turnedSince(now - 1_000L) > 0.6f) return
        cooldownUntil = now + 1_200L
        onStep(MagStep(dx, dy, dz, after.jitter))
    }

    companion object {
        /** µT. Turning the phone changes Earth's part of the field slowly and by less than this. */
        const val THRESHOLD = 55f
    }
}

/**
 * Runs inside the island service: recognises accessories as they snap on and off, plays the
 * ring, and keeps a live cooler card (battery temperature dropping) in the island.
 */
class AccessoryDetector(
    private val context: Context,
    private val orchestrator: ActivityOrchestrator,
    private val ring: (name: String, color: Int, type: AccessoryType, attached: Boolean, detail: String) -> Unit,
) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val sense = MagSense(app) { onStep(it) }
    private var screenOn = true

    /** What's on the phone now (null = nothing), with the exact step it made. */
    private var attached: Accessory? = null
    private var attachedStep: MagStep? = null
    private var coolStart = 0f
    private var coolSince = 0L

    private var registered = false
    private val screen = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            onScreen(i.action == Intent.ACTION_SCREEN_ON)
        }
    }

    fun start() {
        AccessoryStore.init(app)
        screenOn = app.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
        if (!registered) {
            val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
            runCatching { app.registerReceiver(screen, f, Context.RECEIVER_EXPORTED) }.onSuccess { registered = true }
        }
        AccessoryStore.onChange = { handler.post { apply() } }
        apply()
    }

    fun stop() {
        if (registered) { runCatching { app.unregisterReceiver(screen) }; registered = false }
        AccessoryStore.onChange = null
        sense.stop()
        handler.removeCallbacks(coolTick)
        orchestrator.remove(ID)
    }

    fun onScreen(on: Boolean) {
        screenOn = on
        apply()
    }

    /** Fast sampling while the screen is on; slow while it's off only if something is attached. */
    private fun apply() {
        if (!AccessoryStore.enabled) {
            sense.stop()
            if (attached != null) { attached = null; attachedStep = null; handler.removeCallbacks(coolTick); orchestrator.remove(ID) }
            return
        }
        when {
            screenOn -> sense.start(fast = true)
            attached != null -> sense.start(fast = false)
            else -> sense.stop()
        }
    }

    private fun onStep(s: MagStep) {
        if (AccessoryStore.learning || !AccessoryStore.enabled) return
        val cur = attached
        val curStep = attachedStep
        if (cur != null && curStep != null) {
            // Coming off: the same change in reverse.
            val back = sqrt((s.dx + curStep.dx).let { it * it } + (s.dy + curStep.dy).let { it * it } + (s.dz + curStep.dz).let { it * it })
            val looksLikeOff = back / max(curStep.strength, 1f) < 0.45f ||
                (abs(s.xy - curStep.xy) / max(curStep.strength, 1f) < 0.35f && abs(s.dz + curStep.dz) / max(curStep.strength, 1f) < 0.35f)
            if (looksLikeOff) { detach(); return }
        }
        // Something came off that Pulse didn't see go on (screen was off): stay quiet.
        if (cur == null && AccessoryStore.list.any { AccessoryStore.distance(it, s.xy, -s.dz, s.jitter) < AccessoryStore.MATCH } &&
            AccessoryStore.match(s.xy, s.dz, s.jitter) == null) return
        val known = AccessoryStore.match(s.xy, s.dz, s.jitter)
        when {
            known != null -> attach(known, s)
            AccessoryStore.generic && cur == null ->
                attach(Accessory("generic", "Accessory", AccessoryType.OTHER, 0xFFFFFFFF.toInt(), s.xy, s.dz, s.jitter), s)
        }
    }

    private fun attach(a: Accessory, s: MagStep) {
        attached = a
        attachedStep = s
        var detail = ""
        if (a.type == AccessoryType.COOLER) {
            coolStart = batteryTemp()
            coolSince = SystemClock.elapsedRealtime()
            if (coolStart > 0f) detail = "${coolStart.roundToInt()}°"
            handler.removeCallbacks(coolTick)
            handler.postDelayed(coolTick, 2_200L)       // after the ring has played
        }
        ring(a.name, a.color, a.type, true, detail)
        apply()
    }

    private fun detach() {
        val a = attached ?: return
        attached = null
        attachedStep = null
        handler.removeCallbacks(coolTick)
        orchestrator.remove(ID)
        ring(a.name, a.color, a.type, false, "")
        apply()
    }

    private val coolTick = object : Runnable {
        override fun run() {
            val a = attached ?: return
            val now = batteryTemp()
            if (now > 0f) {
                val start = if (coolStart > 0f) coolStart else now
                val drop = start - now
                val change = when {
                    drop >= 0.5f -> "−${"%.1f".format(drop)}°"
                    drop <= -0.5f -> "+${"%.1f".format(-drop)}°"
                    else -> "0°"
                }
                orchestrator.upsert(
                    LiveActivity(
                        id = ID, kind = ActivityKind.ACCESSORY, glyph = Glyph.THERMO,
                        title = a.name,
                        subtitle = if (drop >= 0.5f) "Cooling · down from ${start.roundToInt()}°" else "Cooling your phone",
                        compactTrailing = "${now.roundToInt()}°",
                        accent = a.color, accent2 = a.color,
                        metrics = listOf("${start.roundToInt()}°" to "Start", "${"%.1f".format(now)}°" to "Now", change to "Change"),
                        variant = "cooler",
                    ),
                )
            }
            handler.postDelayed(this, 4_000L)
        }
    }

    private fun batteryTemp(): Float {
        val i: Intent? = runCatching { app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val t = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        return if (t == Int.MIN_VALUE) 0f else t / 10f
    }

    companion object {
        const val ID = "accessory"
    }
}

/** A little five-blade fan, for the cooler (island and ring). [angle] in degrees. */
object FanPainter {
    private val blade = Path()
    private var bladeFor = -1f

    fun draw(c: Canvas, cx: Float, cy: Float, size: Float, angle: Float, paint: Paint) {
        val r = size / 2f
        if (bladeFor != r) {
            bladeFor = r
            blade.reset()
            blade.moveTo(r * 0.16f, -r * 0.10f)
            blade.cubicTo(r * 0.40f, -r * 0.62f, r * 0.98f, -r * 0.46f, r * 0.94f, -r * 0.02f)
            blade.cubicTo(r * 0.70f, r * 0.10f, r * 0.42f, r * 0.12f, r * 0.18f, r * 0.08f)
            blade.close()
        }
        val sv = c.save()
        c.translate(cx, cy)
        c.rotate(angle)
        for (i in 0 until 5) {
            c.drawPath(blade, paint)
            c.rotate(72f)
        }
        c.restoreToCount(sv)
        c.drawCircle(cx, cy, r * 0.2f, paint)
    }
}
