package com.day.auraglass.core.liveactivities

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ArtStyle
import com.day.auraglass.core.orchestrator.IslandAction
import com.day.auraglass.core.orchestrator.LiveActivity
import java.util.Locale

private val IGNORE = setOf(RegexOption.IGNORE_CASE)

// ───────────────────────────── Calls & VoIP ─────────────────────────────

/** Phone, WhatsApp, Telegram, Teams… anything posting CATEGORY_CALL / CallStyle. */
object CallParser : NotificationParser {
    private val DIALERS = setOf(
        "com.samsung.android.dialer", "com.samsung.android.incallui",
        "com.google.android.dialer", "com.android.dialer", "com.android.server.telecom",
    )

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val n = sbn.notification
        if (n.category != Notification.CATEGORY_CALL) return null
        val e = n.extras
        val t = NotifText(sbn)
        val app = context.applicationContext

        val callType = e.getInt("android.callType", 0)             // 1 incoming, 2 ongoing, 3 screening
        val chrono = e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && n.`when` > 0L
        val incoming = callType == 1 || callType == 3 || (callType == 0 && n.fullScreenIntent != null && !chrono)

        val person = e.getParcelable("android.callPerson", Person::class.java)?.name?.toString()
        val caller = person?.takeIf { it.isNotBlank() } ?: t.title.ifBlank { "Call" }
        val answer = e.getParcelable("android.answerIntent", PendingIntent::class.java)
        val decline = e.getParcelable("android.declineIntent", PendingIntent::class.java)
        val hangUp = e.getParcelable("android.hangUpIntent", PendingIntent::class.java)

        val fromNotification = mapActions(app, n, 4)
        val actions = buildList {
            if (incoming) {
                (decline ?: hangUp)?.let { pi -> add(IslandAction("decline", Glyph.CALL_END, "Decline", background = RED) { PendingIntents.send(app, pi) }) }
                answer?.let { pi -> add(IslandAction("answer", Glyph.PHONE, "Accept", background = GREEN) { PendingIntents.send(app, pi) }) }
            } else {
                addAll(fromNotification.filter { it.glyph == Glyph.MIC || it.glyph == Glyph.SPEAKER })
                hangUp?.let { pi -> add(IslandAction("end", Glyph.CALL_END, "End", background = RED) { PendingIntents.send(app, pi) }) }
            }
            if (isEmpty()) addAll(fromNotification.take(3))
        }

        val voip = sbn.packageName !in DIALERS
        // Caller photo: the contact's picture from the call's Person, else the notification's big icon.
        val photo = runCatching {
            e.getParcelable("android.callPerson", Person::class.java)?.icon?.renderBitmap(app, 160)
                ?: n.getLargeIcon()?.renderBitmap(app, 160)
        }.getOrNull()
        return LiveActivity(
            id = "call:${sbn.key}",
            kind = if (incoming) ActivityKind.INCOMING_CALL else ActivityKind.ACTIVE_CALL,
            glyph = Glyph.PHONE,
            title = caller,
            subtitle = when {
                incoming && voip -> "${appLabel(app, sbn.packageName)} call"
                incoming -> "Incoming call"
                else -> t.text.ifBlank { "On call" }
            },
            compactTrailing = if (incoming) "Incoming" else "",
            accent = GREEN,
            accent2 = BLUE,
            actions = actions,
            urgent = incoming,
            chronometerStartWall = if (!incoming && chrono) n.`when` else null,
            equalizer = !incoming,
            art = photo,
            sourcePackage = sbn.packageName,
            contentIntent = n.contentIntent ?: n.fullScreenIntent,
        )
    }
}

// ───────────────────────────── Navigation ─────────────────────────────

