package com.sihiver.mqltv

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.widget.NestedScrollView

/**
 * CleanYourTV / tvOS style fading scroll container:
 * Rows smoothly fade out as they scroll up under the header/clock instead of
 * cutting off abruptly or overlapping the header text.
 * Uses DST_OUT on a hardware layer so the background wallpaper shows through.
 */
class FadingNestedScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {

    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
    private val maxFadeLength: Float
    private var lastFadeHeight = -1f
    private var lastScrollY = -1f

    init {
        val density = resources.displayMetrics.density
        maxFadeLength = 64f * density
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)

        val scrollY = scrollY
        val fade = Math.max(0f, Math.min(maxFadeLength, scrollY.toFloat()))
        if (fade <= 0f) return

        if (fade != lastFadeHeight || scrollY.toFloat() != lastScrollY) {
            fadePaint.shader = LinearGradient(
                0f, scrollY.toFloat(),
                0f, scrollY + fade,
                -0x1000000, 0x00000000,
                Shader.TileMode.CLAMP
            )
            lastFadeHeight = fade
            lastScrollY = scrollY.toFloat()
        }

        canvas.drawRect(0f, scrollY.toFloat(), width.toFloat(), scrollY + fade, fadePaint)
    }
}

