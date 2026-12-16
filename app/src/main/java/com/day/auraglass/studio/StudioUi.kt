package com.day.auraglass.studio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.graphics.GlyphPainter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pulse Studio's palette: midnight glass, one confident blue, and a colour per icon. */
object Ui {
    const val BG_TOP = 0xFF0B1124.toInt()
    const val BG_BOTTOM = 0xFF03050B.toInt()
    const val CARD_TOP = 0xE6141B30.toInt()
    const val CARD_BOTTOM = 0xE60C1222.toInt()
    const val STROKE = 0x1FFFFFFF
    const val BLUE = 0xFF3D7BFF.toInt()
    const val BLUE_DEEP = 0xFF2453E8.toInt()
    const val WHITE70 = 0xB3FFFFFF.toInt()
    const val WHITE45 = 0x73FFFFFF

    // Icon colours: iOS system hues, tuned a touch richer for a dark background.
    const val C_BLUE = 0xFF4D8DFF.toInt()
    const val C_INDIGO = 0xFF7C7CFF.toInt()
    const val C_PURPLE = 0xFFB57BFF.toInt()
    const val C_PINK = 0xFFFF5C8A.toInt()
    const val C_RED = 0xFFFF5A52.toInt()
    const val C_ORANGE = 0xFFFFA23A.toInt()
    const val C_YELLOW = 0xFFFFD64A.toInt()
    const val C_GREEN = 0xFF3FD878.toInt()
    const val C_MINT = 0xFF5FE0CF.toInt()
    const val C_CYAN = 0xFF5AC8FF.toInt()
    const val C_SILVER = 0xFFC9D1E3.toInt()

    fun card(context: Context, radiusDp: Float = 24f): Drawable {
        val d = context.resources.displayMetrics.density
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(CARD_TOP, CARD_BOTTOM)).apply {
            cornerRadius = radiusDp * d
            setStroke(max(1, d.roundToInt() / 2 + 1), STROKE)
        }
    }

    fun blend(a: Int, b: Int, t: Float): Int {
        val u = 1f - t
        return Color.argb(
            (Color.alpha(a) * u + Color.alpha(b) * t).roundToInt(),
            (Color.red(a) * u + Color.red(b) * t).roundToInt(),
            (Color.green(a) * u + Color.green(b) * t).roundToInt(),
            (Color.blue(a) * u + Color.blue(b) * t).roundToInt(),
        )
    }

    fun withAlpha(c: Int, a: Float) = Color.argb((255 * a).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))
}

/**
 * A Pulse icon: a squircle of tinted glass (lit from the top, with a fine coloured rim) and the
 * glyph glowing in its colour on top. Every setting gets its own, so the lists read at a glance.
 */
