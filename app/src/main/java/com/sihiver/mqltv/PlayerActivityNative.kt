package com.sihiver.mqltv

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.playback.DrmPlaybackHelper
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.service.PresenceManager
import com.sihiver.mqltv.ui.theme.MQLTVTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.core.net.toUri

@OptIn(UnstableApi::class)
class PlayerActivityNative : ComponentActivity() {

    private companion object {
        private const val NUMERIC_INPUT_COMMIT_MS = 1_200L
    }

    private var videoView: ResizableVideoView? = null
    private var fallbackStarted = false
    private lateinit var presenceManager: PresenceManager

    private var channelId: Int = -1
    private val currentChannelIndex = mutableIntStateOf(0)
    private val numericInputDisplay = mutableStateOf("")
    private val uiHandler = Handler(Looper.getMainLooper())

    private val numericChannelInput = StringBuilder()
    private var numericCommitRunnable: Runnable? = null

    private lateinit var channelListLauncher: ActivityResultLauncher<Intent>

    private var isClosingPlayer: Boolean = false
    private var idleCloseTimeoutMs: Long = 0L
    private var lastUserInteractionAtMs: Long = 0L
    private var idleCloseRunnable: Runnable? = null
    private var idleDialog: android.app.AlertDialog? = null
    private var idleCountdownRunnable: Runnable? = null

