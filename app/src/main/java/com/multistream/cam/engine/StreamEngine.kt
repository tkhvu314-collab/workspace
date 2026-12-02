package com.multistream.cam.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.multistream.cam.gl.EglCore
import com.multistream.cam.gl.FrameRenderer
import com.multistream.cam.rtmp.RtmpSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Owns the camera, the GL thread and all live outputs.
 * One camera frame -> preview + N encoders (each with its own size, crop and fps).
 */
@SuppressLint("StaticFieldLeak")
object StreamEngine {
    private const val TAG = "StreamEngine"

    class LiveEntry(val cfg: DestConfig, val sink: MediaSink)

    private class Output(
        val cfg: DestConfig,
        val encoder: VideoEncoder,
        val surface: EGLSurface,
        val intervalNs: Long,
    ) {
        var lastNs = 0L
    }

    private lateinit var ctx: Context
    private val main = Handler(Looper.getMainLooper())

    // GL
    private lateinit var glThread: HandlerThread
    private lateinit var gl: Handler
    private lateinit var egl: EglCore
    private lateinit var renderer: FrameRenderer
    private lateinit var dummySurface: EGLSurface
    private lateinit var surfaceTexture: SurfaceTexture
    private lateinit var cameraSurface: Surface
    private var previewEgl: EGLSurface? = null
    private var previewW = 0
    private var previewH = 0
    private val stMatrix = FloatArray(16)
    private val fullRect = RectF(0f, 0f, 1f, 1f)
    private val cropRect = RectF()

    // Camera
    private lateinit var camThread: HandlerThread
    private lateinit var camHandler: Handler
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var camKey: String? = null
    private var realtimeTimestamps = false
    @Volatile var cameraSize: Size? = null
        private set
    @Volatile var cameraFps = 30
        private set

    /** Degrees to rotate the camera image so it is upright on screen (set from the Activity). */
    @Volatile var rotation = 270

    // Outputs
    private val outputs = CopyOnWriteArrayList<Output>()
    private val audioSinks = CopyOnWriteArrayList<MediaSink>()
    private var audio: AudioEncoder? = null
    @Volatile var liveEntries: List<LiveEntry> = emptyList()
        private set
    @Volatile var isLive = false
        private set
    @Volatile var isStopping = false
        private set
    @Volatile var liveStartMs = 0L
        private set

    // Tracking
    val crop = CropState()
    private var tracker: FaceTracker? = null
    private var trackSurface: EGLSurface? = null
    private val trackBuf: ByteBuffer =
        ByteBuffer.allocateDirect(FaceTracker.W * FaceTracker.H * 4).order(ByteOrder.nativeOrder())
    private var lastTrackMs = 0L

