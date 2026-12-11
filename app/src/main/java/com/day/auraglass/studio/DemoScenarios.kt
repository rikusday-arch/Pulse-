package com.day.auraglass.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.media.MediaRouter2
import android.os.Build
import android.os.SystemClock
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.IslandAction
import com.day.auraglass.core.orchestrator.LiveActivity
import com.day.auraglass.core.orchestrator.SeekInfo

enum class DemoScenario(val label: String) {
    MEDIA("Music"),
    SPLIT("Music + ride"),
    STACK("Stack of 4"),
    TIMER("Timer → under 10 s"),
    CHARGING("Wired charging"),
    WIRELESS("Wireless charging"),
    STOPWATCH("Stopwatch"),
    WASHER("Washer"),
    CALL("Incoming call"),
    SPORTS("Live score"),
    DELIVERY("Delivery"),
    NAV("Navigation"),
    WORKOUT("Workout"),
    FLIGHT("Flight"),
}

/** Self-contained demo activities, for the mirror and for testing the real island. */
object DemoScenarios {
    const val PREFIX = "demo:"

    private const val GREEN = 0xFF30D158.toInt()
    private const val RED = 0xFFFF453A.toInt()
    private const val ORANGE = 0xFFFF9F0A.toInt()
    private const val CYAN = 0xFF64D2FF.toInt()
    private const val BLUE = 0xFF0A84FF.toInt()
    private const val PURPLE = 0xFFBF5AF2.toInt()

    private var art: Bitmap? = null
    private var muted = false
    private var speaker = false
    private var playing = true
    private var mediaPos = 72_000L
    private var mediaSampled = SystemClock.elapsedRealtime()
    private const val TRACK_MS = 214_000L

