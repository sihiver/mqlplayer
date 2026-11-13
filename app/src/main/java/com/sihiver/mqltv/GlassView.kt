package com.sihiver.mqltv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * A floating translucent glass highlight that smoothly glides and morphs between tiles.
 * Handles its own coordinates and sizing via canvas drawing, eliminating layout passes.
 */
class GlassView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val specular = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)

    private val rect = RectF()
    private val glowRect = RectF()

    private val currentRect = RectF()
    private val targetRect = RectF()
    private val startRect = RectF()

    private val density: Float = resources.displayMetrics.density
    private var radius: Float = 20f * density
    private var glowRgb: Int = 0xFFFFFF
    private var glowAlpha: Int = 0x30

    private var currentAlpha: Float = 0f
    private var currentAccentColor: Int = 0
    private var startAccentColor: Int = 0
    private var targetAccentColor: Int = 0

    private var moveAnimator: ValueAnimator? = null
    private var fadeAnimator: ValueAnimator? = null

    private val interpolator = DecelerateInterpolator(1.4f)

    init {
        rim.style = Paint.Style.STROKE
        rim.strokeWidth = 1.6f * density
        rim.color = -0x33000001
        glow.style = Paint.Style.STROKE

        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }

    fun moveTo(target: View, accentColor: Int, targetRadius: Float) {
        val root = rootView ?: return
        val pos = IntArray(2)
        target.getLocationInWindow(pos)
        val myPos = IntArray(2)
        getLocationInWindow(myPos)

        val left = (pos[0] - myPos[0]).toFloat()
        val top = (pos[1] - myPos[1]).toFloat()
        val right = left + target.width
        val bottom = top + target.height

        val padding = 4f * density
        val nextTarget = RectF(
            left - padding,
            top - padding,
            right + padding,
            bottom + padding
        )

        radius = if (targetRadius > 0f) targetRadius + padding else 20f * density

        val wasInvisible = visibility != VISIBLE || currentAlpha <= 0f

        targetRect.set(nextTarget)
        targetAccentColor = accentColor

        if (wasInvisible) {
            currentRect.set(targetRect)
            currentAccentColor = targetAccentColor
            visibility = VISIBLE
            fade(0f, 1f, 180)
            invalidate()
            return
        }

        startRect.set(currentRect)
        startAccentColor = currentAccentColor

        moveAnimator?.cancel()
        moveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            interpolator = this@GlassView.interpolator
            addUpdateListener { anim ->
                val fraction = anim.animatedFraction
                currentRect.left = lerp(startRect.left, targetRect.left, fraction)
                currentRect.top = lerp(startRect.top, targetRect.top, fraction)
                currentRect.right = lerp(startRect.right, targetRect.right, fraction)
                currentRect.bottom = lerp(startRect.bottom, targetRect.bottom, fraction)
                currentAccentColor = blendColors(startAccentColor, targetAccentColor, fraction)
                invalidate()
            }
            start()
        }

        if (currentAlpha < 1f) {
            fade(currentAlpha, 1f, 140)
        }
    }

    fun hide(animated: Boolean) {
        moveAnimator?.cancel()
        if (!animated) {
            fadeAnimator?.cancel()
            currentAlpha = 0f
            visibility = INVISIBLE
            invalidate()
            return
        }
        fade(currentAlpha, 0f, 140) {
            visibility = INVISIBLE
        }
    }

    private fun fade(from: Float, to: Float, duration: Long, onEnd: (() -> Unit)? = null) {
        fadeAnimator?.cancel()
        fadeAnimator = ValueAnimator.ofFloat(from, to).apply {
            this.duration = duration
            interpolator = this@GlassView.interpolator
            addUpdateListener { anim ->
                currentAlpha = anim.animatedValue as Float
                invalidate()
            }
            if (onEnd != null) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        onEnd()
                    }
                })
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (currentAlpha <= 0f || currentRect.isEmpty) return

        rect.set(currentRect)

        val alphaFactor = currentAlpha
        val glowSize = 10f * density
        glowRect.set(rect.left - glowSize, rect.top - glowSize, rect.right + glowSize, rect.bottom + glowSize)

        glow.strokeWidth = glowSize * 2f
        val gColor = if (currentAccentColor != 0) currentAccentColor else glowRgb
        glow.color = (Math.round(glowAlpha * alphaFactor) shl 24) or (gColor and 0x00FFFFFF)
        canvas.drawRoundRect(glowRect, radius + glowSize, radius + glowSize, glow)

        fill.color = (Math.round(0x28 * alphaFactor) shl 24) or 0x00FFFFFF
        canvas.drawRoundRect(rect, radius, radius, fill)

        specular.shader = LinearGradient(
            rect.left, rect.top,
            rect.left, rect.top + (rect.height() * 0.45f),
            (Math.round(0x55 * alphaFactor) shl 24) or 0x00FFFFFF,
            0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, specular)

        rim.color = (Math.round(0xCC * alphaFactor) shl 24) or 0x00FFFFFF
        canvas.drawRoundRect(rect, radius, radius, rim)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun blendColors(from: Int, to: Int, t: Float): Int {
        val fA = (from ushr 24) and 0xFF
        val fR = (from ushr 16) and 0xFF
        val fG = (from ushr 8) and 0xFF
        val fB = from and 0xFF

        val tA = (to ushr 24) and 0xFF
        val tR = (to ushr 16) and 0xFF
        val tG = (to ushr 8) and 0xFF
        val tB = to and 0xFF

        val a = (fA + (tA - fA) * t).toInt()
        val r = (fR + (tR - fR) * t).toInt()
        val g = (fG + (tG - fG) * t).toInt()
        val b = (fB + (tB - fB) * t).toInt()

        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}

