package com.day.auraglass.core.liveactivities

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.MediaRouter2
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.day.auraglass.core.graphics.Glyph
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.core.orchestrator.IslandAction
import com.day.auraglass.core.orchestrator.LiveActivity
import com.day.auraglass.core.orchestrator.SeekInfo

/**
 * Media Live Activity: every active MediaSession (Spotify, YouTube Music, Samsung Music…),
 * with album-art aurora, live equalizer, scrub bar, transport controls and the system
 * audio output switcher (Galaxy Buds / phone / Bluetooth, Android 14+).
 * Needs Notification access (that is what unlocks MediaSessionManager for third-party apps).
 */
class MediaAdapter(
    context: Context,
    private val listenerComponent: ComponentName,
    private val orchestrator: ActivityOrchestrator,
) {
    private val app = context.applicationContext
    private val sessions = app.getSystemService(MediaSessionManager::class.java)!!
    private val handler = Handler(Looper.getMainLooper())
    private val tracked = HashMap<MediaSession.Token, Tracked>()
    private val palettes = HashMap<String, Pair<Bitmap, Pair<Int, Int>?>>()
    private var started = false

    private inner class Tracked(val controller: MediaController) : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish(controller)
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish(controller)
        override fun onSessionDestroyed() = untrack(controller.sessionToken)
    }

    private val activeListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        sync(controllers.orEmpty())
    }

    fun start() {
        if (started) return
        try {
            sessions.addOnActiveSessionsChangedListener(activeListener, listenerComponent, handler)
            started = true
            sync(sessions.getActiveSessions(listenerComponent))
        } catch (e: SecurityException) {
            started = false   // notification access not granted yet
        }
    }

    fun stop() {
        if (started) runCatching { sessions.removeOnActiveSessionsChangedListener(activeListener) }
        started = false
        tracked.values.forEach { it.controller.unregisterCallback(it) }
        tracked.clear()
        palettes.clear()
        orchestrator.removeWhere { it.id.startsWith(PREFIX) }
    }

    private fun sync(controllers: List<MediaController>) {
        val tokens = controllers.map { it.sessionToken }.toSet()
        tracked.keys.filter { it !in tokens }.forEach { untrack(it) }
        for (c in controllers) {
            if (!tracked.containsKey(c.sessionToken)) {
                val t = Tracked(c)
                tracked[c.sessionToken] = t
                c.registerCallback(t, handler)
            }
            publish(c)
        }
    }

    private fun untrack(token: MediaSession.Token) {
        val t = tracked.remove(token) ?: return
        t.controller.unregisterCallback(t)
        val pkg = t.controller.packageName
        val sibling = tracked.values.firstOrNull { it.controller.packageName == pkg }
        if (sibling != null) publish(sibling.controller) else orchestrator.remove(PREFIX + pkg)
    }

    /** When each app was last seen actually playing, and when it was paused. */
    private val lastPlaying = HashMap<String, Long>()
    private val pausedAt = HashMap<String, Long>()

    private fun publish(c: MediaController) {
        val pkg = c.packageName
        val id = PREFIX + pkg
        val st = c.playbackState
        val md = c.metadata
        val playing = st?.state == PlaybackState.STATE_PLAYING || st?.state == PlaybackState.STATE_BUFFERING
        val paused = st?.state == PlaybackState.STATE_PAUSED
        if (md == null || st == null || (!playing && !paused)) {
            orchestrator.remove(id)
            return
        }
        // Spotify & co. re-announce a paused session on every unlock. A paused song only shows
        // if it was really playing moments ago, and hides on the clock of the actual pause.
        val now = SystemClock.elapsedRealtime()
        if (playing) {
            lastPlaying[pkg] = now
            pausedAt.remove(pkg)
        } else {
            val played = lastPlaying[pkg]
            if (played == null || now - played > PAUSED_TTL_MS) {
                orchestrator.remove(id)
                return
            }
            if (pausedAt[pkg] == null) pausedAt[pkg] = now
        }

        val label = appLabel(app, pkg)
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf { it.isNotBlank() }
            ?: label
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.takeIf { it.isNotBlank() }
            ?: label
        val art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val colors = paletteFor(pkg, art)
        val duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val mask = st.actions
        val controls = c.transportControls

        val actions = buildList {
            if ((mask and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L) {
                add(IslandAction("prev", Glyph.PREV, "Previous") { controls.skipToPrevious() })
            }
            if (playing) {
                add(IslandAction("pause", Glyph.PAUSE, "Pause", background = 0x40FFFFFF) { controls.pause() })
            } else {
                add(IslandAction("play", Glyph.PLAY, "Play", background = 0x40FFFFFF) { controls.play() })
            }
            if ((mask and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L) {
                add(IslandAction("next", Glyph.NEXT, "Next") { controls.skipToNext() })
            }
            if (Build.VERSION.SDK_INT >= 34) {
                add(IslandAction("output", Glyph.OUTPUT, "Audio output") { showOutputSwitcher() })
            }
        }

        val seek = if (duration > 0 && (mask and PlaybackState.ACTION_SEEK_TO) != 0L) {
            SeekInfo(
                positionMs = st.position,
                durationMs = duration,
                speed = if (playing) st.playbackSpeed else 0f,
                sampledAtElapsed = st.lastPositionUpdateTime,
                seekTo = { controls.seekTo(it) },
            )
        } else {
            null
        }

        orchestrator.upsert(
            LiveActivity(
                id = id,
                kind = ActivityKind.MEDIA,
                glyph = Glyph.MUSIC,
                title = title,
                subtitle = artist,
                accent = colors?.first ?: 0,
                accent2 = colors?.second ?: 0,
                art = small(pkg, art),
                actions = actions,
                seek = seek,
                equalizer = playing,
                sourcePackage = pkg,
                contentIntent = c.sessionActivity ?: notificationIntentFor(pkg),
                autoDismissAtElapsed = if (playing) null else (pausedAt[pkg] ?: now) + PAUSED_TTL_MS,
            ),
        )
    }

    private fun showOutputSwitcher() {
        if (Build.VERSION.SDK_INT >= 34) {
            runCatching { MediaRouter2.getInstance(app).showSystemOutputSwitcher() }
        }
    }

    /** Album art can arrive at 1000+ px; the island never draws it bigger than ~56 dp. */
    private val smallArt = HashMap<String, Pair<Bitmap, Bitmap>>()

    private fun small(pkg: String, art: Bitmap?): Bitmap? {
        if (art == null) return null
        smallArt[pkg]?.let { if (it.first === art) return it.second }
        val max = 256
        val out = if (art.width <= max && art.height <= max) art else runCatching {
            val k = max.toFloat() / maxOf(art.width, art.height)
            Bitmap.createScaledBitmap(art, (art.width * k).toInt().coerceAtLeast(1), (art.height * k).toInt().coerceAtLeast(1), true)
        }.getOrDefault(art)
        if (smallArt.size > 6) smallArt.clear()
        smallArt[pkg] = art to out
        return out
    }

    private fun paletteFor(pkg: String, art: Bitmap?): Pair<Int, Int>? {
        if (art == null) return null
        val cached = palettes[pkg]
        if (cached != null && cached.first === art) return cached.second
        val colors = runCatching { ArtPalette.extract(art) }.getOrNull()
        palettes[pkg] = art to colors
        return colors
    }

    private companion object {
        const val PREFIX = "media:"
        const val PAUSED_TTL_MS = 5 * 60_000L
    }

    /** Spotify & co. often leave the session's activity empty: use their notification's tap action. */
    private fun notificationIntentFor(pkg: String): android.app.PendingIntent? =
        runCatching {
            com.day.auraglass.overlay.IslandNotificationListener.instance?.activeNotifications
                ?.firstOrNull { it.packageName == pkg && it.notification.contentIntent != null }
                ?.notification?.contentIntent
        }.getOrNull()

}
