package com.day.auraglass.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.graphics.GlyphPainter
import com.day.auraglass.core.liveactivities.AccessoryType
import com.day.auraglass.core.liveactivities.FanPainter
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The MagSafe moment: a glowing ring in the accessory's colour springs open in the middle of the
 * screen (right above the magnets), a shockwave rolls out, a highlight runs once round the ring,
 * and the accessory's name sits in the middle. About 1.9 s, then the window removes itself.
 * Coming off: the ring briefly shows and shrinks away.
 */
object AccessoryRing {
    private var current: View? = null

    fun show(context: Context, name: String, color: Int, type: AccessoryType, attached: Boolean, detail: String) {
        val wm = context.getSystemService(WindowManager::class.java) ?: return
        current?.let { runCatching { wm.removeViewImmediate(it) } }
        val view = RingView(context, name, color, type, attached, detail) { v ->
            runCatching { wm.removeViewImmediate(v) }
            if (current === v) current = null
        }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "Pulse accessory ring"
        }
        if (runCatching { wm.addView(view, p) }.isSuccess) current = view
    }
}

@SuppressLint("ViewConstructor")
private class RingView(
    context: Context,
    private val name: String,
    private val color: Int,
    private val type: AccessoryType,
    private val attached: Boolean,
    private val detail: String,
    private val done: (View) -> Unit,
) : View(context) {
    private val start = SystemClock.uptimeMillis()
    private val total = if (attached) 1.95f else 0.85f
    private val density = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, 500, false)
    }
    private var sweep: SweepGradient? = null
    private var scrim: RadialGradient? = null
    private var builtFor = 0f

    private val light = blend(color, Color.WHITE, 0.55f)
    private val deep = blend(color, Color.BLACK, 0.25f)

    init {
        // A firm "snap" you can feel, like MagSafe.
        if (attached && com.day.auraglass.settings.AuraSettings.config.value.haptics) runCatching { Haptics(context).thud() }
    }

    override fun onDraw(c: Canvas) {
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        if (t >= total) { post { done(this) }; return }
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val r = min(w, h) * 0.30f
        if (builtFor != r) {
            builtFor = r
            sweep = SweepGradient(cx, cy, intArrayOf(color, light, color, deep, color), null)
            scrim = RadialGradient(cx, cy, max(w, h) * 0.75f, intArrayOf(0xB8000000.toInt(), 0x66000000, 0x00000000), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        }
        if (attached) drawAttach(c, t, cx, cy, r) else drawDetach(c, t, cx, cy, r)
        postInvalidateOnAnimation()
    }

    private fun drawAttach(c: Canvas, t: Float, cx: Float, cy: Float, r: Float) {
        val fadeIn = ease(t / 0.22f)
        val fadeOut = 1f - ease((t - 1.45f) / 0.5f)
        val a = fadeIn * fadeOut

        // Darken the screen softly round the ring so it reads on any wallpaper.
        fill.shader = scrim
        fill.alpha = (255 * a * 0.85f).roundToInt()
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        fill.shader = null

        // Ring springs open from 55 % with a little overshoot, then grows a touch as it fades.
        val spring = 1f - exp(-7.5f * t) * cos(12f * t)
        val scale = (0.55f + 0.45f * spring) * (1f + 0.05f * (1f - fadeOut))
        val rr = r * scale
        val sw = r * 0.15f

        // Shockwave rolling outward.
        val sp = (t / 0.85f).coerceIn(0f, 1f)
        if (sp < 1f) {
            val e = 1f - (1f - sp) * (1f - sp) * (1f - sp)
            stroke.shader = null
            stroke.color = light
            stroke.strokeWidth = sw * (1f - e) * 0.8f + density
            stroke.alpha = (200 * (1f - e) * fadeIn).roundToInt()
            c.drawCircle(cx, cy, r * (0.9f + 0.9f * e), stroke)
        }

        // Glow: wide soft strokes under the ring.
        stroke.shader = null
        stroke.color = color
        for ((k, al) in listOf(3.6f to 0.10f, 2.3f to 0.18f, 1.6f to 0.28f)) {
            stroke.strokeWidth = sw * k
            stroke.alpha = (255 * al * a).roundToInt()
            c.drawCircle(cx, cy, rr, stroke)
        }
        // The ring itself, its colour slowly turning.
        val sv = c.save()
        c.rotate(t * 70f, cx, cy)
        stroke.shader = sweep
        stroke.strokeWidth = sw
        stroke.alpha = (255 * a).roundToInt()
        c.drawCircle(cx, cy, rr, stroke)
        c.restoreToCount(sv)
        stroke.shader = null
        // Bright inner edge, like light catching a metal ring.
        stroke.color = Color.WHITE
        stroke.strokeWidth = density * 1.4f
        stroke.alpha = (150 * a).roundToInt()
        c.drawCircle(cx, cy, rr - sw * 0.5f, stroke)

        // A highlight runs once round the ring.
        val hp = ((t - 0.12f) / 0.9f).coerceIn(0f, 1f)
        if (hp in 0.001f..0.999f) {
            val sweepDeg = -90f + 360f * ease(hp)
            stroke.color = Color.WHITE
            stroke.strokeWidth = sw * 0.55f
            for (i in 0 until 6) {
                stroke.alpha = (230 * a * (1f - i / 6f) * (1f - hp * 0.6f)).roundToInt()
                c.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, sweepDeg - i * 7f, 7f, false, stroke)
            }
        }

        // Middle: icon, name, and the starting temperature for a cooler.
        val ca = ease((t - 0.15f) / 0.3f) * fadeOut
        if (ca > 0f) {
            val rise = (1f - ease((t - 0.15f) / 0.35f)) * r * 0.08f
            val iconSize = r * 0.42f
            val iy = cy - r * 0.2f + rise
            drawIcon(c, cx, iy, iconSize, t, ca)
            label.textSize = r * 0.17f
            label.alpha = (255 * ca).roundToInt()
            c.drawText(fitName(name, r * 1.5f), cx, cy + r * 0.27f + rise, label)
            if (detail.isNotEmpty()) {
                small.textSize = r * 0.115f
                small.color = light
                small.alpha = (230 * ca).roundToInt()
                c.drawText(detail, cx, cy + r * 0.47f + rise, small)
            }
        }
    }

    private fun drawDetach(c: Canvas, t: Float, cx: Float, cy: Float, r: Float) {
        val p = (t / total).coerceIn(0f, 1f)
        val a = (1f - ease(p)) * ease(t / 0.12f)
        val rr = r * (1f - 0.35f * ease(p))
        val sw = r * 0.10f * (1f - 0.5f * p)
        fill.shader = scrim
        fill.alpha = (150 * a).roundToInt()
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        fill.shader = null
        stroke.shader = null
        stroke.color = color
        stroke.strokeWidth = sw * 2.2f
        stroke.alpha = (50 * a).roundToInt()
        c.drawCircle(cx, cy, rr, stroke)
        stroke.shader = sweep
        stroke.strokeWidth = sw
        stroke.alpha = (220 * a).roundToInt()
        c.drawCircle(cx, cy, rr, stroke)
        stroke.shader = null
        drawIcon(c, cx, cy, r * 0.3f * (1f - 0.3f * p), t, a * 0.8f)
    }

    private fun drawIcon(c: Canvas, cx: Float, cy: Float, size: Float, t: Float, alpha: Float) {
        fill.shader = null
        fill.color = Color.WHITE
        fill.alpha = (255 * alpha).roundToInt()
        when (type) {
            // The fan spins up from still.
            AccessoryType.COOLER -> FanPainter.draw(c, cx, cy, size, 900f * t * t / (1f + t), fill)
            AccessoryType.WALLET -> GlyphPainter.draw(c, Glyph.CARD, cx, cy, size, fill)
            AccessoryType.CHARGER -> GlyphPainter.draw(c, Glyph.BOLT, cx, cy, size, fill)
            AccessoryType.MOUNT -> GlyphPainter.draw(c, Glyph.CAR, cx, cy, size, fill)
            AccessoryType.OTHER -> {
                // A little magnet ring.
                stroke.shader = null
                stroke.color = Color.WHITE
                stroke.alpha = fill.alpha
                stroke.strokeWidth = size * 0.12f
                c.drawCircle(cx, cy, size * 0.36f, stroke)
                c.drawCircle(cx, cy, size * 0.09f, fill)
            }
        }
    }

    private fun fitName(s: String, maxW: Float): String {
        if (label.measureText(s) <= maxW) return s
        var e = s
        while (e.length > 1 && label.measureText("$e…") > maxW) e = e.dropLast(1)
        return "$e…"
    }

    private fun ease(x: Float): Float {
        val v = x.coerceIn(0f, 1f)
        return (0.5f - 0.5f * cos(v * PI.toFloat()))
    }

    private fun blend(a: Int, b: Int, k: Float): Int = Color.argb(
        255,
        (Color.red(a) + (Color.red(b) - Color.red(a)) * k).roundToInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * k).roundToInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).roundToInt(),
    )
}
