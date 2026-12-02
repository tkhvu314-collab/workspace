package com.multistream.cam.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.TextView
import com.multistream.cam.engine.DestType
import com.multistream.cam.engine.StreamEngine

/**
 * A small live window that shows exactly what one destination receives
 * (full 16:9 frame, or the moving 9:16 crop).
 */
@SuppressLint("ViewConstructor")
class MonitorView(context: Context, val type: DestType, val portrait: Boolean, title: String) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val texture = TextureView(context)
    private val label = TextView(context)
    private val border = GradientDrawable()
    private var surface: Surface? = null
    var enlarged = false
        private set

    init {
        border.cornerRadius = 12 * density
        border.setColor(Color.BLACK)
        background = border
        val pad = (2 * density).toInt()
        setPadding(pad, pad, pad, pad)
        elevation = 6 * density

        texture.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 10 * density)
            }
        }
        texture.clipToOutline = true
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        label.text = title
        label.setTextColor(Color.WHITE)
        label.textSize = 10f
        label.setShadowLayer(4f, 0f, 0f, Color.BLACK)
        label.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
        lp.setMargins((6 * density).toInt(), (4 * density).toInt(), (6 * density).toInt(), 0)
        addView(label, lp)

        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                val s = Surface(st)
                surface = s
                StreamEngine.setMonitor(type, s, w, h, portrait, this@MonitorView)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                StreamEngine.updateMonitor(type, w, h, portrait, this@MonitorView)
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                StreamEngine.setMonitor(type, null, 0, 0, portrait, this@MonitorView)
                surface?.release()
                surface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        applySize()
    }

    fun setEnlarged(on: Boolean) {
        if (on == enlarged) return
        enlarged = on
        applySize()
    }

    private fun applySize() {
        val f = if (enlarged) 1.9f else 1f
        val (w, h) = if (portrait) 66f to 117f else 150f to 84f
        val lp = layoutParams as? android.widget.LinearLayout.LayoutParams
            ?: android.widget.LinearLayout.LayoutParams(0, 0)
        lp.width = (w * f * density).toInt()
        lp.height = (h * f * density).toInt()
        lp.gravity = Gravity.BOTTOM
        lp.marginStart = (5 * density).toInt()
        lp.marginEnd = (5 * density).toInt()
        layoutParams = lp
    }

    fun setState(text: String, live: Boolean, color: Int, selected: Boolean) {
        label.text = text
        val pad = ((if (selected) 3.5f else 2f) * density).toInt()
        if (paddingLeft != pad) setPadding(pad, pad, pad, pad)
        border.setColor(
            when {
                selected -> Color.rgb(0xFF, 0xD5, 0x4F)
                live -> color
                else -> Color.argb(150, 255, 255, 255)
            }
        )
    }

    /** Called before removal so the GL side lets go of the surface immediately. */
    fun detach() {
        StreamEngine.setMonitor(type, null, 0, 0, portrait, this@MonitorView)
    }
}
