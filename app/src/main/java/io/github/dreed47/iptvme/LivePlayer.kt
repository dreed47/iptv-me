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
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory

data class Status(
    val message: String = "",
    val aheadSeconds: Double = 0.0,
    val stops: Int = 0,
    val stoppedSeconds: Double = 0.0,
    val watchedSeconds: Double = 0.0,
)

/** Plays one live channel with a chosen cushion and counts how often the picture stops. */
@OptIn(UnstableApi::class)
class LivePlayer(private val context: Context, private val channel: Channel, private val preset: Preset) {
    var status by mutableStateOf(Status(message = "Starting ${channel.name}"))
        private set

    val player: ExoPlayer = build()
    private val handler = Handler(Looper.getMainLooper())
    private val openedAt = now()
    private var firstPictureAt = 0L
    private var stoppedAt = 0L          // 0 while the picture is moving
    private var stops = 0
    private var stoppedMs = 0L
    private var lastError = ""
    private var retries = 0
    private var ticks = 0
    private var released = false

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            if (++ticks % 10 == 0) logLine("tick")
            handler.postDelayed(this, 1000)
        }
    }

    private val retry = Runnable { load() }

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) = stateChanged(state)
            override fun onPlayerError(error: PlaybackException) = failed(error)
        })
        load()
        handler.postDelayed(tick, 1000)
    }

    private fun build(): ExoPlayer {
        val startMs = preset.seconds * 1000
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(MAX_BUFFER_MS, MAX_BUFFER_MS, startMs, minOf(startMs, 10_000))
            .setTargetBufferBytes(MAX_BUFFER_BYTES)      // the TV has little memory to spare
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        return ExoPlayer.Builder(context).setLoadControl(loadControl).build().apply { playWhenReady = true }
    }

    private fun load() {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("iptv-me/${BuildConfig.VERSION_NAME}")
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(30_000)                    // the server waits up to 20 s for a first picture
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)
        player.setMediaSource(
            ProgressiveMediaSource.Factory(http, extractors)
                .createMediaSource(MediaItem.fromUri(Server.streamUrl(channel, preset)))
        )
        player.prepare()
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
                lastError = "Channel ended"
                scheduleRetry()
            }
        }
        refresh()
    }

    private fun failed(error: PlaybackException) {
        markStopped()
        val code = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        lastError = when (code) {
            429, 503 -> "Channel not available, or the provider is in use"
            null -> "Lost connection"
            else -> "IPTV Manager answered $code"
        }
        logLine("error ${error.errorCodeName} http=$code")
        scheduleRetry()
    }

    private fun scheduleRetry() {
        if (released) return
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, minOf(1000L shl minOf(retries++, 4), 15_000L))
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
                lastError.isNotEmpty() -> "$lastError. Trying again."
                firstPictureAt == 0L ->
                    "Starting ${channel.name}: ${player.totalBufferedDuration / 1000} of ${preset.seconds} seconds saved up"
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
        Log.i(TAG, "ch=${channel.number} preset=${preset.name} $what | ahead=%.1f stops=%d stopped=%.1f watched=%.0f dropped=%d"
            .format(player.totalBufferedDuration / 1000.0, stops, s.stoppedSeconds, s.watchedSeconds,
                player.videoDecoderCounters?.droppedBufferCount ?: 0))
    }

    fun release() {
        released = true
        logLine("closed")
        handler.removeCallbacksAndMessages(null)
        player.release()
    }

    private fun now() = SystemClock.elapsedRealtime()

    companion object {
        const val TAG = "iptvme"
        const val MAX_BUFFER_MS = 60_000
        const val MAX_BUFFER_BYTES = 64 * 1024 * 1024
    }
}
