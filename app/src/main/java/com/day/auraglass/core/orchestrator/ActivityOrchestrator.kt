package com.day.auraglass.core.orchestrator

import android.os.SystemClock
import com.day.auraglass.core.EventStream
import com.day.auraglass.core.ValueStream
import kotlin.math.max
import kotlin.math.min

/**
 * State machine for the island.
 *
 *  0 activities → DORMANT   (window removed, zero draw)
 *  1 activity   → COMPACT   (single pill hugging the lens, left/right wings)
 *  2 activities → SPLIT     (main pill + detached Droid Bubble, metaball bridge)
 *  3+           → SPLIT + live queue (up to MAX_STACK); DECK shows them all stacked
 *  any          → EXPANDED  (one activity as a full card)
 *
 * Ordering = effective rank (user ranking, lifted to URGENT_RANK when urgent), newest first on ties.
 * A user-chosen lead (swipe / swap) holds until something more urgent arrives: auto-promotion.
 */
class ActivityOrchestrator {

    enum class Mode { DORMANT, COMPACT, SPLIT, EXPANDED, DECK }

    data class State(
        val mode: Mode = Mode.DORMANT,
        val primary: LiveActivity? = null,
        val secondary: LiveActivity? = null,
        val queue: List<LiveActivity> = emptyList(),
        val expanded: LiveActivity? = null,
        val urgentIds: Set<String> = emptySet(),
        /** Activities tucked into the camera (still alive, just out of sight). */
        val tucked: Int = 0,
    ) {
        val stack: List<LiveActivity> get() = listOfNotNull(primary, secondary) + queue
    }

    sealed interface Event {
        data class Arrived(val activity: LiveActivity) : Event
        data class Promoted(val activity: LiveActivity) : Event
        data class Expanded(val activity: LiveActivity) : Event
        data object Collapsed : Event
    }

    var rankOf: (ActivityKind) -> Int = { it.defaultRank }
    var isKindEnabled: (ActivityKind) -> Boolean = { true }
    var clock: () -> Long = { SystemClock.elapsedRealtime() }
    var autoExpand: (ActivityKind) -> Boolean = { false }

    private val items = LinkedHashMap<String, LiveActivity>()
    private var leadId: String? = null
    private var expandedId: String? = null
    private var transientCollapseAt = 0L
    private var deckOpen = false
    private var lastUrgent: Set<String> = emptySet()

    private val _state = ValueStream(State())
    val state: ValueStream<State> get() = _state

    private val _events = EventStream<Event>()
    val events: EventStream<Event> get() = _events

    @Synchronized
    fun upsert(activity: LiveActivity) {
        val prev = items[activity.id]
        val merged = if (prev != null) activity.copy(since = prev.since) else activity
        items[merged.id] = merged
        val enabled = isKindEnabled(merged.kind)
        val now = clock()

        if (prev == null && enabled) {
            // Something new and more important started: a pill you picked by hand earlier
            // (e.g. charging) no longer holds the main spot over it.
            leadId?.let { id -> items[id] }?.let { lead ->
                if (effectiveRank(merged, now) > effectiveRank(lead, now)) leadId = null
            }
            _events.emit(Event.Arrived(merged))
            if (merged.kind == ActivityKind.INCOMING_CALL) {
                expandedId = merged.id
                deckOpen = false
                transientCollapseAt = 0L
            }
        }
        // Incoming → answered: show the live call briefly, then tuck it into the pill.
        if (prev?.kind == ActivityKind.INCOMING_CALL && merged.kind != ActivityKind.INCOMING_CALL && expandedId == merged.id) {
            transientCollapseAt = now + 2_500L
        }
        val key = merged.announceKey
        if (enabled && (autoExpand(merged.kind) || merged.forceAnnounce) && merged.kind != ActivityKind.SYSTEM_EVENT && key != null && key != prev?.announceKey && expandedId == null && !deckOpen) {
            expandedId = merged.id
            transientCollapseAt = now + ANNOUNCE_MS
        }
        recompute()
    }

