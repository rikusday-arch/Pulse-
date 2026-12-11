package com.day.auraglass.studio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.Interpolator
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Damped-spring easing for one-shot view animations (overshoots and settles, never linear). */
class SpringInterpolator(private val damping: Float = 0.55f, private val omega: Float = 9.5f) : Interpolator {
    override fun getInterpolation(x: Float): Float {
        val wd = omega * sqrt(1f - damping * damping)
        return 1f - exp(-damping * omega * x) * (cos(wd * x) + (damping * omega / wd) * sin(wd * x))
    }
}

object Motion {
    val spring = SpringInterpolator()
    val soft = SpringInterpolator(damping = 0.8f, omega = 8f)

    /** Cards rise and fade in one after another. */
    fun enter(view: View, index: Int) {
        val d = view.resources.displayMetrics.density
        view.alpha = 0f
        view.translationY = 46f * d
        view.scaleX = 0.96f
        view.scaleY = 0.96f
        view.animate()
            .alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setStartDelay(120L + index * 70L)
            .setDuration(900L)
            .setInterpolator(soft)
            .start()
    }

    /** Squish on press, spring back on release. */
    fun pressable(view: View) {
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(120L).setInterpolator(soft).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(650L).setInterpolator(spring).start()
            }
            false
        }
    }

    /** Endless gentle breathing (status dot). */
    fun pulse(view: View) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1600L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                val f = it.animatedValue as Float
                view.alpha = 0.45f + 0.55f * f
                view.scaleX = 0.85f + 0.25f * f
                view.scaleY = 0.85f + 0.25f * f
            }
            start()
        }
    }
}

/**
 * Living aurora wallpaper behind the whole Studio: three coloured light fields drifting
 * over near-black, drawn by one AGSL pass. Animates only while visible.
 */
class AuroraView(context: Context) : View(context) {
    private val shader: RuntimeShader? = try { RuntimeShader(AURORA) } catch (t: Throwable) { null }
    private var shaderOk = shader != null
    private val paint = Paint()
    // Premium graphite: soft silver light drifting over pure black (no rainbow aurora).
    private val colorA = 0xFF3A3C44.toInt()
    private val colorB = 0xFF23252B.toInt()
    private val colorC = 0xFF4A4D57.toInt()
    var running = true
        set(value) {
            field = value
            if (value) postInvalidateOnAnimation()
        }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val s = shader
        if (shaderOk && s != null) {
            try {
                s.setFloatUniform("uSize", w, h)
                s.setFloatUniform("uTime", AuroraClock.seconds())
                s.setColorUniform("uA", colorA)
                s.setColorUniform("uB", colorB)
                s.setColorUniform("uC", colorC)
                paint.shader = s
            } catch (e: IllegalArgumentException) {
                shaderOk = false
            }
        }
        if (!shaderOk) {
            paint.shader = LinearGradient(0f, 0f, w, h, intArrayOf(0xFF1C1D22.toInt(), 0xFF0B0C0F.toInt(), 0xFF000000.toInt()), null, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w, h, paint)
        if (running && shaderOk) postInvalidateOnAnimation()
    }

    companion object {
        const val AURORA = """
uniform float2 uSize;
uniform float uTime;
layout(color) uniform half4 uA;
layout(color) uniform half4 uB;
layout(color) uniform half4 uC;

half4 main(float2 p) {
    float2 uv = p / uSize;
    float aspect = uSize.y / uSize.x;
    float t = uTime * 0.12;
    float2 c1 = float2(0.18 + 0.18 * sin(t * 1.3), 0.12 + 0.08 * cos(t * 1.7));
    float2 c2 = float2(0.86 + 0.12 * cos(t * 1.1), 0.30 + 0.12 * sin(t * 0.9));
    float2 c3 = float2(0.45 + 0.25 * sin(t * 0.7 + 1.0), 0.78 + 0.10 * cos(t * 1.5));
    float2 k = float2(1.0, aspect);
    float d1 = length((uv - c1) * k);
    float d2 = length((uv - c2) * k);
    float d3 = length((uv - c3) * k);
    float3 col = float3(0.018, 0.022, 0.04);
    col += float3(uA.rgb) * 0.55 * exp(-d1 * d1 * 3.2);
    col += float3(uB.rgb) * 0.42 * exp(-d2 * d2 * 3.6);
    col += float3(uC.rgb) * 0.30 * exp(-d3 * d3 * 2.6);
    float ripple = 0.5 + 0.5 * sin(uv.x * 9.0 + uv.y * 5.0 + uTime * 0.6);
    col *= 0.88 + 0.12 * ripple;
    col *= 0.62 + 0.38 * (1.0 - uv.y);
    return half4(col, 1.0);
}
"""
    }
}
