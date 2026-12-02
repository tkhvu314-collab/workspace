package com.multistream.cam.engine

import android.graphics.RectF

/**
 * Position of the vertical (9:16) window inside the horizontal (16:9) camera frame.
 * Shared between the UI thread (drag / pinch), the face tracker and the GL thread.
 * All coordinates are normalized 0..1 with origin at top-left of the frame.
 */
class CropState {
    @Volatile var centerX = 0.5f
    @Volatile var centerY = 0.5f
    /** 1 = full frame height, smaller = zoomed in. */
    @Volatile var scale = 1f
    @Volatile var autoTrack = false

    /** Target set by the face tracker (NaN = none). */
    @Volatile var targetX = Float.NaN
    @Volatile var targetY = Float.NaN

    /** Frame aspect (width / height) of the camera frame. */
    var frameAspect = 16f / 9f

    /** Normalized width of the vertical window. */
    fun cropW(): Float = (scale * (9f / 16f) / frameAspect).coerceAtMost(1f)
    fun cropH(): Float = scale

    fun clamp() {
        val hw = cropW() / 2
        val hh = cropH() / 2
        centerX = centerX.coerceIn(hw, 1f - hw)
        centerY = centerY.coerceIn(hh, 1f - hh)
    }

    fun rect(out: RectF = RectF()): RectF {
        val hw = cropW() / 2
        val hh = cropH() / 2
        val cx = centerX.coerceIn(hw, 1f - hw)
        val cy = centerY.coerceIn(hh, 1f - hh)
        out.set(cx - hw, cy - hh, cx + hw, cy + hh)
        return out
    }

    /** Called once per camera frame on the GL thread: glide smoothly toward the tracked target. */
    fun step() {
        if (!autoTrack) return
        val tx = targetX
        if (!tx.isNaN()) {
            val dx = tx - centerX
            if (kotlin.math.abs(dx) > 0.01f) centerX += dx * 0.06f
        }
        val ty = targetY
        if (!ty.isNaN() && scale < 0.999f) {
            val dy = ty - centerY
            if (kotlin.math.abs(dy) > 0.01f) centerY += dy * 0.06f
        }
        clamp()
    }
}
