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

    class LiveEntry(val cfg: DestConfig, val sink: MediaSink, val startMs: Long, internal val output: Output?)

    class Output(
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
    private val rects = HashMap<DestType, RectF>() // GL thread only
    private fun rectFor(t: DestType) = rects.getOrPut(t) { RectF() }

    // Camera
    private lateinit var camThread: HandlerThread
    private lateinit var camHandler: Handler
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var request: CaptureRequest.Builder? = null
    private var useZoomRatio = false
    private var activeArray: android.graphics.Rect? = null

    /** Camera zoom (affects every destination). */
    @Volatile var zoom = 1f
        private set
    @Volatile var zoomMin = 1f
        private set
    @Volatile var zoomMax = 1f
        private set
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
    @Volatile private var audio: AudioEncoder? = null
    private val audioLock = Any()
    private val active = java.util.concurrent.ConcurrentHashMap<DestType, LiveEntry>()
    private val stopping = java.util.Collections.synchronizedSet(HashSet<DestType>())
    val isLive: Boolean get() = active.isNotEmpty()
    val isStopping: Boolean get() = stopping.isNotEmpty()
    val activeEntries: List<LiveEntry> get() = DestType.entries.mapNotNull { active[it] }
    @Volatile var liveStartMs = 0L
        private set

    // Small live previews, one per destination (GL thread only)
    private class Monitor(val type: DestType, val surface: EGLSurface, var w: Int, var h: Int, var portrait: Boolean, val owner: Any)
    private val monitors = LinkedHashMap<DestType, Monitor>()
    private var frameNo = 0L

    // Tracking
    /** Each destination's own window (position + zoom) inside the camera frame. */
    private val crops = java.util.concurrent.ConcurrentHashMap<DestType, CropState>()
    @Volatile private var frameAspect = 16f / 9f
    val trackTarget = TrackTarget()
    /** Auto-tracking on/off (moves every window that is not the full frame). */
    @Volatile var autoTrack = false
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
        tracker = FaceTracker(trackTarget)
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

    // ------------------------------------------------------------------ per-destination windows

    /** The window of [type]; created / re-shaped to the destination's orientation. */
    fun crop(type: DestType, portrait: Boolean): CropState {
        val aspect = if (portrait) CropState.PORTRAIT else CropState.LANDSCAPE
        val c = crops.getOrPut(type) { CropState(aspect, frameAspect).also { it.reset() } }
        c.setAspect(aspect)
        return c
    }

    fun cropOrNull(type: DestType): CropState? = crops[type]

    // ------------------------------------------------------------------ destination previews

    /** Attach / detach the small preview window of a destination (surface = null to detach). */
    fun setMonitor(type: DestType, surface: Surface?, w: Int, h: Int, portrait: Boolean, owner: Any) {
        if (!initialized) return
        runOnGlSync {
            val old = monitors[type]
            if (old != null && (surface != null || old.owner === owner)) {
                monitors.remove(type)
                egl.makeCurrent(dummySurface)
                egl.releaseSurface(old.surface)
            }
            if (surface != null && surface.isValid) {
                try {
                    val es = egl.createWindowSurface(surface)
                    egl.makeCurrent(es)
                    android.opengl.EGL14.eglSwapInterval(egl.display, 0)
                    monitors[type] = Monitor(type, es, w, h, portrait, owner)
                } catch (e: Exception) {
                    Log.w(TAG, "monitor surface", e)
                }
            }
            egl.makeCurrent(previewEgl ?: dummySurface)
        }
    }

    fun updateMonitor(type: DestType, w: Int, h: Int, portrait: Boolean, owner: Any) {
        if (!initialized) return
        gl.post { monitors[type]?.takeIf { it.owner === owner }?.let { it.w = w; it.h = h; it.portrait = portrait } }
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
        val ratioRange = if (android.os.Build.VERSION.SDK_INT >= 30) ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) else null
        if (ratioRange != null) {
            useZoomRatio = true
            zoomMin = ratioRange.lower
            zoomMax = ratioRange.upper.coerceAtMost(10f)
        } else {
            useZoomRatio = false
            zoomMin = 1f
            zoomMax = (ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f).coerceAtMost(10f)
        }
        activeArray = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        zoom = zoom.coerceIn(zoomMin, zoomMax)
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
        frameAspect = size.width.toFloat() / size.height
        crops.values.forEach { it.frameAspect = frameAspect }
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
                                request = b
                                applyZoomTo(b)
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

    /** Sets camera zoom (1 = normal, below 1 = ultra-wide where supported). */
    fun setZoom(z: Float) {
        zoom = z.coerceIn(zoomMin, zoomMax)
        if (!initialized) return
        camHandler.post {
            val b = request ?: return@post
            val s = session ?: return@post
            try {
                applyZoomTo(b)
                s.setRepeatingRequest(b.build(), null, camHandler)
            } catch (e: Exception) {
                Log.w(TAG, "zoom", e)
            }
        }
    }

    private fun applyZoomTo(b: CaptureRequest.Builder) {
        if (useZoomRatio && android.os.Build.VERSION.SDK_INT >= 30) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        } else {
            val a = activeArray ?: return
            val z = zoom.coerceAtLeast(1f)
            val w = (a.width() / z).toInt()
            val h = (a.height() / z).toInt()
            val l = a.left + (a.width() - w) / 2
            val t = a.top + (a.height() - h) / 2
            b.set(CaptureRequest.SCALER_CROP_REGION, android.graphics.Rect(l, t, l + w, t + h))
        }
    }

    fun stopCamera() {
        request = null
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
        for ((t, c) in crops) {
            if (autoTrack) c.step(trackTarget)
            c.rect(rectFor(t))
        }
        val rot = rotation

        previewEgl?.let {
            renderer.draw(stMatrix, rot, fullRect, false, previewW, previewH)
            if (!egl.swap(it)) Log.w(TAG, "preview swap failed")
        }

        frameNo++
        if (monitors.isNotEmpty() && (frameNo and 1L) == 0L) {
            for (m in monitors.values) {
                try {
                    egl.makeCurrent(m.surface)
                    renderer.draw(stMatrix, rot, rects[m.type] ?: fullRect, false, m.w, m.h)
                    egl.swap(m.surface)
                } catch (e: Exception) {
                    Log.w(TAG, "monitor draw", e)
                }
            }
        }

        for (o in outputs) {
            if (ts - o.lastNs < o.intervalNs * 9 / 10) continue
            o.lastNs = ts
            try {
                egl.makeCurrent(o.surface)
                renderer.draw(stMatrix, rot, rects[o.cfg.type] ?: fullRect, false, o.cfg.width, o.cfg.height)
                egl.setPresentationTime(o.surface, ts)
                egl.swap(o.surface)
            } catch (e: Exception) {
                Log.e(TAG, "encoder draw", e)
            }
        }

        val t = tracker
        val ts2 = trackSurface
        val now = SystemClock.uptimeMillis()
        if (autoTrack && crops.values.any { !it.isFull() } && t != null && ts2 != null && !t.busy && now - lastTrackMs > 120) {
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

    // ------------------------------------------------------------------ live (per destination)

    /** Starts one destination (others keep running). Returns false and reports why on failure. */
    fun startDest(cfg: DestConfig): Boolean {
        if (active.containsKey(cfg.type) || stopping.contains(cfg.type)) return false
        if (cfg.type.isRtmp && cfg.url.isBlank()) {
            postError("${cfg.type.label}: חסרה כתובת שרת"); return false
        }
        if (cfg.type.isRtmp && cfg.key.isBlank() && cfg.type != DestType.CUSTOM) {
            postError("${cfg.type.label}: חסר מפתח שידור (Stream Key)"); return false
        }
        crop(cfg.type, cfg.portrait)
        var entry: LiveEntry? = null
        var failure: String? = null
        runOnGlSync {
            val sink: MediaSink = if (cfg.type.isRtmp) RtmpSink(cfg) else Mp4Sink(ctx, cfg.type.label)
            try {
                val enc = VideoEncoder(cfg.width, cfg.height, cfg.fps, cfg.bitrate, cfg.type.isRtmp, sink)
                (sink as? RtmpSink)?.encoder = enc
                val surf = egl.createWindowSurface(enc.inputSurface)
                val out = Output(cfg, enc, surf, 1_000_000_000L / cfg.fps)
                entry = LiveEntry(cfg, sink, SystemClock.elapsedRealtime(), out)
            } catch (e: Exception) {
                Log.e(TAG, "encoder ${cfg.type}", e)
                sink.stop()
                failure = "${cfg.type.label}: המקודד נכשל – נסה איכות נמוכה יותר (${e.message ?: ""})"
            }
            egl.makeCurrent(previewEgl ?: dummySurface)
        }
        val e = entry
        if (e == null) {
            postError(failure ?: "שגיאה")
            return false
        }
        synchronized(audioLock) {
            if (active.isEmpty()) liveStartMs = SystemClock.elapsedRealtime()
            val a = audio ?: AudioEncoder(audioSinks).also { it.start(); audio = it }
            a.addSink(e.sink)
            active[cfg.type] = e
        }
        outputs.add(e.output!!)
        return true
    }

    /** Stops one destination; [done] runs on the main thread once its file / stream is closed. */
    fun stopDest(type: DestType, done: (() -> Unit)? = null) {
        val e = active.remove(type) ?: run { done?.invoke(); return }
        stopping.add(type)
        val o = e.output
        if (o != null) {
            runOnGlSync {
                outputs.remove(o)
                egl.makeCurrent(dummySurface)
                egl.releaseSurface(o.surface)
                egl.makeCurrent(previewEgl ?: dummySurface)
            }
        }
        Thread {
            try { o?.encoder?.stop() } catch (ex: Exception) { Log.w(TAG, "enc stop", ex) }
            audio?.removeSink(e.sink)
            try { e.sink.stop() } catch (ex: Exception) { Log.w(TAG, "sink stop", ex) }
            synchronized(audioLock) {
                if (active.isEmpty()) { audio?.stop(); audio = null }
            }
            main.post {
                stopping.remove(type)
                done?.invoke()
            }
        }.start()
    }

    fun stopAll(done: () -> Unit) {
        val types = active.keys.toList()
        if (types.isEmpty()) { done(); return }
        var left = types.size
        types.forEach { t -> stopDest(t) { left--; if (left == 0) done() } }
    }

    fun entry(type: DestType): LiveEntry? = active[type]
    fun isStopping(type: DestType) = stopping.contains(type)

    val audioError: String? get() = audio?.error
}
