package com.day.auraglass.core.liveactivities

import android.app.Notification
import android.content.Context
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.LiveActivity
import java.util.Locale

private val CASE = setOf(RegexOption.IGNORE_CASE)
private const val PINK = 0xFFFF375F.toInt()

// ───────────────────────────── Workouts ─────────────────────────────

/**
 * Live workouts from Samsung Health (including Galaxy Watch sessions mirrored to the phone),
 * Strava, Google Fit, Nike Run Club, adidas Running and Garmin Connect: duration, heart rate,
 * distance, pace and calories, read from the app's ongoing workout notification.
 */
object WorkoutParser : NotificationParser {
    private val APPS = mapOf(
        "com.sec.android.app.shealth" to "Samsung Health",
        "com.strava" to "Strava",
        "com.google.android.apps.fitness" to "Google Fit",
        "com.nike.plusgps" to "Nike Run Club",
        "com.runtastic.android" to "adidas Running",
        "com.garmin.android.apps.connectmobile" to "Garmin Connect",
    )
    private val HR = Regex("""(\d{2,3})\s?bpm""", CASE)
    private val DIST = Regex("""(\d+(?:[.,]\d+)?)\s?(km|mi)\b""", CASE)
    private val CAL = Regex("""(\d{1,5})\s?(?:kcal|cal)\b""", CASE)
    private val PACE = Regex("""(\d{1,2}[':]\d{2}"?)\s?/\s?(km|mi)""", CASE)
    private val TIME = Regex("""\b(?:\d{1,2}:)?\d{1,2}:\d{2}\b""")

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val appName = APPS[sbn.packageName] ?: return null
        if (!sbn.isOngoingish) return null
        val n = sbn.notification
        val e = n.extras
        val t = NotifText(sbn)
        val lower = t.all.lowercase(Locale.US)
        val hr = HR.find(t.all)?.groupValues?.get(1)
        val dist = DIST.find(t.all)?.let { "${it.groupValues[1]} ${it.groupValues[2].lowercase(Locale.US)}" }
        val workoutWords = listOf("run", "walk", "cycl", "ride", "swim", "hike", "workout", "exercise", "treadmill", "gym", "yoga",
            "training", "weight", "row", "elliptical", "pilates", "stretch", "hardloop", "stap", "fiets", "swem", "oefen",
            "bike", "cycling", "track", "circuit", "machine", "other workout")
        if (workoutWords.none { it in lower } && hr == null && dist == null) return null

        // Each type gets its own animation in the island (variant).
        val (type, variant) = when {
            "treadmill" in lower || "trapmeul" in lower -> "Treadmill" to "treadmill"
            "elliptical" in lower || "cross trainer" in lower -> "Elliptical" to "elliptical"
            "run" in lower || "jog" in lower || "hardloop" in lower -> "Running" to "run"
            "hike" in lower || "hiking" in lower || "voetslaan" in lower -> "Hiking" to "hike"
            "walk" in lower || "stap" in lower -> "Walking" to "walk"
            "cycl" in lower || "ride" in lower || "bike" in lower || "fiets" in lower ->
                (if ("indoor" in lower) "Indoor bike" else "Cycling") to "cycle"
            "swim" in lower || "swem" in lower || "pool" in lower -> "Swimming" to "swim"
            "row" in lower || "roei" in lower -> "Rowing" to "row"
            "weight" in lower || "strength" in lower || "gym" in lower || "dumbbell" in lower || "gewig" in lower ||
                "circuit" in lower -> "Strength" to "weights"
            "yoga" in lower || "pilates" in lower || "stretch" in lower || "meditat" in lower -> "Yoga" to "yoga"
            else -> "Workout" to "other"
        }
        val paused = "paused" in lower
        val chrono = e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
            !e.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN) && n.`when` > 0L
        val pace = PACE.find(t.all)?.groupValues?.get(1)
        val cal = CAL.find(t.all)?.groupValues?.get(1)

        val metrics = listOfNotNull(
            dist?.let { it to "Distance" },
            pace?.let { it to "Pace" },
            hr?.let { it to "BPM" },
            cal?.let { it to "kcal" },
        )
        return LiveActivity(
            id = "workout:${sbn.key}",
            kind = ActivityKind.WORKOUT,
            glyph = Glyph.HEART,
            title = type,
            subtitle = if (paused) "Paused · $appName" else appName,
            compactLeading = hr?.let { "♥ $it" }.orEmpty(),
            compactTrailing = if (chrono && !paused) "" else TIME.find(t.all)?.value ?: dist.orEmpty(),
            chronometerStartWall = if (chrono && !paused) n.`when` else null,
            accent = PINK,
            accent2 = ORANGE,
            metrics = metrics,
            variant = if (paused) "$variant-paused" else variant,
            actions = mapActions(context, n, 3),
            sourcePackage = sbn.packageName,
            contentIntent = n.contentIntent,
        )
    }
}

