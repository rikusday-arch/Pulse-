package com.day.auraglass.core.shaders

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RuntimeShader

/**
 * One AGSL pass draws the whole island:
 *  1. Signed distance field of the main pill (rounded box) and the Droid Bubble (circle),
 *     joined with a polynomial smooth-min → the gooey "mercury" bridge when they are close.
 *  2. Obsidian #000 core so the camera lens disappears into the pill.
 *  3. Specular rim: SDF gradient = surface normal, lit from top-left, ~0.75 dp band.
 *  4. Chromatic dispersion: R, G and B rim bands sit at slightly different depths (prism fringe).
 *  5. Aurora + caustics: two palette colours (album art / Monet) drift inside the edge.
 *  6. Soft ambient drop shadow outside the shape.
 * The lens itself is masked back to pure black.
 */
object LiquidGlassShaders {
    const val LIQUID_GLASS = """
uniform float2 uMainCenter;
uniform float2 uMainHalf;
uniform float uMainRadius;
uniform float3 uBubble;
uniform float3 uBubble2;
uniform float uGoo;
uniform float3 uCamera;
uniform float uTime;
uniform float uGlow;
uniform float uRim;
uniform float uDispersion;
uniform float uDensity;
layout(color) uniform half4 uGlowA;
layout(color) uniform half4 uGlowB;

float sdRoundBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r, r);
    return length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float smin(float a, float b, float k) {
    float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

float scene(float2 p) {
    float d = sdRoundBox(p - uMainCenter, uMainHalf, uMainRadius);
    if (uBubble.z > 0.5) {
        float b = length(p - uBubble.xy) - uBubble.z;
        d = smin(d, b, uGoo);
    }
    if (uBubble2.z > 0.5) {
        float b2 = length(p - uBubble2.xy) - uBubble2.z;
        d = smin(d, b2, uGoo);
    }
    return d;
}

half4 main(float2 p) {
    float d = scene(p);
    float fill = 1.0 - smoothstep(-0.8, 0.8, d);
    float sh = (1.0 - smoothstep(0.0, 5.0 * uDensity, d)) * 0.30;
    if (fill <= 0.001) {
        return half4(0.0, 0.0, 0.0, sh * sh);
    }

    float2 e = float2(1.0, 0.0);
    float2 g = float2(scene(p + e.xy) - scene(p - e.xy), scene(p + e.yx) - scene(p - e.yx));
    float2 n = g / max(length(g), 0.0001);
    float inside = max(-d, 0.0);

    // Specular rim with prism dispersion.
    float rimW = 0.75 * uDensity;
    float c0 = rimW * 0.7;
    float disp = uDispersion * uDensity;
    float xr = (inside - c0) / rimW;
    float xg = (inside - c0 - disp * 0.5) / rimW;
    float xb = (inside - c0 - disp) / rimW;
    float light = 0.30 + 0.70 * clamp(dot(n, float2(-0.42, -0.91)), 0.0, 1.0);
    float3 rim = float3(exp(-xr * xr), exp(-xg * xg), exp(-xb * xb)) * light * uRim;

    // Aurora + caustics hugging the inner edge.
    float3 ga = float3(uGlowA.rgb);
    float3 gb = float3(uGlowB.rgb);
    float q = p.x / uDensity;
    float r = p.y / uDensity;
    float wave = 0.5 + 0.5 * sin(q * 0.035 + uTime * 0.8) * cos(r * 0.05 - uTime * 0.55);
    float3 aurora = mix(ga, gb, wave);
    float edge = exp(-inside / (15.0 * uDensity));
    float cs = sin(q * 0.11 + uTime * 1.3) + sin(r * 0.16 - uTime * 1.1) + sin((q + r) * 0.07 + uTime * 0.7);
    float caustic = clamp(cs / 6.0 + 0.5, 0.0, 1.0);
    caustic = caustic * caustic * caustic * caustic * caustic;
    float3 col = aurora * (edge * 0.42 + caustic * edge * 0.55) * uGlow;
    col += rim * mix(float3(1.0, 1.0, 1.0), aurora, 0.25) * 0.85;

    // Obsidian lens mask: the camera vanishes into true black.
    float lens = smoothstep(uCamera.z, uCamera.z + 5.0 * uDensity, length(p - uCamera.xy));
    col *= lens;

    float a = fill;
    float shadowA = sh * sh * (1.0 - a);
    return half4(col * a, a + shadowA);
}
"""
}

