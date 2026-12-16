package com.day.auraglass.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.day.auraglass.LiveIsland
import com.day.auraglass.core.Subscription
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.liveactivities.Torch
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator.Mode
import com.day.auraglass.core.orchestrator.LiveActivity
import com.day.auraglass.core.physics.CutoutCalibrator
import com.day.auraglass.settings.AuraSettings
import kotlin.math.roundToInt

/**
 * Two overlay windows:
 *  1. DRAW window — full screen width, fixed height, never resized while animating (so there is
 *     never a one-frame stretch / glitch) and NOT touchable (so the status bar and notification
 *     pull-down work everywhere).
 *  2. TOUCH window — invisible, hugs the island's resting bounds and forwards touches to the
 *     island. Resizing it is invisible, so it can follow the island freely.
 * Both disappear when there's nothing to show, the screen is off, or the app is hidden.
 */
class OverlayController(private val service: AccessibilityService) : IslandView.Host {

    private val wm = service.getSystemService(WindowManager::class.java)!!
    private val keyguard = service.getSystemService(KeyguardManager::class.java)!!
    private val power = service.getSystemService(PowerManager::class.java)!!
    private val main = Handler(Looper.getMainLooper())
    private val density = service.resources.displayMetrics.density
    fun debugLayout(): String = runCatching { view.debugLayout() }.getOrElse { "Layout: ${it.message}" }
    private val view = IslandView(service, LiveIsland.orchestrator, previewMode = false).also { it.host = this }
    private val touch = TouchLayer(service, view)
    val torch = Torch(service, LiveIsland.orchestrator)

    private fun baseParams(flags: Int) = WindowManager.LayoutParams(
        1, 1,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = 0
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    }

    private val drawParams = baseParams(
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
    ).apply { title = "AuraGlass" }

    private val touchParams = baseParams(WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH).apply { title = "AuraGlass touch" }

