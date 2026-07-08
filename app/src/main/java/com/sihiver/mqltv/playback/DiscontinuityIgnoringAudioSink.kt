package com.sihiver.mqltv.playback

import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

@UnstableApi
class DiscontinuityIgnoringAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    override fun setListener(listener: AudioSink.Listener) {
        super.setListener(object : AudioSink.Listener {
            override fun onPositionDiscontinuity() {
                listener.onPositionDiscontinuity()
            }

            override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) {
                listener.onPositionAdvancing(playoutStartSystemTimeMs)
            }

            override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                listener.onUnderrun(bufferSize, bufferSizeMs, elapsedSinceLastFeedMs)
            }

            override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) {
                listener.onSkipSilenceEnabledChanged(skipSilenceEnabled)
            }

            override fun onOffloadBufferEmptying() {
                listener.onOffloadBufferEmptying()
            }

            override fun onOffloadBufferFull() {
                listener.onOffloadBufferFull()
            }

            override fun onAudioCapabilitiesChanged() {
                listener.onAudioCapabilitiesChanged()
            }

            override fun onAudioTrackInitialized(audioTrackConfig: AudioSink.AudioTrackConfig) {
                listener.onAudioTrackInitialized(audioTrackConfig)
            }

            override fun onAudioTrackReleased(audioTrackConfig: AudioSink.AudioTrackConfig) {
                listener.onAudioTrackReleased(audioTrackConfig)
            }

            override fun onSilenceSkipped() {
                listener.onSilenceSkipped()
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                listener.onAudioSessionIdChanged(audioSessionId)
            }

            override fun onAudioSinkError(audioSinkException: Exception) {
                if (audioSinkException is AudioSink.UnexpectedDiscontinuityException) {
                    Log.w("AudioSink", "Ignoring UnexpectedDiscontinuityException: ${audioSinkException.message}")
                    return
                }
                listener.onAudioSinkError(audioSinkException)
            }
        })
    }
}