    @Synchronized
    fun remove(id: String) {
        if (items.remove(id) == null) return
        forget(id)
        recompute()
    }

    @Synchronized
    fun removeWhere(predicate: (LiveActivity) -> Boolean) {
        val ids = items.values.filter(predicate).map { it.id }
        if (ids.isEmpty()) return
        for (id in ids) {
            items.remove(id)
            forget(id)
        }
        recompute()
    }

    @Synchronized
    fun get(id: String): LiveActivity? = items[id]

    @Synchronized
    fun refresh() = recompute()

    @Synchronized
    fun expand(id: String? = null) {
        val target = id ?: _state.value.primary?.id ?: return
        val a = items[target] ?: return
        expandedId = target
        deckOpen = false
        transientCollapseAt = 0L
        recompute()
        _events.emit(Event.Expanded(a))
    }

    @Synchronized
    fun collapse() {
        if (expandedId == null && !deckOpen) return
        dropEphemeral()
        expandedId = null
        deckOpen = false
        transientCollapseAt = 0L
        recompute()
        _events.emit(Event.Collapsed)
    }

    @Synchronized
    fun toggleDeck() {
        if (!deckOpen && _state.value.stack.size < 3) return
        deckOpen = !deckOpen
        if (deckOpen) expandedId = null
        recompute()
    }

    private var savedLead: String? = null
    private var previewing = false

    /** S Pen hover over a bubble: show it in the main pill for a moment, without changing order. */
    @Synchronized
    fun beginPreview(id: String) {
        if (!items.containsKey(id)) return
        if (!previewing) {
            savedLead = leadId
            previewing = true
        }
        leadId = id
        recompute()
    }

    /** Pen moved away: everything goes back exactly where it was. */
    @Synchronized
    fun endPreview() {
        if (!previewing) return
        previewing = false
        leadId = savedLead?.takeIf { items.containsKey(it) }
        recompute()
    }

    /** Make [id] the main pill (deck row tap). */
    @Synchronized
    fun promote(id: String) {
        if (!items.containsKey(id)) return
        leadId = id
        deckOpen = false
        expandedId = null
        recompute()
    }

    /** Swipe the bubble inward: it trades places with the main pill. */
    @Synchronized
    fun swapWithBubble() {
        val s = _state.value.secondary ?: return
        leadId = s.id
        recompute()
    }

    /** Horizontal swipe on the island: walk the ranked stack. Keeps the card open if it was. */
    @Synchronized
    fun cycle(direction: Int) {
        val now = clock()
        val ranked = ranked(now)
        if (ranked.size < 2) return
        val current = _state.value.primary?.id
        val idx = ranked.indexOfFirst { it.id == current }.coerceAtLeast(0)
        val next = ranked[Math.floorMod(idx + direction, ranked.size)]
        val wasExpanded = expandedId != null
        leadId = next.id
        expandedId = if (wasExpanded) next.id else null
        transientCollapseAt = 0L
        recompute()
    }

    /** Called once a second by the overlay: countdown urgency, auto-dismiss, transient collapse. */
    @Synchronized
    fun tick() {
        val now = clock()
        var changed = false
        val expired = items.values.filter { (it.autoDismissAtElapsed ?: Long.MAX_VALUE) <= now }.map { it.id }
        for (id in expired) {
            items.remove(id)
            forget(id)
            changed = true
        }
        if (transientCollapseAt != 0L && now >= transientCollapseAt) {
            dropEphemeral()
            expandedId = null
            transientCollapseAt = 0L
            changed = true
        }
        val urgent = items.values.filter { isUrgent(it, now) }.map { it.id }.toSet()
        if (urgent != lastUrgent) changed = true
        if (changed) recompute()
    }

    fun isUrgent(a: LiveActivity, now: Long = clock()): Boolean {
        if (a.urgent) return true
        val end = a.countdownEndElapsed ?: return false
        return (end - now) in -1_000L..URGENT_COUNTDOWN_MS
    }