// ───────────────────────────── Wireless PowerShare ─────────────────────────────

/**
 * Samsung Wireless PowerShare (charging Buds / a watch / a phone on the back of this one).
 * Shown for as long as One UI's PowerShare notification is up.
 */
object PowerShareParser : NotificationParser {
    // One UI 8/9 wording: "Sharing your phone's power · The connected device is being charged."
    private val WORDS = Regex("""wireless power ?shar|powershare|power sharing|sharing your phone|phone's (power|battery)|connected device is being charged|battery shar|kragdeling|krag deel|deel jou foon|reverse (wireless )?charg""", CASE)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val t = NotifText(sbn)
        if (!WORDS.containsMatchIn(t.all)) return null
        if (Regex("""\b(off|turned off|stopped|af)\b""", CASE).containsMatchIn(t.title) && !sbn.isOngoingish) return null
        val sticky = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val level = sticky?.let {
            val l = it.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val sc = it.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && sc > 0) l * 100 / sc else null
        }
        return LiveActivity(
            id = "powershare",
            kind = ActivityKind.POWERSHARE,
            glyph = Glyph.BOLT,
            title = "Wireless PowerShare",
            subtitle = "Charging the device on your back",
            compactTrailing = level?.let { "$it%" } ?: "",
            batteryLevel = level?.div(100f),
            variant = "powershare",
            accent = 0xFF4CD964.toInt(),
            sourcePackage = sbn.packageName,
            contentIntent = sbn.notification.contentIntent,
        )
    }
}

// ───────────────────────────── Flights & transit ─────────────────────────────

