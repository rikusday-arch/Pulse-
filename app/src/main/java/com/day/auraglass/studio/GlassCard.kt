package com.day.auraglass.studio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.os.SystemClock
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout

/** One clock for the aurora and every glass card, so the lens shows exactly what's behind it. */
object AuroraClock {
    val start = SystemClock.uptimeMillis()
    fun seconds() = (SystemClock.uptimeMillis() - start) / 1000f
}

/**
 * A Liquid Glass panel: it re-renders the live aurora that sits behind it, bent by a lens near
 * the edges (with RGB dispersion), frosted, lit by a specular rim — and it moves as you scroll.
 */
class GlassCard(context: Context) : LinearLayout(context) {
    private val shader: RuntimeShader? = try { RuntimeShader(GLASS) } catch (t: Throwable) { null }
    private var shaderOk = shader != null
    private val paint = Paint()
    private val fallback = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x8C0B0E18.toInt() }
    private val loc = IntArray(2)
    private val rootLoc = IntArray(2)
    var radius = 28f * resources.displayMetrics.density
    var tint = 0x00000000
    var animateGlass = true

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val s = shader
        val w = width.toFloat()
        val h = height.toFloat()
        if (shaderOk && s != null) {
            try {
                getLocationInWindow(loc)
                rootView.getLocationInWindow(rootLoc)
                val d = resources.displayMetrics.density
                s.setFloatUniform("uOrigin", (loc[0] - rootLoc[0]).toFloat(), (loc[1] - rootLoc[1]).toFloat())
                s.setFloatUniform("uSize", w, h)
                s.setFloatUniform("uScreen", rootView.width.toFloat().coerceAtLeast(1f), rootView.height.toFloat().coerceAtLeast(1f))
                s.setFloatUniform("uTime", AuroraClock.seconds())
                s.setFloatUniform("uRadius", radius)
                s.setFloatUniform("uDensity", d)
                s.setColorUniform("uA", 0xFF3A3C44.toInt())
                s.setColorUniform("uB", 0xFF23252B.toInt())
                s.setColorUniform("uC", 0xFF4A4D57.toInt())
                s.setColorUniform("uTint", if (tint == 0) Color.TRANSPARENT else tint)
                paint.shader = s
                canvas.drawRect(0f, 0f, w, h, paint)
                if (animateGlass && isShown) postInvalidateOnAnimation()
                super.onDraw(canvas)
                return
            } catch (e: IllegalArgumentException) {
                shaderOk = false
            }
        }
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, fallback)
        super.onDraw(canvas)
    }

    companion object {
        const val GLASS = """
uniform float2 uOrigin;
uniform float2 uSize;
uniform float2 uScreen;
uniform float uTime;
uniform float uRadius;
uniform float uDensity;
layout(color) uniform half4 uA;
layout(color) uniform half4 uB;
layout(color) uniform half4 uC;
layout(color) uniform half4 uTint;

float3 aurora(float2 q) {
    float2 uv = q / uScreen;
    float aspect = uScreen.y / uScreen.x;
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
    return col;
}

float sdBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r, r);
    return length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 p) {
    float2 half_ = uSize * 0.5;
    float2 c = p - half_;
    float d = sdBox(c, half_, uRadius);
    if (d > 0.5) { return half4(0.0, 0.0, 0.0, 0.0); }
    float inside = max(-d, 0.0);
    // Lens: the closer to the edge, the more the background is bent inward (convex glass).
    float band = 26.0 * uDensity;
    float e = clamp(1.0 - inside / band, 0.0, 1.0);
    float2 dir = c / max(length(c), 1.0);
    float2 bend = -dir * e * e * e * 30.0 * uDensity;
    float2 base = uOrigin + p;
    float r = aurora(base + bend * 1.10).r;
    float g = aurora(base + bend).g;
    float b = aurora(base + bend * 0.90).b;
    float3 col = float3(r, g, b);
    // Frost: lift and soften, plus a whisper of milky white toward the top.
    col = col * 0.92 + 0.035 + 0.05 * (1.0 - p.y / uSize.y);
    col = mix(col, float3(uTint.rgb), uTint.a);
    // Specular rim: bright on the top edge, faint on the bottom.
    float rim = 1.0 - smoothstep(0.0, 1.6 * uDensity, inside);
    float top = clamp(1.0 - p.y / (uSize.y * 0.5), 0.0, 1.0);
    col += rim * (0.10 + 0.32 * top);
    // Inner glow along the edge.
    col += (1.0 - smoothstep(0.0, 14.0 * uDensity, inside)) * 0.035;
    float a = 1.0 - smoothstep(-0.8, 0.8, d);
    return half4(col * a, a);
}
"""
    }
}
