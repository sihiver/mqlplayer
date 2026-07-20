package com.sihiver.mqltv

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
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
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.playback.DrmPlaybackHelper
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.service.PresenceManager
import com.sihiver.mqltv.tv.TvHomeRecommendations
import com.sihiver.mqltv.playback.VideoDisplayHelper
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.time.Duration.Companion.milliseconds

class PlayerActivityVLC : ComponentActivity() {

    private companion object {
        private const val NUMERIC_INPUT_COMMIT_MS = 1_200L
    }

    private var libVLC: LibVLC? = null
    private var vlcPlayer: MediaPlayer? = null
    private lateinit var videoLayout: VLCVideoLayout
    private var channelId: Int = -1

    private val currentChannelName = mutableStateOf("")
    private val numericInputDisplay = mutableStateOf("")
    private val isBuffering = mutableStateOf(true)
    private val bufferingPercent = mutableStateOf(0f)
    private val isVideoReady = mutableStateOf(false)
    private var savedAudioTrack: Int = -1
    private var pendingPlay = false
    private var isChangingChannel = false

    private val uiHandler = Handler(Looper.getMainLooper())

    private var lastNumericDigitAtMs = 0L

    private val numericChannelInput = StringBuilder()
    private var numericCommitRunnable: Runnable? = null

    private lateinit var channelListLauncher: ActivityResultLauncher<Intent>

    private var expiryWatcherJob: Job? = null

    @Volatile
    private var isReleasingPlayer: Boolean = false

    private var idleCloseTimeoutMs: Long = 0L
    private var lastUserInteractionAtMs: Long = 0L
    private var idleCloseRunnable: Runnable? = null
    private var idleDialog: android.app.AlertDialog? = null
    private var idleCountdownRunnable: Runnable? = null

    private lateinit var presenceManager: PresenceManager

    // Flag untuk HW→SW fallback: true = sudah pakai SW karena HW gagal di perangkat ini
    private var forceSoftwareDecoder: Boolean = false
    private var hwFallbackJob: Job? = null

