package com.day.auraglass.core.physics

import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min

/**
 * Where the camera is, in real screen pixels for the current rotation and resolution.
 * Re-read on every configuration change, so WQHD+ ↔ FHD+ switches and rotation are handled live.
 */
data class CutoutGeometry(
    val screenWidth: Float,
    val screenHeight: Float,
    val cameraCenterX: Float,
    val cameraCenterY: Float,
    val cameraRadius: Float,
    val statusBarHeight: Float,
    val density: Float,
    val hasCutout: Boolean,
    val landscape: Boolean,
) {
    /** Compact pill height: lens diameter plus a 5 dp ring of glass, never thinner than 28 dp. */
    val compactHeight: Float get() = max(cameraRadius * 2f + 10f * density, 28f * density)

    /** Pill centre line = lens centre, unless the lens sits so high the pill would leave the screen. */
    val compactCenterY: Float get() = max(cameraCenterY, compactHeight / 2f + 3f * density)

    /** Horizontal offset of the lens from screen centre (window gravity is CENTER_HORIZONTAL). */
    val islandOffsetX: Float get() = cameraCenterX - screenWidth / 2f

    companion object {
        /** Synthetic geometry for the Studio mirror. */
        fun preview(width: Float, density: Float) = CutoutGeometry(
            screenWidth = width,
            screenHeight = width * 2.1f,
            cameraCenterX = width / 2f,
            cameraCenterY = 20f * density,
            cameraRadius = 6.5f * density,
            statusBarHeight = 40f * density,
            density = density,
            hasCutout = true,
            landscape = false,
        )
    }
}

object CutoutCalibrator {

    fun calibrate(context: Context): CutoutGeometry {
        val density = context.resources.displayMetrics.density
        val wm = context.getSystemService(WindowManager::class.java)!!
        val metrics = wm.maximumWindowMetrics
        val bounds = metrics.bounds
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()

        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val rotation = display?.rotation ?: Surface.ROTATION_0
        val landscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270

        val statusBar = metrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
            .toFloat()
            .takeIf { it > 0f } ?: (24f * density)

        // Display.getCutout() reports in current-rotation display coordinates.
        val top: Rect? = display?.cutout?.boundingRectTop?.takeIf { !it.isEmpty }

        return if (top != null) {
            // Samsung reports a square around the lens. Radius = half its shorter side.
            val r = min(top.width(), top.height()) / 2f
            CutoutGeometry(width, height, top.exactCenterX(), top.exactCenterY(), r, statusBar, density, true, landscape)
        } else {
            // Landscape (lens on the side) or no cutout: float centred in the status bar band.
            CutoutGeometry(width, height, width / 2f, statusBar / 2f, 0f, statusBar, density, false, landscape)
        }
    }
}
