package com.multistream.cam.engine

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface

/** H.264 hardware encoder fed through an input Surface; output goes to one sink. */
class VideoEncoder(
    val width: Int,
    val height: Int,
    val fps: Int,
    bitrate: Int,
    private val forStreaming: Boolean,
    private val sink: MediaSink,
) {
    private val codec: MediaCodec
    val inputSurface: Surface
    @Volatile private var running = true
    private val thread: Thread
    @Volatile var currentBitrate = bitrate
        private set

    init {
        val mime = MediaFormat.MIMETYPE_VIDEO_AVC
        codec = MediaCodec.createEncoderByType(mime)
        val caps = try {
            codec.codecInfo.getCapabilitiesForType(mime)
        } catch (e: Exception) {
            null
        }
        val vcaps = caps?.videoCapabilities
        if (vcaps != null && !vcaps.isSizeSupported(width, height)) {
            codec.release()
            throw IllegalArgumentException("הרזולוציה ${width}x$height לא נתמכת במכשיר")
        }
        var br = bitrate
        if (vcaps != null) br = br.coerceIn(vcaps.bitrateRange.lower, vcaps.bitrateRange.upper)
        currentBitrate = br

        fun baseFormat(): MediaFormat = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, br)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (forStreaming) 2 else 1)
            if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            val enc = caps?.encoderCapabilities
            val mode = if (forStreaming) MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
            else MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            if (enc != null && enc.isBitrateModeSupported(mode)) setInteger(MediaFormat.KEY_BITRATE_MODE, mode)
        }

        // Prefer High profile for quality, fall back to the encoder default.
        var configured = false
        val supportsHigh = caps?.profileLevels?.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
        } == true
        if (supportsHigh) {
            try {
                val f = baseFormat()
                f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
                f.setInteger(MediaFormat.KEY_LEVEL, levelFor(width, height, fps))
                codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                configured = true
            } catch (e: Exception) {
                Log.w(TAG, "High profile failed, falling back", e)
                codec.reset()
            }
        }
        if (!configured) codec.configure(baseFormat(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

        inputSurface = codec.createInputSurface()
        codec.start()
        thread = Thread({ drainLoop() }, "venc-${width}x$height")
        thread.start()
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val idx = try {
                codec.dequeueOutputBuffer(info, 10_000)
            } catch (e: Exception) {
                Log.e(TAG, "dequeue failed", e)
                break
            }
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> sink.onVideoFormat(codec.outputFormat)
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buf != null && info.size > 0 && !isConfig) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        try {
                            sink.onVideo(buf, info)
                        } catch (e: Exception) {
                            Log.e(TAG, "sink error", e)
                        }
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }
    }

    fun setBitrate(bps: Int) {
        if (bps == currentBitrate) return
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps) })
            currentBitrate = bps
        } catch (e: Exception) {
            Log.w(TAG, "setBitrate failed", e)
        }
    }

    fun requestKeyFrame() {
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (e: Exception) {
            Log.w(TAG, "requestKeyFrame failed", e)
        }
    }

    fun stop() {
        try {
            codec.signalEndOfInputStream()
        } catch (_: Exception) {
        }
        // Give the drain loop a moment to flush the last frames.
        thread.join(1500)
        running = false
        thread.join(500)
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        codec.release()
        inputSurface.release()
    }

    companion object {
        private const val TAG = "VideoEncoder"

        private fun levelFor(w: Int, h: Int, fps: Int): Int {
            val mbps = (w / 16.0) * (h / 16.0) * fps // macroblocks per second
            return when {
                mbps <= 108_000 -> MediaCodecInfo.CodecProfileLevel.AVCLevel31
                mbps <= 245_760 -> MediaCodecInfo.CodecProfileLevel.AVCLevel4
                mbps <= 522_240 -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
                mbps <= 983_040 -> MediaCodecInfo.CodecProfileLevel.AVCLevel51
                else -> MediaCodecInfo.CodecProfileLevel.AVCLevel52
            }
        }

        @Suppress("unused")
        fun hasAvcEncoder(): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any {
            it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) }
        }
    }
}
