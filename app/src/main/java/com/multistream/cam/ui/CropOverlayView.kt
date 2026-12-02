package com.multistream.cam.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.multistream.cam.engine.CropState
import com.multistream.cam.engine.DestType
import com.multistream.cam.engine.StreamEngine

/**
 * Draws every destination's window on top of the full camera preview.
 * The selected destination is highlighted; dragging a window selects and moves it.
 * Pinch is reported to the activity (which decides: one destination or everything).
 */
class CropOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    class Frame(val type: DestType, val label: String, val crop: CropState)

    /** Windows to draw (only destinations that don't get the full frame). */
    var frames: List<Frame> = emptyList()
        set(v) { field = v; invalidate() }
    var selected: DestType? = null
        set(v) { field = v; invalidate() }
    var tracking = false

    var onSelect: ((DestType) -> Unit)? = null
    var onUserMoved: (() -> Unit)? = null
    /** Pinch: called with the scale factor (> 1 = zoom in). */
    var onPinch: ((Float) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val r = RectF()
    private val dim = Paint().apply { color = Color.argb(110, 0, 0, 0) }
    private val selBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = GOLD; strokeWidth = 3f * density
    }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(220, 255, 255, 255); strokeWidth = 2f * density
        pathEffect = DashPathEffect(floatArrayOf(10f * density, 6f * density), 0f)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 13f * density
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val grid = Paint().apply { color = Color.argb(60, 255, 255, 255); strokeWidth = 1f }

    private var lastX = 0f
    private var lastY = 0f
    private var dragging: Frame? = null

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            onPinch?.invoke(d.scaleFactor)
            return true
        }
    })

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (frames.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()

        // Dim outside the selected window, so you see exactly what it sends.
        frames.firstOrNull { it.type == selected }?.let { f ->
            f.crop.rect(r)
            val l = r.left * w; val t = r.top * h; val rt = r.right * w; val b = r.bottom * h
            canvas.drawRect(0f, 0f, w, t, dim)
            canvas.drawRect(0f, b, w, h, dim)
            canvas.drawRect(0f, t, l, b, dim)
            canvas.drawRect(rt, t, w, b, dim)
            val tw = (rt - l) / 3; val th = (b - t) / 3
            for (i in 1..2) {
                canvas.drawLine(l + tw * i, t, l + tw * i, b, grid)
                canvas.drawLine(l, t + th * i, rt, t + th * i, grid)
            }
        }

        // Non-selected first, selected on top.
        for (f in frames.sortedBy { it.type == selected }) {
            f.crop.rect(r)
            val l = r.left * w; val t = r.top * h; val rt = r.right * w; val b = r.bottom * h
            val isSel = f.type == selected
            canvas.drawRect(l, t, rt, b, if (isSel) selBorder else border)
            val zoom = f.crop.zoom
            val z = if (zoom > 1.05f) "  ${"%.1f".format(zoom)}x" else ""
            val auto = if (tracking) " • מעקב" else ""
            text.color = if (isSel) GOLD else Color.WHITE
            canvas.drawText(f.label + z + auto, (l + rt) / 2, t + 106f * density, text)
        }
        // Keep animating so tracking movement is shown smoothly.
        postInvalidateOnAnimation()
    }

    private fun hit(x: Float, y: Float): Frame? {
        val nx = x / width
        val ny = y / height
        // selected window wins, then the smallest one under the finger
        val under = frames.filter { it.crop.rect(r).contains(nx, ny) }
        return under.firstOrNull { it.type == selected } ?: under.minByOrNull { it.crop.cropW() * it.crop.cropH() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = e.x; lastY = e.y
                dragging = hit(e.x, e.y)
                dragging?.let { if (it.type != selected) onSelect?.invoke(it.type) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> dragging = null
            MotionEvent.ACTION_MOVE -> {
                val f = dragging
                if (f != null && e.pointerCount == 1 && !scaleDetector.isInProgress) {
                    val dx = (e.x - lastX) / width
                    val dy = (e.y - lastY) / height
                    if (dx != 0f || dy != 0f) {
                        f.crop.centerX += dx
                        f.crop.centerY += dy
                        f.crop.clamp()
                        onUserMoved?.invoke()
                    }
                }
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = null
        }
        return true
    }

    companion object {
        private val GOLD = Color.rgb(0xFF, 0xD5, 0x4F)
    }
}
