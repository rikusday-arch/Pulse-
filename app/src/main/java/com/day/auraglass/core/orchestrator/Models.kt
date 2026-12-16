package com.day.auraglass.core.orchestrator

import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import com.day.auraglass.core.graphics.Glyph

/** Default hierarchy (user-reorderable in Studio). Higher = wins the main pill. */
enum class ActivityKind(val defaultRank: Int, val label: String) {
    INCOMING_CALL(100, "Incoming call"),
    LOCK(96, "Lock screen padlock"),
    ACTIVE_CALL(90, "Active call"),
    ALARM(99, "Alarm ringing"),
    CAST(72, "Smart View & screen casting"),
    POWERSHARE(24, "Wireless PowerShare"),
    PAYMENT(88, "Payments (Samsung Wallet, Google Wallet, banks)"),
    NOTIFICATION(85, "Notification pop-ups"),
    SYSTEM_EVENT(84, "Ringer, Bluetooth & battery alerts"),
    FLASHLIGHT(83, "Flashlight"),
    RECORDING(82, "Screen & voice recording"),
    NAVIGATION(70, "Navigation"),
    RIDESHARE(68, "Rideshare"),
    FLIGHT(66, "Flights & transit"),
    TIMER(62, "Timers"),
    SPORTS(50, "Live sports"),
    DELIVERY(48, "Food delivery"),
    WORKOUT(46, "Workouts"),
    APPLIANCE(52, "Home appliances"),
    DOWNLOAD(56, "Downloads, installs & updates"),
    MEDIA(40, "Media"),
    CHARGING(20, "Charging"),
    ACCESSORY(30, "Magnetic accessories (cooler)"),
}

/** Rank an urgent moment is lifted to (timer < 10 s, turn now, driver here). Calls stay above it. */
const val URGENT_RANK = 80

enum class ArtStyle { COVER, ICON }

class IslandAction(
    val key: String,
    val glyph: Glyph,
    val label: String,
    val tint: Int = Color.WHITE,
    val background: Int = 0x33FFFFFF,
    val perform: () -> Unit,
)

class SeekInfo(
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
    val sampledAtElapsed: Long,
    val seekTo: (Long) -> Unit,
) {
    fun positionAt(nowElapsed: Long): Long =
        (positionMs + ((nowElapsed - sampledAtElapsed) * speed).toLong()).coerceIn(0L, durationMs)
}

data class LiveActivity(
    val id: String,
    val kind: ActivityKind,
    val glyph: Glyph,
    val title: String,
    val subtitle: String = "",
    val compactLeading: String = "",
    val compactTrailing: String = "",
    val progress: Float? = null,
    val segments: Int = 0,
    val accent: Int = 0,                 // 0 = use Monet
    val accent2: Int = 0,
    val art: Bitmap? = null,
    val artStyle: ArtStyle = ArtStyle.COVER,
    val actions: List<IslandAction> = emptyList(),
    val urgent: Boolean = false,
    val pinned: Boolean = false,
    val countdownEndElapsed: Long? = null,
    val countdownTotalMs: Long? = null,
    val chronometerStartWall: Long? = null,
    val seek: SeekInfo? = null,
    val equalizer: Boolean = false,
    val batteryLevel: Float? = null,
    /** Value → label columns in the expanded card (pace, heart rate, gate, download speed…). */
    val metrics: List<Pair<String, String>> = emptyList(),
    val sourcePackage: String? = null,
    val contentIntent: PendingIntent? = null,
    /** A new non-null value briefly auto-expands the island (goal scored, charger plugged in…). */
    val announceKey: String? = null,
    val autoDismissAtElapsed: Long? = null,
    val since: Long = SystemClock.elapsedRealtime(),
    /** Removed as soon as the island collapses (quick controls). */
    val ephemeral: Boolean = false,
    /** Free-form style variant for special cards, e.g. "wired" / "wireless" charging. */
    val variant: String = "",
    /** Opens briefly even when auto-expand is off (plug-in charging animation). */
    val forceAnnounce: Boolean = false,
)