    var onError: ((String) -> Unit)? = null
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        ctx = context.applicationContext
        glThread = HandlerThread("gl").also { it.start() }
        gl = Handler(glThread.looper)
        camThread = HandlerThread("camera").also { it.start() }
        camHandler = Handler(camThread.looper)
        runOnGlSync {
            egl = EglCore()
            dummySurface = egl.createPbuffer(1, 1)
            egl.makeCurrent(dummySurface)
            renderer = FrameRenderer()
            surfaceTexture = SurfaceTexture(renderer.textureId)
            surfaceTexture.setOnFrameAvailableListener({ onFrame() }, gl)
            cameraSurface = Surface(surfaceTexture)
            trackSurface = egl.createPbuffer(FaceTracker.W, FaceTracker.H)
        }
        tracker = FaceTracker(crop)
        initialized = true
    }

    private fun runOnGlSync(block: () -> Unit) {
        if (Looper.myLooper() == gl.looper) { block(); return }
        val latch = CountDownLatch(1)
        var err: Throwable? = null
        gl.post {
            try { block() } catch (t: Throwable) { err = t } finally { latch.countDown() }
        }
        latch.await(5, TimeUnit.SECONDS)
        err?.let { throw it }
    }

    private fun postError(msg: String) = main.post { onError?.invoke(msg) }

    // ------------------------------------------------------------------ preview surface

    fun setPreviewSurface(surface: Surface?, w: Int, h: Int) {
        runOnGlSync {
            previewEgl?.let { egl.makeCurrent(dummySurface); egl.releaseSurface(it) }
            previewEgl = null
            if (surface != null && surface.isValid) {
                try {
                    previewEgl = egl.createWindowSurface(surface)
                    previewW = w; previewH = h
                } catch (e: Exception) {
                    Log.e(TAG, "preview surface", e)
                }
            }
        }
    }

    // ------------------------------------------------------------------ camera

    /** Opens (or re-opens) the back camera with a size / fps good for all enabled destinations. */
    @SuppressLint("MissingPermission")
    fun startCamera(configs: List<DestConfig>) {
        if (isLive) return
        val enabled = configs.filter { it.enabled }
        val fps = enabled.maxOfOrNull { it.fps } ?: 30
        val requiredW = enabled.maxOfOrNull { if (it.portrait) it.height * 16 / 9 else it.width } ?: 1920

        val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = mgr.cameraIdList.firstOrNull {
            mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: mgr.cameraIdList.firstOrNull() ?: run { postError("לא נמצאה מצלמה"); return }
        val ch = mgr.getCameraCharacteristics(id)
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return
        val all = map.getOutputSizes(SurfaceTexture::class.java)?.toList() ?: emptyList()
        val wide = all.filter { abs(it.width.toFloat() / it.height - 16f / 9f) < 0.02f }.ifEmpty { all }
        val fastEnough = wide.filter {
            val d = map.getOutputMinFrameDuration(SurfaceTexture::class.java, it)
            d == 0L || d <= 1_000_000_000L / fps * 101 / 100
        }.ifEmpty { wide }.sortedBy { it.width.toLong() * it.height }
        val size = fastEnough.firstOrNull { it.width >= requiredW } ?: fastEnough.last()

        val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
        val range = ranges.filter { it.upper == fps }.maxByOrNull { it.lower }
            ?: ranges.filter { it.upper >= fps }.minByOrNull { it.upper }
            ?: ranges.maxByOrNull { it.upper }
            ?: Range(30, 30)

        val key = "$id-${size.width}x${size.height}-$range"
        if (key == camKey && camera != null) return
        stopCamera()
        camKey = key
        cameraSize = size
        cameraFps = range.upper
        crop.frameAspect = size.width.toFloat() / size.height
        crop.clamp()
        realtimeTimestamps = ch.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        runOnGlSync { surfaceTexture.setDefaultBufferSize(size.width, size.height) }

        val stabModes = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)
        val ois = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
        val afModes = ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)

        try {
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    @Suppress("DEPRECATION")
                    device.createCaptureSession(listOf(cameraSurface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (camera !== device) { s.close(); return }
                            session = s
                            try {
                                val b = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                                b.addTarget(cameraSurface)
                                b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
                                if (afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)) {
                                    b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                                }
                                if (ois.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
                                    b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                                } else if (stabModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
                                    b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
                                }
                                s.setRepeatingRequest(b.build(), null, camHandler)
                            } catch (e: Exception) {
                                Log.e(TAG, "repeating request", e)
                                postError("שגיאת מצלמה: ${e.message}")
                            }
                        }

                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            postError("לא ניתן להגדיר את המצלמה")
                        }
                    }, camHandler)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    if (camera === device) { camera = null; camKey = null }
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    if (camera === device) { camera = null; camKey = null }
                    postError("שגיאת מצלמה ($error) – ייתכן שאפליקציה אחרת משתמשת בה")
                }
            }, camHandler)
        } catch (e: Exception) {
            Log.e(TAG, "openCamera", e)
            camKey = null
            postError("לא ניתן לפתוח מצלמה: ${e.message}")
        }
    }

    fun stopCamera() {
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { camera?.close() } catch (_: Exception) {}
        camera = null
        camKey = null
    }

    // ------------------------------------------------------------------ frames (GL thread)

    private fun onFrame() {
        try {
            egl.makeCurrent(previewEgl ?: dummySurface)
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(stMatrix)
        } catch (e: Exception) {
            Log.w(TAG, "updateTexImage", e)
            return
        }
        val ts = frameTimeNs(surfaceTexture.timestamp)
        crop.step()
        crop.rect(cropRect)
        val rot = rotation

        previewEgl?.let {
            renderer.draw(stMatrix, rot, fullRect, false, previewW, previewH)
            if (!egl.swap(it)) Log.w(TAG, "preview swap failed")
        }

        for (o in outputs) {
            if (ts - o.lastNs < o.intervalNs * 9 / 10) continue
            o.lastNs = ts
            try {
                egl.makeCurrent(o.surface)
                renderer.draw(stMatrix, rot, if (o.cfg.portrait) cropRect else fullRect, false, o.cfg.width, o.cfg.height)
                egl.setPresentationTime(o.surface, ts)
                egl.swap(o.surface)
            } catch (e: Exception) {
                Log.e(TAG, "encoder draw", e)
            }
        }

        val t = tracker
        val ts2 = trackSurface
        val now = SystemClock.uptimeMillis()
        if (crop.autoTrack && t != null && ts2 != null && !t.busy && now - lastTrackMs > 120) {
            lastTrackMs = now
            try {
                egl.makeCurrent(ts2)
                renderer.draw(stMatrix, rot, fullRect, true, FaceTracker.W, FaceTracker.H)
                trackBuf.position(0)
                GLES20.glReadPixels(0, 0, FaceTracker.W, FaceTracker.H, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, trackBuf)
                t.submit(trackBuf)
            } catch (e: Exception) {
                Log.w(TAG, "tracking", e)
            }
        }
    }

    /** Converts camera timestamps to the System.nanoTime() clock used by audio. */
    private fun frameTimeNs(camTs: Long): Long {
        val now = System.nanoTime()
        if (camTs == 0L) return now
        val t = if (realtimeTimestamps) camTs - SystemClock.elapsedRealtimeNanos() + now else camTs
        return if (abs(t - now) > 1_000_000_000L) now else t
    }

    // ------------------------------------------------------------------ live

    /** Starts every enabled destination. Returns false if nothing could start. */
    fun startLive(configs: List<DestConfig>): Boolean {
        if (isLive || isStopping) return false
        val enabled = configs.filter { it.enabled }
        if (enabled.isEmpty()) {
            postError("לא נבחר אף יעד – היכנס להגדרות")
            return false
        }
        val entries = ArrayList<LiveEntry>()
        val newOutputs = ArrayList<Output>()
        audioSinks.clear()
        runOnGlSync {
            for (cfg in enabled) {
                if (cfg.type.isRtmp && cfg.url.isBlank()) {
                    entries += LiveEntry(cfg, FailedSink("חסרה כתובת שרת")); continue
                }
                if (cfg.type.isRtmp && cfg.key.isBlank() && cfg.type != DestType.CUSTOM) {
                    entries += LiveEntry(cfg, FailedSink("חסר מפתח שידור (Stream Key)")); continue
                }
                val sink: MediaSink = if (cfg.type.isRtmp) RtmpSink(cfg) else Mp4Sink(ctx, cfg.type.label)
                try {
                    val enc = VideoEncoder(cfg.width, cfg.height, cfg.fps, cfg.bitrate, cfg.type.isRtmp, sink)
                    (sink as? RtmpSink)?.encoder = enc
                    val surf = egl.createWindowSurface(enc.inputSurface)
                    newOutputs += Output(cfg, enc, surf, 1_000_000_000L / cfg.fps)
                    audioSinks += sink
                    entries += LiveEntry(cfg, sink)
                } catch (e: Exception) {
                    Log.e(TAG, "encoder ${cfg.type}", e)
                    sink.stop()
                    entries += LiveEntry(cfg, FailedSink("המקודד נכשל: ${e.message ?: "יותר מדי יעדים באיכות גבוהה?"}"))
                }
            }
            egl.makeCurrent(previewEgl ?: dummySurface)
        }
        liveEntries = entries
        if (newOutputs.isEmpty()) {
            postError(entries.firstOrNull()?.sink?.status() ?: "שגיאה")
            liveEntries = emptyList()
            return false
        }
        outputs.addAll(newOutputs)
        audio = AudioEncoder(audioSinks).also { it.start() }
        liveStartMs = SystemClock.elapsedRealtime()
        isLive = true
        return true
    }

    /** Stops everything; [done] runs on the main thread when files are finalized. */
    fun stopLive(done: () -> Unit) {
        if (!isLive) { done(); return }
        isLive = false
        isStopping = true
        val olds = ArrayList(outputs)
        runOnGlSync {
            outputs.clear()
            egl.makeCurrent(dummySurface)
            olds.forEach { egl.releaseSurface(it.surface) }
            egl.makeCurrent(previewEgl ?: dummySurface)
        }
        val entries = liveEntries
        Thread {
            olds.forEach { try { it.encoder.stop() } catch (e: Exception) { Log.w(TAG, "enc stop", e) } }
            audio?.stop()
            audio = null
            entries.forEach { try { it.sink.stop() } catch (e: Exception) { Log.w(TAG, "sink stop", e) } }
            audioSinks.clear()
            main.post {
                liveEntries = emptyList()
                isStopping = false
                done()
            }
        }.start()
    }

    val audioError: String? get() = audio?.error

    private class FailedSink(private val msg: String) : MediaSink {
        override fun onVideoFormat(format: android.media.MediaFormat) {}
        override fun onAudioFormat(format: android.media.MediaFormat) {}
        override fun onVideo(buf: ByteBuffer, info: android.media.MediaCodec.BufferInfo) {}
        override fun onAudio(buf: ByteBuffer, info: android.media.MediaCodec.BufferInfo) {}
        override fun stop() {}
        override fun status() = msg
        override fun hasError() = true
    }
}
