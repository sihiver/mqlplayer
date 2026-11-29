package com.sihiver.mqltv

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import coil.load
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.playback.DiscontinuityIgnoringAudioSink
import com.sihiver.mqltv.playback.DrmPlaybackHelper
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.service.PresenceManager
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

@OptIn(UnstableApi::class)
class PlayerActivityRadio : ComponentActivity() {

    private companion object {
        private const val TAG = "PlayerActivityRadio"
        private const val MAX_AUTO_RETRIES = 3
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
    private var autoRetryJob: Job? = null
    private var autoRetryCount = 0
    private var expiryWatcherJob: Job? = null

    private lateinit var presenceManager: PresenceManager
    private val uiHandler = Handler(Looper.getMainLooper())
    private var idleCloseTimeoutMs: Long = 0L
    private var lastUserInteractionAtMs: Long = 0L
    private var idleCloseRunnable: Runnable? = null
    private var idleDialog: android.app.AlertDialog? = null
    private var idleCountdownRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        super.onCreate(savedInstanceState)

        if (!AuthRepository.isLoggedIn(this)) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        if (AuthRepository.isExpiredNow(this)) {
            startActivity(Intent(this, ExpiredActivity::class.java))
            finish()
            return
        }

        presenceManager = PresenceManager(this)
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
    }