    private val subscriptions = ArrayList<Subscription>()
    private var attached = false
    private var touchAttached = false
    private var screenOn = true
    private var locked = false
    private var fullscreen = false
    private var foregroundPkg = ""
    private var receiverRegistered = false
    private var lastError: String? = null
    private var appliedOffsetX = 0f
    private var appliedOffsetY = 0f

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> screenOn = false
                Intent.ACTION_SCREEN_ON -> screenOn = true
            }
            locked = keyguard.isKeyguardLocked
            when (i.action) {
                Intent.ACTION_USER_PRESENT -> {
                    playUnlock()
                    runCatching {
                        Season.refreshRemote(service)
                        // Unlocking is a good moment to look for a new Pulse (at most hourly).
                        com.day.auraglass.studio.Updates.backgroundCheck(service)
                        // Let the unlock play first, then the day's festive greeting.
                        view.postDelayed({ Season.maybeGreet(service, LiveIsland.orchestrator) }, 1_600L)
                    }
                }
                Intent.ACTION_SCREEN_OFF -> {
                    // Get the lock-screen island ready *now*, while it's dark, so waking is instant.
                    main.removeCallbacks(hidePadlock)
                    view.sleeping = true
                    if (AuraSettings.config.value.lockIcon) showPadlock(unlocked = false) else LiveIsland.orchestrator.remove(LOCK_ID)
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (!locked) LiveIsland.orchestrator.remove(LOCK_ID)      // lock delay: phone didn't lock
                    view.sleeping = false
                }
            }
            evaluate()
        }
    }

    fun start() {
        screenOn = power.isInteractive
        locked = keyguard.isKeyguardLocked
        view.sleeping = !screenOn
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        service.registerReceiver(screenReceiver, filter, Context.RECEIVER_EXPORTED)
        receiverRegistered = true
        torch.start()
        recalibrate()
        if (screenOn && locked && AuraSettings.config.value.lockIcon) showPadlock(unlocked = false)
        subscriptions += LiveIsland.orchestrator.state.observe { evaluate() }
        subscriptions += AuraSettings.config.observe { evaluate() }
    }

    fun stop() {
        IslandStatus.text.value = "Island engine is off — finish Setup step 2"
        subscriptions.forEach { it.cancel() }
        subscriptions.clear()
        if (receiverRegistered) {
            runCatching { service.unregisterReceiver(screenReceiver) }
            receiverRegistered = false
        }
        torch.stop()
        main.removeCallbacksAndMessages(null)
        detach()
    }

    /** Measure the lens, apply the user's nudge, size the draw window to the screen. */
    fun recalibrate() {
        val cfg = AuraSettings.config.value
        appliedOffsetX = cfg.offsetX
        appliedOffsetY = cfg.offsetY
        val measured = CutoutCalibrator.calibrate(service)
        fullscreen = measured.landscape
        val g = measured.copy(
            cameraCenterX = measured.cameraCenterX + cfg.offsetX * density,
            cameraCenterY = measured.cameraCenterY + cfg.offsetY * density,
        )
        view.geometry = g
        drawParams.width = g.screenWidth.roundToInt()
        drawParams.height = (g.compactCenterY + 440f * density).roundToInt()
        if (attached) runCatching { wm.updateViewLayout(view, drawParams) }
    }

    fun onConfigChanged() {
        recalibrate()
        evaluate()
    }

    fun onForegroundPackage(pkg: String) {
        if (pkg == service.packageName || pkg == "com.android.systemui") return
        if (pkg == foregroundPkg) return
        foregroundPkg = pkg
        evaluate()
    }

    private fun evaluate() {
        val cfg = AuraSettings.config.value
        val st = LiveIsland.orchestrator.state.value
        // Stays attached while the screen is off (it just stops animating), so it's there instantly on wake.
        val lockOk = !locked || cfg.showOnLockscreen
        val allowed = lockOk && foregroundPkg !in cfg.hiddenApps
        if (!allowed) {
            detach()
            IslandStatus.text.value = when {
                !screenOn -> "Engine running · resting while the screen is off"
                locked -> "Engine running · hidden on the lock screen (Behaviour → Show on lock screen)"
                else -> "Engine running · hidden in this app (Per-app rules)"
            }
            return
        }
        if (st.mode != Mode.DORMANT || cfg.alwaysOn || st.tucked > 0) attach()
        if (cfg.offsetX != appliedOffsetX || cfg.offsetY != appliedOffsetY) recalibrate()
        val dock = cfg.hideInFullscreen && fullscreen
        view.setDocked(dock)
        setTouchWindow(attached && !dock)
        IslandStatus.text.value = when {
            lastError != null -> "Couldn't show the island: $lastError"
            !attached -> "Engine running · nothing live (turn on Always-on island to keep it visible)"
            dock -> "Engine running · docked away in landscape"
            else -> "Island live ✓ · ${st.mode.name.lowercase()} · lens ${view.geometry.cameraCenterX.roundToInt()},${view.geometry.cameraCenterY.roundToInt()} px"
        }
    }

    private fun attach() {
        if (attached) return
        try {
            wm.addView(view, drawParams)
            attached = true
            lastError = null
        } catch (e: RuntimeException) {
            attached = false
            lastError = "${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun detach() {
        setTouchWindow(false)
        if (!attached) return
        runCatching { wm.removeViewImmediate(view) }
        attached = false
    }

    private fun setTouchWindow(on: Boolean) {
        if (on == touchAttached) return
        if (on) {
            if (touchParams.width <= 1) return          // no bounds yet; onTouchBounds will attach
            touchAttached = runCatching { wm.addView(touch, touchParams) }.isSuccess
        } else {
            runCatching { wm.removeViewImmediate(touch) }
            touchAttached = false
        }
    }

    override fun onTouchBounds(left: Int, top: Int, right: Int, bottom: Int) {
        touchParams.x = left
        touchParams.y = top
        touchParams.width = (right - left).coerceAtLeast(1)
        touchParams.height = (bottom - top).coerceAtLeast(1)
        if (touchAttached) {
            runCatching { wm.updateViewLayout(touch, touchParams) }
        } else if (attached && !(AuraSettings.config.value.hideInFullscreen && fullscreen)) {
            setTouchWindow(true)
        }
    }

    /** iPhone-style padlock: closed on the lock screen, springs open the moment you unlock. */
    private fun showPadlock(unlocked: Boolean) {
        LiveIsland.orchestrator.upsert(
            LiveActivity(
                id = LOCK_ID,
                kind = ActivityKind.LOCK,
                glyph = Glyph.DOT,
                title = if (unlocked) "Unlocked" else "Locked",
                accent = 0xFFFFFFFF.toInt(),
                autoDismissAtElapsed = if (unlocked) android.os.SystemClock.elapsedRealtime() + 4_000L else null,
            ),
        )
    }

    /** Unlock: (closed padlock if it wasn't showing) → swell + shackle pops → fold away. */
    private fun playUnlock() {
        main.removeCallbacks(hidePadlock)
        if (!AuraSettings.config.value.unlockAnimation) {
            LiveIsland.orchestrator.remove(LOCK_ID)
            return
        }
        if (LiveIsland.orchestrator.get(LOCK_ID) == null) {
            showPadlock(unlocked = false)
            main.postDelayed({ showPadlock(unlocked = true) }, 160L)
            main.postDelayed(hidePadlock, 1_300L)
        } else {
            showPadlock(unlocked = true)
            main.postDelayed(hidePadlock, 1_150L)
        }
    }

    private val hidePadlock = Runnable { LiveIsland.orchestrator.remove(LOCK_ID) }

    /** Studio: a pretend Play Store download, 0 → 100 % then the tick. */
    fun testDownload() {
        val icon = com.day.auraglass.core.liveactivities.DownloadParser.appIconOf(service, "com.android.vending")
        fun step(pct: Int) {
            val base = LiveActivity(
                id = "dl:test", kind = ActivityKind.DOWNLOAD, glyph = Glyph.DOWNLOAD,
                title = "Galaxy Wearable", subtitle = "Downloading · Google Play Store",
                compactTrailing = "$pct%", progress = pct / 100f, art = icon,
                artStyle = com.day.auraglass.core.orchestrator.ArtStyle.COVER,
                accent = 0xFFFFFFFF.toInt(), sourcePackage = "com.android.vending",
            )
            LiveIsland.orchestrator.upsert(
                if (pct >= 100) com.day.auraglass.core.liveactivities.DownloadParser.finished(base) else base,
            )
        }
        var pct = 0
        val tick = object : Runnable {
            override fun run() {
                step(pct)
                if (pct >= 100) return
                pct = (pct + 3 + (pct / 20)).coerceAtMost(100)
                main.postDelayed(this, 260L)
            }
        }
        main.post(tick)
    }

    /** Studio: play every wordless event animation in turn. */
    fun testEvents() {
        val list = listOf(
            "air-on" to Glyph.PLANE, "air-off" to Glyph.PLANE, "silent" to Glyph.BELL_OFF, "vibrate" to Glyph.VIBRATE,
            "ring" to Glyph.BELL, "dnd-on" to Glyph.MOON, "dnd-off" to Glyph.MOON, "saver-on" to Glyph.BOLT,
            "saver-off" to Glyph.BOLT, "headset" to Glyph.OUTPUT, "bt" to Glyph.OUTPUT,
            "net-off" to Glyph.CLOUD, "net-on" to Glyph.CLOUD, "hot" to Glyph.BOLT,
        )
        list.forEachIndexed { i, (v, g) ->
            main.postDelayed({
                LiveIsland.orchestrator.upsert(
                    LiveActivity(
                        id = "system-event", kind = ActivityKind.SYSTEM_EVENT, glyph = g, title = v,
                        variant = v, announceKey = "test:$i", accent = 0xFFFFFFFF.toInt(),
                        autoDismissAtElapsed = android.os.SystemClock.elapsedRealtime() + 3_800L,
                    ),
                )
            }, i * 4_000L)
        }
    }

    /** Studio: play the MagSafe-style accessory ring. */
    fun showAccessoryRing(name: String, color: Int, type: com.day.auraglass.core.liveactivities.AccessoryType, attached: Boolean, detail: String) {
        AccessoryRing.show(service, name, color, type, attached, detail)
    }

    /** Studio's "Test unlock" button. */
    fun testUnlock() {
        showPadlock(unlocked = false)
        main.postDelayed({ playUnlock() }, 900L)
    }

    override fun performGlobal(action: Int) {
        service.performGlobalAction(action)
    }


    override fun onReadyToDetach() {
        main.post {
            if (LiveIsland.orchestrator.state.value.mode == Mode.DORMANT && !AuraSettings.config.value.alwaysOn) detach()
        }
    }

    companion object {
        /** The running controller, for Studio's test buttons (same process). */
        @Volatile
        var current: OverlayController? = null
    }
}

/** Invisible window over the island: forwards touches in screen coordinates to the draw view. */
@SuppressLint("ViewConstructor")
private class TouchLayer(context: Context, private val target: IslandView) : View(context) {
    private fun toScreen(e: MotionEvent): MotionEvent =
        MotionEvent.obtain(e).also { it.offsetLocation(e.rawX - e.x, e.rawY - e.y) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            target.onOutsideTouch()      // touched anywhere else on screen → island shrinks back
            return false
        }
        val ev = toScreen(event)
        val handled = target.handleTouch(ev)
        ev.recycle()
        return handled
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val ev = toScreen(event)
        val handled = target.handleHover(ev)
        ev.recycle()
        return handled
    }
}

private const val LOCK_ID = "lock"

/** Live engine status, shown in Studio so problems are visible instead of silent. */
object IslandStatus {
    val text = com.day.auraglass.core.ValueStream("Island engine is off — finish Setup step 2")
}
