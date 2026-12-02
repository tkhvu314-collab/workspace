package com.multistream.cam.rtmp

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Random
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class RtmpException(msg: String) : IOException(msg)

/**
 * Small RTMP / RTMPS publisher.
 * Usage: connect() (blocking, performs handshake + connect + createStream + publish),
 * then sendVideo / sendAudio from one thread, then close().
 */
class RtmpClient(serverUrl: String, streamKey: String) {
    private val host: String
    private val port: Int
    private val secure: Boolean
    private val app: String
    private val tcUrl: String
    private val streamName: String

    private var socket: Socket? = null
    private lateinit var out: OutputStream
    private lateinit var input: DataInputStream
    private val writeLock = Any()

    private var outChunkSize = 128
    private var inChunkSize = 128
    private var windowAckSize = 0
    private var bytesRead = 0L
    private var lastAckSent = 0L
    private var streamId = 0
    @Volatile var bytesSent = 0L
        private set
    @Volatile private var closed = false
    private var readerThread: Thread? = null
    @Volatile var readerError: String? = null
        private set

    init {
        var url = serverUrl.trim()
        var key = streamKey.trim()
        val uri = URI(url.replace(" ", "%20"))
        val scheme = (uri.scheme ?: "rtmp").lowercase()
        require(scheme == "rtmp" || scheme == "rtmps") { "כתובת חייבת להתחיל ב-rtmp:// או rtmps://" }
        secure = scheme == "rtmps"
        host = uri.host ?: throw IllegalArgumentException("כתובת שרת לא תקינה")
        port = if (uri.port > 0) uri.port else if (secure) 443 else 1935
        var path = (uri.rawPath ?: "").trim('/')
        if (key.isEmpty()) {
            // Full URL that already contains the key as the last segment.
            val i = path.lastIndexOf('/')
            require(i > 0) { "חסר מפתח שידור" }
            key = path.substring(i + 1) + (uri.rawQuery?.let { "?$it" } ?: "")
            path = path.substring(0, i)
            url = url.substring(0, url.indexOf(path) + path.length)
        }
        app = path
        tcUrl = url.trimEnd('/')
        streamName = key
    }

    // ------------------------------------------------------------------ connect

