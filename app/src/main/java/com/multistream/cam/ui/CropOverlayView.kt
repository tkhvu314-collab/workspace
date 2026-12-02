package com.multistream.cam.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.multistream.cam.engine.StreamEngine

/**
 * Shows the vertical (9:16) window on top of the preview.
 * Drag = move, pinch = zoom. Touching it turns auto-tracking off.
 */
class CropOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    var showCrop = false
        set(v) { field = v; invalidate() }
    var labels: String = ""
    var onUserMoved: (() -> Unit)? = null
    /** Pinch: called with the scale factor (> 1 = zoom in). */
    var onPinch: ((Float) -> Unit)? = null

    private val crop get() = StreamEngine.crop
    private val r = RectF()
    private val dim = Paint().apply { color = Color.argb(120, 0, 0, 0) }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 3f * resources.displayMetrics.density
    }
    private val autoBorder = Paint(border).apply { color = Color.rgb(0x4C, 0xAF, 0x50) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 13f * resources.displayMetrics.scaledDensity
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
        textAlign = Paint.Align.CENTER
    }
    private val grid = Paint().apply { color = Color.argb(70, 255, 255, 255); strokeWidth = 1f }

    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            onPinch?.invoke(d.scaleFactor)
            return true
        }
    })

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!showCrop) return
        val w = width.toFloat()
        val h = height.toFloat()
        crop.rect(r)
        val left = r.left * w; val top = r.top * h; val right = r.right * w; val bottom = r.bottom * h
        canvas.drawRect(0f, 0f, w, top, dim)
        canvas.drawRect(0f, bottom, w, h, dim)
        canvas.drawRect(0f, top, left, bottom, dim)
        canvas.drawRect(right, top, w, bottom, dim)
        // rule of thirds
        val tw = (right - left) / 3; val th = (bottom - top) / 3
        for (i in 1..2) {
            canvas.drawLine(left + tw * i, top, left + tw * i, bottom, grid)
            canvas.drawLine(left, top + th * i, right, top + th * i, grid)
        }
        canvas.drawRect(left, top, right, bottom, if (crop.autoTrack) autoBorder else border)
        val label = if (crop.autoTrack) "$labels • מעקב אוטומטי" else labels
        canvas.drawText(label, (left + right) / 2, top + 64f * resources.displayMetrics.density, text)
        // Keep animating while visible so tracking movement is shown smoothly.
        postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(e)
        if (!showCrop) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = e.x; lastY = e.y; dragging = true
            }
            MotionEvent.ACTION_POINTER_DOWN -> dragging = false
            MotionEvent.ACTION_MOVE -> if (dragging && e.pointerCount == 1 && !scaleDetector.isInProgress) {
                val dx = (e.x - lastX) / width
                val dy = (e.y - lastY) / height
                if (dx != 0f || dy != 0f) {
                    crop.centerX += dx
                    crop.centerY += dy
                    crop.clamp()
                    onUserMoved?.invoke()
                }
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}
