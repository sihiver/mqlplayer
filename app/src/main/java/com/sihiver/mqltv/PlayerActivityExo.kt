package com.sihiver.mqltv

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.playback.ChannelMixerAudioProcessor
import com.sihiver.mqltv.playback.DiscontinuityIgnoringAudioSink
import com.sihiver.mqltv.playback.DrmPlaybackHelper
import com.sihiver.mqltv.playback.PlaybackSettings
import com.sihiver.mqltv.playback.StreamLoadingHelper
import com.sihiver.mqltv.playback.VideoDisplayHelper
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.service.PresenceManager
import com.sihiver.mqltv.tv.TvHomeRecommendations
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

@OptIn(UnstableApi::class)
class PlayerActivityExo : ComponentActivity() {

    private companion object {
        private const val MAX_AUTO_RETRIES = 8
        private const val BUFFERING_STALL_TIMEOUT_MS = 15_000L
    }

    private var exoPlayer: ExoPlayer? = null
    private var trackSelector: DefaultTrackSelector? = null
    private var channelMixerAudioProcessor: ChannelMixerAudioProcessor? = null
    private var playerView: PlayerView? = null
    private var channelId: Int = -1
    private var overlayController: PlayerChannelOverlayController? = null
    private var currentChannelIndex = 0
    private val uiHandler = Handler(Looper.getMainLooper())

    private lateinit var channelListLauncher: ActivityResultLauncher<Intent>

    private var expiryWatcherJob: Job? = null
    private var forceSwDecoderFallback = false
    private var hasRenderedFrameForCurrentMedia = false
    private var activeDecoderMode: String = ""

    private var isClosingPlayer: Boolean = false
    private var isReleasingPlayer: Boolean = false
    private var channelLoadJob: Job? = null
    private var autoRetryJob: Job? = null
    private var autoRetryCount: Int = 0
    private var loadingHelper: StreamLoadingHelper? = null

    private val stallWatchdogRunnable = Runnable {
        if (isFinishing || isDestroyed || isClosingPlayer) return@Runnable
        val player = exoPlayer ?: return@Runnable
        if (player.playbackState == Player.STATE_BUFFERING && player.playWhenReady) {
            if (autoRetryCount < MAX_AUTO_RETRIES) {
                autoRetryCount++
                val attempt = autoRetryCount
                val retryChannelId = channelId
                Log.w(
                    "PlayerActivityExo",
                    "Buffering stall > ${BUFFERING_STALL_TIMEOUT_MS}ms; auto-recovering ($attempt/$MAX_AUTO_RETRIES)",
                )
                autoRetryJob?.cancel()
                if (attempt >= 2 && retryChannelId > 0) {
                    ChannelRepository.invalidateStreamInfoCache(retryChannelId)
                    initializePlayer(bypassCache = true)
                } else {
                    player.seekToDefaultPosition()
                    player.prepare()
                    player.play()
                }
            }
        }
    }

    private var idleCloseTimeoutMs: Long = 0L
    private var lastUserInteractionAtMs: Long = 0L
    private var idleCloseRunnable: Runnable? = null
    private var idleDialog: android.app.AlertDialog? = null
    private var idleCountdownRunnable: Runnable? = null

    private lateinit var presenceManager: PresenceManager