    private fun startFallbackPlayer(channelId: Int) {
        if (fallbackStarted) return
        fallbackStarted = true
        
        // Send offline before switching players
        presenceManager.sendOfflinePresence()

        Toast.makeText(
            this,
            "Native decoder gagal, beralih ke ExoPlayer",
            Toast.LENGTH_SHORT
        ).show()

        startActivity(
            Intent(this, PlayerActivityExo::class.java).apply {
                putExtra("CHANNEL_ID", channelId)
            }
        )
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val baseCallback = window.callback
        window.callback = object : Window.Callback by baseCallback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                return if (handlePlayerKeyEvent(event)) true else baseCallback.dispatchKeyEvent(event)
            }
        }

        // Initialize presence manager
        presenceManager = PresenceManager(this)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        // Hide system UI (StatusBar & NavigationBar) for immersive experience
        try {
            val isTvDevice = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (isTvDevice) {
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                    android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                // On mobile, keep navigation bar visible so BACK works.
                android.view.View.SYSTEM_UI_FLAG_VISIBLE
            }
        } catch (e: Exception) {
            android.util.Log.w("PlayerActivityNative", "Failed to hide system UI: ${e.message}")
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

        lifecycleScope.launch {
            ChannelRepository.loadChannels(this@PlayerActivityNative)
            val resolvedChannel = try {
                ChannelRepository.fetchChannelStreamInfo(this@PlayerActivityNative, channelId)
            } catch (e: Exception) {
                android.util.Log.e("PlayerActivityNative", "Error fetching stream info", e)
                null
            }

            if (resolvedChannel == null) {
                Toast.makeText(this@PlayerActivityNative, "Channel tidak ditemukan", Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }

            val streamUrl = resolvedChannel.url.trim()
            if (streamUrl.isBlank()) {
                Toast.makeText(this@PlayerActivityNative, "URL stream kosong", Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }

            currentChannelIndex.intValue = ChannelRepository.getChannelsOrderedForActiveLiveTab(this@PlayerActivityNative, channelId)
                .indexOfFirst { it.id == channelId }
                .coerceAtLeast(0)
            
            // Send online presence
            presenceManager.sendOnlinePresence(resolvedChannel.name, resolvedChannel.url)
            // Start heartbeat for native player
            presenceManager.startHeartbeat()

            // Extra safety: probe expiry in background (same behavior as other players)
            launch {
                try {
                    if (AuthRepository.probeExpiredFromPlaylistUrl(this@PlayerActivityNative) ||
                        AuthRepository.probeExpiredFromLoginIfNeeded(this@PlayerActivityNative)
                    ) {
                        startActivity(Intent(this@PlayerActivityNative, ExpiredActivity::class.java))
                        finish()
                    }
                } catch (_: Exception) {
                }
            }

            setContent {
            MQLTVTheme {
                val isBuffering = remember { mutableStateOf(true) }

                BackHandler {
                    closePlayerAndFinish("back")
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    val prefs = remember { getSharedPreferences("video_settings", MODE_PRIVATE) }
                    val aspectSetting = remember { prefs.getString("aspect_ratio", "Fit") ?: "Fit" }

                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context ->
                            ResizableVideoView(context).also { vv ->
                                videoView = vv
                                vv.resizeMode = aspectSetting
                                vv.setOnClickListener {
                                    openChannelList()
                                }
                                vv.post {
                                    runCatching {
                                        val headers = DrmPlaybackHelper.parseStreamHeaders(resolvedChannel.drmLicenseUrl)
                                        if (headers.isNotEmpty()) {
                                            vv.setVideoURI(streamUrl.toUri(), headers)
                                        } else {
                                            vv.setVideoURI(streamUrl.toUri())
                                        }
                                    }.onFailure {
                                        isBuffering.value = false
                                        Toast.makeText(
                                            this@PlayerActivityNative,
                                            "Native player error",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                                vv.setOnPreparedListener { mp ->
                                    isBuffering.value = false
                                    mp.isLooping = false
                                    vv.setVideoSize(mp.videoWidth, mp.videoHeight)
                                    if (!vv.isPlaying) {
                                        vv.start()
                                    }
                                }
                                vv.setOnErrorListener { _, _, _ ->
                                    isBuffering.value = false
                                    android.util.Log.w(
                                        "PlayerActivityNative",
                                        "Native player error, falling back to ExoPlayer"
                                    )
                                    startFallbackPlayer(channelId)
                                    true
                                }
                                vv.setOnInfoListener { _, what, _ ->
                                    // 701/702 buffering start/end
                                    if (what == 701) isBuffering.value = true
                                    if (what == 702) isBuffering.value = false
                                    false
                                }
                            }
                        },
                        update = {
                            // no-op
                        },
                    )

                    if (isBuffering.value) {
                        CircularProgressIndicator()
                    }

                    TopRightChannelOverlay()
                }
            }
            }
        }
    }

    private fun openChannelList() {
        if (!::channelListLauncher.isInitialized) return
        channelListLauncher.launch(ChannelListActivity.createIntent(this, channelId))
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
        
        playChannelDirect(activeChannels[newIndex])
    }

    private fun playChannelDirect(channel: Channel) {
        val intent = Intent(this, PlayerActivityNative::class.java).apply {
            putExtra("CHANNEL_ID", channel.id)
        }
        setIntent(intent)
        recreate()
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
            Toast.makeText(this, "Channel $typed tidak ada", Toast.LENGTH_SHORT).show()
            return
        }

        val target = channels[index]
        if (target.id == channelId) return
        playChannelDirect(target)
    }

    @Composable
    private fun TopRightChannelOverlay() {
        val typedDisplay = numericInputDisplay.value
        val idx = currentChannelIndex.intValue
        
        var showChannelNumber by remember { mutableStateOf(false) }
        
        LaunchedEffect(idx) {
            showChannelNumber = true
            delay(4000)
            showChannelNumber = false
        }
        
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.TopEnd
        ) {
            if (typedDisplay.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.Black.copy(alpha = 0.7f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = typedDisplay,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        fontSize = 24.sp
                    )
                }
            } else if (showChannelNumber && idx >= 0) {
                Text(
                    text = (idx + 1).toString(),
                    color = Color.White,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onResume() {
        super.onResume()
        startIdleCloseWatcher()
    }

    override fun onPause() {
        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = null
        numericChannelInput.setLength(0)
        numericInputDisplay.value = ""
        stopIdleCloseWatcher()
        super.onPause()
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
                    android.util.Log.d(
                        "PlayerActivityNative",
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

    private fun closePlayerAndFinish(reason: String) {
        if (isClosingPlayer) return
        if (isFinishing || isDestroyed) return
        isClosingPlayer = true

        android.util.Log.d("PlayerActivityNative", "Closing player & finishing (reason=$reason)")
        
        // Send offline presence
        presenceManager.sendOfflinePresence()
        
        try {
            stopIdleCloseWatcher()
        } catch (_: Exception) {
            // Ignore
        }

        runCatching {
            videoView?.stopPlayback()
        }
        videoView = null

        finish()
    }

    override fun onStop() {
        super.onStop()
        // Ensure everything is closed if onStop is hit without back
        closePlayerAndFinish("stop")
    }

    override fun onDestroy() {
        numericCommitRunnable?.let(uiHandler::removeCallbacks)
        numericCommitRunnable = null
        if (::presenceManager.isInitialized) {
            presenceManager.dispose()
        }
        super.onDestroy()
    }
}

class ResizableVideoView(context: android.content.Context) : android.widget.VideoView(context) {
    var resizeMode: String = "Fit" // "Fit", "Fill", "Zoom", "16:9", "4:3"
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0

    fun setVideoSize(width: Int, height: Int) {
        videoWidth = width
        videoHeight = height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = getDefaultSize(videoWidth, widthMeasureSpec)
        val height = getDefaultSize(videoHeight, heightMeasureSpec)
        
        if (videoWidth > 0 && videoHeight > 0) {
            val widthSpecSize = MeasureSpec.getSize(widthMeasureSpec)
            val heightSpecSize = MeasureSpec.getSize(heightMeasureSpec)

            var viewWidth = widthSpecSize
            var viewHeight = heightSpecSize

            when (resizeMode) {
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
                else -> {
                    // Fit (default aspect-ratio preserving behavior)
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    return
                }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