/** Any app: boarding passes (gate, boarding time, delays, final call) and "next stop" transit updates. */
object FlightTransitParser : NotificationParser {
    private val GATE = Regex("""\bGate\s?:?\s?([A-Z]?\d{1,3}[A-Z]?)\b""", CASE)
    private val FLIGHT_NO = Regex("""\b([A-Z]{2}|[A-Z]\d|\d[A-Z])\s?(\d{2,4})\b""")
    private val BOARDING = Regex("""board(?:ing)?\D{0,14}(\d{1,2}:\d{2})""", CASE)
    private val URGENT = Regex("""now boarding|final call|gate (?:change|closing)|last call""", CASE)
    private val DELAY = Regex("""delay(?:ed)?(?:\D{0,10}(\d{1,3})\s?min)?""", CASE)
    private val STOP = Regex("""(?:next stop|arriving at|approaching)\s*:?\s*([^.·\n]{2,40})""", CASE)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        if (sbn.isMessaging) return null
        val n = sbn.notification
        val t = NotifText(sbn)
        val gate = GATE.find(t.all)?.groupValues?.get(1)
        val boarding = BOARDING.find(t.all)?.groupValues?.get(1)
        if (gate != null || (boarding != null && FLIGHT_NO.containsMatchIn(t.all))) {
            val flight = FLIGHT_NO.find(t.all)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
            val delay = DELAY.find(t.all)
            val status = when {
                URGENT.containsMatchIn(t.all) -> URGENT.find(t.all)?.value?.replaceFirstChar { it.uppercase() }.orEmpty()
                delay != null -> delay.groupValues[1].takeIf { it.isNotBlank() }?.let { "Delayed $it min" } ?: "Delayed"
                else -> "On time"
            }
            return LiveActivity(
                id = "flight:${sbn.key}",
                kind = ActivityKind.FLIGHT,
                glyph = Glyph.PLANE,
                title = flight?.let { "Flight $it" } ?: t.title.ifBlank { "Your flight" },
                subtitle = status,
                compactTrailing = gate?.let { "Gate $it" } ?: boarding.orEmpty(),
                accent = if (delay != null) ORANGE else CYAN,
                accent2 = BLUE,
                metrics = listOfNotNull(gate?.let { it to "Gate" }, boarding?.let { it to "Boarding" }, (status to "Status")),
                // Ring drains toward boarding time (within the last 2 hours).
                countdownEndElapsed = boarding?.let { b ->
                    val (h, m) = b.split(':').map { it.toInt() }
                    val cal = java.util.Calendar.getInstance()
                    val diff = (h * 60 + m) - (cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE))
                    if (diff in 0..120) SystemClock.elapsedRealtime() + diff * 60_000L else null
                },
                countdownTotalMs = 120 * 60_000L,
                urgent = URGENT.containsMatchIn(t.all),
                actions = mapActions(context, n, 2),
                sourcePackage = sbn.packageName,
                contentIntent = n.contentIntent,
                announceKey = "$gate|$status",
            )
        }
        val stop = STOP.find(t.all)?.groupValues?.get(1)?.trim()
        if (stop != null && sbn.isOngoingish) {
            val eta = Regex("""(\d{1,3})\s?min""", CASE).find(t.all)?.groupValues?.get(1)
            return LiveActivity(
                id = "transit:${sbn.key}",
                kind = ActivityKind.FLIGHT,
                glyph = Glyph.NAV,
                title = "Next: $stop",
                subtitle = t.title.ifBlank { appLabel(context, sbn.packageName) },
                compactTrailing = eta?.let { "$it min" }.orEmpty(),
                accent = CYAN,
                accent2 = GREEN,
                urgent = eta != null && eta.toInt() <= 1,
                sourcePackage = sbn.packageName,
                contentIntent = n.contentIntent,
                announceKey = stop,
            )
        }
        return null
    }
}

// ───────────────────────────── Find My / SmartThings Find ─────────────────────────────



// ───────────────────────────── Live translation ─────────────────────────────

// ───────────────────────────── Rain countdown ─────────────────────────────

// ───────────────────────────── Breaking news ─────────────────────────────

// ───────────────────────────── Notification pop-ups ─────────────────────────────

/**
 * Any normal notification (WhatsApp, Instagram, SMS, email…) pops into the island for a few
 * seconds with the sender's picture, then slips away. Tap it to open the app.
 */
object NotificationPopupParser : NotificationParser {
    private val SKIP_CATEGORIES = setOf(
        Notification.CATEGORY_SYSTEM, Notification.CATEGORY_SERVICE, Notification.CATEGORY_PROGRESS,
        Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_STATUS, Notification.CATEGORY_CALL,
        Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_STOPWATCH,
    )

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val n = sbn.notification
        if (sbn.isOngoingish) return null
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null
        if (n.category in SKIP_CATEGORIES) return null
        if (sbn.packageName == "android" || sbn.packageName == "com.android.systemui") return null
        val t = NotifText(sbn)
        if (t.title.isBlank() && t.text.isBlank()) return null
        val label = appLabel(context, sbn.packageName)
        val avatar = n.getLargeIcon()?.renderBitmap(context, 128)
        val appIcon = n.smallIcon?.let { icon ->
            try { icon.renderBitmap(context.createPackageContext(sbn.packageName, 0), 96) } catch (e: Exception) { null }
        }
        return LiveActivity(
            id = "notif:${sbn.key}",
            kind = ActivityKind.NOTIFICATION,
            glyph = Glyph.CHAT,
            title = t.title.ifBlank { label },
            subtitle = t.body.ifBlank { label },
            compactTrailing = "",
            accent = CYAN,
            accent2 = BLUE,
            art = avatar ?: appIcon,
            artStyle = if (avatar != null) com.day.auraglass.core.orchestrator.ArtStyle.COVER else com.day.auraglass.core.orchestrator.ArtStyle.ICON,
            actions = mapActions(context, n, 2),
            sourcePackage = sbn.packageName,
            contentIntent = n.contentIntent,
            announceKey = "${sbn.key}@${sbn.postTime}",
            autoDismissAtElapsed = SystemClock.elapsedRealtime() + 8_000L,
        )
    }
}