/** Google Maps / Waze turn-by-turn: the maneuver arrow is the notification's large icon. */
object NavigationParser : NotificationParser {
    private val NAV_PACKAGES = setOf("com.google.android.apps.maps", "com.waze", "com.here.app.maps", "net.osmand")
    private val DISTANCE = Regex("""(\d+(?:[.,]\d+)?)\s?(km|m|mi|ft|yd)\b""", IGNORE)
    private val MINUTES = Regex("""(?:\d+\s?(?:h|hr|hour)s?\s?)?\d+\s?min""", IGNORE)
    private val ARRIVE = Regex("""(?:eta|arrive|arrival|aankoms)\D{0,8}(\d{1,2}:\d{2}(?:\s?[ap]\.?m\.?)?)""", IGNORE)
    private val CLOCK = Regex("""\b\d{1,2}:\d{2}(?:\s?[ap]\.?m\.?)?\b""", IGNORE)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val n = sbn.notification
        if (sbn.packageName !in NAV_PACKAGES && n.category != Notification.CATEGORY_NAVIGATION) return null
        if ("smartcapture" in sbn.packageName || "recorder" in sbn.packageName) return null   // One UI screen recorder uses this category
        if (!sbn.isOngoingish) return null
        val t = NotifText(sbn)
        val match = DISTANCE.find(t.title) ?: DISTANCE.find(t.all)
        val distance = match?.value?.replace(" ", "").orEmpty()
        val meters = match?.let { toMeters(it) }
        val instruction = if (match != null && t.title.contains(match.value)) t.text.ifBlank { t.title } else t.title.ifBlank { t.text }
        val arrow = n.getLargeIcon()?.renderBitmap(context, 96)
        val turnNow = (meters != null && meters <= 120.0) || Regex("""\bnow\b""", IGNORE).containsMatchIn(instruction)
        // Trip summary usually sits in the sub-text / big text: "8 min · 3.2 km · 18:42 ETA".
        val summary = t.sub + " " + t.all.replace(t.title, " ")
        val left = MINUTES.find(summary)?.value?.trim()
        val arrive = ARRIVE.find(summary)?.groupValues?.get(1) ?: CLOCK.find(t.sub)?.value
        val total = DISTANCE.findAll(summary).map { it.value.replace(" ", " ") }.firstOrNull { it.replace(" ", "") != distance }

        return LiveActivity(
            id = "nav:${sbn.packageName}",
            kind = ActivityKind.NAVIGATION,
            glyph = Glyph.NAV,
            title = instruction.ifBlank { "Navigating" },
            subtitle = listOfNotNull(arrive?.let { "Arrive $it" }, left, total).joinToString(" · ")
                .ifBlank { t.sub.ifBlank { appLabel(context, sbn.packageName) } },
            compactLeading = distance,
            compactTrailing = left ?: arrive ?: "",
            metrics = listOfNotNull(arrive?.let { it to "Arrival" }, left?.let { it to "Time left" }, total?.let { it to "Distance" }),
            accent = BLUE,
            accent2 = GREEN,
            art = arrow,
            artStyle = ArtStyle.ICON,
            urgent = turnNow,
            sourcePackage = sbn.packageName,
            contentIntent = n.contentIntent,
        )
    }

    private fun toMeters(m: MatchResult): Double? {
        val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return when (m.groupValues[2].lowercase(Locale.US)) {
            "km" -> v * 1000.0
            "m" -> v
            "mi" -> v * 1609.34
            "ft" -> v * 0.3048
            "yd" -> v * 0.9144
            else -> null
        }
    }
}

// ───────────────────────────── Timers ─────────────────────────────

/**
 * Countdown chronometer notifications (Samsung Clock, Google Clock, any app using
 * setChronometerCountDown). Under 10 s left, the orchestrator promotes it automatically.
 */
object TimerParser : NotificationParser {
    private val CLOCKS = setOf("com.sec.android.app.clockpackage", "com.google.android.deskclock", "com.android.deskclock")
    private val TIME = Regex("""\b(?:(\d{1,2}):)?(\d{1,2}):(\d{2})\b""")
    private val totals = HashMap<String, Long>()

    fun forget(id: String) {
        totals.remove(id)
    }

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        if (sbn.packageName in ApplianceParser.APPS) return null      // washer countdowns aren't kitchen timers
        val n = sbn.notification
        val e = n.extras
        val countDown = e.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
        val showChrono = e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
        val isClock = sbn.packageName in CLOCKS || "clock" in sbn.packageName.lowercase(Locale.US)
        if (!countDown && !isClock) return null
        // Samsung Clock's timer/stopwatch notification isn't always flagged "ongoing": don't require it for clock apps.
        if (!sbn.isOngoingish && !isClock) return null

