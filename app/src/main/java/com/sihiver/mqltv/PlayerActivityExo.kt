package com.sihiver.mqltv

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.service.PresenceManager
import com.sihiver.mqltv.playback.VideoDisplayHelper
import com.sihiver.mqltv.tv.TvHomeRecommendations
import com.sihiver.mqltv.playback.DrmPlaybackHelper
import com.sihiver.mqltv.playback.DiscontinuityIgnoringAudioSink
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

@OptIn(UnstableApi::class)
class PlayerActivityExo : ComponentActivity() {

    private companion object {
        private const val NUMERIC_INPUT_COMMIT_MS = 1_200L
        private const val MAX_AUTO_RETRIES = 3
    }
    
    private var exoPlayer: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var channelId: Int = -1
    private var overlayController: PlayerChannelOverlayController? = null
    private var currentChannelIndex = 0
    private val uiHandler = Handler(Looper.getMainLooper())

    private val numericChannelInput = StringBuilder()
    private var numericCommitRunnable: Runnable? = null

    private lateinit var channelListLauncher: ActivityResultLauncher<Intent>

    private var expiryWatcherJob: Job? = null
    private var forceSwDecoderFallback = false
    private var activeDecoderMode: String = ""

    private var isClosingPlayer: Boolean = false
    private var isReleasingPlayer: Boolean = false
    private var channelLoadJob: Job? = null
    private var autoRetryJob: Job? = null
    private var autoRetryCount: Int = 0

    private var idleCloseTimeoutMs: Long = 0L
    private var lastUserInteractionAtMs: Long = 0L
    private var idleCloseRunnable: Runnable? = null
    private var idleDialog: android.app.AlertDialog? = null
    private var idleCountdownRunnable: Runnable? = null

    private lateinit var presenceManager: PresenceManager

