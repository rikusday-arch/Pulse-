package com.day.auraglass.overlay

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Composed primitives (crisp on Samsung's linear actuator), with predefined-effect
 * fallbacks for devices that do not support compositions.
 */
class Haptics(context: Context) {
    var enabled = true

    private val vibrator: Vibrator? = context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    private val composable: Boolean = vibrator?.areAllPrimitivesSupported(
        VibrationEffect.Composition.PRIMITIVE_CLICK,
        VibrationEffect.Composition.PRIMITIVE_TICK,
        VibrationEffect.Composition.PRIMITIVE_THUD,
    ) == true

    fun tick() = play(VibrationEffect.Composition.PRIMITIVE_TICK, 0.45f, VibrationEffect.EFFECT_TICK)

    fun click() = play(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.75f, VibrationEffect.EFFECT_CLICK)

    fun thud() = play(VibrationEffect.Composition.PRIMITIVE_THUD, 0.9f, VibrationEffect.EFFECT_HEAVY_CLICK)

    /** Expand: a firm click, then a soft settle tick as the spring lands. */
    fun expand() {
        val v = vibrator ?: return
        if (!enabled || !v.hasVibrator()) return
        if (composable) {
            v.vibrate(
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.7f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.3f, 70)
                    .compose(),
            )
        } else {
            v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
        }
    }

    private fun play(primitive: Int, scale: Float, fallback: Int) {
        val v = vibrator ?: return
        if (!enabled || !v.hasVibrator()) return
        val effect = if (composable) {
            VibrationEffect.startComposition().addPrimitive(primitive, scale).compose()
        } else {
            VibrationEffect.createPredefined(fallback)
        }
        v.vibrate(effect)
    }
}