        val t = NotifText(sbn)
        val id = "timer:${sbn.key}"
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val actions = mapActions(context, n, 3)
        // Samsung Clock draws its time in a custom layout: read it from there.
        val rv = if (isClock) RemoteViewsReader.read(context, sbn) else null
        val lower = (t.all + " " + rv?.texts?.joinToString(" ").orEmpty()).lowercase(Locale.US)
        val buttons = n.actions.orEmpty().joinToString(" ") { it.title?.toString().orEmpty() }.lowercase(Locale.US)
        // English + Afrikaans wording (Samsung Clock follows the phone's language).
        val paused = "paused" in lower || "gepouseer" in lower || "onderbreek" in lower ||
            "resume" in buttons || "hervat" in buttons || ("start" in buttons && "pause" !in buttons)
        val chronoUp = rv?.chronoBase != null && !rv.countDown
        val isStopwatch = "stopwatch" in lower || "stophorlosie" in lower || "lap" in buttons || "rondte" in buttons ||
            (chronoUp && "timer" !in lower && "tydhouer" !in lower)
        val isTimer = "timer" in lower || "tydhouer" in lower || countDown || rv?.countDown == true ||
            "time's up" in lower || "tyd is om" in lower
        // Samsung Clock also posts alarms, bedtime, world-clock notices: ignore anything that isn't a timer/stopwatch.
        if (isClock && !isStopwatch && !isTimer) return null

        // ── Stopwatch (counts up, with seconds)
        if (isClock && isStopwatch) {
            val start: Long? = when {
                paused -> null
                rv?.chronoBase != null -> nowWall - (nowElapsed - rv.chronoBase)
                showChrono && n.`when` > 0L -> n.`when`
                else -> null
            }
            // Paused stopwatches show hundredths ("16:14.56"): drop them, the pill shows whole seconds.
            val frozen = (rv?.chronoText?.takeIf { TIME.containsMatchIn(it) } ?: TIME.find(lower)?.value.orEmpty())
                .replace(Regex("""[.,]\d{1,3}\b"""), "")
            return LiveActivity(
                id = id, kind = ActivityKind.TIMER, glyph = Glyph.TIMER,
                title = "Stopwatch", subtitle = if (paused) "Paused" else "Running",
                compactLeading = "",
                compactTrailing = if (start == null) frozen else "",
                chronometerStartWall = start,
                accent = ORANGE, accent2 = YELLOW, actions = actions,
                sourcePackage = sbn.packageName, contentIntent = n.contentIntent,
            )
        }

        // ── Timer (counts down, with seconds)
        val remaining: Long
        val endElapsed: Long?
        when {
            !paused && countDown && showChrono && n.`when` > nowWall - 1_000L -> {
                remaining = n.`when` - nowWall
                endElapsed = nowElapsed + remaining
            }
            !paused && rv?.chronoBase != null && rv.countDown -> {
                remaining = rv.chronoBase - nowElapsed
                endElapsed = rv.chronoBase
            }
            else -> {
                val src = rv?.chronoText?.takeIf { TIME.containsMatchIn(it) } ?: lower
                val m = TIME.find(src) ?: return if (isClock) LiveActivity(
                    id = id, kind = ActivityKind.TIMER, glyph = Glyph.TIMER,
                    title = "Timer", subtitle = if (paused) "Paused" else "Running",
                    compactTrailing = if (paused) "Paused" else "Timer",
                    accent = ORANGE, accent2 = YELLOW, actions = actions,
                    sourcePackage = sbn.packageName, contentIntent = n.contentIntent,
                ) else null
                val h = m.groupValues[1].toLongOrNull() ?: 0L
                remaining = ((h * 60 + m.groupValues[2].toLong()) * 60 + m.groupValues[3].toLong()) * 1000L
                endElapsed = null
            }
        }
        val known = totals[id]
        val total = if (known == null || remaining > known) remaining.coerceAtLeast(1_000L).also { totals[id] = it } else known

        // Our own clean wording — never the app's raw notification text.
        val title = if ("time's up" in lower) "Time's up" else "Timer"
        return LiveActivity(
            id = id,
            kind = ActivityKind.TIMER,
            glyph = Glyph.TIMER,
            title = title,
            subtitle = if (endElapsed != null) "Running" else "Paused",
            compactTrailing = if (endElapsed == null) formatClock(remaining) else "",
            countdownEndElapsed = endElapsed,
            countdownTotalMs = total,
            accent = ORANGE,
            accent2 = YELLOW,
            actions = actions,
            sourcePackage = sbn.packageName,
            contentIntent = n.contentIntent,
            autoDismissAtElapsed = endElapsed?.plus(30_000L),
        )
    }

    private fun formatClock(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }
}

// ───────────────────────────── Rideshare & delivery ─────────────────────────────

/**
 * Uber, Bolt, Lyft, Uber Eats, DoorDash… plus any other app whose ongoing notification has a
 * progress bar and courier/driver wording (catches local delivery apps without a hard-coded list).
 */
