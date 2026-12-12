package com.day.auraglass.core.physics

/** Every animated property of the island, each on its own tuned spring. */
class IslandMotion {
    val width = Spring()
    val height = Spring()
    val radius = Spring()
    val bubbleOffset = Spring()          // distance of the Droid Bubble centre from the camera centre
    val bubbleRadius = Spring()
    val bubble2Offset = Spring()         // left-hand bubble (trio), negative x
    val bubble2Radius = Spring()
    val swap = Spring(initial = 1f, restDistance = 0.002f, restVelocity = 0.02f)   // content cross-slide
    val press = Spring(initial = 1f, restDistance = 0.002f, restVelocity = 0.02f)  // button bounce
    val stretch = Spring()               // elastic pull from a drag
    val morph = Spring(restDistance = 0.002f, restVelocity = 0.02f)   // 0 compact → 1 expanded content
    val deck = Spring(restDistance = 0.002f, restVelocity = 0.02f)    // stacked deck reveal
    val lift = Spring(restDistance = 0.002f, restVelocity = 0.02f)    // S Pen hover lift
    val dock = Spring(initial = 1f, restDistance = 0.002f, restVelocity = 0.02f) // full-screen fade

    private var baseStiffness = 320f
    private val all = listOf(width, height, radius, bubbleOffset, bubbleRadius, bubble2Offset, bubble2Radius, stretch, morph, deck, lift, dock, swap, press)

    private var openDamping = 0.8f

    /**
     * iOS feel: growing open has a soft spring-out; folding closed settles without a wobble
     * (a touch quicker, critically damped).
     */
    fun direction(opening: Boolean) {
        if (opening) {
            // Open: it widens first, then drops down, with a soft spring-out.
            width.stiffness = baseStiffness * 1.12f
            height.stiffness = baseStiffness * 0.86f
            radius.stiffness = baseStiffness * 0.86f
            for (s in listOf(width, height, radius)) s.dampingRatio = openDamping
        } else {
            // Close: it folds up first, then slims in, a little quicker, no wobble.
            height.stiffness = baseStiffness * 1.3f
            radius.stiffness = baseStiffness * 1.3f
            width.stiffness = baseStiffness * 1.0f
            for (s in listOf(width, height, radius)) s.dampingRatio = 1f
        }
    }


    /** bounciness 0 = calm, critically damped; 1 = lively, visibly under-damped. */
    fun tune(bounciness: Float, speed: Float = 1f) {
        val b = bounciness.coerceIn(0f, 1f)
        val k = (speed.coerceIn(0.5f, 2f)).let { it * it }   // stiffness scales with speed²
        val shape = 0.97f - 0.38f * b          // a touch more damping: iOS-smooth, still alive
        openDamping = shape
        for (s in listOf(width, height, radius)) {
            s.stiffness = 320f
            s.dampingRatio = shape
        }
        bubbleOffset.stiffness = 260f
        bubbleOffset.dampingRatio = (shape - 0.12f).coerceAtLeast(0.38f)   // mercury snap-off overshoots a touch more
        bubbleRadius.stiffness = 520f
        bubbleRadius.dampingRatio = shape
        bubble2Offset.stiffness = 260f
        bubble2Offset.dampingRatio = (shape - 0.12f).coerceAtLeast(0.38f)
        bubble2Radius.stiffness = 520f
        bubble2Radius.dampingRatio = shape
        swap.stiffness = 260f
        swap.dampingRatio = 0.86f
        press.stiffness = 700f
        press.dampingRatio = 0.35f
        stretch.stiffness = 700f
        stretch.dampingRatio = 0.45f + 0.35f * (1f - b)
        morph.stiffness = 240f
        morph.dampingRatio = 1f          // content fades never overshoot
        deck.stiffness = 300f
        deck.dampingRatio = 0.92f
        lift.stiffness = 520f
        lift.dampingRatio = 0.7f
        dock.stiffness = 220f
        dock.dampingRatio = 1f
        scale(k)
    }

    fun step(dt: Float) {
        for (s in all) s.step(dt)
    }

    private fun scale(k: Float) {
        for (s in all) s.stiffness *= k
        baseStiffness = 320f * k
    }

    val atRest: Boolean get() = all.all { it.isAtRest }

    /** Jump every spring straight to its target (used while the screen is off). */
    fun snapAll() {
        for (s in all) s.snapTo(s.target)
    }

    fun settle() {
        for (s in all) s.settleIfResting()
    }
}
