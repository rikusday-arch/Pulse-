package com.day.auraglass.core.physics

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * Turns raw touch into island intents: tap, long-press, vertical stretch with release
 * velocity, horizontal swipe / scrub. Velocity comes from VelocityTracker, which samples
 * every touch event, so at 120 Hz touch reporting the fling speed is frame-accurate.
 */
class GestureController(context: Context, private val callbacks: Callbacks) {

    interface Callbacks {
        fun onDown(x: Float, y: Float): Boolean
        fun onTap(x: Float, y: Float)
        fun onLongPress(x: Float, y: Float)
        fun onVerticalDrag(dy: Float)
        fun onVerticalRelease(dy: Float, vy: Float)
        fun onHorizontalDrag(dx: Float, x0: Float, y0: Float)
        fun onHorizontalRelease(dx: Float, vx: Float, x0: Float, y0: Float)
        fun onGestureCancel()
    }

    private enum class Axis { NONE, VERTICAL, HORIZONTAL }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
    private val handler = Handler(Looper.getMainLooper())
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var axis = Axis.NONE
    private var longFired = false
    private var active = false

    private val longPress = Runnable {
        if (active && axis == Axis.NONE) {
            longFired = true
            callbacks.onLongPress(downX, downY)
        }
    }

    fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!callbacks.onDown(e.x, e.y)) return false
                active = true
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                downX = e.x
                downY = e.y
                axis = Axis.NONE
                longFired = false
                handler.postDelayed(longPress, longPressMs)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!active) return false
                tracker?.addMovement(e)
                val dx = e.x - downX
                val dy = e.y - downY
                if (axis == Axis.NONE && !longFired) {
                    if (abs(dy) > slop && abs(dy) > abs(dx)) {
                        axis = Axis.VERTICAL
                        handler.removeCallbacks(longPress)
                    } else if (abs(dx) > slop) {
                        axis = Axis.HORIZONTAL
                        handler.removeCallbacks(longPress)
                    }
                }
                when (axis) {
                    Axis.VERTICAL -> callbacks.onVerticalDrag(dy)
                    Axis.HORIZONTAL -> callbacks.onHorizontalDrag(dx, downX, downY)
                    Axis.NONE -> Unit
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!active) return false
                handler.removeCallbacks(longPress)
                val t = tracker
                t?.addMovement(e)
                t?.computeCurrentVelocity(1000)
                val vx = t?.xVelocity ?: 0f
                val vy = t?.yVelocity ?: 0f
                when (axis) {
                    Axis.VERTICAL -> callbacks.onVerticalRelease(e.y - downY, vy)
                    Axis.HORIZONTAL -> callbacks.onHorizontalRelease(e.x - downX, vx, downX, downY)
                    Axis.NONE -> if (!longFired) callbacks.onTap(e.x, e.y)
                }
                reset()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (active) callbacks.onGestureCancel()
                reset()
                return true
            }
        }
        return active
    }

    private fun reset() {
        active = false
        axis = Axis.NONE
        handler.removeCallbacks(longPress)
        tracker?.recycle()
        tracker = null
    }

    fun release() = reset()
}
