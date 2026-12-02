package com.multistream.cam.rtmp

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import com.multistream.cam.engine.DestConfig
import com.multistream.cam.engine.MediaSink
import com.multistream.cam.engine.SinkState
import com.multistream.cam.engine.VideoEncoder
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Streams to one RTMP destination. Reconnects automatically, drops frames
 * and lowers the encoder bitrate when the upload can't keep up.
 */
class RtmpSink(private val cfg: DestConfig) : MediaSink {
    /** Set right after the encoder is created. */
    @Volatile var encoder: VideoEncoder? = null

    private class Packet(val video: Boolean, val data: ByteArray, val ptsUs: Long, val key: Boolean)

    private val queue = LinkedBlockingQueue<Packet>()
    private val queuedBytes = AtomicLong()
    @Volatile private var running = true
    @Volatile private var publishing = false
    @Volatile private var dropUntilKey = false
    @Volatile private var sps: ByteArray? = null
    @Volatile private var pps: ByteArray? = null
    @Volatile private var aacConfig: ByteArray? = null
    @Volatile private var client: RtmpClient? = null
    @Volatile private var state = "מתחבר..."
    @Volatile private var error: String? = null
    @Volatile private var kbps = 0
    @Volatile private var droppedFrames = 0
    @Volatile private var reconnects = 0
    private val maxBitrate = cfg.bitrate
    @Volatile private var targetBitrate = cfg.bitrate

    private val thread = Thread({ run() }, "rtmp-${cfg.type.key}").also { it.start() }

    // ------------------------------------------------------------------ input (encoder threads)

    override fun onVideoFormat(format: MediaFormat) {
        val nals = ArrayList<ByteArray>()
        format.getByteBuffer("csd-0")?.let { nals += splitAnnexB(toArray(it)) }
        format.getByteBuffer("csd-1")?.let { nals += splitAnnexB(toArray(it)) }
        for (n in nals) {
            if (n.isEmpty()) continue
            when (n[0].toInt() and 0x1f) {
                7 -> sps = n
                8 -> pps = n
            }
        }
    }

    override fun onAudioFormat(format: MediaFormat) {
        format.getByteBuffer("csd-0")?.let { aacConfig = toArray(it) }
    }