object RideshareDeliveryParser : NotificationParser {
    private val RIDE = setOf("com.ubercab", "ee.mtakso.client", "com.lyft.android")
    private val FOOD = setOf("com.ubercab.eats", "com.dd.doordash", "com.grubhub.android", "com.deliveroo.orderapp")
    /** South Africa: Mr D, Checkers Sixty60, Pick n Pay asap!, Takealot. Their updates are plain pushes, not ongoing. */
    private val SA = setOf("com.mrd.food", "za.co.shoprite.sixty60", "za.co.pnp.smartshopper", "fi.android.takealot")
    private val PROMO = Regex("""\b(?:\d+\s?%|R\s?\d+\s?off|off your|voucher|promo|deal|specials?|sale|free delivery|discount|win\b|competition)""", IGNORE)
    private val STOPS = Regex("""(\d{1,2})\s+stops?\s+away""", IGNORE)
    private val BOLT_FOOD = Regex("""courier|restaurant|your order|food""", IGNORE)
    private val ETA = Regex("""(\d{1,3})\s?(?:min|mins|minutes)\b""", IGNORE)
    private val PLATE = Regex("""\b[A-Z]{1,3}[ -]?\d{2,3}[ -]?\d{0,3}[ -]?[A-Z]{0,3}\b""")
    private val CAR = Regex("""(?:in an?|driving an?)\s+([A-Za-z][A-Za-z0-9 -]{2,28}?)(?=[.,·•|(]|\s+with|$)""", IGNORE)
    private val GENERIC = Regex("""\b(driver|courier|rider|order|delivery|on the way|arriving|picked up)\b""", IGNORE)
    private val FOOD_WORDS = Regex("""order|deliver|courier|food|restaurant""", IGNORE)

    private class Stage(val pattern: Regex, val index: Int, val label: String, val short: String)

    private val FOOD_STAGES = listOf(
        Stage(Regex("delivered|enjoy your (?:order|meal|food)|has been dropped", IGNORE), 4, "Delivered", "Done"),
        Stage(Regex("arriv|nearby|almost there|outside|around the corner|next stop|at your door|1 stop away", IGNORE), 3, "Arriving", "Here"),
        Stage(Regex("picked up|on (?:the|its|their) way|en route|heading (?:to|your)|out for delivery|dispatched|stops? away|driver is on", IGNORE), 2, "On the way", "Coming"),
        Stage(Regex("prepar|cooking|in the kitchen|being made|packing|being packed|picking your|shopper", IGNORE), 1, "Preparing", "Packing"),
        Stage(Regex("placed|confirmed|received|accepted", IGNORE), 0, "Order confirmed", "Placed"),
    )
    private val RIDE_STAGES = listOf(
        Stage(Regex("arrived|is here|outside|waiting for you", IGNORE), 2, "Driver arrived", "Here"),
        Stage(Regex("on (?:your|the) trip|heading to|en route to|enjoy your ride", IGNORE), 3, "On trip", "Trip"),
        Stage(Regex("arriving|on (?:the|their|his|her) way|is coming|will arrive|pickup in", IGNORE), 1, "Driver en route", "Coming"),
        Stage(Regex("finding|looking for|requesting|matching", IGNORE), 0, "Finding a driver", "Finding"),
    )

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val pkg = sbn.packageName
        val n = sbn.notification
        val t = NotifText(sbn)
        val ride = pkg in RIDE
        val sa = pkg in SA
        val food = pkg in FOOD || sa
        val progress = n.progressFraction()
        val generic = !ride && !food && sbn.isOngoingish && progress != null && GENERIC.containsMatchIn(t.all)
        if (!ride && !food && !generic) return null
        if (PROMO.containsMatchIn(t.all) && !sbn.isOngoingish) return null
        // Ignore promos from known apps: needs to be ongoing, have progress, or mention an ETA.
        // South African apps only push plain updates, so a recognised order stage is enough there.
        val saStage = if (sa) FOOD_STAGES.firstOrNull { it.pattern.containsMatchIn(t.all) } else null
        if (!generic && !sbn.isOngoingish && progress == null && ETA.find(t.all) == null && saStage == null) return null

        // Bolt rides and Bolt Food share one app.
        val isFood = food || (generic && FOOD_WORDS.containsMatchIn(t.all)) || (ride && BOLT_FOOD.containsMatchIn(t.all))
        val stages = if (isFood) FOOD_STAGES else RIDE_STAGES
        val stage = stages.firstOrNull { it.pattern.containsMatchIn(t.all) }
        val eta = ETA.find(t.all)?.groupValues?.get(1)?.toIntOrNull()
        val stops = STOPS.find(t.all)?.groupValues?.get(1)?.toIntOrNull()
        val stepCount = if (isFood) 4 else 3
        val fraction = progress ?: stage?.let { it.index / stepCount.toFloat() }
        val plate = if (!isFood) PLATE.findAll(t.all).map { it.value.trim() }.firstOrNull { looksLikePlate(it) } else null
        val car = if (!isFood) CAR.find(t.all)?.groupValues?.get(1)?.trim() else null

