package com.day.auraglass.core.liveactivities

import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.ReadRecordsRequestUsingFilters
import android.health.connect.ReadRecordsResponse
import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.DistanceRecord
import android.health.connect.datatypes.ExerciseSessionRecord
import android.health.connect.datatypes.ExerciseSessionType
import android.health.connect.datatypes.HeartRateRecord
import android.health.connect.datatypes.TotalCaloriesBurnedRecord
import android.os.OutcomeReceiver
import android.os.SystemClock
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.LiveActivity
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

/**
 * Galaxy Watch workouts, read from Health Connect after Samsung Health syncs them to the phone.
 * Samsung keeps the live data inside its own app, so this is the finished workout's summary:
 * "Run · 32 min · 4.1 km · avg 148 bpm", shown in the island for a little while.
 */
object HealthWorkouts {
    val PERMISSIONS = arrayOf(
        "android.permission.health.READ_EXERCISE",
        "android.permission.health.READ_HEART_RATE",
        "android.permission.health.READ_DISTANCE",
        "android.permission.health.READ_TOTAL_CALORIES_BURNED",
        "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND",
    )
    private const val PREFS = "pulse_health"
    private const val SHOW_MS = 45_000L

    fun granted(context: Context): Boolean =
        context.checkSelfPermission(PERMISSIONS[0]) == PackageManager.PERMISSION_GRANTED

    /** Look for workouts that ended in the last 20 minutes and haven't been shown yet. */
    fun check(context: Context, orchestrator: ActivityOrchestrator) {
        if (!granted(context)) return
        val app = context.applicationContext
        val hc = app.getSystemService(HealthConnectManager::class.java) ?: return
        val now = Instant.now()
        val range = TimeInstantRangeFilter.Builder().setStartTime(now.minus(Duration.ofHours(3))).setEndTime(now).build()
        val req = ReadRecordsRequestUsingFilters.Builder(ExerciseSessionRecord::class.java).setTimeRangeFilter(range).setPageSize(10).build()
        hc.readRecords(req, app.mainExecutor, object : OutcomeReceiver<ReadRecordsResponse<ExerciseSessionRecord>, HealthConnectException> {
            override fun onResult(r: ReadRecordsResponse<ExerciseSessionRecord>) {
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val shown = prefs.getStringSet("shown", emptySet()).orEmpty()
                val fresh = r.records
                    .filter { Duration.between(it.endTime, now).toMinutes() in 0..20 }
                    .filter { it.metadata.id !in shown }
                    .maxByOrNull { it.endTime } ?: return
                prefs.edit().putStringSet("shown", (shown + fresh.metadata.id).toList().takeLast(30).toSet()).apply()
                summarise(app, hc, fresh, orchestrator)
            }

            override fun onError(e: HealthConnectException) = Unit
        })
    }

    private fun summarise(app: Context, hc: HealthConnectManager, s: ExerciseSessionRecord, orchestrator: ActivityOrchestrator) {
        val range = TimeInstantRangeFilter.Builder().setStartTime(s.startTime).setEndTime(s.endTime).build()
        val mins = Duration.between(s.startTime, s.endTime).toMinutes()
        val (name, variant) = sport(s.exerciseType)
        var bpm: Int? = null
        var km: Double? = null
        var kcal: Int? = null
        var pending = 3
        fun publish() {
            if (--pending > 0) return
            val parts = listOfNotNull(
                "$mins min",
                km?.takeIf { it > 0.05 }?.let { String.format(java.util.Locale.US, "%.1f km", it) },
                bpm?.let { "avg $it bpm" },
            )
            orchestrator.upsert(
                LiveActivity(
                    id = "watch-workout",
                    kind = ActivityKind.WORKOUT,
                    glyph = Glyph.WATCH,
                    title = "$name done",
                    subtitle = parts.joinToString(" · "),
                    compactLeading = bpm?.let { "♥ $it" }.orEmpty(),
                    compactTrailing = "$mins min",
                    metrics = listOfNotNull(
                        "$mins min" to "Time",
                        km?.takeIf { it > 0.05 }?.let { String.format(java.util.Locale.US, "%.1f", it) to "km" },
                        bpm?.let { "$it" to "Avg BPM" },
                        kcal?.let { "$it" to "kcal" },
                    ),
                    variant = variant,
                    accent = 0xFFFF375F.toInt(),
                    announceKey = "hc:${s.metadata.id}",
                    autoDismissAtElapsed = SystemClock.elapsedRealtime() + SHOW_MS,
                ),
            )
        }
        hc.readRecords(
            ReadRecordsRequestUsingFilters.Builder(HeartRateRecord::class.java).setTimeRangeFilter(range).build(), app.mainExecutor,
            object : OutcomeReceiver<ReadRecordsResponse<HeartRateRecord>, HealthConnectException> {
                override fun onResult(r: ReadRecordsResponse<HeartRateRecord>) {
                    val samples = r.records.flatMap { it.samples }.map { it.beatsPerMinute }
                    if (samples.isNotEmpty()) bpm = samples.average().roundToInt()
                    publish()
                }
                override fun onError(e: HealthConnectException) = publish()
            },
        )
        hc.readRecords(
            ReadRecordsRequestUsingFilters.Builder(DistanceRecord::class.java).setTimeRangeFilter(range).build(), app.mainExecutor,
            object : OutcomeReceiver<ReadRecordsResponse<DistanceRecord>, HealthConnectException> {
                override fun onResult(r: ReadRecordsResponse<DistanceRecord>) {
                    val m = r.records.sumOf { it.distance.inMeters }
                    if (m > 0) km = m / 1000.0
                    publish()
                }
                override fun onError(e: HealthConnectException) = publish()
            },
        )
        hc.readRecords(
            ReadRecordsRequestUsingFilters.Builder(TotalCaloriesBurnedRecord::class.java).setTimeRangeFilter(range).build(), app.mainExecutor,
            object : OutcomeReceiver<ReadRecordsResponse<TotalCaloriesBurnedRecord>, HealthConnectException> {
                override fun onResult(r: ReadRecordsResponse<TotalCaloriesBurnedRecord>) {
                    val c = r.records.sumOf { it.energy.inCalories } / 1000.0
                    if (c > 1) kcal = c.roundToInt()
                    publish()
                }
                override fun onError(e: HealthConnectException) = publish()
            },
        )
    }

    private fun sport(type: Int): Pair<String, String> = when (type) {
        ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING -> "Run" to "run"
        ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING_TREADMILL -> "Treadmill run" to "treadmill"
        ExerciseSessionType.EXERCISE_SESSION_TYPE_WALKING -> "Walk" to "walk"
        ExerciseSessionType.EXERCISE_SESSION_TYPE_HIKING -> "Hike" to "hike"
        ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING, ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING_STATIONARY -> "Ride" to "cycle"
        ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_POOL, ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_OPEN_WATER -> "Swim" to "swim"
        ExerciseSessionType.EXERCISE_SESSION_TYPE_ROWING, ExerciseSessionType.EXERCISE_SESSION_TYPE_ROWING_MACHINE -> "Row" to "row"
        ExerciseSessionType.EXERCISE_SESSION_TYPE_STRENGTH_TRAINING -> "Strength" to "weights"
        ExerciseSessionType.EXERCISE_SESSION_TYPE_YOGA -> "Yoga" to "yoga"
        ExerciseSessionType.EXERCISE_SESSION_TYPE_ELLIPTICAL -> "Elliptical" to "elliptical"
        else -> "Workout" to "other"
    }
}
