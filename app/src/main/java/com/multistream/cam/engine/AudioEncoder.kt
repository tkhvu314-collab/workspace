package com.multistream.cam.engine

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList

/** Records the microphone once and fans the AAC output out to every sink. */
class AudioEncoder(private val sinks: CopyOnWriteArrayList<MediaSink>) {
    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile var error: String? = null
        private set
    @Volatile private var lastFormat: MediaFormat? = null

    /** Adds a sink while running; it first receives the current audio format. */
    fun addSink(s: MediaSink) {
        lastFormat?.let { s.onAudioFormat(it) }
        sinks.add(s)
    }

    fun removeSink(s: MediaSink) {
        sinks.remove(s)
    }

    fun start() {
        running = true
        thread = Thread({ loop() }, "audio").also { it.start() }
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val rate = SAMPLE_RATE
        val channels = 2
        val chMask = AudioFormat.CHANNEL_IN_STEREO
        val minBuf = AudioRecord.getMinBufferSize(rate, chMask, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.CAMCORDER, rate, chMask,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 4, 16384)
            )
        } catch (e: Exception) {
            error = "מיקרופון: ${e.message}"
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            error = "לא ניתן לפתוח את המיקרופון"
            record.release()
            return
        }
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        record.startRecording()

        val frameBytes = 1024 * channels * 2
        val pcm = ByteArray(frameBytes)
        val info = MediaCodec.BufferInfo()
        var totalFrames = 0L
        var anchorUs = -1L
        try {
            while (running) {
                val n = record.read(pcm, 0, frameBytes)
                if (n <= 0) continue
                if (anchorUs < 0) {
                    // nanoTime clock, same as the video timestamps.
                    anchorUs = System.nanoTime() / 1000 - (n / (channels * 2)) * 1_000_000L / rate
                }
                val ptsUs = anchorUs + totalFrames * 1_000_000L / rate
                totalFrames += n / (channels * 2)

                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val ib = codec.getInputBuffer(inIdx)!!
                    ib.clear()
                    ib.put(pcm, 0, n)
                    codec.queueInputBuffer(inIdx, 0, n, ptsUs, 0)
                }
                drain(codec, info)
            }
        } catch (e: Exception) {
            Log.e(TAG, "audio loop", e)
            error = "שגיאת שמע: ${e.message}"
        } finally {
            try { record.stop() } catch (_: Exception) {}
            record.release()
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
        }
    }

    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 0)
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = codec.outputFormat
                lastFormat = f
                sinks.forEach { it.onAudioFormat(f) }
            } else if (idx >= 0) {
                val buf = codec.getOutputBuffer(idx)
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (buf != null && info.size > 0 && !isConfig) {
                    for (s in sinks) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        try { s.onAudio(buf, info) } catch (e: Exception) { Log.e(TAG, "sink", e) }
                    }
                }
                codec.releaseOutputBuffer(idx, false)
            } else {
                return
            }
        }
    }

    fun stop() {
        running = false
        thread?.join(2000)
        thread = null
    }

    companion object {
        private const val TAG = "AudioEncoder"
        const val SAMPLE_RATE = 48000
    }
}
