package com.sihiver.mqltv

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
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
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.playback.ChannelMixerAudioProcessor
import com.sihiver.mqltv.playback.DrmPlaybackHelper
import com.sihiver.mqltv.playback.PlaybackSettings
import com.sihiver.mqltv.playback.VideoDisplayHelper
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.service.PresenceManager
import com.sihiver.mqltv.tv.TvHomeRecommendations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.time.Duration.Companion.milliseconds

class PlayerActivityVLC : ComponentActivity() {

    private companion object {
        // LibVLC 3 vlc_aout.h stereo-mode constants
        private const val VLC_STEREO_MODE_STEREO = 1
        private const val VLC_STEREO_MODE_LEFT = 3
        private const val VLC_STEREO_MODE_RIGHT = 4

        private const val MAX_VLC_RETRIES = 8
        private const val VLC_STALL_TIMEOUT_MS = 15_000L
    }

    private var libVLC: LibVLC? = null
    private var vlcPlayer: MediaPlayer? = null
    private lateinit var videoLayout: VLCVideoLayout
    private var channelId: Int = -1
    private var activeResolvedChannel: Channel? = null
    private var overlayController: PlayerChannelOverlayController? = null

    private var isVideoReady = false
    private var savedAudioTrack: Int = -1
    private var pendingPlay = false
    private var isChangingChannel = false

    private val uiHandler = Handler(Looper.getMainLooper())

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

    private var forceSoftwareDecoder: Boolean = false
    private var hwFallbackJob: Job? = null
    private var channelSwitchJob: Job? = null
    private var vlcRetryJob: Job? = null
    private var vlcRetryCount: Int = 0
    private var vlcStallWatchdogArmed: Boolean = false

    private val vlcStallWatchdogRunnable = Runnable {
        vlcStallWatchdogArmed = false
        if (isFinishing || isDestroyed || isReleasingPlayer || vlcPlayer == null || libVLC == null) return@Runnable
        if (vlcRetryCount < MAX_VLC_RETRIES) {
            vlcRetryCount++
            Log.w(
                "PlayerActivityVLC",
                "VLC buffering stall > ${VLC_STALL_TIMEOUT_MS}ms; auto-recovering ($vlcRetryCount/$MAX_VLC_RETRIES)",
            )
            scheduleVlcRetry(delayMs = 0L)
        }
    }

