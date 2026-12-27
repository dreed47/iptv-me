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
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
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
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import java.util.UUID

data class Status(
    val message: String = "",
    val aheadSeconds: Double = 0.0,
    val stops: Int = 0,
    val stoppedSeconds: Double = 0.0,
    val watchedSeconds: Double = 0.0,
)

/** Plays one live channel with a chosen cushion and counts how often the picture stops. */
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

    private val tick = object : Runnable {
        override fun run() {
            adjustSpeed()
            refresh()
            if (++ticks % 10 == 0) logLine("tick")
            if (ticks % 60 == 0 && firstPictureAt != 0L) report(id, status)
            handler.postDelayed(this, 1000)
        }
    }

    private val retry = Runnable { load() }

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
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("iptv-me/${BuildConfig.VERSION_NAME}")
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(30_000)                    // the server waits up to 20 s for a first picture
        val extractors = DefaultExtractorsFactory()
            // Captions travel inside the picture, and many channels don't announce them. So always look for the main ones.
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS)
            .setTsSubtitleFormats(listOf(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).setAccessibilityChannel(1).build()))
        player.setMediaSource(
            ProgressiveMediaSource.Factory(http, extractors)
                .createMediaSource(MediaItem.fromUri(url))
        )
        player.prepare()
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
        val want = if (filling) ahead < cushion else ahead < cushion * REFILL_BELOW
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
            Player.STATE_ENDED -> {                       // a live channel only ends when the server gives up
                markStopped()
                if (noDecoder.isEmpty()) {
                    lastError = "Channel ended"
                    scheduleRetry()
                }
            }
        }
        refresh()
    }

    private fun failed(error: PlaybackException) {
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
        if (firstPictureAt != 0L && stoppedAt == 0L) {
            stoppedAt = now()
            stops++
            logLine("picture stopped")
        }
    }

    private fun refresh() {
        val stoppedNow = if (stoppedAt != 0L) now() - stoppedAt else 0
        status = Status(
            message = when {
                noDecoder.isNotEmpty() -> "This device can't show this channel's video ($noDecoder)"
                lastError.isNotEmpty() -> "$lastError. Still trying."
                firstPictureAt == 0L ->
                    "Starting ${channel.name}: ${player.totalBufferedDuration / 1000} of $startSeconds seconds ready"
                stoppedAt != 0L && channel.antenna -> "Antenna signal broke up. Waiting for more video."
                stoppedAt != 0L -> "Provider fell behind. Waiting for more video."
                else -> ""
            },
            aheadSeconds = player.totalBufferedDuration / 1000.0,
            stops = stops,
            stoppedSeconds = (stoppedMs + stoppedNow) / 1000.0,
            watchedSeconds = if (firstPictureAt == 0L) 0.0 else (now() - firstPictureAt) / 1000.0,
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
    }

    private fun now() = SystemClock.elapsedRealtime()

    companion object {
        const val TAG = "iptvme"
        const val REFILL_BELOW = 0.6
        const val MAX_BUFFER_MS = 60_000
        const val MAX_BUFFER_BYTES = 64 * 1024 * 1024
    }
}