    private fun startExpiryWatcher() {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = lifecycleScope.launch {
            delay(60_000.milliseconds)
            while (true) {
                if (!AuthRepository.isLoggedIn(this@PlayerActivityExo)) {
                    startActivity(
                        Intent(this@PlayerActivityExo, LoginActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                if (AuthRepository.isExpiredNow(this@PlayerActivityExo) ||
                    AuthRepository.probeExpiredFromPlaylistUrl(this@PlayerActivityExo) ||
                    AuthRepository.probeExpiredFromLoginIfNeeded(this@PlayerActivityExo)
                ) {
                    startActivity(
                        Intent(this@PlayerActivityExo, ExpiredActivity::class.java)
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

    override fun onUserInteraction() {
        super.onUserInteraction()
        markUserInteraction()
    }

    override fun onDestroy() {
        overlayController?.destroy()
        overlayController = null
        if (::presenceManager.isInitialized) {
            presenceManager.dispose()
        }
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val baseCallback = window.callback
        window.callback = object : Window.Callback by baseCallback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                return if (handlePlayerKeyEvent(event)) true else baseCallback.dispatchKeyEvent(event)
            }
        }

        val accelerationSetting = PlaybackSettings.getExoAcceleration(this)
        if (accelerationSetting != "SW (Software)") {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            )
        }

        requestedOrientation = resolvePlayerRequestedOrientation(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
        window.setWindowAnimations(0)

        presenceManager = PresenceManager(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (overlayController?.isVisible() == true) {
                    overlayController?.hide()
                    return
                }
                closePlayerAndFinish("back")
            }
        })

        if (!AuthRepository.isLoggedIn(this)) {
            startActivity(
                Intent(this, LoginActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            finish()
            return
        }

        if (AuthRepository.isExpiredNow(this)) {
            startActivity(
                Intent(this, ExpiredActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            finish()
            return
        }

        channelId = resolveChannelIdFromIntent(intent)

        channelListLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                val selectedId = result.data?.getIntExtra(ChannelListActivity.EXTRA_SELECTED_CHANNEL_ID, -1) ?: -1
                if (selectedId > 0 && selectedId != channelId) {
                    ChannelRepository.loadChannels(this)
                    val channel = ChannelRepository.getChannelById(selectedId)
                    if (channel != null) {
                        switchChannel(channel)
                    }
                }
            }
        }

        val rootLayout = FrameLayout(this).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            resizeMode = VideoDisplayHelper.exoResizeMode(PlaybackSettings.getAspectRatio(this@PlayerActivityExo))
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            setKeepContentOnPlayerReset(true)
            setUseController(false)
            keepScreenOn = true
            useController = false
            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnClickListener {
                overlayController?.show()
            }
        }

        rootLayout.addView(playerView)

        val density = resources.displayMetrics.density
        val spinnerSize = (64f * density).toInt()
        val loadingProgressBar = ProgressBar(this, null, android.R.attr.progressBarStyleLarge).apply {
            isIndeterminate = true
            visibility = View.GONE
        }
        rootLayout.addView(
            loadingProgressBar,
            FrameLayout.LayoutParams(spinnerSize, spinnerSize, Gravity.CENTER)
        )
        loadingHelper = StreamLoadingHelper(uiHandler, loadingProgressBar)

        overlayController = PlayerChannelOverlayController(this, rootLayout) { channel ->
            switchChannel(channel)
        }

        setContentView(rootLayout)

        try {
            val isTvDevice = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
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
            Log.w("PlayerActivityExo", "Failed to hide system UI: ${e.message}")
        }
    }

    override fun onUserLeaveHint() {
        TvHomeRecommendations.syncForLauncherRefreshBlocking(applicationContext)
        super.onUserLeaveHint()
    }

    override fun onResume() {
        super.onResume()
        requestedOrientation = resolvePlayerRequestedOrientation(this)
        val vs = exoPlayer?.videoSize ?: VideoSize.UNKNOWN
        updatePlayerViewResizeMode(vs.width, vs.height, vs.pixelWidthHeightRatio)
        trackSelector?.let { ts ->
            val isTunneling = activeDecoderMode == "HW+ (Tunneling)"
            PlaybackSettings.applyTrackQuality(ts, this, isTunneling, clearTrackOverrides = false)
        }
        startExpiryWatcher()
        startIdleCloseWatcher()
    }

    override fun onPause() {
        stopIdleCloseWatcher()
        stopExpiryWatcher()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newId = resolveChannelIdFromIntent(intent)
        if (newId > 0 && newId != channelId) {
            ChannelRepository.loadChannels(this)
            val channel = ChannelRepository.getChannelById(newId)
            if (channel != null) {
                switchChannel(channel)
            } else {
                channelId = newId
                releasePlayer()
                initializePlayer()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        initializePlayer()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && ::presenceManager.isInitialized) {
            presenceManager.onPlayerStopped(isFinishing)
        }
        releasePlayer()
    }

    private fun toggleAudioTrackOrLrChannel() {
        val player = exoPlayer
        val ts = trackSelector
        if (player != null && ts != null) {
            val currentTracks: Tracks = player.currentTracks
            val audioGroups = currentTracks.groups.filter {
                it.type == C.TRACK_TYPE_AUDIO && it.isSupported
            }
            val totalDiscreteTracks = audioGroups.sumOf { it.length }
            if (totalDiscreteTracks > 1) {
                var selectedFlatIdx = 0
                var flatIdx = 0
                for (g in audioGroups) {
                    for (t in 0 until g.length) {
                        if (g.isTrackSelected(t)) {
                            selectedFlatIdx = flatIdx
                        }
                        flatIdx++
                    }
                }
                val nextFlatIdx = (selectedFlatIdx + 1) % totalDiscreteTracks
                flatIdx = 0
                for (g in audioGroups) {
                    for (t in 0 until g.length) {
                        if (flatIdx == nextFlatIdx) {
                            val fmt = g.getTrackFormat(t)
                            val lang = fmt.language?.uppercase().orEmpty()
                            val lbl = fmt.label ?: "Track ${nextFlatIdx + 1}"
                            val desc = if (lang.isNotEmpty()) "$lbl ($lang)" else lbl
                            ts.setParameters(
                                ts.buildUponParameters()
                                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, t))
                                    .build()
                            )
                            Toast.makeText(this, "Audio Track: $desc", Toast.LENGTH_SHORT).show()
                            return
                        }
                        flatIdx++
                    }
                }
            }
        }

        val mixer = channelMixerAudioProcessor ?: return
        val (newMode, label) = PlaybackSettings.nextAudioChannelMode(mixer.getMode())
        mixer.setMode(newMode)
        PlaybackSettings.setAudioChannelMode(this, newMode)
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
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

    private fun updatePlayerViewResizeMode(
        videoWidth: Int = 0,
        videoHeight: Int = 0,
        pixelAspectRatio: Float = 1f,
    ) {
        val view = playerView ?: return
        view.resizeMode = VideoDisplayHelper.exoResizeMode(
            PlaybackSettings.getAspectRatio(this),
            videoWidth,
            videoHeight,
            pixelAspectRatio,
        )
    }

    private fun initializePlayer(bypassCache: Boolean = false) {
        channelLoadJob?.cancel()
        autoRetryJob?.cancel()

        val targetChannelId = channelId
        channelLoadJob = lifecycleScope.launch {
            ChannelRepository.loadChannels(this@PlayerActivityExo)

            val resolved = try {
                ChannelRepository.fetchChannelStreamInfo(
                    this@PlayerActivityExo,
                    targetChannelId,
                    bypassCache = bypassCache
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("PlayerActivityExo", "Error fetching stream info", e)
                null
            }

            if (targetChannelId != channelId) return@launch

            if (resolved == null) {
                Toast.makeText(this@PlayerActivityExo, "Gagal memuat channel", Toast.LENGTH_SHORT).show()
                if (exoPlayer == null) {
                    finish()
                } else {
                    overlayController?.show()
                }
                return@launch
            }

            setupPlayerWithChannel(resolved)
        }
    }

    private fun setupPlayerWithChannel(channel: Channel) {
        try {
            if (channel.category.contains("radio", ignoreCase = true)) {
                releasePlayer()
                PlayerIntents.launchPlayer(this, channel)
                finish()
                return
            }

            val resolved = DrmPlaybackHelper.resolveChannelForPlayback(channel)
            val needsExoDrm = DrmPlaybackHelper.requiresExoDrm(resolved)
            val playerType = PlaybackSettings.getPlayerType(this)
            val useMx = PlaybackSettings.isUseMxPlayer(this) && !needsExoDrm
            val targetOtherEngine = !needsExoDrm && (
                playerType.equals("VLC", ignoreCase = true) ||
                    (playerType.equals("Native", ignoreCase = true) && !DrmPlaybackHelper.isDashMpdUrl(resolved.url))
                )
            if (useMx || targetOtherEngine) {
                releasePlayer()
                PlayerIntents.dispatchResolvedChannel(this, resolved)
                finish()
                return
            }

            val accelerationSetting = if (forceSwDecoderFallback) {
                "SW (Software)"
            } else {
                PlaybackSettings.getExoAcceleration(this)
            }
            val isTunnelingEnabled = accelerationSetting == "HW+ (Tunneling)"

            currentChannelIndex = ChannelRepository.getChannelsOrderedForActiveLiveTab(this, resolved.id)
                .indexOfFirst { it.id == resolved.id }
                .coerceAtLeast(0)
            overlayController?.setCurrentChannelId(resolved.id)
            ChannelRepository.addToRecentlyWatched(this, resolved.id)

            val mediaSource = DrmPlaybackHelper.buildMediaSource(this, resolved)
            loadingHelper?.setStreamUrl(resolved.url)
            loadingHelper?.scheduleShow()

            val existingPlayer = exoPlayer
            if (existingPlayer != null && activeDecoderMode == accelerationSetting) {
                try {
                    presenceManager.updateChannel(resolved.name, resolved.url)
                } catch (_: Exception) {
                }
                channelMixerAudioProcessor?.apply {
                    setMode(PlaybackSettings.getAudioChannelMode(this@PlayerActivityExo))
                    resetDetection()
                }
                trackSelector?.let { ts ->
                    PlaybackSettings.applyTrackQuality(ts, this, isTunnelingEnabled, clearTrackOverrides = true)
                }
                existingPlayer.volume = 0f
                existingPlayer.setMediaSource(mediaSource)
                existingPlayer.prepare()
                existingPlayer.playWhenReady = true
                return
            }

            if (existingPlayer != null) {
                releasePlayer()
            }

            val mixer = ChannelMixerAudioProcessor().apply {
                setMode(PlaybackSettings.getAudioChannelMode(this@PlayerActivityExo))
                setListener { suggestedMode ->
                    setMode(suggestedMode)
                    Toast.makeText(
                        this@PlayerActivityExo,
                        "Mendeteksi Dual Audio: Mengaktifkan Bahasa Indonesia otomatis",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            channelMixerAudioProcessor = mixer

            val renderersFactory = object : NextRenderersFactory(this@PlayerActivityExo) {
                override fun buildAudioRenderers(
                    context: android.content.Context,
                    extensionRendererMode: Int,
                    mediaCodecSelector: MediaCodecSelector,
                    enableDecoderFallback: Boolean,
                    audioSink: AudioSink,
                    eventHandler: Handler,
                    eventListener: AudioRendererEventListener,
                    out: ArrayList<Renderer>
                ) {
                    // Prefer NextLib FfmpegAudioRenderer over Android MediaCodec AAC/audio decoders
                    // to avoid 44.1kHz vs 48kHz HE-AAC sample-rate mismatches on older STBs (e.g. mt8127)
                    // that cause periodic AudioSink discontinuities and video stalls.
                    super.buildAudioRenderers(
                        context,
                        EXTENSION_RENDERER_MODE_PREFER,
                        mediaCodecSelector,
                        enableDecoderFallback,
                        audioSink,
                        eventHandler,
                        eventListener,
                        out
                    )
                }

                override fun buildAudioSink(
                    context: android.content.Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean
                ): AudioSink {
                    val defaultSink = DefaultAudioSink.Builder(context)
                        .setAudioProcessors(arrayOf(mixer))
                        .setEnableFloatOutput(enableFloatOutput)
                        .apply {
                            @Suppress("DEPRECATION")
                            setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        }
                        .build()
                    return DiscontinuityIgnoringAudioSink(defaultSink)
                }
            }.apply {
                setEnableDecoderFallback(true)
                setAllowedVideoJoiningTimeMs(5000L)
                val extensionMode = when (accelerationSetting) {
                    "SW (Software)" -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                    else -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                }
                setExtensionRendererMode(extensionMode)
            }

            // Balanced with LiveConfiguration targetOffsetMs (5s) so live streams do not over-poll manifests.
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs                       */ 6_000,
                    /* maxBufferMs                       */ 25_000,
                    /* bufferForPlaybackMs               */ 1_000,
                    /* bufferForPlaybackAfterRebufferMs  */ 2_500
                )
                .setBackBuffer(0, false)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()

            val ts = DefaultTrackSelector(this)
            PlaybackSettings.applyTrackQuality(ts, this, isTunnelingEnabled, clearTrackOverrides = true)
            trackSelector = ts
            activeDecoderMode = accelerationSetting

            exoPlayer = ExoPlayer.Builder(this)
                .setRenderersFactory(renderersFactory)
                .setLoadControl(loadControl)
                .setTrackSelector(ts)
                .build()
                .apply {
                    playWhenReady = true
                    addListener(object : Player.Listener {
                        override fun onTracksChanged(tracks: Tracks) {
                            this@PlayerActivityExo.trackSelector?.let { selector ->
                                PlaybackSettings.applyTrackQuality(
                                    selector,
                                    this@PlayerActivityExo,
                                    isTunnelingEnabled,
                                    clearTrackOverrides = false,
                                )
                            }
                        }

                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            updatePlayerViewResizeMode(
                                videoSize.width,
                                videoSize.height,
                                videoSize.pixelWidthHeightRatio,
                            )
                        }

                        override fun onRenderedFirstFrame() {
                            hasRenderedFrameForCurrentMedia = true
                            autoRetryCount = 0
                            autoRetryJob?.cancel()
                            uiHandler.removeCallbacks(stallWatchdogRunnable)
                            loadingHelper?.hideNow()
                            volume = 1f
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) {
                            when (playbackState) {
                                Player.STATE_IDLE -> {
                                    uiHandler.removeCallbacks(stallWatchdogRunnable)
                                    loadingHelper?.hideNow()
                                    presenceManager.stopHeartbeat()
                                }
                                Player.STATE_READY -> {
                                    uiHandler.removeCallbacks(stallWatchdogRunnable)
                                    loadingHelper?.hideNow()
                                    volume = 1f
                                    autoRetryCount = 0
                                    autoRetryJob?.cancel()
                                    presenceManager.startHeartbeat()
                                }
                                Player.STATE_BUFFERING -> {
                                    if (playWhenReady) {
                                        loadingHelper?.scheduleShow()
                                        uiHandler.removeCallbacks(stallWatchdogRunnable)
                                        uiHandler.postDelayed(stallWatchdogRunnable, BUFFERING_STALL_TIMEOUT_MS)
                                    }
                                }
                                Player.STATE_ENDED -> {
                                    uiHandler.removeCallbacks(stallWatchdogRunnable)
                                    loadingHelper?.hideNow()
                                    presenceManager.stopHeartbeat()
                                }
                            }
                        }

                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            Log.e("PlayerActivityExo", "Player error (${error.errorCode}): ${error.message}", error)
                            loadingHelper?.hideNow()

                            if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                                seekToDefaultPosition()
                                prepare()
                                play()
                                return
                            }

                            val ch = ChannelRepository.getChannelById(channelId)
                            val channelName = ch?.name ?: "Unknown"

                            val isInitOrFormatError = error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED

                            val isRuntimeDecodeError = error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED

                            if (isInitOrFormatError || (isRuntimeDecodeError && !hasRenderedFrameForCurrentMedia)) {
                                val currentAccel = PlaybackSettings.getExoAcceleration(this@PlayerActivityExo)
                                if (!forceSwDecoderFallback && currentAccel.contains("HW")) {
                                    forceSwDecoderFallback = true
                                    runOnUiThread {
                                        Toast.makeText(
                                            this@PlayerActivityExo,
                                            "Dekode audio/video gagal. Beralih ke mode Software...",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                    releasePlayer()
                                    initializePlayer()
                                    return
                                }
                            }

                            if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DRM_UNSPECIFIED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR ||
                                error.message?.contains("DRM", ignoreCase = true) == true ||
                                error.cause?.message?.contains("DRM", ignoreCase = true) == true
                            ) {
                                val errorMsg = error.cause?.message ?: error.message ?: "Unknown DRM error"
                                val drmMsg = when {
                                    errorMsg.contains("401") -> "✗ DRM: Unauthorized (401)\nToken expired atau salah"
                                    errorMsg.contains("403") -> "✗ DRM: Forbidden (403)\nAkses ditolak"
                                    errorMsg.contains("404") -> "✗ DRM: License server not found (404)"
                                    errorMsg.contains("6004") -> "✗ DRM Error 6004\nLicense acquisition failed"
                                    errorMsg.contains("PROVISIONING") -> "✗ DRM: Device provisioning failed\nPerangkat tidak support"
                                    else -> "✗ DRM Source Error:\n${errorMsg.take(120)}"
                                }
                                runOnUiThread {
                                    Toast.makeText(this@PlayerActivityExo, drmMsg, Toast.LENGTH_LONG).show()
                                }
                                return
                            }

                            if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                                val hasHttp403 = generateSequence<Throwable>(error) { it.cause }
                                    .any { it is HttpDataSource.InvalidResponseCodeException && it.responseCode == 403 }
                                if (hasHttp403) {
                                    lifecycleScope.launch {
                                        val reallyExpired = try {
                                            AuthRepository.probeExpiredFromLoginIfNeeded(
                                                this@PlayerActivityExo,
                                                minIntervalMs = 0L,
                                            )
                                        } catch (_: Exception) {
                                            false
                                        }
                                        if (reallyExpired) {
                                            startActivity(
                                                Intent(this@PlayerActivityExo, ExpiredActivity::class.java)
                                                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                            finish()
                                        }
                                    }
                                }
                            }

                            val isTransientDecodeHiccup = isRuntimeDecodeError && hasRenderedFrameForCurrentMedia
                            val isRetryableError = isTransientDecodeHiccup || when (error.errorCode) {
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
                                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                                androidx.media3.common.PlaybackException.ERROR_CODE_TIMEOUT -> true
                                else -> false
                            }

                            if (isRetryableError && autoRetryCount < MAX_AUTO_RETRIES) {
                                autoRetryCount++
                                val retryAttempt = autoRetryCount
                                val delayMs = when (retryAttempt) {
                                    1 -> 1_500L
                                    2 -> 3_000L
                                    else -> 5_000L
                                }
                                val retryChannelId = channelId
                                autoRetryJob?.cancel()
                                autoRetryJob = lifecycleScope.launch {
                                    delay(delayMs)
                                    if (retryChannelId != channelId || isClosingPlayer || isFinishing) return@launch
                                    if (retryAttempt >= 2) {
                                        ChannelRepository.invalidateStreamInfoCache(retryChannelId)
                                        initializePlayer(bypassCache = true)
                                    } else {
                                        exoPlayer?.prepare()
                                        exoPlayer?.play()
                                    }
                                }
                                return
                            }

                            val errorMessage = when (error.errorCode) {
                                androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
                                    "Decoder gagal untuk '$channelName'."
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                                    "Channel '$channelName' tidak dapat terhubung."
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                                    "Channel '$channelName' tidak tersedia (HTTP error)."
                                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                                    "Format stream channel '$channelName' tidak valid."
                                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED ->
                                    "Decoding error pada '$channelName'."
                                else -> "Channel '$channelName' tidak dapat diputar. (Error: ${error.errorCode})"
                            }

                            runOnUiThread {
                                Toast.makeText(
                                    this@PlayerActivityExo,
                                    "$errorMessage\nTekan OK/Menu untuk pilih channel lain.",
                                    Toast.LENGTH_LONG
                                ).show()
                                overlayController?.show()
                            }
                        }
                    })
                }

            playerView?.player = exoPlayer

            try {
                presenceManager.sendOnlinePresence(resolved.name, resolved.url)
            } catch (_: Exception) {
            }
            exoPlayer?.setMediaSource(mediaSource)
            exoPlayer?.prepare()
        } catch (e: Exception) {
            Log.e("PlayerActivityExo", "Error initializing player", e)
            Toast.makeText(this, "Error initializing player: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun releasePlayer() {
        uiHandler.removeCallbacks(stallWatchdogRunnable)
        loadingHelper?.hideNow()
        channelLoadJob?.cancel()
        channelLoadJob = null
        autoRetryJob?.cancel()
        autoRetryJob = null
        hasRenderedFrameForCurrentMedia = false
        if (isReleasingPlayer) return
        val player = exoPlayer ?: return
        isReleasingPlayer = true

        try {
            try {
                playerView?.player = null
            } catch (_: Exception) {
            }
            player.stop()
            player.clearMediaItems()
            player.clearVideoSurface()
            player.release()
        } catch (e: Exception) {
            Log.e("PlayerActivityExo", "Error releasing player: ${e.message}", e)
        } finally {
            exoPlayer = null
            trackSelector = null
            channelMixerAudioProcessor = null
            activeDecoderMode = ""
            isReleasingPlayer = false
        }
    }

    private fun closePlayerAndFinish(reason: String) {
        if (isClosingPlayer) return
        if (isFinishing || isDestroyed) return
        isClosingPlayer = true

        presenceManager.sendOfflinePresence()

        try {
            stopIdleCloseWatcher()
            stopExpiryWatcher()
        } catch (_: Exception) {
        }

        releasePlayer()
        finish()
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

        switchChannel(activeChannels[newIndex])
    }

    private fun switchChannel(channel: Channel) {
        if (channel.id == channelId) return
        try {
            uiHandler.removeCallbacks(stallWatchdogRunnable)
            loadingHelper?.hideNow()
            autoRetryJob?.cancel()
            autoRetryCount = 0
            hasRenderedFrameForCurrentMedia = false
            channelId = channel.id
            currentChannelIndex =
                ChannelRepository.getChannelsOrderedForActiveLiveTab(this, channelId).indexOfFirst { it.id == channelId }
            overlayController?.setCurrentChannelId(channel.id)

            presenceManager.stopHeartbeat()
            forceSwDecoderFallback = false
            exoPlayer?.volume = 0f
            initializePlayer()
        } catch (e: Exception) {
            Log.e("PlayerActivityExo", "Unexpected error switching channel", e)
            Toast.makeText(this, "Error beralih ke '${channel.name}': ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createMediaItem(channel: Channel): MediaItem {
        return DrmPlaybackHelper.createMediaItem(channel)
    }

    private fun resolveChannelIdFromIntent(intent: Intent?): Int {
        val id = intent?.getIntExtra("CHANNEL_ID", -1) ?: -1
        if (id > 0) return id
        val dataString = intent?.dataString ?: return -1
        return try {
            val parsed = Intent.parseUri(dataString, Intent.URI_INTENT_SCHEME)
            parsed.getIntExtra("CHANNEL_ID", -1).takeIf { it > 0 } ?: -1
        } catch (_: Exception) {
            -1
        }
    }
}
