package com.day.auraglass.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.graphics.GlyphPainter
import com.day.auraglass.core.liveactivities.PendingIntents
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.ActivityOrchestrator.Mode
import com.day.auraglass.core.orchestrator.ArtStyle
import com.day.auraglass.core.orchestrator.IslandAction
import com.day.auraglass.core.orchestrator.LiveActivity
import com.day.auraglass.core.orchestrator.SeekInfo
import com.day.auraglass.core.physics.CutoutGeometry
import com.day.auraglass.core.physics.GestureController
import com.day.auraglass.core.physics.IslandMotion
import com.day.auraglass.core.physics.Spring
import com.day.auraglass.core.shaders.GlassFrame
import com.day.auraglass.core.shaders.LiquidGlassMaterial
import com.day.auraglass.settings.AuraConfig
import com.day.auraglass.settings.AuraSettings
import com.day.auraglass.settings.IslandThemes
import com.day.auraglass.core.Subscription
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin


private const val RATE_HIGH = -4f      // View.REQUESTED_FRAME_RATE_CATEGORY_HIGH (120 Hz)
private const val RATE_NORMAL = -3f    // …_NORMAL (60 Hz)
private const val RATE_LOW = -2f       // …_LOW (30 Hz or less)
private const val RATE_IDLE = -1f      // …_NO_PREFERENCE: lets the LTPO panel fall to 1 Hz

/**
 * The island. One View, one AGSL pass for the glass, Canvas for content.
 *
 * Coordinates: x = width/2 is always the lens centre (the window is centred on the lens),
 * y is real screen y (the window starts at the very top). So the window can grow and shrink
 * around the animation without the content ever shifting.
 *
 * Frame pacing: Choreographer callbacks only while springs move (120 Hz on LTPO panels);
 * a 30 fps trickle when only an equalizer/liquid animates; nothing at all when still.
 */
