package com.day.auraglass.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.graphics.GlyphPainter
import com.day.auraglass.core.orchestrator.LiveActivity
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Wordless little films that play inside the island: a plane taking off for airplane mode,
 * a swinging bell, radio waves for the hotspot, a living battery while charging, and the
 * unlock sequence (shackle pops → shock-wave + sparks → the padlock turns into a tick).
 */
class IslandScenes(private val density: Float) {

    private fun dp(v: Float) = v * density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val seg = Path()
    private val clip = Path()
    private val rect = RectF()
    private val measure = PathMeasure()

    // ── easing ────────────────────────────────────────────────────────
    private fun span(t: Float, a: Float, b: Float) = ((t - a) / (b - a)).coerceIn(0f, 1f)
    private fun outCubic(x: Float): Float { val k = 1f - x; return 1f - k * k * k }
    private fun inCubic(x: Float) = x * x * x
    private fun inOut(x: Float) = if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).let { it * it * it } / 2f
    /** Overshooting settle 0 → 1, like a spring. */
    private fun springy(x: Float): Float = if (x <= 0f) 0f else 1f - exp(-7f * x) * cos(11f * x)
    private fun a255(a: Float) = (a.coerceIn(0f, 1f) * 255).roundToInt()

    private fun glyph(c: Canvas, g: Glyph, x: Float, y: Float, size: Float, color: Int, alpha: Float, rot: Float = 0f, scale: Float = 1f) {
        if (alpha <= 0.01f || scale <= 0.01f) return
        // Lit from above: near-white at the top, the glyph's own colour below (Pulse's icon finish).
        val white = Color.red(color) > 235 && Color.green(color) > 235 && Color.blue(color) > 235
        val top = if (white) Color.WHITE else mix(color, Color.WHITE, 0.55f)
        val bottom = if (white) 0xFFB9C0CE.toInt() else mix(color, Color.BLACK, 0.08f)
        glyphPaint.shader = android.graphics.LinearGradient(0f, y - size / 2f, 0f, y + size / 2f, top, bottom, android.graphics.Shader.TileMode.CLAMP)
        glyphPaint.color = Color.WHITE
        glyphPaint.alpha = a255(alpha)
        val s = c.save()
        if (rot != 0f) c.rotate(rot, x, y)
        if (scale != 1f) c.scale(scale, scale, x, y)
        GlyphPainter.draw(c, g, x, y, size, glyphPaint)
        c.restoreToCount(s)
        glyphPaint.shader = null
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        val u = 1f - t
        return Color.rgb((Color.red(a) * u + Color.red(b) * t).toInt(), (Color.green(a) * u + Color.green(b) * t).toInt(), (Color.blue(a) * u + Color.blue(b) * t).toInt())
    }

    private val glowGlyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = android.graphics.BlurMaskFilter(7f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = android.graphics.BlurMaskFilter(11f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val glowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = android.graphics.BlurMaskFilter(5f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }

    /** A glyph with a soft light halo behind it. */
    private fun glowingGlyph(c: Canvas, g: Glyph, x: Float, y: Float, size: Float, color: Int, alpha: Float, glow: Float, scale: Float = 1f) {
        if (alpha <= 0.01f) return
        glowGlyph.color = color
        glowGlyph.alpha = a255(alpha * glow)
        val s = c.save()
        if (scale != 1f) c.scale(scale, scale, x, y)
        GlyphPainter.draw(c, g, x, y, size * 1.05f, glowGlyph)
        c.restoreToCount(s)
        glyph(c, g, x, y, size, color, alpha, scale = scale)
    }

    /** A soft breathing coloured glow, e.g. behind the charging bolt in the bubble. */
    fun softHalo(c: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Float, t: Float) {
        if (alpha <= 0.01f) return
        halo.color = color
        halo.alpha = a255(alpha * (0.3f + 0.2f * (0.5f + 0.5f * sin(t * 2.2f))))
        c.drawCircle(x, y, r, halo)
    }

    private fun clipToPill(c: Canvas, cx: Float, cy: Float, w: Float, h: Float, r: Float): Int {
        val s = c.save()
        clip.reset()
        rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        clip.addRoundRect(rect, r, r, Path.Direction.CW)
        c.clipPath(clip)
        return s
    }

    /** Wing centres: left and right of the camera. */
    private class Wings(val left: Float, val right: Float, val size: Float)

    private fun wings(cx: Float, w: Float, h: Float, camGap: Float, contentH: Float = h): Wings {
        val l0 = cx - w / 2f + dp(12f)
        val l1 = cx - camGap
        val r0 = cx + camGap
        val r1 = cx + w / 2f - dp(12f)
        return Wings((l0 + l1) / 2f, (r0 + r1) / 2f, min(contentH * 0.6f, (l1 - l0)))
    }

    // ═════════════════════════════════════════════════════════════════
    //  System events
    // ═════════════════════════════════════════════════════════════════
    fun drawEvent(c: Canvas, a: LiveActivity, cx: Float, cy: Float, w: Float, h: Float, r: Float, camGap: Float, t: Float, alpha: Float, contentH: Float = h) {
        val wg = wings(cx, w, h, camGap, contentH)
        val s = clipToPill(c, cx, cy, w, h, r)
        when (a.variant) {
            "air-on" -> airplane(c, wg, cx, cy, w, t, alpha, on = true)
            "air-off" -> airplane(c, wg, cx, cy, w, t, alpha, on = false)
            "silent" -> silent(c, wg, cy, t, alpha)
            "ring" -> ring(c, wg, cy, t, alpha)
            "vibrate" -> vibrate(c, wg, cy, t, alpha)
            "dnd-on" -> moon(c, wg, cy, h, t, alpha, on = true)
            "dnd-off" -> moon(c, wg, cy, h, t, alpha, on = false)
            "saver-on" -> saver(c, wg, cy, t, alpha, on = true)
            "saver-off" -> saver(c, wg, cy, t, alpha, on = false)
            "headset" -> headset(c, wg, cy, h, t, alpha)
            "hotspot-on" -> hotspot(c, wg, cy, t, alpha, on = true)
            "hotspot-off" -> hotspot(c, wg, cy, t, alpha, on = false)
            "bt" -> bluetooth(c, wg, cy, t, alpha, a.glyph, a.batteryLevel)
            "watch-off" -> watchOff(c, wg, cy, t, alpha)
            "pen-out" -> pen(c, wg, cy, t, alpha, out = true)
            "pen-in" -> pen(c, wg, cy, t, alpha, out = false)
            "volume" -> volume(c, wg, cy, t, alpha, a.progress ?: 0f)
            "net-off" -> network(c, wg, cy, t, alpha, on = false)
            "net-on" -> network(c, wg, cy, t, alpha, on = true)
            "hot" -> hot(c, wg, cy, t, alpha)
            "cast" -> cast(c, wg, cy, t, alpha)
            "hotspot" -> hotspotScene(c, wg, cy, t, alpha)
            "translate" -> translateScene(c, wg, cy, t, alpha)
            else -> glyph(c, a.glyph, wg.left, cy, wg.size, Color.WHITE, alpha)
        }
        c.restoreToCount(s)
    }

    private fun signalBars(c: Canvas, x: Float, cy: Float, size: Float, level: Float, color: Int, alpha: Float) {
        val bars = 4
        val bw = size * 0.13f
        val gap = size * 0.09f
        val total = bars * bw + (bars - 1) * gap
        val bottom = cy + size * 0.36f
        fill.shader = null
        for (i in 0 until bars) {
            val full = size * (0.22f + 0.17f * i)
            // Each bar falls (or rises) on its own beat, tallest last.
            val k = ((level * (bars + 1)) - i).coerceIn(0f, 1f)
            val bh = max(bw, full * k)
            val l = x - total / 2f + i * (bw + gap)
            fill.color = color
            fill.alpha = a255(alpha * (0.35f + 0.65f * k))
            c.drawRoundRect(l, bottom - bh, l + bw, bottom, bw / 2f, bw / 2f, fill)
        }
    }

    private fun airplane(c: Canvas, wg: Wings, cx: Float, cy: Float, w: Float, t: Float, alpha: Float, on: Boolean) {
        val size = wg.size * 1.05f
        if (on) {
            // Airplane mode ON: the plane rolls off from the left, climbs over the camera and leaves…
            val f = inCubic(span(t, 0.12f, 1.3f))
            val startX = wg.left
            val endX = cx + w / 2f + size
            val x = startX + (endX - startX) * f
            val climb = span(t, 0.45f, 1.3f)
            val y = cy - dp(13f) * climb * climb
            contrail(c, x, y, size, f, alpha, rightward = true)
            glyph(c, Glyph.PLANE, x, y, size, Color.WHITE, alpha, rot = 90f - 22f * outCubic(climb))
            // …the radio goes quiet on the right…
            signalBars(c, wg.right, cy, wg.size, 1f - span(t, 0.8f, 1.6f), Color.WHITE, alpha)
            // …and a small plane settles back on the left as the status.
            val back = span(t, 1.45f, 1.95f)
            glyph(c, Glyph.PLANE, wg.left, cy, wg.size * 0.92f, Color.WHITE, alpha * back * 0.95f, rot = 90f, scale = 0.6f + 0.4f * springy(back))
        } else {
            // Airplane mode OFF: the plane comes in to land, touching down on the right…
            val f = outCubic(span(t, 0.08f, 1.35f))
            val startX = cx - w / 2f - size
            val x = startX + (wg.right - startX) * f
            val y = cy - dp(14f) * (1f - f) * (1f - f)
            val touch = span(t, 1.2f, 1.6f)
            val bump = sin(touch * PI.toFloat()) * dp(1.2f)
            contrail(c, x, y, size, f, alpha, rightward = true)
            glyph(c, Glyph.PLANE, x, y - bump, size, Color.WHITE, alpha * (1f - 0.55f * span(t, 1.8f, 2.4f)), rot = 90f + 12f * (1f - f))
            // …while the signal comes back, bar by bar.
            signalBars(c, wg.left, cy, wg.size, span(t, 0.55f, 1.45f), Color.WHITE, alpha)
        }
    }

    private fun contrail(c: Canvas, x: Float, y: Float, size: Float, f: Float, alpha: Float, rightward: Boolean) {
        if (f <= 0.02f || f >= 0.999f) return
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.strokeWidth = dp(1.6f)
        val dir = if (rightward) -1f else 1f
        for (i in 1..4) {
            val l = x + dir * (size * 0.45f + i * dp(7f))
            stroke.alpha = a255(alpha * (0.5f - i * 0.1f) * (1f - f))
            c.drawLine(l, y, l + dir * dp(4f), y, stroke)
        }
    }

    /** Broadcast arcs opening to the right, repeating. */
    private fun waves(c: Canvas, x: Float, cy: Float, size: Float, t: Float, alpha: Float, color: Int) {
        if (t < 0f || alpha <= 0.01f) return
        stroke.shader = null
        stroke.color = color
        stroke.strokeWidth = dp(1.8f)
        for (i in 0 until 3) {
            val phase = ((t * 0.9f - i * 0.28f) % 1f + 1f) % 1f
            val rr = size * (0.25f + 0.55f * phase)
            stroke.alpha = a255(alpha * (1f - phase) * 0.95f)
            rect.set(x - rr, cy - rr, x + rr, cy + rr)
            c.drawArc(rect, -42f, 84f, false, stroke)
        }
    }

    private fun silent(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float) {
        val swing = 26f * exp(-3.2f * t) * sin(t * 18f)
        glyph(c, Glyph.BELL, wg.left, cy, wg.size, Color.WHITE, alpha, rot = swing)
        // Red slash cuts across the bell.
        val k = outCubic(span(t, 0.45f, 0.85f))
        if (k > 0f) {
            val half = wg.size * 0.42f
            stroke.shader = null
            stroke.strokeWidth = dp(2.6f)
            stroke.color = Color.BLACK
            stroke.alpha = a255(alpha)
            val x0 = wg.left - half; val y0 = cy - half
            val x1 = x0 + 2f * half * k; val y1 = y0 + 2f * half * k
            stroke.strokeWidth = dp(4.6f)
            c.drawLine(x0, y0, x1, y1, stroke)
            stroke.strokeWidth = dp(2.2f)
            stroke.color = Color.WHITE
            stroke.alpha = a255(alpha)
            c.drawLine(x0, y0, x1, y1, stroke)
        }
        toggle(c, wg.right, cy, wg.size, span(t, 0.25f, 0.75f), Color.WHITE, alpha, toOn = false)
    }

    /** A little iOS switch. [p] = progress of the flip. */
    private fun toggle(c: Canvas, x: Float, cy: Float, size: Float, p: Float, color: Int, alpha: Float, toOn: Boolean) {
        val tw = size * 1.25f
        val th = size * 0.72f
        val k = springy(p).coerceIn(-0.1f, 1.1f)
        val pos = if (toOn) k else 1f - k
        val lit = pos.coerceIn(0f, 1f)
        fill.shader = null
        fill.color = blend(0xFF3A3A3C.toInt(), 0xFFE5E5EA.toInt(), lit)
        fill.alpha = a255(alpha)
        c.drawRoundRect(x - tw / 2f, cy - th / 2f, x + tw / 2f, cy + th / 2f, th / 2f, th / 2f, fill)
        val kr = th / 2f - dp(2f)
        val kx = x - tw / 2f + th / 2f + (tw - th) * pos
        fill.color = blend(Color.WHITE, 0xFF1C1C1E.toInt(), lit)
        fill.alpha = a255(alpha)
        // Knob stretches while it travels (liquid).
        val stretch = dp(3f) * sin(p.coerceIn(0f, 1f) * PI.toFloat())
        c.drawRoundRect(kx - kr - stretch / 2f, cy - kr, kx + kr + stretch / 2f, cy + kr, kr, kr, fill)
    }

    private fun ring(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float) {
        val swing = 30f * exp(-1.4f * t) * sin(t * 17f)
        glyph(c, Glyph.BELL, wg.left, cy, wg.size, Color.WHITE, alpha, rot = swing)
        waves(c, wg.right - wg.size * 0.45f, cy, wg.size * 1.1f, t, alpha * span(t, 0.1f, 0.3f), Color.WHITE)
    }

    private fun vibrate(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float) {
        // Two buzz bursts, like the motor.
        val b1 = if (t < 0.7f) exp(-2.5f * t) else 0f
        val b2 = if (t in 1.0f..1.7f) exp(-2.5f * (t - 1f)) else 0f
        val amp = (b1 + b2) * dp(3.2f)
        val dx = sin(t * 95f) * amp
        glyph(c, Glyph.VIBRATE, wg.left + dx, cy, wg.size, Color.WHITE, alpha, rot = sin(t * 95f) * (b1 + b2) * 6f)
        // A travelling wave on the right.
        val half = wg.size * 0.75f
        path.reset()
        val n = 28
        for (i in 0..n) {
            val u = i / n.toFloat()
            val x = wg.right - half + 2f * half * u
            val env = sin(u * PI.toFloat())
            val y = cy + sin(u * 14f - t * 14f) * dp(5f) * env * (0.35f + 0.65f * (b1 + b2 + 0.25f).coerceAtMost(1f))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.strokeWidth = dp(1.8f)
        stroke.alpha = a255(alpha * 0.85f * span(t, 0f, 0.2f))
        c.drawPath(path, stroke)
    }

    /** Wi-Fi style arcs going dark one by one (lost) or lighting up (back), with a cloud. */
    private fun network(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float, on: Boolean) {
        val baseY = cy + wg.size * 0.38f
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.strokeWidth = dp(2f)
        for (i in 0 until 3) {
            val k = if (on) span(t, 0.15f + i * 0.22f, 0.4f + i * 0.22f) else 1f - span(t, 0.15f + (2 - i) * 0.22f, 0.4f + (2 - i) * 0.22f)
            stroke.alpha = a255(alpha * (0.22f + 0.78f * k))
            val rr = wg.size * (0.28f + 0.3f * i)
            rect.set(wg.left - rr, baseY - rr, wg.left + rr, baseY + rr)
            c.drawArc(rect, -135f, 90f, false, stroke)
        }
        fill.shader = null
        fill.color = Color.WHITE
        fill.alpha = a255(alpha)
        c.drawCircle(wg.left, baseY, dp(2f), fill)
        if (!on) {
            val k = outCubic(span(t, 0.85f, 1.2f))
            if (k > 0f) {
                val half = wg.size * 0.45f
                stroke.alpha = a255(alpha)
                stroke.strokeWidth = dp(2f)
                c.drawLine(wg.left - half, cy - half, wg.left - half + 2f * half * k, cy - half + 2f * half * k, stroke)
            }
        }
        val cloudA = if (on) 0.35f + 0.65f * span(t, 0.6f, 1.0f) else 1f - 0.6f * span(t, 0.3f, 0.9f)
        glyph(c, Glyph.CLOUD, wg.right, cy, wg.size, Color.WHITE, alpha * cloudA)
        if (on) doneTick(c, wg.right + wg.size * 0.42f, cy + wg.size * 0.3f, wg.size * 0.5f, t - 0.9f, alpha, Color.WHITE)
    }

    /** Overheating: a thermometer filling up and heat shimmering off it. */
    private fun hot(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float) {
        val s = wg.size
        val x = wg.left
        val bulbR = s * 0.2f
        val bulbY = cy + s * 0.28f
        val stemW = s * 0.18f
        val stemTop = cy - s * 0.42f
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.alpha = a255(alpha * 0.6f)
        stroke.strokeWidth = dp(1.4f)
        c.drawRoundRect(x - stemW / 2f, stemTop, x + stemW / 2f, bulbY, stemW / 2f, stemW / 2f, stroke)
        val red = 0xFFFF453A.toInt()
        fill.shader = null
        fill.color = red
        fill.alpha = a255(alpha)
        c.drawCircle(x, bulbY, bulbR, fill)
        val rise = outCubic(span(t, 0.2f, 1.3f)) * (0.8f + 0.06f * sin(t * 6f))
        val top = bulbY - (bulbY - stemTop - dp(2f)) * rise
        c.drawRoundRect(x - stemW * 0.28f, top, x + stemW * 0.28f, bulbY, stemW * 0.28f, stemW * 0.28f, fill)
        // Heat waves rising on the right.
        stroke.color = Color.WHITE
        stroke.strokeWidth = dp(1.6f)
        for (i in 0 until 3) {
            val px = wg.right + (i - 1) * s * 0.36f
            path.reset()
            val drift = (t * 0.9f + i * 0.33f) % 1f
            for (j in 0..14) {
                val u = j / 14f
                val yy = cy + s * 0.45f - u * s * 0.9f - drift * dp(3f)
                val xx = px + sin(u * 9f + t * 5f + i) * dp(1.8f)
                if (j == 0) path.moveTo(xx, yy) else path.lineTo(xx, yy)
            }
            stroke.alpha = a255(alpha * (0.35f + 0.4f * sin(t * 3f + i).let { it * it }))
            c.drawPath(path, stroke)
        }
    }

    /** Casting: the cast glyph with signal arcs pulsing out of its corner. */
    private fun cast(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float) {
        glyph(c, Glyph.CAST, wg.left, cy, wg.size, Color.WHITE, alpha)
        fill.shader = null
        for (i in 0 until 3) {
            val on = 0.5f + 0.5f * sin(t * 4f - i * 0.9f)
            fill.color = Color.WHITE
            fill.alpha = a255(alpha * (0.25f + 0.75f * on))
            c.drawCircle(wg.right + (i - 1) * dp(7f), cy, dp(2.4f), fill)
        }
    }

    /** Alarm bell, ringing in bursts. */
    fun alarmBell(c: Canvas, x: Float, y: Float, size: Float, t: Float, alpha: Float) {
        val ph = t % 1.6f
        val swing = if (ph < 0.9f) 24f * sin(ph * 30f) * (1f - ph / 0.9f) else 0f
        glyph(c, Glyph.BELL, x, y, size, Color.WHITE, alpha, rot = swing)
    }

    private var volShown = -1f

    /** Volume: speaker with waves for the level on the left, a slim live slider on the right. */
    private fun volume(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float, level: Float) {
        volShown = if (volShown < 0f || t < 0.05f) level else volShown + (level - volShown) * 0.25f
        val v = volShown.coerceIn(0f, 1f)
        val sx = wg.left - wg.size * 0.22f
        // Speaker body.
        path.reset()
        val s = wg.size
        path.moveTo(sx - s * 0.32f, cy - s * 0.14f)
        path.lineTo(sx - s * 0.12f, cy - s * 0.14f)
        path.lineTo(sx + s * 0.12f, cy - s * 0.34f)
        path.lineTo(sx + s * 0.12f, cy + s * 0.34f)
        path.lineTo(sx - s * 0.12f, cy + s * 0.14f)
        path.lineTo(sx - s * 0.32f, cy + s * 0.14f)
        path.close()
        fill.shader = null
        fill.color = Color.WHITE
        fill.alpha = a255(alpha)
        c.drawPath(path, fill)
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.strokeWidth = dp(1.6f)
        if (v <= 0.001f) {
            stroke.alpha = a255(alpha)
            val x0 = sx + s * 0.28f
            c.drawLine(x0, cy - s * 0.14f, x0 + s * 0.28f, cy + s * 0.14f, stroke)
            c.drawLine(x0, cy + s * 0.14f, x0 + s * 0.28f, cy - s * 0.14f, stroke)
        } else {
            for (i in 0 until 3) {
                val on = ((v * 3f) - i).coerceIn(0f, 1f)
                stroke.alpha = a255(alpha * (0.2f + 0.8f * on))
                val rr = s * (0.26f + 0.17f * i)
                rect.set(sx + s * 0.06f - rr, cy - rr, sx + s * 0.06f + rr, cy + rr)
                c.drawArc(rect, -40f, 80f, false, stroke)
            }
        }
        // Slider.
        val l = wg.right - wg.size * 1.05f
        val r = wg.right + wg.size * 1.05f
        val h = dp(5f)
        fill.color = Color.WHITE
        fill.alpha = a255(alpha * 0.2f)
        c.drawRoundRect(l, cy - h / 2f, r, cy + h / 2f, h / 2f, h / 2f, fill)
        fill.alpha = a255(alpha)
        val fr = l + (r - l) * v
        if (fr - l > h * 0.6f) c.drawRoundRect(l, cy - h / 2f, max(fr, l + h), cy + h / 2f, h / 2f, h / 2f, fill)
    }

    private fun sparkle(c: Canvas, x: Float, y: Float, s: Float, color: Int, alpha: Float) {
        if (s <= 0.1f || alpha <= 0.01f) return
        path.reset()
        path.moveTo(x, y - s)
        path.quadTo(x, y, x + s, y)
        path.quadTo(x, y, x, y + s)
        path.quadTo(x, y, x - s, y)
        path.quadTo(x, y, x, y - s)
        path.close()
        fill.shader = null
        fill.color = color
        fill.alpha = a255(alpha)
        c.drawPath(path, fill)
    }

    private fun moon(c: Canvas, wg: Wings, cy: Float, h: Float, t: Float, alpha: Float, on: Boolean) {
        val purple = Color.WHITE
        if (on) {
            val k = springy(span(t, 0f, 1.1f))
            val y = cy + h * (1f - k)
            glyph(c, Glyph.MOON, wg.left, y, wg.size, purple, alpha, rot = -50f * (1f - k))
            // Stars twinkle in one after another.
            val stars = floatArrayOf(-0.55f, -0.22f, 0.0f, 0.35f, 0.5f, -0.1f)
            for (i in 0 until 3) {
                val appear = span(t, 0.35f + i * 0.22f, 0.65f + i * 0.22f)
                val tw = 0.65f + 0.35f * sin(t * 4.2f + i * 2.1f)
                val sx = wg.right + wg.size * stars[i * 2]
                val sy = cy + wg.size * stars[i * 2 + 1]
                sparkle(c, sx, sy, dp(3.2f + i * 0.9f) * springy(appear) * tw, Color.WHITE, alpha * appear)
            }
        } else {
            val k = inOut(span(t, 0.1f, 0.9f))
            glyph(c, Glyph.MOON, wg.left, cy + h * k, wg.size, purple, alpha * (1f - k), rot = 40f * k)
            sun(c, wg.right, cy + h * (1f - springy(span(t, 0.45f, 1.5f))), wg.size, t, alpha)
            sun(c, wg.left, cy + h * (1f - springy(span(t, 0.6f, 1.6f))), wg.size, t, alpha * span(t, 0.6f, 0.8f))
        }
    }

    private fun sun(c: Canvas, x: Float, y: Float, size: Float, t: Float, alpha: Float) {
        if (alpha <= 0.01f) return
        val yellow = Color.WHITE
        fill.shader = null
        fill.color = yellow
        fill.alpha = a255(alpha)
        c.drawCircle(x, y, size * 0.2f, fill)
        stroke.shader = null
        stroke.color = yellow
        stroke.alpha = a255(alpha)
        stroke.strokeWidth = dp(1.8f)
        val rot = t * 0.8f
        for (i in 0 until 8) {
            val ang = rot + i * (PI.toFloat() / 4f)
            val r0 = size * 0.31f
            val r1 = size * (0.42f + 0.04f * sin(t * 5f + i))
            c.drawLine(x + cos(ang) * r0, y + sin(ang) * r0, x + cos(ang) * r1, y + sin(ang) * r1, stroke)
        }
    }

    /**
     * Premium cell: hairline shell, nub, a crisp gradient charge with a soft glass highlight
     * and (while charging) a slow sheen gliding through it.
     */
    /**
     * iOS-style cell: hairline shell and nub, a solid light charge with a soft glow, and (while
     * charging) a slow sheen gliding through it. Red only when low.
     */
    fun battery(c: Canvas, l: Float, top: Float, bw: Float, bh: Float, level: Float, alpha: Float, t: Float, charging: Boolean, scheme: Int = SCHEME_GREEN) {
        val rr = bh * 0.32f
        val line = max(dp(1f), bh * 0.05f)
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.alpha = a255(alpha * 0.38f)
        stroke.strokeWidth = line
        c.drawRoundRect(l + line / 2f, top + line / 2f, l + bw - line / 2f, top + bh - line / 2f, rr, rr, stroke)
        fill.shader = null
        fill.color = Color.WHITE
        fill.alpha = a255(alpha * 0.38f)
        val nubW = max(dp(1.5f), bw * 0.04f)
        c.drawRoundRect(l + bw + line * 0.8f, top + bh * 0.35f, l + bw + line * 0.8f + nubW, top + bh * 0.65f, nubW, nubW, fill)

        val inset = line + max(dp(1.3f), bh * 0.075f)
        val fl = l + inset
        val ft = top + inset
        val fb = top + bh - inset
        val full = l + bw - inset - fl
        val fr = fl + full * level.coerceIn(0.04f, 1f)
        val ir = (rr - inset * 0.6f).coerceAtLeast(dp(1.5f))
        val col = when (scheme) {
            SCHEME_RED -> 0xFFFF5A52.toInt()
            SCHEME_AMBER -> 0xFFFFD60A.toInt()
            else -> Color.WHITE
        }
        // Soft glow first, then the crisp charge.
        glowFill.color = col
        glowFill.alpha = a255(alpha * (if (charging) 0.42f + 0.12f * sin(t * 2.2f) else 0.3f))
        c.drawRoundRect(fl, ft, fr, fb, ir, ir, glowFill)
        fill.color = col
        fill.alpha = a255(alpha)
        c.drawRoundRect(fl, ft, fr, fb, ir, ir, fill)
        if (charging && fr - fl > dp(6f)) {
            val ph = (t % 2.8f) / 2.8f
            val band = max(dp(12f), (fr - fl) * 0.5f)
            val sx = fl - band + (fr - fl + 2f * band) * inOut(ph)
            val s = c.save()
            c.clipRect(fl, ft, fr, fb)
            fill.shader = android.graphics.LinearGradient(sx - band / 2f, 0f, sx + band / 2f, 0f,
                intArrayOf(0x00000000, 0x22000000, 0x00000000), null, android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(sx - band / 2f, ft, sx + band / 2f, fb, fill)
            c.restoreToCount(s)
        }
        fill.shader = null
    }

    private fun saver(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float, on: Boolean) {
        val pop = 1f + 0.22f * exp(-4f * t) * sin(t * 14f)
        glyph(c, Glyph.BOLT, wg.left, cy, wg.size * 0.9f, Color.WHITE, alpha, scale = pop)
        val k = span(t, 0.25f, 0.9f)
        val bw = wg.size * 1.45f
        val bh = wg.size * 0.7f
        // Cell drains to a calm amber when saving, refills green when it's off.
        val lvl = if (on) 0.62f - 0.12f * outCubic(k) else 0.5f + 0.12f * outCubic(k)
        battery(c, wg.right - bw / 2f, cy - bh / 2f, bw, bh, lvl, alpha, t, charging = false,
            scheme = if (on == (k > 0.5f)) SCHEME_AMBER else SCHEME_GREEN)
    }

    private fun headset(c: Canvas, wg: Wings, cy: Float, h: Float, t: Float, alpha: Float) {
        val drop = springy(span(t, 0f, 1.2f))
        glyph(c, Glyph.OUTPUT, wg.left, cy - h * (1f - drop), wg.size, Color.WHITE, alpha)
        val bars = 4
        val bw = dp(3f)
        val gap = dp(2.6f)
        val total = bars * bw + (bars - 1) * gap
        fill.shader = null
        fill.color = Color.WHITE
        val on = span(t, 0.4f, 0.7f)
        for (i in 0 until bars) {
            val ph = t * (6f + i * 1.7f) + i * 1.3f
            val bh = (dp(4f) + dp(11f) * (0.5f + 0.5f * sin(ph))) * on
            val l = wg.right - total / 2f + i * (bw + gap)
            fill.alpha = a255(alpha * on)
            c.drawRoundRect(l, cy - bh / 2f, l + bw, cy + bh / 2f, bw / 2f, bw / 2f, fill)
        }
    }

    private fun hotspot(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float, on: Boolean) {
        val green = Color.WHITE
        val col = if (on) green else 0xFF8E8E93.toInt()
        fill.shader = null
        stroke.shader = null
        // Core dot.
        val core = if (on) springy(span(t, 0f, 0.6f)) else 1f - span(t, 1.0f, 1.6f) * 0.4f
        fill.color = col
        fill.alpha = a255(alpha)
        c.drawCircle(wg.left, cy, dp(3.4f) * core, fill)
        // Radar rings: outward when switching on, collapsing inward when switching off.
        stroke.color = col
        stroke.strokeWidth = dp(1.7f)
        for (i in 0 until 3) {
            val raw = ((t * 0.85f - i * 0.33f) % 1f + 1f) % 1f
            val ph = if (on) raw else 1f - raw
            val fade = if (on) 1f else (1f - span(t, 1.2f, 1.9f))
            val rr = wg.size * (0.15f + 0.85f * ph)
            stroke.alpha = a255(alpha * (1f - ph) * fade * if (t < i * 0.33f) 0f else 1f)
            c.drawCircle(wg.left, cy, rr, stroke)
        }
        // Devices on the right linking up one by one.
        for (i in 0 until 3) {
            val x = wg.right + (i - 1) * dp(8.5f)
            val k = if (on) springy(span(t, 0.45f + i * 0.2f, 0.95f + i * 0.2f)) else 1f - span(t, 0.2f + (2 - i) * 0.18f, 0.5f + (2 - i) * 0.18f)
            fill.color = if (on) Color.WHITE else 0xFF8E8E93.toInt()
            fill.alpha = a255(alpha * k.coerceIn(0f, 1f))
            c.drawCircle(x, cy, dp(2.8f) * k.coerceAtLeast(0f), fill)
        }
    }

    /** Watch link lost: the watch, and the link dots between it and the phone fading out. */
    private fun watchOff(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float) {
        val wobble = 10f * exp(-3f * t) * sin(t * 16f)
        glyph(c, Glyph.WATCH, wg.left, cy, wg.size, Color.WHITE, alpha, rot = wobble)
        fill.shader = null
        for (i in 0 until 3) {
            val k = 1f - span(t, 0.3f + i * 0.2f, 0.6f + i * 0.2f)
            fill.color = Color.WHITE
            fill.alpha = a255(alpha * (0.25f + 0.75f * k))
            c.drawCircle(wg.right + (i - 1) * dp(8f), cy, dp(2.4f) * (0.6f + 0.4f * k), fill)
        }
        val cut = outCubic(span(t, 0.9f, 1.2f))
        if (cut > 0f) {
            stroke.shader = null
            stroke.color = Color.WHITE
            stroke.alpha = a255(alpha)
            stroke.strokeWidth = dp(1.8f)
            val h = wg.size * 0.35f
            c.drawLine(wg.right - h * 0.6f, cy - h, wg.right - h * 0.6f + 1.2f * h * cut, cy - h + 2f * h * cut, stroke)
        }
    }

    /**
     * S Pen: out — the pen springs up out of its slot and gives a little "ready" wiggle, with a
     * glint on the right; in — it slides down home and a tick confirms it's attached.
     */
    private fun pen(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float, out: Boolean) {
        val size = wg.size
        val slotY = cy + size * 0.42f
        // The slot: a short hairline the pen lives in.
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.strokeWidth = dp(1.4f)
        stroke.alpha = a255(alpha * 0.35f)
        c.drawLine(wg.left - size * 0.45f, slotY, wg.left + size * 0.45f, slotY, stroke)
        val k = if (out) springy(span(t, 0.05f, 0.9f)) else 1f - outCubic(span(t, 0.1f, 0.7f))
        val drop = (1f - k) * size * 0.9f
        val wiggle = if (out) 9f * exp(-3.5f * (t - 0.8f).coerceAtLeast(0f)) * sin((t - 0.8f).coerceAtLeast(0f) * 18f) else 0f
        val sv = c.save()
        c.clipRect(wg.left - size, cy - size * 1.2f, wg.left + size, slotY)
        glowingGlyph(c, Glyph.PEN, wg.left, cy - size * 0.05f + drop, size * 0.82f, Color.WHITE, alpha, glow = 0.35f)
        c.restoreToCount(sv)
        if (out) {
            // A four-point glint pops on the right as the pen comes free.
            val g = springy(span(t, 0.5f, 1.2f))
            val r = size * 0.32f * g
            if (r > 0.5f) {
                val sv2 = c.save()
                c.rotate(wiggle * 2f, wg.right, cy)
                path.reset()
                path.moveTo(wg.right, cy - r)
                path.quadTo(wg.right, cy, wg.right + r, cy)
                path.quadTo(wg.right, cy, wg.right, cy + r)
                path.quadTo(wg.right, cy, wg.right - r, cy)
                path.quadTo(wg.right, cy, wg.right, cy - r)
                path.close()
                glowFill.color = Color.WHITE
                glowFill.alpha = a255(alpha * 0.5f)
                c.drawPath(path, glowFill)
                fill.shader = null
                fill.color = Color.WHITE
                fill.alpha = a255(alpha)
                c.drawPath(path, fill)
                c.restoreToCount(sv2)
            }
        } else {
            doneTick(c, wg.right, cy, size * 0.7f, t - 0.65f, alpha, Color.WHITE)
        }
    }

    /** Battery protected: a glowing shield that breathes slowly. */
    fun drawShield(c: Canvas, x: Float, y: Float, size: Float, t: Float, alpha: Float) {
        val b = 0.5f + 0.5f * sin(t * 1.6f)
        // Drawn as a real path (not an icon font): flat top corners, curved sides meeting in a point.
        val w = size * 0.74f
        val h = size * 0.9f
        val top = y - h / 2f
        val p = android.graphics.Path().apply {
            moveTo(x, top)
            lineTo(x + w / 2f, top + h * 0.16f)
            lineTo(x + w / 2f, top + h * 0.48f)
            cubicTo(x + w / 2f, top + h * 0.78f, x + w * 0.22f, top + h * 0.93f, x, top + h)
            cubicTo(x - w * 0.22f, top + h * 0.93f, x - w / 2f, top + h * 0.78f, x - w / 2f, top + h * 0.48f)
            lineTo(x - w / 2f, top + h * 0.16f)
            close()
        }
        glowFill.color = Color.WHITE
        glowFill.alpha = a255(alpha * (0.3f + 0.25f * b))
        c.drawPath(p, glowFill)
        fill.shader = null
        fill.color = Color.WHITE
        fill.alpha = a255(alpha)
        c.drawPath(p, fill)
        // A small check cut into it, in black.
        stroke.shader = null
        stroke.color = Color.BLACK
        stroke.alpha = a255(alpha)
        stroke.strokeWidth = size * 0.09f
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeJoin = Paint.Join.ROUND
        val ck = android.graphics.Path().apply {
            moveTo(x - w * 0.2f, y + h * 0.02f)
            lineTo(x - w * 0.04f, y + h * 0.17f)
            lineTo(x + w * 0.22f, y - h * 0.12f)
        }
        c.drawPath(ck, stroke)
    }

    /** Hotspot: the antenna with signal rings rolling outward. */
    private fun hotspotScene(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float) {
        val size = wg.size
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.strokeWidth = dp(1.3f)
        for (i in 0 until 2) {
            val ph = ((t * 0.6f) + i * 0.5f) % 1f
            stroke.alpha = a255(alpha * (1f - ph) * 0.55f)
            c.drawCircle(wg.left, cy, size * (0.3f + 0.4f * ph), stroke)
        }
        glowingGlyph(c, Glyph.HOTSPOT, wg.left, cy, size * 0.62f, Color.WHITE, alpha, glow = 0.3f)
    }

    /** Live Translate: two voices taking turns, drawn as two little bar groups trading height. */
    private fun translateScene(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float) {
        val size = wg.size
        val turn = (sin(t * 1.6f) + 1f) / 2f
        fill.shader = null
        for (side in 0..1) {
            val k = if (side == 0) turn else 1f - turn
            val bx = wg.left - size * 0.28f + side * size * 0.5f
            for (i in 0 until 3) {
                val h = size * (0.16f + 0.42f * k * (0.5f + 0.5f * sin(t * 9f + i * 1.7f + side)))
                fill.color = Color.WHITE
                fill.alpha = a255(alpha * (0.45f + 0.55f * k))
                c.drawRoundRect(bx + i * size * 0.13f, cy - h / 2f, bx + i * size * 0.13f + size * 0.07f, cy + h / 2f, size * 0.04f, size * 0.04f, fill)
            }
        }
    }

    private fun bluetooth(c: Canvas, wg: Wings, cy: Float, t: Float, alpha: Float, device: Glyph, battery: Float? = null) {
        val blue = Color.WHITE
        val pop = springy(span(t, 0f, 0.8f))
        glyph(c, Glyph.BLUETOOTH, wg.left, cy, wg.size, blue, alpha, scale = pop)
        // A ring pulses off the rune.
        val ph = span(t, 0.15f, 0.95f)
        stroke.shader = null
        stroke.color = blue
        stroke.strokeWidth = dp(1.6f)
        stroke.alpha = a255(alpha * (1f - ph) * if (ph > 0f) 1f else 0f)
        c.drawCircle(wg.left, cy, wg.size * (0.4f + 0.5f * ph), stroke)
        // The device drops in on the right with a tick.
        val d = springy(span(t, 0.5f, 1.4f))
        glyph(c, if (device == Glyph.BLUETOOTH) Glyph.OUTPUT else device, wg.right, cy, wg.size * (if (battery != null) 0.72f else 1f), Color.WHITE, alpha * span(t, 0.5f, 0.7f), scale = d)
        if (battery != null) {
            // Battery ring around the Buds, filling to their charge.
            val rr = wg.size * 0.56f
            val fillK = outCubic(span(t, 0.3f, 1.3f))
            stroke.shader = null
            stroke.strokeWidth = dp(2.2f)
            stroke.color = Color.WHITE
            stroke.alpha = a255(alpha * 0.18f)
            c.drawCircle(wg.right, cy, rr, stroke)
            stroke.color = if (battery <= 0.2f) 0xFFFF6961.toInt() else Color.WHITE
            stroke.alpha = a255(alpha)
            rect.set(wg.right - rr, cy - rr, wg.right + rr, cy + rr)
            c.drawArc(rect, -90f, 360f * battery * fillK, false, stroke)
        }
    }

    // ═════════════════════════════════════════════════════════════════
    //  Charging (stays in the island until unplugged)
    // ═════════════════════════════════════════════════════════════════
    /** Left wing of the compact pill while charging. The percentage is drawn by the island. */
    /** Left wing of the compact pill while charging. The percentage is drawn by the island. */
    fun drawCharging(c: Canvas, a: LiveActivity, cx: Float, cy: Float, w: Float, h: Float, r: Float, camGap: Float, t: Float, alpha: Float, color: Int, contentH: Float = h) {
        val wg = wings(cx, w, h, camGap, contentH)
        val s = clipToPill(c, cx, cy, w, h, r)
        val level = a.batteryLevel ?: 0.5f
        val low = level <= 0.2f
        val col = if (low) 0xFFFF5A52.toInt() else Color.WHITE
        val breathe = 0.5f + 0.5f * sin(t * 2.2f)
        // Same design as before, with a stronger soft glow behind it.
        halo.color = col
        halo.alpha = a255(alpha * (0.22f + 0.18f * breathe))
        c.drawCircle(wg.left, cy, wg.size * 0.42f, halo)
        if (a.variant == "wireless") {
            // Wireless: a thin level ring around the bolt, one quiet ripple off the coil.
            val rr = wg.size * 0.44f
            val ph = (t * 0.35f) % 1f
            stroke.shader = null
            stroke.color = Color.WHITE
            stroke.strokeWidth = dp(1f)
            stroke.alpha = a255(alpha * (1f - ph) * 0.35f)
            c.drawCircle(wg.left, cy, rr + dp(2f) + dp(9f) * inOut(ph), stroke)
            stroke.strokeWidth = dp(2f)
            stroke.alpha = a255(alpha * 0.16f)
            c.drawCircle(wg.left, cy, rr, stroke)
            rect.set(wg.left - rr, cy - rr, wg.left + rr, cy + rr)
            glowFill.style = Paint.Style.STROKE
            glowFill.strokeWidth = dp(4f)
            glowFill.color = col
            glowFill.alpha = a255(alpha * (0.6f + 0.3f * breathe))
            c.drawArc(rect, -90f, 360f * level, false, glowFill)
            glowFill.style = Paint.Style.FILL
            stroke.color = col
            stroke.alpha = a255(alpha)
            c.drawArc(rect, -90f, 360f * level, false, stroke)
            glowingGlyph(c, Glyph.BOLT, wg.left, cy, wg.size * 0.5f, Color.WHITE, alpha, glow = 0.7f + 0.3f * breathe)
        } else {
            // Wired: just a crisp bolt with a soft breathing halo; the % sits on the right.
            glowingGlyph(c, Glyph.BOLT, wg.left, cy, wg.size * 0.78f, col, alpha, glow = 0.75f + 0.25f * breathe,
                scale = 1f + 0.03f * breathe)
            glowingGlyph(c, Glyph.BOLT, wg.left, cy, wg.size * 0.78f, col, alpha * 0.45f * breathe, glow = 1f,
                scale = 1f + 0.03f * breathe)
        }
        c.restoreToCount(s)
    }

    // ═════════════════════════════════════════════════════════════════
    //  Lock / unlock
    // ═════════════════════════════════════════════════════════════════
    fun drawPadlock(c: Canvas, cx: Float, cy: Float, size: Float, open: Float, alpha: Float) {
        if (alpha <= 0.01f) return
        val bw = size * 0.68f
        val bh = size * 0.52f
        val bodyTop = cy - bh * 0.08f
        val r = bw * 0.29f
        val leg = size * 0.12f
        // Shackle first (behind the body).
        path.reset()
        path.moveTo(cx - r, bodyTop + dp(1f))
        path.lineTo(cx - r, bodyTop - leg)
        path.arcTo(cx - r, bodyTop - leg - r, cx + r, bodyTop - leg + r, 180f, 180f, false)
        path.lineTo(cx + r, bodyTop + dp(1f))
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.alpha = a255(alpha)
        stroke.strokeWidth = size * 0.1f
        val s = c.save()
        c.translate(0f, -size * 0.16f * open)
        c.rotate(-28f * open, cx + r, bodyTop)
        c.drawPath(path, stroke)
        c.restoreToCount(s)
        fill.shader = null
        fill.color = Color.WHITE
        fill.alpha = a255(alpha)
        c.drawRoundRect(cx - bw / 2f, bodyTop, cx + bw / 2f, bodyTop + bh, size * 0.13f, size * 0.13f, fill)
        // Keyhole.
        fill.color = Color.BLACK
        fill.alpha = a255(alpha)
        val ky = bodyTop + bh * 0.45f
        c.drawCircle(cx, ky, size * 0.055f, fill)
        c.drawRoundRect(cx - size * 0.025f, ky, cx + size * 0.025f, ky + bh * 0.28f, size * 0.02f, size * 0.02f, fill)
    }

    /**
     * Unlock film, [u] seconds after the phone unlocked; [grow] 0→1 as the island swells into
     * its rounded square. Shackle pops → shock-wave + sparks → padlock folds into a tick.
     */
    fun drawUnlock(c: Canvas, cx: Float, cy: Float, size: Float, u: Float, open: Float, grow: Float) {
        val lockOut = span(u, 0.85f, 1.15f)
        val lockScale = 1f - 0.45f * inCubic(lockOut)
        val s = c.save()
        c.scale(lockScale, lockScale, cx, cy)
        drawPadlock(c, cx, cy, size, open, 1f - lockOut)
        c.restoreToCount(s)

        // Shock-wave ring.
        val wv = span(u, 0.28f, 0.95f)
        if (wv > 0f && wv < 1f) {
            stroke.shader = null
            stroke.color = Color.WHITE
            stroke.strokeWidth = dp(3.2f) * (1f - wv) + dp(0.6f)
            stroke.alpha = a255(0.85f * (1f - wv))
            c.drawCircle(cx, cy, size * (0.42f + 0.55f * outCubic(wv)) * grow, stroke)
        }
        // Sparks flying out.
        val sp = span(u, 0.3f, 1.05f)
        if (sp > 0f && sp < 1f) {
            val n = 12
            for (i in 0 until n) {
                val ang = (i / n.toFloat()) * 2f * PI.toFloat() + 0.26f
                val far = size * (0.38f + (0.5f + 0.12f * (i % 3)) * outCubic(sp)) * grow
                val x = cx + cos(ang) * far
                val y = cy + sin(ang) * far
                if (i % 2 == 0) sparkle(c, x, y, dp(3.4f) * (1f - sp), Color.WHITE, 1f - sp)
                else {
                    fill.shader = null
                    fill.color = Color.WHITE
                    fill.alpha = a255(0.9f * (1f - sp))
                    c.drawCircle(x, y, dp(1.7f) * (1f - sp * 0.5f), fill)
                }
            }
        }
        // Tick in a drawn circle.
        val ring = outCubic(span(u, 0.95f, 1.45f))
        if (ring > 0f) {
            val rr = size * 0.36f
            stroke.shader = null
            stroke.color = Color.WHITE
            stroke.alpha = 255
            stroke.strokeWidth = dp(3.2f)
            rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
            c.drawArc(rect, -90f, 360f * ring, false, stroke)
            val tick = outCubic(span(u, 1.15f, 1.55f))
            if (tick > 0f) {
                path.reset()
                path.moveTo(cx - rr * 0.42f, cy + rr * 0.02f)
                path.lineTo(cx - rr * 0.1f, cy + rr * 0.33f)
                path.lineTo(cx + rr * 0.45f, cy - rr * 0.3f)
                measure.setPath(path, false)
                seg.reset()
                measure.getSegment(0f, measure.length * tick, seg, true)
                stroke.strokeWidth = dp(3.6f)
                c.drawPath(seg, stroke)
            }
            // Gentle settle pulse once complete.
            val settle = span(u, 1.55f, 2.1f)
            if (settle > 0f && settle < 1f) {
                stroke.strokeWidth = dp(1.2f)
                stroke.alpha = a255(0.5f * (1f - settle))
                c.drawCircle(cx, cy, rr + dp(8f) * outCubic(settle), stroke)
            }
        }
    }

    // ═════════════════════════════════════════════════════════════════
    //  Workouts — a different little film for every sport
    // ═════════════════════════════════════════════════════════════════
    fun workout(c: Canvas, x: Float, y: Float, s: Float, t0: Float, variant: String, alpha: Float) {
        val paused = variant.endsWith("-paused")
        val type = variant.removeSuffix("-paused")
        val t = if (paused) 0.35f else t0
        val a = if (paused) alpha * 0.55f else alpha
        stroke.shader = null
        fill.shader = null
        when (type) {
            "run", "treadmill" -> {
                val bob = -kotlin.math.abs(sin(t * 9f)) * s * 0.07f
                glyph(c, Glyph.RUN, x, y + bob, s, Color.WHITE, a, rot = -4f)
                stroke.color = Color.WHITE
                stroke.strokeWidth = dp(1.4f)
                if (type == "run") {
                    for (i in 0 until 3) {                       // speed lines streaming back
                        val ph = ((t * 2.2f + i * 0.33f) % 1f)
                        val lx = x - s * 0.45f - ph * s * 0.45f
                        val ly = y - s * 0.15f + i * s * 0.17f
                        stroke.alpha = a255(a * (1f - ph) * 0.7f)
                        c.drawLine(lx, ly, lx - s * 0.16f, ly, stroke)
                    }
                } else {
                    val by = y + s * 0.52f                        // treadmill belt rolling
                    stroke.alpha = a255(a * 0.5f)
                    c.drawLine(x - s * 0.55f, by, x + s * 0.55f, by, stroke)
                    for (i in 0 until 4) {
                        val px = x - s * 0.55f + (((t * 0.9f + i / 4f) % 1f)) * s * 1.1f
                        stroke.alpha = a255(a)
                        c.drawLine(px, by, px - s * 0.08f, by, stroke)
                    }
                }
            }
            "walk" -> {
                val bob = -kotlin.math.abs(sin(t * 4.5f)) * s * 0.04f
                glyph(c, Glyph.WALK, x, y + bob, s, Color.WHITE, a)
                for (i in 0 until 3) {                           // footprints left behind
                    val ph = ((t * 0.8f + i / 3f) % 1f)
                    fill.color = Color.WHITE
                    fill.alpha = a255(a * (1f - ph) * 0.6f)
                    c.drawCircle(x - s * 0.3f - ph * s * 0.4f, y + s * 0.5f + (if (i % 2 == 0) -1 else 1) * dp(1.2f), dp(1.3f), fill)
                }
            }
            "cycle" -> {
                val bob = sin(t * 7f) * s * 0.015f
                val wr = s * 0.24f
                val rx = x - s * 0.3f; val fx = x + s * 0.3f; val wy = y + s * 0.2f
                stroke.color = Color.WHITE
                stroke.alpha = a255(a)
                stroke.strokeWidth = dp(1.5f)
                c.drawCircle(rx, wy, wr, stroke)
                c.drawCircle(fx, wy, wr, stroke)
                stroke.strokeWidth = dp(0.9f)
                stroke.alpha = a255(a * 0.6f)
                for (w in 0 until 2) {                           // spinning spokes
                    val cx0 = if (w == 0) rx else fx
                    for (k in 0 until 3) {
                        val ang = t * 9f + k * (PI.toFloat() / 3f)
                        c.drawLine(cx0 - cos(ang) * wr, wy - sin(ang) * wr, cx0 + cos(ang) * wr, wy + sin(ang) * wr, stroke)
                    }
                }
                stroke.alpha = a255(a)
                stroke.strokeWidth = dp(1.6f)
                val seatX = x - s * 0.08f; val seatY = y - s * 0.06f + bob
                c.drawLine(rx, wy, seatX, seatY, stroke)
                c.drawLine(seatX, seatY, x + s * 0.18f, y - s * 0.12f + bob, stroke)
                c.drawLine(x + s * 0.18f, y - s * 0.12f + bob, fx, wy, stroke)
                c.drawLine(rx, wy, x + s * 0.02f, wy, stroke)
                c.drawLine(x + s * 0.02f, wy, seatX, seatY, stroke)
                fill.color = Color.WHITE
                fill.alpha = a255(a)
                c.drawCircle(x + s * 0.06f, y - s * 0.42f + bob, s * 0.09f, fill)   // rider's head
                c.drawLine(seatX, seatY - s * 0.04f, x + s * 0.05f, y - s * 0.33f + bob, stroke)
            }
            "swim" -> {
                stroke.color = Color.WHITE
                stroke.strokeWidth = dp(1.4f)
                for (row in 0 until 2) {                         // water
                    path.reset()
                    val wy = y + s * (0.15f + row * 0.17f)
                    for (i in 0..16) {
                        val u = i / 16f
                        val px = x - s * 0.55f + u * s * 1.1f
                        val py = wy + sin(u * 10f - t * 5f + row) * dp(1.6f)
                        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    stroke.alpha = a255(a * (0.8f - row * 0.35f))
                    c.drawPath(path, stroke)
                }
                val hx = x + sin(t * 1.2f) * s * 0.05f
                val hy = y + s * 0.02f + sin(t * 6f) * dp(0.8f)
                fill.color = Color.WHITE
                fill.alpha = a255(a)
                c.drawCircle(hx, hy, s * 0.1f, fill)
                val ang = t * 5.5f                                // freestyle arm going round
                val ar = s * 0.26f
                stroke.alpha = a255(a * (0.5f + 0.5f * kotlin.math.max(0f, -sin(ang))))
                stroke.strokeWidth = dp(1.8f)
                c.drawLine(hx - s * 0.05f, hy, hx - s * 0.05f + cos(ang) * ar, hy + sin(ang) * ar * 0.8f, stroke)
            }
            "hike" -> {
                path.reset()
                path.moveTo(x - s * 0.55f, y + s * 0.38f)
                path.lineTo(x - s * 0.05f, y - s * 0.38f)
                path.lineTo(x + s * 0.18f, y - s * 0.05f)
                path.lineTo(x + s * 0.3f, y - s * 0.2f)
                path.lineTo(x + s * 0.55f, y + s * 0.38f)
                stroke.color = Color.WHITE
                stroke.alpha = a255(a * 0.8f)
                stroke.strokeWidth = dp(1.5f)
                c.drawPath(path, stroke)
                val ph = (t * 0.28f) % 1f                         // a hiker dot climbing to the summit
                val k = inOut(ph)
                val px = x - s * 0.55f + (s * 0.5f) * k
                val py = y + s * 0.38f - (s * 0.76f) * k
                fill.color = Color.WHITE
                fill.alpha = a255(a)
                c.drawCircle(px, py - dp(2f), dp(2.2f), fill)
                if (ph > 0.9f) {
                    stroke.alpha = a255(a)
                    c.drawLine(x - s * 0.05f, y - s * 0.38f, x - s * 0.05f, y - s * 0.6f, stroke)
                    fill.alpha = a255(a * span(ph, 0.9f, 0.95f))
                    c.drawRect(x - s * 0.05f, y - s * 0.6f, x + s * 0.12f, y - s * 0.5f, fill)
                }
            }
            "weights" -> {
                val ph = (t % 1.8f) / 1.8f                        // lift fast, lower slowly
                val up = if (ph < 0.35f) outCubic(ph / 0.35f) else if (ph < 0.5f) 1f else 1f - inOut((ph - 0.5f) / 0.5f)
                val by = y + s * 0.28f - s * 0.5f * up
                fill.color = Color.WHITE
                fill.alpha = a255(a)
                c.drawRoundRect(x - s * 0.4f, by - dp(1f), x + s * 0.4f, by + dp(1f), dp(1f), dp(1f), fill)
                for (side in arrayOf(-1f, 1f)) {
                    c.drawRoundRect(x + side * s * 0.42f - s * 0.07f, by - s * 0.18f, x + side * s * 0.42f + s * 0.07f, by + s * 0.18f, dp(1.5f), dp(1.5f), fill)
                    c.drawRoundRect(x + side * s * 0.3f - s * 0.05f, by - s * 0.12f, x + side * s * 0.3f + s * 0.05f, by + s * 0.12f, dp(1.2f), dp(1.2f), fill)
                }
                if (up > 0.95f) {                                 // effort sparks at the top
                    stroke.color = Color.WHITE
                    stroke.alpha = a255(a * 0.7f)
                    stroke.strokeWidth = dp(1.2f)
                    for (i in -1..1) c.drawLine(x + i * s * 0.18f, by - s * 0.3f, x + i * s * 0.24f, by - s * 0.42f, stroke)
                }
            }
            "yoga" -> {
                val breath = 0.5f + 0.5f * sin(t * 1.1f)          // slow inhale / exhale
                val r = s * (0.18f + 0.1f * breath)
                for (i in 0 until 6) {                            // lotus petals opening and closing
                    val ang = i * (PI.toFloat() / 3f) + t * 0.15f
                    val px = x + cos(ang) * r
                    val py = y + sin(ang) * r
                    fill.color = Color.WHITE
                    fill.alpha = a255(a * 0.28f)
                    c.drawCircle(px, py, s * (0.14f + 0.05f * breath), fill)
                }
                fill.alpha = a255(a)
                c.drawCircle(x, y, s * 0.08f, fill)
                stroke.color = Color.WHITE
                stroke.alpha = a255(a * 0.35f)
                stroke.strokeWidth = dp(1f)
                c.drawCircle(x, y, s * (0.42f + 0.06f * breath), stroke)
            }
            "row" -> {
                val wy = y + s * 0.25f
                stroke.color = Color.WHITE
                stroke.strokeWidth = dp(1.3f)
                stroke.alpha = a255(a * 0.5f)
                c.drawLine(x - s * 0.55f, wy + dp(3f), x + s * 0.55f, wy + dp(3f), stroke)
                fill.color = Color.WHITE
                fill.alpha = a255(a)
                path.reset()                                       // hull
                path.moveTo(x - s * 0.45f, wy - dp(2f))
                path.lineTo(x + s * 0.45f, wy - dp(2f))
                path.quadTo(x + s * 0.3f, wy + dp(3f), x, wy + dp(3f))
                path.quadTo(x - s * 0.3f, wy + dp(3f), x - s * 0.45f, wy - dp(2f))
                c.drawPath(path, fill)
                c.drawCircle(x - s * 0.02f, wy - s * 0.25f, s * 0.08f, fill)
                val ang = sin(t * 3.2f) * 0.35f + 0.55f           // oar sweeping out over the side into the water
                stroke.alpha = a255(a)
                stroke.strokeWidth = dp(1.6f)
                c.drawLine(x - s * 0.02f, wy - s * 0.2f, x + s * 0.28f, wy - s * 0.08f, stroke)     // arm to the oarlock
                c.drawLine(x + s * 0.28f, wy - s * 0.08f, x + s * 0.28f + cos(ang) * s * 0.34f, wy - s * 0.08f + sin(ang) * s * 0.34f, stroke)
            }
            "elliptical" -> {
                stroke.color = Color.WHITE
                stroke.alpha = a255(a * 0.3f)
                stroke.strokeWidth = dp(1.2f)
                rect.set(x - s * 0.42f, y - s * 0.2f, x + s * 0.42f, y + s * 0.2f)
                c.drawOval(rect, stroke)
                fill.color = Color.WHITE
                for (k in 0 until 2) {                            // two pedals, half a turn apart
                    val ang = t * 3f + k * PI.toFloat()
                    fill.alpha = a255(a)
                    c.drawCircle(x + cos(ang) * s * 0.42f, y + sin(ang) * s * 0.2f, dp(2.6f), fill)
                }
                stroke.alpha = a255(a * 0.6f)
                c.drawLine(x - s * 0.1f, y - s * 0.45f, x + cos(t * 3f) * s * 0.42f, y + sin(t * 3f) * s * 0.2f, stroke)
            }
            else -> {
                val beat = (t % 1f)                               // heart beating twice per second-ish
                val pulse = 1f + 0.16f * exp(-14f * beat) + 0.1f * exp(-14f * kotlin.math.abs(beat - 0.25f))
                glyph(c, Glyph.HEART, x, y, s * 0.85f, 0xFFFF375F.toInt(), a, scale = pulse)
            }
        }
    }

    /** PowerShare: energy flowing *out* of this phone in rings. */
    fun powerShare(c: Canvas, x: Float, y: Float, s: Float, t: Float, alpha: Float) {
        val pw = s * 0.42f
        val ph = s * 0.72f
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.alpha = a255(alpha)
        stroke.strokeWidth = dp(1.4f)
        c.drawRoundRect(x - pw / 2f, y - ph / 2f, x + pw / 2f, y + ph / 2f, dp(3f), dp(3f), stroke)
        glyph(c, Glyph.BOLT, x, y, s * 0.42f, Color.WHITE, alpha)
        for (i in 0 until 3) {
            val p = ((t * 0.5f + i / 3f) % 1f)
            stroke.color = Color.WHITE
            stroke.alpha = a255(alpha * (1f - p) * 0.8f)
            stroke.strokeWidth = dp(1.3f)
            val rr = s * (0.42f + 0.5f * p)
            rect.set(x - rr, y - rr, x + rr, y + rr)
            c.drawArc(rect, -40f, 80f, false, stroke)
            c.drawArc(rect, 140f, 80f, false, stroke)
        }
    }

    /** Tick inside a drawn circle, [t] seconds after it starts. */
    fun doneTick(c: Canvas, x: Float, y: Float, size: Float, t: Float, alpha: Float, color: Int) {
        val ring = outCubic(span(t, 0f, 0.45f))
        val rr = size / 2f
        stroke.shader = null
        stroke.color = color
        stroke.alpha = a255(alpha)
        stroke.strokeWidth = dp(1.8f)
        rect.set(x - rr, y - rr, x + rr, y + rr)
        c.drawArc(rect, -90f, 360f * ring, false, stroke)
        val tick = outCubic(span(t, 0.25f, 0.65f))
        if (tick > 0f) {
            path.reset()
            path.moveTo(x - rr * 0.42f, y + rr * 0.02f)
            path.lineTo(x - rr * 0.1f, y + rr * 0.34f)
            path.lineTo(x + rr * 0.45f, y - rr * 0.3f)
            measure.setPath(path, false)
            seg.reset()
            measure.getSegment(0f, measure.length * tick, seg, true)
            stroke.strokeWidth = dp(2f)
            c.drawPath(seg, stroke)
        }
    }

    /** Rotating arc for downloads with no known size yet. */
    fun spinner(c: Canvas, x: Float, y: Float, size: Float, t: Float, alpha: Float) {
        val rr = size / 2f
        stroke.shader = null
        stroke.color = Color.WHITE
        stroke.strokeWidth = dp(2f)
        stroke.alpha = a255(alpha * 0.18f)
        c.drawCircle(x, y, rr, stroke)
        stroke.alpha = a255(alpha)
        rect.set(x - rr, y - rr, x + rr, y + rr)
        val sweep = 70f + 60f * sin(t * 3.1f)
        c.drawArc(rect, (t * 330f) % 360f, sweep, false, stroke)
    }

    /**
     * Thin progress bar along the bottom of the pill. [f] null = busy (a segment glides across).
     */
    fun bar(c: Canvas, l: Float, r: Float, y: Float, f: Float?, t: Float, alpha: Float, done: Float) {
        val h = dp(2.6f)
        fill.shader = null
        fill.color = Color.WHITE
        fill.alpha = a255(alpha * 0.14f)
        c.drawRoundRect(l, y - h / 2f, r, y + h / 2f, h / 2f, h / 2f, fill)
        val col = blend(Color.WHITE, Color.WHITE, done)
        if (f == null) {
            val ph = (t % 1.5f) / 1.5f
            val segW = (r - l) * 0.28f
            val x0 = l - segW + (r - l + segW) * inOut(ph)
            val s = c.save()
            c.clipRect(l, y - h, r, y + h)
            fill.color = col
            fill.alpha = a255(alpha)
            c.drawRoundRect(x0, y - h / 2f, x0 + segW, y + h / 2f, h / 2f, h / 2f, fill)
            c.restoreToCount(s)
            return
        }
        val fr = l + (r - l) * f.coerceIn(0f, 1f)
        if (fr - l < h) return
        fill.color = col
        fill.alpha = a255(alpha)
        c.drawRoundRect(l, y - h / 2f, fr, y + h / 2f, h / 2f, h / 2f, fill)
        // Soft glow at the leading edge while it's moving.
        if (done < 0.5f) {
            fill.shader = android.graphics.RadialGradient(fr, y, dp(7f), 0x66FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP)
            fill.alpha = a255(alpha * (0.6f + 0.4f * sin(t * 4f)))
            c.drawCircle(fr, y, dp(7f), fill)
            fill.shader = null
        }
    }

    companion object {
        const val SCHEME_GREEN = 0
        const val SCHEME_RED = 1
        const val SCHEME_AMBER = 2
    }

    private fun blend(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(a: Int, b: Int) = (a + (b - a) * k).roundToInt().coerceIn(0, 255)
        return Color.argb(
            ch(Color.alpha(from), Color.alpha(to)), ch(Color.red(from), Color.red(to)),
            ch(Color.green(from), Color.green(to)), ch(Color.blue(from), Color.blue(to)),
        )
    }
}