    private fun startExpiryWatcher() {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = lifecycleScope.launch {
            // Initial delay: beri waktu sync background selesai sebelum cek expiry pertama kali.
            // onCreate sudah melakukan isExpiredNow() check sinkron, watcher ini hanya periodik.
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

                if (AuthRepository.isExpiredNow(this@PlayerActivityExo)) {
                    startActivity(
                        Intent(this@PlayerActivityExo, ExpiredActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                if (AuthRepository.probeExpiredFromPlaylistUrl(this@PlayerActivityExo)) {
                    startActivity(
                        Intent(this@PlayerActivityExo, ExpiredActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                if (AuthRepository.probeExpiredFromLoginIfNeeded(this@PlayerActivityExo)) {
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

        // Backward compat
        val hours = prefs.getInt("idle_close_hours", -1)
        if (hours >= 0) {
            if (hours <= 0) return 0L
            return hours.toLong() * 60L * 60L * 1000L
        }

        // Default to 1 hour (60 minutes) if not set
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
                    Log.d(
                        "PlayerActivityExo",
                        "Idle timeout reached (${timeout}ms), showing confirmation dialog"
                    )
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
        // Stop watcher first so we don't trigger multiple dialogs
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

    private fun digitFromKeyCode(keyCode: Int): Int? {
        return when (keyCode) {
            KeyEvent.KEYCODE_0 -> 0
            KeyEvent.KEYCODE_1 -> 1
            KeyEvent.KEYCODE_2 -> 2
            KeyEvent.KEYCODE_3 -> 3
            KeyEvent.KEYCODE_4 -> 4
            KeyEvent.KEYCODE_5 -> 5
            KeyEvent.KEYCODE_6 -> 6
            KeyEvent.KEYCODE_7 -> 7
            KeyEvent.KEYCODE_8 -> 8
            KeyEvent.KEYCODE_9 -> 9
            KeyEvent.KEYCODE_NUMPAD_0 -> 0
            KeyEvent.KEYCODE_NUMPAD_1 -> 1
            KeyEvent.KEYCODE_NUMPAD_2 -> 2
            KeyEvent.KEYCODE_NUMPAD_3 -> 3
            KeyEvent.KEYCODE_NUMPAD_4 -> 4
            KeyEvent.KEYCODE_NUMPAD_5 -> 5
            KeyEvent.KEYCODE_NUMPAD_6 -> 6
            KeyEvent.KEYCODE_NUMPAD_7 -> 7
            KeyEvent.KEYCODE_NUMPAD_8 -> 8
            KeyEvent.KEYCODE_NUMPAD_9 -> 9
            else -> null
        }
    }

    private fun onNumericDigitPressed(digit: Int) {
        Log.d("PlayerExo", "onNumericDigitPressed: $digit, current input: $numericChannelInput")
        if (numericChannelInput.length >= 4) numericChannelInput.setLength(0)
        if (numericChannelInput.isEmpty() && digit == 0) return

        numericChannelInput.append(digit)
        val typed = numericChannelInput.toString().toIntOrNull() ?: return

        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = Runnable {
            commitNumericChannelSelection()
        }
        uiHandler.postDelayed(numericCommitRunnable!!, NUMERIC_INPUT_COMMIT_MS)
    }

    private fun commitNumericChannelSelection() {
        Log.d("PlayerExo", "commitNumericChannelSelection: input=$numericChannelInput")
        val typed = numericChannelInput.toString().toIntOrNull()
        numericChannelInput.setLength(0)
        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = null

        if (typed == null || typed <= 0) return

        ChannelRepository.loadChannels(this)
        val allRaw = ChannelRepository.getAllChannels()
        val channels = ChannelRepository.sortLiveChannelsLocalSportsFirst(allRaw)
        Log.d("PlayerExo", "commitNumericChannelSelection: typed=$typed, total channels=${channels.size}")
        val index = typed - 1
        if (index !in channels.indices) {
            android.widget.Toast.makeText(this, "Channel $typed tidak ada", android.widget.Toast.LENGTH_SHORT).show()
            return
        }

        val target = channels[index]
        if (target.id == channelId) return
        switchChannel(target)
    }

    override fun onDestroy() {
        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = null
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

        Log.d("PlayerActivityExo", "onCreate - using ExoPlayer with FFmpeg extension")
        
        // Load video settings
        val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
        val accelerationSetting = prefs.getString("acceleration", "HW (Hardware)") ?: "HW (Hardware)"
        
        // Apply hardware acceleration based on settings
        when (accelerationSetting) {
            "HW (Hardware)" -> {
                window.setFlags(
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                )
            }
            "HW+ (Hardware+)" -> {
                window.setFlags(
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                )
            }
            "SW (Software)" -> {
                // Software rendering - no hardware acceleration
            }
        }
        
        requestedOrientation = resolvePlayerRequestedOrientation(this)
        
        // Keep screen on during playback
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        
        // Set thread priority for smooth playback
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)

        // Disable window animations for faster transitions
        window.setWindowAnimations(0)

        // Initialize presence manager for tracking user online/offline status
        presenceManager = PresenceManager(this)

        // Handle back button
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (overlayController?.isVisible() == true) {
                    overlayController?.hide()
                    return
                }
                Log.d("PlayerActivityExo", "Back pressed")
                closePlayerAndFinish("back")
            }
        })

        // Safety gate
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

        // Get channel ID from intent (termasuk deep link dari beranda Android TV)
        channelId = resolveChannelIdFromIntent(intent)
        Log.d("PlayerActivityExo", "Received channel ID: $channelId")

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
            // Overlay ditutup — pastikan beranda TV ikut sync (tanpa harus keluar app)
        }

        // Create root frame layout
        val rootLayout = FrameLayout(this).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Create PlayerView with optimized settings
        playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )

            resizeMode = VideoDisplayHelper.exoResizeMode(
                prefs.getString("aspect_ratio", "Fit") ?: "Fit",
            )

            // Don't show buffering indicator for smoother UX
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            setKeepContentOnPlayerReset(true)

            // Use SurfaceView for better hardware decoding on TV
            setUseController(false)
            
            // Keep default layer type - let Android handle it
            // Don't override layer type for SurfaceView

            // Optimize view for TV/low-end devices
            keepScreenOn = true

            // Hide default controller, we'll use custom overlay
            useController = false

            // Disable shutter animation for faster rendering
            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)

            // Handle click to show channel list
            setOnClickListener {
                overlayController?.show()
            }
        }

        rootLayout.addView(playerView)

        overlayController = PlayerChannelOverlayController(this, rootLayout) { channel ->
            switchChannel(channel)
        }

        setContentView(rootLayout)

        // Hide system UI for immersive experience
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
                // On mobile, keep navigation bar visible so BACK works.
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        } catch (e: Exception) {
            Log.w("PlayerActivityExo", "Failed to hide system UI: ${e.message}")
        }
    }

