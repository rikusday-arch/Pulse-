package com.day.auraglass.core.liveactivities

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.IslandAction
import com.day.auraglass.core.orchestrator.LiveActivity

/**
 * Flashlight in the island (like iOS 18): appears while the torch is on, with a brightness bar
 * (– / +) and an Off button. Works with the torch from Quick Settings too.
 */
class Torch(context: Context, private val orchestrator: ActivityOrchestrator) {
    private val app = context.applicationContext
    private val cameras = app.getSystemService(CameraManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var cameraId: String? = null
    private var maxLevel = 1
    var on = false
        private set
    private var level = 1

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
            if (id != cameraId) return
            on = enabled
            if (enabled) publish() else orchestrator.remove(ID)
        }

        override fun onTorchStrengthLevelChanged(id: String, newStrengthLevel: Int) {
            if (id != cameraId) return
            level = newStrengthLevel
            if (on) publish()
        }
    }

    fun start() {
        try {
            for (id in cameras!!.cameraIdList) {
                val ch = cameras.getCameraCharacteristics(id)
                val flash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val back = ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                if (flash && back) {
                    cameraId = id
                    maxLevel = (ch.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1).coerceAtLeast(1)
                    level = (ch.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL) ?: maxLevel).coerceAtLeast(1)
                    break
                }
            }
            cameras.registerTorchCallback(callback, handler)
        } catch (e: Exception) {
            cameraId = null
        }
    }

    fun stop() {
        runCatching { cameras?.unregisterTorchCallback(callback) }
        orchestrator.remove(ID)
    }

    fun toggle() = set(!on)

    fun set(enabled: Boolean) {
        val id = cameraId ?: return
        runCatching { cameras!!.setTorchMode(id, enabled) }
    }

    fun step(delta: Int) {
        val id = cameraId ?: return
        if (maxLevel <= 1) return
        level = (level + delta).coerceIn(1, maxLevel)
        runCatching { cameras!!.turnOnTorchWithStrengthLevel(id, level) }
        publish()
    }

    private fun publish() {
        orchestrator.upsert(
            LiveActivity(
                id = ID,
                kind = ActivityKind.FLASHLIGHT,
                glyph = Glyph.FLASHLIGHT,
                title = "Flashlight",
                subtitle = "On",
                compactTrailing = "On",
                accent = YELLOW,
                accent2 = ORANGE,
                actions = listOf(
                    IslandAction("off", Glyph.FLASHLIGHT, "Turn off", tint = 0xFF000000.toInt(), background = 0xFFFFFFFF.toInt()) { set(false) },
                ),
            ),
        )
    }

    private companion object {
        const val ID = "flashlight"
    }
}