    private fun dropEphemeral() {
        val id = expandedId ?: return
        if (items[id]?.ephemeral == true) items.remove(id)
    }

    /** Expand now, and fold back by itself after [ms] if nobody touches it. */
    @Synchronized
    fun expandFor(id: String, ms: Long) {
        if (!items.containsKey(id)) return
        expandedId = id
        deckOpen = false
        transientCollapseAt = clock() + ms
        recompute()
    }

    @Synchronized
    fun keepOpen() {
        if (transientCollapseAt != 0L) transientCollapseAt = clock() + 6_000L
    }

    private fun forget(id: String) {
        tucked -= id
        if (leadId == id) leadId = null
        if (expandedId == id) {
            expandedId = null
            transientCollapseAt = 0L
        }
    }

    private fun effectiveRank(a: LiveActivity, now: Long): Int {
        // The heat warning is background info: above charging, below everything that's happening.
        val base = if (a.id == "heat") 30 else rankOf(a.kind)
        return if (isUrgent(a, now)) max(base, URGENT_RANK) else base
    }

    private val tucked = HashSet<String>()

    /** Swipe up on a pill: tuck it into the camera. Urgent things (calls, alarms) can't be tucked. */
    @Synchronized
    fun tuck(id: String) {
        val a = items[id] ?: return
        if (isUrgent(a, clock())) return
        tucked += id
        if (expandedId == id) expandedId = null
        recompute()
    }

    /** Pull everything back out of the camera. */
    @Synchronized
    fun untuckAll() {
        if (tucked.isEmpty()) return
        tucked.clear()
        recompute()
    }

    private fun ranked(now: Long): List<LiveActivity> =
        items.values
            .filter { isKindEnabled(it.kind) && (it.id !in tucked || isUrgent(it, now)) }
            .sortedWith(compareByDescending<LiveActivity> { effectiveRank(it, now) }.thenByDescending { it.since })
            // Never show the same thing twice (e.g. an app's summary + child notification).
            .distinctBy { a -> if (a.sourcePackage != null) "${a.sourcePackage}|${a.kind}|${a.title}" else a.id }

    private fun recompute() {
        val now = clock()
        val ranked = ranked(now)
        val urgent = ranked.filter { isUrgent(it, now) }.map { it.id }.toSet()

        var ordered = ranked
        val lead = leadId?.let { id -> ranked.firstOrNull { it.id == id } }
        if (leadId != null && lead == null) leadId = null
        if (lead != null) {
            val top = ranked.first()
            val autoPromote = top.id != lead.id && top.id in urgent && lead.id !in urgent &&
                effectiveRank(top, now) > effectiveRank(lead, now)
            if (autoPromote) {
                leadId = null
            } else {
                ordered = listOf(lead) + ranked.filter { it.id != lead.id }
            }
        }

        val primary = ordered.getOrNull(0)
        val secondary = ordered.getOrNull(1)
        val queue = if (ordered.size > 2) ordered.subList(2, min(ordered.size, MAX_STACK)).toList() else emptyList()

        if (expandedId != null && ordered.none { it.id == expandedId }) {
            expandedId = null
            transientCollapseAt = 0L
        }
        if (deckOpen && ordered.size < 3) deckOpen = false
        val expanded = expandedId?.let { id -> ordered.firstOrNull { it.id == id } }

        val mode = when {
            primary == null -> Mode.DORMANT
            deckOpen -> Mode.DECK
            expanded != null -> Mode.EXPANDED
            secondary != null -> Mode.SPLIT
            else -> Mode.COMPACT
        }

        val newlyUrgent = urgent - lastUrgent
        if (primary != null && primary.id in newlyUrgent) _events.emit(Event.Promoted(primary))
        lastUrgent = urgent
        _state.value = State(mode, primary, secondary, queue, expanded, urgent, tucked.count { it in items })
    }

    companion object {
        const val MAX_STACK = 5
        const val URGENT_COUNTDOWN_MS = 10_000L
        const val ANNOUNCE_MS = 5_000L
    }
}