    fun load(context: Context, orch: ActivityOrchestrator, s: DemoScenario) {
        orch.removeWhere { it.id.startsWith(PREFIX) }
        orch.collapse()
        val app = context.applicationContext
        when (s) {
            DemoScenario.MEDIA -> orch.upsert(media(app, orch))
            DemoScenario.SPLIT -> {
                orch.upsert(media(app, orch))
                orch.upsert(ride())
            }
            DemoScenario.STACK -> {
                orch.upsert(media(app, orch))
                orch.upsert(delivery())
                orch.upsert(sports())
                orch.upsert(ride())
            }
            DemoScenario.TIMER -> {
                orch.upsert(media(app, orch))
                orch.upsert(ride())
                orch.upsert(timer(orch, 15_000L))   // starts in the bubble, takes the main pill at 10 s
            }
            DemoScenario.CHARGING -> orch.upsert(charging())
            DemoScenario.WIRELESS -> orch.upsert(chargingWireless())
            DemoScenario.STOPWATCH -> orch.upsert(stopwatch())
            DemoScenario.WASHER -> {
                orch.upsert(washer())
                orch.upsert(media(app, orch))
            }
            DemoScenario.CALL -> {
                orch.upsert(media(app, orch))
                orch.upsert(call(orch, incoming = true))
            }
            DemoScenario.SPORTS -> orch.upsert(sports())
            DemoScenario.DELIVERY -> orch.upsert(delivery())
            DemoScenario.NAV -> {
                orch.upsert(nav())
                orch.upsert(media(app, orch))
            }
            DemoScenario.WORKOUT -> {
                orch.upsert(workout())
                orch.upsert(media(app, orch))
            }
            DemoScenario.FLIGHT -> orch.upsert(flight())
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private fun currentPos(): Long =
        (if (playing) mediaPos + (now() - mediaSampled) else mediaPos).coerceIn(0L, TRACK_MS)

    internal fun media(app: Context, orch: ActivityOrchestrator): LiveActivity {
        mediaPos = currentPos()
        mediaSampled = now()
        val refresh = { orch.upsert(media(app, orch)) }
        val actions = buildList {
            add(IslandAction("prev", Glyph.PREV, "Previous") { mediaPos = 0L; mediaSampled = now(); refresh() })
            add(
                IslandAction(if (playing) "pause" else "play", if (playing) Glyph.PAUSE else Glyph.PLAY, "Play/Pause", background = 0x40FFFFFF) {
                    mediaPos = currentPos()
                    mediaSampled = now()
                    playing = !playing
                    refresh()
                },
            )
            add(IslandAction("next", Glyph.NEXT, "Next") { mediaPos = 0L; mediaSampled = now(); refresh() })
            if (Build.VERSION.SDK_INT >= 34) {
                add(IslandAction("output", Glyph.OUTPUT, "Audio output") {
                    runCatching { MediaRouter2.getInstance(app).showSystemOutputSwitcher() }
                })
            }
        }
        return LiveActivity(
            id = "${PREFIX}media",
            kind = ActivityKind.MEDIA,
            glyph = Glyph.MUSIC,
            title = "Midnight Drive",
            subtitle = "Pulse Sessions",
            accent = 0xFFFF375F.toInt(),
            accent2 = 0xFF7D7AFF.toInt(),
            art = albumArt(),
            actions = actions,
            seek = SeekInfo(mediaPos, TRACK_MS, if (playing) 1f else 0f, mediaSampled) { pos ->
                mediaPos = pos
                mediaSampled = now()
                refresh()
            },
            equalizer = playing,
        )
    }

    internal fun ride() = LiveActivity(
        id = "${PREFIX}ride",
        kind = ActivityKind.RIDESHARE,
        glyph = Glyph.CAR,
        title = "Driver en route",
        subtitle = "White Toyota Corolla · CA 456-789",
        compactTrailing = "4 min",
        progress = 1f / 3f,
        segments = 3,
        accent = GREEN,
        accent2 = CYAN,
    )

    internal fun delivery() = LiveActivity(
        id = "${PREFIX}food",
        kind = ActivityKind.DELIVERY,
        glyph = Glyph.BAG,
        title = "On the way",
        subtitle = "Your courier picked up the order",
        compactTrailing = "12 min",
        progress = 0.5f,
        segments = 4,
        accent = ORANGE,
        accent2 = 0xFFFFD60A.toInt(),
    )

    internal fun sports() = LiveActivity(
        id = "${PREFIX}match",
        kind = ActivityKind.SPORTS,
        glyph = Glyph.BALL,
        title = "Orlando Pirates 2 – 1 Kaizer Chiefs",
        subtitle = "78' · Goal! Pirates take the lead",
        compactLeading = "OP 2",
        compactTrailing = "1 KC",
        accent = BLUE,
        accent2 = PURPLE,
    )

    internal fun timer(orch: ActivityOrchestrator, ms: Long): LiveActivity {
        val end = now() + ms
        return LiveActivity(
            id = "${PREFIX}timer",
            kind = ActivityKind.TIMER,
            glyph = Glyph.TIMER,
            title = "Pasta timer",
            subtitle = "Running",
            countdownEndElapsed = end,
            countdownTotalMs = ms,
            accent = ORANGE,
            accent2 = 0xFFFFD60A.toInt(),
            actions = listOf(IslandAction("cancel", Glyph.CLOSE, "Cancel") { orch.remove("${PREFIX}timer") }),
            autoDismissAtElapsed = end + 4_000L,
        )
    }

    internal fun charging() = LiveActivity(
        id = "${PREFIX}charging",
        kind = ActivityKind.CHARGING,
        glyph = Glyph.BOLT,
        title = "Super Fast Charging 2.0",
        subtitle = "45W · Full in 34 min",
        compactTrailing = "62%",
        batteryLevel = 0.62f,
        accent = GREEN,
        accent2 = CYAN,
        announceKey = "demo-${now()}",
        forceAnnounce = true,
        variant = "wired",
    )

    internal fun chargingWireless() = LiveActivity(
        id = "${PREFIX}charging",
        kind = ActivityKind.CHARGING,
        glyph = Glyph.BOLT,
        title = "Fast wireless charging",
        subtitle = "15W · Full in 1 h 10 min",
        compactTrailing = "48%",
        batteryLevel = 0.48f,
        accent = GREEN,
        accent2 = CYAN,
        announceKey = "demo-w-${now()}",
        forceAnnounce = true,
        variant = "wireless",
    )

    internal fun stopwatch() = LiveActivity(
        id = "${PREFIX}stopwatch",
        kind = ActivityKind.TIMER,
        glyph = Glyph.TIMER,
        title = "Stopwatch",
        subtitle = "Running",
        chronometerStartWall = System.currentTimeMillis() - 83_000L,
        accent = ORANGE,
        accent2 = 0xFFFFD60A.toInt(),
    )

    internal fun washer(): LiveActivity {
        val total = 47 * 60_000L
        return LiveActivity(
            id = "${PREFIX}washer",
            kind = ActivityKind.APPLIANCE,
            glyph = Glyph.WASHER,
            title = "Washer",
            subtitle = "Rinse · SmartThings",
            countdownEndElapsed = now() + 23 * 60_000L + 41_000L,
            countdownTotalMs = total,
            accent = CYAN,
            accent2 = BLUE,
        )
    }

    internal fun call(orch: ActivityOrchestrator, incoming: Boolean): LiveActivity {
        val id = "${PREFIX}call"
        return if (incoming) {
            LiveActivity(
                id = id,
                kind = ActivityKind.INCOMING_CALL,
                glyph = Glyph.PHONE,
                title = "Mom",
                subtitle = "Mobile",
                compactTrailing = "Incoming",
                accent = GREEN,
                accent2 = BLUE,
                urgent = true,
                actions = listOf(
                    IslandAction("decline", Glyph.CALL_END, "Decline", background = RED) { orch.remove(id) },
                    IslandAction("accept", Glyph.PHONE, "Accept", background = GREEN) { orch.upsert(call(orch, incoming = false)) },
                ),
            )
        } else {
            LiveActivity(
                id = id,
                kind = ActivityKind.ACTIVE_CALL,
                glyph = Glyph.PHONE,
                title = "Mom",
                accent = GREEN,
                accent2 = BLUE,
                chronometerStartWall = System.currentTimeMillis(),
                equalizer = true,
                subtitle = listOfNotNull("Mobile", if (muted) "Muted" else null, if (speaker) "Speaker" else null).joinToString(" · "),
                actions = listOf(
                    IslandAction("mute", Glyph.MIC, "Mute", tint = if (muted) ORANGE else 0xFFFFFFFF.toInt()) {
                        muted = !muted
                        orch.upsert(call(orch, incoming = false).copy(chronometerStartWall = orch.get(id)?.chronometerStartWall))
                    },
                    IslandAction("speaker", Glyph.SPEAKER, "Speaker", tint = if (speaker) GREEN else 0xFFFFFFFF.toInt()) {
                        speaker = !speaker
                        orch.upsert(call(orch, incoming = false).copy(chronometerStartWall = orch.get(id)?.chronometerStartWall))
                    },
                    IslandAction("end", Glyph.CALL_END, "End", background = RED) {
                        muted = false
                        speaker = false
                        orch.remove(id)
                    },
                ),
            )
        }
    }

    internal fun nav() = LiveActivity(
        id = "${PREFIX}nav",
        kind = ActivityKind.NAVIGATION,
        glyph = Glyph.NAV,
        title = "Turn left onto North Rd",
        subtitle = "4.2 km · arrive 00:18",
        compactTrailing = "180 m",
        accent = BLUE,
        accent2 = GREEN,
    )

    internal fun workout() = LiveActivity(
        id = "${PREFIX}workout",
        kind = ActivityKind.WORKOUT,
        glyph = Glyph.HEART,
        title = "Running",
        subtitle = "Samsung Health · Galaxy Watch",
        compactLeading = "♥ 152",
        chronometerStartWall = System.currentTimeMillis() - 23 * 60_000L - 41_000L,
        accent = 0xFFFF375F.toInt(),
        accent2 = ORANGE,
        metrics = listOf("4.12 km" to "Distance", "5'44\"" to "Pace", "152" to "BPM", "318" to "kcal"),
    )

    internal fun flight() = LiveActivity(
        id = "${PREFIX}flight",
        kind = ActivityKind.FLIGHT,
        glyph = Glyph.PLANE,
        title = "Flight SA 331",
        subtitle = "Johannesburg → Cape Town · On time",
        compactTrailing = "Gate A12",
        accent = CYAN,
        accent2 = BLUE,
        metrics = listOf("A12" to "Gate", "14:35" to "Boarding", "On time" to "Status"),
    )

    private fun albumArt(): Bitmap {
        art?.let { return it }
        val b = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 256f, 256f, 0xFFFF2D55.toInt(), 0xFF5E5CE6.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, 256f, 256f, p)
        p.shader = RadialGradient(180f, 80f, 130f, 0xCCFFD60A.toInt(), 0x00FFD60A, Shader.TileMode.CLAMP)
        c.drawCircle(180f, 80f, 130f, p)
        p.shader = RadialGradient(60f, 210f, 110f, 0xAA64D2FF.toInt(), 0x0064D2FF, Shader.TileMode.CLAMP)
        c.drawCircle(60f, 210f, 110f, p)
        art = b
        return b
    }
}
