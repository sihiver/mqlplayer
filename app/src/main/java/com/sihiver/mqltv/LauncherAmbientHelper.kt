package com.sihiver.mqltv

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView

/**
 * CleanYourTV / tvOS style ambient spotlight glow helper.
 * Renders a softened low-resolution radial gradient on the GPU, creating a cinematic
 * color glow behind the top shelf matching the currently focused card or app.
 */
class LauncherAmbientHelper(private val ambientView: ImageView?) {

    companion object {
        private const val GLOW_WIDTH = 480
        private const val GLOW_HEIGHT = 270
    }

    private var currentColor = 0
    private var colorAnimator: ValueAnimator? = null

    fun setGlowColor(targetColor: Int) {
        if (ambientView == null) return
        if (targetColor == currentColor && ambientView.drawable != null) return

        val fromColor = if (currentColor != 0) currentColor else 0x00000000
        val toColor = targetColor

        colorAnimator?.cancel()
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val frac = anim.animatedFraction
                val blended = interpolateColor(fromColor, toColor, frac)
                renderGlowBitmap(blended)
            }
            start()
        }

        currentColor = targetColor
    }

    private fun renderGlowBitmap(color: Int) {
        val view = ambientView ?: return
        try {
            val bmp = Bitmap.createBitmap(GLOW_WIDTH, GLOW_HEIGHT, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

            val cx = GLOW_WIDTH * 0.50f
            val cy = GLOW_HEIGHT * 0.35f
            val radius = GLOW_WIDTH * 0.65f

            val cCore = (color and 0x00FFFFFF) or (0x75 shl 24)
            val cMid = (color and 0x00FFFFFF) or (0x25 shl 24)
            val cEdge = (color and 0x00FFFFFF) or (0x00 shl 24)

            paint.shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(cCore, cMid, cEdge),
                floatArrayOf(0.0f, 0.45f, 1.0f),
                Shader.TileMode.CLAMP
            )

            canvas.drawRect(0f, 0f, GLOW_WIDTH.toFloat(), GLOW_HEIGHT.toFloat(), paint)
            view.setImageDrawable(BitmapDrawable(view.resources, bmp))
        } catch (_: Throwable) {}
    }

    private fun interpolateColor(a: Int, b: Int, fraction: Float): Int {
        val f = Math.max(0f, Math.min(1f, fraction))
        val aA = (a ushr 24) and 0xFF
        val aR = (a ushr 16) and 0xFF
        val aG = (a ushr 8) and 0xFF
        val aB = a and 0xFF

        val bA = (b ushr 24) and 0xFF
        val bR = (b ushr 16) and 0xFF
        val bG = (b ushr 8) and 0xFF
        val bB = b and 0xFF

        val rA = (aA + f * (bA - aA)).toInt()
        val rR = (aR + f * (bR - aR)).toInt()
        val rG = (aG + f * (bG - aG)).toInt()
        val rB = (aB + f * (bB - aB)).toInt()

        return (rA shl 24) or (rR shl 16) or (rG shl 8) or rB
    }
}

