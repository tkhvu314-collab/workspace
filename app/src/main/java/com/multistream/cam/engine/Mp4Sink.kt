package com.multistream.cam.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes an MP4 into the phone's gallery (Movies/MultiStreamCam). */
class Mp4Sink(private val ctx: Context, private val label: String) : MediaSink {
    private val lock = Any()
    private var uri: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var muxer: MediaMuxer? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var baseUs = -1L
    private var lastVideoUs = -1L
    private var lastAudioUs = -1L
    private var bytesWritten = 0L
    private var error: String? = null
    private var startedAtMs = 0L

    init {
        try {
            val name = "MultiStream_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MultiStreamCam")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MultiStreamCam")
                    dir.mkdirs()
                    @Suppress("DEPRECATION")
                    put(MediaStore.Video.Media.DATA, File(dir, name).absolutePath)
                }
            }
            val u = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("לא ניתן ליצור קובץ")
            uri = u
            val fd = ctx.contentResolver.openFileDescriptor(u, "rw")
                ?: throw IllegalStateException("לא ניתן לפתוח קובץ")
            pfd = fd
            muxer = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Exception) {
            Log.e(TAG, "create", e)
            error = "שגיאה ביצירת קובץ: ${e.message}"
        }
    }

    override fun onVideoFormat(format: MediaFormat) {
        synchronized(lock) {
            val m = muxer ?: return
            if (videoTrack < 0 && !started) videoTrack = m.addTrack(format)
            maybeStart()
        }
    }

    override fun onAudioFormat(format: MediaFormat) {
        synchronized(lock) {
            val m = muxer ?: return
            if (audioTrack < 0 && !started) audioTrack = m.addTrack(format)
            maybeStart()
        }
    }

    private fun maybeStart() {
        if (!started && videoTrack >= 0 && audioTrack >= 0) {
            muxer!!.start()
            started = true
            startedAtMs = System.currentTimeMillis()
        }
    }

    override fun onVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            val m = muxer ?: return
            if (!started) return
            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            if (baseUs < 0) {
                if (!key) return
                baseUs = info.presentationTimeUs
            }
            val pts = info.presentationTimeUs - baseUs
            if (pts <= lastVideoUs) return
            lastVideoUs = pts
            val out = MediaCodec.BufferInfo()
            out.set(info.offset, info.size, pts, info.flags)
            try {
                m.writeSampleData(videoTrack, buf, out)
                bytesWritten += info.size
            } catch (e: Exception) {
                error = "שגיאת כתיבה: ${e.message}"
            }
        }
    }

    override fun onAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            val m = muxer ?: return
            if (!started || baseUs < 0) return
            val pts = info.presentationTimeUs - baseUs
            if (pts < 0 || pts <= lastAudioUs) return
            lastAudioUs = pts
            val out = MediaCodec.BufferInfo()
            out.set(info.offset, info.size, pts, info.flags)
            try {
                m.writeSampleData(audioTrack, buf, out)
                bytesWritten += info.size
            } catch (e: Exception) {
                error = "שגיאת כתיבה: ${e.message}"
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            val m = muxer
            var ok = false
            if (m != null) {
                try {
                    if (started && lastVideoUs >= 0) {
                        m.stop()
                        ok = true
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "stop", e)
                }
                try { m.release() } catch (_: Exception) {}
            }
            muxer = null
            try { pfd?.close() } catch (_: Exception) {}
            val u = uri
            if (u != null) {
                if (ok) {
                    if (Build.VERSION.SDK_INT >= 29) {
                        ctx.contentResolver.update(u, ContentValues().apply {
                            put(MediaStore.Video.Media.IS_PENDING, 0)
                        }, null, null)
                    }
                } else {
                    try { ctx.contentResolver.delete(u, null, null) } catch (_: Exception) {}
                }
            }
        }
    }

    override fun status(): String {
        return synchronized(lock) {
            val err = error
            if (err != null) err
            else if (!started || baseUs < 0) "מתכונן..."
            else formatSize(bytesWritten)
        }
    }

    override fun hasError(): Boolean = error != null

    override fun state(): SinkState = synchronized(lock) {
        if (error != null) SinkState.ERROR else if (started && baseUs >= 0) SinkState.ACTIVE else SinkState.STARTING
    }

    companion object {
        private const val TAG = "Mp4Sink"

        fun formatSize(b: Long): String =
            if (b >= 1024L * 1024 * 1024) "%.2f GB".format(b / (1024.0 * 1024 * 1024))
            else "%.0f MB".format(b / (1024.0 * 1024))
    }
}
