package com.sihiver.mqltv.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sqrt

@UnstableApi
class ChannelMixerAudioProcessor : BaseAudioProcessor() {

    companion object {
        const val MODE_STEREO = 0
        const val MODE_LEFT_ONLY = 1
        const val MODE_RIGHT_ONLY = 2
    }

    fun interface Listener {
        fun onDualMonoDetected(suggestedMode: Int)
    }

    @Volatile
    private var mode: Int = MODE_STEREO
    private var listener: Listener? = null

    private var detectionDone = false
    private var validBlocksCollected = 0
    private var totalCorrelation = 0.0

    private val blockL = ShortArray(4000)
    private val blockR = ShortArray(4000)
    private var blockIndex = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun setMode(newMode: Int) {
        this.mode = newMode
        if (newMode != MODE_STEREO) {
            detectionDone = true
        }
    }

    fun getMode(): Int = mode

    fun resetDetection() {
        if (mode == MODE_STEREO) {
            detectionDone = false
            validBlocksCollected = 0
            totalCorrelation = 0.0
            blockIndex = 0
        } else {
            detectionDone = true
        }
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        if (inputAudioFormat.channelCount != 2) {
            return AudioFormat.NOT_SET
        }
        resetDetection()
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        if (!detectionDone) {
            runAutoDetection(inputBuffer)
        }

        val outputBuffer = replaceOutputBuffer(remaining)
        when (mode) {
            MODE_LEFT_ONLY -> {
                while (inputBuffer.remaining() >= 4) {
                    val left = inputBuffer.short
                    inputBuffer.short // skip right
                    outputBuffer.putShort(left)
                    outputBuffer.putShort(left)
                }
            }
            MODE_RIGHT_ONLY -> {
                while (inputBuffer.remaining() >= 4) {
                    inputBuffer.short // skip left
                    val right = inputBuffer.short
                    outputBuffer.putShort(right)
                    outputBuffer.putShort(right)
                }
            }
            else -> {
                outputBuffer.put(inputBuffer)
            }
        }
        outputBuffer.flip()
    }

    private fun runAutoDetection(inputBuffer: ByteBuffer) {
        val dup = inputBuffer.duplicate().order(inputBuffer.order())
        while (dup.remaining() >= 4 && !detectionDone) {
            val left = dup.short
            val right = dup.short
            blockL[blockIndex] = left
            blockR[blockIndex] = right
            blockIndex++
            if (blockIndex == 4000) {
                analyzeBlock()
                blockIndex = 0
            }
        }
    }

    private fun analyzeBlock() {
        var sumL2 = 0L
        var sumR2 = 0L
        var sumLR = 0L
        var absL = 0L
        var absR = 0L

        for (i in 0 until 4000) {
            val l = blockL[i].toLong()
            val r = blockR[i].toLong()
            sumL2 += l * l
            sumR2 += r * r
            sumLR += l * r
            absL += abs(l)
            absR += abs(r)
        }

        val avgAbsL = absL / 4000.0
        val avgAbsR = absR / 4000.0
        if (avgAbsL < 400.0 || avgAbsR < 400.0 || sumL2 == 0L || sumR2 == 0L) {
            return
        }

        val correlation = sumLR.toDouble() / sqrt(sumL2.toDouble() * sumR2.toDouble())
        totalCorrelation += correlation
        validBlocksCollected++

        if (validBlocksCollected >= 12) {
            val avgCorrelation = totalCorrelation / validBlocksCollected
            detectionDone = true
            if (avgCorrelation < 0.20) {
                mainHandler.post {
                    listener?.onDualMonoDetected(MODE_LEFT_ONLY)
                }
            }
        }
    }
}