    private fun openChannelList() {
        if (!::channelListLauncher.isInitialized) return
        channelListLauncher.launch(ChannelListActivity.createIntent(this, channelId))
    }

    override fun onUserLeaveHint() {
        TvHomeRecommendations.syncForLauncherRefreshBlocking(applicationContext)
        super.onUserLeaveHint()
    }

    override fun onResume() {
        super.onResume()
        requestedOrientation = resolvePlayerRequestedOrientation(this)
        startExpiryWatcher()
        startIdleCloseWatcher()
    }

    override fun onPause() {
        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = null
        numericChannelInput.setLength(0)
        stopIdleCloseWatcher()
        stopExpiryWatcher()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newId = resolveChannelIdFromIntent(intent)
        if (newId > 0 && newId != channelId) {
            Log.d("PlayerActivityExo", "onNewIntent received new channel ID: $newId")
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
        releasePlayer()
    }

    private fun handlePlayerKeyEvent(event: KeyEvent): Boolean {
        if (overlayController?.isVisible() == true) {
            if (overlayController?.dispatchKeyEvent(event) == true) {
                return true
            }
            return false
        }

        if (overlayController?.dispatchKeyEvent(event) == true) {
            return true
        }

        val keyCode = event.keyCode

        if (event.action == KeyEvent.ACTION_DOWN) {
            val digit = digitFromKeyCode(keyCode)
            if (digit != null) {
                onNumericDigitPressed(digit)
                return true
            }
        }

        // Consume both DOWN and UP for OK/ENTER/MENU so we don't double-trigger.
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    // If user is typing a number, confirm it instead of opening list.
                    if (numericChannelInput.isNotEmpty()) {
                        commitNumericChannelSelection()
                    } else {
                        overlayController?.show()
                    }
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
        val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
        val aspectSetting = prefs.getString("aspect_ratio", "Fit") ?: "Fit"
        view.resizeMode = VideoDisplayHelper.exoResizeMode(
            aspectSetting,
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

            if (targetChannelId != channelId) {
                return@launch
            }

            if (resolved == null) {
                Log.e("PlayerActivityExo", "Channel stream info fetch failed or null for ID: $targetChannelId")
                android.widget.Toast.makeText(this@PlayerActivityExo, "Gagal memuat channel", android.widget.Toast.LENGTH_SHORT).show()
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
            val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
            val accelerationSetting = if (forceSwDecoderFallback) {
                "SW (Software)"
            } else {
                prefs.getString("acceleration", "HW (Hardware)") ?: "HW (Hardware)"
            }

            val resolved = DrmPlaybackHelper.resolveChannelForPlayback(channel)

            // Update current channel index to ensure UI overlay shows correct channel number
            currentChannelIndex = ChannelRepository.getChannelsOrderedForActiveLiveTab(this, resolved.id)
                .indexOfFirst { it.id == resolved.id }
                .coerceAtLeast(0)
            overlayController?.setCurrentChannelId(resolved.id)

            // Semua jalur putar (grid, overlay daftar channel, nomor, CH±) lewat sini
            ChannelRepository.addToRecentlyWatched(this, resolved.id)

            Log.d(
                "PlayerActivityExo",
                "Playing channel: ${resolved.name}, URL: ${resolved.url}, DRM: ${resolved.drmLicenseUrl.take(80).ifBlank { "(kosong)" }}",
            )

            // Build per-channel MediaSource (membawa HttpDataSource.Factory + header + DrmSessionManager sendiri)
            val mediaSource = DrmPlaybackHelper.buildMediaSource(this, resolved)

            // Fast in-place channel switch: jika ExoPlayer sudah aktif dan mode dekoder tidak berubah,
            // cukup ganti MediaSource tanpa menghancurkan instance ExoPlayer & SurfaceView.
            // Ini menjaga frame terakhir tetap tampil (freeze-frame zapping tanpa kedipan hitam).
            val existingPlayer = exoPlayer
            if (existingPlayer != null && activeDecoderMode == accelerationSetting) {
                try {
                    presenceManager.updateChannel(resolved.name, resolved.url)
                } catch (_: Exception) {
                }
                existingPlayer.volume = 0f
                existingPlayer.setMediaSource(mediaSource)
                existingPlayer.prepare()
                existingPlayer.playWhenReady = true
                Log.d("PlayerActivityExo", "Channel switched in-place (MediaSource swapped, surface preserved)")
                return
            }

            // Jika mode dekoder berubah (mis. fallback HW -> SW), lepaskan player lama terlebih dahulu
            if (existingPlayer != null) {
                releasePlayer()
            }

            val effectiveDrm = DrmPlaybackHelper
                .sanitizeForPlayback(resolved.drmLicenseUrl)
            val httpFactory = DrmPlaybackHelper
                .createHttpDataSourceFactory(effectiveDrm)
            val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, httpFactory)

            // Use NextRenderersFactory for MPEG-L2 audio support
            // EXTENSION_RENDERER_MODE_PREFER = FFmpeg preferred for audio, but MediaCodec for video
            val renderersFactory = object : NextRenderersFactory(this@PlayerActivityExo) {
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
                setEnableDecoderFallback(true)
                setAllowedVideoJoiningTimeMs(5000L)

                // Map setting "acceleration" ke prioritas decoder.
                // - HW/HW+: MediaCodec diprioritaskan, FFmpeg hanya fallback.
                // - SW: FFmpeg diprioritaskan (best-effort software decode).
                val extensionMode = when (accelerationSetting) {
                    "SW (Software)" -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                    "HW (Hardware)", "HW+ (Hardware+)", "HW+ (Tunneling)" -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                    else -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                }
                setExtensionRendererMode(extensionMode)

                Log.d(
                    "PlayerActivityExo",
                    "Video acceleration=$accelerationSetting, extensionRendererMode=$extensionMode"
                )
            }

            val drmSessionManager = DrmPlaybackHelper
                .createDrmSessionManager(effectiveDrm)

            val mediaSourceFactory = DefaultMediaSourceFactory(this)
                .setDataSourceFactory(dataSourceFactory)
                .apply {
                    if (drmSessionManager != null) {
                        setDrmSessionManagerProvider { drmSessionManager }
                    }
                }

            // Buffer yang dioptimasi untuk live IPTV.
            // Default ExoPlayer (minBuffer=50s, maxBuffer=50s) terlalu besar untuk live stream —
            // player selalu buffering menunggu 50s content yang tidak pernah tersedia di live stream.
            val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs            */ 15_000,  // mulai main setelah 15s terkumpul
                    /* maxBufferMs            */ 30_000,  // simpan maks 30s di memori
                    /* bufferForPlaybackMs    */ 1_000,   // mulai playback setelah 1s buffer
                    /* bufferForPlaybackAfterRebufferMs */ 2_500  // resume cepat setelah re-buffer
                )
                .setPrioritizeTimeOverSizeThresholds(true) // live: utamakan durasi, bukan ukuran
                .build()

            // TrackSelector dengan tunneling hanya jika mode "HW+ (Tunneling)" secara spesifik dipilih
            val isTunnelingEnabled = accelerationSetting == "HW+ (Tunneling)"
            val trackSelector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this).apply {
                setParameters(
                    buildUponParameters()
                        .setTunnelingEnabled(isTunnelingEnabled)
                        .build()
                )
            }

            activeDecoderMode = accelerationSetting

            // Create ExoPlayer
            exoPlayer = ExoPlayer.Builder(this)
                .setRenderersFactory(renderersFactory)
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(loadControl)
                .setTrackSelector(trackSelector)
                .build()
                .apply {
                    playWhenReady = true
                    
                    addListener(object : Player.Listener {
                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            updatePlayerViewResizeMode(
                                videoSize.width,
                                videoSize.height,
                                videoSize.pixelWidthHeightRatio,
                            )
                        }

                        override fun onRenderedFirstFrame() {
                            volume = 1f
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) {
                            when (playbackState) {
                                Player.STATE_IDLE -> {
                                    Log.d("PlayerActivityExo", "Player idle")
                                    presenceManager.stopHeartbeat()
                                }
                                Player.STATE_READY -> {
                                    Log.d("PlayerActivityExo", "Player ready")
                                    volume = 1f
                                    autoRetryCount = 0
                                    autoRetryJob?.cancel()
                                    // Start heartbeat when playback is ready
                                    presenceManager.startHeartbeat()
                                }
                                Player.STATE_BUFFERING -> {
                                    Log.d("PlayerActivityExo", "Buffering...")
                                }
                                Player.STATE_ENDED -> {
                                    Log.d("PlayerActivityExo", "Playback ended")
                                    // Stop heartbeat when playback ends
                                    presenceManager.stopHeartbeat()
                                }
                            }
                        }
                        
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            Log.e("PlayerActivityExo", "Player error: ${error.message}", error)
                            Log.e("PlayerActivityExo", "Error code: ${error.errorCode}")
                            Log.e("PlayerActivityExo", "Error cause: ${error.cause?.message}")

                            // Live stream tertinggal dari sliding window HLS/DASH — lompat kembali ke live edge
                            if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                                Log.w("PlayerActivityExo", "Behind live window — seeking to default live position")
                                seekToDefaultPosition()
                                prepare()
                                play()
                                return
                            }
                            
                            val ch = ChannelRepository.getChannelById(channelId)
                            val channelName = ch?.name ?: "Unknown"
                            
                            var currentError: Throwable? = error
                            while (currentError != null) {
                                Log.e("PlayerActivityExo", "  -> ${currentError.javaClass.simpleName}: ${currentError.message}")
                                currentError = currentError.cause
                            }

                            // Fallback otomatis dari HW ke SW jika terjadi error dekoder / audio sink
                            if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED) {
                                
                                val currentPrefs = getSharedPreferences("video_settings", MODE_PRIVATE)
                                val currentAccel = currentPrefs.getString("acceleration", "HW (Hardware)") ?: "HW (Hardware)"
                                if (!forceSwDecoderFallback && currentAccel.contains("HW")) {
                                    Log.w("PlayerActivityExo", "Codec/AudioTrack error detected ($currentAccel), switching to SW Software decoder fallback (transient).")
                                    forceSwDecoderFallback = true
                                    runOnUiThread {
                                        android.widget.Toast.makeText(
                                            this@PlayerActivityExo,
                                            "Dekode audio/video gagal. Beralih ke mode Software...",
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }
                                    releasePlayer()
                                    initializePlayer()
                                    return
                                }
                            }
                            
                            // Check for DRM errors
                            if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DRM_UNSPECIFIED ||
                                error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR ||
                                error.message?.contains("DRM", ignoreCase = true) == true ||
                                error.cause?.message?.contains("DRM", ignoreCase = true) == true) {
                                
                                val errorMsg = error.cause?.message ?: error.message ?: "Unknown DRM error"
                                val drmMsg = when {
                                    errorMsg.contains("401") -> "✗ DRM: Unauthorized (401)\nToken expired atau salah"
                                    errorMsg.contains("403") -> "✗ DRM: Forbidden (403)\nAkses ditolak"
                                    errorMsg.contains("404") -> "✗ DRM: License server not found (404)"
                                    errorMsg.contains("6004") -> "✗ DRM Error 6004\nLicense acquisition failed"
                                    errorMsg.contains("PROVISIONING") -> "✗ DRM: Device provisioning failed\nPerangkat tidak support"
                                    else -> "✗ DRM Source Error:\n${errorMsg.take(120)}"
                                }
                                
                                Log.e("PlayerActivityExo", "DRM error details: $errorMsg")
                                
                                runOnUiThread {
                                    android.widget.Toast.makeText(
                                        this@PlayerActivityExo,
                                        drmMsg,
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                                return
                            }

                            // If server denies stream with HTTP 403, check if account subscription is actually expired.
                            if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                                val hasHttp403 = generateSequence<Throwable>(error) { it.cause }
                                    .any { it is HttpDataSource.InvalidResponseCodeException && it.responseCode == 403 }

                                if (hasHttp403) {
                                    lifecycleScope.launch {
                                        val reallyExpired = try {
                                            AuthRepository.probeExpiredFromLoginIfNeeded(
                                                this@PlayerActivityExo, minIntervalMs = 0L
                                            )
                                        } catch (_: Exception) { false }
                                        if (reallyExpired) {
                                            startActivity(
                                                Intent(this@PlayerActivityExo, ExpiredActivity::class.java)
                                                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                            finish()
                                        } else {
                                            Log.w("PlayerActivityExo", "HTTP 403 from stream but API says NOT expired. Will retry with fresh stream token.")
                                        }
                                    }
                                }
                            }

                            // Auto-retry untuk gangguan jaringan/CDN/manifest sementara sebelum menyerah
                            val isRetryableError = when (error.errorCode) {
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
                                val delayMs = 1_500L * retryAttempt
                                val retryChannelId = channelId
                                Log.w("PlayerActivityExo", "Transient playback error (${error.errorCode}) on '$channelName' — auto-retry $retryAttempt/$MAX_AUTO_RETRIES in ${delayMs}ms")
                                autoRetryJob?.cancel()
                                autoRetryJob = lifecycleScope.launch {
                                    delay(delayMs)
                                    if (retryChannelId != channelId || isClosingPlayer || isFinishing) return@launch
                                    if (retryAttempt >= 2) {
                                        // Refresh stream URL/token dari backend jika percobaan pertama gagal
                                        ChannelRepository.invalidateStreamInfoCache(retryChannelId)
                                        initializePlayer(bypassCache = true)
                                    } else {
                                        exoPlayer?.prepare()
                                        exoPlayer?.play()
                                    }
                                }
                                return
                            }
                            
                            // Handle decoder errors specifically
                            if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) {
                                Log.e("PlayerActivityExo", "Decoder init failed for channel: $channelName")
                                
                                runOnUiThread {
                                    android.widget.Toast.makeText(
                                        this@PlayerActivityExo,
                                        "Decoder gagal untuk '$channelName'.\nCoba channel lain atau tunggu sebentar.",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                    
                                    try {
                                        exoPlayer?.stop()
                                        exoPlayer?.clearMediaItems()
                                        
                                        Handler(Looper.getMainLooper()).postDelayed({
                                            overlayController?.show()
                                        }, 500)
                                    } catch (e: Exception) {
                                        Log.e("PlayerActivityExo", "Error clearing player state", e)
                                        overlayController?.show()
                                    }
                                }
                                return
                            }
                            
                            val errorMessage = when (error.errorCode) {
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> 
                                    "Channel '$channelName' tidak dapat terhubung. Mungkin sedang down."
                                androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                                    "Channel '$channelName' tidak tersedia (HTTP error)."
                                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                                    "Format stream channel '$channelName' tidak valid."
                                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED ->
                                    "Decoding error pada '$channelName'. Coba channel lain."
                                else -> "Channel '$channelName' tidak dapat diputar. (Error: ${error.errorCode})"
                            }
                            
                            runOnUiThread {
                                android.widget.Toast.makeText(
                                    this@PlayerActivityExo,
                                    "$errorMessage\nTekan OK/Menu untuk pilih channel lain.",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()

                                // Open channel list overlay automatically so user can select another channel
                                overlayController?.show()
                            }
                        }
                    })
                }
            
