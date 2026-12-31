// SPDX-License-Identifier: GPL-3.0-only
package com.hongguo.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Process-wide platform [MediaSession] so car clusters, lock screens, Bluetooth headsets and
 * steering-wheel media keys can see and control playback while the app is in the foreground.
 *
 * Before this, the only session lived inside [BackgroundPlaybackService] and was published
 * solely when「后台播放」was enabled, so a car head unit showed「无媒体」and wheel keys had no
 * session to route to. The platform session is used instead of media3-session: zero new
 * dependencies, and episode switching is app-level navigation (the ExoPlayer playlist only
 * holds the queued next episode), which a player-bound session cannot express anyway.
 *
 * Playback surfaces publish as owners with a priority (full player > feed preview); the
 * highest-priority owner drives the session and receives the transport callbacks. Publishing
 * only mirrors state — it never starts background playback by itself. Audio focus stays with
 * ExoPlayer (`setAudioAttributes(..., handleAudioFocus = true)` in createVideoPlayer), so
 * navigation prompts duck and calls pause through the existing pipeline.
 */
internal data class MediaSessionInfo(
    val title: String,
    val subtitle: String,
    val album: String = "",
    val coverUrl: String = "",
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val playbackSpeed: Float = 1f,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val trackNumber: Int = 0,
    val trackCount: Int = 0,
)

internal class MediaSessionCallbacks(
    val onPlay: () -> Unit,
    val onPause: () -> Unit,
    val onNext: () -> Unit,
    val onPrevious: () -> Unit,
    val onStop: () -> Unit,
    val onSeekTo: ((Long) -> Unit)? = null,
    val onSeekBy: ((Long) -> Unit)? = null,
)

/** Metadata text shown on the car cluster / lock screen:「剧名 第X集」+「共N集」. */
internal fun episodeSessionTitle(dramaTitle: String, episodeIndex: Int): String =
    if (episodeIndex > 0) "$dramaTitle 第${episodeIndex}集" else dramaTitle

internal fun episodeSessionSubtitle(episodeCount: Int, extra: String = ""): String {
    val base = if (episodeCount > 0) "共${episodeCount}集" else ""
    return listOf(base, extra).filter { it.isNotBlank() }.joinToString(" · ")
}

internal enum class MediaCommand { NEXT, PREVIOUS, PLAY, PAUSE, PLAY_PAUSE, STOP }

/**
 * A steering-wheel / remote press can reach both the focused activity's key handler and the
 * media session on some head units. Both paths acquire through here so one physical press
 * switches exactly one episode; a deliberate second press (>window later) still goes through.
 */
internal class MediaCommandDedup(private val windowMs: Long = 300L) {
    private val lastAtMs = HashMap<String, Long>()

    fun tryAcquire(command: MediaCommand, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        // PLAY / PAUSE / PLAY_PAUSE are one physical toggle on most remotes and wheels.
        val group = when (command) {
            MediaCommand.PLAY, MediaCommand.PAUSE, MediaCommand.PLAY_PAUSE -> "playpause"
            else -> command.name
        }
        val last = lastAtMs[group]
        if (last != null && nowMs - last in 0 until windowMs) return false
        lastAtMs[group] = nowMs
        return true
    }
}

internal object MediaCommandGate {
    private val dedup = MediaCommandDedup()
    fun tryAcquire(command: MediaCommand): Boolean = dedup.tryAcquire(command)
}

/**
 * The session is only active while actually playing (.20 car fix). A paused session that
 * stays active keeps competing for steering-wheel keys and cluster space with whichever
 * app is really playing (real-car: 红三方 paused + 汽水音乐 playing → wheel next skipped
 * both, cluster showed lyrics and episode stacked). Paused/stopped/background therefore
 * deactivates the session and clears the cluster push; resuming re-activates it.
 */
internal fun mediaSessionShouldBeActive(info: MediaSessionInfo): Boolean = info.playing

