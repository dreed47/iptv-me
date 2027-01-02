package io.github.dreed47.iptvme

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import java.util.UUID

data class Status(
    val message: String = "",
    val aheadSeconds: Double = 0.0,
    val stops: Int = 0,
    val stoppedSeconds: Double = 0.0,
    val watchedSeconds: Double = 0.0,
    val paused: Boolean = false,
    val canGoBack: Boolean = false,        // something is saved, because the channel was paused
    val behindSeconds: Int = 0,            // how far the picture is behind live
    val holdsSeconds: Long = 0,            // how much longer a pause keeps saving
    val savingStopped: Boolean = false,
    val skipping: Boolean = false,
)

/** "4 minutes behind live", for the bar under the picture. */
fun behindLive(seconds: Int): String {
    val minutes = (seconds + 30) / 60
    return when {
        seconds < 60 -> "$seconds ${if (seconds == 1) "second" else "seconds"} behind live"
        else -> "$minutes ${if (minutes == 1) "minute" else "minutes"} behind live"
    }
}

/** What a paused channel says about how long it can wait. */
fun pausedText(s: Status): String {
    val minutes = s.holdsSeconds / 60
    return when {
        s.savingStopped -> "This TV has stopped saving. Play shows what it saved, then goes to live."
        minutes < 1 -> "This TV can save for less than a minute more."
        minutes == 1L -> "This TV can save for about 1 more minute."
        else -> "This TV can save for about $minutes more minutes."
    }
}

/**
 * Plays one live channel with a chosen cushion and counts how often the picture stops. A pause saves the channel on a
 * [LiveTape], and the picture then goes on from there, behind live, until [goLive].
 */
