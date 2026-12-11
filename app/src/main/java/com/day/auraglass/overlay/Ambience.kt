package com.day.auraglass.overlay

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.audiofx.Visualizer
import android.os.SystemClock
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max

/**
 * Real beat-synced waveform: listens to the phone's audio *output* mix (never the microphone)
 * through Android's Visualizer and splits it into 5 bands, bass → treble.
 * Needs the "Record audio" permission (Android's rule for Visualizer). If it's missing, or an
 * app's audio is protected (DRM), [fresh] stays false and the island falls back to its
 * animated waveform.
 */
object BeatMeter {
    const val BANDS = 5
    /** 0..1 per band, smoothed with fast attack / slow release. */
    val levels = FloatArray(BANDS)
    @Volatile private var lastData = 0L
    private var visualizer: Visualizer? = null

    val fresh: Boolean get() = SystemClock.uptimeMillis() - lastData < 300L
    @Volatile private var lastEver = 0L

    /** Plain-English status for the Studio switch. */
    fun status(context: Context): String = when {
        !canRun(context) -> "Off: allow the audio permission (tap the switch)"
        lastEver != 0L && SystemClock.uptimeMillis() - lastEver < 30 * 60_000L -> "Working: the bars are following your music"
        failedAt != 0L -> "Samsung blocked audio access, so the bars are animated instead"
        else -> "Ready: play some music to see it"
    }

    fun canRun(context: Context) =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private var failedAt = 0L

    @Synchronized
    fun start(context: Context) {
        if (visualizer != null || !canRun(context)) return
        if (failedAt != 0L && SystemClock.uptimeMillis() - failedAt < 60_000L) return   // blocked: don't hammer it
        visualizer = try {
            Visualizer(0).apply {
                captureSize = Visualizer.getCaptureSizeRange()[0].coerceAtLeast(128).coerceAtMost(512)
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, w: ByteArray?, rate: Int) = Unit
                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, rate: Int) {
                        if (fft != null) analyse(fft)
                    }
                }, Visualizer.getMaxCaptureRate(), false, true)
                enabled = true
            }
        } catch (e: Throwable) {
            failedAt = SystemClock.uptimeMillis()
            null
        }
    }

    @Synchronized
    fun stop() {
        runCatching { visualizer?.enabled = false }
        runCatching { visualizer?.release() }
        visualizer = null
        lastData = 0L
        for (i in 0 until BANDS) levels[i] = 0f
    }

    // Band edges (FFT bins at 44.1 kHz with ~256 bins): bass, low-mid, mid, vocals, treble.
    private val edges = intArrayOf(1, 3, 7, 16, 40, 100)
    private val avg = FloatArray(BANDS)
    private val target = FloatArray(BANDS)

    /**
     * Beat-reactive, not loudness-reactive: each band is compared with its own running average,
     * so a kick drum or a vocal line *jumps* above the rest instead of everything sitting flat.
     */
    private fun analyse(fft: ByteArray) {
        val bins = fft.size / 2
        var any = false
        for (b in 0 until BANDS) {
            val from = edges[b].coerceAtMost(bins - 1)
            val to = edges[b + 1].coerceAtMost(bins).coerceAtLeast(from + 1)
            var sum = 0f
            var n = 0
            for (k in from until to) {
                val re = fft[2 * k].toFloat()
                val im = fft[2 * k + 1].toFloat()
                sum += re * re + im * im          // energy
                n++
            }
            val e = if (n > 0) sum / n else 0f
            if (e > 0.5f) any = true
            avg[b] = if (avg[b] <= 0f) e else avg[b] * 0.94f + e * 0.06f     // ~1 s memory
            val ratio = if (avg[b] > 0.5f) e / avg[b] else 0f
            // 0.5× average → flat, 1× → half, ≥2× (a hit) → full.
            target[b] = ((ratio - 0.5f) / 1.5f).coerceIn(0f, 1f)
        }
        if (any) {
            lastData = SystemClock.uptimeMillis()
            lastEver = lastData
        } else {
            for (b in 0 until BANDS) target[b] = 0f
        }
    }

    /** Call once per drawn frame: snappy rise on a hit, smooth fall (60 fps). */
    fun frame() {
        for (b in 0 until BANDS) {
            val t = target[b]
            val cur = levels[b]
            levels[b] = if (t > cur) cur + (t - cur) * 0.55f else cur + (t - cur) * 0.14f
        }
    }
}

/**
 * Ambient light → how strong the moving glass edge is: crisp in sunlight, soft indoors,
 * barely there in a dark room so it never flashes in your eyes.
 */
class AmbientLight(context: Context) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val sensor = sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private var on = false
    /** 0.25 (dark) … 1.0 (bright daylight), smoothed. */
    @Volatile var factor = 0.8f
        private set
    private var target = 0.8f

    fun start() {
        if (on || sensor == null) return
        on = true
        sensors?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun stop() {
        if (!on) return
        on = false
        sensors?.unregisterListener(this)
    }

    /** Call once per frame. */
    fun step(): Float {
        factor += (target - factor) * 0.05f
        return factor
    }

    override fun onSensorChanged(e: SensorEvent) {
        val lux = e.values[0].coerceAtLeast(0f)
        // 1 lux → 0.25, ~300 lux (indoors) → ~0.7, 10 000+ lux (sun) → 1.0
        target = (0.25f + 0.75f * (log10(1f + lux) / 4f)).coerceIn(0.25f, 1f)
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
}