/**
 * Transport commands are state-gated for the same reason: NEXT/PREVIOUS only switch
 * episodes while playing, PAUSE only lands while playing and PLAY only while paused
 * (the background service maps both to a toggle, so a stray PAUSE while paused would
 * resume playback). STOP is always honoured. A gated-out command must not burn the
 * dedup window, so callers check this before [MediaCommandGate.tryAcquire].
 */
internal fun mediaCommandAllowed(command: MediaCommand, info: MediaSessionInfo?): Boolean {
    if (info == null) return false
    return when (command) {
        MediaCommand.NEXT, MediaCommand.PREVIOUS, MediaCommand.PAUSE -> info.playing
        MediaCommand.PLAY -> !info.playing
        MediaCommand.PLAY_PAUSE -> info.playing
        MediaCommand.STOP -> true
    }
}

/**
 * Throttles binder traffic: surfaces publish on every progress tick, but metadata only goes
 * out when it actually changes and playback state only on transitions, position drift
 * (seek / stall) or a slow refresh so cluster progress bars stay honest.
 */
internal class MediaSessionPublishGate {
    private var metadataKey: List<Any?>? = null
    private var stateKey: List<Any?>? = null
    private var lastStateAtMs = 0L
    private var lastPositionMs = 0L
    private var lastPlaying = false
    private var lastSpeed = 1f

    fun shouldPublishMetadata(info: MediaSessionInfo, artworkReady: Boolean): Boolean {
        val key = listOf(info.title, info.subtitle, info.album, info.coverUrl, info.durationMs,
            info.trackNumber, info.trackCount, artworkReady)
        if (key == metadataKey) return false
        metadataKey = key
        return true
    }

    fun shouldPublishState(info: MediaSessionInfo, nowMs: Long): Boolean {
        val key = listOf(info.playing, info.buffering, info.hasPrevious, info.hasNext, info.playbackSpeed)
        val expected = lastPositionMs + if (lastPlaying) ((nowMs - lastStateAtMs) * lastSpeed).toLong() else 0L
        val drifted = abs(info.positionMs - expected) > POSITION_DRIFT_MS
        val stale = nowMs - lastStateAtMs >= STATE_REFRESH_MS
        if (key == stateKey && !drifted && !stale) return false
        stateKey = key
        lastStateAtMs = nowMs
        lastPositionMs = info.positionMs
        lastPlaying = info.playing
        lastSpeed = info.playbackSpeed
        return true
    }

    fun reset() {
        metadataKey = null
        stateKey = null
        lastStateAtMs = 0L
        lastPositionMs = 0L
        lastPlaying = false
    }

    private companion object {
        const val POSITION_DRIFT_MS = 2_000L
        const val STATE_REFRESH_MS = 10_000L
    }
}

internal data class MediaOwnerSnapshot(val ownerId: String, val priority: Int, val sequence: Long)

/** Highest priority wins; ties go to the most recent publisher. */
internal fun pickActiveMediaOwner(owners: Collection<MediaOwnerSnapshot>): String? =
    owners.maxWithOrNull(compareBy<MediaOwnerSnapshot> { it.priority }.thenBy { it.sequence })?.ownerId

internal object MediaSessionController {
    const val OWNER_EPISODE_PLAYER = "episode-player"
    const val OWNER_TV_PLAYER = "tv-player"
    const val OWNER_BIG_SCREEN_FEED = "big-screen-feed"
    const val OWNER_BACKGROUND_SERVICE = "background-service"
    const val PRIORITY_PLAYER = 20
    const val PRIORITY_FEED = 10
    const val PRIORITY_SERVICE = 5