// ───────────────────────────── Home appliances ─────────────────────────────

/**
 * Washer, dryer, dishwasher, oven, air fryer, robot vacuum… from SmartThings, LG ThinQ,
 * Bosch/Siemens Home Connect, Whirlpool, Haier/Candy and any app that says "x min remaining".
 * Shows a live countdown with seconds and the current cycle stage.
 */
object ApplianceParser : NotificationParser {
    val APPS = setOf(
        "com.samsung.android.oneconnect", "com.lgeha.nuts", "com.bshg.homeconnect.android.release",
        "com.whirlpool.android.wpapp", "com.haier.uhome.uplus", "com.candy.hoover.simplyfi", "com.electrolux.ecp.client.sdk.app",
    )
    private val DEVICE = Regex("""washer|washing|dryer|drying|dishwasher|oven|air ?fryer|microwave|robot|vacuum|bespoke|laundry|cooktop|fridge|kettle|coffee|wasmasjien|droër|skottelgoed""", CASE)
    private val STAGE = Regex("""\b(wash(?:ing)?|rinse|rinsing|spin(?:ning)?|dry(?:ing)?|cool(?:ing)?|preheat(?:ing)?|cook(?:ing)?|baking|clean(?:ing)?|steam(?:ing)?|soak(?:ing)?|delay(?:ed)? start)\b""", CASE)
    /** Programme / cycle names (Samsung, LG, Bosch wording + Afrikaans). */
    private val CYCLE = Regex("""\b(cotton|eco ?40-60|eco|quick ?wash|super ?speed|quick|synthetics?|mixed(?: load)?|wool|delicates?|bedding|towels?|baby ?care|denim|shirts?|sportswear|outdoor|intensive|daily ?wash|drum clean|air ?wash|bubble soak|rinse ?\+ ?spin|spin only|hygiene steam|steam|allergy care|auto|normal|heavy|express|katoen|wol|sinteties)\b""", CASE)
    private val STATUS = Regex("""\b(pre-?wash(?:ing)?|wash(?:ing)?|rinse|rinsing|spin(?:ning)?|dry(?:ing)?|cool(?:ing)?(?: down)?|anti-?crease|preheat(?:ing)?|cook(?:ing)?|baking|clean(?:ing)?|soak(?:ing)?|weighing|heating|paused|delay(?:ed)? start|finished|almost done|ready|was|spoel|draai|droog)\b""", CASE)
    private val LEFTWORD = """(?=\s*(?:left|remaining|to go|rem|oor))"""
    private val HMS = Regex("""\b(\d{1,2}):(\d{2}):(\d{2})\b$LEFTWORD""", CASE)
    private val CLOCK = Regex("""\b(\d{1,2}):(\d{2})\b$LEFTWORD""", CASE)
    private val HM = Regex("""(?:(\d{1,2})\s*(?:h|hr|hrs|hours?|u|uur))?\s*(\d{1,3})\s*(?:m|min|mins|minutes|minute)\b""", CASE)
    private val ENDS = Regex("""(?:ends?|finish(?:es)?|done|klaar)\s*(?:at|om)?\s*(\d{1,2}):(\d{2})""", CASE)
    private val DONE = Regex("""finished|complete|done|ended|klaar|voltooi""", CASE)
    private val REMAIN = Regex("remain|left|to go|finish|end|oor", CASE)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        if (sbn.isMessaging) return null
        val t = NotifText(sbn)
        val known = sbn.packageName in APPS
        var all = t.all
        val n = sbn.notification
        var chronoEnd: Long? = null
        // SmartThings & co. often draw their own card: read the text off the layout itself.
        if (known && (!DEVICE.containsMatchIn(all) || (HMS.find(all) == null && CLOCK.find(all) == null && HM.find(all) == null))) {
            RemoteViewsReader.read(context, sbn)?.let { f ->
                all = (all + "  " + f.texts.joinToString("  ")).trim()
                when {
                    f.countDown && f.chronoBase != null -> chronoEnd = f.chronoBase
                    f.chronoBase != null && f.chronoBase > SystemClock.elapsedRealtime() -> chronoEnd = f.chronoBase
                    f.chronoText != null -> all += "  " + f.chronoText + " left"
                }
            }
        }
        if (!known && !DEVICE.containsMatchIn(all)) return null
        if (!known && !REMAIN.containsMatchIn(all)) return null
        val lower = all.lowercase(Locale.US)
        val done = DONE.containsMatchIn(all) && !Regex("remaining|left|oor", CASE).containsMatchIn(all)