        val urgent = if (isFood) stage?.index == 3 else (stage?.index == 2 || (eta != null && eta <= 1))
        return LiveActivity(
            // SA apps post a new notification per step: one id per app so the steps replace each other.
            id = if (sa) "trip:$pkg" else "trip:${sbn.key}",
            kind = if (isFood) ActivityKind.DELIVERY else ActivityKind.RIDESHARE,
            glyph = if (isFood) Glyph.BAG else Glyph.CAR,
            title = stage?.label ?: t.title.ifBlank { if (isFood) "Your order" else "Your ride" },
            subtitle = listOfNotNull(car, plate).joinToString(" · ").ifBlank { t.body.ifBlank { t.title } },
            compactTrailing = eta?.let { "$it min" } ?: stops?.let { if (it == 1) "Next" else "$it stops" } ?: stage?.short.orEmpty(),
            progress = fraction,
            segments = stepCount,
            accent = if (isFood) ORANGE else GREEN,
            accent2 = CYAN,
            art = n.getLargeIcon()?.renderBitmap(context, 128),
            actions = mapActions(context, n, 2),
            urgent = urgent,
            sourcePackage = pkg,
            contentIntent = n.contentIntent,
            announceKey = stage?.label,
            autoDismissAtElapsed = if (sa && !sbn.isOngoingish) {
                android.os.SystemClock.elapsedRealtime() + if (stage?.index == 4) 120_000L else 75 * 60_000L
            } else null,
        )
    }

    private fun looksLikePlate(s: String): Boolean {
        val letters = s.count { it.isLetter() }
        val digits = s.count { it.isDigit() }
        return letters >= 2 && digits >= 3 && s.length in 6..14
    }
}

// ───────────────────────────── Live sports ─────────────────────────────

/** FotMob, ESPN, OneFootball, theScore, Sofascore, Cricbuzz: "Home 2 - 1 Away" style scores. */
object SportsParser : NotificationParser {
    private val SPORTS = setOf(
        "com.mobilefootball", "com.espn.score_center", "de.motain.iliga",
        "com.fivemobile.thescore", "com.sofascore.results", "com.cricbuzz.android",
    )
    private val SCORE = Regex("""^\s*(.+?)\s+(\d{1,3})\s*[-–—:]\s*(\d{1,3})\s+(.+?)\s*$""")
    private val CLOCK = Regex("""\b\d{1,3}(?:\+\d{1,2})?['’′]|\b(?:HT|FT|AET|OT|Q[1-4]|Half[- ]?time|Full[- ]?time)\b""", IGNORE)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        if (sbn.packageName !in SPORTS) return null
        val n = sbn.notification
        val t = NotifText(sbn)
        val m = SCORE.find(t.title) ?: SCORE.find(t.text) ?: return null
        val home = m.groupValues[1].trim()
        val homeScore = m.groupValues[2]
        val awayScore = m.groupValues[3]
        val away = m.groupValues[4].trim()
        val clock = CLOCK.find(t.all)?.value.orEmpty()
        val event = listOf(t.text, t.big).firstOrNull { it.isNotBlank() && !SCORE.matches(it) }.orEmpty()

        return LiveActivity(
            id = "sports:${sbn.key}",
            kind = ActivityKind.SPORTS,
            glyph = Glyph.BALL,
            title = "$home $homeScore – $awayScore $away",
            subtitle = listOf(clock, event).filter { it.isNotBlank() }.joinToString(" · "),
            compactLeading = "${abbr(home)} $homeScore",
            compactTrailing = "$awayScore ${abbr(away)}",
            accent = BLUE,
            accent2 = PURPLE,
            art = n.getLargeIcon()?.renderBitmap(context, 96),
            actions = mapActions(context, n, 2),
            sourcePackage = sbn.packageName,
            contentIntent = n.contentIntent,
            announceKey = "$homeScore-$awayScore",   // a score change pops the island open
        )
    }

    private fun abbr(team: String): String {
        val words = team.split(Regex("\\s+")).filter { it.isNotBlank() }
        return if (words.size >= 2) words.take(3).joinToString("") { it.first().uppercase() }
        else team.take(3).uppercase(Locale.US)
    }
}

// ───────────────────────────── AI voice ─────────────────────────────