    private class Owner(
        val priority: Int,
        var sequence: Long,
        var info: MediaSessionInfo,
        var callbacks: MediaSessionCallbacks,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val owners = LinkedHashMap<String, Owner>()
    private var sequence = 0L
    private var session: MediaSession? = null
    private var appContext: Context? = null
    private val gate = MediaSessionPublishGate()
    private var artworkUrl: String? = null
    private var artwork: Bitmap? = null
    private var artworkJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Creates the session on first use; the background service reuses its token for the notification. */
    fun sessionToken(context: Context): MediaSession.Token = ensureSession(context).sessionToken

    fun publish(
        context: Context,
        ownerId: String,
        priority: Int,
        info: MediaSessionInfo,
        callbacks: MediaSessionCallbacks,
    ) {
        ensureSession(context)
        val existing = owners[ownerId]
        if (existing == null) {
            owners[ownerId] = Owner(priority, ++sequence, info, callbacks)
        } else {
            existing.info = info
            existing.callbacks = callbacks
        }
        applyActive()
    }

    fun clear(ownerId: String) {
        if (owners.remove(ownerId) == null) return
        applyActive()
    }

    private fun activeOwner(): Owner? {
        val id = pickActiveMediaOwner(owners.map { (ownerId, owner) ->
            MediaOwnerSnapshot(ownerId, owner.priority, owner.sequence)
        }) ?: return null
        return owners[id]
    }

    private fun ensureSession(context: Context): MediaSession {
        session?.let { return it }
        val app = context.applicationContext
        appContext = app
        val created = MediaSession(app, "HongguoMediaSession")
        @Suppress("DEPRECATION")
        created.setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS,
        )
        val launch = Intent(app, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        created.setSessionActivity(
            PendingIntent.getActivity(
                app, 0, launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        created.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = dispatch(MediaCommand.PLAY) { it.onPlay() }
            override fun onPause() = dispatch(MediaCommand.PAUSE) { it.onPause() }
            override fun onSkipToNext() = dispatch(MediaCommand.NEXT) { it.onNext() }
            override fun onSkipToPrevious() = dispatch(MediaCommand.PREVIOUS) { it.onPrevious() }
            override fun onStop() = dispatch(MediaCommand.STOP) { it.onStop() }
            override fun onSeekTo(pos: Long) {
                mainHandler.post { activeOwner()?.callbacks?.onSeekTo?.invoke(pos.coerceAtLeast(0L)) }
            }
            override fun onRewind() {
                mainHandler.post { activeOwner()?.callbacks?.onSeekBy?.invoke(-SEEK_STEP_MS) }
            }
            override fun onFastForward() {
                mainHandler.post { activeOwner()?.callbacks?.onSeekBy?.invoke(SEEK_STEP_MS) }
            }
        }, mainHandler)
        session = created
        return created
    }

    private fun dispatch(command: MediaCommand, action: (MediaSessionCallbacks) -> Unit) {
        // State gate first: a paused session must not switch episodes, and a gated-out
        // press must not consume the dedup window meant for the playing app.
        if (!mediaCommandAllowed(command, activeOwner()?.info)) return
        if (!MediaCommandGate.tryAcquire(command)) return
        mainHandler.post {
            val owner = activeOwner() ?: return@post
            if (mediaCommandAllowed(command, owner.info)) action(owner.callbacks)
        }
    }

    private fun applyActive() {
        val active = session ?: return
        val owner = activeOwner()
        if (owner == null) {
            gate.reset()
            active.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY)
                    .setState(PlaybackState.STATE_STOPPED, 0L, 0f)
                    .build(),
            )
            active.isActive = false
            // Clear the ECARX cluster too so it does not keep stale info after exit.
            appContext?.let { EcarxClusterBridge.publish(it, null) }
            return
        }
        val info = owner.info
        if (!mediaSessionShouldBeActive(info)) {
            // Paused/stopped: yield the wheel keys and the cluster to whatever is really
            // playing. Publish one paused frame, deactivate, clear the ECARX push, and
            // reset the gate so resuming re-publishes metadata + state in full.
            if (active.isActive) {
                active.setPlaybackState(buildPlaybackState(info))
                active.isActive = false
            }
            gate.reset()
            appContext?.let { EcarxClusterBridge.publish(it, null) }
            return
        }
        // ECARX clusters ignore MediaSession; mirror to the vendor DimInteraction facade.
        appContext?.let { EcarxClusterBridge.publish(it, info) }
        requestArtwork(info.coverUrl)
        val artworkReady = artwork != null && artworkUrl == info.coverUrl
        if (gate.shouldPublishMetadata(info, artworkReady)) {
            active.setMetadata(buildMetadata(info, if (artworkReady) artwork else null))
        }
        if (gate.shouldPublishState(info, SystemClock.elapsedRealtime())) {
            active.setPlaybackState(buildPlaybackState(info))
        }
        if (!active.isActive) active.isActive = true
    }

    private fun buildMetadata(info: MediaSessionInfo, art: Bitmap?): MediaMetadata {
        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, info.title)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, info.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, info.subtitle)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, info.subtitle)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, info.album.ifBlank { info.title })
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, info.album)
        if (info.durationMs > 0) builder.putLong(MediaMetadata.METADATA_KEY_DURATION, info.durationMs)
        if (info.trackNumber > 0) builder.putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, info.trackNumber.toLong())
        if (info.trackCount > 0) builder.putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, info.trackCount.toLong())
        art?.let {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ART, it)
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
            builder.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, it)
        }
        return builder.build()
    }

    private fun buildPlaybackState(info: MediaSessionInfo): PlaybackState {
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_REWIND or
            PlaybackState.ACTION_FAST_FORWARD
        if (info.hasPrevious) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (info.hasNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        val duration = info.durationMs.coerceAtLeast(0L)
        val position = info.positionMs.coerceAtLeast(0L).let {
            if (duration > 0) it.coerceAtMost(duration) else it
        }
        val speed = if (info.playing) {
            info.playbackSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
        } else 0f
        val state = when {
            info.buffering && info.playing -> PlaybackState.STATE_BUFFERING
            info.playing -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        return PlaybackState.Builder()
            .setActions(actions)
            .setState(state, position, speed, SystemClock.elapsedRealtime())
            .setBufferedPosition(info.bufferedMs.coerceAtLeast(position))
            .build()
    }

    private fun requestArtwork(coverUrl: String) {
        val url = coverUrl.takeIf { it.isNotBlank() }
        if (url == artworkUrl) return
        artworkJob?.cancel()
        artworkUrl = url
        artwork = null
        val context = appContext ?: return
        if (url == null) return
        artworkJob = scope.launch {
            val bitmap = withContext(Dispatchers.IO) { runCatching { loadArtwork(context, url) }.getOrNull() }
            if (!isActive || artworkUrl != url || bitmap == null) return@launch
            artwork = bitmap
            artworkJob = null
            // Re-publish metadata now that the poster is available for the cluster.
            if (activeOwner()?.info?.coverUrl == url) applyActive()
        }
    }

    private suspend fun loadArtwork(context: Context, url: String): Bitmap? {
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(ARTWORK_SIZE)
            .allowHardware(false)
            .build()
        val result = context.imageLoader.execute(request) as? SuccessResult ?: return null
        return result.drawable.toArtworkBitmap()
    }

    private fun Drawable.toArtworkBitmap(): Bitmap? {
        if (this is BitmapDrawable) return bitmap
        val width = intrinsicWidth.takeIf { it > 0 } ?: ARTWORK_SIZE
        val height = intrinsicHeight.takeIf { it > 0 } ?: ARTWORK_SIZE
        val scale = minOf(ARTWORK_SIZE.toFloat() / width, ARTWORK_SIZE.toFloat() / height, 1f)
        val bitmap = Bitmap.createBitmap(
            (width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        Canvas(bitmap).also {
            setBounds(0, 0, bitmap.width, bitmap.height)
            draw(it)
        }
        return bitmap
    }

    private const val ARTWORK_SIZE = 320
    private const val SEEK_STEP_MS = 10_000L
}
