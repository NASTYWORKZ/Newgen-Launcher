package com.newgen.launcher

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.core.app.NotificationManagerCompat

/** Empty listener: only exists so the user can grant notification access (needed for media sessions). */
class MediaListenerService : NotificationListenerService()

data class NowPlayingInfo(
    val title: String,
    val artist: String,
    val source: String,
    val artBitmap: Bitmap?,
    val artUri: String?,
    val durationMs: Long,
    val positionMs: Long,
    val playing: Boolean,
)

/**
 * Cheap content key for album art: size plus a 5x5 grid of sampled pixels. Each metadata read
 * unparcels a new Bitmap (new generationId), so identity can't tell whether the art changed.
 */
fun artFingerprint(b: Bitmap): String {
    val sb = StringBuilder().append(b.width).append('x').append(b.height)
    if (b.width <= 0 || b.height <= 0) return sb.toString()
    runCatching { // getPixel is not allowed on hardware bitmaps: size alone then
        for (j in 0 until 5) for (i in 0 until 5) {
            sb.append(':').append(Integer.toHexString(b.getPixel((b.width - 1) * (2 * i + 1) / 10, (b.height - 1) * (2 * j + 1) / 10)))
        }
    }
    return sb.toString()
}

/**
 * Watches active media sessions and reports what is playing. Silently does nothing if
 * notification-listener access has not been granted.
 */
class NowPlayingController(
    private val context: Context,
    private val onUpdate: (NowPlayingInfo?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val msm = context.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(context, MediaListenerService::class.java)
    private var controller: MediaController? = null
    private var started = false

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pick(list.orEmpty())
    }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onSessionDestroyed() {
            refreshSessions()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            publish()
            main.postDelayed(this, 1000)
        }
    }

    fun start() {
        if (started) return
        if (!hasAccess()) {
            onUpdate(null); return
        }
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, component, main)
            started = true
            refreshSessions()
            main.post(ticker)
        } catch (e: SecurityException) {
            Log.i("NewGen", "No media session access: ${e.message}")
            onUpdate(null)
        }
    }

    fun stop() {
        main.removeCallbacks(ticker)
        if (started) runCatching { msm.removeOnActiveSessionsChangedListener(sessionsListener) }
        started = false
        controller?.unregisterCallback(callback)
        controller = null
    }

    private fun hasAccess() =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    private fun refreshSessions() {
        val list = try { msm.getActiveSessions(component) } catch (e: SecurityException) { emptyList() }
        pick(list)
    }

    private fun pick(list: List<MediaController>) {
        val best = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list.firstOrNull { it.metadata != null && it.playbackState?.state == PlaybackState.STATE_PAUSED }
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = best
            best?.registerCallback(callback, main)
        }
        publish()
    }

    private fun publish() {
        val c = controller
        val state = c?.playbackState
        val meta = c?.metadata
        val s = state?.state
        if (c == null || meta == null || (s != PlaybackState.STATE_PLAYING &&
                s != PlaybackState.STATE_BUFFERING)) {
            onUpdate(null); return
        }
        val playing = s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING
        var pos = state.position
        if (s == PlaybackState.STATE_PLAYING && state.lastPositionUpdateTime > 0) {
            pos += ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        }
        val duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION)
        if (duration > 0) pos = pos.coerceIn(0, duration)
        val art = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val artUri = meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
        val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE).orEmpty()
        val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE).orEmpty()
        onUpdate(
            NowPlayingInfo(
                title = title,
                artist = artist,
                source = appLabel(c.packageName),
                artBitmap = art,
                artUri = artUri,
                durationMs = duration,
                positionMs = pos,
                playing = playing,
            )
        )
    }

    private val labels = HashMap<String, String>()
    private fun appLabel(pkg: String) = labels.getOrPut(pkg) {
        when (pkg) {
            "com.spotify.tv.android", "com.spotify.music" -> "Spotify"
            "com.soundcloud.android" -> "SoundCloud"
            else -> runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg)
        }
    }
}
