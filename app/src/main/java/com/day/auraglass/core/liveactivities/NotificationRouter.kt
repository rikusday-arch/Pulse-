package com.day.auraglass.core.liveactivities

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.LiveActivity

fun interface NotificationParser {
    fun parse(context: Context, sbn: StatusBarNotification): LiveActivity?
}

/**
 * Routes every posted notification through the adapter chain; the first parser that
 * recognises it owns it. Notification key → activity id is tracked so updates replace
 * and removals clear the right activity.
 */
class NotificationRouter(context: Context, private val orchestrator: ActivityOrchestrator) {
    private val app = context.applicationContext
    private val parsers: List<NotificationParser> = listOf(
        CallParser,
        PaymentParser,
        PowerShareParser,
        NavigationParser,
        AlarmParser,
        TimerParser,
        RecordingParser,
        WorkoutParser,
        ApplianceParser,
        RideshareDeliveryParser,
        SportsParser,
        FlightTransitParser,
        DownloadParser,
    )
    private val keyToId = HashMap<String, String>()

    fun onPosted(sbn: StatusBarNotification, importance: Int = android.app.NotificationManager.IMPORTANCE_DEFAULT) {
        if (sbn.packageName == app.packageName) return
        val n = sbn.notification
        // Media sessions come from MediaAdapter (richer data) — except call apps that also expose one.
        if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) && n.category != Notification.CATEGORY_CALL) return

        // Group summaries just repeat their children: parsing them would duplicate the activity.
        val summary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val parsed = if (summary) null else parsers.firstNotNullOfOrNull { parser ->
            try { parser.parse(app, sbn) } catch (e: RuntimeException) { null }
        } ?: if (!summary && importance >= android.app.NotificationManager.IMPORTANCE_DEFAULT) {
            try { NotificationPopupParser.parse(app, sbn) } catch (e: RuntimeException) { null }
        } else {
            null
        }
        val previous = keyToId[sbn.key]
        if (parsed == null) {
            if (previous != null) {
                keyToId.remove(sbn.key)
                orchestrator.remove(previous)
            }
            return
        }
        if (previous != null && previous != parsed.id) orchestrator.remove(previous)
        keyToId[sbn.key] = parsed.id
        orchestrator.upsert(parsed)
    }

    /** What would Pulse make of this notification? (no side effects) */
    fun dryRun(sbn: StatusBarNotification, importance: Int): Pair<String, LiveActivity?> {
        if (sbn.packageName == app.packageName) return "own notification" to null
        val n = sbn.notification
        if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) && n.category != Notification.CATEGORY_CALL) return "media session (MediaAdapter)" to null
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return "group summary — skipped" to null
        for (p in parsers) {
            val r = try { p.parse(app, sbn) } catch (e: RuntimeException) { return "${p.javaClass.simpleName} crashed: ${e.message}" to null }
            if (r != null) return p.javaClass.simpleName to r
        }
        if (importance >= android.app.NotificationManager.IMPORTANCE_DEFAULT) {
            val r = try { NotificationPopupParser.parse(app, sbn) } catch (e: RuntimeException) { null }
            if (r != null) return "NotificationPopupParser" to r
        }
        return "no parser matched" to null
    }

    fun onRemoved(sbn: StatusBarNotification) {
        val id = keyToId.remove(sbn.key) ?: return
        if (keyToId.containsValue(id)) return          // another notification still feeds this activity
        TimerParser.forget(id)
        // A download that disappears near the end finished: play the tick instead of vanishing.
        val dl = orchestrator.get(id)
        if (dl != null && dl.kind == com.day.auraglass.core.orchestrator.ActivityKind.DOWNLOAD &&
            dl.variant != "done" && (dl.progress ?: 0f) >= 0.8f
        ) {
            orchestrator.upsert(DownloadParser.finished(dl))
            return
        }
        orchestrator.remove(id)
    }

    fun clear() {
        keyToId.values.forEach { orchestrator.remove(it) }
        keyToId.clear()
    }
}
