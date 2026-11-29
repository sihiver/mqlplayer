package com.sihiver.mqltv

import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.playback.ChannelMixerAudioProcessor
import com.sihiver.mqltv.playback.DrmPlaybackHelper
import com.sihiver.mqltv.playback.PlaybackSettings
import com.sihiver.mqltv.playback.VideoDisplayHelper
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.service.PresenceManager
import com.sihiver.mqltv.tv.TvHomeRecommendations
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

@OptIn(UnstableApi::class)
class PlayerActivityNative : ComponentActivity() {

    private var videoView: ResizableVideoView? = null
    private var activeMediaPlayer: MediaPlayer? = null
    private var selectedAudioTrackOrder: Int = 0
    private var fallbackStarted = false
    private lateinit var presenceManager: PresenceManager
    private var overlayController: PlayerChannelOverlayController? = null

    private var channelId: Int = -1
    private var currentChannelIndex: Int = 0
    private val uiHandler = Handler(Looper.getMainLooper())

    private lateinit var channelListLauncher: ActivityResultLauncher<Intent>

    private var channelLoadJob: Job? = null
    private var expiryWatcherJob: Job? = null
    private var isClosingPlayer: Boolean = false
    private var idleCloseTimeoutMs: Long = 0L
    private var lastUserInteractionAtMs: Long = 0L
    private var idleCloseRunnable: Runnable? = null
    private var idleDialog: android.app.AlertDialog? = null
    private var idleCountdownRunnable: Runnable? = null

    private fun startFallbackPlayer(channelId: Int) {
        if (fallbackStarted) return
        fallbackStarted = true

        presenceManager.sendOfflinePresence()
        Toast.makeText(this, "Native decoder gagal, beralih ke ExoPlayer", Toast.LENGTH_SHORT).show()

        startActivity(
            Intent(this, PlayerActivityExo::class.java).apply {
                putExtra("CHANNEL_ID", channelId)
            }
        )
        finish()
    }

