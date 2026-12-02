package com.multistream.cam.engine

import android.graphics.RectF
import kotlin.math.abs

/** Where the face tracker last saw the person (normalized frame coordinates, NaN = nobody). */
class TrackTarget {
    @Volatile var x = Float.NaN
    @Volatile var y = Float.NaN
}

/**
 * The part of the camera frame one destination receives: its own window with
 * its own aspect (16:9 or 9:16), position and zoom.
 * Normalized coordinates 0..1, origin top-left of the camera frame.
 */
class CropState(targetAspect: Float, frameAspect: Float) {
    /** Output width / height (16/9 landscape, 9/16 portrait). */
    @Volatile var targetAspect = targetAspect
        private set
    /** Camera frame width / height. */
    @Volatile var frameAspect = frameAspect
        set(v) { field = v; clamp() }

    @Volatile var centerX = 0.5f
    @Volatile var centerY = 0.5f
    /** Window height as a fraction of the frame height. */
    @Volatile var scale = 1f

    /** Largest window that still fits in the frame. */
    fun maxScale(): Float = minOf(1f, frameAspect / targetAspect)

    fun cropW(): Float = (scale * targetAspect / frameAspect).coerceAtMost(1f)
    fun cropH(): Float = scale.coerceAtMost(1f)

    /** True when this destination gets everything the camera sees. */
    fun isFull(): Boolean = cropW() >= 0.999f && cropH() >= 0.999f

    /** 1 = widest possible for this aspect. */
    var zoom: Float
        get() = maxScale() / scale
        set(z) {
            scale = (maxScale() / z.coerceIn(1f, MAX_ZOOM))
            clamp()
        }

    fun setAspect(a: Float) {
        if (abs(a - targetAspect) < 0.001f) return
        targetAspect = a
        reset()
    }

    fun reset() {
        centerX = 0.5f; centerY = 0.5f; scale = maxScale()
    }

    fun clamp() {
        scale = scale.coerceIn(maxScale() / MAX_ZOOM, maxScale())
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

    /** Once per camera frame on the GL thread: glide toward the tracked person. */
    fun step(t: TrackTarget) {
        if (isFull()) return
        val tx = t.x
        if (!tx.isNaN() && cropW() < 0.999f) {
            val dx = tx - centerX
            if (abs(dx) > 0.01f) centerX += dx * 0.06f
        }
        val ty = t.y
        if (!ty.isNaN() && cropH() < 0.999f) {
            // keep the face in the upper part of the window
            val dy = (ty + cropH() * 0.12f) - centerY
            if (abs(dy) > 0.01f) centerY += dy * 0.06f
        }
        clamp()
    }

    companion object {
        const val MAX_ZOOM = 4f
        const val LANDSCAPE = 16f / 9f
        const val PORTRAIT = 9f / 16f
    }
}