    private fun scheduleVlcRetry(delayMs: Long) {
        val targetId = channelId
        val attempt = vlcRetryCount
        vlcRetryJob?.cancel()
        vlcRetryJob = lifecycleScope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (isFinishing || isDestroyed || targetId != channelId) return@launch
            if (attempt >= 2 && targetId > 0) {
                ChannelRepository.invalidateStreamInfoCache(targetId)
                val ch = ChannelRepository.getChannelById(targetId) ?: activeResolvedChannel
                if (ch != null) {
                    playChannel(ch, forceReload = true)
                    return@launch
                }
            }
            val resolved = activeResolvedChannel
            val player = vlcPlayer
            val lib = libVLC
            if (resolved != null && player != null && lib != null) {
                try {
                    player.stop()
                    val media = Media(lib, Uri.parse(resolved.url)).apply {
                        configureVlcMedia(this, resolved)
                    }
                    player.media = media
                    media.release()
                    player.volume = 100
                    player.play()
                    return@launch
                } catch (e: Exception) {
                    Log.e("PlayerActivityVLC", "VLC retry failed", e)
                }
            }
            initializePlayer()
        }
    }

    private fun startExpiryWatcher() {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = lifecycleScope.launch {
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

                if (AuthRepository.isExpiredNow(this@PlayerActivityVLC) ||
                    AuthRepository.probeExpiredFromPlaylistUrl(this@PlayerActivityVLC) ||
                    AuthRepository.probeExpiredFromLoginIfNeeded(this@PlayerActivityVLC)
                ) {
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

    private fun closePlayerAndFinish(reason: String) {
        Log.d("PlayerActivityVLC", "Closing player (reason=$reason)")
        presenceManager.sendOfflinePresence()
        try {
            stopIdleCloseWatcher()
            stopExpiryWatcher()
        } catch (_: Exception) {
        }
        try {
            releasePlayer()
        } catch (e: Exception) {
            Log.w("PlayerActivityVLC", "releasePlayer failed during close", e)
        }
        finish()
    }

    override fun onDestroy() {
        overlayController?.destroy()
        overlayController = null
        if (::presenceManager.isInitialized) {
            presenceManager.dispose()
        }
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        TvHomeRecommendations.syncForLauncherRefreshBlocking(applicationContext)
        super.onUserLeaveHint()
    }

    override fun onResume() {
        super.onResume()
        applyPlaybackOrientation()
        val (vw, vh) = currentVlcVideoSize()
        applyAspectRatioSetting(vlcPlayer, PlaybackSettings.getAspectRatio(this), vw, vh)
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
        val newId = intent.getIntExtra("CHANNEL_ID", -1)
        if (newId > 0 && newId != channelId) {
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

    private fun vlcStereoModeForAudioSetting(mode: Int): Int {
        return when (mode) {
            ChannelMixerAudioProcessor.MODE_LEFT_ONLY -> VLC_STEREO_MODE_LEFT
            ChannelMixerAudioProcessor.MODE_RIGHT_ONLY -> VLC_STEREO_MODE_RIGHT
            else -> VLC_STEREO_MODE_STEREO
        }
    }

    private fun configureVlcMedia(media: Media, resolved: Channel) {
        val hwMode = PlaybackSettings.getVlcHwDecoderMode(this)
        val useHw = !forceSoftwareDecoder && hwMode != PlaybackSettings.VLC_HW_OFF
        val forceOnly = PlaybackSettings.isVlcHwForceOnly(this) || hwMode == PlaybackSettings.VLC_HW_PLUS
        val hwImpl = PlaybackSettings.getVlcHwImpl(this)
        val cachingMs = PlaybackSettings.getVlcNetworkCachingMs(this)
        val deinterlace = PlaybackSettings.isVlcDeinterlace(this)
        val audioChannelMode = PlaybackSettings.getAudioChannelMode(this)

        if (!useHw) {
            try {
                media.setHWDecoderEnabled(false, false)
            } catch (e: Exception) {
                Log.w("PlayerActivityVLC", "setHWDecoderEnabled(false) failed", e)
            }
        } else {
            val implName = when (hwImpl) {
                PlaybackSettings.VLC_IMPL_MEDIACODEC -> "mediacodec_jni"
                PlaybackSettings.VLC_IMPL_MEDIACODEC_NDK -> "mediacodec_ndk"
                else -> if (Build.VERSION.SDK_INT >= 21) "mediacodec_ndk" else "mediacodec_jni"
            }
            val codecSpec = if (forceOnly) implName else "$implName,all"
            media.addOption(":codec=$codecSpec")
            media.addOption(":mediacodec-dr")
            try {
                media.setHWDecoderEnabled(true, forceOnly)
            } catch (e: Exception) {
                Log.w("PlayerActivityVLC", "setHWDecoderEnabled(true) failed", e)
            }
        }

        if (deinterlace && !useHw) {
            media.addOption(":deinterlace=1")
            media.addOption(":deinterlace-mode=yadif")
        } else {
            media.addOption(":deinterlace=0")
        }

        media.addOption(":network-caching=$cachingMs")
        media.addOption(":live-caching=$cachingMs")
        media.addOption(":file-caching=$cachingMs")
        media.addOption(":stereo-mode=${vlcStereoModeForAudioSetting(audioChannelMode)}")

        val streamHeaders = DrmPlaybackHelper.parseStreamHeaders(resolved.drmLicenseUrl)
        var hasUa = false
        streamHeaders.forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank() &&
                !value.equals("null", ignoreCase = true) &&
                !value.equals("none", ignoreCase = true)
            ) {
                when {
                    key.equals("User-Agent", ignoreCase = true) -> {
                        media.addOption(":http-user-agent=$value")
                        hasUa = true
                    }
                    key.equals("Referer", ignoreCase = true) -> media.addOption(":http-referrer=$value")
                }
            }
        }
        if (!hasUa) {
            media.addOption(":http-user-agent=Mozilla/5.0 (Linux; Android 10; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
        }
    }

    private fun currentVlcVideoSize(): Pair<Int, Int> {
        val p = vlcPlayer ?: return 0 to 0
        try {
            val vt: IMedia.VideoTrack? = p.currentVideoTrack
            if (vt != null && vt.width > 0 && vt.height > 0) {
                return vt.width to vt.height
            }
        } catch (_: Exception) {
        }
        return 0 to 0
    }

    private fun setPlayerCropGeometry(player: MediaPlayer, crop: String?) {
        try {
            player.javaClass.getMethod("setCropGeometry", String::class.java).invoke(player, crop)
        } catch (_: Exception) {
        }
    }

    private fun applyAspectRatioSetting(
        player: MediaPlayer?,
        aspectRatioSetting: String,
        videoWidth: Int = 0,
        videoHeight: Int = 0,
    ) {
        if (player == null) return
        val effective = VideoDisplayHelper.effectiveAspectRatioSetting(
            aspectRatioSetting,
            videoWidth,
            videoHeight,
        )
        try {
            when (effective) {
                "Fill" -> {
                    player.videoScale = MediaPlayer.ScaleType.SURFACE_FILL
                    player.aspectRatio = null
                    setPlayerCropGeometry(player, "16:9")
                    player.scale = 0f
                }
                "Zoom" -> {
                    player.videoScale = MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                    player.aspectRatio = null
                    setPlayerCropGeometry(player, null)
                    player.scale = 0f
                }
                "16:9" -> {
                    player.videoScale = MediaPlayer.ScaleType.SURFACE_16_9
                    setPlayerCropGeometry(player, null)
                    player.scale = 0f
                    player.aspectRatio = "16:9"
                }
                "4:3" -> {
                    player.videoScale = MediaPlayer.ScaleType.SURFACE_4_3
                    setPlayerCropGeometry(player, null)
                    player.scale = 0f
                    player.aspectRatio = "4:3"
                }
                else -> {
                    player.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
                    setPlayerCropGeometry(player, null)
                    player.aspectRatio = null
                    player.scale = 0f
                }
            }
        } catch (e: Exception) {
            Log.w("PlayerActivityVLC", "applyAspectRatioSetting failed: ${e.message}")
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

        presenceManager = PresenceManager(this)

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
                        playChannel(channel)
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

        videoLayout = VLCVideoLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            keepScreenOn = true
        }
        rootLayout.addView(videoLayout)

        videoLayout.setOnClickListener {
            overlayController?.show()
        }

        overlayController = PlayerChannelOverlayController(this, rootLayout) { channel ->
            playChannel(channel)
        }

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
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }

        channelId = intent.getIntExtra("CHANNEL_ID", -1)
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

    private fun initializePlayer() {
        lifecycleScope.launch {
            ChannelRepository.loadChannels(this@PlayerActivityVLC)
            val ch = try {
                ChannelRepository.fetchChannelStreamInfo(this@PlayerActivityVLC, channelId)
            } catch (e: Exception) {
                Log.e("PlayerActivityVLC", "Error fetching stream info", e)
                null
            }
            if (ch == null) {
                runOnUiThread {
                    Toast.makeText(this@PlayerActivityVLC, "Channel tidak ditemukan", Toast.LENGTH_SHORT).show()
                    finish()
                }
                return@launch
            }
            setupPlayerWithChannel(ch)
        }
    }

    private fun handOffToPreferredPlayerIfNeeded(resolved: Channel): Boolean {
        val isRadio = resolved.category.contains("radio", ignoreCase = true)
        val needsExoDrm = DrmPlaybackHelper.requiresExoDrm(resolved)
        val useMx = PlaybackSettings.isUseMxPlayer(this) && !needsExoDrm
        if (!isRadio && !needsExoDrm && !useMx) return false

        releasePlayer()
        if (isRadio) {
            PlayerIntents.launchPlayer(this, resolved)
        } else {
            PlayerIntents.dispatchResolvedChannel(this, resolved)
        }
        finish()
        return true
    }

    private fun setupPlayerWithChannel(ch: Channel) {
        try {
            val resolved = DrmPlaybackHelper.resolveChannelForPlayback(ch)
            if (handOffToPreferredPlayerIfNeeded(resolved)) return

            activeResolvedChannel = resolved
            val aspectRatio = PlaybackSettings.getAspectRatio(this)
            val cachingMs = PlaybackSettings.getVlcNetworkCachingMs(this)
            val hwMode = PlaybackSettings.getVlcHwDecoderMode(this)
            val useHw = !forceSoftwareDecoder && hwMode != PlaybackSettings.VLC_HW_OFF
            val forceHwOnly = PlaybackSettings.isVlcHwForceOnly(this)
            val useTexture = PlaybackSettings.isVlcUseTexture(this)
            val deinterlace = PlaybackSettings.isVlcDeinterlace(this)
            val vout = PlaybackSettings.getVlcVout(this)

            overlayController?.setCurrentChannelId(resolved.id)
            ChannelRepository.addToRecentlyWatched(this, resolved.id)

            try {
                presenceManager.sendOnlinePresence(resolved.name, resolved.url)
            } catch (_: Exception) {
            }

            val options = arrayListOf(
                "--aout=audiotrack",
                "--avcodec-skiploopfilter=1",
                "--avcodec-skip-frame=0",
                "--avcodec-skip-idct=0",
                "--network-caching=$cachingMs",
                "--live-caching=$cachingMs",
                "--file-caching=$cachingMs",
                "--drop-late-frames",
                "--skip-frames",
                "--no-spu",
                "--no-osd",
                "--no-sub-autodetect-file",
                "--sub-track=-1",
                if (!useHw) "--avcodec-hw=none" else if (hwMode == PlaybackSettings.VLC_HW_ON) "--avcodec-hw=mediacodec" else "--avcodec-hw=any",
            )

            when (vout) {
                PlaybackSettings.VLC_VOUT_GLES2 -> options.add("--vout=gles2")
                PlaybackSettings.VLC_VOUT_ANDROID_DISPLAY,
                PlaybackSettings.VLC_VOUT_ANDROID_SURFACE -> options.add("--vout=android_display")
            }

            if (deinterlace && !useHw) {
                options.add("--deinterlace=1")
                options.add("--deinterlace-mode=yadif")
            } else {
                options.add("--deinterlace=0")
            }

            libVLC = LibVLC(this, options)

            vlcPlayer = MediaPlayer(libVLC).apply {
                volume = 0
                setEventListener { event ->
                    when (event.type) {
                        MediaPlayer.Event.Playing -> presenceManager.startHeartbeat()
                        MediaPlayer.Event.Buffering -> {
                            if (event.buffering < 100f) {
                                if (!vlcStallWatchdogArmed) {
                                    vlcStallWatchdogArmed = true
                                    uiHandler.postDelayed(vlcStallWatchdogRunnable, VLC_STALL_TIMEOUT_MS)
                                }
                            } else {
                                vlcStallWatchdogArmed = false
                                uiHandler.removeCallbacks(vlcStallWatchdogRunnable)
                            }
                        }
                        MediaPlayer.Event.TimeChanged -> {
                            vlcRetryCount = 0
                            vlcStallWatchdogArmed = false
                            uiHandler.removeCallbacks(vlcStallWatchdogRunnable)
                            vlcRetryJob?.cancel()
                        }
                        MediaPlayer.Event.Stopped,
                        MediaPlayer.Event.EndReached -> {
                            vlcStallWatchdogArmed = false
                            uiHandler.removeCallbacks(vlcStallWatchdogRunnable)
                            presenceManager.stopHeartbeat()
                        }
                        MediaPlayer.Event.Vout -> {
                            if (event.voutCount > 0) {
                                hwFallbackJob?.cancel()
                                hwFallbackJob = null
                                vlcRetryCount = 0
                                vlcStallWatchdogArmed = false
                                uiHandler.removeCallbacks(vlcStallWatchdogRunnable)
                                val (vw, vh) = currentVlcVideoSize()
                                applyAspectRatioSetting(vlcPlayer, PlaybackSettings.getAspectRatio(this@PlayerActivityVLC), vw, vh)
                                if (!isVideoReady) {
                                    isVideoReady = true
                                }
                            } else if (event.voutCount == 0 && isVideoReady && !forceSoftwareDecoder && !forceHwOnly) {
                                Log.w("PlayerActivityVLC", "HW decoder lost video output (vout=0) — switching to SW decoder")
                                fallbackToSoftwareDecoder()
                            }
                        }
                        MediaPlayer.Event.EncounteredError -> {
                            vlcStallWatchdogArmed = false
                            uiHandler.removeCallbacks(vlcStallWatchdogRunnable)
                            presenceManager.stopHeartbeat()
                            if (vlcRetryCount < MAX_VLC_RETRIES) {
                                vlcRetryCount++
                                val delayMs = when (vlcRetryCount) {
                                    1 -> 1_500L
                                    2 -> 3_000L
                                    else -> 5_000L
                                }
                                Log.w("PlayerActivityVLC", "VLC EncounteredError: auto-retry $vlcRetryCount/$MAX_VLC_RETRIES in ${delayMs}ms")
                                scheduleVlcRetry(delayMs)
                            } else if (!forceSoftwareDecoder && !forceHwOnly) {
                                fallbackToSoftwareDecoder()
                            } else {
                                runOnUiThread {
                                    Toast.makeText(
                                        this@PlayerActivityVLC,
                                        "Gagal memutar channel",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }
                }
            }

            vlcPlayer?.attachViews(videoLayout, null, false, useTexture)

            val media = Media(libVLC, Uri.parse(resolved.url)).apply {
                configureVlcMedia(this, resolved)
            }
            vlcPlayer?.media = media
            media.release()

            isVideoReady = false
            pendingPlay = false
            vlcPlayer?.volume = 100
            applyAspectRatioSetting(vlcPlayer, aspectRatio)
            vlcPlayer?.play()

            if (useHw && !forceHwOnly) {
                hwFallbackJob?.cancel()
                hwFallbackJob = lifecycleScope.launch {
                    delay(4_000L)
                    if (!isVideoReady) {
                        Log.w("PlayerActivityVLC", "HW decoder timeout — falling back to SW decoder")
                        fallbackToSoftwareDecoder()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("PlayerActivityVLC", "Error initializing player", e)
            Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun fallbackToSoftwareDecoder() {
        if (forceSoftwareDecoder) return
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
        vlcStallWatchdogArmed = false
        uiHandler.removeCallbacks(vlcStallWatchdogRunnable)
        vlcRetryJob?.cancel()
        vlcRetryJob = null
        channelSwitchJob?.cancel()
        channelSwitchJob = null
        hwFallbackJob?.cancel()
        hwFallbackJob = null
        if (isReleasingPlayer) return
        isReleasingPlayer = true
        try {
            vlcPlayer?.apply {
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
            savedAudioTrack = -1
        } catch (e: Exception) {
            Log.e("PlayerActivityVLC", "Error releasing player", e)
        } finally {
            isReleasingPlayer = false
        }
    }

    private fun toggleAudioTrackOrLrChannel() {
        val player = vlcPlayer ?: return
        val discreteTracks = player.audioTracks?.filter { it.id != -1 }.orEmpty()
        if (discreteTracks.size > 1) {
            val curId = player.audioTrack
            val curIdx = discreteTracks.indexOfFirst { it.id == curId }
            val nextTrack = discreteTracks[(curIdx + 1) % discreteTracks.size]
            player.audioTrack = nextTrack.id
            Toast.makeText(this, "Audio Track: ${nextTrack.name}", Toast.LENGTH_SHORT).show()
            return
        }

        val curMode = PlaybackSettings.getAudioChannelMode(this)
        val (newMode, label) = PlaybackSettings.nextAudioChannelMode(curMode)
        PlaybackSettings.setAudioChannelMode(this, newMode)
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()

        val resolved = activeResolvedChannel
        val lib = libVLC
        if (resolved != null && lib != null) {
            try {
                player.stop()
                val media = Media(lib, Uri.parse(resolved.url)).apply {
                    configureVlcMedia(this, resolved)
                }
                player.media = media
                media.release()
                player.volume = 100
                player.play()
            } catch (e: Exception) {
                Log.w("PlayerActivityVLC", "Failed to apply VLC stereo-mode reload: ${e.message}")
            }
        }
    }

    private fun playChannel(ch: Channel, forceReload: Boolean = false) {
        if (!forceReload && ch.id == channelId && isVideoReady) return

        vlcStallWatchdogArmed = false
        uiHandler.removeCallbacks(vlcStallWatchdogRunnable)
        vlcRetryJob?.cancel()
        vlcRetryJob = null
        if (!forceReload) vlcRetryCount = 0
        channelSwitchJob?.cancel()
        hwFallbackJob?.cancel()
        isChangingChannel = true
        isVideoReady = false
        savedAudioTrack = -1
        pendingPlay = false
        forceSoftwareDecoder = false

        val targetId = ch.id
        channelId = targetId
        overlayController?.setCurrentChannelId(targetId)
        presenceManager.stopHeartbeat()

        channelSwitchJob = lifecycleScope.launch {
            try {
                val fetched = try {
                    ChannelRepository.fetchChannelStreamInfo(this@PlayerActivityVLC, targetId)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("PlayerActivityVLC", "Error fetching stream info for VLC switch", e)
                    null
                }
                if (targetId != channelId) return@launch

                if (fetched == null) {
                    Toast.makeText(
                        this@PlayerActivityVLC,
                        "Gagal memuat channel ${ch.name}",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                val resolved = DrmPlaybackHelper.resolveChannelForPlayback(fetched)
                if (handOffToPreferredPlayerIfNeeded(resolved)) return@launch

                activeResolvedChannel = resolved
                ChannelRepository.addToRecentlyWatched(this@PlayerActivityVLC, resolved.id)
                try {
                    presenceManager.updateChannel(resolved.name, resolved.url)
                } catch (_: Exception) {
                }

                val hwMode = PlaybackSettings.getVlcHwDecoderMode(this@PlayerActivityVLC)
                val useHw = hwMode != PlaybackSettings.VLC_HW_OFF
                val forceHwOnly = PlaybackSettings.isVlcHwForceOnly(this@PlayerActivityVLC)

                if (vlcPlayer != null && libVLC != null) {
                    try {
                        vlcPlayer?.stop()
                        val media = Media(libVLC, Uri.parse(resolved.url)).apply {
                            configureVlcMedia(this, resolved)
                        }
                        vlcPlayer?.media = media
                        media.release()
                        vlcPlayer?.volume = 100
                        applyAspectRatioSetting(vlcPlayer, PlaybackSettings.getAspectRatio(this@PlayerActivityVLC))
                        vlcPlayer?.play()

                        if (useHw && !forceHwOnly) {
                            hwFallbackJob?.cancel()
                            hwFallbackJob = lifecycleScope.launch {
                                delay(4_000L)
                                if (!isVideoReady) {
                                    fallbackToSoftwareDecoder()
                                }
                            }
                        }
                        return@launch
                    } catch (e: Exception) {
                        Log.e("PlayerActivityVLC", "Error swapping media, falling back to full re-init", e)
                    }
                }

                releasePlayer()
                delay(200L)
                if (targetId == channelId) {
                    setupPlayerWithChannel(resolved)
                }
            } finally {
                isChangingChannel = false
            }
        }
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

        val orderedChannels = ChannelRepository.getChannelsOrderedForActiveLiveTab(this, channelId)
        var currentIndex = orderedChannels.indexOfFirst { it.id == channelId }
        var activeChannels = orderedChannels
        if (currentIndex == -1) {
            activeChannels = ChannelRepository.sortLiveChannelsLocalSportsFirst(ChannelRepository.getAllChannels())
            currentIndex = activeChannels.indexOfFirst { it.id == channelId }
        }
        if (currentIndex == -1 || activeChannels.isEmpty()) return false

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                val prevIdx = if (currentIndex > 0) currentIndex - 1 else activeChannels.size - 1
                playChannel(activeChannels[prevIdx])
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                val nextIdx = if (currentIndex < activeChannels.size - 1) currentIndex + 1 else 0
                playChannel(activeChannels[nextIdx])
                return true
            }
        }

        return false
    }
}