/** Reused every frame — no per-frame allocation. */
class GlassFrame {
    var viewWidth = 0f
    var viewHeight = 0f
    var mainCx = 0f
    var mainCy = 0f
    var halfW = 0f
    var halfH = 0f
    var radius = 0f
    var bubbleX = 0f
    var bubbleY = 0f
    var bubbleR = 0f
    var bubble2X = 0f
    var bubble2Y = 0f
    var bubble2R = 0f
    var goo = 0f
    var cameraX = 0f
    var cameraY = 0f
    var cameraR = 0f
    var time = 0f
    var glow = 0f
    var rim = 0f
    var dispersion = 0f
    var density = 1f
    var colorA = Color.BLUE
    var colorB = Color.MAGENTA
    // Only this rectangle is shaded (the island and its soft shadow), not the whole window.
    var drawL = 0f
    var drawT = 0f
    var drawR = 0f
    var drawB = 0f
}

class LiquidGlassMaterial {
    private val shader: RuntimeShader? = try {
        RuntimeShader(LiquidGlassShaders.LIQUID_GLASS)
    } catch (t: Throwable) {
        null
    }
    private var shaderUsable = shader != null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallback = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val rimFallback = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x55FFFFFF
    }

    val usingShader: Boolean get() = shaderUsable

    fun draw(canvas: Canvas, f: GlassFrame) {
        val s = shader
        if (shaderUsable && s != null) {
            try {
                s.setFloatUniform("uMainCenter", f.mainCx, f.mainCy)
                s.setFloatUniform("uMainHalf", f.halfW, f.halfH)
                s.setFloatUniform("uMainRadius", f.radius)
                s.setFloatUniform("uBubble", f.bubbleX, f.bubbleY, f.bubbleR)
                s.setFloatUniform("uBubble2", f.bubble2X, f.bubble2Y, f.bubble2R)
                s.setFloatUniform("uGoo", f.goo)
                s.setFloatUniform("uCamera", f.cameraX, f.cameraY, f.cameraR)
                s.setFloatUniform("uTime", f.time)
                s.setFloatUniform("uGlow", f.glow)
                s.setFloatUniform("uRim", f.rim)
                s.setFloatUniform("uDispersion", f.dispersion)
                s.setFloatUniform("uDensity", f.density)
                s.setColorUniform("uGlowA", f.colorA)
                s.setColorUniform("uGlowB", f.colorB)
                paint.shader = s
                if (f.drawR > f.drawL && f.drawB > f.drawT) canvas.drawRect(f.drawL, f.drawT, f.drawR, f.drawB, paint)
                else canvas.drawRect(0f, 0f, f.viewWidth, f.viewHeight, paint)
                return
            } catch (e: IllegalArgumentException) {
                shaderUsable = false   // driver rejected a uniform: degrade gracefully, never crash
            }
        }
        // Fallback: plain obsidian shapes with a hairline rim.
        rimFallback.strokeWidth = 0.75f * f.density
        canvas.drawRoundRect(f.mainCx - f.halfW, f.mainCy - f.halfH, f.mainCx + f.halfW, f.mainCy + f.halfH, f.radius, f.radius, fallback)
        canvas.drawRoundRect(f.mainCx - f.halfW, f.mainCy - f.halfH, f.mainCx + f.halfW, f.mainCy + f.halfH, f.radius, f.radius, rimFallback)
        if (f.bubbleR > 0.5f) {
            canvas.drawCircle(f.bubbleX, f.bubbleY, f.bubbleR, fallback)
            canvas.drawCircle(f.bubbleX, f.bubbleY, f.bubbleR, rimFallback)
        }
        if (f.bubble2R > 0.5f) canvas.drawCircle(f.bubble2X, f.bubble2Y, f.bubble2R, fallback)
    }
}