class IconTile(context: Context, private val glyph: Glyph?, private val color: Int, sizeDp: Float = 36f) : View(context) {
    private val d = resources.displayMetrics.density
    private val size = sizeDp * d
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.1f * d }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(4.5f * d, BlurMaskFilter.Blur.NORMAL) }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val squircle = Path()
    /** Custom art instead of a glyph (e.g. the tab bar's grid). */
    var painter: ((Canvas, Float, Float, Float, Paint) -> Unit)? = null

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)   // blur mask filter needs it; the view is tiny
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = (size + 6f * d).roundToInt()
        setMeasuredDimension(s, s)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val pad = (w - size) / 2f
        r.set(pad, pad, pad + size, pad + size)
        squircle.reset()
        // Continuous-curvature corners (like iOS icons), not a plain rounded rect.
        val k = size * 0.30f
        val c = k * 0.45f
        squircle.moveTo(r.left + k, r.top)
        squircle.lineTo(r.right - k, r.top)
        squircle.cubicTo(r.right - c, r.top, r.right, r.top + c, r.right, r.top + k)
        squircle.lineTo(r.right, r.bottom - k)
        squircle.cubicTo(r.right, r.bottom - c, r.right - c, r.bottom, r.right - k, r.bottom)
        squircle.lineTo(r.left + k, r.bottom)
        squircle.cubicTo(r.left + c, r.bottom, r.left, r.bottom - c, r.left, r.bottom - k)
        squircle.lineTo(r.left, r.top + k)
        squircle.cubicTo(r.left, r.top + c, r.left + c, r.top, r.left + k, r.top)
        squircle.close()
        fill.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(Ui.withAlpha(Ui.blend(color, Color.WHITE, 0.08f), 0.34f), Ui.withAlpha(Ui.blend(color, Color.BLACK, 0.35f), 0.20f)),
            null, Shader.TileMode.CLAMP)
        sheen.shader = LinearGradient(0f, r.top, 0f, r.top + size * 0.55f, intArrayOf(0x24FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        rim.shader = LinearGradient(0f, r.top, 0f, r.bottom,
            intArrayOf(Ui.withAlpha(Ui.blend(color, Color.WHITE, 0.45f), 0.65f), Ui.withAlpha(color, 0.18f)), null, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(squircle, fill)
        canvas.drawPath(squircle, sheen)
        canvas.drawPath(squircle, rim)
        val cx = r.centerX()
        val cy = r.centerY()
        val gs = size * 0.54f
        glow.color = Ui.withAlpha(color, 0.75f)
        ink.color = Ui.blend(color, Color.WHITE, 0.22f)
        val p = painter
        if (p != null) {
            p(canvas, cx, cy, gs, glow); p(canvas, cx, cy, gs, ink)
        } else if (glyph != null) {
            GlyphPainter.draw(canvas, glyph, cx, cy, gs, glow)
            GlyphPainter.draw(canvas, glyph, cx, cy, gs, ink)
        }
    }
}

/** An iPhone-style switch: the knob glides on a spring, the track fills blue, with a tick you feel. */
class PulseSwitch(context: Context, checked: Boolean, private val onChange: (Boolean) -> Unit) : View(context) {
    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55000000
        maskFilter = BlurMaskFilter(3f * d, BlurMaskFilter.Blur.NORMAL)
    }
    private val rect = RectF()
    private var pos = if (checked) 1f else 0f
    private var press = 0f
    private var anim: ValueAnimator? = null
    var isChecked = checked
        private set

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isClickable = true
        contentDescription = "Switch"
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((54 * d).roundToInt(), (34 * d).roundToInt())

    fun set(on: Boolean, animate: Boolean = true) {
        if (on == isChecked && (pos == if (on) 1f else 0f)) return
        isChecked = on
        anim?.cancel()
        if (!animate) { pos = if (on) 1f else 0f; invalidate(); return }
        val from = pos
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520L
            interpolator = SpringInterpolator(damping = 0.72f, omega = 11f)
            addUpdateListener { pos = from + ((if (on) 1f else 0f) - from) * (it.animatedValue as Float); invalidate() }
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { press = 1f; invalidate(); parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_UP -> {
                press = 0f
                set(!isChecked)
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onChange(isChecked)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> { press = 0f; invalidate() }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(c: Canvas) {
        val w = 51f * d
        val h = 31f * d
        val left = (width - w) / 2f
        val top = (height - h) / 2f
        rect.set(left, top, left + w, top + h)
        val p = pos.coerceIn(0f, 1f)
        track.shader = null
        track.color = Ui.blend(0x30FFFFFF, Ui.BLUE, p)
        c.drawRoundRect(rect, h / 2f, h / 2f, track)
        val kr = h / 2f - 2f * d
        val stretch = press * 7f * d
        val kx0 = left + 2f * d + p * (w - 4f * d - 2f * kr - stretch)
        val ky = top + h / 2f
        rect.set(kx0, ky - kr, kx0 + 2f * kr + stretch, ky + kr)
        c.drawRoundRect(rect.left, rect.top + 1.5f * d, rect.right, rect.bottom + 1.5f * d, kr, kr, shadow)
        c.drawRoundRect(rect, kr, kr, knob)
    }
}

/** Options side by side in a glass track; a blue pill springs to the one you pick. */
class Segmented(
    context: Context,
    private val options: List<Pair<String, String>>,
    selected: String,
    private val onPick: (String) -> Unit,
) : View(context) {
    private val d = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14FFFFFF }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d; color = 0x1AFFFFFF }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13.5f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, 600, false)
    }
    private var index = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    private var pos = index.toFloat()
    private var anim: ValueAnimator? = null
    private val r = RectF()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (40 * d).roundToInt())

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) return true
        if (e.actionMasked != MotionEvent.ACTION_UP) return true
        val i = ((e.x / width) * options.size).toInt().coerceIn(0, options.lastIndex)
        if (i != index) {
            index = i
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val from = pos
            anim?.cancel()
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 560L
                interpolator = SpringInterpolator(damping = 0.7f, omega = 10f)
                addUpdateListener { pos = from + (i - from) * (it.animatedValue as Float); invalidate() }
                start()
            }
            onPick(options[i].first)
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        r.set(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d)
        c.drawRoundRect(r, h / 2f, h / 2f, bg)
        c.drawRoundRect(r, h / 2f, h / 2f, stroke)
        val seg = w / options.size
        val inset = 3f * d
        r.set(pos * seg + inset, inset, (pos + 1f) * seg - inset, h - inset)
        pill.shader = LinearGradient(0f, r.top, 0f, r.bottom, Ui.blend(Ui.BLUE, Color.WHITE, 0.12f), Ui.BLUE_DEEP, Shader.TileMode.CLAMP)
        c.drawRoundRect(r, (h - 2 * inset) / 2f, (h - 2 * inset) / 2f, pill)
        val base = h / 2f - (label.descent() + label.ascent()) / 2f
        options.forEachIndexed { i, (_, name) ->
            val near = 1f - min(1f, abs(pos - i))
            label.color = Ui.blend(Ui.WHITE70, Color.WHITE, near)
            var text = name
            while (label.measureText(text) > seg - 10f * d && text.length > 3) text = text.dropLast(2) + "…"
            c.drawText(text, seg * i + seg / 2f, base, label)
        }
    }
}