@OptIn(UnstableApi::class)
class LivePlayer(
    private val context: Context,
    private val url: String,
    private val channel: Channel,
    private val preset: Preset,
    private val settings: Settings,
    private var captionsOn: Boolean,
    private val report: (id: String, Status) -> Unit,
) {
    var status by mutableStateOf(Status(message = "Starting ${channel.name}"))
        private set

    private val cushion = settings.seconds.getValue(preset)
    private val startSeconds = settings.startSeconds(preset)
    private val id = UUID.randomUUID().toString()
    val player: ExoPlayer = build()
    private val handler = Handler(Looper.getMainLooper())
    private val openedAt = now()
    private var firstPictureAt = 0L
    private var stoppedAt = 0L          // 0 while the picture is moving
    private var stops = 0
    private var stoppedMs = 0L
    private var lastError = ""
    private var noDecoder = ""          // the kind of video this device can't show, if any
    private var retries = 0
    private var ticks = 0
    private var released = false
    private var filling = false         // playing slightly slow so the cushion grows

    private lateinit var tape: LiveTape
    private lateinit var reader: LiveTape.Reader
    private lateinit var connection: DataSource
    private var pausedAt = 0L           // 0 while not paused
    private var pausedMs = 0L
    private var liveIs = 0L             // add the time of now() and it is the time on the tape that would play without a pause
    private var target: Long? = null    // where the presses of left and right lead, until they stop coming
    private var jumped = false          // the next wait is for a jump, not for the provider
    private var goingLive = false
    private var lost = false            // something went wrong during a pause: play starts at live
    private var note = ""

    private val tick = object : Runnable {
        override fun run() {
            if (pausedAt == 0L) adjustSpeed()
            refresh()
            if (++ticks % 10 == 0) logLine("tick")
            if (ticks % 60 == 0 && firstPictureAt != 0L) report(id, status)
            handler.postDelayed(this, 1000)
        }
    }

    private val retry = Runnable { load() }
    private val jump = Runnable { target?.let { jumpTo(it) } }
    private val clearNote = Runnable { note = ""; refresh() }

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) = stateChanged(state)
            override fun onTracksChanged(tracks: Tracks) {
                val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                noDecoder = if (video.isEmpty() || video.any { it.isSupported }) "" else video[0].getTrackFormat(0).sampleMimeType ?: "unknown"
                if (noDecoder.isNotEmpty()) logLine("no decoder for $noDecoder")
                chooseCaptions(tracks)
                refresh()
            }
            override fun onPlayerError(error: PlaybackException) = failed(error)
        })
        load()
        handler.postDelayed(tick, 1000)
    }

    private fun build(): ExoPlayer {
        val startMs = startSeconds * 1000
        // After a stop, wait a little longer than at the start: the provider is already struggling.
        val againMs = minOf(cushion * 1000, if (startSeconds < cushion) 5_000 else 10_000)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(MAX_BUFFER_MS, MAX_BUFFER_MS, startMs, againMs)
            .setTargetBufferBytes(MAX_BUFFER_BYTES)      // the TV has little memory to spare
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        return ExoPlayer.Builder(context, FrameRateFixRenderers(context)).setLoadControl(loadControl).build().apply { playWhenReady = true }
    }

    private fun load() {
        if (::tape.isInitialized) tape.close()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("iptv-me/${BuildConfig.VERSION_NAME}")
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(30_000)                    // the server waits up to 20 s for a first picture
        connection = http.createDataSource()
        tape = LiveTape(SourceFeed(connection, Uri.parse(url)), context.cacheDir)
        playFrom(tape.Reader())
    }

    private fun playFrom(next: LiveTape.Reader) {
        reader = next
        val source = TapeSource(next, connection, Uri.parse(url))
        val extractors = DefaultExtractorsFactory()
            // Captions travel inside the picture, and many channels don't announce them. So always look for the main ones.
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS)
            .setTsSubtitleFormats(listOf(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).setAccessibilityChannel(1).build()))
        player.setMediaSource(
            ProgressiveMediaSource.Factory({ source }, extractors)
                .createMediaSource(MediaItem.fromUri(url))
        )
        player.prepare()
    }

    /** The time on the tape of what is on the screen. */
    private fun at(): Long = target ?: (reader.ms - player.totalBufferedDuration)

    private fun behindMs() = if (tape.recording) (liveIs + now() - at()).coerceAtLeast(0) else 0

    fun pause() {
        if (released || pausedAt != 0L || firstPictureAt == 0L || lastError.isNotEmpty()) return
        val at = at()
        val before = tape.recording
        if (!tape.record(at)) {
            say(if (tape.hasClock) "This TV has too little free space to pause" else "This channel can't pause")
            return
        }
        if (!before) liveIs = at - now()
        if (stoppedAt != 0L) { stoppedMs += now() - stoppedAt; stoppedAt = 0 }
        pausedAt = now()
        player.pause()
        logLine("paused")
        refresh()
    }

    fun play() {
        if (pausedAt == 0L) return
        pausedMs += now() - pausedAt
        pausedAt = 0
        if (lost || player.playbackState == Player.STATE_ENDED) return goLive()
        player.play()
        logLine("playing, ${behindMs() / 1000}s behind live")
        refresh()
    }

    /** Back or ahead in what was saved. Several quick presses make one jump. */
    fun skip(seconds: Int) {
        if (!tape.recording || pausedAt != 0L) return
        val to = (at() + seconds * 1000).coerceAtLeast(tape.startMs)
        if (seconds > 0 && (liveIs + now() - to < NEAR_LIVE_MS || to > tape.endMs - NEAR_LIVE_MS)) return goLive()
        target = to
        handler.removeCallbacks(jump)
        handler.postDelayed(jump, JUMP_WAIT_MS)
        refresh()
    }

    private fun jumpTo(ms: Long) {
        target = null
        tape.shows(ms)
        jumped = true
        playFrom(tape.Reader(ms))
        logLine("jumped, ${behindMs() / 1000}s behind live")
        refresh()
    }

    /** Drops what was saved and starts the channel again, as it is now. */
    fun goLive() {
        if (released) return
        handler.removeCallbacks(jump)
        handler.removeCallbacks(retry)
        if (pausedAt != 0L) { pausedMs += now() - pausedAt; pausedAt = 0 }
        target = null
        lost = false
        jumped = true
        goingLive = true
        logLine("going to live")
        load()
        player.play()
        refresh()
    }

    private fun say(what: String) {
        note = what
        handler.removeCallbacks(clearNote)
        handler.postDelayed(clearNote, 4_000)
        refresh()
    }

    fun showCaptions(on: Boolean) {
        captionsOn = on
        chooseCaptions(player.currentTracks)
    }

    private fun chooseCaptions(tracks: Tracks) {
        val group = tracks.groups.find { it.type == C.TRACK_TYPE_TEXT && it.isTrackSupported(0) }
        val next = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !captionsOn)
        if (group != null) next.addOverride(TrackSelectionOverride(group.mediaTrackGroup, 0))
        val built = next.build()
        if (built == player.trackSelectionParameters) return
        player.trackSelectionParameters = built
        logLine("captions ${if (captionsOn) "on" else "off"}")
    }

    /** A live stream arrives at normal speed, so the cushion only grows while the picture plays slower than that. */
    private fun adjustSpeed() {
        if (!settings.quickStart || firstPictureAt == 0L) return
        val ahead = player.totalBufferedDuration / 1000.0
        // Behind live the rest is on the tape already.
        val want = if (tape.recording) false else if (filling) ahead < cushion else ahead < cushion * REFILL_BELOW
        if (want == filling) return
        filling = want
        player.setPlaybackSpeed(if (want) settings.catchUpSpeed else 1f)
        logLine(if (want) "filling at ${settings.catchUpSpeed}" else "full, normal speed")
    }

    private fun stateChanged(state: Int) {
        when (state) {
            Player.STATE_READY -> {
                lastError = ""
                retries = 0
                jumped = false
                goingLive = false
                if (firstPictureAt == 0L) {
                    firstPictureAt = now()
                    logLine("first picture after ${(firstPictureAt - openedAt) / 1000.0}s")
                } else if (stoppedAt != 0L) {
                    val ms = now() - stoppedAt
                    stoppedMs += ms
                    logLine("moving again after ${ms / 1000.0}s")
                }
                stoppedAt = 0
            }
            Player.STATE_BUFFERING -> markStopped()
            // The end of what was saved. During a pause that can wait until somebody presses play.
            Player.STATE_ENDED -> if (tape.recording) { if (pausedAt == 0L) goLive() } else {
                markStopped()                             // a live channel only ends when the server gives up
                if (noDecoder.isEmpty()) {
                    lastError = "Channel ended"
                    scheduleRetry()
                }
            }
        }
        refresh()
    }

    private fun failed(error: PlaybackException) {
        if (pausedAt != 0L) {
            lost = true
            logLine("error ${error.errorCodeName} while paused")
            return refresh()
        }
        jumped = false
        goingLive = false
        markStopped()
        val answer = error.cause as? HttpDataSource.InvalidResponseCodeException
        val code = answer?.responseCode
        lastError = if (channel.antenna) antennaError(answer) else when (code) {
            429, 503 ->
                if ("in use" in String(answer.responseBody)) "Something else is using the one live stream. This starts when it is free"
                else "This channel is not on right now"
            null -> "Lost connection"
            else -> "IPTV Manager answered $code"
        }
        logLine("error ${error.errorCodeName} http=$code")
        scheduleRetry()
    }

    /** An HDHomeRun says why in a header, such as "805 All Tuners In Use". */
    private fun antennaError(answer: HttpDataSource.InvalidResponseCodeException?): String {
        val why = answer?.headerFields?.entries?.find { it.key.equals("X-HDHomeRun-Error", true) }?.value?.firstOrNull() ?: ""
        return when {
            answer == null -> "Lost the antenna box"
            "In Use" in why -> "All antenna tuners are busy. This starts when one is free"
            else -> "No signal on this channel"
        }
    }

    private fun scheduleRetry() {
        if (released) return
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, minOf(settings.retrySeconds * 1000L shl minOf(retries++, 4), 15_000L.coerceAtLeast(settings.retrySeconds * 1000L)))
    }

    private fun markStopped() {
        if (firstPictureAt != 0L && stoppedAt == 0L && !jumped && pausedAt == 0L) {
            stoppedAt = now()
            stops++
            logLine("picture stopped")
        }
    }

    private fun refresh() {
        tape.shows(at())
        val pausedNow = if (pausedAt != 0L) now() - pausedAt else 0
        val stoppedNow = if (stoppedAt != 0L) now() - stoppedAt else 0
        status = Status(
            message = when {
                noDecoder.isNotEmpty() -> "This device can't show this channel's video ($noDecoder)"
                note.isNotEmpty() -> note
                lastError.isNotEmpty() -> "$lastError. Still trying."
                firstPictureAt == 0L ->
                    "Starting ${channel.name}: ${player.totalBufferedDuration / 1000} of $startSeconds seconds ready"
                stoppedAt != 0L && channel.antenna -> "Antenna signal broke up. Waiting for more video."
                stoppedAt != 0L -> "Provider fell behind. Waiting for more video."
                goingLive -> "Going to live"
                else -> ""
            },
            aheadSeconds = player.totalBufferedDuration / 1000.0,
            stops = stops,
            stoppedSeconds = (stoppedMs + stoppedNow) / 1000.0,
            watchedSeconds = if (firstPictureAt == 0L) 0.0 else (now() - firstPictureAt - pausedMs - pausedNow) / 1000.0,
            paused = pausedAt != 0L,
            canGoBack = tape.recording,
            behindSeconds = (behindMs() / 1000).toInt(),
            holdsSeconds = if (pausedAt != 0L) tape.secondsLeft() else 0,
            savingStopped = tape.ended || lost,
            skipping = target != null,
        )
    }

    private fun logLine(what: String) {
        val s = status
        Log.i(TAG, "ch=${channel.key} speed=${player.playbackParameters.speed} preset=${preset.name} $what | ahead=%.1f stops=%d stopped=%.1f watched=%.0f dropped=%d"
            .format(player.totalBufferedDuration / 1000.0, stops, s.stoppedSeconds, s.watchedSeconds,
                player.videoDecoderCounters?.droppedBufferCount ?: 0))
    }

    fun release() {
        released = true
        refresh()
        if (firstPictureAt != 0L) report(id, status)
        logLine("closed")
        handler.removeCallbacksAndMessages(null)
        player.release()
        tape.close()
    }

    private fun now() = SystemClock.elapsedRealtime()

    companion object {
        const val TAG = "iptvme"
        const val REFILL_BELOW = 0.6
        const val JUMP_WAIT_MS = 500L
        const val NEAR_LIVE_MS = 3_000L
        const val MAX_BUFFER_MS = 60_000
        const val MAX_BUFFER_BYTES = 64 * 1024 * 1024
    }
}
