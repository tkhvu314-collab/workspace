package com.multistream.cam.engine

import android.graphics.Bitmap
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Finds faces in small snapshots of the frame and updates [TrackTarget]
 * so the destination windows follow the person.
 */
class FaceTracker(private val target: TrackTarget) {
    private val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.06f)
            .build()
    )
    private val bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    @Volatile var busy = false
        private set
    @Volatile var facesFound = 0
        private set

    /** [rgba] is W*H*4 bytes, top row first. Called from the GL thread. */
    fun submit(rgba: ByteBuffer) {
        if (busy) return
        busy = true
        rgba.position(0)
        bitmap.copyPixelsFromBuffer(rgba)
        try {
            detector.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { faces ->
                    facesFound = faces.size
                    if (faces.isEmpty()) return@addOnSuccessListener
                    val cx = target.x.takeIf { !it.isNaN() } ?: 0.5f
                    val best = faces.maxByOrNull { f ->
                        val b = f.boundingBox
                        val fx = b.exactCenterX() / W
                        b.width().toFloat() * b.height() * (1.5f - abs(fx - cx))
                    } ?: return@addOnSuccessListener
                    val b = best.boundingBox
                    target.x = b.exactCenterX() / W
                    target.y = b.exactCenterY() / H
                }
                .addOnFailureListener { Log.w(TAG, "detect failed", it) }
                .addOnCompleteListener { busy = false }
        } catch (e: Exception) {
            busy = false
        }
    }

    fun close() {
        detector.close()
    }

    companion object {
        private const val TAG = "FaceTracker"
        const val W = 320
        const val H = 180
    }
}
