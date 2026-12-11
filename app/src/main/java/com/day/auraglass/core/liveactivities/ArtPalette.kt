package com.day.auraglass.core.liveactivities

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max

/**
 * Pulls two vivid glow colours out of album art / app art for the aurora inside the glass.
 * Hue-bucketed, weighted by saturation × value², then lifted so it glows without going neon.
 */
object ArtPalette {
    private const val SIZE = 24
    private const val BUCKETS = 12

    fun extract(source: Bitmap?): Pair<Int, Int>? {
        if (source == null || source.isRecycled) return null
        val soft = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) ?: return null else source
        val small = Bitmap.createScaledBitmap(soft, SIZE, SIZE, true)
        val px = IntArray(SIZE * SIZE)
        small.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        if (small !== soft) small.recycle()
        if (soft !== source) soft.recycle()

        val weight = FloatArray(BUCKETS)
        val hueSum = FloatArray(BUCKETS)
        val satSum = FloatArray(BUCKETS)
        val hsv = FloatArray(3)
        for (c in px) {
            Color.colorToHSV(c, hsv)
            val w = hsv[1] * hsv[2] * hsv[2]
            if (w < 0.04f) continue
            val b = (hsv[0] / (360f / BUCKETS)).toInt().coerceIn(0, BUCKETS - 1)
            weight[b] += w
            hueSum[b] += hsv[0] * w
            satSum[b] += hsv[1] * w
        }
        val first = weight.indices.maxByOrNull { weight[it] } ?: return null
        if (weight[first] <= 0f) return null
        val second = weight.indices
            .filter { circular(it, first) >= 2 && weight[it] > 0f }
            .maxByOrNull { weight[it] }

        val a = glowColor(hueSum[first] / weight[first], satSum[first] / weight[first])
        val b = if (second != null) {
            glowColor(hueSum[second] / weight[second], satSum[second] / weight[second])
        } else {
            glowColor((hueSum[first] / weight[first] + 40f) % 360f, satSum[first] / weight[first])
        }
        return a to b
    }

    private fun circular(a: Int, b: Int): Int {
        val d = abs(a - b)
        return minOf(d, BUCKETS - d)
    }

    private fun glowColor(hue: Float, sat: Float): Int =
        Color.HSVToColor(floatArrayOf(hue, max(sat, 0.55f).coerceAtMost(0.9f), 1f))
}
