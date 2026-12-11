package com.day.auraglass.studio

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.day.auraglass.core.orchestrator.ActivityOrchestrator

/**
 * Auto-plays the island in the Studio mirror: split, merge, expand, swap, auto-promotion,
 * charging, the deck and a call — on a loop, so the motion is always on show.
 * Pauses whenever you touch the mirror or pick a scenario yourself.
 */
class Showcase(
    context: Context,
    private val orch: ActivityOrchestrator,
    private val onCaption: (String) -> Unit,
) {
    private class Step(val caption: String?, val holdMs: Long, val action: () -> Unit)

    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var index = 0
    var running = false
        private set

    private fun clear() {
        orch.removeWhere { it.id.startsWith(DemoScenarios.PREFIX) }
        orch.collapse()
    }

    private val steps = listOf(
        Step("Music lives around your camera", 2_600L) {
            clear()
            orch.upsert(DemoScenarios.media(app, orch))
        },
        Step("A second activity peels off as a Droid Bubble", 2_800L) {
            orch.upsert(DemoScenarios.ride())
        },
        Step("Tap to expand — springs, never slides", 3_000L) {
            orch.expand()
        },
        Step(null, 1_500L) { orch.collapse() },
        Step("Swipe the bubble in and they swap places", 2_800L) { orch.swapWithBubble() },
        Step("A timer under 10 s jumps the queue by itself", 4_600L) {
            clear()
            orch.upsert(DemoScenarios.ride())
            orch.upsert(DemoScenarios.media(app, orch))
            orch.upsert(DemoScenarios.timer(orch, 12_500L))
        },
        Step("Wired: power flows into a liquid battery", 3_800L) {
            clear()
            orch.upsert(DemoScenarios.charging())
        },
        Step("Wireless: ripples pulse out from the coil", 3_800L) {
            clear()
            orch.upsert(DemoScenarios.chargingWireless())
        },
        Step("Your washer's time left, to the second", 3_000L) {
            clear()
            orch.upsert(DemoScenarios.washer())
            orch.expand()
        },
        Step("Live workout: heart rate, pace, distance", 3_600L) {
            clear()
            orch.upsert(DemoScenarios.workout())
            orch.expand()
        },
        Step("Three or more activities stack into a deck", 3_400L) {
            clear()
            orch.upsert(DemoScenarios.media(app, orch))
            orch.upsert(DemoScenarios.flight())
            orch.upsert(DemoScenarios.sports())
            orch.upsert(DemoScenarios.workout())
            orch.toggleDeck()
        },
        Step(null, 1_400L) { orch.collapse() },
        Step("Unlock: the padlock springs open", 900L) {
            clear()
            orch.upsert(lockState(false))
        },
        Step(null, 1_600L) { orch.upsert(lockState(true)) },
        Step(null, 900L) { orch.remove("lock") },
        Step("Flip to silent and the island tells you", 2_200L) {
            orch.upsert(
                com.day.auraglass.core.orchestrator.LiveActivity(
                    id = "${DemoScenarios.PREFIX}ringer", kind = com.day.auraglass.core.orchestrator.ActivityKind.SYSTEM_EVENT,
                    glyph = com.day.auraglass.core.graphics.Glyph.BELL_OFF, title = "Silent", compactTrailing = "Silent",
                    accent = 0xFFFF453A.toInt(), accent2 = 0xFFFF453A.toInt(),
                ),
            )
        },
        Step("Calls take over instantly", 3_600L) {
            clear()
            orch.upsert(DemoScenarios.media(app, orch))
            orch.upsert(DemoScenarios.call(orch, incoming = true))
        },
    )

    private fun lockState(unlocked: Boolean) = com.day.auraglass.core.orchestrator.LiveActivity(
        id = "lock",
        kind = com.day.auraglass.core.orchestrator.ActivityKind.LOCK,
        glyph = com.day.auraglass.core.graphics.Glyph.DOT,
        title = if (unlocked) "Unlocked" else "Locked",
        accent = 0xFFFFFFFF.toInt(),
    )

    private val next = object : Runnable {
        override fun run() {
            if (!running) return
            val step = steps[index % steps.size]
            index++
            step.action()
            step.caption?.let(onCaption)
            handler.postDelayed(this, step.holdMs)
        }
    }

    private val resume = Runnable { start() }

    fun start() {
        handler.removeCallbacks(resume)
        if (running) return
        running = true
        handler.post(next)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(next)
        handler.removeCallbacks(resume)
    }

    /** User took over: stop, and pick the loop back up after a quiet moment. */
    fun pauseFor(ms: Long) {
        stop()
        handler.postDelayed(resume, ms)
    }
}