        val now = SystemClock.elapsedRealtime()
        val end: Long? = chronoEnd
            ?: HMS.find(all)?.let { now + ((it.groupValues[1].toLong() * 60 + it.groupValues[2].toLong()) * 60 + it.groupValues[3].toLong()) * 1000L }
            ?: CLOCK.find(all)?.let { now + (it.groupValues[1].toLong() * 60 + it.groupValues[2].toLong()) * 60_000L }   // "00:04 left" = h:mm
            ?: ENDS.find(all)?.let { m ->
                val cal = java.util.Calendar.getInstance()
                val target = (cal.clone() as java.util.Calendar).apply {
                    set(java.util.Calendar.HOUR_OF_DAY, m.groupValues[1].toInt()); set(java.util.Calendar.MINUTE, m.groupValues[2].toInt()); set(java.util.Calendar.SECOND, 0)
                    if (before(cal)) add(java.util.Calendar.DAY_OF_YEAR, 1)
                }
                now + (target.timeInMillis - cal.timeInMillis)
            }
            ?: HM.find(all)?.takeIf { REMAIN.containsMatchIn(all) }
                ?.let { now + ((it.groupValues[1].toLongOrNull() ?: 0L) * 60 + it.groupValues[2].toLong()) * 60_000L }
        if (end == null && !done && !sbn.isOngoingish && !known) return null
        if (!known && end == null) return null              // other apps: only with a real remaining time
        if (known && end == null && !done && !DEVICE.containsMatchIn(all)) return null

        // "Washer - Kitchen" → device "Washer", room "Kitchen".
        // Status and programme often live only in the app's own card layouts: read every text.
        val extra = if (known) runCatching { RemoteViewsReader.allTexts(context, sbn) }.getOrDefault(emptyList()) else emptyList()
        val everything = (all + "  " + extra.joinToString("  "))
        val named = (listOf(t.text, t.title) + t.live + extra).firstOrNull { DEVICE.containsMatchIn(it) && " - " in it }
        val device = named?.substringBefore(" - ")?.trim()
            ?: DEVICE.find(all)?.value?.replaceFirstChar { it.uppercase() } ?: appLabel(context, sbn.packageName)
        val room = named?.substringAfter(" - ", "")?.trim().orEmpty()
        val stage = (STATUS.find(everything) ?: STAGE.find(everything))?.value?.let { s0 ->
            when (s0.lowercase(Locale.US)) {
                "wash", "was" -> "Washing"; "rinse", "spoel" -> "Rinsing"; "spin", "draai" -> "Spinning"
                "dry", "droog" -> "Drying"; "cool" -> "Cooling"; "soak" -> "Soaking"; "prewash", "pre-wash" -> "Pre-wash"
                else -> s0.replaceFirstChar { it.uppercase() }
            }
        }
        val cycle = CYCLE.find(everything)?.value?.split(' ')?.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        val progress = n.progressFraction() ?: SamsungLive.progress(sbn)
        val remaining = end?.let { (it - now).coerceAtLeast(0L) }
        val total = if (remaining != null && progress != null && progress < 0.99f) (remaining / (1f - progress)).toLong() else null
        return LiveActivity(
            id = "appliance:${sbn.key}",
            kind = ActivityKind.APPLIANCE,
            glyph = Glyph.WASHER,
            title = if (done) "$device finished" else device,
            subtitle = listOf(stage.orEmpty(), cycle.orEmpty(), room, if (done) "Done" else "").filter { it.isNotBlank() }.distinct().joinToString(" · ")
                .ifBlank { appLabel(context, sbn.packageName) },
            compactTrailing = if (done) "Done" else if (end == null) (stage ?: "Running") else "",
            countdownEndElapsed = if (done) null else end,
            countdownTotalMs = total,
            progress = if (done) 1f else progress,
            accent = CYAN,
            accent2 = BLUE,
            actions = mapActions(context, n, 2),
            sourcePackage = sbn.packageName,
            contentIntent = n.contentIntent,
            autoDismissAtElapsed = if (done) now + 60_000L else end?.plus(10 * 60_000L),
        )
    }
}