    override fun onVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (!publishing) return
        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        val limit = maxBitrate / 8L * 4 // ~4 seconds of video
        if (queuedBytes.get() > limit) dropUntilKey = true
        if (dropUntilKey) {
            if (!key || queuedBytes.get() > limit / 2) {
                droppedFrames++
                return
            }
            dropUntilKey = false
        }
        val data = ByteArray(info.size)
        buf.get(data)
        queuedBytes.addAndGet(data.size.toLong())
        queue.offer(Packet(true, data, info.presentationTimeUs, key))
    }

    override fun onAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (!publishing) return
        val data = ByteArray(info.size)
        buf.get(data)
        queuedBytes.addAndGet(data.size.toLong())
        queue.offer(Packet(false, data, info.presentationTimeUs, false))
    }

    // ------------------------------------------------------------------ network thread

    private fun run() {
        var backoff = 1000L
        while (running) {
            val c = try {
                state = if (reconnects == 0) "מתחבר..." else "מתחבר מחדש..."
                RtmpClient(cfg.url, cfg.key).also { it.connect() }
            } catch (e: Exception) {
                Log.w(TAG, "connect failed", e)
                error = friendlyError(e)
                if (!running) break
                sleep(backoff)
                backoff = minOf(backoff * 2, 10_000)
                reconnects++
                continue
            }
            client = c
            if (!running) { c.closeGracefully(); break }
            error = null
            backoff = 1000
            try {
                stream(c)
            } catch (e: Exception) {
                if (running) {
                    Log.w(TAG, "stream error", e)
                    error = c.readerError ?: "החיבור נותק – מתחבר מחדש"
                }
            } finally {
                publishing = false
                c.close()
                client = null
                queue.clear()
                queuedBytes.set(0)
            }
            if (running) {
                reconnects++
                sleep(1000)
            }
        }
    }

    private fun stream(c: RtmpClient) {
        state = "ממתין לווידאו..."
        // Wait for codec configs (normally already available).
        val deadline = System.currentTimeMillis() + 10_000
        while (running && (sps == null || pps == null) && System.currentTimeMillis() < deadline) sleep(50)
        val s = sps ?: throw RtmpException("אין נתוני ווידאו")
        val p = pps!!

        c.sendMetadata(
            mapOf(
                "duration" to 0,
                "width" to cfg.width,
                "height" to cfg.height,
                "videodatarate" to maxBitrate / 1000,
                "framerate" to cfg.fps,
                "videocodecid" to 7,
                "audiodatarate" to 160,
                "audiosamplerate" to 48000,
                "audiosamplesize" to 16,
                "stereo" to true,
                "audiocodecid" to 10,
                "encoder" to "MultiStreamCam",
            )
        )
        val seq = avcSequenceHeader(s, p)
        c.sendVideo(0, seq, seq.size)
        aacConfig?.let {
            val a = ByteArray(2 + it.size)
            a[0] = 0xAF.toByte(); a[1] = 0
            System.arraycopy(it, 0, a, 2, it.size)
            c.sendAudio(0, a, a.size)
        }

        queue.clear()
        queuedBytes.set(0)
        dropUntilKey = false
        publishing = true
        encoder?.requestKeyFrame()
        state = "LIVE"

        var baseUs = -1L
        var lastVideoMs = -1L
        var lastAudioMs = -1L
        var buf = ByteArray(256 * 1024)
        var lastStatT = System.currentTimeMillis()
        var lastStatBytes = c.bytesSent
        var calmSeconds = 0
        var lastKeyReq = System.currentTimeMillis()

        while (running && !c.isClosed) {
            val pkt = queue.poll(200, TimeUnit.MILLISECONDS)
            if (pkt != null) {
                queuedBytes.addAndGet(-pkt.data.size.toLong())
                if (baseUs < 0) {
                    if (!(pkt.video && pkt.key)) {
                        if (System.currentTimeMillis() - lastKeyReq > 1000) {
                            encoder?.requestKeyFrame(); lastKeyReq = System.currentTimeMillis()
                        }
                        continue
                    }
                    baseUs = pkt.ptsUs
                }
                val ts = (pkt.ptsUs - baseUs) / 1000
                if (ts < 0) continue
                if (pkt.video) {
                    if (ts < lastVideoMs) continue
                    lastVideoMs = ts
                    val need = pkt.data.size + pkt.data.size / 3 + 64
                    if (buf.size < need) buf = ByteArray(need * 2)
                    val len = avcFrame(pkt.data, pkt.key, buf)
                    c.sendVideo(ts, buf, len)
                } else {
                    if (ts < lastAudioMs) continue
                    lastAudioMs = ts
                    val need = pkt.data.size + 2
                    if (buf.size < need) buf = ByteArray(need * 2)
                    buf[0] = 0xAF.toByte(); buf[1] = 1
                    System.arraycopy(pkt.data, 0, buf, 2, pkt.data.size)
                    c.sendAudio(ts, buf, need)
                }
            }

            val now = System.currentTimeMillis()
            if (now - lastStatT >= 1000) {
                val sent = c.bytesSent
                kbps = ((sent - lastStatBytes) * 8 / (now - lastStatT)).toInt()
                lastStatBytes = sent
                lastStatT = now
                adaptBitrate(calmSeconds).also { calmSeconds = it }
            }
        }
        c.readerError?.let { throw RtmpException(it) }
    }

    /** Lowers bitrate when the upload queue grows, raises it back slowly. Returns calm-second counter. */
    private fun adaptBitrate(calm: Int): Int {
        val enc = encoder ?: return 0
        val queuedSec = queuedBytes.get() * 8.0 / targetBitrate
        var calmSeconds = calm
        if (queuedSec > 1.0) {
            targetBitrate = maxOf((targetBitrate * 0.75).toInt(), (maxBitrate * 0.25).toInt())
            enc.setBitrate(targetBitrate)
            calmSeconds = 0
        } else if (queuedSec < 0.3) {
            calmSeconds++
            if (calmSeconds >= 5 && targetBitrate < maxBitrate) {
                targetBitrate = minOf((targetBitrate * 1.1).toInt(), maxBitrate)
                enc.setBitrate(targetBitrate)
                calmSeconds = 0
            }
        } else calmSeconds = 0
        return calmSeconds
    }

    override fun stop() {
        running = false
        publishing = false
        client?.closeGracefully()
        thread.interrupt()
        thread.join(2000)
        client?.close()
    }

    override fun status(): String {
        error?.let { if (!publishing) return it }
        if (!publishing) return state
        val mbps = "%.1f".format(kbps / 1000.0)
        val reduced = if (targetBitrate < maxBitrate * 0.95) " ↓" else ""
        return "${mbps} Mbps$reduced"
    }

    override fun hasError(): Boolean = error != null && !publishing

    override fun state(): SinkState = when {
        publishing -> SinkState.ACTIVE
        error != null -> SinkState.ERROR
        else -> SinkState.STARTING
    }

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    private fun friendlyError(e: Exception): String = when {
        e is UnknownHostException -> "אין חיבור לאינטרנט / כתובת שרת שגויה"
        e is IllegalArgumentException -> e.message ?: "הגדרות שגויות"
        e is RtmpException -> e.message ?: "שגיאת שרת"
        e.message?.contains("timed out", true) == true -> "השרת לא מגיב"
        else -> "שגיאת חיבור: ${e.message}"
    }

    companion object {
        private const val TAG = "RtmpSink"

        private fun toArray(b: ByteBuffer): ByteArray {
            val d = b.duplicate(); d.position(0)
            val a = ByteArray(d.remaining()); d.get(a); return a
        }

        /** Splits an Annex-B byte stream into NAL units (without start codes). */
        fun splitAnnexB(d: ByteArray): List<ByteArray> {
            val starts = ArrayList<Int>() // index of first NAL byte
            val scStarts = ArrayList<Int>() // index of the start code
            var i = 0
            while (i + 2 < d.size) {
                if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) {
                    val sc = if (i > 0 && d[i - 1].toInt() == 0) i - 1 else i
                    scStarts += sc; starts += i + 3
                    i += 3
                } else i++
            }
            if (starts.isEmpty()) return listOf(d) // already raw NAL
            val res = ArrayList<ByteArray>()
            for (k in starts.indices) {
                val end = if (k + 1 < starts.size) scStarts[k + 1] else d.size
                if (end > starts[k]) res += d.copyOfRange(starts[k], end)
            }
            return res
        }

        fun avcSequenceHeader(sps: ByteArray, pps: ByteArray): ByteArray {
            val b = ByteArray(5 + 11 + sps.size + pps.size)
            var o = 0
            b[o++] = 0x17; b[o++] = 0; b[o++] = 0; b[o++] = 0; b[o++] = 0
            b[o++] = 1
            b[o++] = sps.getOrElse(1) { 0x42.toByte() }
            b[o++] = sps.getOrElse(2) { 0.toByte() }
            b[o++] = sps.getOrElse(3) { 0x1f.toByte() }
            b[o++] = 0xFF.toByte()
            b[o++] = 0xE1.toByte()
            b[o++] = (sps.size shr 8).toByte(); b[o++] = sps.size.toByte()
            System.arraycopy(sps, 0, b, o, sps.size); o += sps.size
            b[o++] = 1
            b[o++] = (pps.size shr 8).toByte(); b[o++] = pps.size.toByte()
            System.arraycopy(pps, 0, b, o, pps.size)
            return b
        }

        /** Converts an Annex-B access unit into an FLV AVC video tag body. Returns length. */
        fun avcFrame(annexB: ByteArray, key: Boolean, out: ByteArray): Int {
            var o = 0
            out[o++] = (if (key) 0x17 else 0x27).toByte()
            out[o++] = 1; out[o++] = 0; out[o++] = 0; out[o++] = 0
            for (nal in splitAnnexB(annexB)) {
                if (nal.isEmpty()) continue
                val t = nal[0].toInt() and 0x1f
                if (t == 7 || t == 8 || t == 9) continue // SPS/PPS sent in header, AUD not needed
                val n = nal.size
                out[o++] = (n ushr 24).toByte(); out[o++] = (n shr 16).toByte()
                out[o++] = (n shr 8).toByte(); out[o++] = n.toByte()
                System.arraycopy(nal, 0, out, o, n); o += n
            }
            return o
        }
    }
}