    private fun startExpiryWatcher() {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = lifecycleScope.launch {
            delay(60_000.milliseconds)
            while (true) {
                if (!AuthRepository.isLoggedIn(this@PlayerActivityNative)) {
                    startActivity(
                        Intent(this@PlayerActivityNative, LoginActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                if (AuthRepository.isExpiredNow(this@PlayerActivityNative) ||
                    AuthRepository.probeExpiredFromPlaylistUrl(this@PlayerActivityNative) ||
                    AuthRepository.probeExpiredFromLoginIfNeeded(this@PlayerActivityNative)
                ) {
                    startActivity(
                        Intent(this@PlayerActivityNative, ExpiredActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val baseCallback = window.callback
        window.callback = object : Window.Callback by baseCallback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                return if (handlePlayerKeyEvent(event)) true else baseCallback.dispatchKeyEvent(event)
            }
        }

        presenceManager = PresenceManager(this)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        try {
            val isTvDevice = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (isTvDevice) {
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        } catch (e: Exception) {
            Log.w("PlayerActivityNative", "Failed to hide system UI: ${e.message}")
        }

        requestedOrientation = resolvePlayerRequestedOrientation(this)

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

        channelId = intent.getIntExtra("CHANNEL_ID", -1)
        if (channelId < 0) {
            Toast.makeText(this, "Channel ID tidak valid", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (overlayController?.isVisible() == true) {
                    overlayController?.hide()
                    return
                }
                closePlayerAndFinish("back")
            }
        })

        channelListLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                val selectedId = result.data?.getIntExtra(ChannelListActivity.EXTRA_SELECTED_CHANNEL_ID, -1) ?: -1
                if (selectedId > 0 && selectedId != channelId) {
                    ChannelRepository.loadChannels(this)
                    val channel = ChannelRepository.getChannelById(selectedId)
                    if (channel != null) {
                        switchChannelInPlace(channel)
                    }
                }
            }
        }

        val rootLayout = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(android.graphics.Color.BLACK)
        }

        val vv = ResizableVideoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                android.view.Gravity.CENTER,
            )
            resizeMode = PlaybackSettings.getAspectRatio(this@PlayerActivityNative)
            setOnClickListener {
                overlayController?.show()
            }
            setOnPreparedListener { mp ->
                activeMediaPlayer = mp
                selectedAudioTrackOrder = 0
                mp.isLooping = false
                applyAudioChannelBalance(mp, PlaybackSettings.getAudioChannelMode(this@PlayerActivityNative))
                setVideoSize(mp.videoWidth, mp.videoHeight)
                mp.setOnVideoSizeChangedListener { _, w, h ->
                    if (w > 0 && h > 0) setVideoSize(w, h)
                }
                if (!isPlaying) {
                    start()
                }
                presenceManager.startHeartbeat()
            }
            setOnErrorListener { _, _, _ ->
                Log.w("PlayerActivityNative", "Native player error, falling back to ExoPlayer")
                startFallbackPlayer(channelId)
                true
            }
        }
        videoView = vv
        rootLayout.addView(vv)

        overlayController = PlayerChannelOverlayController(this, rootLayout) { channel ->
            switchChannelInPlace(channel)
        }

        setContentView(rootLayout)
    }

    private fun applyAudioChannelBalance(mp: MediaPlayer?, mode: Int) {
        if (mp == null) return
        try {
            when (mode) {
                ChannelMixerAudioProcessor.MODE_LEFT_ONLY -> mp.setVolume(1f, 0f)
                ChannelMixerAudioProcessor.MODE_RIGHT_ONLY -> mp.setVolume(0f, 1f)
                else -> mp.setVolume(1f, 1f)
            }
        } catch (e: Exception) {
            Log.w("PlayerActivityNative", "applyAudioChannelBalance failed: ${e.message}")
        }
    }

    private fun toggleAudioTrackOrLrChannel() {
        val mp = activeMediaPlayer
        if (mp != null) {
            try {
                val infos = mp.trackInfo
                val audioIndices = mutableListOf<Int>()
                val audioLabels = mutableListOf<String>()
                infos?.forEachIndexed { idx, ti ->
                    if (ti != null && ti.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                        audioIndices.add(idx)
                        val lang = ti.language?.trim().orEmpty()
                        val label = if (lang.isNotEmpty() && !lang.equals("und", ignoreCase = true)) {
                            "Track ${audioIndices.size} (${lang.uppercase(Locale.US)})"
                        } else {
                            "Track ${audioIndices.size}"
                        }
                        audioLabels.add(label)
                    }
                }
                if (audioIndices.size > 1) {
                    selectedAudioTrackOrder = (selectedAudioTrackOrder + 1) % audioIndices.size
                    mp.selectTrack(audioIndices[selectedAudioTrackOrder])
                    Toast.makeText(this, "Audio: ${audioLabels[selectedAudioTrackOrder]}", Toast.LENGTH_SHORT).show()
                    return
                }
            } catch (e: Exception) {
                Log.w("PlayerActivityNative", "Discrete track switch failed, falling back to L/R balance", e)
            }
        }

        val curMode = PlaybackSettings.getAudioChannelMode(this)
        val (newMode, label) = PlaybackSettings.nextAudioChannelMode(curMode)
        PlaybackSettings.setAudioChannelMode(this, newMode)
        applyAudioChannelBalance(mp, newMode)
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
    }

    private fun loadAndPlayChannel(targetId: Int) {
        channelLoadJob?.cancel()
        fallbackStarted = false
        activeMediaPlayer = null

        channelLoadJob = lifecycleScope.launch {
            ChannelRepository.loadChannels(this@PlayerActivityNative)
            val fetched = try {
                ChannelRepository.fetchChannelStreamInfo(this@PlayerActivityNative, targetId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("PlayerActivityNative", "Error fetching stream info", e)
                null
            }

            if (targetId != channelId) return@launch

            if (fetched == null) {
                Toast.makeText(this@PlayerActivityNative, "Channel tidak ditemukan", Toast.LENGTH_SHORT).show()
                return@launch
            }

            val resolved = DrmPlaybackHelper.resolveChannelForPlayback(fetched)
            val streamUrl = resolved.url.trim()
            if (streamUrl.isBlank()) {
                Toast.makeText(this@PlayerActivityNative, "URL stream kosong", Toast.LENGTH_SHORT).show()
                return@launch
            }

            // Redirect DRM, DASH (.mpd), Radio, or MX Player channels automatically
            val isRadio = resolved.category.contains("radio", ignoreCase = true)
            val needsExo = DrmPlaybackHelper.requiresExoDrm(resolved) || DrmPlaybackHelper.isDashMpdUrl(streamUrl)
            val useMx = PlaybackSettings.isUseMxPlayer(this@PlayerActivityNative) && !needsExo
            if (isRadio || needsExo || useMx) {
                stopPlaybackOnly()
                if (isRadio) {
                    PlayerIntents.launchPlayer(this@PlayerActivityNative, resolved)
                } else {
                    PlayerIntents.dispatchResolvedChannel(this@PlayerActivityNative, resolved)
                }
                finish()
                return@launch
            }

            currentChannelIndex = ChannelRepository.getChannelsOrderedForActiveLiveTab(this@PlayerActivityNative, targetId)
                .indexOfFirst { it.id == targetId }
                .coerceAtLeast(0)
            overlayController?.setCurrentChannelId(targetId)
            ChannelRepository.addToRecentlyWatched(this@PlayerActivityNative, targetId)

            try {
                presenceManager.sendOnlinePresence(resolved.name, resolved.url)
            } catch (_: Exception) {
            }

            val vv = videoView ?: return@launch
            vv.resizeMode = PlaybackSettings.getAspectRatio(this@PlayerActivityNative)
            vv.post {
                if (isFinishing || isDestroyed || targetId != channelId) return@post
                runCatching {
                    vv.stopPlayback()
                    val headers = DrmPlaybackHelper.parseStreamHeaders(resolved.drmLicenseUrl)
                    if (headers.isNotEmpty()) {
                        vv.setVideoURI(streamUrl.toUri(), headers)
                    } else {
                        vv.setVideoURI(streamUrl.toUri())
                    }
                }.onFailure {
                    Toast.makeText(this@PlayerActivityNative, "Native player error", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun switchChannelInPlace(channel: Channel) {
        if (channel.id == channelId) return
        channelId = channel.id
        intent.putExtra("CHANNEL_ID", channel.id)
        overlayController?.setCurrentChannelId(channel.id)
        presenceManager.stopHeartbeat()
        applyAudioChannelBalance(activeMediaPlayer, ChannelMixerAudioProcessor.MODE_STEREO)
        try {
            activeMediaPlayer?.setVolume(0f, 0f)
        } catch (_: Exception) {
        }
        loadAndPlayChannel(channel.id)
    }

    private fun handlePlayerKeyEvent(event: KeyEvent): Boolean {
        if (overlayController?.isVisible() == true) {
            return overlayController?.dispatchKeyEvent(event) == true
        }

        if (PlaybackSettings.isAudioLrKey(event)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                toggleAudioTrackOrLrChannel()
            }
            return true
        }

        if (overlayController?.dispatchKeyEvent(event) == true) {
            return true
        }

        val keyCode = event.keyCode
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    overlayController?.show()
                }
                return true
            }
        }

        if (event.action != KeyEvent.ACTION_DOWN) return false

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                switchToNextChannel(previous = true)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                switchToNextChannel(previous = false)
                return true
            }
        }

        return false
    }

    private fun switchToNextChannel(previous: Boolean) {
        val channels = ChannelRepository.getChannelsOrderedForActiveLiveTab(this, channelId)
        if (channels.isEmpty()) return

        var currentIndex = channels.indexOfFirst { it.id == channelId }
        var activeChannels = channels
        if (currentIndex == -1) {
            activeChannels = ChannelRepository.sortLiveChannelsLocalSportsFirst(ChannelRepository.getAllChannels())
            currentIndex = activeChannels.indexOfFirst { it.id == channelId }
        }
        if (currentIndex == -1) return

        val newIndex = if (previous) {
            if (currentIndex > 0) currentIndex - 1 else activeChannels.size - 1
        } else {
            if (currentIndex < activeChannels.size - 1) currentIndex + 1 else 0
        }

        switchChannelInPlace(activeChannels[newIndex])
    }

    override fun onStart() {
        super.onStart()
        if (channelId > 0) {
            loadAndPlayChannel(channelId)
        }
    }

    override fun onResume() {
        super.onResume()
        requestedOrientation = resolvePlayerRequestedOrientation(this)
        videoView?.let {
            it.resizeMode = PlaybackSettings.getAspectRatio(this)
            it.requestLayout()
        }
        startExpiryWatcher()
        startIdleCloseWatcher()
    }

    override fun onPause() {
        stopIdleCloseWatcher()
        stopExpiryWatcher()
        super.onPause()
    }

    override fun onUserLeaveHint() {
        TvHomeRecommendations.syncForLauncherRefreshBlocking(applicationContext)
        super.onUserLeaveHint()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        markUserInteraction()
    }

    private fun readIdleCloseTimeoutMs(): Long {
        val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
        val minutes = prefs.getInt("idle_close_minutes", -1)
        if (minutes >= 0) {
            if (minutes <= 0) return 0L
            return minutes.toLong() * 60L * 1000L
        }

        val hours = prefs.getInt("idle_close_hours", -1)
        if (hours >= 0) {
            if (hours <= 0) return 0L
            return hours.toLong() * 60L * 60L * 1000L
        }

        return 60L * 60L * 1000L
    }

    private fun markUserInteraction() {
        if (idleCloseTimeoutMs <= 0L) return
        lastUserInteractionAtMs = SystemClock.elapsedRealtime()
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

                val idleFor = SystemClock.elapsedRealtime() - lastUserInteractionAtMs
                if (idleFor >= timeout) {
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
        val dialogBuilder = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Inaktivitas Dideteksi")
            .setMessage("Apakah Anda masih menonton? Aplikasi akan keluar otomatis dalam $countdownSeconds detik.")
            .setPositiveButton("Ya (Tetap Menonton)") { dialog, _ ->
                dialog.dismiss()
                markUserInteraction()
                startIdleCloseWatcher()
            }
            .setNegativeButton("Tidak (Keluar)") { dialog, _ ->
                dialog.dismiss()
                closePlayerAndFinish("idle_timeout_confirmed")
            }
            .setOnCancelListener {
                markUserInteraction()
                startIdleCloseWatcher()
            }
            .setOnDismissListener {
                idleCountdownRunnable?.let(uiHandler::removeCallbacks)
                idleCountdownRunnable = null
                idleDialog = null
            }

        val dialog = dialogBuilder.create()
        idleDialog = dialog
        dialog.show()

        idleCountdownRunnable = object : Runnable {
            override fun run() {
                countdownSeconds--
                if (countdownSeconds <= 0) {
                    dialog.dismiss()
                    closePlayerAndFinish("idle_timeout")
                } else {
                    dialog.setMessage("Apakah Anda masih menonton? Aplikasi akan keluar otomatis dalam $countdownSeconds detik.")
                    uiHandler.postDelayed(this, 1000L)
                }
            }
        }
        uiHandler.postDelayed(idleCountdownRunnable!!, 1000L)
    }

    private fun stopPlaybackOnly() {
        channelLoadJob?.cancel()
        channelLoadJob = null
        activeMediaPlayer = null
        presenceManager.stopHeartbeat()
        runCatching {
            videoView?.stopPlayback()
        }
    }

    private fun closePlayerAndFinish(reason: String) {
        if (isClosingPlayer) return
        if (isFinishing || isDestroyed) return
        isClosingPlayer = true

        Log.d("PlayerActivityNative", "Closing player & finishing (reason=$reason)")
        presenceManager.sendOfflinePresence()

        try {
            stopIdleCloseWatcher()
            stopExpiryWatcher()
        } catch (_: Exception) {
        }

        stopPlaybackOnly()
        videoView = null
        finish()
    }

    override fun onStop() {
        super.onStop()
        stopPlaybackOnly()
    }

    override fun onDestroy() {
        overlayController?.destroy()
        overlayController = null
        if (::presenceManager.isInitialized) {
            presenceManager.dispose()
        }
        super.onDestroy()
    }
}

class ResizableVideoView(context: android.content.Context) : android.widget.VideoView(context) {
    var resizeMode: String = "Fit"
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0

    fun setVideoSize(width: Int, height: Int) {
        videoWidth = width
        videoHeight = height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (videoWidth > 0 && videoHeight > 0) {
            val widthSpecSize = MeasureSpec.getSize(widthMeasureSpec)
            val heightSpecSize = MeasureSpec.getSize(heightMeasureSpec)

            var viewWidth = widthSpecSize
            var viewHeight = heightSpecSize

            val effectiveMode = VideoDisplayHelper.effectiveAspectRatioSetting(
                resizeMode,
                videoWidth,
                videoHeight,
            )

            when (effectiveMode) {
                "Fill" -> {
                    setMeasuredDimension(viewWidth, viewHeight)
                    return
                }
                "Zoom" -> {
                    val viewAspect = viewWidth.toFloat() / viewHeight
                    val videoAspect = videoWidth.toFloat() / videoHeight
                    if (videoAspect > viewAspect) {
                        viewWidth = (viewHeight * videoAspect).toInt()
                    } else {
                        viewHeight = (viewWidth / videoAspect).toInt()
                    }
                    setMeasuredDimension(viewWidth, viewHeight)
                    return
                }
                "16:9" -> {
                    val targetAspect = 16f / 9f
                    val viewAspect = viewWidth.toFloat() / viewHeight
                    if (targetAspect > viewAspect) {
                        viewHeight = (viewWidth / targetAspect).toInt()
                    } else {
                        viewWidth = (viewHeight * targetAspect).toInt()
                    }
                    setMeasuredDimension(viewWidth, viewHeight)
                    return
                }
                "4:3" -> {
                    val targetAspect = 4f / 3f
                    val viewAspect = viewWidth.toFloat() / viewHeight
                    if (targetAspect > viewAspect) {
                        viewHeight = (viewWidth / targetAspect).toInt()
                    } else {
                        viewWidth = (viewHeight * targetAspect).toInt()
                    }
                    setMeasuredDimension(viewWidth, viewHeight)
                    return
                }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