            // Set player to view
            playerView?.player = exoPlayer
            
            // Send online presence when starting playback from intent or initial load
            try {
                presenceManager.sendOnlinePresence(resolved.name, resolved.url)
            } catch (_: Exception) {
                // ignore presence failures
            }
            exoPlayer?.setMediaSource(mediaSource)
            exoPlayer?.prepare()
            
            Log.d("PlayerActivityExo", "ExoPlayer initialized with FFmpeg support")
            
        } catch (e: Exception) {
            Log.e("PlayerActivityExo", "Error initializing player", e)
            android.widget.Toast.makeText(
                this,
                "Error initializing player: ${e.message}",
                android.widget.Toast.LENGTH_LONG
            ).show()
            finish()
        }
    }
    
    private fun releasePlayer() {
        channelLoadJob?.cancel()
        channelLoadJob = null
        autoRetryJob?.cancel()
        autoRetryJob = null
        if (isReleasingPlayer) return
        val player = exoPlayer ?: return
        isReleasingPlayer = true

        Log.d("PlayerActivityExo", "Releasing ExoPlayer")
        try {
            try {
                // Detach view first so Surface teardown happens cleanly.
                playerView?.player = null
            } catch (_: Exception) {
                // Ignore view detach issues
            }

            // Stop playback first
            player.stop()
            // Clear all media items
            player.clearMediaItems()
            // Clear video surface (best-effort)
            player.clearVideoSurface()
            // Release player resources
            player.release()
        } catch (e: Exception) {
            Log.e("PlayerActivityExo", "Error releasing player: ${e.message}", e)
        } finally {
            exoPlayer = null
            activeDecoderMode = ""
            isReleasingPlayer = false
        }
    }

    private fun closePlayerAndFinish(reason: String) {
        if (isClosingPlayer) return
        if (isFinishing || isDestroyed) return
        isClosingPlayer = true

        Log.d("PlayerActivityExo", "Closing player & finishing (reason=$reason)")
        
        // Send offline presence
        presenceManager.sendOfflinePresence()
        
        try {
            stopIdleCloseWatcher()
            stopExpiryWatcher()
        } catch (_: Exception) {
            // Ignore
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
        if (channel.id == channelId) {
            Log.d("PlayerActivityExo", "Already on ${channel.name}, skip switch")
            return
        }
        try {
            autoRetryJob?.cancel()
            autoRetryCount = 0
            channelId = channel.id
            currentChannelIndex =
                ChannelRepository.getChannelsOrderedForActiveLiveTab(this, channelId).indexOfFirst { it.id == channelId }
            overlayController?.setCurrentChannelId(channel.id)
            
            Log.d("PlayerActivityExo", "Switching to channel: ${channel.name}, URL: ${channel.url}")
            
            presenceManager.stopHeartbeat()

            // Reset transient SW fallback when switching channel
            forceSwDecoderFallback = false
            // Mute audio immediately while resolving/loading next channel; keep video frame on screen
            exoPlayer?.volume = 0f
            initializePlayer()
            
            Log.d("PlayerActivityExo", "Channel switch initiated for ${channel.name}")
            
        } catch (e: IllegalStateException) {
            Log.e("PlayerActivityExo", "Player state error when switching channel", e)
            android.widget.Toast.makeText(
                this,
                "Gagal beralih ke '${channel.name}'. Player dalam kondisi tidak valid.",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        } catch (e: IllegalArgumentException) {
            Log.e("PlayerActivityExo", "Invalid URL format", e)
            android.widget.Toast.makeText(
                this,
                "URL channel '${channel.name}' tidak valid.",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            Log.e("PlayerActivityExo", "Unexpected error switching channel", e)
            android.widget.Toast.makeText(
                this,
                "Error beralih ke '${channel.name}': ${e.message}",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun createMediaItem(channel: Channel): MediaItem {
        return DrmPlaybackHelper.createMediaItem(channel)
    }

    /** CHANNEL_ID dari extra atau intent URI (kartu program di beranda TV). */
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
