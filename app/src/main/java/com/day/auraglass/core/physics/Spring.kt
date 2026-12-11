package com.day.auraglass.core.physics

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Damped harmonic oscillator (mass = 1), integrated with fixed 1/960 s sub-steps so the
 * result is identical at 60, 90 or 120 Hz (LTPO panels change rate on the fly).
 *
 * dampingRatio < 1 → under-damped (overshoot), 1 → critically damped (no overshoot).
 * Nothing in AuraGlass is animated linearly: every value the island draws is one of these.
 */
class Spring(
    initial: Float = 0f,
    var stiffness: Float = 420f,
    var dampingRatio: Float = 0.8f,
    private val restDistance: Float = 0.5f,
    private val restVelocity: Float = 4f,
) {
    var value: Float = initial
        private set
    var velocity: Float = 0f
        private set
    var target: Float = initial

    val isAtRest: Boolean
        get() = abs(value - target) <= restDistance && abs(velocity) <= restVelocity

    fun snapTo(v: Float) {
        value = v
        target = v
        velocity = 0f
    }

    /** Direct manipulation (finger on glass): value follows the finger and the spring holds it there. */
    fun drag(v: Float) {
        value = v
        target = v
        velocity = 0f
    }

    /** Hand momentum from a fling to the spring. */
    fun addVelocity(v: Float) {
        velocity += v
    }

    fun step(dt: Float) {
        var remaining = dt.coerceIn(0f, MAX_DT)
        val omega = sqrt(stiffness)
        val damping = 2f * dampingRatio * omega
        while (remaining > 0f) {
            val h = if (remaining < SUB_STEP) remaining else SUB_STEP
            val accel = -stiffness * (value - target) - damping * velocity
            velocity += accel * h          // semi-implicit Euler: stable for h·ω < 2
            value += velocity * h
            remaining -= h
        }
    }

    fun settleIfResting() {
        if (isAtRest) {
            value = target
            velocity = 0f
        }
    }

    private companion object {
        const val SUB_STEP = 1f / 960f
        const val MAX_DT = 1f / 15f
    }
}
