package com.sihiver.mqltv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import java.util.Random
import kotlin.math.abs
import kotlin.math.max

class AudioVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF6B35")
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
    }

    private val barCount = 10
    private val targetHeights = FloatArray(barCount)
    private val currentHeights = FloatArray(barCount)
    private var isPlaying = false
    private val random = Random()

    private val animateRunnable = object : Runnable {
        override fun run() {
            if (isPlaying) {
                updateHeights()
                invalidate()
                postDelayed(this, 50)
            } else {
                var needsUpdate = false
                for (i in 0 until barCount) {
                    if (currentHeights[i] > 2f) {
                        currentHeights[i] *= 0.8f
                        needsUpdate = true
                    } else {
                        currentHeights[i] = 0f
                    }
                }
                if (needsUpdate) {
                    invalidate()
                    postDelayed(this, 50)
                }
            }
        }
    }

    fun setPlaying(playing: Boolean) {
        if (isPlaying != playing) {
            isPlaying = playing
            if (playing) {
                removeCallbacks(animateRunnable)
                post(animateRunnable)
            }
        }
    }

    private fun updateHeights() {
        val maxHeight = height * 0.8f
        for (i in 0 until barCount) {
            if (random.nextFloat() > 0.7f || abs(currentHeights[i] - targetHeights[i]) < 5f) {
                targetHeights[i] = random.nextFloat() * maxHeight
            }
            currentHeights[i] += (targetHeights[i] - currentHeights[i]) * 0.4f
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return

        val w = width.toFloat()
        val h = height.toFloat()

        val barWidth = (w / barCount.toFloat()) * 0.6f
        val spacing = (w / barCount.toFloat()) * 0.4f
        val startX = spacing / 2f

        paint.strokeWidth = barWidth

        for (i in 0 until barCount) {
            val x = startX + (i * (barWidth + spacing)) + barWidth / 2f
            val barH = max(currentHeights[i], 5f)
            val yStart = h
            val yEnd = h - barH

            canvas.drawLine(x, yStart, x, yEnd, paint)
        }
    }
}

