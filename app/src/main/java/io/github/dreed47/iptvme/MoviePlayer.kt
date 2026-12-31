package io.github.dreed47.iptvme

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.Loader
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor

data class MovieStatus(
    val message: String = "",
    val position: Long = 0,            // seconds, where a skip in progress will land
    val length: Long = 0,
    val paused: Boolean = false,
    val skipping: Boolean = false,
    val hasSubtitles: Boolean = false,
    val subtitlesOn: Boolean = true,
    val ahead: Long = 0,               // seconds of video held ready
    val stops: Int = 0,
)

/** Plays one movie or episode file. Unlike live TV it can pause, skip, and carry on after a lost connection. */
@OptIn(UnstableApi::class)
class MoviePlayer(
    context: Context,
    private val managerUrl: String,
    private val language: String,
    private val feature: Feature,
    startSeconds: Int,
    private val onPlace: (position: Int, length: Int) -> Unit,
    private val onEnd: () -> Unit,
) {
    var status by mutableStateOf(MovieStatus("Starting ${feature.title}", startSeconds.toLong(), feature.seconds.toLong()))
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var subtitlesOn = true
    private var hasSubtitles = false
    private var target: Long? = null    // ms: collects quick presses into one jump
    private var started = false
    private var problem = ""
    private var hopeless = false        // trying again won't help
    private var noSound = ""
    private var retries = 0
    private var stops = 0
    private var jumped = false          // the wait comes from a skip, not from a slow movie
    private var pausedAt = 0L
    private var ticks = 0
    private var withoutIndex = false    // the file is cut short: play it from start to end, with no skipping
    private var noSkipUntil = 0L
    private var released = false

    val player: ExoPlayer = ExoPlayer.Builder(context, FrameRateFixRenderers(context))
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(LivePlayer.MAX_BUFFER_MS, LivePlayer.MAX_BUFFER_MS, START_MS, AFTER_STOP_MS)
                .setTargetBufferBytes(LivePlayer.MAX_BUFFER_BYTES)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        ).build()

    private val tick = object : Runnable {
        override fun run() {
            ticks++
            if (player.isPlaying && ticks % 30 == 0) savePlace()
            if (ticks % 10 == 0) logLine("tick")
            // A long break gives the one provider connection back. Play picks up at the same place.
            if (pausedAt != 0L && now() - pausedAt > LONG_PAUSE_MS && player.playbackState != Player.STATE_IDLE) {
                logLine("long pause, closing the stream")
                player.stop()
            }
            refresh()
            handler.postDelayed(this, 1000)
        }
    }
    private val retry = Runnable { player.prepare() }
    private val jump = Runnable { target?.let { seek(it) }; target = null; refresh() }

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) = stateChanged(state)
            override fun onTracksChanged(tracks: Tracks) = tracksChanged(tracks)
            override fun onPlayerError(error: PlaybackException) = failed(error)
        })
        // Subtitles stay off until the tracks are known. Left alone, the player may choose a foreign one.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(language).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        player.setMediaSource(source(), startSeconds * 1000L)
        player.playWhenReady = true
        player.prepare()
        handler.postDelayed(tick, 1000)
    }

    private fun source(): ProgressiveMediaSource {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("iptv-me/${BuildConfig.VERSION_NAME}").setConnectTimeoutMs(8_000).setReadTimeoutMs(35_000)
        val formats = DefaultExtractorsFactory()
        if (withoutIndex) formats.setMatroskaExtractorFlags(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)
        return ProgressiveMediaSource.Factory(http, formats).createMediaSource(MediaItem.fromUri(managerUrl + feature.path))
    }

    fun pause() {
        player.pause()
        pausedAt = now()
        savePlace()
        refresh()
    }

    fun play() {
        pausedAt = 0
        if (player.playbackState == Player.STATE_IDLE && !hopeless) {
            handler.removeCallbacks(retry)
            player.prepare()
        }
        player.play()
        refresh()
    }

    fun skip(seconds: Int) {
        if (!started) return
        if (!player.isCurrentMediaItemSeekable) {
            noSkipUntil = now() + 4_000
            refresh()
            return
        }
        val end = (player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE) - 5_000
        target = ((target ?: player.currentPosition) + seconds * 1000L).coerceIn(0, end.coerceAtLeast(0))
        handler.removeCallbacks(jump)
        handler.postDelayed(jump, JUMP_WAIT_MS)
        refresh()
    }

    private fun seek(ms: Long) {
        jumped = true
        player.seekTo(ms)
    }

    fun startOver() {
        handler.removeCallbacks(jump)
        target = null
        seek(0)
        play()
    }

    /** Opens the stream again at the same place, also after the player gave up on it. */
    fun restart() {
        handler.removeCallbacks(jump)
        handler.removeCallbacks(retry)
        savePlace()
        val place = target ?: player.currentPosition
        target = null
        problem = ""
        hopeless = false
        retries = 0
        started = false
        logLine("restart")
        player.stop()
        player.setMediaSource(source(), if (withoutIndex) 0 else place)
        player.prepare()
        play()
    }

    fun showSubtitles(on: Boolean) {
        subtitlesOn = on
        chooseSubtitles(player.currentTracks)
        refresh()
    }

    private fun tracksChanged(tracks: Tracks) {
        val sound = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        noSound = if (sound.isEmpty() || sound.any { it.isSupported }) "" else sound[0].getTrackFormat(0).sampleMimeType ?: "unknown"
        val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        if (video.isNotEmpty() && video.none { it.isSupported }) {
            problem = "This device can't show this ${feature.noun}'s video (${video[0].getTrackFormat(0).sampleMimeType})"
            hopeless = true
        }
        chooseSubtitles(tracks)
        refresh()
    }

    private fun chooseSubtitles(tracks: Tracks) {
        val all = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { g -> (0 until g.length).map { g to it } }
        if (all.isEmpty() && hasSubtitles) return               // between two loads; the choice still stands
        val best = subtitlesIn(language, all.map { (group, i) ->
            val f = group.getTrackFormat(i)
            SubtitleTrack(
                f.language, f.label, f.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                f.roleFlags and (C.ROLE_FLAG_CAPTION or C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND) != 0, group.isTrackSupported(i),
            )
        })
        hasSubtitles = best != null
        val next = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, best == null || !subtitlesOn)
        if (best != null) all[best].let { (group, i) -> next.addOverride(TrackSelectionOverride(group.mediaTrackGroup, i)) }
        val built = next.build()
        if (built == player.trackSelectionParameters) return
        player.trackSelectionParameters = built
        logLine("subtitles ${if (best == null) "none in ${languageName(language)}" else if (subtitlesOn) "on" else "off"}, ${all.size} in the file")
    }

    private fun stateChanged(state: Int) {
        when (state) {
            Player.STATE_READY -> {
                if (!started) logLine("first picture")
                started = true
                problem = if (hopeless) problem else ""
                retries = 0
                jumped = false
            }
            Player.STATE_BUFFERING -> if (started && player.playWhenReady && !jumped) {
                stops++
                logLine("ran dry")
            }
            Player.STATE_ENDED -> {
                val length = length()
                if (length > 0) onPlace(length, length)
                onEnd()
            }
        }
        refresh()
    }

    private fun failed(error: PlaybackException) {
        val answer = error.cause as? HttpDataSource.InvalidResponseCodeException
        val connection = error.errorCode in 2000..2999
        // The index sits at the end of the file. A file missing its last part still plays without it.
        if (!started && !withoutIndex && !released && (error.cause is Loader.UnexpectedLoaderException || answer?.responseCode == 416)) {
            withoutIndex = true
            logLine("no index, playing straight through")
            player.setMediaSource(source())
            player.prepare()
            return
        }
        problem = when {
            answer?.responseCode in listOf(429, 503) -> "Something else is using the one stream. This starts when it is free. Still trying."
            answer?.responseCode == 404 -> "The provider no longer has this ${feature.noun}."
            answer != null -> "IPTV Manager answered ${answer.responseCode}. Still trying."
            connection -> "Lost connection. Still trying."
            else -> "This device can't play this ${feature.noun} (${error.errorCodeName})."
        }
        hopeless = answer?.responseCode == 404 || (!connection && ++retries > 2)
        logLine("error ${error.errorCodeName} http=${answer?.responseCode}")
        handler.removeCallbacks(retry)
        if (!hopeless && !released) handler.postDelayed(retry, if (answer != null) 10_000 else 3_000)
        refresh()
    }

    private fun length(): Int = (player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: (feature.seconds * 1000L)).let { (it / 1000).toInt() }

    private fun savePlace() {
        val length = length()
        if (started && !withoutIndex && length > 0 && player.playbackState != Player.STATE_ENDED) onPlace(((target ?: player.currentPosition) / 1000).toInt(), length)
    }

    private fun refresh() {
        if (released) return
        status = MovieStatus(
            message = when {
                problem.isNotEmpty() -> problem
                !started -> "Starting ${feature.title}"
                player.playbackState == Player.STATE_BUFFERING && target == null && !jumped ->
                    if (stops >= SLOW_STOPS) "This copy arrives slower than it plays. Getting more of it." else "Getting more of the ${feature.noun}"
                noSound.isNotEmpty() -> "This device can't play this ${feature.noun}'s sound ($noSound)"
                now() < noSkipUntil -> "This copy can't skip"
                else -> ""
            },
            position = (target ?: player.currentPosition) / 1000,
            length = length().toLong(),
            paused = !player.playWhenReady,
            skipping = target != null,
            hasSubtitles = hasSubtitles,
            subtitlesOn = subtitlesOn,
            ahead = player.totalBufferedDuration / 1000,
            stops = stops,
        )
    }

    private fun logLine(what: String) {
        Log.i(LivePlayer.TAG, "${feature.noun}=${feature.id} $what | at=${player.currentPosition / 1000} ahead=${player.totalBufferedDuration / 1000} stops=$stops dropped=${player.videoDecoderCounters?.droppedBufferCount ?: 0}")
    }

    fun release() {
        savePlace()
        released = true
        logLine("closed")
        handler.removeCallbacksAndMessages(null)
        player.release()
    }

    private fun now() = SystemClock.elapsedRealtime()

    private companion object {
        const val START_MS = 5_000
        const val AFTER_STOP_MS = 20_000     // one longer wait beats many short ones
        const val SLOW_STOPS = 2
        const val JUMP_WAIT_MS = 500L
        const val LONG_PAUSE_MS = 5 * 60_000L
    }
}