    private fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }

        val renderersFactory = object : NextRenderersFactory(this@PlayerActivityRadio) {
            override fun buildAudioSink(
                context: android.content.Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                val defaultSink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .apply {
                        @Suppress("DEPRECATION")
                        setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    }
                    .build()
                return DiscontinuityIgnoringAudioSink(defaultSink)
            }
        }.apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        return ExoPlayer.Builder(this)
            .setRenderersFactory(renderersFactory)
            .build()
            .apply {
                setAudioAttributes(audioAttributes, true)
                setHandleAudioBecomingNoisy(true)
                playWhenReady = true
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_BUFFERING -> {
                                tvStatus?.text = "Memuat..."
                                visualizer?.setPlaying(false)
                            }
                            Player.STATE_READY -> {
                                autoRetryCount = 0
                                autoRetryJob?.cancel()
                                presenceManager.startHeartbeat()
                                if (playWhenReady) {
                                    tvStatus?.text = "Sedang Memutar"
                                    visualizer?.setPlaying(true)
                                } else {
                                    tvStatus?.text = "Dijeda"
                                    visualizer?.setPlaying(false)
                                }
                            }
                            Player.STATE_ENDED -> {
                                presenceManager.stopHeartbeat()
                                tvStatus?.text = "Selesai"
                                visualizer?.setPlaying(false)
                            }
                            Player.STATE_IDLE -> {
                                presenceManager.stopHeartbeat()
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
                        presenceManager.stopHeartbeat()
                        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                            seekToDefaultPosition()
                            prepare()
                            play()
                            return
                        }
                        if (autoRetryCount < MAX_AUTO_RETRIES) {
                            autoRetryCount++
                            val attempt = autoRetryCount
                            val delayMs = 1_500L * attempt
                            val targetId = radioChannels.getOrNull(currentIndex)?.id ?: -1
                            tvStatus?.text = "Menghubungkan ulang ($attempt/$MAX_AUTO_RETRIES)..."
                            visualizer?.setPlaying(false)
                            autoRetryJob?.cancel()
                            autoRetryJob = lifecycleScope.launch {
                                delay(delayMs)
                                if (isFinishing || isDestroyed) return@launch
                                if (attempt >= 2 && targetId > 0) {
                                    ChannelRepository.invalidateStreamInfoCache(targetId)
                                    playCurrentChannel(bypassCache = true)
                                } else {
                                    exoPlayer?.prepare()
                                    exoPlayer?.play()
                                }
                            }
                            return
                        }
                        tvStatus?.text = "Gagal memutar siaran"
                        visualizer?.setPlaying(false)
                    }
                })
                exoPlayer = this
            }
    }

    private fun playCurrentChannel(bypassCache: Boolean = false) {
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
        autoRetryJob?.cancel()
        if (!bypassCache) autoRetryCount = 0
        radioLoadJob?.cancel()
        radioLoadJob = lifecycleScope.launch {
            val resolved = try {
                ChannelRepository.fetchChannelStreamInfo(
                    this@PlayerActivityRadio,
                    targetId,
                    bypassCache = bypassCache,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error resolving radio stream info", e)
                null
            } ?: channel

            if (radioChannels.getOrNull(currentIndex)?.id != targetId) return@launch

            val player = ensurePlayer()
            try {
                if (resolved.url.isBlank()) {
                    tvStatus?.text = "URL siaran kosong"
                    visualizer?.setPlaying(false)
                    return@launch
                }
                ChannelRepository.addToRecentlyWatched(this@PlayerActivityRadio, resolved.id)
                try {
                    presenceManager.sendOnlinePresence(resolved.name, resolved.url)
                } catch (_: Exception) {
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
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_CHANNEL_UP -> {
                prevChannel()
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_CHANNEL_DOWN -> {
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

    private fun startExpiryWatcher() {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = lifecycleScope.launch {
            delay(60_000.milliseconds)
            while (true) {
                if (!AuthRepository.isLoggedIn(this@PlayerActivityRadio)) {
                    startActivity(Intent(this@PlayerActivityRadio, LoginActivity::class.java))
                    finish()
                    return@launch
                }
                if (AuthRepository.isExpiredNow(this@PlayerActivityRadio) ||
                    AuthRepository.probeExpiredFromPlaylistUrl(this@PlayerActivityRadio) ||
                    AuthRepository.probeExpiredFromLoginIfNeeded(this@PlayerActivityRadio)
                ) {
                    startActivity(Intent(this@PlayerActivityRadio, ExpiredActivity::class.java))
                    finish()
                    return@launch
                }
                delay(30_000.milliseconds)
            }
        }
    }

    private fun stopExpiryWatcher() {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = null
    }

    private fun readIdleCloseTimeoutMs(): Long {
        val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
        val minutes = prefs.getInt("idle_close_minutes", -1)
        if (minutes >= 0) return if (minutes <= 0) 0L else minutes.toLong() * 60_000L
        val hours = prefs.getInt("idle_close_hours", -1)
        if (hours >= 0) return if (hours <= 0) 0L else hours.toLong() * 3_600_000L
        return 3_600_000L
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (idleCloseTimeoutMs > 0L) {
            lastUserInteractionAtMs = SystemClock.elapsedRealtime()
        }
    }

    private fun startIdleCloseWatcher() {
        stopIdleCloseWatcher()
        idleCloseTimeoutMs = readIdleCloseTimeoutMs()
        if (idleCloseTimeoutMs <= 0L) return
        lastUserInteractionAtMs = SystemClock.elapsedRealtime()
        idleCloseRunnable = object : Runnable {
            override fun run() {
                val timeout = idleCloseTimeoutMs
                if (timeout <= 0L) return
                if (SystemClock.elapsedRealtime() - lastUserInteractionAtMs >= timeout) {
                    showIdleConfirmationDialog()
                    return
                }
                uiHandler.postDelayed(this, 60_000L)
            }
        }
        uiHandler.postDelayed(idleCloseRunnable!!, 60_000L)
    }

    private fun stopIdleCloseWatcher() {
        idleCloseRunnable?.let(uiHandler::removeCallbacks)
        idleCloseRunnable = null
        idleCloseTimeoutMs = 0L
        idleDialog?.dismiss()
        idleDialog = null
        idleCountdownRunnable?.let(uiHandler::removeCallbacks)
        idleCountdownRunnable = null
    }

    private fun showIdleConfirmationDialog() {
        stopIdleCloseWatcher()
        var countdownSeconds = 60
        val dialog = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Inaktivitas Dideteksi")
            .setMessage("Apakah Anda masih mendengarkan? Aplikasi akan keluar otomatis dalam $countdownSeconds detik.")
            .setPositiveButton("Ya (Tetap Dengar)") { d, _ ->
                d.dismiss()
                startIdleCloseWatcher()
            }
            .setNegativeButton("Tidak (Keluar)") { d, _ ->
                d.dismiss()
                finish()
            }
            .setOnCancelListener { startIdleCloseWatcher() }
            .setOnDismissListener {
                idleCountdownRunnable?.let(uiHandler::removeCallbacks)
                idleCountdownRunnable = null
                idleDialog = null
            }
            .create()
        idleDialog = dialog
        dialog.show()

        idleCountdownRunnable = object : Runnable {
            override fun run() {
                countdownSeconds--
                if (countdownSeconds <= 0) {
                    dialog.dismiss()
                    finish()
                } else {
                    dialog.setMessage("Apakah Anda masih mendengarkan? Aplikasi akan keluar otomatis dalam $countdownSeconds detik.")
                    uiHandler.postDelayed(this, 1000L)
                }
            }
        }
        uiHandler.postDelayed(idleCountdownRunnable!!, 1000L)
    }

    private fun releasePlayer() {
        radioLoadJob?.cancel()
        radioLoadJob = null
        autoRetryJob?.cancel()
        autoRetryJob = null
        exoPlayer?.let { p ->
            try {
                p.stop()
                p.clearMediaItems()
                p.release()
            } catch (_: Exception) {
            }
        }
        exoPlayer = null
        visualizer?.setPlaying(false)
    }

    override fun onStart() {
        super.onStart()
        ensurePlayer()
        playCurrentChannel()
    }

    override fun onResume() {
        super.onResume()
        startExpiryWatcher()
        startIdleCloseWatcher()
    }

    override fun onPause() {
        stopIdleCloseWatcher()
        stopExpiryWatcher()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing && ::presenceManager.isInitialized) {
            presenceManager.sendOfflinePresence()
        } else if (::presenceManager.isInitialized) {
            presenceManager.stopHeartbeat()
        }
        releasePlayer()
    }

    override fun onDestroy() {
        releasePlayer()
        if (::presenceManager.isInitialized) {
            presenceManager.dispose()
        }
        super.onDestroy()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