    private fun startExpiryWatcher() {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = lifecycleScope.launch {
            // Initial delay: beri waktu sync background selesai sebelum cek expiry pertama kali.
            // onCreate sudah melakukan isExpiredNow() check sinkron, watcher ini hanya periodik.
            delay(60_000.milliseconds)
            while (true) {
                if (!AuthRepository.isLoggedIn(this@PlayerActivityVLC)) {
                    startActivity(
                        Intent(this@PlayerActivityVLC, LoginActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                if (AuthRepository.isExpiredNow(this@PlayerActivityVLC)) {
                    startActivity(
                        Intent(this@PlayerActivityVLC, ExpiredActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                if (AuthRepository.probeExpiredFromPlaylistUrl(this@PlayerActivityVLC)) {
                    startActivity(
                        Intent(this@PlayerActivityVLC, ExpiredActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                if (AuthRepository.probeExpiredFromLoginIfNeeded(this@PlayerActivityVLC)) {
                    startActivity(
                        Intent(this@PlayerActivityVLC, ExpiredActivity::class.java)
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
                        "PlayerActivityVLC",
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

    private fun closePlayerAndFinish(reason: String) {
        // Important for VLC: release/detach BEFORE the Surface is torn down, otherwise libVLC can crash.
        Log.d("PlayerActivityVLC", "Closing player (reason=$reason)")
        
        // Send offline presence
        presenceManager.sendOfflinePresence()
        
        try {
            stopIdleCloseWatcher()
        } catch (_: Exception) {
        }
        try {
            releasePlayer()
        } catch (e: Exception) {
            Log.w("PlayerActivityVLC", "releasePlayer failed during close", e)
        }
        finish()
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
        if (numericChannelInput.length >= 4) numericChannelInput.setLength(0)
        if (numericChannelInput.isEmpty() && digit == 0) return

        numericChannelInput.append(digit)
        val typed = numericChannelInput.toString().toIntOrNull() ?: return

        lastNumericDigitAtMs = SystemClock.elapsedRealtime()

        // Show typed number
        numericInputDisplay.value = typed.toString()

        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = Runnable {
            commitNumericChannelSelection()
        }
        uiHandler.postDelayed(numericCommitRunnable!!, NUMERIC_INPUT_COMMIT_MS)
    }

    private fun commitNumericChannelSelection() {
        val typed = numericChannelInput.toString().toIntOrNull()
        numericChannelInput.setLength(0)
        numericInputDisplay.value = ""
        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = null

        if (typed == null || typed <= 0) return

        ChannelRepository.loadChannels(this)
        val channels = ChannelRepository.getChannelsOrderedForActiveLiveTab(this, channelId)
        val index = typed - 1
        if (index !in channels.indices) {
            android.widget.Toast.makeText(this, "Channel $typed tidak ada", android.widget.Toast.LENGTH_SHORT).show()
            return
        }

        val target = channels[index]
        if (target.id == channelId) return
        playChannelDirect(target)
    }

    override fun onDestroy() {
        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = null
        if (::presenceManager.isInitialized) {
            presenceManager.dispose()
        }
        super.onDestroy()
    }

    private data class VideoSettings(
        val orientation: String,
        val acceleration: String,
        val aspectRatio: String
    )

    private fun readVideoSettings(): VideoSettings {
        val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
        return VideoSettings(
            orientation = prefs.getString("orientation", "Sensor Landscape") ?: "Sensor Landscape",
            acceleration = prefs.getString("acceleration", "HW (Hardware)") ?: "HW (Hardware)",
            aspectRatio = prefs.getString("aspect_ratio", "Fit") ?: "Fit"
        )
    }

    override fun onUserLeaveHint() {
        TvHomeRecommendations.syncForLauncherRefreshBlocking(applicationContext)
        super.onUserLeaveHint()
    }

    override fun onResume() {
        super.onResume()
        applyPlaybackOrientation()
        startExpiryWatcher()
        startIdleCloseWatcher()
    }

    override fun onPause() {
        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = null
        numericChannelInput.setLength(0)
        numericInputDisplay.value = ""
        stopIdleCloseWatcher()
        stopExpiryWatcher()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newId = intent.getIntExtra("CHANNEL_ID", -1)
        if (newId > 0 && newId != channelId) {
            Log.d("PlayerActivityVLC", "onNewIntent received new channel ID: $newId")
            ChannelRepository.loadChannels(this)
            val channel = ChannelRepository.getChannelById(newId)
            if (channel != null) {
                playChannel(channel)
            } else {
                channelId = newId
                releasePlayer()
                initializePlayer()
            }
        }
    }

    private fun applyPlaybackOrientation() {
        requestedOrientation = resolvePlayerRequestedOrientation(this)
    }

    private fun hwFlagsForAcceleration(setting: String): Pair<Boolean, Boolean> {
        return when (setting) {
            "SW (Software)" -> false to false
            "HW+ (Hardware+)" -> true to true
            else -> true to false
        }
    }

    private fun avcodecHwOptionForAcceleration(setting: String): String {
        return when (setting) {
            "SW (Software)" -> "--avcodec-hw=none"
            "HW (Hardware)" -> "--avcodec-hw=mediacodec"
            "HW+ (Hardware+)" -> "--avcodec-hw=any"
            else -> "--avcodec-hw=any"
        }
    }

    private fun applyHwDecoderToMedia(media: Media, accelerationSetting: String) {
        val (enabled, force) = hwFlagsForAcceleration(accelerationSetting)
        try {
            media.setHWDecoderEnabled(enabled, force)
        } catch (e: Exception) {
            Log.w("PlayerActivityVLC", "setHWDecoderEnabled failed", e)
        }
    }

    private fun setPlayerAspectRatio(player: MediaPlayer?, ratio: String?) {
        try {
            player?.javaClass?.getMethod("setAspectRatio", String::class.java)?.invoke(player, ratio)
        } catch (_: Exception) {
        }
    }

    private fun setPlayerCropGeometry(player: MediaPlayer?, crop: String?) {
        try {
            player?.javaClass?.getMethod("setCropGeometry", String::class.java)?.invoke(player, crop)
        } catch (_: Exception) {
        }
    }

    private fun setPlayerScale(player: MediaPlayer?, scale: Float) {
        try {
            player?.javaClass?.getMethod("setScale", java.lang.Float.TYPE)?.invoke(player, scale)
        } catch (_: Exception) {
        }
    }

    private fun applyAspectRatioSetting(
        player: MediaPlayer?,
        aspectRatioSetting: String,
        videoWidth: Int = 0,
        videoHeight: Int = 0,
    ) {
        val effective = VideoDisplayHelper.effectiveAspectRatioSetting(
            aspectRatioSetting,
            videoWidth,
            videoHeight,
        )
        // Use reflection to stay compatible across libvlc versions
        when (effective) {
            "Fill" -> {
                // Typical TV is 16:9; cropping to 16:9 fills screen.
                setPlayerAspectRatio(player, null)
                setPlayerCropGeometry(player, "16:9")
                setPlayerScale(player, 0f)
            }
            "Zoom" -> {
                setPlayerAspectRatio(player, null)
                setPlayerCropGeometry(player, null)
                setPlayerScale(player, 1.25f)
            }
            "16:9" -> {
                setPlayerCropGeometry(player, null)
                setPlayerScale(player, 0f)
                setPlayerAspectRatio(player, "16:9")
            }
            "4:3" -> {
                setPlayerCropGeometry(player, null)
                setPlayerScale(player, 0f)
                setPlayerAspectRatio(player, "4:3")
            }
            else -> {
                // Fit
                setPlayerCropGeometry(player, null)
                setPlayerAspectRatio(player, null)
                setPlayerScale(player, 0f)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val baseCallback = window.callback
        window.callback = object : Window.Callback by baseCallback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                return if (handlePlayerKeyEvent(event)) true else baseCallback.dispatchKeyEvent(event)
            }
        }
        
        Log.d("PlayerActivityVLC", "onCreate - using VLC player")
        
        // Initialize presence manager for tracking user online/offline status
        presenceManager = PresenceManager(this)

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
        
        applyPlaybackOrientation()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        )
        
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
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
                        playChannelDirect(channel)
                    }
                }
            }
        }
        
        val rootLayout = FrameLayout(this).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(android.graphics.Color.BLACK)
        }
        
        // Use VLCVideoLayout - the official way to display VLC video
        videoLayout = VLCVideoLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            keepScreenOn = true
        }
        rootLayout.addView(videoLayout)
        
        videoLayout.setOnClickListener {
            openChannelList()
        }
        
        val overlayComposeView = ComposeView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setContent {
                PlayerOverlayUi()
            }
        }
        rootLayout.addView(overlayComposeView)
        
        setContentView(rootLayout)
        
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = run {
            val isTvDevice = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
            if (isTvDevice) {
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
        }
        
        channelId = intent.getIntExtra("CHANNEL_ID", -1)
    }

    private fun openChannelList() {
        if (!::channelListLauncher.isInitialized) return
        channelListLauncher.launch(ChannelListActivity.createIntent(this, channelId))
    }
    
    override fun onStart() {
        super.onStart()
        initializePlayer()
    }
    
    override fun onStop() {
        super.onStop()
        releasePlayer()
    }
    
    private fun initializePlayer() {
        lifecycleScope.launch {
            val ch = try {
                ChannelRepository.fetchChannelStreamInfo(this@PlayerActivityVLC, channelId)
            } catch (e: Exception) {
                Log.e("PlayerActivityVLC", "Error fetching stream info", e)
                null
            }
            if (ch == null) {
                runOnUiThread {
                    android.widget.Toast.makeText(this@PlayerActivityVLC, "Channel tidak ditemukan", android.widget.Toast.LENGTH_SHORT).show()
                    finish()
                }
                return@launch
            }
            setupPlayerWithChannel(ch)
        }
    }

    private fun setupPlayerWithChannel(ch: Channel) {
        try {
            val settings = readVideoSettings()
            val resolved = DrmPlaybackHelper.resolveChannelForPlayback(ch)
            
            Log.d("PlayerActivityVLC", "Playing: ${resolved.name}, URL: ${resolved.url}")
            currentChannelName.value = resolved.name

            // Semua jalur putar (grid, overlay, nomor, CH±) lewat initializePlayer
            ChannelRepository.addToRecentlyWatched(this, resolved.id)

            // Send online presence when initializing playback (cover starting from Home/MainActivity)
            try {
                presenceManager.sendOnlinePresence(resolved.name, resolved.url)
            } catch (_: Exception) {
                // ignore presence failures
            }
            
            val options = arrayListOf(
                "--aout=audiotrack",
                "--avcodec-skiploopfilter=1",
                "--avcodec-skip-frame=0",
                "--avcodec-skip-idct=0",
                "--network-caching=1500",
                "--live-caching=1500",
                "--file-caching=1500",
                "--drop-late-frames",
                "--skip-frames",
                "--no-spu",
                "--no-osd",
                "--no-sub-autodetect-file",
                "--sub-track=-1",
                // Jika sudah pernah gagal HW sebelumnya (dmabuf/SELinux block), langsung pakai SW
                if (forceSoftwareDecoder) "--avcodec-hw=none" else avcodecHwOptionForAcceleration(settings.acceleration)
            )
            
            libVLC = LibVLC(this, options)
            
            vlcPlayer = MediaPlayer(libVLC).apply {
                // Mute audio dari awal sebelum event apapun
                volume = 0
                
                setEventListener { event ->
                    when (event.type) {
                        MediaPlayer.Event.Playing -> {
                            Log.d("PlayerActivityVLC", "Event: Playing")
                            bufferingPercent.value = 100f
                            // Start heartbeat when playback is playing
                            presenceManager.startHeartbeat()
                        }
                        MediaPlayer.Event.Paused -> {
                            Log.d("PlayerActivityVLC", "Event: Paused")
                        }
                        MediaPlayer.Event.Buffering -> {
                            val percent = event.buffering
                            bufferingPercent.value = percent
                            if (percent >= 95f) {
                                isBuffering.value = false
                            }
                        }
                        MediaPlayer.Event.Opening -> {
                            Log.d("PlayerActivityVLC", "Event: Opening")
                            isBuffering.value = true
                            bufferingPercent.value = 0f
                        }
                        MediaPlayer.Event.Stopped -> {
                            Log.d("PlayerActivityVLC", "Event: Stopped")
                            isBuffering.value = false
                            // Stop heartbeat when playback stops
                            presenceManager.stopHeartbeat()
                        }
                        MediaPlayer.Event.EndReached -> {
                            Log.d("PlayerActivityVLC", "Event: EndReached")
                            isBuffering.value = false
                            // Stop heartbeat when playback ends
                            presenceManager.stopHeartbeat()
                        }
                        MediaPlayer.Event.Vout -> {
                            Log.d("PlayerActivityVLC", "Event: Vout count=${event.voutCount}")
                            if (event.voutCount > 0) {
                                // HW decoder berhasil render video — batalkan fallback timer
                                hwFallbackJob?.cancel()
                                hwFallbackJob = null
                                val vw = vlcPlayer?.let { p ->
                                    try {
                                        p.javaClass.getMethod("getVideoWidth").invoke(p) as? Int ?: 0
                                    } catch (_: Exception) {
                                        0
                                    }
                                } ?: 0
                                val vh = vlcPlayer?.let { p ->
                                    try {
                                        p.javaClass.getMethod("getVideoHeight").invoke(p) as? Int ?: 0
                                    } catch (_: Exception) {
                                        0
                                    }
                                } ?: 0
                                if (vw > 0 && vh > 0) {
                                    applyAspectRatioSetting(vlcPlayer, settings.aspectRatio, vw, vh)
                                }
                                if (!isVideoReady.value) {
                                    isVideoReady.value = true
                                    Log.d("PlayerActivityVLC", "Video ready (${if (forceSoftwareDecoder) "SW" else "HW"})")
                                    isBuffering.value = false
                                }
                            } else if (event.voutCount == 0 && isVideoReady.value && !forceSoftwareDecoder) {
                                // HW decoder (misal AV1 MediaCodec) kehilangan output vout saat playback -> otomatis ke SW
                                Log.w("PlayerActivityVLC", "HW decoder lost video output (vout=0) — switching to SW decoder")
                                fallbackToSoftwareDecoder()
                            }
                        }
                        MediaPlayer.Event.TimeChanged -> {
                            // TimeChanged berarti video sudah jalan
                            // Tapi hanya hide buffering jika video sudah ready
                            if (isBuffering.value && isVideoReady.value) {
                                isBuffering.value = false
                            }
                        }
                        MediaPlayer.Event.EncounteredError -> {
                            Log.e("PlayerActivityVLC", "Event: Error")
                            isBuffering.value = false
                            // Stop heartbeat on error
                            presenceManager.stopHeartbeat()
                            if (!forceSoftwareDecoder) {
                                fallbackToSoftwareDecoder()
                            } else {
                                runOnUiThread {
                                    android.widget.Toast.makeText(
                                        this@PlayerActivityVLC,
                                        "Gagal memutar channel",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }
                }
            }
            
            // Attach to VLCVideoLayout - handles surface internally
            vlcPlayer?.attachViews(videoLayout, null, false, false)
            
            val media = Media(libVLC, Uri.parse(resolved.url)).apply {
                if (forceSoftwareDecoder) {
                    // Paksa SW decoder via per-media API (menambahkan :no-mediacodec :no-iomx)
                    try {
                        setHWDecoderEnabled(false, false)
                    } catch (e: Exception) {
                        Log.w("PlayerActivityVLC", "setHWDecoderEnabled failed", e)
                    }
                } else {
                    // Coba HW decoder sesuai pengaturan pengguna
                    applyHwDecoderToMedia(this, settings.acceleration)
                }
                addOption(":network-caching=1500")
                addOption(":live-caching=1500")
                val streamHeaders = DrmPlaybackHelper.parseStreamHeaders(resolved.drmLicenseUrl)
                var hasUa = false
                streamHeaders.forEach { (key, value) ->
                    if (key.isNotBlank() && value.isNotBlank() && !value.equals("null", ignoreCase = true) && !value.equals("none", ignoreCase = true)) {
                        when {
                            key.equals("User-Agent", ignoreCase = true) -> {
                                addOption(":http-user-agent=$value")
                                hasUa = true
                            }
                            key.equals("Referer", ignoreCase = true) -> addOption(":http-referrer=$value")
                            key.equals("Origin", ignoreCase = true) -> addOption(":http-origin=$value")
                        }
                    }
                }
                if (!hasUa) {
                    addOption(":http-user-agent=Mozilla/5.0 (Linux; Android 10; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                }
            }

            vlcPlayer?.media = media
            media.release()

            // Reset video ready state
            isVideoReady.value = false
            pendingPlay = false

            // Langsung play dengan volume normal
            vlcPlayer?.volume = 100
            applyAspectRatioSetting(vlcPlayer, settings.aspectRatio)
            vlcPlayer?.play()

            Log.d("PlayerActivityVLC", "Video playing (${if (forceSoftwareDecoder) "SW forced" else settings.acceleration})")

            // Jika memakai HW decoder, pasang fallback timer 4 detik.
            // Jika video tidak muncul dalam waktu itu, kemungkinan dmabuf/SELinux block → beralih ke SW.
            if (!forceSoftwareDecoder) {
                hwFallbackJob?.cancel()
                hwFallbackJob = lifecycleScope.launch {
                    delay(4_000L)
                    if (!isVideoReady.value) {
                        Log.w("PlayerActivityVLC", "HW decoder timeout — falling back to SW decoder")
                        fallbackToSoftwareDecoder()
                    }
                }
            }
            
        } catch (e: Exception) {
            Log.e("PlayerActivityVLC", "Error initializing player", e)
            android.widget.Toast.makeText(this, "Error: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun fallbackToSoftwareDecoder() {
        if (forceSoftwareDecoder) return
        Log.w("PlayerActivityVLC", "Triggering software decoder fallback")
        forceSoftwareDecoder = true
        runOnUiThread {
            val playerToRelease = vlcPlayer
            val libToRelease = libVLC
            vlcPlayer = null
            libVLC = null
            try {
                playerToRelease?.apply {
                    volume = 0
                    try { setEventListener(null) } catch (_: Exception) {}
                    stop()
                    detachViews()
                }
            } catch (_: Exception) {}
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    playerToRelease?.release()
                    libToRelease?.release()
                } catch (_: Exception) {}
            }
            isReleasingPlayer = false
            initializePlayer()
        }
    }

    private fun releasePlayer() {
        if (isReleasingPlayer) return
        isReleasingPlayer = true
        try {
            vlcPlayer?.apply {
                // Mute dan stop audio dulu sebelum release
                volume = 0
                audioTrack = -1
                try {
                    setEventListener(null)
                } catch (_: Exception) {
                }
                stop()
                detachViews()
                release()
            }
            vlcPlayer = null
            
            libVLC?.release()
            libVLC = null
            
            // Reset saved audio track
            savedAudioTrack = -1
        } catch (e: Exception) {
            Log.e("PlayerActivityVLC", "Error releasing player", e)
        } finally {
            isReleasingPlayer = false
        }
    }
    
    private fun playChannel(ch: Channel) {
        Log.d("PlayerActivityVLC", "playChannel called: ${ch.name}, URL: ${ch.url}")
        
        // Cegah double call
        if (isChangingChannel) {
            Log.d("PlayerActivityVLC", "Already changing channel, ignoring")
            return
        }
        isChangingChannel = true
        
        // Set buffering state dan reset video ready
        isBuffering.value = true
        bufferingPercent.value = 0f
        isVideoReady.value = false
        savedAudioTrack = -1
        pendingPlay = false
        
        // Update channel info
        channelId = ch.id
        currentChannelName.value = ch.name
        
        // Di VLC 3.7.5+, re-attach ke SurfaceView yang sama bisa menyebabkan error 
        // "connect: already connected (cur=1 req=2)" jika detach sebelumnya belum selesai di level BufferQueue.
        // Solusinya: Jangan hancurkan vlcPlayer, cukup ganti Media-nya saja.
        if (vlcPlayer != null && libVLC != null) {
            try {
                vlcPlayer?.stop()
                
                val media = Media(libVLC, Uri.parse(ch.url)).apply {
                    if (forceSoftwareDecoder) {
                        try {
                            setHWDecoderEnabled(false, false)
                        } catch (e: Exception) {
                            Log.w("PlayerActivityVLC", "setHWDecoderEnabled failed", e)
                        }
                    } else {
                        val settings = readVideoSettings()
                        applyHwDecoderToMedia(this, settings.acceleration)
                    }
                    addOption(":network-caching=1500")
                    addOption(":live-caching=1500")
                }
                
                vlcPlayer?.media = media
                media.release()
                
                vlcPlayer?.play()
                Log.d("PlayerActivityVLC", "Video playing (Media swapped)")
                
                // Fallback timer logic
                if (!forceSoftwareDecoder) {
                    hwFallbackJob?.cancel()
                    hwFallbackJob = lifecycleScope.launch {
                        delay(4_000L)
                        if (!isVideoReady.value) {
                            Log.w("PlayerActivityVLC", "HW decoder timeout (swap) — falling back to SW decoder")
                            forceSoftwareDecoder = true
                            // Reinisialisasi penuh karena ganti codec engine
                            val playerToRelease = vlcPlayer
                            val libToRelease = libVLC
                            vlcPlayer = null
                            libVLC = null
                            try {
                                playerToRelease?.apply {
                                    volume = 0
                                    try { setEventListener(null) } catch (_: Exception) {}
                                    stop()
                                    detachViews()
                                }
                            } catch (_: Exception) {}
                            lifecycleScope.launch(Dispatchers.IO) {
                                try {
                                    playerToRelease?.release()
                                    libToRelease?.release()
                                } catch (_: Exception) {}
                            }
                            isReleasingPlayer = false
                            initializePlayer()
                        }
                    }
                }
                isChangingChannel = false
                return
            } catch (e: Exception) {
                Log.e("PlayerActivityVLC", "Error swapping media", e)
                // Jika gagal swap, fallback ke full reinitialize
            }
        }
        
        // Fallback: Full reinitialize (seperti sebelumnya)
        try {
            vlcPlayer?.apply {
                volume = 0
                try {
                    setEventListener(null)
                } catch (_: Exception) {
                }
                stop()
                detachViews()
                release()
            }
            vlcPlayer = null
            
            libVLC?.release()
            libVLC = null
        } catch (e: Exception) {
            Log.e("PlayerActivityVLC", "Error stopping player", e)
        }
        
        // Delay lalu init baru
        videoLayout.postDelayed({
            isChangingChannel = false
            initializePlayer()
        }, 500) // Naikkan delay jadi 500ms agar BufferQueue sempat clear jika terpaksa re-init
    }
    
    // Direct play untuk D-pad - sama seperti playChannel, full reinit
    private fun playChannelDirect(ch: Channel) {
        Log.d("PlayerActivityVLC", "playChannelDirect called: ${ch.name}, URL: ${ch.url}")

        if (ch.id == channelId) {
            Log.d("PlayerActivityVLC", "Already on ${ch.name}, skip switch")
            return
        }

        // Cegah double call
        if (isChangingChannel) {
            Log.d("PlayerActivityVLC", "Already changing channel, ignoring")
            return
        }
        isChangingChannel = true
        
        // Set buffering state dan reset video ready
        isBuffering.value = true
        bufferingPercent.value = 0f
        isVideoReady.value = false
        savedAudioTrack = -1
        pendingPlay = false
        
        // Update channel info
        channelId = ch.id
        currentChannelName.value = ch.name
        
        // Release SYNCHRONOUSLY di main thread
        try {
            vlcPlayer?.apply {
                volume = 0
                try {
                    setEventListener(null)
                } catch (_: Exception) {
                }
                stop()
                detachViews()
                release()
            }
            vlcPlayer = null
            
            libVLC?.release()
            libVLC = null
        } catch (e: Exception) {
            Log.e("PlayerActivityVLC", "Error stopping player", e)
        }
        
        // Delay lalu init baru
        videoLayout.postDelayed({
            isChangingChannel = false
            initializePlayer()
        }, 300)
    }
    
    private fun handlePlayerKeyEvent(event: KeyEvent): Boolean {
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
                        openChannelList()
                    }
                }
                return true
            }
        }

        if (event.action != KeyEvent.ACTION_DOWN) return false

        val orderedChannels = ChannelRepository.getChannelsOrderedForActiveLiveTab(this, channelId)
        var currentIndex = orderedChannels.indexOfFirst { it.id == channelId }
        var activeChannels = orderedChannels
        if (currentIndex == -1) {
            activeChannels = ChannelRepository.sortLiveChannelsLocalSportsFirst(ChannelRepository.getAllChannels())
            currentIndex = activeChannels.indexOfFirst { it.id == channelId }
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (currentIndex > 0) playChannel(activeChannels[currentIndex - 1])
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (currentIndex >= 0 && currentIndex < activeChannels.size - 1) {
                    playChannel(activeChannels[currentIndex + 1])
                }
                return true
            }
        }

        return false
    }
    
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Handled by dispatchKeyEvent
        return super.onKeyDown(keyCode, event)
    }

    @Composable
    private fun PlayerOverlayUi() {
        // Buffering indicator
        if (isBuffering.value) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(64.dp),
                    color = Color.White,
                    strokeWidth = 4.dp
                )
            }
        }

        // Numeric input display
        val display = numericInputDisplay.value
        if (display.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.TopEnd
            ) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.Black.copy(alpha = 0.7f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = display,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        fontSize = 24.sp
                    )
                }
            }
        }
    }
}