class IslandView(
    context: Context,
    private val orchestrator: ActivityOrchestrator,
    private val previewMode: Boolean,
) : View(context), Choreographer.FrameCallback, GestureController.Callbacks {

    interface Host {
        /** Island bounds in screen pixels: the invisible touch window is moved to exactly here. */
        fun onTouchBounds(left: Int, top: Int, right: Int, bottom: Int)
        fun onReadyToDetach()
        fun performGlobal(action: Int)
    }

    var host: Host? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density
    private fun sp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    var geometry: CutoutGeometry = CutoutGeometry.preview(360f * resources.displayMetrics.density, resources.displayMetrics.density)
        set(value) {
            field = value
            retarget()
        }

    private var config: AuraConfig = AuraSettings.config.value
    private var state: ActivityOrchestrator.State = orchestrator.state.value
    private val material = LiquidGlassMaterial()
    private val frame = GlassFrame()
    private val motion = IslandMotion()
    private val shackle = Spring(0f, 260f, 0.42f, 0.002f, 0.02f)
    private val padlockPath = Path()
    private val scenes = IslandScenes(resources.displayMetrics.density)
    /** When the current wordless event / unlock film started (uptime ms). */
    private var eventStart = 0L
    private var eventKey: String? = null
    private var unlockStart = 0L
    private var drawnRadius = 0f
    private val shownProgress = HashMap<String, Float>()
    private val timerTotals = HashMap<String, Long>()
    private var privacyChangedAt = 0L
    private var privacyShown = 0f
    // ── Music card life ──
    private var mediaArtScale = 1f
    private var mediaPlayMorph = 1f           // 0 = play icon, 1 = pause icon
    private var mediaWave = 1f                // waveform amplitude (flattens when paused)
    private var mediaTrackKey: String? = null
    private var trackChangeAt = 0L
    private val skipAt = HashMap<String, Long>()
    private var mediaAnimUntil = 0L
    private val doneAt = HashMap<String, Long>()
    private val haptics = Haptics(context)
    private val gestures = GestureController(context, this)
    private val subscriptions = ArrayList<Subscription>()
    private val secondTick = object : Runnable {
        override fun run() {
            orchestrator.tick()
            // Clocks tick every second; otherwise re-fit to the status bar every 2 s (icons come and go).
            if (hasTimeBasedContent()) retarget()
            postDelayed(this, 1_000L)
        }
    }
    /** Re-fit to the status bar twice a second, so the island makes room as soon as icons appear. */
    private var lastRoomKey = 0f
    private val roomCheck = object : Runnable {
        override fun run() {
            if (state.mode == Mode.COMPACT || state.mode == Mode.SPLIT) {
                val cx = if (previewMode) geometry.screenWidth / 2f else geometry.cameraCenterX
                statusRoom.refresh(geometry.screenWidth, cx)
                val k = statusRoom.leftRoom * 7f + statusRoom.rightRoom
                if (k != lastRoomKey) { lastRoomKey = k; retarget() }
            }
            postDelayed(this, 500L)
        }
    }

    private var roomTick = 0
    private var frameScheduled = false
    private var lowRatePending = false
    private var lastFrameNanos = 0L
    private var ambientTime = 0f
    private var ambientBoostUntil = 0L

    private val monetA = context.getColor(android.R.color.system_accent1_300)
    private val monetB = context.getColor(android.R.color.system_accent3_300)
    private var glowA = monetA
    private var glowB = monetB
    private var targetGlowA = monetA
    private var targetGlowB = monetB

    // Geometry of the last drawn frame, for hit-testing.
    private val mainRect = RectF()
    private val tmpRect = RectF()
    private var bubbleCx = 0f
    private var bubbleCy = 0f
    private var bubbleDrawnR = 0f
    private var bubble2Cx = 0f
    private var bubble2DrawnR = 0f
    private var downOnBubble2 = false
    private var pressedKey: String? = null

    /** Rolling digits: per text slot, the previous value and when it changed. */
    private class Roll(var prev: String, var cur: String, var at: Long)
    private val rolls = HashMap<String, Roll>()
    private val expandedNode = RenderNode("aura-expanded")
    private val compactNode = RenderNode("aura-compact")
    private var shakeStart = 0L
    private val lastRemaining = HashMap<String, Long>()
    private var rollActiveUntil = 0L

    private sealed interface Hit {
        val rect: RectF
    }
    private class ActionHit(override val rect: RectF, val action: IslandAction) : Hit
    private class SeekHit(override val rect: RectF, val seek: SeekInfo) : Hit
    private class RowHit(override val rect: RectF, val id: String) : Hit

    private val hits = ArrayList<Hit>()
    private var downOnBubble = false
    private var downSeek: SeekHit? = null
    private var scrubFraction = -1f
    private var stretchCrossed = false
    private var peeking = false
    private var peekDrag = false
    private var docked = false
    private var lastFullscreen = false
    private var dragging = false

    // ── Paint ──────────────────────────────────────────────────────────
    private val semibold = Typeface.create(Typeface.SANS_SERIF, 600, false)
    private val regular = Typeface.create(Typeface.SANS_SERIF, 400, false)
    private fun textPaint(tf: Typeface, sizeSp: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = tf
        textSize = sp(sizeSp)
        this.color = color
        fontFeatureSettings = "'tnum'"       // tabular numerals: timers and scores never jitter
        letterSpacing = -0.01f
    }

    private val compactPaint = textPaint(semibold, 14f, Color.WHITE)
    private val titlePaint = textPaint(semibold, 17f, Color.WHITE).apply { letterSpacing = -0.015f }
    private val subPaint = textPaint(regular, 14f, 0x8CEBEBF5.toInt())
    private val bigPaint = textPaint(Typeface.create(Typeface.SANS_SERIF, 650, false), 25f, Color.WHITE).apply { letterSpacing = -0.03f }
    private val hugePaint = textPaint(Typeface.create(Typeface.SANS_SERIF, 650, false), 32f, Color.WHITE).apply { letterSpacing = -0.035f }
    private val smallPaint = textPaint(regular, 12f, 0x88FFFFFF.toInt())
    private val metricPaint = textPaint(semibold, 18f, Color.WHITE)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val whiteTint = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
    private val clipPath = Path()
    private val wavePath = Path()
    private val dst = RectF()

    private val lowRateTick = Runnable {
        lowRatePending = false
        doFrame(System.nanoTime())
    }
    private val peekRunnable = Runnable {
        if (state.mode == Mode.COMPACT || state.mode == Mode.SPLIT) {
            peeking = true
            orchestrator.expand()
        }
    }

    init {
        motion.tune(config.bounciness, config.speed)
        haptics.enabled = config.haptics
    }

    // ── Lifecycle ──────────────────────────────────────────────────────
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Emerge out of the lens instead of popping in.
        val seed = max(geometry.cameraRadius * 2f, dp(8f))
        motion.width.snapTo(seed)
        motion.height.snapTo(seed)
        motion.radius.snapTo(seed / 2f)
        motion.bubbleOffset.snapTo(0f)
        motion.bubbleRadius.snapTo(0f)
        motion.morph.snapTo(0f)
        motion.deck.snapTo(0f)
        subscriptions += orchestrator.state.observe { submit(it) }
        subscriptions += orchestrator.events.observe { onIslandEvent(it) }
        subscriptions += AuraSettings.config.observe { applyConfig(it) }
        subscriptions += com.day.auraglass.core.liveactivities.Privacy.mic.observe { post { privacyChangedAt = SystemClock.uptimeMillis(); scheduleFrame() } }
        subscriptions += com.day.auraglass.core.liveactivities.Privacy.camera.observe { post { privacyChangedAt = SystemClock.uptimeMillis(); scheduleFrame() } }
        postDelayed(secondTick, 1_000L)
        postDelayed(roomCheck, 500L)
        updateSensors()
    }

    private val light by lazy { AmbientLight(context) }

    /** Light sensor and beat meter only run while they can actually be seen. */
    private fun updateSensors() {
        val live = !previewMode && isAttachedToWindow && !sleeping
        if (live) light.start() else light.stop()
        val wantBeat = live && config.beatWaveform &&
            state.stack.any { it.kind == ActivityKind.MEDIA && it.equalizer }
        if (wantBeat) BeatMeter.start(context) else if (!previewMode) BeatMeter.stop()
    }

    override fun onDetachedFromWindow() {
        if (!previewMode) {
            light.stop()
            BeatMeter.stop()
        }
        subscriptions.forEach { it.cancel() }
        subscriptions.clear()
        removeCallbacks(secondTick)
        removeCallbacks(roomCheck)
        Choreographer.getInstance().removeFrameCallback(this)
        removeCallbacks(lowRateTick)
        removeCallbacks(peekRunnable)
        frameScheduled = false
        lowRatePending = false
        lastFrameNanos = 0L
        gestures.release()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (previewMode && w > 0) geometry = CutoutGeometry.preview(w.toFloat(), density)
    }

    /**
     * Screen off: stop animating and jump straight to the final state, so the island is already
     * in place (no slow fade or grow) the instant the screen wakes.
     */
    private val powerManager = context.getSystemService(android.os.PowerManager::class.java)
    private var powerSaveCheckedAt = 0L
    private var powerSaveCached = false
    private val powerSave: Boolean
        get() {
            val now = SystemClock.uptimeMillis()
            if (now - powerSaveCheckedAt > 5_000L) {
                powerSaveCheckedAt = now
                powerSaveCached = powerManager?.isPowerSaveMode == true
            }
            return powerSaveCached
        }

    var sleeping = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                removeCallbacks(lowRateTick)
                lowRatePending = false
                motion.snapAll()
                shackle.snapTo(shackle.target)
                lastFrameNanos = 0L
            }
            invalidate()
            if (!value) scheduleFrame()
            updateSensors()
        }

    fun setDocked(value: Boolean) {
        if (docked == value) return
        docked = value
        if (!value) visibility = VISIBLE
        motion.dock.target = if (value) 0f else 1f
        scheduleFrame()
    }

    private fun applyConfig(c: AuraConfig) {
        config = c
        motion.tune(c.bounciness, c.speed)
        haptics.enabled = c.haptics
        updateGlowTargets()
        retarget()
    }

    private fun submit(s: ActivityOrchestrator.State) {
        val old = state
        state = s
        updateSensors()
        updateGlowTargets()
        if (old.mode != s.mode || old.primary?.id != s.primary?.id || old.expanded?.id != s.expanded?.id) {
            ambientBoostUntil = SystemClock.uptimeMillis() + 2_200L
        }
        if (old.mode != Mode.EXPANDED && s.mode == Mode.EXPANDED && !previewMode) haptics.expand()
        val newPrimary = s.primary
        if (newPrimary != null && old.primary?.id != newPrimary.id && old.primary != null) {
            motion.swap.snapTo(0f)          // cross-slide the pill's content
            motion.swap.target = 1f
        }
        if (newPrimary != null && old.stack.none { it.id == newPrimary.id } && s.mode != Mode.EXPANDED) {
            // A brand-new arrival: the glass bulges like a drop landing, then settles.
            motion.width.addVelocity(dp(420f))
            motion.height.addVelocity(dp(110f))
        }
        val ev = s.stack.firstOrNull { it.kind == ActivityKind.SYSTEM_EVENT && it.variant.isNotEmpty() }
        val evKey = ev?.let { it.variant + "|" + it.announceKey }
        if (evKey != null && evKey != eventKey) eventStart = SystemClock.uptimeMillis()
        eventKey = evKey
        val lock = s.primary?.takeIf { it.kind == ActivityKind.LOCK }
        if (lock != null) {
            val open = lock.title == "Unlocked"
            if (open && (old.primary?.kind != ActivityKind.LOCK || old.primary?.title != "Unlocked")) unlockStart = SystemClock.uptimeMillis()
            if (old.primary?.kind != ActivityKind.LOCK) shackle.snapTo(0f)
            if (open && shackle.target < 1f) {
                // Let the square grow first, then pop the shackle.
                postDelayed({
                    shackle.target = 1f
                    if (!previewMode) haptics.click()
                    scheduleFrame()
                }, 60L)
            } else if (!open) {
                shackle.target = 0f
            }
        }
        retarget()
    }

    private fun updateGlowTargets() {
        val s = state
        val focus = s.expanded ?: s.primary
        val urgent = focus != null && focus.id in s.urgentIds
        val themed = IslandThemes.colors(config.theme)
        when {
            urgent -> {
                targetGlowA = 0xFFFF453A.toInt()
                targetGlowB = 0xFFFF9F0A.toInt()
            }
            themed != null -> {
                targetGlowA = themed.first
                targetGlowB = themed.second
            }
            config.theme == "AUTO" && focus != null && focus.accent != 0 -> {
                targetGlowA = focus.accent
                targetGlowB = if (focus.accent2 != 0) focus.accent2 else monetB
            }
            else -> {
                targetGlowA = monetA
                targetGlowB = monetB
            }
        }
        scheduleFrame()
    }

    private val idle: Boolean get() = state.mode == Mode.DORMANT && config.alwaysOn

    private fun onIslandEvent(e: ActivityOrchestrator.Event) {
        when (e) {
            is ActivityOrchestrator.Event.Arrived -> if (!previewMode) haptics.tick()
            is ActivityOrchestrator.Event.Promoted -> if (!previewMode) haptics.thud()
            else -> Unit
        }
    }

    // ── Targets ────────────────────────────────────────────────────────
    private fun compactHeight() = geometry.compactHeight * config.pillScale
    private fun pillTop() = geometry.compactCenterY - compactHeight() / 2f

    private fun retarget() {
        val changeKey = "${state.mode}|${state.primary?.id}|${state.primary?.title}|${state.secondary?.id}|${state.expanded?.id}"
        if (changeKey != lastChangeKey) {
            lastChangeKey = changeKey
            markChanged()
        }
        val g = geometry
        val compactH = compactHeight()
        val camD = g.cameraRadius * 2f
        // S25 Ultra ≈ 411 dp wide → 387 dp card with an even 12 dp margin each side.
        val expandedW = min(g.screenWidth - dp(14f), dp(460f))     // 7 dp from each edge when opened
        val p = state.primary
        when (state.mode) {
            Mode.DORMANT -> when {
                !config.alwaysOn -> {
                    val s = if (g.hasCutout) camD + dp(1f) else 0f
                    setShape(s, s, s / 2f)
                }
                config.idleStyle == "RING" -> {
                    val s = max(camD + dp(10f), dp(24f)) * config.pillScale
                    setShape(s, s, s / 2f)
                }
                else -> {
                    val w = max(compactH * 2.7f, camD + dp(48f)) * config.widthScale
                    setShape(w, compactH, compactH / 2f * config.roundness)
                }
            }
            Mode.COMPACT, Mode.SPLIT -> {
                val lock = p?.takeIf { it.kind == ActivityKind.LOCK }
                when {
                    // Unlock: the pill swells into a rounded square while the padlock springs open.
                    // Locked and unlocking both stay inside the normal pill (fixed room for the padlock).
                    lock != null -> {
                        val w = max(compactH * 2.9f, camD + dp(60f)) * config.widthScale.coerceAtLeast(1f)
                        setShape(w, compactH, compactH / 2f * config.roundness)
                    }
                    else -> setShape(compactWidth(p, compactH, camD), compactH, compactH / 2f * config.roundness)
                }
            }
            Mode.EXPANDED -> {
                val h = expandedHeight(state.expanded ?: p, compactH)
                setShape(expandedW, h, min(dp(18f), h / 2f) * config.roundness.coerceAtLeast(0.35f))
            }
            Mode.DECK -> {
                val h = contentTop(pillTop()) - pillTop() + state.stack.size * dp(60f) + dp(12f)
                setShape(expandedW, h, dp(16f) * config.roundness.coerceAtLeast(0.35f))
            }
        }
        val expandedLike = state.mode == Mode.EXPANDED || state.mode == Mode.DECK
        motion.morph.target = if (expandedLike) 1f else 0f
        motion.deck.target = if (state.mode == Mode.DECK) 1f else 0f
        if (state.mode == Mode.SPLIT) {
            // Slightly smaller bubble, tucked closer, so it stays clear of the status-bar icons.
            val gapB = if (bubbleK < 1f) dp(4f) else dp(6f)
            motion.bubbleRadius.target = compactH * 0.43f * bubbleK
            motion.bubbleOffset.target = -(motion.width.target / 2f + gapB + compactH * 0.43f * bubbleK)   // left side
        } else {
            motion.bubbleRadius.target = 0f
            motion.bubbleOffset.target = 0f
        }
        // Trio: the third activity gets its own bubble on the left.
        if (state.mode == Mode.SPLIT && state.queue.isNotEmpty()) {
            val gapB2 = if (bubbleK < 1f) dp(4f) else dp(6f)
            motion.bubble2Radius.target = compactH * 0.43f * bubbleK
            motion.bubble2Offset.target = motion.width.target / 2f + gapB2 + compactH * 0.43f * bubbleK      // right side
        } else {
            motion.bubble2Radius.target = 0f
            motion.bubble2Offset.target = 0f
        }
        updateTouchBounds()
        scheduleFrame()
    }

    private fun setShape(w: Float, h: Float, r: Float) {
        val opening = h > motion.height.value + dp(2f) || (h >= motion.height.value - dp(2f) && w > motion.width.value + dp(2f))
        motion.direction(opening)
        motion.width.target = w
        motion.height.target = h
        motion.radius.target = r
    }

    private fun compactWidth(a: LiveActivity?, compactH: Float, camD: Float): Float {
        val trio = state.queue.isNotEmpty()
        val duo = state.secondary != null
        // One activity: the pill may grow so its text is never cut. More: everyone slims down.
        // Use the room the status bar actually leaves free (clock, live icons, font, zoom),
        // keeping the bubbles clear of it too.
        statusRoom.refresh(geometry.screenWidth, if (previewMode) geometry.screenWidth / 2f else geometry.cameraCenterX)
        val lr = statusRoom.leftRoom
        val rr = statusRoom.rightRoom
        // The first bubble sits on the left, by the clock, where there's more room; a third
        // activity's bubble goes on the right, by the status icons.
        fun cap(room: Float): Float = 2f * when {
            trio -> min(lr, rr) - room
            duo -> min(rr, lr - room)
            else -> min(lr, rr)
        }
        var bubbleRoom = if (duo || trio) dp(6f) + compactH * 0.86f else 0f
        var maxW = cap(bubbleRoom)
        bubbleK = 1f
        val minW = compactH * 2.6f
        if (a == null) return minW
        val icon = compactH * 0.62f
        val leading = when {
            a.kind == ActivityKind.NAVIGATION && a.compactLeading.isNotBlank() -> icon * 0.9f + dp(5f) + compactPaint.measureText(a.compactLeading)
            a.compactLeading.isNotBlank() -> compactPaint.measureText(a.compactLeading)
            else -> icon
        }
        val trailingText = trailingFor(a, SystemClock.elapsedRealtime()).let {
            // With bubbles beside it, size for the short form so the pill stays slim but readable.
            if (duo || trio) shortTrailing(a, SystemClock.elapsedRealtime(), it) else it
        }
        var trailing = when {
            a.equalizer && trailingText.isBlank() -> dp(21f)
            trailingText.isNotBlank() -> compactPaint.measureText(trailingText)
            else -> icon
        }
        // Reserve room for the widest value this activity can show, so digits never get clipped.
        if (a.kind == ActivityKind.DOWNLOAD || a.kind == ActivityKind.CHARGING) trailing = max(trailing, compactPaint.measureText("100%"))
        if (a.countdownEndElapsed != null || a.chronometerStartWall != null) {
            trailing = max(trailing, compactPaint.measureText(if (trailingText.length > 5) "0:00:00" else "00:00"))
        }
        // Same spacing the drawing uses (lens + 5 dp each side, 12 dp from the ends), so what we
        // size for is exactly what fits.
        val gap = max(camD + dp(if (duo || trio) 6f else 10f), dp(16f))
        val scene = (a.kind == ActivityKind.SYSTEM_EVENT && a.variant.isNotEmpty()) || a.kind == ActivityKind.CHARGING ||
            a.kind == ActivityKind.ALARM || a.kind == ActivityKind.CAST ||
            a.kind == ActivityKind.WORKOUT || a.kind == ActivityKind.POWERSHARE ||
            a.kind == ActivityKind.DOWNLOAD || a.kind == ActivityKind.PAYMENT
        val sharing = duo || trio                       // a bubble next to it: keep the pill tight
        val wing = if (scene) max(max(leading, trailing), dp(if (sharing) 30f else 40f)) else max(leading, trailing)
        val need = gap + 2f * (wing + dp(if (sharing) 10f else 22f))
        // Tight (many status icons)? Slim the bubbles a little and tuck them closer before the
        // pill's own content has to shrink. Never past the status icons.
        if (sharing && need > maxW) {
            val k = (1f - (need - maxW) / 2f / (compactH * 0.86f)).coerceIn(0.8f, 1f)
            bubbleK = k
            bubbleRoom = dp(4f) + compactH * 0.86f * k
            maxW = cap(bubbleRoom)
        }
        // Per-activity width from Studio (Activities → the activity → Compact width).
        val kindScale = (config.styles["w.${a.kind.name}"]?.toFloatOrNull() ?: 1f).coerceIn(0.7f, 1.5f)
        val scale = config.widthScale.coerceAtLeast(1f) * kindScale
        // With bubbles beside it the group spreads into the free room, like iOS; alone it's as
        // wide as its content needs.
        val w = if (sharing) maxW else min(need * scale, maxW)
        return w.coerceIn(minW, max(minW, maxW))
    }

    private val statusRoom = StatusRoom(context)

    /** The look chosen for an activity in "Customise activities" (default when unset). */
    private fun style(key: String, default: String): String = config.styles[key] ?: default
    /** Bubble size factor for tight status bars (1 = normal, down to 0.8). */
    private var bubbleK = 1f

    /** One line of layout numbers for the hidden diagnostics screen. */
    fun debugLayout(): String {
        val g = geometry
        val p = state.primary
        val ch = compactHeight()
        return "Layout: mode=${state.mode} screenW=${g.screenWidth.roundToInt()} density=${context.resources.displayMetrics.density} " +
            "font=${context.resources.configuration.fontScale} compactH=${ch.roundToInt()} cam=${(g.cameraRadius * 2f).roundToInt()} " +
            "freeHalf=${statusRoom.freeHalf(g.screenWidth, g.cameraCenterX).roundToInt()} leftRoom=${statusRoom.leftRoom.roundToInt()} rightRoom=${statusRoom.rightRoom.roundToInt()} ${statusRoom.lastInfo} needW=${compactWidth(p, ch, g.cameraRadius * 2f).roundToInt()} " +
            "w=${motion.width.target.roundToInt()} scale=${config.widthScale} primary=${p?.kind} '${p?.let { trailingFor(it, SystemClock.elapsedRealtime()) }}' " +
            "duo=${state.secondary?.kind} trio=${state.queue.firstOrNull()?.kind}"
    }

    private fun hasBar(a: LiveActivity): Boolean =
        a.seek != null || a.progress != null || (a.countdownEndElapsed != null && (a.countdownTotalMs ?: 0L) > 0L)

    // ── Expanded layout metrics (shared by drawing and sizing, so content always fits) ──
    private val padX get() = dp(22f)
    private val artSize get() = dp(56f)

    /** First content row starts just below the camera lens, never under it. */
    private fun contentTop(top: Float): Float =
        max(top + dp(14f), geometry.cameraCenterY + geometry.cameraRadius + dp(6f))

    private fun expandedHeight(a: LiveActivity?, compactH: Float): Float {
        val top = pillTop()
        if (a == null) return compactH
        var y = contentTop(top)
        when (a.kind) {
            ActivityKind.DOWNLOAD -> {
                y += artSize + dp(18f) + dp(22f)
                if (a.actions.isNotEmpty()) y += dp(14f) + dp(44f)
            }
            ActivityKind.CHARGING -> y += dp(66f)
            else -> {
                y += artSize
                if (a.metrics.isNotEmpty()) y += dp(16f) + dp(44f)
                if (hasBar(a)) y += dp(16f) + if (a.seek != null) dp(22f) else dp(6f)
                if (a.actions.isNotEmpty()) y += dp(14f) + dp(56f)
            }
        }
        return y + dp(18f) - top
    }

    private var lastBounds = IntArray(4)

    /** Tell the host where the island will be at rest, so the touch window hugs it. */
    private fun updateTouchBounds() {
        if (previewMode || dragging) return
        if (state.mode == Mode.DORMANT && state.tucked > 0) {
            val cx0 = centerX()
            val half = dp(30f)
            val b = intArrayOf((cx0 - half).roundToInt(), (pillTop() - dp(4f)).roundToInt().coerceAtLeast(0),
                (cx0 + half).roundToInt(), (pillTop() + motion.height.target + dp(10f)).roundToInt())
            if (!b.contentEquals(lastBounds)) {
                lastBounds = b
                host?.onTouchBounds(b[0], b[1], b[2], b[3])
            }
            return
        }
        if (state.mode == Mode.DORMANT) {
            // Empty island: no touch area at all, so taps go straight to the status bar / app beneath.
            val off = intArrayOf(-40, -40, -39, -39)
            if (!off.contentEquals(lastBounds)) {
                lastBounds = off
                host?.onTouchBounds(off[0], off[1], off[2], off[3])
            }
            return
        }
        val cx = centerX()
        val pad = dp(6f)
        val halfW = maxOf(
            motion.width.target / 2f,
            abs(motion.bubbleOffset.target) + motion.bubbleRadius.target,
            abs(motion.bubble2Offset.target) + motion.bubble2Radius.target,
        ) + pad
        val l = (cx - halfW - (if (state.tucked > 0) dp(18f) else 0f)).roundToInt()
        val t = (pillTop() - dp(4f)).roundToInt().coerceAtLeast(0)
        val r = (cx + halfW).roundToInt()
        val b = (pillTop() + motion.height.target + pad).roundToInt()
        if (l == lastBounds[0] && t == lastBounds[1] && r == lastBounds[2] && b == lastBounds[3]) return
        lastBounds = intArrayOf(l, t, r, b)
        host?.onTouchBounds(l, t, r, b)
    }

    /** Lens centre in this view's coordinates (the live view spans the full screen width). */
    private fun centerX(): Float = if (previewMode) width / 2f else geometry.cameraCenterX

    // ── Frame loop ─────────────────────────────────────────────────────
    private fun scheduleFrame() {
        if (sleeping) {
            // Keep state exact while dark; one cheap redraw so the first lit frame is right.
            motion.snapAll()
            shackle.snapTo(shackle.target)
            invalidate()
            return
        }
        if (frameScheduled || !isAttachedToWindow) return
        removeCallbacks(lowRateTick)
        lowRatePending = false
        frameScheduled = true
        hintRate(RATE_HIGH)
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun scheduleLowRate(delayMs: Long = 33L) {
        if (sleeping) return
        if (lowRatePending || frameScheduled || !isAttachedToWindow) return
        lowRatePending = true
        hintRate(if (delayMs <= 20L) RATE_NORMAL else RATE_LOW)
        postDelayed(lowRateTick, delayMs)
    }

    override fun doFrame(frameTimeNanos: Long) {
        frameScheduled = false
        val dt = if (lastFrameNanos == 0L) 1f / 120f else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
        lastFrameNanos = frameTimeNanos
        motion.step(dt)
        shackle.step(dt)
        ambientTime += dt
        val k = 1f - exp(-dt * 5f)
        glowA = lerpColor(glowA, targetGlowA, k)
        glowB = lerpColor(glowB, targetGlowB, k)
        invalidate()
        when {
            needsFullRate() -> scheduleFrame()
            // Live content gets only the rate it needs: beat-synced waves 60 fps, progress and
            // scenes 30 fps, the breathing battery 15 fps. Ticking clocks are redrawn once a second.
            contentAnimating() -> scheduleLowRate(contentDelayMs().let { if (powerSave) max(it, 33L) else it })
            idle && config.idleBreathing -> {
                motion.settle()
                scheduleLowRate(66L)              // slow 15 fps breathing, nearly free
            }
            else -> onSettled()
        }
    }

    private fun needsFullRate(): Boolean =
        !motion.atRest || !shackle.isAtRest || previewMode || scrubFraction >= 0f || hoverSeekF >= 0f ||
            SystemClock.uptimeMillis() - shakeStart < 900L ||
            SystemClock.uptimeMillis() < mediaAnimUntil ||
            SystemClock.uptimeMillis() - privacyChangedAt < 700L ||
            (eventKey != null && SystemClock.uptimeMillis() - eventStart < 4_200L) ||
            (state.primary?.kind == ActivityKind.LOCK && SystemClock.uptimeMillis() - unlockStart < 2_600L) ||
            SystemClock.uptimeMillis() < rollActiveUntil ||
            SystemClock.uptimeMillis() < ambientBoostUntil || glowA != targetGlowA || glowB != targetGlowB ||
            swipePull != 0f || swipeTarget != 0f || SystemClock.uptimeMillis() - dropletAt < 700L

    private fun contentAnimating(): Boolean {
        if (state.mode == Mode.DORMANT || docked) return false
        val focus = if (state.mode == Mode.EXPANDED) state.expanded ?: state.primary else state.primary
        if (focus?.equalizer == true) return true
        if (SystemClock.uptimeMillis() < marqueeLiveUntil) return true      // scrolling long text
        if (SystemClock.uptimeMillis() < dimFadeUntil) return true          // screen-protection fade
        if (Season.current() != Season.Theme.NONE && state.mode != Mode.DORMANT) return true   // snow / sparks
        if (focus?.kind == ActivityKind.CHARGING) return true      // living battery, ~30 fps
        if (focus?.kind == ActivityKind.DOWNLOAD) return true      // gliding progress bar
        if (focus?.kind == ActivityKind.PAYMENT) return true
        if (focus?.kind == ActivityKind.ALARM || focus?.kind == ActivityKind.CAST) return true
        if (focus?.kind == ActivityKind.WORKOUT || focus?.kind == ActivityKind.POWERSHARE) return true
        if (focus?.kind == ActivityKind.SYSTEM_EVENT && focus.variant.isNotEmpty()) return true
        return state.urgentIds.isNotEmpty()
    }

    private fun hasTimeBasedContent(): Boolean =
        state.stack.any { it.countdownEndElapsed != null || it.chronometerStartWall != null || it.seek != null }

    private fun contentDelayMs(): Long {
        val focus = if (state.mode == Mode.EXPANDED) state.expanded ?: state.primary else state.primary
        return when {
            focus?.equalizer == true -> 16L
            SystemClock.uptimeMillis() < marqueeLiveUntil -> 16L        // smooth sideways glide
            state.urgentIds.isNotEmpty() -> 16L
            focus?.kind == ActivityKind.CHARGING -> 66L
            else -> 33L
        }
    }

    /**
     * LTPO pacing (Android 15+): ask the panel for 120 Hz only while something springs or is
     * dragged, a low rate for slow live content, and nothing once still, so it can drop to 1 Hz.
     */
    private var rateHint = Float.NaN
    private fun hintRate(cat: Float) {
        if (android.os.Build.VERSION.SDK_INT < 35 || cat == rateHint) return
        rateHint = cat
        runCatching { setRequestedFrameRate(cat) }
    }

    private fun onSettled() {
        hintRate(RATE_IDLE)
        lastFrameNanos = 0L
        motion.settle()
        updateTouchBounds()
        if (state.mode == Mode.DORMANT && !config.alwaysOn && !previewMode) host?.onReadyToDetach()
        if (docked && motion.dock.value <= 0.01f) visibility = INVISIBLE
    }

    // ── Drawing ────────────────────────────────────────────────────────
    override fun onDraw(canvas: Canvas) {
        frameCounter++
        hits.clear()
        val shiftSave = canvas.save()
        val (sx, sy) = pixelShift()
        if (sx != 0f || sy != 0f) canvas.translate(sx, sy)
        try {
            drawFrame(canvas)
        } finally {
            canvas.restoreToCount(shiftSave)
        }
    }

    // ───────────────────────────── OLED screen protection ─────────────────────────────
    // Standard: content drifts ±1.5 dp every 3 min, dims to 65 % after 2 min unchanged, white at 94 %.
    // Maximum:  ±3 dp every minute, dims to 45 % after 45 s, white at 88 %.  Off: none of it.
    private data class Oled(val shiftDp: Float, val periodMs: Long, val dimAfterMs: Long, val dimTo: Float, val white: Float)

    private fun oled(): Oled? = when (style("oled", "standard")) {
        "off" -> null
        "max" -> Oled(3f, 60_000L, 45_000L, 0.45f, 0.88f)
        else -> Oled(1.5f, 180_000L, 120_000L, 0.65f, 0.94f)
    }

    private var lastChangeMs = SystemClock.uptimeMillis()
    private var lastChangeKey = ""
    private var dimShown = 1f

    private fun pixelShift(): Pair<Float, Float> {
        val o = oled() ?: return 0f to 0f
        val step = (System.currentTimeMillis() / o.periodMs) % 8
        val ang = step * (Math.PI.toFloat() / 4f)
        return dp(o.shiftDp) * kotlin.math.cos(ang) to dp(o.shiftDp) * sin(ang)
    }

    /** Brightness factor for the small island's content: softer white, dimmed when nothing changes. */
    private fun protectFactor(): Float {
        val o = oled() ?: return 1f
        val still = SystemClock.uptimeMillis() - lastChangeMs > o.dimAfterMs
        val target = if (still) o.dimTo else 1f
        dimShown += (target - dimShown) * 0.08f
        if (abs(dimShown - target) < 0.01f) dimShown = target
        return o.white * dimShown
    }

    private fun markChanged() {
        lastChangeMs = SystemClock.uptimeMillis()
        val o = oled() ?: return
        removeCallbacks(oledTick)
        postDelayed(oledTick, o.dimAfterMs + 50L)
    }

    /** Wakes the view to fade the dim in and to move to the next shift position. */
    private val oledTick = object : Runnable {
        override fun run() {
            dimFadeUntil = SystemClock.uptimeMillis() + 1_500L
            scheduleFrame()
            val o = oled() ?: return
            postDelayed(this, o.periodMs)
        }
    }
    private var dimFadeUntil = 0L

    private fun drawFrame(canvas: Canvas) {
        val g = geometry
        val now = SystemClock.elapsedRealtime()
        val compactH = compactHeight()
        val top = pillTop()
        // Timer reached zero → the island shakes (decaying wobble), like iOS.
        val shakeT = (SystemClock.uptimeMillis() - shakeStart) / 1000f
        val shake = if (shakeT in 0f..0.9f) sin(shakeT * 46f) * dp(5f) * exp(-shakeT * 4.5f) else 0f
        // Liquid swipe: the glass follows your finger, stretching toward it like a drop being pulled.
        swipePull += (swipeTarget - swipePull) * (if (dragging) 0.45f else 0.16f)
        if (abs(swipePull) < 0.3f && !dragging) swipePull = 0f
        val pullOnMain = if (downOnBubble || downOnBubble2) 0f else swipePull
        val cx = centerX() + shake + pullOnMain * 0.35f
        checkTimerFinished(now)
        val lift = 1f + 0.05f * motion.lift.value
        // Liquid: while the island races wider it thins (and vice versa), like a drop of mercury.
        val squash = (motion.width.velocity / dp(2600f)).coerceIn(-0.14f, 0.14f)
        val w = max(motion.width.value, 0f) * lift * (1f + squash * 0.25f) + abs(pullOnMain) * 0.45f
        val h = max(motion.height.value + motion.stretch.value, 0f) * lift * (1f - squash * 0.55f)
        if (w < 1f || h < 1f) {
            mainRect.setEmpty()
            bubbleDrawnR = 0f
            return
        }
        val r = min(max(motion.radius.value, 0f) * lift, min(w, h) / 2f)
        drawnRadius = r
        val mainCy = top + h / 2f
        mainRect.set(cx - w / 2f, top, cx + w / 2f, top + h)
        bubbleDrawnR = max(motion.bubbleRadius.value, 0f)
        bubbleCx = cx + motion.bubbleOffset.value + (if (downOnBubble) swipePull else 0f)
        bubble2DrawnR = max(motion.bubble2Radius.value, 0f)
        bubble2Cx = cx + motion.bubble2Offset.value + (if (downOnBubble2) swipePull else 0f)
        bubbleCy = g.compactCenterY

        val dock = motion.dock.value.coerceIn(0f, 1f)
        if (dock <= 0.01f) return
        val layer = if (dock < 0.99f) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (dock * 255).roundToInt()) else -1

        val boost = ((ambientBoostUntil - SystemClock.uptimeMillis()) / 2_200f).coerceIn(0f, 1f)
        val morph = motion.morph.value.coerceIn(0f, 1f)
        frame.viewWidth = width.toFloat()
        frame.viewHeight = height.toFloat()
        frame.mainCx = cx
        frame.mainCy = mainCy
        frame.halfW = w / 2f
        frame.halfH = h / 2f
        frame.radius = r
        frame.bubbleX = bubbleCx
        frame.bubbleY = bubbleCy
        frame.bubbleR = bubbleDrawnR
        frame.bubble2X = bubble2Cx
        frame.bubble2Y = bubbleCy
        frame.bubble2R = bubble2DrawnR
        // Liquid neck only while bubbles are splitting off / merging; at rest they sit cleanly apart.
        val split = (abs(motion.bubbleOffset.value - motion.bubbleOffset.target) + abs(motion.bubble2Offset.value - motion.bubble2Offset.target)) / dp(14f) +
            (abs(motion.bubbleOffset.velocity) + abs(motion.bubble2Offset.velocity)) / dp(500f)
        // Mercury: a thick liquid bridge while things split, merge or are pulled.
        val pulling = (abs(swipePull) / dp(14f)).coerceIn(0f, 1f)
        frame.goo = dp(2f) + dp(12f) * max(split.coerceIn(0f, 1f), pulling * 0.8f)
        // Swiping through activities: a droplet pulls away from the glass in the swipe direction,
        // stretches on a liquid neck, snaps off and evaporates (only when that side is free).
        val dt = (SystemClock.uptimeMillis() - dropletAt) / 1000f
        if (dt in 0f..0.62f) {
            val e = 1f - (1f - (dt / 0.62f)).let { it * it * it }
            val dr = h * 0.30f * (1f - (dt / 0.62f).let { it * it })
            val dx = dropletDir * (w / 2f * 0.62f + (w / 2f * 0.38f + dp(16f)) * e)
            if (dropletDir < 0f && bubbleDrawnR < dp(2f)) {
                frame.bubbleX = cx + dx; frame.bubbleY = mainCy; frame.bubbleR = dr
            } else if (dropletDir > 0f && bubble2DrawnR < dp(2f)) {
                frame.bubble2X = cx + dx; frame.bubble2Y = mainCy; frame.bubble2R = dr
            }
            frame.goo = max(frame.goo, dp(13f) * (1f - dt / 0.62f))
        }
        frame.cameraX = cx
        frame.cameraY = g.cameraCenterY
        frame.cameraR = if (g.hasCutout) g.cameraRadius else -100f
        frame.time = ambientTime
        val ringIdle = idle && config.idleStyle == "RING"
        frame.glow = if (config.glow <= 0.001f) 0f else if (ringIdle) {
            // Camera ring: a black ring on a black status bar is invisible, so it gets a clear glow.
            config.glow * (if (config.idleBreathing) 0.55f + 0.25f * sin(ambientTime * 1.4f) else 0.65f)
        } else if (idle) {
            config.glow * (if (config.idleBreathing) 0.22f + 0.18f * sin(ambientTime * 1.4f) else 0.15f)
        } else {
            config.glow * (0.45f + 0.55f * morph + 0.5f * boost)
        }
        // Glass only shows while it moves: a specular edge that flares with speed, then fades to pure black.
        val energy = (abs(motion.width.velocity) / dp(1600f) + abs(motion.height.velocity) / dp(1100f) +
            abs(motion.bubbleOffset.velocity) / dp(900f) + abs(motion.stretch.value) / dp(26f) + motion.lift.value * 0.6f)
            .coerceIn(0f, 1f)
        frame.rim = config.rim * (if (ringIdle) max(energy, 0.45f) else energy) * (if (previewMode) 1f else light.step())
        frame.dispersion = config.dispersion * 2.2f
        frame.density = density
        frame.colorA = glowA
        frame.colorB = glowB
        val margin = dp(12f)
        frame.drawL = minOf(cx - w / 2f, bubbleCx - bubbleDrawnR, bubble2Cx - bubble2DrawnR) - margin
        frame.drawR = maxOf(cx + w / 2f, bubbleCx + bubbleDrawnR, bubble2Cx + bubble2DrawnR) + margin
        frame.drawT = max(0f, top - margin)
        frame.drawB = top + h + margin
        // Open, the island floats: a soft shadow beneath it, so it lifts off light screens too.
        if (morph > 0.02f) {
            shadowPaint.alpha = (morph * 150f * dock).roundToInt()
            canvas.drawRoundRect(cx - w / 2f + dp(6f), top + dp(10f), cx + w / 2f - dp(6f), top + h + dp(14f), r, r, shadowPaint)
        }
        material.draw(canvas, frame)

        val p = state.primary
        val morphAlpha = (1f - morph * 2.4f).coerceIn(0f, 1f)
        // Screen protection only dims; the blur belongs to the open/close morph alone.
        val compactAlpha = morphAlpha * protectFactor()
        if (p != null && compactAlpha > 0f) {
            val mb = config.styles["mb"]?.toFloatOrNull() ?: 1f
            val blur = (((1f - morphAlpha) * dp(10f)) + ((1f - motion.swap.value.coerceIn(0f, 1f)) * dp(4f))) * mb
            withBlur(canvas, compactNode, blur) { c ->
                val z = 1f + morph * 0.35f              // content swells with the island as it opens
                val sv = c.save()
                c.scale(z, z, cx, mainCy)
                drawCompact(c, p, cx, mainCy, w, compactH, compactAlpha, now)
                c.restoreToCount(sv)
            }
        }
        val secondary = state.secondary
        if (secondary != null && bubbleDrawnR > dp(3f)) drawBubble(canvas, secondary, compactH, now, bubbleCx, bubbleDrawnR)
        val third = state.queue.firstOrNull()
        if (third != null && bubble2DrawnR > dp(3f)) drawBubble(canvas, third, compactH, now, bubble2Cx, bubble2DrawnR)

        val deck = motion.deck.value.coerceIn(0f, 1f)
        val expandedAlpha = ((morph - 0.5f) / 0.5f).coerceIn(0f, 1f)
        if (expandedAlpha > 0f) {
            val focus = state.expanded ?: p
            if (deck < 0.5f && focus != null) {
                val a = expandedAlpha * (1f - deck * 2f)
                val sc = 0.9f + 0.1f * (1f - (1f - a) * (1f - a))
                // iOS-style morph: content comes into focus (blur → sharp) as it grows in.
                withBlur(canvas, expandedNode, (1f - a) * dp(16f)) { c ->
                    val save = c.save()
                    c.scale(sc, sc, cx, top)
                    drawExpanded(c, focus, cx, top, w, compactH, a, now)
                    c.restoreToCount(save)
                }
            }
            if (deck > 0.01f) drawDeck(canvas, cx, top, w, compactH, expandedAlpha * deck, now)
        }
        val season = Season.current()
        if (season != Season.Theme.NONE && !previewMode) drawSeason(canvas, season, cx, top, w, h, r, morph)
        drawPrivacyDot(canvas, cx, w, morph)
        drawTuckDot(canvas, cx, w, morph)
        if (layer >= 0) canvas.restoreToCount(layer)
    }

    // ───────────────────────────── Holiday themes ─────────────────────────────

    private val seasonPath = android.graphics.Path()

    /**
     * Christmas: a little Santa hat on the island's left end and snow drifting inside it.
     * New Year: golden sparks and firework bursts inside the island.
     */
    private fun drawSeason(canvas: Canvas, theme: Season.Theme, cx: Float, top: Float, w: Float, h: Float, r: Float, morph: Float) {
        if (w < dp(20f) || h < dp(10f)) return
        val t = SystemClock.uptimeMillis() / 1000f
        // Inside the island: snow / sparks, clipped to its rounded shape.
        val sv = canvas.save()
        seasonPath.reset()
        seasonPath.addRoundRect(cx - w / 2f, top, cx + w / 2f, top + h, r, r, android.graphics.Path.Direction.CW)
        canvas.clipPath(seasonPath)
        val n = if (morph > 0.5f) 26 else 8
        val strength = if (morph > 0.5f) 0.8f else 0.7f
        for (i in 0 until n) {
            val seed = i * 97.31f
            val speed = 0.12f + (i % 5) * 0.035f
            val ph = ((t * speed) + (seed % 1f) + i * 0.137f) % 1f
            val x = cx - w / 2f + ((seed * 13.7f) % 1000f) / 1000f * w + sin(t * 1.3f + i) * dp(4f)
            val twinkle = 0.55f + 0.45f * abs(sin(t * 3.1f + i * 1.7f))
            when (theme) {
                Season.Theme.CHRISTMAS, Season.Theme.EASTER -> {
                    // Falling: crisp white snow (a few six-armed flakes), or pastel confetti at Easter.
                    val y = top + ph * h
                    val fade = (1f - ph * 0.5f) * strength * twinkle
                    if (theme == Season.Theme.EASTER) {
                        fillPaint.color = intArrayOf(0xFFFFB3C7.toInt(), 0xFFB8E6FF.toInt(), 0xFFFFF1A8.toInt(), 0xFFC9F2C7.toInt(), 0xFFE0C8FF.toInt())[i % 5]
                        fillPaint.alpha = (255 * fade).roundToInt()
                        canvas.drawCircle(x, y, dp(1.2f + (i % 3) * 0.5f), fillPaint)
                    } else if (i % 4 == 0) {
                        strokePaint.shader = null
                        strokePaint.color = Color.WHITE
                        strokePaint.alpha = (255 * fade).roundToInt()
                        strokePaint.strokeWidth = dp(0.7f)
                        val fr = dp(2.4f)
                        for (k in 0 until 3) {
                            val ang = k * Math.PI.toFloat() / 3f + t * 0.6f
                            val dx = kotlin.math.cos(ang) * fr; val dy = sin(ang) * fr
                            canvas.drawLine(x - dx, y - dy, x + dx, y + dy, strokePaint)
                        }
                    } else {
                        fillPaint.color = Color.WHITE
                        fillPaint.alpha = (255 * fade).roundToInt()
                        canvas.drawCircle(x, y, dp(0.9f + (i % 3) * 0.5f), fillPaint)
                    }
                }
                Season.Theme.VALENTINE -> {
                    // Little pink hearts floating up.
                    val y = top + h - ph * h
                    fillPaint.color = if (i % 3 == 0) 0xFFFFB3C7.toInt() else 0xFFFF4D7A.toInt()
                    fillPaint.alpha = (255 * strength * twinkle * (1f - ph * 0.4f)).roundToInt()
                    heart(canvas, x, y, dp(2.4f + (i % 3) * 0.8f), fillPaint)
                }
                else -> {
                    // Rising sparks: gold (New Year, Lunar New Year, Diwali) or embers (Halloween).
                    val y = top + h - ph * h
                    fillPaint.color = when (theme) {
                        Season.Theme.HALLOWEEN -> if (i % 3 == 0) 0xFFB57BFF.toInt() else 0xFFFF8A1E.toInt()
                        Season.Theme.LUNAR -> if (i % 3 == 0) 0xFFFF4B3A.toInt() else 0xFFFFD25A.toInt()
                        else -> if (i % 3 == 0) Color.WHITE else 0xFFFFD60A.toInt()
                    }
                    fillPaint.alpha = (255 * strength * (0.4f + 0.6f * abs(sin(t * 5f + i)))).roundToInt()
                    canvas.drawCircle(x, y, dp(0.8f + (i % 3) * 0.45f), fillPaint)
                }
            }
        }
        if (theme == Season.Theme.NEWYEAR && morph > 0.5f) {
            // A firework bursting every couple of seconds somewhere in the card.
            for (k in 0 until 2) {
                val cyc = 2.2f
                val tt = (t + k * 1.1f) % cyc / cyc
                val idx = ((t + k * 1.1f) / cyc).toInt() + k * 7
                val bx = cx - w / 2f + w * (0.2f + ((idx * 37) % 60) / 100f)
                val by = top + h * (0.25f + ((idx * 53) % 40) / 100f)
                val rad = dp(28f) * outCubic(tt)
                for (s in 0 until 12) {
                    val ang = s * (Math.PI.toFloat() * 2f / 12f)
                    fillPaint.color = if (s % 2 == 0) 0xFFFFD60A.toInt() else Color.WHITE
                    fillPaint.alpha = (255 * (1f - tt) * 0.8f).roundToInt()
                    canvas.drawCircle(bx + kotlin.math.cos(ang) * rad, by + sin(ang) * rad, dp(1.3f), fillPaint)
                }
            }
        }
        canvas.restoreToCount(sv)
        // The holiday's little accessory sits on the island's left end while it's a pill.
        if (theme != Season.Theme.NEWYEAR && morph < 0.5f) {
            val a = (1f - morph * 2f).coerceIn(0f, 1f)
            val hx = cx - w / 2f + r * 0.55f
            val s = h * 0.62f
            // Kept low enough that the whole thing fits below the top edge of the screen.
            val hy = max(top + dp(1f), s * 0.98f + dp(2f))
            when (theme) {
                Season.Theme.CHRISTMAS -> santaHat(canvas, hx, hy, s, a, t)
                Season.Theme.EASTER -> bunnyEars(canvas, cx - w / 2f + r * 0.9f, top + dp(2f), h, a, t)
                else -> holidayIcon(canvas, theme, hx, max(top + h * 0.2f, s * 0.55f + dp(2f)), s * 0.95f, a, t)
            }
        }
    }

    private val holiPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun heart(c: Canvas, x: Float, y: Float, r: Float, p: Paint) {
        seasonPath.reset()
        seasonPath.moveTo(x, y + r * 0.95f)
        seasonPath.cubicTo(x - r * 1.35f, y + r * 0.1f, x - r * 0.9f, y - r * 1.05f, x, y - r * 0.35f)
        seasonPath.cubicTo(x + r * 0.9f, y - r * 1.05f, x + r * 1.35f, y + r * 0.1f, x, y + r * 0.95f)
        seasonPath.close()
        c.drawPath(seasonPath, p)
    }

    private fun lin(c0: Int, c1: Int, y0: Float, y1: Float, a: Float): Paint = holiPaint.apply {
        shader = android.graphics.LinearGradient(0f, y0, 0f, y1, c0, c1, android.graphics.Shader.TileMode.CLAMP)
        alpha = (255 * a).roundToInt()
    }

    /** Santa hat: shaded red felt with a fold, a fluffy trim and a soft pom-pom. */
    private fun santaHat(c: Canvas, hx: Float, hy: Float, s: Float, a: Float, t: Float) {
        val sv = c.save()
        c.rotate(-24f + sin(t * 1.6f) * 2.5f, hx, hy)          // swings a touch
        seasonPath.reset()
        seasonPath.moveTo(hx - s * 0.5f, hy)
        seasonPath.quadTo(hx - s * 0.12f, hy - s * 1.0f, hx + s * 0.6f, hy - s * 0.72f)
        seasonPath.quadTo(hx + s * 0.26f, hy - s * 0.36f, hx + s * 0.52f, hy)
        seasonPath.close()
        c.drawPath(seasonPath, lin(0xFFFF5A5F.toInt(), 0xFFB3141B.toInt(), hy - s, hy, a))
        // A soft highlight down the felt.
        holiPaint.shader = null
        holiPaint.color = Color.WHITE
        holiPaint.alpha = (40 * a).roundToInt()
        seasonPath.reset()
        seasonPath.moveTo(hx - s * 0.3f, hy - s * 0.1f)
        seasonPath.quadTo(hx - s * 0.05f, hy - s * 0.75f, hx + s * 0.4f, hy - s * 0.7f)
        seasonPath.quadTo(hx + 0f, hy - s * 0.6f, hx - s * 0.12f, hy - s * 0.1f)
        seasonPath.close()
        c.drawPath(seasonPath, holiPaint)
        // Fluffy trim: overlapping soft circles.
        for (k in 0..6) {
            val x = hx - s * 0.58f + k * s * 0.193f
            val y = hy + sin(k * 1.9f) * s * 0.02f
            c.drawCircle(x, y, s * 0.15f, lin(Color.WHITE, 0xFFDCE1EA.toInt(), y - s * 0.15f, y + s * 0.15f, a))
        }
        val px = hx + s * 0.6f; val py = hy - s * 0.72f
        c.drawCircle(px, py, s * 0.17f, lin(Color.WHITE, 0xFFD5DAE4.toInt(), py - s * 0.17f, py + s * 0.17f, a))
        holiPaint.shader = null
        c.restoreToCount(sv)
    }

    /** Easter: two soft bunny ears peeking over the island's left end, twitching now and then. */
    private fun bunnyEars(c: Canvas, x0: Float, top: Float, h: Float, a: Float, t: Float) {
        val len = h * 0.72f
        val baseY = max(top + h * 0.28f, len + dp(2f))
        for (k in 0..1) {
            val bx = x0 + (k - 0.5f) * h * 0.42f
            val twitch = if (k == 1) max(0f, sin(t * 2.3f) - 0.8f) * 60f else 0f
            val sv = c.save()
            c.rotate((if (k == 0) -14f else 12f) + twitch, bx, baseY)
            c.drawOval(bx - len * 0.24f, baseY - len, bx + len * 0.24f, baseY, lin(Color.WHITE, 0xFFE3E6EE.toInt(), baseY - len, baseY, a))
            c.drawOval(bx - len * 0.11f, baseY - len * 0.86f, bx + len * 0.11f, baseY - len * 0.1f, lin(0xFFFFC2D4.toInt(), 0xFFFF8FB0.toInt(), baseY - len, baseY, a))
            c.restoreToCount(sv)
        }
        holiPaint.shader = null
    }

    /** The holiday's icon: glossy heart, pumpkin, red lantern, diya lamp, egg or tree. */
    private fun holidayIcon(c: Canvas, theme: Season.Theme, x: Float, y: Float, s: Float, a: Float, t: Float) {
        when (theme) {
            Season.Theme.VALENTINE -> {
                val beat = 1f + 0.08f * max(0f, sin(t * 6f))
                heart(c, x, y, s * 0.42f * beat, lin(0xFFFF7A9C.toInt(), 0xFFD6123F.toInt(), y - s * 0.4f, y + s * 0.4f, a))
                holiPaint.shader = null; holiPaint.color = Color.WHITE; holiPaint.alpha = (150 * a).roundToInt()
                c.drawCircle(x - s * 0.16f, y - s * 0.12f, s * 0.07f, holiPaint)
            }
            Season.Theme.HALLOWEEN -> {
                val r = s * 0.42f
                for (k in -1..1) c.drawOval(x - r * 0.62f + k * r * 0.45f, y - r * 0.78f, x + r * 0.62f + k * r * 0.45f, y + r * 0.78f,
                    lin(0xFFFFA43A.toInt(), 0xFFD2560A.toInt(), y - r, y + r, a))
                holiPaint.shader = null; holiPaint.color = 0xFF3FAA4F.toInt(); holiPaint.alpha = (255 * a).roundToInt()
                c.drawRoundRect(x - r * 0.1f, y - r * 1.12f, x + r * 0.12f, y - r * 0.68f, r * 0.06f, r * 0.06f, holiPaint)
                // Glowing face.
                holiPaint.color = 0xFFFFE27A.toInt(); holiPaint.alpha = ((150 + 100 * abs(sin(t * 3f))) * a).roundToInt()
                seasonPath.reset()
                seasonPath.moveTo(x - r * 0.45f, y - r * 0.15f); seasonPath.lineTo(x - r * 0.2f, y - r * 0.4f); seasonPath.lineTo(x - r * 0.12f, y - r * 0.1f); seasonPath.close()
                seasonPath.moveTo(x + r * 0.45f, y - r * 0.15f); seasonPath.lineTo(x + r * 0.2f, y - r * 0.4f); seasonPath.lineTo(x + r * 0.12f, y - r * 0.1f); seasonPath.close()
                c.drawPath(seasonPath, holiPaint)
                c.drawRoundRect(x - r * 0.4f, y + r * 0.15f, x + r * 0.4f, y + r * 0.32f, r * 0.08f, r * 0.08f, holiPaint)
            }
            Season.Theme.LUNAR -> {
                val r = s * 0.4f
                val sw = sin(t * 1.8f) * 6f
                val sv = c.save(); c.rotate(sw, x, y - r * 1.2f)
                holiPaint.shader = null; holiPaint.color = 0xFFFFD25A.toInt(); holiPaint.alpha = (255 * a).roundToInt()
                c.drawRect(x - r * 0.04f, y - r * 1.25f, x + r * 0.04f, y - r * 0.8f, holiPaint)
                c.drawOval(x - r * 0.8f, y - r * 0.8f, x + r * 0.8f, y + r * 0.7f, lin(0xFFFF5A47.toInt(), 0xFFB8160E.toInt(), y - r * 0.8f, y + r * 0.7f, a))
                holiPaint.shader = null; holiPaint.color = 0xFFFFD25A.toInt(); holiPaint.alpha = (255 * a).roundToInt()
                c.drawRoundRect(x - r * 0.45f, y - r * 0.92f, x + r * 0.45f, y - r * 0.72f, r * 0.05f, r * 0.05f, holiPaint)
                c.drawRoundRect(x - r * 0.45f, y + r * 0.62f, x + r * 0.45f, y + r * 0.82f, r * 0.05f, r * 0.05f, holiPaint)
                c.drawRect(x - r * 0.05f, y + r * 0.82f, x + r * 0.05f, y + r * 1.3f, holiPaint)
                c.restoreToCount(sv)
            }
            Season.Theme.DIWALI -> {
                val r = s * 0.42f
                // Clay lamp with a flickering flame.
                seasonPath.reset()
                seasonPath.moveTo(x - r, y + r * 0.1f)
                seasonPath.quadTo(x, y + r * 0.95f, x + r, y + r * 0.1f)
                seasonPath.close()
                c.drawPath(seasonPath, lin(0xFFE8964A.toInt(), 0xFF9C4A16.toInt(), y, y + r, a))
                val fl = 1f + 0.12f * sin(t * 11f) + 0.06f * sin(t * 17f)
                holiPaint.shader = null; holiPaint.color = 0xFFFFB02E.toInt(); holiPaint.alpha = (110 * a).roundToInt()
                c.drawCircle(x, y - r * 0.35f, r * 0.75f * fl, holiPaint)
                seasonPath.reset()
                seasonPath.moveTo(x, y - r * 1.0f * fl)
                seasonPath.quadTo(x + r * 0.35f, y - r * 0.3f, x, y + r * 0.05f)
                seasonPath.quadTo(x - r * 0.35f, y - r * 0.3f, x, y - r * 1.0f * fl)
                seasonPath.close()
                c.drawPath(seasonPath, lin(0xFFFFF4C2.toInt(), 0xFFFF8A1E.toInt(), y - r, y, a))
            }
            Season.Theme.EASTER -> {
                val r = s * 0.4f
                c.drawOval(x - r * 0.75f, y - r, x + r * 0.75f, y + r * 0.9f, lin(0xFFB8E6FF.toInt(), 0xFFFFB3C7.toInt(), y - r, y + r, a))
                holiPaint.shader = null; holiPaint.color = Color.WHITE; holiPaint.alpha = (200 * a).roundToInt()
                c.drawRect(x - r * 0.72f, y - r * 0.05f, x + r * 0.72f, y + r * 0.12f, holiPaint)
            }
            else -> {}
        }
        holiPaint.shader = null
    }

    private fun outCubic(x: Float): Float { val k = 1f - x.coerceIn(0f, 1f); return 1f - k * k * k }

    /** iPhone-style indicator: green dot = camera in use, orange = microphone, just right of the island. */
    private var tuckShown = 0f

    /** Something is tucked into the camera: a small soft dot to the left of the island. */
    private fun drawTuckDot(canvas: Canvas, cx: Float, w: Float, morph: Float) {
        val target = if (state.tucked > 0 && morph < 0.5f && !previewMode) 1f else 0f
        tuckShown += (target - tuckShown) * 0.25f
        if (abs(tuckShown - target) < 0.01f) tuckShown = target
        if (tuckShown <= 0.01f) return
        val leftEdge = minOf(cx - w / 2f, if (bubbleDrawnR > 1f) bubbleCx - bubbleDrawnR else cx, if (bubble2DrawnR > 1f) bubble2Cx - bubble2DrawnR else cx)
        fillPaint.shader = null
        fillPaint.color = Color.WHITE
        fillPaint.alpha = (tuckShown * 200).roundToInt()
        val breathe = 1f + 0.12f * sin(ambientTime * 2f)
        canvas.drawCircle(leftEdge - dp(9f), geometry.compactCenterY, dp(2.8f) * tuckShown * breathe, fillPaint)
    }

    private fun drawPrivacyDot(canvas: Canvas, cx: Float, w: Float, morph: Float) {
        val cam = com.day.auraglass.core.liveactivities.Privacy.camera.value
        val mic = com.day.auraglass.core.liveactivities.Privacy.mic.value
        val target = if ((cam || mic) && morph < 0.5f && !previewMode) 1f else 0f
        privacyShown += (target - privacyShown) * 0.25f
        if (abs(privacyShown - target) < 0.01f) privacyShown = target
        if (privacyShown <= 0.01f) return
        val right = maxOf(cx + w / 2f, if (bubbleDrawnR > 1f) bubbleCx + bubbleDrawnR else 0f, if (bubble2DrawnR > 1f) bubble2Cx + bubble2DrawnR else 0f)
        val x = right + dp(9f)
        val y = geometry.compactCenterY
        fillPaint.shader = null
        fillPaint.color = if (cam) 0xFF30D158.toInt() else 0xFFFF9F0A.toInt()
        fillPaint.alpha = (privacyShown * 255).roundToInt()
        val pop = 1f + 0.35f * sin(privacyShown * Math.PI.toFloat())
        canvas.drawCircle(x, y, dp(3.2f) * privacyShown * pop, fillPaint)
    }

    private fun drawCompact(c: Canvas, a: LiveActivity, cx: Float, cy: Float, w: Float, compactH: Float, alphaIn: Float, now: Long) {
        // New activity in the pill: old content is gone, new content rises in and settles with a spring.
        val sw = motion.swap.value
        val alpha = alphaIn * sw.coerceIn(0f, 1f)
        val save = c.save()
        c.translate(0f, (1f - sw) * dp(9f))
        c.scale(0.86f + 0.14f * sw, 0.86f + 0.14f * sw, cx, cy)
        drawCompactInner(c, a, cx, cy, w, compactH, alpha, now)
        c.restoreToCount(save)
        // New content: a thin streak of light glides across the glass once, like a fresh reflection.
        if (false && sw in 0.04f..0.985f && alphaIn > 0.3f && !mainRect.isEmpty) {   // shine on swap: removed (5.5)
            val p = ((sw - 0.04f) / 0.94f).coerceIn(0f, 1f)
            val band = compactH * 1.4f
            val x = mainRect.left - band + (mainRect.width() + band * 2f) * p
            glintPaint.shader = android.graphics.LinearGradient(x - band, 0f, x + band, 0f,
                intArrayOf(0x00FFFFFF, 0x59FFFFFF, 0x00FFFFFF), null, android.graphics.Shader.TileMode.CLAMP)
            glintPaint.alpha = (alphaIn * 255 * (1f - p * 0.6f)).roundToInt()
            val rr = mainRect.height() / 2f
            c.drawRoundRect(mainRect, rr, rr, glintPaint)
        }
    }

    private val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var swipeTarget = 0f
    private var swipePull = 0f
    private var dropletAt = 0L
    private var dropletDir = 0f

    /** Plays the liquid "pulling apart" when swiping to the next activity. */
    private fun liquidDroplet(dir: Float) {
        dropletDir = dir
        dropletAt = SystemClock.uptimeMillis()
        scheduleFrame()
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        maskFilter = android.graphics.BlurMaskFilter(18f * context.resources.displayMetrics.density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val iconGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = android.graphics.BlurMaskFilter(3.5f * context.resources.displayMetrics.density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tileRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** A glass icon tile (gradient tint, lit rim) behind an expanded activity's icon. */
    private fun drawTile(c: Canvas, l: Float, t: Float, size: Float, color: Int, alpha: Float) {
        val col = if (config.colorful) color else Color.WHITE
        val rad = size * 0.27f
        tilePaint.shader = android.graphics.LinearGradient(l, t, l + size, t + size,
            intArrayOf(withA(col, 0.30f * alpha), withA(col, 0.12f * alpha)), null, android.graphics.Shader.TileMode.CLAMP)
        c.drawRoundRect(l, t, l + size, t + size, rad, rad, tilePaint)
        tileRim.strokeWidth = dp(1f)
        tileRim.shader = android.graphics.LinearGradient(0f, t, 0f, t + size,
            intArrayOf(withA(Color.WHITE, 0.30f * alpha), withA(col, 0.08f * alpha)), null, android.graphics.Shader.TileMode.CLAMP)
        c.drawRoundRect(l + dp(0.5f), t + dp(0.5f), l + size - dp(0.5f), t + size - dp(0.5f), rad, rad, tileRim)
    }

    private fun withA(c: Int, a: Float) = Color.argb((255 * a.coerceIn(0f, 1f)).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))

    private fun drawCompactInner(c: Canvas, a: LiveActivity, cx: Float, cy: Float, w: Float, compactH: Float, alpha: Float, now: Long) {
        // With bubbles beside it the pill is slim: content hugs the lens and the ends a bit closer.
        val tight = state.secondary != null
        val camGap = geometry.cameraRadius + dp(if (tight) 3f else 5f)       // hug the lens, never under it
        val edge = dp(if (tight) 9f else 12f)
        val wingW = w / 2f - camGap - edge
        val leftX = cx - w / 2f + edge
        val rightX = cx + w / 2f - edge
        val urgent = a.id in state.urgentIds
        val accent = accentOf(a, urgent)
        // Content keeps its natural size whatever pill size / width the user picks.
        val baseH = geometry.compactHeight
        val icon = min(baseH * 0.62f, wingW)
        val a255 = (alpha * 255).roundToInt()

        if (a.kind == ActivityKind.LOCK) {
            // Padlock in the left wing. Unlock: the shackle pops open, then the lock fades away.
            val px = cx - w / 2f + dp(12f) + baseH * 0.36f
            val size = baseH * 0.72f
            if (style("lock", "face") == "minimal") {
                // Minimal: a single soft dot that fades out on unlock.
                val u = if (a.title == "Unlocked") (SystemClock.uptimeMillis() - unlockStart) / 1000f else 0f
                fillPaint.color = Color.WHITE
                fillPaint.alpha = (alpha * 255 * (1f - (u / 0.5f).coerceIn(0f, 1f))).roundToInt()
                c.drawCircle(px, cy, dp(3.5f), fillPaint)
                return
            }
            if (a.title == "Unlocked") {
                val u = (SystemClock.uptimeMillis() - unlockStart) / 1000f
                val fade = ((u - 0.55f) / 0.4f).coerceIn(0f, 1f)
                val sc = 1f + 0.12f * kotlin.math.sin((u / 0.35f).coerceIn(0f, 1f) * Math.PI.toFloat())
                val sv = c.save()
                c.scale(sc * (1f - 0.25f * fade), sc * (1f - 0.25f * fade), px, cy)
                scenes.drawPadlock(c, px, cy + dp(1f), size, shackle.value, alpha * (1f - fade))
                c.restoreToCount(sv)
                // Face / fingerprint recognised: corner brackets snap round the lock and a scan
                // line sweeps down once, like Face ID, then the brackets fade with it.
                val scan = (u / 0.45f).coerceIn(0f, 1f)
                val ba = if (style("lock", "face") != "face") 0f else alpha * (1f - fade) * (if (u < 0.08f) u / 0.08f else 1f)
                if (ba > 0.01f) {
                    val half = size * (0.6f - 0.08f * scan)
                    val arm = half * 0.42f
                    strokePaint.color = Color.WHITE
                    strokePaint.strokeWidth = dp(1.6f)
                    strokePaint.strokeCap = Paint.Cap.ROUND
                    strokePaint.alpha = (ba * 255).roundToInt()
                    for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
                        val x0 = px + sx * half
                        val y0 = cy + sy * half
                        c.drawLine(x0, y0, x0 - sx * arm, y0, strokePaint)
                        c.drawLine(x0, y0, x0, y0 - sy * arm, strokePaint)
                    }
                    if (scan < 1f) {
                        val ly = cy - half + 2f * half * scan
                        strokePaint.alpha = (ba * 180 * (1f - scan)).roundToInt()
                        c.drawLine(px - half * 0.8f, ly, px + half * 0.8f, ly, strokePaint)
                    }
                }
            } else {
                scenes.drawPadlock(c, px, cy + dp(1f), size, shackle.value, alpha)
            }
            return
        }
        if (wingW < dp(8f)) return
        if (a.variant in setOf("valentine", "easter", "halloween", "lunar", "diwali")) {
            val th = when (a.variant) {
                "valentine" -> Season.Theme.VALENTINE; "easter" -> Season.Theme.EASTER; "halloween" -> Season.Theme.HALLOWEEN
                "lunar" -> Season.Theme.LUNAR; else -> Season.Theme.DIWALI
            }
            holidayIcon(c, th, leftX + icon / 2f, cy, icon, alpha, SystemClock.uptimeMillis() / 1000f)
            compactPaint.color = Color.WHITE
            compactPaint.alpha = a255
            drawRolling(c, "c:" + a.id, fit(a.compactTrailing, compactPaint, wingW), rightX, cy + textCenter(compactPaint), compactPaint)
            return
        }
        if (a.variant == "xmas" || a.variant == "newyear") {
            val t = SystemClock.uptimeMillis() / 1000f
            val gx = leftX + icon / 2f
            if (a.variant == "xmas") {
                // A little tree with a twinkling star.
                val s = icon * 0.95f
                fillPaint.color = 0xFF34C759.toInt()
                fillPaint.alpha = a255
                for (k in 0..2) {
                    val ty = cy - s * 0.35f + k * s * 0.24f
                    val half = s * (0.22f + k * 0.12f)
                    seasonPath.reset()
                    seasonPath.moveTo(gx, ty - s * 0.2f); seasonPath.lineTo(gx + half, ty + s * 0.12f); seasonPath.lineTo(gx - half, ty + s * 0.12f); seasonPath.close()
                    c.drawPath(seasonPath, fillPaint)
                }
                fillPaint.color = 0xFFFFD60A.toInt()
                fillPaint.alpha = (a255 * (0.6f + 0.4f * abs(sin(t * 4f)))).roundToInt()
                c.drawCircle(gx, cy - s * 0.56f, s * 0.09f, fillPaint)
            } else {
                val tt = (t % 1.4f) / 1.4f
                for (s in 0 until 10) {
                    val ang = s * (Math.PI.toFloat() * 2f / 10f)
                    val rr = icon * 0.45f * outCubic(tt)
                    fillPaint.color = if (s % 2 == 0) 0xFFFFD60A.toInt() else Color.WHITE
                    fillPaint.alpha = (a255 * (1f - tt * 0.8f)).roundToInt()
                    c.drawCircle(gx + kotlin.math.cos(ang) * rr, cy + sin(ang) * rr, dp(1.4f), fillPaint)
                }
            }
            compactPaint.color = Color.WHITE
            compactPaint.alpha = a255
            drawRolling(c, "c:" + a.id, fit(a.compactTrailing, compactPaint, wingW), rightX, cy + textCenter(compactPaint), compactPaint)
            return
        }
        if (a.variant == "shot" && a.art == null) {
            iconPaint.color = Color.WHITE
            iconPaint.alpha = a255
            GlyphPainter.draw(c, Glyph.SCREENSHOT, leftX + icon / 2f, cy, icon, iconPaint)
            compactPaint.color = Color.WHITE
            compactPaint.alpha = a255
            drawRolling(c, "c:" + a.id, fit(a.compactTrailing, compactPaint, wingW), rightX, cy + textCenter(compactPaint), compactPaint)
            return
        }
        if (a.variant == "shot" && a.art != null) {
            // Screenshot: the real thumbnail, as a little rounded card.
            val th = compactH * 0.7f
            val tw = th * a.art.width / a.art.height.coerceAtLeast(1)
            val l = leftX
            val r0 = RectF(l, cy - th / 2f, l + tw.coerceAtMost(wingW), cy + th / 2f)
            val sv = c.save()
            val pth = android.graphics.Path().apply { addRoundRect(r0, dp(4f), dp(4f), android.graphics.Path.Direction.CW) }
            c.clipPath(pth)
            fillPaint.alpha = a255
            c.drawBitmap(a.art, null, r0, fillPaint)
            c.restoreToCount(sv)
            compactPaint.color = Color.WHITE
            compactPaint.alpha = a255
            drawRolling(c, "c:" + a.id, fit(a.compactTrailing, compactPaint, wingW), rightX, cy + textCenter(compactPaint), compactPaint)
            return
        }
        if (a.kind == ActivityKind.SYSTEM_EVENT && a.variant.isNotEmpty()) {
            val t = (SystemClock.uptimeMillis() - eventStart) / 1000f
            scenes.drawEvent(c, a, cx, cy, w, compactH, drawnRadius, camGap, t, alpha, baseH)
            return
        }
        if (a.kind == ActivityKind.ALARM) {
            scenes.alarmBell(c, leftX + icon / 2f, cy, icon, SystemClock.uptimeMillis() / 1000f, alpha)
            compactPaint.color = Color.WHITE
            compactPaint.alpha = a255
            drawRolling(c, "c:" + a.id, fit(a.compactTrailing, compactPaint, wingW), rightX, cy + textCenter(compactPaint), compactPaint)
            return
        }
        if (a.kind == ActivityKind.CAST) {
            scenes.drawEvent(c, a, cx, cy, w, compactH, drawnRadius, camGap, SystemClock.uptimeMillis() / 1000f, alpha, baseH)
            if ((a.variant == "hotspot" || a.variant == "translate") && a.compactTrailing.isNotBlank()) {
                compactPaint.color = Color.WHITE
                compactPaint.alpha = a255
                drawRolling(c, "c:" + a.id, fit(a.compactTrailing, compactPaint, wingW), rightX, cy + textCenter(compactPaint), compactPaint)
            }
            return
        }
        if (a.kind == ActivityKind.RECORDING) {
            // A red dot that breathes like a REC light, with a soft red glow.
            val t = SystemClock.uptimeMillis() / 1000f
            val paused = a.compactTrailing == "Paused"
            val k = if (paused) 0.55f else if (style("recording", "pulse") == "solid") 1f else 0.75f + 0.25f * kotlin.math.sin(t * 4.2f)
            val dx = leftX + icon / 2f
            iconGlow.color = 0xFFFF3B30.toInt()
            iconGlow.alpha = (alpha * 160 * k).roundToInt()
            c.drawCircle(dx, cy, icon * 0.36f, iconGlow)
            // A glossy red lens: lit at the top-left, deep red at the edge, with a tiny highlight.
            val rr = icon * 0.3f * (0.92f + 0.08f * k)
            fillPaint.shader = android.graphics.RadialGradient(dx - rr * 0.35f, cy - rr * 0.4f, rr * 1.5f,
                intArrayOf(0xFFFF8A80.toInt(), 0xFFFF3B30.toInt(), 0xFFB3140C.toInt()), floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
            fillPaint.alpha = (alpha * 255 * (if (paused) 0.6f else 1f)).roundToInt()
            c.drawCircle(dx, cy, rr, fillPaint)
            fillPaint.shader = null
            fillPaint.color = Color.WHITE
            fillPaint.alpha = (alpha * 150).roundToInt()
            c.drawCircle(dx - rr * 0.35f, cy - rr * 0.4f, rr * 0.22f, fillPaint)
            val tr = trailingFor(a, now)
            if (tr.isNotBlank()) {
                compactPaint.color = Color.WHITE
                compactPaint.alpha = a255
                shrinkFit(tr, compactPaint, wingW) { text -> drawRolling(c, "c:" + a.id, text, rightX, cy + textCenter(compactPaint), compactPaint) }
            }
            return
        }
        if (a.kind == ActivityKind.DOWNLOAD) {
            drawDownloadCompact(c, a, cx, cy, w, compactH, alpha, leftX, rightX, wingW, icon)
            return
        }
        if (a.kind == ActivityKind.PAYMENT) {
            drawPaymentIcon(c, leftX + icon / 2f, cy, icon, startOf(a), alpha)
            if (a.compactTrailing.isNotBlank()) {
                compactPaint.color = Color.WHITE
                compactPaint.alpha = a255
                drawRolling(c, "c:" + a.id, a.compactTrailing, rightX, cy + textCenter(compactPaint), compactPaint)
            }
            return
        }
        if (a.kind == ActivityKind.CHARGING) {
            val t = SystemClock.uptimeMillis() / 1000f
            val protectedNow = "Protected" in a.subtitle
            when {
                protectedNow -> scenes.drawShield(c, leftX + icon / 2f, cy, icon * 0.86f, t, alpha)
                style("charging", "bolt") == "battery" -> scenes.battery(
                    c, leftX, cy - icon * 0.26f, icon * 1.05f, icon * 0.52f, a.batteryLevel ?: 0.5f, alpha, t, charging = true,
                    scheme = if ((a.batteryLevel ?: 1f) <= 0.2f) IslandScenes.SCHEME_RED else IslandScenes.SCHEME_GREEN,
                )
                style("charging", "bolt") == "ring" ->
                    scenes.drawCharging(c, a.copy(variant = "wireless"), cx, cy, w, compactH, drawnRadius, camGap, t, alpha, accent, baseH)
                else -> scenes.drawCharging(c, a, cx, cy, w, compactH, drawnRadius, camGap, t, alpha, accent, baseH)
            }
            compactPaint.color = accent
            compactPaint.alpha = a255
            drawRolling(c, "c:" + a.id, fit(a.compactTrailing, compactPaint, wingW), rightX, cy + textCenter(compactPaint), compactPaint)
            return
        }
        if (a.kind == ActivityKind.WORKOUT && a.variant.isNotEmpty()) {
            // The sport itself, animated, for as long as the workout runs.
            scenes.workout(c, leftX + icon / 2f + dp(2f), cy, baseH * 0.62f, SystemClock.uptimeMillis() / 1000f, a.variant, alpha)
            // Heart rate from your watch: every few seconds the clock swaps for a beating heart + bpm.
            val bpm = a.compactLeading.removePrefix("♥").trim().toIntOrNull()
            val ws = style("workout", "both")
            if (bpm != null && ws != "time" && (ws == "heart" || (now / 4_000L) % 2L == 1L)) {
                val beat = ((SystemClock.uptimeMillis() % (60_000L / bpm.coerceIn(40, 220))).toFloat() / (60_000f / bpm.coerceIn(40, 220)))
                val pulse = 1f + 0.18f * kotlin.math.exp(-beat * 9f)
                compactPaint.color = Color.WHITE
                compactPaint.alpha = a255
                val txt = "$bpm"
                val tw = compactPaint.measureText(txt)
                c.drawText(txt, rightX - tw, cy + textCenter(compactPaint), compactPaint)
                val hx = rightX - tw - dp(10f)
                val sv = c.save()
                c.scale(pulse, pulse, hx, cy)
                iconPaint.color = 0xFFFF375F.toInt()
                iconPaint.alpha = a255
                GlyphPainter.draw(c, Glyph.HEART, hx, cy, dp(13f), iconPaint)
                c.restoreToCount(sv)
                return
            }
        } else if (a.kind == ActivityKind.POWERSHARE) {
            scenes.powerShare(c, leftX + icon / 2f + dp(2f), cy, baseH * 0.62f, SystemClock.uptimeMillis() / 1000f, alpha)
        } else if (a.kind == ActivityKind.NAVIGATION) {
            // Turn arrow + distance to the turn, side by side.
            val ic = icon * 0.9f
            drawIconOrArt(c, a, leftX + ic / 2f, cy, ic, Color.WHITE, alpha, round = false)
            if (a.compactLeading.isNotBlank()) {
                compactPaint.color = Color.WHITE
                compactPaint.alpha = a255
                val tx = leftX + ic + dp(5f)
                marquee(c, a.compactLeading, compactPaint, tx, cy + textCenter(compactPaint), wingW - ic - dp(5f))
            }
        } else if (a.countdownEndElapsed != null && style("timer", "ring") == "ring") {
            // iOS timer: a ring that drains around the icon as time runs out.
            val end = a.countdownEndElapsed
            val left = (end - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            val total = max(a.countdownTotalMs ?: 0L, timerTotals.getOrPut(a.id) { left }).coerceAtLeast(1L)
            if (left > (timerTotals[a.id] ?: 0L)) timerTotals[a.id] = left
            val f = (left.toFloat() / total).coerceIn(0f, 1f)
            val rr = icon * 0.48f
            val ccx = leftX + icon / 2f
            strokePaint.shader = null
            strokePaint.strokeCap = Paint.Cap.ROUND
            strokePaint.strokeWidth = dp(2.2f)
            strokePaint.color = Color.WHITE
            strokePaint.alpha = (alpha * 46).roundToInt()
            c.drawCircle(ccx, cy, rr, strokePaint)
            strokePaint.color = accent
            strokePaint.alpha = a255
            c.drawArc(ccx - rr, cy - rr, ccx + rr, cy + rr, -90f, -360f * f, false, strokePaint)
            drawIconOrArt(c, a, ccx, cy, icon * 0.52f, accent, alpha, round = true)
        } else if (a.compactLeading.isNotBlank()) {
            compactPaint.color = Color.WHITE
            compactPaint.alpha = a255
            marquee(c, a.compactLeading, compactPaint, leftX, cy + textCenter(compactPaint), wingW)
        } else {
            drawIconOrArt(c, a, leftX + icon / 2f, cy, icon, accent, alpha, round = true)
        }

        val fullTrailing = trailingFor(a, now)
        // Too wide for the pill even at 85 %? Switch to the short form ("1:23") instead of "…".
        val trailing = if (fullTrailing.isNotBlank() && compactPaint.measureText(fullTrailing) * 0.66f > wingW)
            shortTrailing(a, now, fullTrailing) else fullTrailing
        val mediaStyle = if (a.kind == ActivityKind.MEDIA) style("media", "wave") else "wave"
        when {
            a.kind == ActivityKind.MEDIA && mediaStyle == "art" -> Unit
            a.kind == ActivityKind.MEDIA && mediaStyle == "time" && a.seek != null && a.seek.durationMs > 0L -> {
                val left = (a.seek.durationMs - a.seek.positionAt(now)).coerceAtLeast(0L)
                compactPaint.color = Color.WHITE
                compactPaint.alpha = a255
                drawRolling(c, "c:" + a.id, "-" + formatTime(left, false), rightX, cy + textCenter(compactPaint), compactPaint)
            }
            a.equalizer && trailing.isBlank() ->
                // iOS: the compact waveform takes the album artwork's colour.
                drawWave(c, rightX - dp(21f), cy, dp(21f), dp(15f), if (a.kind == ActivityKind.MEDIA && a.accent != 0) bright(a.accent) else accent, alpha, 1f)
            trailing.isNotBlank() -> {
                compactPaint.color = if (urgent || tintedTrailing(a.kind)) accent else Color.WHITE
                compactPaint.alpha = a255
                shrinkFit(trailing, compactPaint, wingW) { text ->
                    drawRolling(c, "c:" + a.id, text, rightX, cy + textCenter(compactPaint), compactPaint)
                }
            }
            a.progress != null -> drawRing(c, rightX - icon / 2f, cy, icon * 0.42f, a.progress, accent, alpha)
        }
    }

    /** Mini map: a dashed road, the travelled part lit white, the car (or bag) on it, a pin at you. */
    private fun drawRoad(c: Canvas, left: Float, y: Float, right: Float, f: Float, car: Boolean, alpha: Float) {
        val pinR = dp(9f)
        val end = right - pinR * 1.4f
        val x = left + (end - left) * f
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = dp(2.4f)
        strokePaint.alpha = (alpha * 60).roundToInt()
        strokePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(dp(5f), dp(5f)), 0f)
        c.drawLine(x, y, end, y, strokePaint)
        strokePaint.pathEffect = null
        strokePaint.alpha = (alpha * 255).roundToInt()
        c.drawLine(left, y, x, y, strokePaint)
        iconPaint.color = Color.WHITE
        iconPaint.alpha = (alpha * 255).roundToInt()
        GlyphPainter.draw(c, Glyph.PIN, right - pinR, y - pinR * 0.35f, pinR * 2f, iconPaint)
        fillPaint.color = Color.BLACK
        fillPaint.alpha = (alpha * 255).roundToInt()
        c.drawCircle(x, y, dp(11f), fillPaint)
        GlyphPainter.draw(c, if (car) Glyph.CAR else Glyph.BAG, x, y, dp(17f), iconPaint)
    }

    /** Download pill: app icon · live bar along the bottom · percentage → tick when finished. */
    private fun drawDownloadCompact(
        c: Canvas, a: LiveActivity, cx: Float, cy: Float, w: Float, compactH: Float, alpha: Float,
        leftX: Float, rightX: Float, wingW: Float, icon: Float,
    ) {
        val t = SystemClock.uptimeMillis() / 1000f
        val done = a.variant == "done"
        if (done && a.id !in doneAt) doneAt[a.id] = SystemClock.uptimeMillis()
        if (!done) doneAt.remove(a.id)
        val doneT = doneAt[a.id]?.let { (SystemClock.uptimeMillis() - it) / 1000f } ?: 0f
        val lift = dp(2f)
        val ic = icon * 0.9f
        drawIconOrArt(c, a, leftX + ic / 2f, cy - lift, ic, Color.WHITE, alpha, round = false)
        val rc = rightX - ic / 2f
        when {
            done -> scenes.doneTick(c, rc, cy - lift, ic * 0.95f, doneT, alpha, Color.WHITE)
            a.progress == null -> scenes.spinner(c, rc, cy - lift, ic * 0.78f, t, alpha)
            else -> {
                compactPaint.color = Color.WHITE
                compactPaint.alpha = (alpha * 255).roundToInt()
                drawRolling(c, "c:" + a.id, a.compactTrailing, rightX, cy - lift + textCenter(compactPaint), compactPaint)
            }
        }
        // Bar eases toward the real value instead of jumping between notification updates.
        val target = a.progress
        val shown = if (target == null) null else {
            val prev = shownProgress[a.id] ?: target
            val next = prev + (target - prev) * 0.14f
            shownProgress[a.id] = next
            next
        }
        if (shownProgress.size > 12) shownProgress.keys.retainAll(state.stack.map { it.id }.toSet())
        val barY = cy + compactH / 2f - dp(5.2f)
        val inset = compactH * 0.42f
        scenes.bar(c, cx - w / 2f + inset, cx + w / 2f - inset, barY, shown, t, alpha, if (done) (doneT / 0.4f).coerceIn(0f, 1f) else 0f)
    }

    private fun drawBubble(c: Canvas, s: LiveActivity, compactH: Float, now: Long, bx: Float, br: Float) {
        val full = compactH / 2f
        val grown = (br / full).coerceIn(0f, 1.3f)
        val alpha = ((grown - 0.5f) / 0.5f).coerceIn(0f, 1f) * protectFactor()
        if (alpha <= 0f) return
        val accent = accentOf(s, s.id in state.urgentIds)
        val fraction = ringFraction(s, now)
        // Icon pops in with the bubble's own overshoot.
        val pop = grown.coerceIn(0.6f, 1.15f)
        if (s.kind == ActivityKind.CHARGING && "Protected" in s.subtitle) {
            // Battery protected: the shield, in the bubble too.
            scenes.drawShield(c, bx, bubbleCy, br * 0.95f * pop, SystemClock.uptimeMillis() / 1000f, alpha)
            return
        }
        if (s.kind == ActivityKind.CHARGING) scenes.softHalo(c, bx, bubbleCy, br * 0.55f, accent, alpha, SystemClock.uptimeMillis() / 1000f)
        if (fraction != null) {
            drawRing(c, bx, bubbleCy, br - dp(3.5f), fraction, accent, alpha)
            drawIconOrArt(c, s, bx, bubbleCy, br * 0.95f * pop, accent, alpha, round = true)
        } else {
            drawIconOrArt(c, s, bx, bubbleCy, br * 1.25f * pop, accent, alpha, round = true)
        }
    }

    private fun drawExpanded(c: Canvas, a: LiveActivity, cx: Float, top: Float, w: Float, compactH: Float, alpha: Float, now: Long) {
        if (alpha <= 0f) return
        val left = cx - w / 2f + padX
        val right = cx + w / 2f - padX
        val urgent = a.id in state.urgentIds
        val accent = accentOf(a, urgent)
        val interactive = alpha > 0.6f
        val a255 = (alpha * 255).roundToInt()
        var y = contentTop(top)

        if (a.kind == ActivityKind.CHARGING) {
            drawChargingCard(c, a, left, right, y, accent, alpha)
            return
        }
        if (a.kind == ActivityKind.MEDIA) {
            drawMediaCard(c, a, cx, left, right, y, alpha, now)
            return
        }
        if (a.kind == ActivityKind.DOWNLOAD) {
            drawDownloadCard(c, a, cx, left, right, y, alpha)
            return
        }

        // ── Header: artwork · title/subtitle · live value
        val art = artSize
        if (a.art == null || a.artStyle == ArtStyle.ICON) {
            drawTile(c, left, y, art, accent, alpha)
            val tNow = SystemClock.uptimeMillis() / 1000f
            when {
                a.kind == ActivityKind.WORKOUT && a.variant.isNotEmpty() ->
                    scenes.workout(c, left + art / 2f, y + art / 2f, art * 0.66f, tNow, a.variant, alpha)
                a.kind == ActivityKind.POWERSHARE ->
                    scenes.powerShare(c, left + art / 2f, y + art / 2f, art * 0.6f, tNow, alpha)
                else -> drawIconOrArt(c, a, left + art / 2f, y + art / 2f, art * 0.52f, accent, alpha, round = false)
            }
        } else {
            drawIconOrArt(c, a, left + art / 2f, y + art / 2f, art, accent, alpha, round = false)
        }
        val trailing = trailingFor(a, now)
        var trailingW = 0f
        if (trailing.isNotBlank()) {
            bigPaint.color = if (urgent || tintedTrailing(a.kind)) accent else Color.WHITE
            bigPaint.alpha = a255
            trailingW = bigPaint.measureText(trailing)
            drawRolling(c, "e:" + a.id, trailing, right, y + art / 2f + textCenter(bigPaint), bigPaint)
        } else if (a.equalizer) {
            drawEqualizer(c, right - dp(24f), y + art / 2f, dp(24f), dp(20f), accent, alpha)
            trailingW = dp(24f)
        }
        val tx = left + art + dp(14f)
        val maxT = right - tx - trailingW - dp(12f)
        titlePaint.color = Color.WHITE
        titlePaint.alpha = a255
        marquee(c, a.title, titlePaint, tx, y + art / 2f - dp(3f), maxT)
        if (a.subtitle.isNotBlank()) {
            subPaint.alpha = (alpha * 0x8C).roundToInt()
            marquee(c, a.subtitle, subPaint, tx, y + art / 2f + dp(17f), maxT)
        }
        y += art

        // ── Metrics: pace · BPM · distance / gate · boarding / down · up
        if (a.metrics.isNotEmpty()) run {
            val alpha = stagger(alpha, 1)
            val a255 = (alpha * 255).roundToInt()
            val sv = c.save()
            c.translate(0f, (1f - alpha) * dp(12f))
            y += dp(16f)
            val cols = a.metrics.take(4)
            val colW = (right - left) / cols.size
            cols.forEachIndexed { i, (value, label) ->
                val mx = left + i * colW
                metricPaint.color = if (i == 0) accent else Color.WHITE
                metricPaint.alpha = a255
                c.drawText(fit(value, metricPaint, colW - dp(8f)), mx, y + dp(20f), metricPaint)
                smallPaint.alpha = (alpha * 0x80).roundToInt()
                c.drawText(fit(label.uppercase(Locale.US), smallPaint, colW - dp(8f)), mx, y + dp(38f), smallPaint)
            }
            y += dp(44f)
            c.restoreToCount(sv)
        }

        // ── Progress / scrub bar
        run {
        val alpha = stagger(alpha, 2)
        val sv = c.save()
        c.translate(0f, (1f - alpha) * dp(12f))
        val seek = a.seek
        val fraction: Float? = when {
            seek != null && seek.durationMs > 0L ->
                if (scrubFraction >= 0f && downSeek?.seek === seek) scrubFraction
                else seek.positionAt(now).toFloat() / seek.durationMs
            else -> ringFraction(a, now)
        }
        if (hasBar(a) && fraction != null && (a.kind == ActivityKind.RIDESHARE || a.kind == ActivityKind.DELIVERY)) {
            y += dp(18f)
            drawRoad(c, left, y, right, fraction.coerceIn(0f, 1f), a.kind == ActivityKind.RIDESHARE, alpha)
        } else if (hasBar(a) && fraction != null) {
            y += dp(16f)
            drawBar(c, left, y, right, dp(4f), fraction.coerceIn(0f, 1f), a.segments, accent, alpha)
            if (seek != null && seek.durationMs > 0L) {
                val pos = (fraction.coerceIn(0f, 1f) * seek.durationMs).toLong()
                smallPaint.alpha = (alpha * 0x80).roundToInt()
                c.drawText(formatTime(pos, false), left, y + dp(19f), smallPaint)
                val rem = "-" + formatTime(seek.durationMs - pos, false)
                c.drawText(rem, right - smallPaint.measureText(rem), y + dp(19f), smallPaint)
                if (interactive) hits += SeekHit(RectF(left, y - dp(14f), right, y + dp(16f)), seek)
                y += dp(22f)
            } else {
                y += dp(6f)
            }
        }
        c.restoreToCount(sv)
        }

        // ── Controls: plain glyphs like iOS; only answer/decline/off are solid circles
        if (a.actions.isNotEmpty()) run {
            val alpha = stagger(alpha, 3)
            val a255 = (alpha * 255).roundToInt()
            val sv = c.save()
            c.translate(0f, (1f - alpha) * dp(14f))
            y += dp(14f)
            val n = a.actions.size
            val rowH = dp(56f)
            val spacing = min((right - left) / n, dp(88f))
            val cy = y + rowH / 2f
            var bx = cx - spacing * (n - 1) / 2f
            for (action in a.actions) {
                val solid = Color.alpha(action.background) >= 0xC0
                iconPaint.color = action.tint
                iconPaint.alpha = a255
                val ps = if (action.key == pressedKey) motion.press.value else 1f
                val bs = c.save()
                c.scale(ps, ps, bx, cy)
                if (solid) {
                    fillPaint.shader = null
                    fillPaint.color = action.background
                    fillPaint.alpha = (Color.alpha(action.background) * alpha).roundToInt()
                    c.drawCircle(bx, cy, dp(26f), fillPaint)
                    GlyphPainter.draw(c, action.glyph, bx, cy, dp(26f), iconPaint)
                } else {
                    val big = action.key == "play" || action.key == "pause"
                    // Frosted glass button behind each control.
                    fillPaint.shader = null
                    fillPaint.color = Color.WHITE
                    fillPaint.alpha = (alpha * (if (action.key == pressedKey) 46 else 26)).roundToInt()
                    c.drawCircle(bx, cy, dp(if (big) 27f else 23f), fillPaint)
                    GlyphPainter.draw(c, action.glyph, bx, cy, dp(if (big) 34f else 24f), iconPaint)
                }
                c.restoreToCount(bs)
                if (interactive) hits += ActionHit(RectF(bx - spacing / 2f, cy - rowH / 2f, bx + spacing / 2f, cy + rowH / 2f), action)
                bx += spacing
            }
            c.restoreToCount(sv)
        }
    }

    /**
     * iOS-style Now Playing: artwork that breathes (and shrinks when paused), a live waveform in
     * the album's colour, a scrubber that thickens under your finger, a play/pause icon that
     * morphs, skip arrows that nudge, and the song details sliding in when the track changes.
     */
    private fun drawMediaCard(c: Canvas, a: LiveActivity, cx: Float, left: Float, right: Float, y0: Float, alpha: Float, now: Long) {
        var y = y0
        val a255 = (alpha * 255).roundToInt()
        val playing = a.equalizer
        val tNow = SystemClock.uptimeMillis()
        // Track change → pop + slide.
        val key = a.id + "|" + a.title + "|" + a.subtitle
        if (mediaTrackKey != null && mediaTrackKey != key) {
            trackChangeAt = tNow
            mediaAnimUntil = tNow + 900L
        }
        mediaTrackKey = key
        val change = ((tNow - trackChangeAt) / 650f).coerceIn(0f, 1f)
        val changeE = 1f - (1f - change) * (1f - change) * (1f - change)
        // Smoothly follow play state.
        val k = 0.16f
        mediaArtScale += ((if (playing) 1f else 0.84f) - mediaArtScale) * k
        mediaPlayMorph += ((if (playing) 1f else 0f) - mediaPlayMorph) * 0.22f
        mediaWave += ((if (playing) 1f else 0.12f) - mediaWave) * 0.1f
        if (abs(mediaArtScale - (if (playing) 1f else 0.84f)) > 0.004f || abs(mediaPlayMorph - (if (playing) 1f else 0f)) > 0.01f) {
            mediaAnimUntil = max(mediaAnimUntil, tNow + 50L)
        }
        val tint = if (a.accent != 0) bright(a.accent) else Color.WHITE
        val art = artSize
        val acx = left + art / 2f
        val acy = y + art / 2f
        // Ambient glow from the artwork while playing.
        if (mediaWave > 0.2f && a.accent != 0) {
            fillPaint.shader = android.graphics.RadialGradient(acx, acy, art * 0.95f,
                (tint and 0x00FFFFFF) or (((0x55 * mediaWave * alpha).roundToInt().coerceIn(0, 255)) shl 24),
                tint and 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawCircle(acx, acy, art * 0.95f, fillPaint)
            fillPaint.shader = null
        }
        val pop = 1f - 0.12f * kotlin.math.sin(changeE * Math.PI.toFloat())
        val breathe = if (playing) 1f + 0.012f * sin(ambientTime * 2.1f) else 1f
        val sc = mediaArtScale * pop * breathe
        val sv0 = c.save()
        c.scale(sc, sc, acx, acy)
        if (a.art == null) {
            fillPaint.shader = null
            fillPaint.color = Color.WHITE
            fillPaint.alpha = (alpha * 26).roundToInt()
            c.drawRoundRect(left, y, left + art, y + art, dp(14f), dp(14f), fillPaint)
            drawIconOrArt(c, a, acx, acy, art * 0.5f, Color.WHITE, alpha, round = false)
        } else {
            drawIconOrArt(c, a, acx, acy, art, Color.WHITE, alpha, round = false)
        }
        c.restoreToCount(sv0)

        // Waveform on the right, in the artwork's colour.
        val waveW = dp(30f)
        drawWave(c, right - waveW, acy, waveW, dp(24f), tint, alpha, mediaWave)
        // Title / artist slide in from the right on a new track.
        val tx = left + art + dp(14f)
        val maxT = right - waveW - dp(12f) - tx
        val slide = (1f - changeE) * dp(26f)
        val ta = alpha * (0.15f + 0.85f * changeE)
        titlePaint.color = Color.WHITE
        titlePaint.alpha = (ta * 255).roundToInt()
        c.drawText(fit(a.title, titlePaint, maxT), tx + slide, acy - dp(3f), titlePaint)
        subPaint.alpha = (ta * 0x8C).roundToInt()
        c.drawText(fit(a.subtitle, subPaint, maxT), tx + slide * 1.4f, acy + dp(17f), subPaint)
        y += art

        // Scrubber.
        run {
            val al = stagger(alpha, 2)
            val sv = c.save()
            c.translate(0f, (1f - al) * dp(12f))
            val seek = a.seek
            if (seek != null && seek.durationMs > 0L) {
                y += dp(16f)
                val scrubbing = scrubFraction >= 0f && downSeek?.seek === seek
                val f = (if (scrubbing) scrubFraction else seek.positionAt(now).toFloat() / seek.durationMs).coerceIn(0f, 1f)
                val h = if (scrubbing) dp(9f) else dp(5f)
                val ext = if (scrubbing) dp(6f) else 0f
                fillPaint.shader = null
                fillPaint.color = Color.WHITE
                fillPaint.alpha = (al * 255 * 0.22f).roundToInt()
                c.drawRoundRect(left - ext, y - h / 2f, right + ext, y + h / 2f, h / 2f, h / 2f, fillPaint)
                fillPaint.alpha = (al * 255).roundToInt()
                val fx = left - ext + (right - left + 2f * ext) * f
                if (fx - (left - ext) > h) {
                    // Glowing progress: soft light under the fill and a bright head.
                    glowBar(c, left - ext, y - h / 2f, fx, h, h / 2f, Color.WHITE, al * 1.4f)
                    fillPaint.alpha = (al * 255).roundToInt()
                    c.drawRoundRect(left - ext, y - h / 2f, fx, y + h / 2f, h / 2f, h / 2f, fillPaint)
                    glowPaint.style = Paint.Style.FILL
                    glowPaint.color = Color.WHITE
                    glowPaint.alpha = (al * 230).roundToInt()
                    c.drawCircle(fx - h / 2f, y, h * (if (scrubbing) 1.1f else 1.5f), glowPaint)
                    fillPaint.alpha = (al * 255).roundToInt()
                    c.drawCircle(fx - h / 2f, y, h * 0.62f, fillPaint)
                }
                val pos = (f * seek.durationMs).toLong()
                smallPaint.color = Color.WHITE
                smallPaint.alpha = (al * (if (scrubbing) 0xE0 else 0x80)).roundToInt()
                c.drawText(formatTime(pos, false), left, y + dp(19f), smallPaint)
                val rem = "-" + formatTime(seek.durationMs - pos, false)
                c.drawText(rem, right - smallPaint.measureText(rem), y + dp(19f), smallPaint)
                if (alpha > 0.6f) hits += SeekHit(RectF(left, y - dp(14f), right, y + dp(16f)), seek)
                // Stylus hovering over the bar: a ghost marker and a floating time label.
                if (hoverSeekF >= 0f && hoverSeek === seek && !scrubbing) {
                    val hx = left + (right - left) * hoverSeekF
                    fillPaint.color = Color.WHITE
                    fillPaint.alpha = (al * 255).roundToInt()
                    c.drawCircle(hx, y, dp(4.5f), fillPaint)
                    val label = formatTime((hoverSeekF * seek.durationMs).toLong(), false)
                    smallPaint.alpha = 255
                    val tw = smallPaint.measureText(label) + dp(16f)
                    val lx = (hx - tw / 2f).coerceIn(left - dp(4f), right - tw + dp(4f))
                    val ly = y - dp(34f)
                    fillPaint.color = 0xF2303033.toInt()
                    fillPaint.alpha = (al * 242).roundToInt()
                    c.drawRoundRect(lx, ly, lx + tw, ly + dp(22f), dp(11f), dp(11f), fillPaint)
                    smallPaint.color = Color.WHITE
                    smallPaint.alpha = (al * 255).roundToInt()
                    c.drawText(label, lx + dp(8f), ly + dp(11f) + textCenter(smallPaint), smallPaint)
                }
                y += dp(22f)
            }
            c.restoreToCount(sv)
        }

        // Transport: prev · play/pause (morphing) · next · output.
        if (a.actions.isNotEmpty()) {
            val al = stagger(alpha, 3)
            val sv = c.save()
            c.translate(0f, (1f - al) * dp(14f))
            y += dp(14f)
            val n = a.actions.size
            val rowH = dp(56f)
            val spacing = min((right - left) / n, dp(88f))
            val cy = y + rowH / 2f
            var bx = cx - spacing * (n - 1) / 2f
            for (action in a.actions) {
                iconPaint.color = Color.WHITE
                val ps = if (action.key == pressedKey) motion.press.value else 1f
                val bs = c.save()
                c.scale(ps, ps, bx, cy)
                val since = skipAt[action.key]?.let { (tNow - it) / 1000f } ?: 9f
                when (action.key) {
                    "play", "pause" -> {
                        val m = mediaPlayMorph
                        val size = dp(40f)
                        iconPaint.alpha = (al * 255 * (1f - m)).roundToInt()
                        val s1 = c.save(); c.rotate(-90f * m, bx, cy); c.scale(1f - 0.5f * m, 1f - 0.5f * m, bx, cy)
                        GlyphPainter.draw(c, Glyph.PLAY, bx, cy, size, iconPaint); c.restoreToCount(s1)
                        iconPaint.alpha = (al * 255 * m).roundToInt()
                        val s2 = c.save(); c.rotate(90f * (1f - m), bx, cy); c.scale(0.5f + 0.5f * m, 0.5f + 0.5f * m, bx, cy)
                        GlyphPainter.draw(c, Glyph.PAUSE, bx, cy, size, iconPaint); c.restoreToCount(s2)
                    }
                    "next", "prev" -> {
                        // Skip: the arrows push forward and a ghost trails them.
                        val dir = if (action.key == "next") 1f else -1f
                        val u = (since / 0.45f).coerceIn(0f, 1f)
                        val push = kotlin.math.sin(u * Math.PI.toFloat()) * dp(9f) * dir
                        if (u < 1f) {
                            iconPaint.alpha = (al * 255 * 0.35f * (1f - u)).roundToInt()
                            GlyphPainter.draw(c, action.glyph, bx + push * 2.2f, cy, dp(30f), iconPaint)
                        }
                        iconPaint.alpha = (al * 255).roundToInt()
                        GlyphPainter.draw(c, action.glyph, bx + push, cy, dp(30f), iconPaint)
                    }
                    else -> {
                        iconPaint.alpha = (al * 255 * 0.85f).roundToInt()
                        GlyphPainter.draw(c, action.glyph, bx, cy, dp(24f), iconPaint)
                    }
                }
                c.restoreToCount(bs)
                if (alpha > 0.6f) hits += ActionHit(RectF(bx - spacing / 2f, cy - rowH / 2f, bx + spacing / 2f, cy + rowH / 2f), action)
                bx += spacing
            }
            c.restoreToCount(sv)
        }
    }

    private var drawnBeatFrame = -1L
    private var frameCounter = 0L

    /** Bass in the middle, treble on the outside, like a speaker. */
    private val BAR_TO_BAND = intArrayOf(3, 1, 0, 2, 4)

    /** Album colours can be very dark: lift them so they glow on the black island. */
    private fun bright(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = hsv[1].coerceAtMost(0.75f)
        hsv[2] = hsv[2].coerceAtLeast(0.88f)
        return Color.HSVToColor(hsv)
    }

    /** Live waveform: rounded bars that follow a few blended sines; flattens smoothly on pause. */
    private fun drawWave(c: Canvas, x: Float, cy: Float, w: Float, maxH: Float, color: Int, alpha: Float, level: Float) {
        val bars = 5
        val barW = w / (bars + (bars - 1) * 0.75f)
        val gap = barW * 0.75f
        fillPaint.shader = null
        fillPaint.color = color
        fillPaint.alpha = (alpha * 255).roundToInt()
        val t = ambientTime
        val beat = !previewMode && BeatMeter.fresh       // real audio, else the animated fallback
        if (beat && drawnBeatFrame != frameCounter) {
            drawnBeatFrame = frameCounter
            BeatMeter.frame()
        }
        for (i in 0 until bars) {
            val env = if (beat) 1f else 0.55f + 0.45f * sin((i / (bars - 1f)) * Math.PI.toFloat())
            val v = if (beat) BeatMeter.levels[BAR_TO_BAND[i]]
            else 0.5f + 0.5f * (0.55f * sin(t * (5.1f + i * 1.3f) + i * 1.9f) + 0.45f * sin(t * (2.3f + i * 0.7f) + i))
            val amp = (0.18f + 0.82f * v * env * level).coerceIn(0.15f, 1f)
            val bh = max(barW, maxH * amp)
            val bx = x + i * (barW + gap)
            c.drawRoundRect(bx, cy - bh / 2f, bx + barW, cy + bh / 2f, barW / 2f, barW / 2f, fillPaint)
        }
    }

    /** Draw [block] through a GPU blur of [radius] px (skipped when sharp or on software canvases). */
    private inline fun withBlur(canvas: Canvas, node: RenderNode, radius: Float, block: (Canvas) -> Unit) {
        if (radius < 0.6f || !canvas.isHardwareAccelerated) {
            block(canvas)
            return
        }
        node.setPosition(0, 0, width, height)
        val rc = node.beginRecording()
        try {
            block(rc)
        } finally {
            node.endRecording()
        }
        node.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL))
        canvas.drawRenderNode(node)
    }

    private fun checkTimerFinished(now: Long) {
        for (a in state.stack) {
            val end = a.countdownEndElapsed ?: continue
            val remaining = end - now
            val before = lastRemaining.put(a.id, remaining)
            if (before != null && before > 0L && remaining <= 0L) {
                shakeStart = SystemClock.uptimeMillis()
                if (!previewMode) {
                    haptics.thud()
                    postDelayed({ haptics.thud() }, 160L)
                }
                scheduleFrame()
            }
        }
    }

    /** Staggered entrance: row [i] starts a little after the row above it. */
    private fun stagger(alpha: Float, i: Int): Float = ((alpha - 0.13f * i) / (1f - 0.13f * i)).coerceIn(0f, 1f)


    /** Download card: icon · name · big %, a thick smooth bar, then size and time left in full. */
    private fun drawDownloadCard(c: Canvas, a: LiveActivity, cx: Float, left: Float, right: Float, y0: Float, alpha: Float) {
        var y = y0
        val a255 = (alpha * 255).roundToInt()
        val art = artSize
        drawIconOrArt(c, a, left + art / 2f, y + art / 2f, art, Color.WHITE, alpha, round = false)
        val done = a.variant == "done"
        val pct = if (done) "" else a.compactTrailing
        var pctW = 0f
        if (pct.isNotBlank()) {
            bigPaint.color = Color.WHITE
            bigPaint.alpha = a255
            pctW = bigPaint.measureText("100%")
            drawRolling(c, "e:" + a.id, pct, right, y + art / 2f + textCenter(bigPaint), bigPaint)
        } else if (done) {
            val t = doneAt[a.id]?.let { (SystemClock.uptimeMillis() - it) / 1000f } ?: 1f
            scenes.doneTick(c, right - dp(16f), y + art / 2f, dp(30f), t, alpha, Color.WHITE)
            pctW = dp(32f)
        }
        val tx = left + art + dp(14f)
        val maxT = right - tx - pctW - dp(12f)
        titlePaint.color = Color.WHITE
        titlePaint.alpha = a255
        marquee(c, a.title, titlePaint, tx, y + art / 2f - dp(3f), maxT)
        subPaint.alpha = (alpha * 0x8C).roundToInt()
        val verb = a.subtitle.substringBefore(" · ")
        c.drawText(fit(verb, subPaint, maxT), tx, y + art / 2f + dp(17f), subPaint)
        y += art
        // Thick bar.
        y += dp(18f)
        val target = a.progress
        val shown = target?.let { tg ->
            val prev = shownProgress["e" + a.id] ?: tg
            (prev + (tg - prev) * 0.14f).also { shownProgress["e" + a.id] = it }
        }
        val h = dp(6f)
        fillPaint.shader = null
        fillPaint.color = Color.WHITE
        fillPaint.alpha = (alpha * 255 * 0.16f).roundToInt()
        c.drawRoundRect(left, y - h / 2f, right, y + h / 2f, h / 2f, h / 2f, fillPaint)
        val t = SystemClock.uptimeMillis() / 1000f
        if (shown == null) {
            val ph = (t % 1.5f) / 1.5f
            val segW = (right - left) * 0.25f
            val x0 = left - segW + (right - left + segW) * ph
            val sv = c.save()
            c.clipRect(left, y - h, right, y + h)
            fillPaint.color = Color.WHITE
            fillPaint.alpha = a255
            c.drawRoundRect(x0, y - h / 2f, x0 + segW, y + h / 2f, h / 2f, h / 2f, fillPaint)
            c.restoreToCount(sv)
        } else {
            val fr = left + (right - left) * shown.coerceIn(0f, 1f)
            fillPaint.color = if (done) Color.WHITE else Color.WHITE
            fillPaint.alpha = a255
            if (fr - left > h) {
                val keepA = fillPaint.alpha
                glowBar(c, left, y - h / 2f, fr, h, h / 2f, fillPaint.color, alpha * 1.4f)
                fillPaint.alpha = keepA
                c.drawRoundRect(left, y - h / 2f, fr, y + h / 2f, h / 2f, h / 2f, fillPaint)
                glowPaint.style = Paint.Style.FILL
                glowPaint.color = fillPaint.color
                glowPaint.alpha = (alpha * 220).roundToInt()
                c.drawCircle(fr - h / 2f, y, h * 1.2f, glowPaint)
            }
            if (!done && fr - left > dp(20f)) {
                // Sheen gliding through the filled part.
                val ph = (t % 1.8f) / 1.8f
                val bx = left + (fr - left) * ph
                fillPaint.shader = LinearGradient(bx - dp(18f), 0f, bx + dp(18f), 0f,
                    intArrayOf(0x00FFFFFF, 0x99FFFFFF.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP)
                val sv = c.save()
                c.clipRect(left, y - h / 2f, fr, y + h / 2f)
                c.drawRect(bx - dp(18f), y - h / 2f, bx + dp(18f), y + h / 2f, fillPaint)
                c.restoreToCount(sv)
                fillPaint.shader = null
            }
        }
        // Size and time left, never cut: each gets its own side.
        val detail = a.subtitle.substringAfter(" · ", "")
        val size = SIZE_RE.findAll(detail).map { it.value }.toList()
        val sizeText = when {
            size.size >= 2 -> size[0] + " of " + size[1]
            size.size == 1 -> size[0]
            else -> ""
        }
        val eta = ETA_RE.find(detail)?.value.orEmpty()
        smallPaint.color = Color.WHITE
        smallPaint.alpha = (alpha * 0x99).roundToInt()
        val ly = y + dp(21f)
        if (sizeText.isNotBlank() || eta.isNotBlank()) {
            if (sizeText.isNotBlank()) c.drawText(sizeText, left, ly, smallPaint)
            if (eta.isNotBlank()) c.drawText(eta, right - smallPaint.measureText(eta), ly, smallPaint)
        } else if (detail.isNotBlank()) {
            c.drawText(fit(detail, smallPaint, right - left), left, ly, smallPaint)
        }
        y += dp(22f)
        // Buttons from the app (Pause / Cancel) as soft capsules.
        if (a.actions.isNotEmpty()) {
            y += dp(14f)
            val n = a.actions.size
            val gap = dp(10f)
            val bw = ((right - left) - gap * (n - 1)) / n
            val bh = dp(44f)
            var bx = left
            for (action in a.actions) {
                val ps = if (action.key == pressedKey) motion.press.value else 1f
                val sv = c.save()
                c.scale(ps, ps, bx + bw / 2f, y + bh / 2f)
                fillPaint.shader = null
                fillPaint.color = Color.WHITE
                fillPaint.alpha = (alpha * 34).roundToInt()
                c.drawRoundRect(bx, y, bx + bw, y + bh, bh / 2f, bh / 2f, fillPaint)
                compactPaint.color = Color.WHITE
                compactPaint.alpha = a255
                val label = fit(action.label, compactPaint, bw - dp(16f))
                c.drawText(label, bx + bw / 2f - compactPaint.measureText(label) / 2f, y + bh / 2f + textCenter(compactPaint), compactPaint)
                c.restoreToCount(sv)
                if (alpha > 0.6f) hits += ActionHit(RectF(bx, y, bx + bw, y + bh), action)
                bx += bw + gap
            }
        }
    }

    private val SIZE_RE = Regex("""\d+(?:[.,]\d+)?\s?(?:KB|MB|GB|kB|B)\b""")
    private val ETA_RE = Regex("""\d+\s?(?:sec|s|min|m|h|hr|hours?|minutes?|seconds?)\b[^,·]*?(?:left|remaining|oor)""", RegexOption.IGNORE_CASE)

    
    



    private val startByKey = HashMap<String, Long>()

    /** Seconds since this activity (by id + announceKey) first appeared. */
    private fun startOf(a: LiveActivity): Float {
        val k = a.id + "|" + a.announceKey
        val at = startByKey.getOrPut(k) { SystemClock.uptimeMillis() }
        if (startByKey.size > 20) startByKey.clear()
        return (SystemClock.uptimeMillis() - at) / 1000f
    }

    /** Payment: card slides in with contactless waves, then a green tick takes over. */
    private fun drawPaymentIcon(c: Canvas, x: Float, y: Float, size: Float, t: Float, alpha: Float) {
        val slide = (t / 0.5f).coerceIn(0f, 1f)
        val e = 1f - (1f - slide) * (1f - slide) * (1f - slide)
        val cardOut = ((t - 1.1f) / 0.3f).coerceIn(0f, 1f)
        iconPaint.color = Color.WHITE
        iconPaint.alpha = (alpha * 255 * (1f - cardOut)).roundToInt()
        GlyphPainter.draw(c, Glyph.CARD, x - (1f - e) * size * 1.4f, y, size, iconPaint)
        // Contactless waves while "tapping".
        if (t in 0.4f..1.2f) {
            strokePaint.shader = null
            strokePaint.color = Color.WHITE
            strokePaint.strokeWidth = dp(1.4f)
            for (i in 0 until 3) {
                val ph = (((t - 0.4f) * 1.6f - i * 0.25f) % 1f + 1f) % 1f
                strokePaint.alpha = (alpha * 255 * (1f - ph) * (1f - cardOut)).roundToInt()
                val rr = size * (0.3f + 0.4f * ph)
                c.drawArc(x + size * 0.1f - rr, y - rr, x + size * 0.1f + rr, y + rr, -35f, 70f, false, strokePaint)
            }
        }
        if (cardOut > 0f) scenes.doneTick(c, x, y, size * 0.95f, t - 1.1f, alpha, Color.WHITE)
    }

    
    /** Super Fast Charging card: liquid-fill battery with a living meniscus. */
    private fun drawChargingCard(c: Canvas, a: LiveActivity, left: Float, right: Float, y: Float, accent: Int, alpha: Float) {
        if (a.variant == "wireless") {
            drawWirelessCharging(c, a, left, right, y, accent, alpha)
            return
        }
        val a255 = (alpha * 255).roundToInt()
        val bodyL = left + dp(4f)
        val bodyT = y + dp(19f)
        val bodyR = bodyL + dp(64f)
        val bodyB = bodyT + dp(30f)

        val level = (a.batteryLevel ?: 0f).coerceIn(0f, 1f)
        val prot = "Protected" in a.subtitle
        scenes.battery(c, bodyL, bodyT, bodyR - bodyL, bodyB - bodyT, level, alpha, ambientTime, charging = !prot,
            scheme = if (level <= 0.2f) IslandScenes.SCHEME_RED else IslandScenes.SCHEME_GREEN)
        if (prot) scenes.drawShield(c, bodyR + dp(10f), bodyT + dp(2f), dp(16f), ambientTime, alpha)

        chargingText(c, a, level, bodyR + dp(18f), right, y, alpha)
    }

    /**
     * Big % on top, then "Fast charging · Full in 38 min" on one line underneath, using the
     * whole width beside the graphic. Too long? It glides sideways instead of being cut.
     */
    private fun chargingText(c: Canvas, a: LiveActivity, level: Float, colL: Float, right: Float, y: Float, alpha: Float) {
        val a255 = (alpha * 255).roundToInt()
        val pct = "${(level * 100).roundToInt()}%"
        hugePaint.color = Color.WHITE
        hugePaint.alpha = a255
        c.drawText(pct, colL, y + dp(36f), hugePaint)
        val line = listOf(a.title, a.subtitle).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        if (line.isNotBlank()) {
            subPaint.alpha = (alpha * 0x99).roundToInt()
            marquee(c, line, subPaint, colL, y + dp(57f), right - colL)
        }
    }

    /** Wireless: a ring gauge with Qi-style ripples pulsing outward from the coil. */
    private fun drawWirelessCharging(c: Canvas, a: LiveActivity, left: Float, right: Float, y: Float, accent: Int, alpha: Float) {
        val a255 = (alpha * 255).roundToInt()
        val level = (a.batteryLevel ?: 0f).coerceIn(0f, 1f)
        val r = dp(24f)
        val gx = left + r + dp(8f)
        val gy = y + dp(33f)
        strokePaint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 3) {
            val ph = (ambientTime * 0.4f + i / 3f) % 1f
            strokePaint.color = Color.WHITE
            strokePaint.alpha = ((1f - ph) * 0.3f * alpha * 255).roundToInt()
            strokePaint.strokeWidth = dp(1.1f)
            c.drawCircle(gx, gy, r + dp(4f) + ph * dp(18f), strokePaint)
        }
        strokePaint.strokeWidth = dp(4f)
        strokePaint.color = Color.WHITE
        strokePaint.alpha = (alpha * 30).roundToInt()
        c.drawCircle(gx, gy, r, strokePaint)
        strokePaint.color = if (level <= 0.2f) 0xFFFF6961.toInt() else Color.WHITE
        strokePaint.alpha = a255
        c.drawArc(gx - r, gy - r, gx + r, gy + r, -90f, 360f * level, false, strokePaint)
        iconPaint.color = Color.WHITE
        iconPaint.alpha = a255
        val pulse = 1f + 0.08f * sin(ambientTime * 4f)
        GlyphPainter.draw(c, Glyph.BOLT, gx, gy, dp(20f) * pulse, iconPaint)

        chargingText(c, a, level, gx + r + dp(20f), right, y, alpha)
    }

    /** Stacked Liquid Glass Deck: every live activity, tap a row to make it the main pill. */
    private fun drawDeck(c: Canvas, cx: Float, top: Float, w: Float, compactH: Float, alpha: Float, now: Long) {
        if (alpha <= 0f) return
        val left = cx - w / 2f + dp(12f)
        val right = cx + w / 2f - dp(12f)
        val a255 = (alpha * 255).roundToInt()
        var y = contentTop(top)
        for (a in state.stack) {
            val rowB = y + dp(52f)
            fillPaint.shader = null
            fillPaint.color = Color.WHITE
            fillPaint.alpha = (alpha * 16).roundToInt()
            c.drawRoundRect(left, y, right, rowB, dp(18f), dp(18f), fillPaint)
            val accent = accentOf(a, a.id in state.urgentIds)
            drawIconOrArt(c, a, left + dp(28f), y + dp(26f), if (a.art != null) dp(36f) else dp(22f), accent, alpha, round = true)

            val trailing = trailingFor(a, now)
            var tw = 0f
            if (trailing.isNotBlank()) {
                compactPaint.color = if (tintedTrailing(a.kind) || a.id in state.urgentIds) accent else Color.WHITE
                compactPaint.alpha = a255
                tw = compactPaint.measureText(trailing)
                c.drawText(trailing, right - dp(14f) - tw, y + dp(26f) + textCenter(compactPaint), compactPaint)
            }
            val tx = left + dp(56f)
            val maxT = right - dp(14f) - tw - dp(8f) - tx
            titlePaint.alpha = a255
            c.drawText(fit(a.title, titlePaint, maxT), tx, y + dp(23f), titlePaint)
            if (a.subtitle.isNotBlank()) {
                subPaint.alpha = (alpha * 0x99).roundToInt()
                c.drawText(fit(a.subtitle, subPaint, maxT), tx, y + dp(41f), subPaint)
            }
            if (alpha > 0.6f) hits += RowHit(RectF(left, y, right, rowB), a.id)
            y += dp(58f)
        }
    }

    private fun drawIconOrArt(c: Canvas, a: LiveActivity, cx: Float, cy: Float, size: Float, tint: Int, alpha: Float, round: Boolean) {
        val art: Bitmap? = a.art?.takeIf { !it.isRecycled }
        val a255 = (alpha * 255).roundToInt()
        if (art != null) {
            dst.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
            bitmapPaint.alpha = a255
            if (a.artStyle == ArtStyle.ICON) {
                bitmapPaint.colorFilter = whiteTint
                c.drawBitmap(art, null, dst, bitmapPaint)
                bitmapPaint.colorFilter = null
            } else {
                val rad = if (round) size / 2f else size * 0.24f
                clipPath.reset()
                clipPath.addRoundRect(dst, rad, rad, Path.Direction.CW)
                val save = c.save()
                c.clipPath(clipPath)
                c.drawBitmap(art, null, dst, bitmapPaint)
                c.restoreToCount(save)
            }
            // Fine light rim on artwork, like a lens edge.
            if (a.artStyle != ArtStyle.ICON) {
                tileRim.shader = null
                tileRim.strokeWidth = dp(0.8f)
                tileRim.color = Color.WHITE
                tileRim.alpha = (alpha * 38).roundToInt()
                val rad = if (round) size / 2f else size * 0.24f
                c.drawRoundRect(dst, rad, rad, tileRim)
            }
        } else {
            // Glyphs glow softly in their own colour beneath, for depth.
            iconGlow.color = tint
            iconGlow.alpha = (alpha * (if (tint == Color.WHITE) 110 else 210)).roundToInt()
            GlyphPainter.draw(c, a.glyph, cx, cy, size, iconGlow)
            premiumGlyph(c, a.glyph, cx, cy, size, tint, alpha)
        }
    }

    /**
     * Pulse's icon finish: the glyph is lit from above (bright, almost white at the top, its own
     * colour below), sits on a soft glow, and gets a fine dark edge so it stays crisp on the glass.
     */
    private fun premiumGlyph(c: Canvas, g: Glyph, cx: Float, cy: Float, size: Float, tint: Int, alpha: Float) {
        val white = tint == Color.WHITE
        val top = if (white) Color.WHITE else blendC(tint, Color.WHITE, 0.55f)
        val bottom = if (white) 0xFFB9C0CE.toInt() else blendC(tint, Color.BLACK, 0.08f)
        iconPaint.shader = android.graphics.LinearGradient(0f, cy - size / 2f, 0f, cy + size / 2f, top, bottom, android.graphics.Shader.TileMode.CLAMP)
        iconPaint.color = Color.WHITE
        iconPaint.alpha = (alpha * 255).roundToInt()
        GlyphPainter.draw(c, g, cx, cy, size, iconPaint)
        iconPaint.shader = null
    }

    private fun blendC(a: Int, b: Int, t: Float): Int {
        val u = 1f - t
        return Color.rgb((Color.red(a) * u + Color.red(b) * t).roundToInt(), (Color.green(a) * u + Color.green(b) * t).roundToInt(), (Color.blue(a) * u + Color.blue(b) * t).roundToInt())
    }

    /**
     * iOS-style numeric transition: each digit that changes rolls up and out while the new one
     * rolls in from below. Text is drawn right-aligned at [right].
     */
    private fun drawRolling(c: Canvas, key: String, text: String, right: Float, baseline: Float, paint: Paint) {
        val now = SystemClock.uptimeMillis()
        val r = rolls.getOrPut(key) { Roll(text, text, 0L) }
        if (r.cur != text) {
            r.prev = r.cur
            r.cur = text
            r.at = now
            rollActiveUntil = max(rollActiveUntil, now + 320L)
        }
        val x0 = right - paint.measureText(text)
        val p = ((now - r.at) / 300f).coerceIn(0f, 1f)
        if (p >= 1f || r.prev.length != text.length) {
            c.drawText(text, x0, baseline, paint)
            return
        }
        val e = 1f - (1f - p) * (1f - p) * (1f - p)
        val baseAlpha = paint.alpha
        val h = paint.textSize * 0.85f
        for (i in text.indices) {
            val cx = x0 + paint.measureText(text, 0, i)
            val ch = text[i].toString()
            val old = r.prev[i].toString()
            if (old == ch) {
                c.drawText(ch, cx, baseline, paint)
                continue
            }
            val cw = paint.measureText(ch)
            val save = c.save()
            c.clipRect(cx - dp(1f), baseline + paint.ascent() - dp(1f), cx + cw + dp(1f), baseline + paint.descent() + dp(1f))
            paint.alpha = (baseAlpha * (1f - e)).roundToInt()
            c.drawText(old, cx, baseline - e * h, paint)
            paint.alpha = (baseAlpha * e).roundToInt()
            c.drawText(ch, cx, baseline + (1f - e) * h, paint)
            paint.alpha = baseAlpha
            c.restoreToCount(save)
        }
    }

    private fun drawPadlock(c: Canvas, cx: Float, cy: Float, size: Float, open: Float, alpha: Float) {
        val a255 = (alpha * 255).roundToInt()
        val bw = size * 0.66f
        val bh = size * 0.5f
        val bodyTop = cy - bh * 0.1f
        fillPaint.shader = null
        fillPaint.color = Color.WHITE
        fillPaint.alpha = a255
        c.drawRoundRect(cx - bw / 2f, bodyTop, cx + bw / 2f, bodyTop + bh, size * 0.12f, size * 0.12f, fillPaint)
        val r = bw * 0.3f
        val leg = size * 0.12f
        padlockPath.reset()
        padlockPath.moveTo(cx - r, bodyTop + dp(1f))
        padlockPath.lineTo(cx - r, bodyTop - leg)
        padlockPath.arcTo(cx - r, bodyTop - leg - r, cx + r, bodyTop - leg + r, 180f, 180f, false)
        padlockPath.lineTo(cx + r, bodyTop + dp(1f))
        strokePaint.color = Color.WHITE
        strokePaint.alpha = a255
        strokePaint.strokeWidth = size * 0.11f
        strokePaint.strokeCap = Paint.Cap.ROUND
        val save = c.save()
        // Open: the shackle pops up and swings out around its right leg.
        c.translate(0f, -size * 0.14f * open)
        c.rotate(-32f * open, cx + r, bodyTop)
        c.drawPath(padlockPath, strokePaint)
        c.restoreToCount(save)
    }

    private fun drawEqualizer(c: Canvas, x: Float, cy: Float, w: Float, maxH: Float, color: Int, alpha: Float) {
        val bars = 4
        val barW = w / (bars + (bars - 1) * 0.6f)
        val gap = barW * 0.6f
        fillPaint.shader = null
        fillPaint.color = color
        fillPaint.alpha = (alpha * 255).roundToInt()
        val t = ambientTime
        for (i in 0 until bars) {
            val amp = 0.3f + 0.7f * abs(sin(t * (4.3f + i * 1.9f) + i * 1.7f)) * (0.65f + 0.35f * sin(t * 1.7f + i * 2.1f))
            val bh = maxH * amp.coerceIn(0.2f, 1f)
            val bx = x + i * (barW + gap)
            c.drawRoundRect(bx, cy - bh / 2f, bx + barW, cy + bh / 2f, barW / 2f, barW / 2f, fillPaint)
        }
    }

    private fun drawRing(c: Canvas, cx: Float, cy: Float, radius: Float, fraction: Float, color: Int, alpha: Float) {
        strokePaint.strokeWidth = dp(2.5f)
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.color = Color.WHITE
        strokePaint.alpha = (alpha * 50).roundToInt()
        c.drawCircle(cx, cy, radius, strokePaint)
        val sweep = 360f * fraction.coerceIn(0f, 1f)
        val col = progressColor(color)
        glowPaint.style = Paint.Style.STROKE
        glowPaint.strokeCap = Paint.Cap.ROUND
        glowPaint.strokeWidth = dp(3.5f)
        glowPaint.color = col
        glowPaint.alpha = (alpha * 130).roundToInt()
        c.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, -90f, sweep, false, glowPaint)
        strokePaint.color = col
        strokePaint.alpha = (alpha * 255).roundToInt()
        c.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, -90f, sweep, false, strokePaint)
        if (sweep > 4f) {
            // Bright head on the ring's leading end.
            val ang = Math.toRadians((sweep - 90f).toDouble())
            val hx = cx + radius * cos(ang).toFloat()
            val hy = cy + radius * sin(ang).toFloat()
            glowPaint.style = Paint.Style.FILL
            glowPaint.color = col
            glowPaint.alpha = (alpha * 220).roundToInt()
            c.drawCircle(hx, hy, dp(2.6f), glowPaint)
        }
    }

    /** Progress is always light: white glass with a soft glow. Only red (low battery, recording) stays. */
    private fun progressColor(color: Int): Int {
        val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
        if (r > 200 && g < 110 && b < 110) return color
        return if (Season.current() == Season.Theme.NEWYEAR) 0xFFFFD60A.toInt() else Color.WHITE
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = android.graphics.BlurMaskFilter(6f * context.resources.displayMetrics.density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }

    private fun glowBar(c: Canvas, l: Float, t: Float, r: Float, h: Float, rad: Float, col: Int, alpha: Float) {
        glowPaint.style = Paint.Style.FILL
        glowPaint.color = col
        glowPaint.alpha = (alpha * 120).roundToInt()
        c.drawRoundRect(l, t, r, t + h, rad, rad, glowPaint)
    }

    private fun drawBar(c: Canvas, l: Float, t: Float, r: Float, h: Float, f: Float, segments: Int, color: Int, alpha: Float) {
        val rad = h / 2f
        fillPaint.shader = null
        if (segments > 1) {
            val gap = dp(4f)
            val segW = (r - l - gap * (segments - 1)) / segments
            for (i in 0 until segments) {
                val sl = l + i * (segW + gap)
                fillPaint.color = Color.WHITE
                fillPaint.alpha = (alpha * 45).roundToInt()
                c.drawRoundRect(sl, t, sl + segW, t + h, rad, rad, fillPaint)
                val segFill = (f * segments - i).coerceIn(0f, 1f)
                if (segFill > 0f) {
                    glowBar(c, sl, t, sl + max(segW * segFill, h), h, rad, progressColor(color), alpha)
                    fillPaint.color = progressColor(color)
                    fillPaint.alpha = (alpha * 255).roundToInt()
                    c.drawRoundRect(sl, t, sl + max(segW * segFill, h), t + h, rad, rad, fillPaint)
                }
            }
        } else {
            fillPaint.color = Color.WHITE
            fillPaint.alpha = (alpha * 45).roundToInt()
            c.drawRoundRect(l, t, r, t + h, rad, rad, fillPaint)
            val end = l + max((r - l) * f, h)
            glowBar(c, l, t, end, h, rad, progressColor(color), alpha)
            fillPaint.color = progressColor(color)
            fillPaint.alpha = (alpha * 255).roundToInt()
            c.drawRoundRect(l, t, end, t + h, rad, rad, fillPaint)
            // A soft sheen travels along the filled part, and the leading edge glows.
            if (end - l > h * 3f) {
                val sv = c.save()
                c.clipRect(l, t - h, end, t + h * 2f)
                val span = (end - l)
                val px = l + ((SystemClock.uptimeMillis() % 2400L) / 2400f) * (span + h * 12f) - h * 6f
                glintPaint.shader = android.graphics.LinearGradient(px - h * 6f, 0f, px + h * 6f, 0f,
                    intArrayOf(0x00000000, 0x30000000, 0x00000000), null, android.graphics.Shader.TileMode.CLAMP)
                glintPaint.alpha = (alpha * 255).roundToInt()
                c.drawRoundRect(l, t, end, t + h, rad, rad, glintPaint)
                c.restoreToCount(sv)
            }
            glowPaint.style = Paint.Style.FILL
            glowPaint.color = progressColor(color)
            glowPaint.alpha = (alpha * 200).roundToInt()
            c.drawCircle(end - rad, t + h / 2f, h * 1.3f, glowPaint)
            if (Season.current() == Season.Theme.CHRISTMAS && end - l > h * 2f) {
                // Candy cane: red stripes sliding along the filled part.
                val sv = c.save()
                c.clipRect(l, t, end, t + h)
                fillPaint.color = 0xFFE5383B.toInt()
                fillPaint.alpha = (alpha * 255).roundToInt()
                val step = h * 2.4f
                val shift = (SystemClock.uptimeMillis() / 1000f * h * 3f) % step
                var x = l - step + shift
                while (x < end) {
                    seasonPath.reset()
                    seasonPath.moveTo(x, t + h); seasonPath.lineTo(x + h, t); seasonPath.lineTo(x + h * 2f, t); seasonPath.lineTo(x + h, t + h); seasonPath.close()
                    c.drawPath(seasonPath, fillPaint)
                    x += step
                }
                c.restoreToCount(sv)
            }
        }
    }

    // ── Helpers ────────────────────────────────────────────────────────
    /** iPhone system colours (dark mode), softened a touch so they glow calmly instead of shouting. */
    private fun soft(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * 0.78f).coerceAtMost(0.72f)
        hsv[2] = hsv[2].coerceIn(0.82f, 0.96f)
        return Color.HSVToColor(hsv)
    }
    private val GREEN = soft(0xFF30D158.toInt()); private val RED = soft(0xFFFF453A.toInt())
    private val ORANGE = soft(0xFFFF9F0A.toInt()); private val YELLOW = soft(0xFFFFD60A.toInt())
    private val BLUE = soft(0xFF0A84FF.toInt()); private val TEAL = soft(0xFF40C8E0.toInt())
    private val INDIGO = soft(0xFF5E5CE6.toInt()); private val PINK = soft(0xFFFF375F.toInt())
    private val MINT = soft(0xFF66D4CF.toInt()); private val LIME = soft(0xFF9DE85B.toInt())
    private val WARM = 0xFFFFF1D6.toInt()

    private fun accentOf(a: LiveActivity, urgent: Boolean): Int {
        val low = (a.batteryLevel ?: 1f) <= 0.2f
        if (urgent) return ORANGE
        // A colour picked for this activity in Studio wins (low battery still turns red).
        config.styles["c.${a.kind.name}"]?.let { hex ->
            if (!(low && (a.kind == ActivityKind.CHARGING || a.batteryLevel != null)))
                runCatching { return Color.parseColor(hex) }
        }
        if (a.kind == ActivityKind.RECORDING) return RED
        if (!config.colorful) return when {
            (a.kind == ActivityKind.CHARGING || a.batteryLevel != null) && low -> RED
            else -> Color.WHITE
        }
        return when (a.kind) {
            ActivityKind.CHARGING -> if (low) RED else GREEN
            ActivityKind.INCOMING_CALL, ActivityKind.ACTIVE_CALL, ActivityKind.POWERSHARE -> GREEN
            ActivityKind.ALARM -> ORANGE
            ActivityKind.TIMER -> if (a.variant == "loadshedding") YELLOW else ORANGE
            ActivityKind.NAVIGATION, ActivityKind.DOWNLOAD, ActivityKind.PAYMENT -> BLUE
            ActivityKind.CAST -> if (a.variant == "translate") TEAL else BLUE
            ActivityKind.RIDESHARE -> TEAL
            ActivityKind.FLIGHT -> INDIGO
            ActivityKind.DELIVERY -> YELLOW
            ActivityKind.WORKOUT -> LIME
            ActivityKind.APPLIANCE -> MINT
            ActivityKind.FLASHLIGHT -> WARM
            ActivityKind.MEDIA -> if (a.accent != 0) bright(a.accent) else PINK
            ActivityKind.SYSTEM_EVENT -> when {
                a.batteryLevel != null -> if (low) RED else GREEN
                a.variant == "shot" -> Color.WHITE
                a.accent != 0 && a.accent != Color.WHITE -> soft(a.accent)
                else -> Color.WHITE
            }
            ActivityKind.SPORTS -> if (a.accent != 0) soft(a.accent) else Color.WHITE
            else -> Color.WHITE   // lock, notifications: clean white like iOS
        }
    }

    private fun tintedTrailing(kind: ActivityKind) = kind == ActivityKind.TIMER || kind == ActivityKind.CHARGING ||
        kind == ActivityKind.NAVIGATION || kind == ActivityKind.RIDESHARE || kind == ActivityKind.DELIVERY ||
        kind == ActivityKind.ACTIVE_CALL || kind == ActivityKind.WORKOUT ||
        kind == ActivityKind.FLIGHT || kind == ActivityKind.RECORDING

    private fun ringFraction(a: LiveActivity, now: Long): Float? {
        val end = a.countdownEndElapsed
        val total = a.countdownTotalMs
        if (end != null && total != null && total > 0L) return ((end - now).toFloat() / total).coerceIn(0f, 1f)
        return a.progress
    }

    /** Shorter version of a compact value for tight pills: "1h 23m" → "1:23", "23 min" → "23m". */
    private fun shortTrailing(a: LiveActivity, now: Long, full: String): String {
        val end = a.countdownEndElapsed
        if (end != null && a.kind == ActivityKind.APPLIANCE) {
            val mins = ((end - now).coerceAtLeast(0L) + 1_500L) / 60_000L   // round down like the apps
            return if (mins >= 60) "${mins / 60}:${String.format(Locale.US, "%02d", mins % 60)}" else "${mins}m"
        }
        // Hours-long clocks ("4:12:33") drop their seconds when space is tight: "4h12m".
        Regex("""^(\d{1,2}):(\d{2}):\d{2}$""").find(full)?.let { return "${it.groupValues[1]}h${it.groupValues[2]}m" }
        return full.replace(" min", "m").replace("Almost done", "Soon")
    }

    private fun trailingFor(a: LiveActivity, now: Long): String {
        val end = a.countdownEndElapsed
        if (end != null && a.kind == ActivityKind.APPLIANCE) return minutesLeft(end - now)
        if (end != null) return formatTime((end - now).coerceAtLeast(0L), roundUp = true)
        val start = a.chronometerStartWall
        if (start != null) return formatTime(System.currentTimeMillis() - start, roundUp = false)
        return a.compactTrailing
    }

    /** Appliances run for an hour or more: "1h 23m", "23 min", never ticking seconds. */
    private fun minutesLeft(ms: Long): String {
        // Round down, like SmartThings and the washer apps: "39 min" until it really is 38.
        val mins = (ms.coerceAtLeast(0L) + 1_500L) / 60_000L
        return when {
            mins >= 60 -> "${mins / 60}h ${mins % 60}m"
            mins >= 1 -> "$mins min"
            else -> "Almost done"
        }
    }

    private fun formatTime(ms: Long, roundUp: Boolean): String {
        val clamped = ms.coerceAtLeast(0L)
        val total = if (roundUp) (clamped + 999L) / 1000L else clamped / 1000L
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
    }

    /**
     * Too long? First shrink the text (down to 72 %), only then cut it with "…". The paint size
     * is restored after [draw].
     */
    private inline fun shrinkFit(text: String, paint: TextPaint, maxW: Float, draw: (String) -> Unit) {
        val old = paint.textSize
        val w = paint.measureText(text)
        // Short values (times, %): shrink as far as needed, never cut to "…" or nothing.
        // Clock-style values ("12:34", "1:23") may shrink further than words before anything is cut.
        // Times and amounts ("12:34", "27 min", "1h 23m", "64%") count as clock-like.
        val clockLike = text.length <= 8 && text.any { it.isDigit() } && text.count { it.isLetter() } <= 3
        if (maxW > 0f && w > maxW) paint.textSize = max(old * maxW / w, old * if (clockLike) 0.66f else 0.85f)
        draw(fit(text, paint, maxW))
        paint.textSize = old
    }

    /**
     * iOS-style overflow: shrink a little (to 84 %), then instead of an "…" the last few letters
     * fade out softly at the edge, so long titles glide out of view instead of being chopped.
     * For left-aligned text drawn at [x].
     */
    private inline fun fadeFit(text: String, paint: TextPaint, x: Float, maxW: Float, draw: (String) -> Unit) {
        if (maxW <= 0f) return
        val old = paint.textSize
        var w = paint.measureText(text)
        if (w > maxW) {
            paint.textSize = max(old * maxW / w, old * 0.84f)
            w = paint.measureText(text)
        }
        if (w <= maxW + 0.5f) {
            draw(text)
        } else {
            val fade = min(dp(22f), maxW * 0.3f)
            val solid = paint.color or 0xFF000000.toInt()
            val a = paint.alpha
            paint.shader = LinearGradient(x + maxW - fade, 0f, x + maxW, 0f, solid, solid and 0x00FFFFFF, Shader.TileMode.CLAMP)
            paint.alpha = a
            // Never let the hidden tail run on for ever: cut it just past the fade.
            draw(fit(text, paint, maxW + fade).removeSuffix("…"))
            paint.shader = null
        }
        paint.textSize = old
    }

    private val marqueeStart = HashMap<String, Long>()
    private var marqueeLiveUntil = 0L

    /**
     * Long text, iOS style: shrink a touch (to 88 %); if it still doesn't fit, it waits a moment
     * and then glides sideways so the whole text is seen, looping with soft faded edges.
     */
    private fun marquee(c: Canvas, text: String, paint: TextPaint, x: Float, y: Float, maxW: Float) {
        if (maxW <= 0f || text.isEmpty()) return
        val old = paint.textSize
        var w = paint.measureText(text)
        if (w > maxW) {
            paint.textSize = max(old * maxW / w, old * 0.88f)
            w = paint.measureText(text)
        }
        if (w <= maxW + 0.5f) {
            c.drawText(text, x, y, paint)
            paint.textSize = old
            return
        }
        val now = SystemClock.uptimeMillis()
        val key = text
        val start = marqueeStart.getOrPut(key) { if (marqueeStart.size > 24) marqueeStart.clear(); now }
        val gap = dp(36f)
        val loop = w + gap
        val speed = dp(32f)                               // px per second: calm, readable
        val pause = 1_800L
        val scrollMs = (loop / speed * 1000f).toLong()
        val t = (now - start) % (pause + scrollMs)
        val offset = if (t < pause) 0f else (t - pause) / 1000f * speed
        marqueeLiveUntil = now + 250L
        val fade = min(dp(18f), maxW * 0.2f)
        val solid = paint.color or 0xFF000000.toInt()
        val clear = solid and 0x00FFFFFF
        val leftFade = if (offset > 0f) fade / maxW else 0f
        val a = paint.alpha
        paint.shader = LinearGradient(
            x, 0f, x + maxW, 0f,
            intArrayOf(if (leftFade > 0f) clear else solid, solid, solid, clear),
            floatArrayOf(0f, max(leftFade, 0.001f), 1f - fade / maxW, 1f),
            Shader.TileMode.CLAMP,
        )
        paint.alpha = a
        c.save()
        c.clipRect(x, y - paint.textSize * 1.4f, x + maxW, y + paint.textSize * 0.6f)
        c.drawText(text, x - offset, y, paint)
        if (offset > 0f) c.drawText(text, x - offset + loop, y, paint)
        c.restore()
        paint.shader = null
        paint.textSize = old
    }

    private fun fit(text: String, paint: TextPaint, maxW: Float): String =
        if (maxW <= 0f) "" else TextUtils.ellipsize(text, paint, maxW, TextUtils.TruncateAt.END).toString()

    private fun textCenter(p: Paint) = -(p.ascent() + p.descent()) / 2f

    private fun lerpColor(from: Int, to: Int, t: Float): Int {
        fun ch(a: Int, b: Int): Int {
            val v = a + ((b - a) * t).roundToInt()
            return if (abs(b - v) <= 2) b else v
        }
        return Color.argb(
            ch(Color.alpha(from), Color.alpha(to)),
            ch(Color.red(from), Color.red(to)),
            ch(Color.green(from), Color.green(to)),
            ch(Color.blue(from), Color.blue(to)),
        )
    }

    private fun openStudio() {
        runCatching {
            context.startActivity(
                android.content.Intent(context, com.day.auraglass.studio.MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun openSource() {
        val focus = state.expanded ?: state.primary ?: return
        if (!previewMode) PendingIntents.send(context, focus.contentIntent)
    }

    // ── Touch ──────────────────────────────────────────────────────────
    override fun onTouchEvent(event: MotionEvent): Boolean = gestures.onTouchEvent(event)

    /** Entry point for the invisible touch window (events already in this view's coordinates). */
    fun handleTouch(event: MotionEvent): Boolean = gestures.onTouchEvent(event)

    fun handleHover(event: MotionEvent): Boolean = onHoverEvent(event)

    private fun isInsideMain(x: Float, y: Float): Boolean {
        tmpRect.set(mainRect)
        tmpRect.inset(-dp(6f), -dp(6f))
        return tmpRect.contains(x, y)
    }

    private fun isInsideBubble(x: Float, y: Float): Boolean =
        bubbleDrawnR > dp(4f) && hypot(x - bubbleCx, y - bubbleCy) <= bubbleDrawnR + dp(8f)

    private fun isInsideBubble2(x: Float, y: Float): Boolean =
        bubble2DrawnR > dp(4f) && hypot(x - bubble2Cx, y - bubbleCy) <= bubble2DrawnR + dp(8f)

    override fun onDown(x: Float, y: Float): Boolean {
        markChanged()
        if (docked || (state.mode == Mode.DORMANT && !config.alwaysOn)) return false
        val inMain = isInsideMain(x, y)
        val inBubble = isInsideBubble(x, y)
        val inBubble2 = isInsideBubble2(x, y)
        if (!inMain && !inBubble && !inBubble2) return false
        downOnBubble = inBubble && !inMain
        downOnBubble2 = inBubble2 && !inMain
        dragging = true
        downSeek = hits.firstOrNull { it is SeekHit && it.rect.contains(x, y) } as? SeekHit
        scrubFraction = -1f
        stretchCrossed = false
        return true
    }

    /** A touch landed somewhere else on the screen: an open island folds back, like iOS. */
    fun onOutsideTouch() {
        if (!config.tapOutsideCloses || previewMode) return
        if (state.mode == Mode.EXPANDED || state.mode == Mode.DECK) {
            peeking = false
            orchestrator.collapse()
        }
    }

    override fun onTap(x: Float, y: Float) {
        dragging = false
        scheduleFrame()               // settle pass shrinks the window back around the island
        if (state.mode == Mode.DORMANT) {
            if (state.tucked > 0) {                      // tap the camera to bring them back
                haptics.click()
                orchestrator.untuckAll()
            }
            return                                       // empty island: touching it does nothing
        }
        if (state.tucked > 0 && x < centerX() - motion.width.value / 2f - dp(2f)) {
            haptics.click()
            orchestrator.untuckAll()                     // tapped the tucked dot
            return
        }
        val hit = hits.firstOrNull { it.rect.contains(x, y) }
        if (hit != null) {
            when (hit) {
                is ActionHit -> {
                    haptics.click()
                    pressedKey = hit.action.key
                    skipAt[hit.action.key] = SystemClock.uptimeMillis()
                    mediaAnimUntil = SystemClock.uptimeMillis() + 700L
                    motion.press.snapTo(0.78f)      // squish…
                    motion.press.target = 1f        // …and spring back
                    scheduleFrame()
                    hit.action.perform()
                }
                is SeekHit -> {
                    val f = ((x - hit.rect.left) / hit.rect.width()).coerceIn(0f, 1f)
                    hit.seek.seekTo((f * hit.seek.durationMs).toLong())
                    haptics.tick()
                }
                is RowHit -> {
                    haptics.click()
                    orchestrator.promote(hit.id)
                }
            }
            return
        }
        when {
            downOnBubble -> {
                haptics.click()
                state.secondary?.let { orchestrator.expand(it.id) }
            }
            downOnBubble2 -> {
                haptics.click()
                state.queue.firstOrNull()?.let { orchestrator.expand(it.id) }
            }
            state.mode == Mode.COMPACT || state.mode == Mode.SPLIT -> {
                haptics.click()
                orchestrator.expand()
            }
            else -> {
                haptics.tick()
                openSource()
                orchestrator.collapse()
            }
        }
    }

    override fun onLongPress(x: Float, y: Float) {
        dragging = false
        scheduleFrame()
        if (state.mode == Mode.DORMANT) return
        haptics.thud()
        // Hold an activity → open its app (like iPhone). The bubble opens the bubble's app.
        val target = when {
            downOnBubble -> state.secondary
            downOnBubble2 -> state.queue.firstOrNull()
            else -> state.expanded ?: state.primary
        }
        val intent = target?.contentIntent
        val pkg = target?.sourcePackage
        if (intent == null && pkg != null && !previewMode) {
            openApp(pkg)                               // no tap action (e.g. Spotify): just open the app
            orchestrator.collapse()
        } else if (intent != null && !previewMode) {
            val ok = PendingIntents.send(context, intent)
            if (!ok && pkg != null) openApp(pkg)
            orchestrator.collapse()
        } else if (target != null) {
            orchestrator.expand(target.id)       // nothing to open (demo): show it instead
        }
    }

    private fun openApp(pkg: String) {
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
        runCatching { context.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    override fun onVerticalDrag(dy: Float) {
        val maxS = dp(30f)
        val s = if (dy >= 0f) {
            maxS * (1f - 1f / (dy / (maxS * 1.6f) + 1f))           // rubber band: resists more the further you pull
        } else {
            -maxS * 0.5f * (1f - 1f / (-dy / (maxS * 1.6f) + 1f))
        }
        motion.stretch.drag(s)
        // Peek: pull a pill down a little and it opens while you hold; let go and it snaps shut.
        if (!peeking && dy > dp(16f) && (state.mode == Mode.COMPACT || state.mode == Mode.SPLIT) &&
            state.primary?.kind != ActivityKind.LOCK
        ) {
            peeking = true
            peekDrag = true
            haptics.tick()
            orchestrator.expand(
                when {
                    downOnBubble -> state.secondary?.id
                    downOnBubble2 -> state.queue.firstOrNull()?.id
                    else -> null
                },
            )
        }
        val crossed = dy > dp(44f)
        if (crossed != stretchCrossed) {
            stretchCrossed = crossed
            if (crossed) haptics.tick()
        }
        scheduleFrame()
    }

    override fun onVerticalRelease(dy: Float, vy: Float) {
        dragging = false
        if (state.mode == Mode.DORMANT && state.tucked > 0) {
            // Pull the tucked activities back out.
            motion.stretch.target = 0f
            if (dy > dp(12f) || vy > dp(500f)) {
                haptics.click()
                orchestrator.untuckAll()
            }
            scheduleFrame()
            return
        }
        if (state.mode == Mode.DORMANT) {
            // Idle island: pull down for notifications, pull further for quick settings.
            motion.stretch.target = 0f
            motion.stretch.addVelocity(vy * 0.12f)
            if (dy > dp(110f)) host?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            else if (dy > dp(20f) || vy > dp(700f)) host?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            scheduleFrame()
            return
        }
        motion.stretch.target = 0f
        motion.stretch.addVelocity(vy * 0.12f)
        if (peekDrag) {
            // Pulled past the click (or flung): keep it open. Otherwise the peek ends.
            peekDrag = false
            peeking = false
            if (!(dy > dp(44f) || vy > dp(1100f))) orchestrator.collapse()
            scheduleFrame()
            return
        }
        val open = dy > dp(44f) || vy > dp(1100f)
        val close = dy < -dp(22f) || vy < -dp(900f)
        when {
            open && (state.mode == Mode.COMPACT || state.mode == Mode.SPLIT) ->
                orchestrator.expand(
                    when {
                        downOnBubble -> state.secondary?.id
                        downOnBubble2 -> state.queue.firstOrNull()?.id
                        else -> null
                    },
                )
            open && state.mode == Mode.EXPANDED && state.stack.size >= 3 -> {
                haptics.click()
                orchestrator.toggleDeck()
            }
            open && (state.mode == Mode.EXPANDED || state.mode == Mode.DECK) -> {
                orchestrator.collapse()
                host?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            }
            close && (state.mode == Mode.EXPANDED || state.mode == Mode.DECK) -> {
                haptics.tick()
                orchestrator.collapse()
            }
            // Swipe up on a pill: tuck it into the camera (it keeps running; a dot shows it's there).
            close && (state.mode == Mode.COMPACT || state.mode == Mode.SPLIT) -> {
                val target = when {
                    downOnBubble -> state.secondary
                    downOnBubble2 -> state.queue.firstOrNull()
                    else -> state.primary
                }
                if (target != null && target.kind != ActivityKind.LOCK) {
                    haptics.click()
                    orchestrator.tuck(target.id)
                }
            }
        }
        scheduleFrame()
    }

    override fun onHorizontalDrag(dx: Float, x0: Float, y0: Float) {
        val seek = downSeek
        if (seek == null) {
            // Rubber band: follows the finger, harder the further you pull.
            val lim = dp(14f)
            swipeTarget = lim * kotlin.math.tanh(dx / (lim * 2.2f))
            scheduleFrame()
            return
        }
        scrubFraction = ((x0 + dx - seek.rect.left) / seek.rect.width()).coerceIn(0f, 1f)
        scheduleFrame()
    }

    override fun onHorizontalRelease(dx: Float, vx: Float, x0: Float, y0: Float) {
        dragging = false
        swipeTarget = 0f
        scheduleFrame()
        val seek = downSeek
        if (seek != null) {
            val f = scrubFraction
            if (f >= 0f) {
                seek.seek.seekTo((f * seek.seek.durationMs).toLong())
                haptics.tick()
            }
            scrubFraction = -1f
            downSeek = null
            invalidate()
            return
        }
        if (downOnBubble && dx > dp(20f)) {             // left bubble swiped in toward the pill
            haptics.click()
            liquidDroplet(-1f)
            orchestrator.swapWithBubble()
            return
        }
        if (downOnBubble2 && dx < -dp(20f)) {           // right bubble swiped in
            haptics.click()
            state.queue.firstOrNull()?.let { orchestrator.promote(it.id) }
            return
        }
        if (abs(dx) > dp(36f) || abs(vx) > dp(700f)) {
            haptics.tick()
            liquidDroplet(if (dx < 0f) -1f else 1f)
            orchestrator.cycle(if (dx < 0f) 1 else -1)
        }
    }

    override fun onGestureCancel() {
        dragging = false
        if (peekDrag) {
            peekDrag = false
            peeking = false
            orchestrator.collapse()
        }
        motion.stretch.target = 0f
        swipeTarget = 0f
        scrubFraction = -1f
        downSeek = null
        scheduleFrame()
    }

    // ── S Pen Air View ─────────────────────────────────────────────────
    override fun onHoverEvent(event: MotionEvent): Boolean {
        // Any stylus (S Pen, Moto Stylus, active pens…) — hover is a standard Android signal.
        if (event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS) return super.onHoverEvent(event)
        val x = event.x
        val y = event.y
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            endHover()
            return true
        }
        // 1 · Over the song bar: a time label follows the pen; tap to jump there.
        val seekHit = hits.firstOrNull { it is SeekHit && it.rect.contains(x, y) } as? SeekHit
        if (seekHit != null) {
            val f = ((x - seekHit.rect.left) / seekHit.rect.width()).coerceIn(0f, 1f)
            if (hoverSeekF < 0f) haptics.tick()
            hoverSeekF = f
            hoverSeek = seekHit.seek
            removeCallbacks(peekRunnable)
            scheduleFrame()
            return true
        } else if (hoverSeekF >= 0f) {
            hoverSeekF = -1f
            hoverSeek = null
            scheduleFrame()
        }
        val inMain = isInsideMain(x, y)
        val inB1 = !inMain && isInsideBubble(x, y)
        val inB2 = !inMain && !inB1 && isInsideBubble2(x, y)
        val onBubble = inB1 || inB2
        // 2 · Over a bubble: after a beat it slides into the main pill for a look.
        if (previewingBubble) {
            if (!onBubble && !inMain) endHover()
            else if (!onBubble) {
                previewingBubble = false
                orchestrator.endPreview()
            }
            return true
        }
        if (onBubble && state.mode == Mode.SPLIT) {
            val id = if (inB1) state.secondary?.id else state.queue.firstOrNull()?.id
            if (id != null && id != hoverBubbleId) {
                hoverBubbleId = id
                removeCallbacks(peekRunnable)
                removeCallbacks(bubblePreview)
                postDelayed(bubblePreview, 320L)
            }
        } else if (hoverBubbleId != null) {
            hoverBubbleId = null
            removeCallbacks(bubblePreview)
        }
        val inside = inMain || onBubble
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                if (inside && motion.lift.target < 1f) {
                    motion.lift.target = 1f                        // magnetic glass lift
                    haptics.tick()
                    if (inMain) postDelayed(peekRunnable, 450L)    // hold over the pill to quick-peek
                    scheduleFrame()
                } else if (!inside && motion.lift.target > 0f) {
                    endHover()
                }
            }
        }
        return true
    }

    private var hoverSeekF = -1f
    private var hoverSeek: SeekInfo? = null
    private var hoverBubbleId: String? = null
    private var previewingBubble = false
    private val bubblePreview = Runnable {
        val id = hoverBubbleId ?: return@Runnable
        haptics.tick()
        previewingBubble = true
        orchestrator.beginPreview(id)
    }

    private fun endHover() {
        motion.lift.target = 0f
        removeCallbacks(peekRunnable)
        removeCallbacks(bubblePreview)
        hoverBubbleId = null
        hoverSeekF = -1f
        hoverSeek = null
        if (previewingBubble) {
            previewingBubble = false
            orchestrator.endPreview()
        }
        if (peeking) {
            peeking = false
            orchestrator.collapse()
        }
        scheduleFrame()
    }
}