/** Little drawings for the tab bar (home, sparkle, grid, gear). */
object TabArt {
    private val path = Path()
    fun home(c: Canvas, cx: Float, cy: Float, s: Float, p: Paint) {
        val h = s / 2f
        path.reset()
        path.moveTo(cx, cy - h * 0.86f)
        path.lineTo(cx + h * 0.92f, cy - h * 0.08f)
        path.lineTo(cx + h * 0.70f, cy - h * 0.08f)
        path.lineTo(cx + h * 0.70f, cy + h * 0.82f)
        path.lineTo(cx + h * 0.18f, cy + h * 0.82f)
        path.lineTo(cx + h * 0.18f, cy + h * 0.30f)
        path.lineTo(cx - h * 0.18f, cy + h * 0.30f)
        path.lineTo(cx - h * 0.18f, cy + h * 0.82f)
        path.lineTo(cx - h * 0.70f, cy + h * 0.82f)
        path.lineTo(cx - h * 0.70f, cy - h * 0.08f)
        path.lineTo(cx - h * 0.92f, cy - h * 0.08f)
        path.close()
        c.drawPath(path, p)
    }

    fun grid(c: Canvas, cx: Float, cy: Float, s: Float, p: Paint) {
        val q = s * 0.36f
        val g = s * 0.10f
        for (i in 0..1) for (j in 0..1) {
            val l = cx - q - g / 2f + i * (q + g)
            val t = cy - q - g / 2f + j * (q + g)
            c.drawRoundRect(l, t, l + q, t + q, q * 0.32f, q * 0.32f, p)
        }
    }

    fun gear(c: Canvas, cx: Float, cy: Float, s: Float, p: Paint) {
        val ro = s * 0.46f
        val ri = s * 0.34f
        path.reset()
        val teeth = 8
        for (k in 0 until teeth * 2) {
            val a0 = Math.PI * 2 * k / (teeth * 2)
            val a1 = Math.PI * 2 * (k + 1) / (teeth * 2)
            val rr = if (k % 2 == 0) ro else ri
            val x0 = cx + rr * Math.cos(a0 + 0.06).toFloat(); val y0 = cy + rr * Math.sin(a0 + 0.06).toFloat()
            val x1 = cx + rr * Math.cos(a1 - 0.06).toFloat(); val y1 = cy + rr * Math.sin(a1 - 0.06).toFloat()
            if (k == 0) path.moveTo(x0, y0) else path.lineTo(x0, y0)
            path.lineTo(x1, y1)
        }
        path.close()
        path.addCircle(cx, cy, s * 0.15f, Path.Direction.CCW)
        path.fillType = Path.FillType.EVEN_ODD
        c.drawPath(path, p)
    }

    fun sparkle(c: Canvas, cx: Float, cy: Float, s: Float, p: Paint) {
        star(c, cx - s * 0.08f, cy + s * 0.06f, s * 0.42f, p)
        star(c, cx + s * 0.30f, cy - s * 0.30f, s * 0.17f, p)
    }

    private fun star(c: Canvas, cx: Float, cy: Float, r: Float, p: Paint) {
        path.reset()
        path.moveTo(cx, cy - r)
        path.quadTo(cx + r * 0.16f, cy - r * 0.16f, cx + r, cy)
        path.quadTo(cx + r * 0.16f, cy + r * 0.16f, cx, cy + r)
        path.quadTo(cx - r * 0.16f, cy + r * 0.16f, cx - r, cy)
        path.quadTo(cx - r * 0.16f, cy - r * 0.16f, cx, cy - r)
        path.close()
        c.drawPath(path, p)
    }
}

/** A tab icon: just the drawing, white when active, dim otherwise, with a soft glow when on. */
class TabIcon(context: Context, private val art: (Canvas, Float, Float, Float, Paint) -> Unit) : View(context) {
    private val d = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(5f * d, BlurMaskFilter.Blur.NORMAL) }
    var active = 0f
        set(v) { field = v; invalidate() }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }

    override fun onDraw(c: Canvas) {
        val s = 22f * d
        val cx = width / 2f
        val cy = height / 2f
        if (active > 0.01f) {
            glow.color = Ui.withAlpha(Ui.BLUE, 0.9f * active)
            art(c, cx, cy, s, glow)
        }
        ink.color = Ui.blend(Ui.WHITE45, Color.WHITE, active)
        art(c, cx, cy, s, ink)
    }
}

/** The background: deep midnight with two slow, soft pools of blue light. Drawn once. */
class MidnightBackground(context: Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        p.shader = LinearGradient(0f, 0f, 0f, h, Ui.BG_TOP, Ui.BG_BOTTOM, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = RadialGradient(w * 0.15f, h * 0.08f, w * 0.9f, intArrayOf(0x402A4BFF, 0x00000000), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = RadialGradient(w * 0.95f, h * 0.55f, w * 0.8f, intArrayOf(0x26703CFF, 0x00000000), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
    }
}