// ───────────────────────────── Screen & voice recording ─────────────────────────────

/** Screen recorder / Voice Recorder / call recorder: red dot + live elapsed time, like iOS. */
object RecordingParser : NotificationParser {
    private val WORDS = Regex("""record|opneem|rec\b""", CASE)

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        if (!sbn.isOngoingish || sbn.isMessaging) return null
        val t = NotifText(sbn)
        val pkg = sbn.packageName.lowercase(Locale.US)
        val recorderApp = "voicenote" in pkg || "recorder" in pkg || "screenrecord" in pkg || "smartcapture" in pkg
        if (!recorderApp && !WORDS.containsMatchIn(t.all)) return null
        // Standby notices ("Ready to record calls", "The recorder is connected") aren't recording.
        if (Regex("""\bready\b|\bgereed\b|connected|waiting|standby|will record|tap to (start|record)""", CASE).containsMatchIn(t.all) &&
            !Regex("""recording now|is recording|\b\d{1,2}:\d{2}\b""", CASE).containsMatchIn(t.all)) return null
        val n = sbn.notification
        val e = n.extras
        val paused = Regex("paused|gepouseer", CASE).containsMatchIn(t.all)
        val chrono = e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && n.`when` > 0L
        val screen = "screen" in pkg || "smartcapture" in pkg || Regex("screen|skerm", CASE).containsMatchIn(t.all)
        // One UI's recorder puts the running time in the text ("00:09") instead of a chronometer.
        val shown = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""").find(t.text)?.value
        return LiveActivity(
            id = "rec:${sbn.key}",
            kind = ActivityKind.RECORDING,
            glyph = Glyph.RECORD,
            title = if (screen) "Screen recording" else "Recording",
            subtitle = if (paused) "Paused" else appLabel(context, sbn.packageName),
            compactTrailing = if (paused) "Paused" else if (chrono) "" else shown ?: "REC",
            chronometerStartWall = if (chrono && !paused) n.`when` else null,
            accent = RED,
            accent2 = RED,
            equalizer = false,
            actions = mapActions(context, n, 3),
            sourcePackage = sbn.packageName,
            contentIntent = n.contentIntent,
        )
    }
}

// ───────────────────────────── Downloads, installs & updates ─────────────────────────────

/**
 * Anything with a progress bar that moves data: Play Store installs, Chrome / Samsung Internet /
 * Google downloads, Galaxy Store, One UI software updates, Drive / Photos uploads, backups…
 * The island shows the app's icon, a live bar and the percentage; at the end it plays a tick.
 */
object DownloadParser : NotificationParser {
    private val APPS = setOf(
        "com.android.vending", "com.android.chrome", "com.chrome.beta", "com.google.android.googlequicksearchbox",
        "com.android.providers.downloads", "com.android.providers.downloads.ui", "com.sec.android.app.samsungapps",
        "com.wssyncmldm", "com.sec.android.soagent", "com.samsung.android.app.updatecenter", "com.google.android.gms",
        "com.sec.android.app.sbrowser", "com.sec.android.app.myfiles", "com.google.android.apps.docs",
        "com.google.android.apps.photos", "com.whatsapp", "com.android.dynsystem", "org.mozilla.firefox",
        "com.microsoft.emmx", "com.brave.browser", "com.opera.browser", "com.google.android.youtube",
        "com.spotify.music", "com.netflix.mediaclient", "com.samsung.android.scloud", "com.sec.android.easyMover",
        "com.google.android.apps.youtube.music", "com.dropbox.android", "com.microsoft.skydrive",
        "com.samsung.android.app.sharelive", "com.samsung.android.allshare.service.fileshare",
    )
    private val WORDS = Regex("""download|install|updat|upload|backing up|back ?up|restor|sync|copying|moving|transferr|saving|export|sending|receiving|sharing|share|aflaai|installeer|opdateer|oplaai|rugsteun""", CASE)
    private val UP = Regex("""upload|backing up|back ?up|oplaai|rugsteun""", CASE)
    private val SHARE_APPS = setOf(
        "com.samsung.android.app.sharelive", "com.samsung.android.allshare.service.fileshare",
        "com.samsung.android.privateshare", "com.samsung.android.mobileservice",
    )
    private val SHARE_WORDS = Regex("""quick share|nearby share|sending|receiving|transfer""", CASE)
    private val SEND = Regex("""sending|sharing|stuur""", CASE)
    private val RECEIVE = Regex("""receiving|ontvang""", CASE)
    private val INSTALL = Regex("""install|installeer""", CASE)
    private val UPDATE = Regex("""updat|opdateer""", CASE)
    private val DONE = Regex("""complete|completed|downloaded|installed|finished|updated|uploaded|backed up|sent|received|done|voltooi|klaar|afgelaai""", CASE)
    /** Small fixed-size LRU of app icons (128 px each), so memory stays flat over days. */
    private val icons = object : java.util.LinkedHashMap<String, android.graphics.Bitmap?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, android.graphics.Bitmap?>?) = size > 24
    }
    /** Packages with a download in flight and when they were last seen. */
    private val active = HashMap<String, Long>()

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        if (sbn.isMessaging) return null
        val n = sbn.notification
        if (n.category == Notification.CATEGORY_CALL || n.category == Notification.CATEGORY_NAVIGATION) return null
        val t = NotifText(sbn)
        val pkg = sbn.packageName
        val known = pkg in APPS
        val max = n.extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val indeterminate = n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
        val live = SamsungLive.progress(sbn)
        // Quick Share (incl. AirDrop-style sends) posts One UI live notifications: progress lives in extras,
        // sometimes with no bar at all while it connects.
        val share = pkg in SHARE_APPS || (pkg == "com.google.android.gms" && SHARE_WORDS.containsMatchIn(t.all))
        val hasBar = max > 0 || indeterminate || live != null || (share && sbn.isOngoingish)
        val now = SystemClock.elapsedRealtime()
        if (!hasBar) {
            // "Download complete" / "Installed" right after a download from the same app.
            val recent = active[pkg]?.let { now - it < 120_000L } == true
            if (recent && DONE.containsMatchIn(t.all) && !sbn.isOngoingish) {
                active.remove(pkg)
                return build(context, sbn, t, fraction = 1f, done = true)
            }
            return null
        }
        if (!known && !WORDS.containsMatchIn(t.all)) return null
        active[pkg] = now
        val fraction = n.progressFraction() ?: live
        return build(context, sbn, t, fraction, done = false)
    }

    private fun build(context: Context, sbn: StatusBarNotification, t: NotifText, fraction: Float?, done: Boolean): LiveActivity {
        val pkg = sbn.packageName
        val label = appLabel(context, pkg)
        val verb = when {
            SEND.containsMatchIn(t.all) -> "Sending"
            RECEIVE.containsMatchIn(t.all) -> "Receiving"
            UP.containsMatchIn(t.all) -> "Uploading"
            INSTALL.containsMatchIn(t.all) -> "Installing"
            UPDATE.containsMatchIn(t.all) -> "Updating"
            else -> "Downloading"
        }
        val pct = fraction?.let { (it * 100).toInt() }
        val n = sbn.notification
        return LiveActivity(
            id = "dl:${sbn.key}",
            kind = ActivityKind.DOWNLOAD,
            glyph = Glyph.DOWNLOAD,
            title = t.title.ifBlank { label },
            subtitle = if (done) "Done" else listOf(verb, t.text.takeIf { it.isNotBlank() && it != t.title } ?: label)
                .joinToString(" · "),
            compactTrailing = if (done) "" else pct?.let { "$it%" } ?: "",
            progress = if (done) 1f else fraction,
            variant = if (done) "done" else if (fraction == null) "busy" else "",
            art = appIconOf(context, pkg),
            artStyle = com.day.auraglass.core.orchestrator.ArtStyle.COVER,
            accent = 0xFFFFFFFF.toInt(),
            accent2 = 0xFFFFFFFF.toInt(),
            actions = if (done) emptyList() else mapActions(context, n, 2),
            sourcePackage = pkg,
            contentIntent = n.contentIntent,
            autoDismissAtElapsed = if (done) SystemClock.elapsedRealtime() + 3_500L else null,
        )
    }

    /** Turn a vanishing download into its finished state (tick + full bar), shown briefly. */
    fun finished(a: LiveActivity): LiveActivity = a.copy(
        progress = 1f, compactTrailing = "", variant = "done", subtitle = "Done", actions = emptyList(),
        autoDismissAtElapsed = SystemClock.elapsedRealtime() + 3_500L,
    )

    fun appIconOf(context: Context, pkg: String): android.graphics.Bitmap? = icons.getOrPut(pkg) {
        try {
            val d = context.packageManager.getApplicationIcon(pkg)
            val size = 128
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            d.setBounds(0, 0, size, size)
            d.draw(c)
            bmp
        } catch (e: Exception) {
            null
        }
    }
}

/** Samsung Wallet / Google Wallet / bank app payment notifications → card + tick + amount. */
object PaymentParser : NotificationParser {
    private val WALLETS = setOf(
        "com.samsung.android.spay", "com.samsung.android.samsungpay.gear", "com.google.android.apps.walletnfcrel",
        "com.google.android.gms",
    )
    private val BANK = Regex("""fnb|capitec|absa|nedbank|standardbank|sbsa|discovery|tyme|investec|bankzero|african ?bank|paypal|revolut|wise""", setOf(RegexOption.IGNORE_CASE))
    private val PAID = Regex("""paid|payment|purchase|spent|transaction|tap to pay|approved|betaal|aankoop|transaksie""", setOf(RegexOption.IGNORE_CASE))
    private val AMOUNT = Regex("""(?:R|ZAR|\$|€|£)\s?\d[\d\s,]*(?:[.,]\d{2})?""")

    override fun parse(context: Context, sbn: StatusBarNotification): LiveActivity? {
        val pkg = sbn.packageName
        val wallet = pkg in WALLETS
        if (!wallet && !BANK.containsMatchIn(pkg)) return null
        if (sbn.isOngoingish) return null
        val t = NotifText(sbn)
        if (!PAID.containsMatchIn(t.all)) return null
        val amount = AMOUNT.find(t.all)?.value?.trim()?.replace(Regex("""\s+"""), " ")
        if (amount == null && !wallet) return null
        val now = SystemClock.elapsedRealtime()
        val label = appLabel(context, pkg)
        return LiveActivity(
            id = "pay:${sbn.key}",
            kind = ActivityKind.PAYMENT,
            glyph = Glyph.CARD,
            title = amount ?: "Payment",
            subtitle = t.title.ifBlank { label },
            compactTrailing = amount ?: "",
            variant = "pay",
            announceKey = "pay:$now",
            accent = 0xFFFFFFFF.toInt(),
            sourcePackage = pkg,
            contentIntent = sbn.notification.contentIntent,
            autoDismissAtElapsed = now + 6_000L,
        )
    }
}