    fun connect(timeoutMs: Int = 10_000) {
        val s = Socket()
        s.tcpNoDelay = true
        s.sendBufferSize = 512 * 1024
        s.connect(InetSocketAddress(host, port), timeoutMs)
        val sock: Socket = if (secure) {
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(s, host, port, true) as SSLSocket
            ssl.startHandshake()
            ssl
        } else s
        sock.soTimeout = timeoutMs
        socket = sock
        out = BufferedOutputStream(sock.getOutputStream(), 64 * 1024)
        input = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))

        handshake()

        // Bigger chunks = less overhead.
        sendControl(1, int32(4096))
        outChunkSize = 4096

        sendCommand(
            3, 0, "connect", 1, mapOf(
                "app" to app,
                "type" to "nonprivate",
                "flashVer" to "FMLE/3.0 (compatible; FMSc/1.0)",
                "swfUrl" to tcUrl,
                "tcUrl" to tcUrl,
            )
        )
        waitFor { name, txn, _ -> name == "_result" && txn == 1.0 }

        sendCommand(3, 0, "releaseStream", 2, null, streamName)
        sendCommand(3, 0, "FCPublish", 3, null, streamName)
        sendCommand(3, 0, "createStream", 4, null)
        waitFor { name, txn, args ->
            if (name == "_result" && txn == 4.0) {
                streamId = (args.getOrNull(1) as? Double)?.toInt() ?: 1
                true
            } else false
        }

        sendCommand(4, streamId, "publish", 5, null, streamName, "live")
        waitFor { name, _, args ->
            if (name == "onStatus") {
                val code = (args.getOrNull(1) as? Map<*, *>)?.get("code") as? String ?: ""
                if (code == "NetStream.Publish.Start") true
                else if (code.contains("Fail") || code.contains("BadName") || code.contains("Rejected") ||
                    code.contains("Denied")
                ) throw RtmpException("השרת דחה את השידור ($code) – בדוק את מפתח השידור")
                else false
            } else false
        }

        sock.soTimeout = 0
        readerThread = Thread({ readerLoop() }, "rtmp-reader").also { it.isDaemon = true; it.start() }
    }

    private fun handshake() {
        val c1 = ByteArray(1536)
        Random().nextBytes(c1)
        val t = (System.currentTimeMillis() / 1000).toInt()
        c1[0] = (t ushr 24).toByte(); c1[1] = (t shr 16).toByte(); c1[2] = (t shr 8).toByte(); c1[3] = t.toByte()
        c1[4] = 0; c1[5] = 0; c1[6] = 0; c1[7] = 0
        out.write(3)
        out.write(c1)
        out.flush()
        val s0 = input.readUnsignedByte()
        if (s0 != 3) throw RtmpException("גרסת RTMP לא נתמכת ($s0)")
        val s1 = ByteArray(1536)
        input.readFully(s1)
        out.write(s1) // C2 = echo of S1
        out.flush()
        val s2 = ByteArray(1536)
        input.readFully(s2)
    }

    private fun waitFor(pred: (String, Double, List<Any?>) -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            val msg = readMessage() ?: continue
            if (msg.type == 20) {
                val vals = Amf0.decodeAll(msg.data)
                val name = vals.getOrNull(0) as? String ?: continue
                val txn = vals.getOrNull(1) as? Double ?: 0.0
                val args = if (vals.size > 2) vals.subList(2, vals.size) else emptyList()
                if (name == "_error") {
                    val info = args.getOrNull(1) as? Map<*, *>
                    throw RtmpException("השרת החזיר שגיאה: ${info?.get("description") ?: info?.get("code") ?: ""}")
                }
                if (pred(name, txn, args)) return
            }
        }
        throw RtmpException("השרת לא הגיב בזמן")
    }

    // ------------------------------------------------------------------ reading

    private class InChunk {
        var ts = 0L
        var delta = 0L
        var len = 0
        var type = 0
        var sid = 0
        var extended = false
        var buf: ByteArray? = null
        var read = 0
    }

    class Message(val type: Int, val data: ByteArray)

    private val chunks = HashMap<Int, InChunk>()

    private fun readByteCounted(): Int { bytesRead++; return input.readUnsignedByte() }
    private fun readN(n: Int): Long {
        var v = 0L
        repeat(n) { v = (v shl 8) or readByteCounted().toLong() }
        return v
    }

    /** Reads one chunk; returns a message when one is complete. Handles protocol control messages. */
    private fun readMessage(): Message? {
        val b = readByteCounted()
        val fmt = b ushr 6
        var csid = b and 0x3f
        if (csid == 0) csid = 64 + readByteCounted()
        else if (csid == 1) { val lo = readByteCounted(); csid = 64 + lo + readByteCounted() * 256 }
        val c = chunks.getOrPut(csid) { InChunk() }
        val newMsg = c.read == 0
        when (fmt) {
            0 -> {
                var ts = readN(3); c.len = readN(3).toInt(); c.type = readByteCounted()
                val s = readN(4).toInt()
                c.sid = Integer.reverseBytes(s)
                c.extended = ts == 0xFFFFFFL
                if (c.extended) ts = readN(4)
                c.ts = ts; c.delta = 0
            }
            1 -> {
                var d = readN(3); c.len = readN(3).toInt(); c.type = readByteCounted()
                c.extended = d == 0xFFFFFFL
                if (c.extended) d = readN(4)
                c.delta = d; if (newMsg) c.ts += d
            }
            2 -> {
                var d = readN(3)
                c.extended = d == 0xFFFFFFL
                if (c.extended) d = readN(4)
                c.delta = d; if (newMsg) c.ts += d
            }
            else -> {
                if (c.extended) readN(4)
                if (newMsg) c.ts += c.delta
            }
        }
        if (newMsg) c.buf = ByteArray(c.len)
        val buf = c.buf!!
        val n = minOf(inChunkSize, c.len - c.read)
        input.readFully(buf, c.read, n)
        bytesRead += n
        c.read += n
        maybeAck()
        if (c.read < c.len) return null
        c.read = 0
        val msg = Message(c.type, buf)
        handleControl(msg)
        return msg
    }

    private fun maybeAck() {
        if (windowAckSize > 0 && bytesRead - lastAckSent >= windowAckSize) {
            lastAckSent = bytesRead
            sendControl(3, int32(bytesRead.toInt()))
        }
    }

    private fun handleControl(m: Message) {
        val d = m.data
        when (m.type) {
            1 -> if (d.size >= 4) inChunkSize = readInt(d, 0) and 0x7fffffff
            5 -> if (d.size >= 4) windowAckSize = readInt(d, 0)
            6 -> sendControl(5, int32(2_500_000))
            4 -> if (d.size >= 6) {
                val ev = ((d[0].toInt() and 0xff) shl 8) or (d[1].toInt() and 0xff)
                if (ev == 6) { // ping request -> pong
                    val p = ByteArray(6)
                    p[1] = 7
                    System.arraycopy(d, 2, p, 2, 4)
                    sendControl(4, p)
                }
            }
        }
    }

    private fun readerLoop() {
        try {
            while (!closed) {
                val m = readMessage() ?: continue
                if (m.type == 20) {
                    val vals = Amf0.decodeAll(m.data)
                    if (vals.getOrNull(0) == "onStatus") {
                        val code = (vals.getOrNull(3) as? Map<*, *>)?.get("code") as? String ?: ""
                        if (code.contains("Fail") || code.contains("Error") || code.contains("Unpublish")) {
                            readerError = "השרת סגר את השידור ($code)"
                            close()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (!closed) {
                readerError = "החיבור נותק"
                Log.w(TAG, "reader", e)
                close()
            }
        }
    }

    // ------------------------------------------------------------------ writing

    private fun int32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun readInt(d: ByteArray, o: Int) =
        ((d[o].toInt() and 0xff) shl 24) or ((d[o + 1].toInt() and 0xff) shl 16) or
            ((d[o + 2].toInt() and 0xff) shl 8) or (d[o + 3].toInt() and 0xff)

    private fun sendControl(type: Int, payload: ByteArray) =
        writeMessage(2, type, 0, 0, payload, 0, payload.size)

    private fun sendCommand(csid: Int, sid: Int, name: String, txn: Int, vararg args: Any?) {
        val p = Amf0.encode(name, txn, *args)
        writeMessage(csid, 20, sid, 0, p, 0, p.size)
    }

    fun sendMetadata(meta: Map<String, Any?>) {
        val p = Amf0.encode("@setDataFrame", "onMetaData", Amf0.EcmaArray(meta))
        writeMessage(4, 18, streamId, 0, p, 0, p.size)
    }

    fun sendVideo(tsMs: Long, payload: ByteArray, len: Int) = writeMessage(6, 9, streamId, tsMs, payload, 0, len)
    fun sendAudio(tsMs: Long, payload: ByteArray, len: Int) = writeMessage(5, 8, streamId, tsMs, payload, 0, len)

    private val header = ByteArray(16)

    private fun writeMessage(csid: Int, type: Int, sid: Int, tsMs: Long, data: ByteArray, off: Int, len: Int) {
        synchronized(writeLock) {
            if (closed) throw IOException("closed")
            val ext = tsMs >= 0xFFFFFF
            val tsField = if (ext) 0xFFFFFF else tsMs.toInt()
            var h = 0
            header[h++] = csid.toByte() // fmt 0
            header[h++] = (tsField shr 16).toByte(); header[h++] = (tsField shr 8).toByte(); header[h++] = tsField.toByte()
            header[h++] = (len shr 16).toByte(); header[h++] = (len shr 8).toByte(); header[h++] = len.toByte()
            header[h++] = type.toByte()
            header[h++] = sid.toByte(); header[h++] = (sid shr 8).toByte()
            header[h++] = (sid shr 16).toByte(); header[h++] = (sid shr 24).toByte()
            if (ext) {
                val t = tsMs.toInt()
                header[h++] = (t ushr 24).toByte(); header[h++] = (t shr 16).toByte()
                header[h++] = (t shr 8).toByte(); header[h++] = t.toByte()
            }
            out.write(header, 0, h)
            var pos = 0
            var total = h.toLong()
            while (pos < len) {
                if (pos > 0) {
                    out.write(0xC0 or csid)
                    total++
                    if (ext) { out.write(header, 12, 4); total += 4 }
                }
                val n = minOf(outChunkSize, len - pos)
                out.write(data, off + pos, n)
                pos += n
                total += n
            }
            out.flush()
            bytesSent += total
        }
    }

    /** Tells the server we are done (best effort, max ~1s), then closes. */
    fun closeGracefully() {
        if (closed) return
        val t = Thread {
            try {
                if (streamId != 0) {
                    sendCommand(3, 0, "FCUnpublish", 6, null, streamName)
                    sendCommand(3, 0, "deleteStream", 7, null, streamId)
                }
            } catch (_: Exception) {
            }
        }
        t.start()
        t.join(1000)
        close()
    }

    /** Immediate close; any blocked write fails right away. */
    fun close() {
        if (closed) return
        closed = true
        try { socket?.close() } catch (_: Exception) {}
    }

    val isClosed: Boolean get() = closed

    companion object {
        private const val TAG = "RtmpClient"
    }
}
