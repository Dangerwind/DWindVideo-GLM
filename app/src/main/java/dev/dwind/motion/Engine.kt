package dev.dwind.motion

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.SeekParameters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/** Derived playback state published to the UI. Positions are original-video times. */
data class Transport(
    val position: Long = 0,
    val duration: Long = 0,
    val playing: Boolean = false,
    val speed: Float = 1f,
    val aspect: Float = 1f,
    val ready: Boolean = false,
    val seekable: Boolean = false
)

/**
 * Owns the single ExoPlayer instance for an open video. All commands and media-time
 * callbacks run on the player's application looper; the UI observes [transport] only.
 *
 * Loop boundaries use a player message scheduled at D (decoder-side, minimal latency)
 * plus a position check in the tick as a safety net for delayed messages.
 */
@UnstableApi
class Engine(
    context: Context,
    uri: Uri,
    initial: Study,
    private val onError: (Int) -> Unit,
    private val onAdjustment: () -> Unit = {}
) {
    val player = ExoPlayer.Builder(context.applicationContext).build()
    private val handler = Handler(Looper.getMainLooper())
    private val mutableTransport = MutableStateFlow(Transport())
    val transport = mutableTransport.asStateFlow()
    var study = initial
        private set
    private var scrubbing = false
    private var resume = false
    private var wanted = 0L
    private var pendingPreview = false
    private var duration = 0L
    private var aspect = 1f
    private var boundary: PlayerMessage? = null
    private var closed = false

    // Scrubbing preview seeks are coalesced: one pending seek per frame interval.
    private val preview = Runnable {
        pendingPreview = false
        if (scrubbing) player.seekTo(wanted)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (closed) return
            if (!scrubbing) {
                val p = player.currentPosition
                val end = study.points.d
                // A position check also covers a boundary message delayed by the application looper.
                if (player.playWhenReady && study.repeat && end != null && p >= end && study.points.a != null)
                    seek(requireNotNull(study.points.a))
                else applyProfile(p)
            }
            publish()
            if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) handler.postDelayed(this, TICK_MS)
        }
    }

    init {
        player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        player.setHandleAudioBecomingNoisy(true)
        player.setSeekParameters(SeekParameters.EXACT)
        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (closed) return
                val length = p.duration
                if (length > 0 && length != duration) {
                    duration = length
                    // The file may differ from the one recorded earlier; repair stale points.
                    val restored = study.restored(duration)
                    if (restored != study) onAdjustment()
                    study = restored
                    scheduleBoundary()
                }
                if (p.playbackState == Player.STATE_ENDED && p.playWhenReady && !scrubbing) {
                    val loop = study.points.loop(duration, study.repeat)
                    if (loop != null) seek(loop.first) else p.pause()
                }
                handler.removeCallbacks(tick)
                handler.post(tick)
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.height > 0 && size.width > 0) {
                    aspect = size.width * size.pixelWidthHeightRatio / size.height
                    // Publish at once so the first (possibly paused) frame is drawn with
                    // the correct proportions instead of the pre-measure placeholder.
                    publish()
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (tracks.groups.isEmpty()) return
                if (!tracks.isTypeSupported(C.TRACK_TYPE_VIDEO))
                    onError(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
                else if (tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO))
                    onError(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)
            }

            override fun onPlayerError(error: PlaybackException) {
                android.util.Log.w(TAG, error.errorCodeName, error)
                onError(error.errorCode)
            }
        })
        player.setMediaItem(MediaItem.fromUri(uri), initial.position.coerceAtLeast(0))
        player.prepare()
    }

    /** Applies a new user configuration without recreating the player. */
    fun configure(value: Study) {
        val old = study
        study = value
        if (old.view != value.view && old.copy(view = value.view) == value) return
        if (old.points != value.points || old.repeat != value.repeat) {
            scheduleBoundary()
            val loop = value.points.loop(duration, value.repeat)
            if (!scrubbing && loop != null && player.currentPosition !in loop &&
                (player.playWhenReady || !old.repeat)
            ) seek(loop.first)
        }
        if (!scrubbing) applyProfile(player.currentPosition)
        publish()
    }

    /**
     * Schedules a decoder-level boundary message at D. With no A the player itself
     * repeats from the start; otherwise our message performs the D→A seek.
     */
    private fun scheduleBoundary() {
        boundary?.cancel()
        boundary = null
        val loop = study.points.loop(duration, study.repeat)
        player.repeatMode = if (loop != null && study.points.a == null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        val end = study.points.d ?: return
        if (loop == null || end >= duration) return
        boundary = player.createMessage { _, _ ->
            if (!closed && !scrubbing && player.playWhenReady &&
                study.points.loop(duration, study.repeat) == loop && player.currentPosition >= end - BOUNDARY_SLACK_MS
            ) seek(loop.first)
        }.setLooper(player.applicationLooper).setPosition(end).setDeleteAfterDelivery(false).send()
    }

    /**
     * Recomputes speed and volume for the current position. Speed commands are skipped
     * when the value barely changed to avoid audio artifacts from frequent updates.
     */
    private fun applyProfile(p: Long) {
        val speed = study.speedAt(p)
        if (abs(player.playbackParameters.speed - speed) >= SPEED_EPSILON ||
            (speed == 1f || speed == study.speed) && player.playbackParameters.speed != speed
        ) player.setPlaybackSpeed(speed)
        val volume = if (study.muted || study.muteSlow && study.slowedSection(p)) 0f else 1f
        if (player.volume != volume) player.volume = volume
    }

    fun play() {
        if (duration <= 0 || scrubbing) return
        val start = study.startAt(player.currentPosition, duration)
        if (start != player.currentPosition) seek(start)
        applyProfile(start)
        player.play()
    }

    fun pause() = player.pause()

    fun seek(value: Long) {
        val p = value.coerceIn(0, duration)
        player.seekTo(p)
        applyProfile(p)
        publish()
    }

    /** Seek that also pauses when landing outside an active loop, for frame inspection. */
    fun jump(value: Long) {
        val p = value.coerceIn(0, duration)
        val loop = study.points.loop(duration, study.repeat)
        if (loop != null && p !in loop) pause()
        seek(p)
    }

    /** Pauses and enters Media3 scrubbing mode for low-latency interactive seeking.
     *  The default scrubbing tolerance lets the decoder land on nearby frames, which
     *  keeps preview smooth; the exact frame is set once by [endScrub]. */
    fun beginScrub() {
        if (scrubbing) return
        wanted = player.currentPosition
        resume = player.playWhenReady
        scrubbing = true
        pause()
        player.setScrubbingModeEnabled(true)
    }

    /** Shows an intermediate frame during a scrub gesture; seeks are coalesced per frame. */
    fun preview(value: Long) {
        if (!scrubbing) return
        wanted = value.coerceIn(0, duration)
        if (!pendingPreview) {
            pendingPreview = true
            handler.postDelayed(preview, PREVIEW_INTERVAL_MS)
        }
        publish()
    }

    /**
     * Finishes the scrub gesture: exact seek to the final position, then restores the
     * playback state from before the gesture. Resuming outside an active loop replays
     * from the loop start; a paused user keeps the inspected frame.
     */
    fun endScrub(allowResume: Boolean = true) {
        if (!scrubbing) return
        handler.removeCallbacks(preview)
        pendingPreview = false
        player.setScrubbingModeEnabled(false)
        scrubbing = false
        seek(wanted)
        val loop = study.points.loop(duration, study.repeat)
        if (allowResume && resume && (loop == null || wanted in loop)) play()
        resume = false
    }

    /** Current user state including the position being scrubbed towards. */
    fun snapshot() = study.copy(position = if (scrubbing) wanted else player.currentPosition)

    private fun publish() {
        mutableTransport.value = Transport(
            if (scrubbing) wanted else player.currentPosition,
            duration,
            player.playWhenReady && player.playbackState != Player.STATE_ENDED,
            player.playbackParameters.speed,
            aspect,
            duration > 0,
            player.isCurrentMediaItemSeekable
        )
    }

    private var texture: android.view.TextureView? = null

    /** Exposes the attached surface for tests; null until the UI attaches a view. */
    val textureView: android.view.TextureView? get() = texture

    /** Attaches the video surface; the view stays owned by the UI layer. */
    fun attachTexture(view: android.view.TextureView) {
        texture = view
        player.setVideoTextureView(view)
    }

    fun detach(texture: android.view.TextureView) {
        this.texture = null
        if (!closed) player.clearVideoTextureView(texture)
    }

    fun close() {
        closed = true
        boundary?.cancel()
        handler.removeCallbacksAndMessages(null)
        player.release()
    }

    companion object {
        private const val TAG = "DWindMotion"
        // 24 ms tick is faster than any supported frame rate; speed updates are rate-limited by SPEED_EPSILON.
        private const val TICK_MS = 24L
        private const val PREVIEW_INTERVAL_MS = 16L
        private const val SPEED_EPSILON = 0.003f
        // Positions just below D count as reached when the boundary message fires late.
        private const val BOUNDARY_SLACK_MS = 12L
    }
}
