package com.sihiver.mqltv

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.view.View
import androidx.recyclerview.widget.RecyclerView

/**
 * TopFade: CleanYourTV style hardware layer fading edge.
 * Rows smoothly fade out as they scroll up under the header instead of cutting off abruptly.
 */
class TopFade(private val length: Float) : RecyclerView.ItemDecoration() {

    private val paint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
    private var shaderHeight = -1f

    companion object {
        @JvmStatic
        fun attach(grid: RecyclerView, length: Float) {
            grid.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            grid.addItemDecoration(TopFade(length))
        }

        @JvmStatic
        fun height(scrolled: Int, length: Float): Float {
            return Math.max(0f, Math.min(length, scrolled.toFloat()))
        }
    }

    override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val fade = height(parent.computeVerticalScrollOffset(), length)
        if (fade <= 0f) return
        if (fade != shaderHeight) {
            paint.shader = LinearGradient(0f, 0f, 0f, fade, -0x1000000, 0x00000000, Shader.TileMode.CLAMP)
            shaderHeight = fade
        }
        c.drawRect(0f, 0f, parent.width.toFloat(), fade, paint)
    }
}

