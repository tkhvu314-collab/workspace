package com.multistream.cam.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/** FrameLayout that keeps a fixed aspect ratio (default 16:9), as large as fits. */
class AspectFrameLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    var aspect = 16.0 / 9.0
        set(v) { field = v; requestLayout() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = View.MeasureSpec.getSize(widthMeasureSpec)
        val h = View.MeasureSpec.getSize(heightMeasureSpec)
        var nw = w
        var nh = (w / aspect).toInt()
        if (nh > h) {
            nh = h
            nw = (h * aspect).toInt()
        }
        super.onMeasure(
            View.MeasureSpec.makeMeasureSpec(nw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(nh, View.MeasureSpec.EXACTLY)
        )
    }
}
