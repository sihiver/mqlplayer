package com.sihiver.mqltv

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import coil.load
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.playback.DrmPlaybackHelper
import com.sihiver.mqltv.repository.ChannelRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivityRadio : ComponentActivity() {

    private companion object {
        private const val TAG = "PlayerActivityRadio"
    }

    private var exoPlayer: ExoPlayer? = null
    private var visualizer: AudioVisualizerView? = null
    private var tvStatus: TextView? = null
    private var tvTitle: TextView? = null
    private var imgLogo: ImageView? = null
    private var imgBg: ImageView? = null

    private var radioChannels: List<Channel> = emptyList()
    private var currentIndex = 0
    private var radioLoadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        overridePendingTransition(0, 0)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_radio_player)

        visualizer = findViewById(R.id.visualizer)
        tvStatus = findViewById(R.id.tv_status)
        tvTitle = findViewById(R.id.tv_title)
        imgLogo = findViewById(R.id.img_logo)
        imgBg = findViewById(R.id.img_radio_bg)

        ChannelRepository.loadChannels(this)
        val all = ChannelRepository.getAllChannels()
        val radios = all.filter { it.category.contains("radio", ignoreCase = true) }
        radioChannels = if (radios.isNotEmpty()) radios else all

        val targetId = intent.getIntExtra("CHANNEL_ID", -1)
            .takeIf { it > 0 } ?: intent.getIntExtra("EXTRA_CHANNEL_ID", -1)

        val idx = radioChannels.indexOfFirst { it.id == targetId }
        currentIndex = if (idx >= 0) idx else 0

        initializePlayer()
        playCurrentChannel()
    }

    private fun initializePlayer() {
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36")
            .setAllowCrossProtocolRedirects(true)
        val dataSourceFactory = DefaultDataSource.Factory(this, httpDataSourceFactory)

        exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build().apply {
                playWhenReady = true
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_BUFFERING -> {
                                tvStatus?.text = "Memuat..."
                                visualizer?.setPlaying(false)
                            }
                            Player.STATE_READY -> {
                                if (playWhenReady) {
                                    tvStatus?.text = "Sedang Memutar"
                                    visualizer?.setPlaying(true)
                                } else {
                                    tvStatus?.text = "Dijeda"
                                    visualizer?.setPlaying(false)
                                }
                            }
                            Player.STATE_ENDED -> {
                                tvStatus?.text = "Selesai"
                                visualizer?.setPlaying(false)
                            }
                            Player.STATE_IDLE -> {
                                tvStatus?.text = "Siap"
                                visualizer?.setPlaying(false)
                            }
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        visualizer?.setPlaying(isPlaying)
                        if (isPlaying) {
                            tvStatus?.text = "Sedang Memutar"
                        } else if (playbackState != Player.STATE_BUFFERING) {
                            tvStatus?.text = "Dijeda"
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.e(TAG, "ExoPlayer error: ${error.message}", error)
                        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                            seekToDefaultPosition()
                            prepare()
                            play()
                            return
                        }
                        tvStatus?.text = "Gagal memutar siaran"
                        visualizer?.setPlaying(false)
                    }
                })
            }
    }

    private fun playCurrentChannel() {
        if (radioChannels.isEmpty()) {
            Toast.makeText(this, "Tidak ada saluran radio", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val channel = radioChannels[currentIndex]
        tvTitle?.text = channel.name
        tvStatus?.text = "Menyambungkan..."

        if (channel.logo.isNotBlank()) {
            imgLogo?.load(channel.logo)
            imgBg?.load(channel.logo)
        } else {
            imgLogo?.setImageResource(R.drawable.internet_radio_icon)
            imgBg?.setImageDrawable(null)
        }

        val targetId = channel.id
        radioLoadJob?.cancel()
        radioLoadJob = lifecycleScope.launch {
            val resolved = try {
                ChannelRepository.fetchChannelStreamInfo(this@PlayerActivityRadio, targetId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error resolving radio stream info", e)
                null
            } ?: channel

            if (radioChannels.getOrNull(currentIndex)?.id != targetId) return@launch

            val player = exoPlayer ?: return@launch
            try {
                if (resolved.url.isBlank()) {
                    tvStatus?.text = "URL siaran kosong"
                    visualizer?.setPlaying(false)
                    return@launch
                }
                val mediaSource = DrmPlaybackHelper.buildMediaSource(this@PlayerActivityRadio, resolved)
                player.setMediaSource(mediaSource)
                player.prepare()
                player.play()
            } catch (e: Exception) {
                Log.e(TAG, "Error playing radio: ${e.message}", e)
                tvStatus?.text = "Error: ${e.message}"
            }
        }
    }

    private fun prevChannel() {
        if (radioChannels.isEmpty()) return
        currentIndex = if (currentIndex > 0) currentIndex - 1 else radioChannels.size - 1
        playCurrentChannel()
    }

    private fun nextChannel() {
        if (radioChannels.isEmpty()) return
        currentIndex = if (currentIndex < radioChannels.size - 1) currentIndex + 1 else 0
        playCurrentChannel()
    }

    private fun togglePlayPause() {
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            player.play()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                prevChannel()
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                nextChannel()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePlayPause()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStart() {
        super.onStart()
        exoPlayer?.let {
            if (!it.isPlaying && it.playbackState == Player.STATE_READY) {
                it.play()
            }
        }
    }

    override fun onPause() {
        exoPlayer?.pause()
        super.onPause()
    }

    override fun onStop() {
        exoPlayer?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        exoPlayer?.release()
        exoPlayer = null
        visualizer?.setPlaying(false)
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }
}
