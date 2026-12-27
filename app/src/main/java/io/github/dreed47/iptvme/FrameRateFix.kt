package io.github.dreed47.iptvme

import android.content.Context
import android.media.MediaFormat
import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import androidx.media3.container.ParsableNalUnitBitArray
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/** No TV channel is faster than this, so a higher claim is a broken header. */
private const val FASTEST_REAL_RATE = 120.0
const val USUAL_RATE = 30

/**
 * Some channels claim a nonsense frame rate (90,000 pictures a second). The Hisense believes it, moves its panel off
 * 60 Hz, and then drops pictures. This tells the decoder a normal rate for those channels and leaves the rest alone.
 */
@OptIn(UnstableApi::class)
class FrameRateFixRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildVideoRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
    ) {
        out.add(FrameRateFixRenderer(
            MediaCodecVideoRenderer.Builder(context)
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                .setEnableDecoderFallback(enableDecoderFallback)
                .setEventHandler(eventHandler)
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
        ))
    }
}

@OptIn(UnstableApi::class)
private class FrameRateFixRenderer(builder: Builder) : MediaCodecVideoRenderer(builder) {
    override fun getMediaFormat(
        format: Format, codecMimeType: String, codecMaxValues: CodecMaxValues, codecOperatingRate: Float,
        deviceNeedsNoPostProcessWorkaround: Boolean, tunnelingAudioSessionId: Int,
    ): MediaFormat {
        val result = super.getMediaFormat(
            format, codecMimeType, codecMaxValues, codecOperatingRate, deviceNeedsNoPostProcessWorkaround,
            tunnelingAudioSessionId,
        )
        val claimed = claimedFrameRate(format) ?: return result
        if (claimed > FASTEST_REAL_RATE) {
            Log.i(LivePlayer.TAG, "channel claims $claimed pictures a second, telling the decoder $USUAL_RATE")
            result.setInteger(MediaFormat.KEY_FRAME_RATE, USUAL_RATE)
        }
        return result
    }
}

@OptIn(UnstableApi::class)
private fun claimedFrameRate(format: Format): Double? {
    if (format.sampleMimeType != MimeTypes.VIDEO_H264) return null
    return format.initializationData.firstNotNullOfOrNull { claimedFrameRate(it) }
}

/** The frame rate an H.264 sequence header claims, or null when it claims none. [unit] starts with 00 00 01 or 00 00 00 01. */
@OptIn(UnstableApi::class)
fun claimedFrameRate(unit: ByteArray): Double? = try {
    val start = unit.indexOfFirst { it.toInt() != 0 } + 1
    if (start < 3 || unit[start].toInt() and 0x1f != NalUnitUtil.H264_NAL_UNIT_TYPE_SPS) null
    else ParsableNalUnitBitArray(unit, start + 1, unit.size).readFrameRate()
} catch (e: RuntimeException) {      // a cut-off or damaged header claims nothing
    null
}

/** Walks the header in the order of H.264 sections 7.3.2.1.1 and E.1.1, because every field moves the next one. */
@OptIn(UnstableApi::class)
private fun ParsableNalUnitBitArray.readFrameRate(): Double? {
    val profile = readBits(8)
    skipBits(16)                                         // constraint flags and level
    readUnsignedExpGolombCodedInt()                      // id
    if (profile in setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138)) {
        val chroma = readUnsignedExpGolombCodedInt()
        if (chroma == 3) skipBit()
        readUnsignedExpGolombCodedInt()                  // luma depth
        readUnsignedExpGolombCodedInt()                  // chroma depth
        skipBit()
        if (readBit()) repeat(if (chroma == 3) 12 else 8) { if (readBit()) skipScalingList(if (it < 6) 16 else 64) }
    }
    readUnsignedExpGolombCodedInt()                      // frame number length
    when (readUnsignedExpGolombCodedInt()) {             // picture order type
        0 -> readUnsignedExpGolombCodedInt()
        1 -> {
            skipBit()
            readSignedExpGolombCodedInt()
            readSignedExpGolombCodedInt()
            repeat(readUnsignedExpGolombCodedInt()) { readSignedExpGolombCodedInt() }
        }
    }
    readUnsignedExpGolombCodedInt()                      // reference frames
    skipBit()
    readUnsignedExpGolombCodedInt()                      // width
    readUnsignedExpGolombCodedInt()                      // height
    if (!readBit()) skipBit()                            // interlaced
    skipBit()
    if (readBit()) repeat(4) { readUnsignedExpGolombCodedInt() }     // cropping
    if (!readBit()) return null                          // no extra information, so no frame rate
    if (readBit() && readBits(8) == 255) skipBits(32)    // picture shape
    if (readBit()) skipBit()                             // overscan
    if (readBit()) {                                     // colors
        skipBits(4)
        if (readBit()) skipBits(24)
    }
    if (readBit()) repeat(2) { readUnsignedExpGolombCodedInt() }     // chroma position
    if (!readBit()) return null
    val unitsInTick = readUnsigned32()
    val timeScale = readUnsigned32()
    return if (unitsInTick == 0L || timeScale == 0L) null else timeScale / (2.0 * unitsInTick)
}

@OptIn(UnstableApi::class)
private fun ParsableNalUnitBitArray.readUnsigned32() = (readBits(16).toLong() shl 16) or readBits(16).toLong()

@OptIn(UnstableApi::class)
private fun ParsableNalUnitBitArray.skipScalingList(size: Int) {
    var last = 8
    var next = 8
    repeat(size) {
        if (next != 0) next = (last + readSignedExpGolombCodedInt() + 256) % 256
        if (next != 0) last = next
    }
}
