package com.sihiver.mqltv

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import coil.compose.AsyncImage
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.ChannelRepository
import kotlin.random.Random

class PlayerActivityRadio : ComponentActivity() {

    private var exoPlayer: ExoPlayer? = null
    private var radioChannels: List<Channel> = emptyList()
    private val currentRadioIndex = mutableIntStateOf(0)
    private val isRadioPlaying = mutableStateOf(true)
    private val isRadioLoading = mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Initialize Player with generic User Agent and DefaultDataSource to support all protocols (UDP, RTMP, etc.)
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36")
            .setAllowCrossProtocolRedirects(true)
        val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, httpDataSourceFactory)

        exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build().apply {
                playWhenReady = true
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        isRadioLoading.value = playbackState == Player.STATE_BUFFERING
                    }
                    override fun onIsPlayingChanged(isPlayingState: Boolean) {
                        isRadioPlaying.value = isPlayingState
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        Log.e("PlayerActivityRadio", "ExoPlayer error: ${error.message}")
                        isRadioLoading.value = false
                    }
                })
            }

        val channelId = intent.getIntExtra("CHANNEL_ID", -1)
        radioChannels = ChannelRepository.getAllChannels().filter { 
            it.category.contains("radio", ignoreCase = true) 
        }
        
        var initialIndex = radioChannels.indexOfFirst { it.id == channelId }
        if (initialIndex == -1 && radioChannels.isNotEmpty()) {
            initialIndex = 0
        }
        
        if (initialIndex != -1) {
            playChannel(initialIndex)
        }

        setContent {
            val currentChannel = radioChannels.getOrNull(currentRadioIndex.intValue)
            if (currentChannel != null) {
                RadioPlayerScreen(
                    channel = currentChannel,
                    channelIndex = currentRadioIndex.intValue,
                    isPlaying = isRadioPlaying.value,
                    isLoading = isRadioLoading.value,
                    onPlayPause = {
                        if (isRadioPlaying.value) exoPlayer?.pause() else exoPlayer?.play()
                    },
                    onPrevious = { playPrevious() },
                    onNext = { playNext() }
                )
            } else {
                Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0A1F3C)), contentAlignment = Alignment.Center) {
                    Text("No radio channels available", color = Color.White)
                }
            }
        }
    }

    private fun playChannel(index: Int) {
        if (index !in radioChannels.indices) return
        currentRadioIndex.intValue = index
        val channel = radioChannels[index]
        
        lifecycleScope.launch {
            isRadioLoading.value = true
            
            val resolved = try {
                ChannelRepository.fetchChannelStreamInfo(this@PlayerActivityRadio, channel.id)
            } catch (e: Exception) {
                Log.e("PlayerActivityRadio", "Error fetching stream info", e)
                null
            } ?: channel
            
            var url = resolved.url.trim()
            if (url.isEmpty()) {
                isRadioLoading.value = false
                return@launch
            }
            
            // Handle common custom schemes or missing protocols
            if (url.startsWith("icy://", ignoreCase = true)) {
                url = url.replaceFirst("icy://", "http://", ignoreCase = true)
            } else if (!url.contains("://")) {
                url = "http://$url"
            }
            
            val finalChannel = com.sihiver.mqltv.playback.DrmPlaybackHelper.resolveChannelForPlayback(resolved.copy(url = url))
            val mediaItem = com.sihiver.mqltv.playback.DrmPlaybackHelper.createMediaItem(finalChannel)
            
            exoPlayer?.setMediaItem(mediaItem)
            exoPlayer?.prepare()
            exoPlayer?.play()
        }
    }

    private fun playNext() {
        if (radioChannels.isEmpty()) return
        var nextIndex = currentRadioIndex.intValue + 1
        if (nextIndex >= radioChannels.size) nextIndex = 0
        playChannel(nextIndex)
    }

    private fun playPrevious() {
        if (radioChannels.isEmpty()) return
        var prevIndex = currentRadioIndex.intValue - 1
        if (prevIndex < 0) prevIndex = radioChannels.size - 1
        playChannel(prevIndex)
    }

    override fun onDestroy() {
        super.onDestroy()
        exoPlayer?.release()
        exoPlayer = null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (isRadioPlaying.value) exoPlayer?.pause() else exoPlayer?.play()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                // Return false to let the view handle click events
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                playNext()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                playPrevious()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
fun RadioPlayerScreen(
    channel: Channel,
    channelIndex: Int,
    isPlaying: Boolean,
    isLoading: Boolean,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit
) {
    val playPauseFocus = remember { FocusRequester() }
    val prevFocus = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        // Request focus on play/pause button initially
        try {
            playPauseFocus.requestFocus()
        } catch (e: Exception) {
            // Ignore
        }
    }

    var showChannelNumber by remember { mutableStateOf(false) }
    LaunchedEffect(channelIndex) {
        showChannelNumber = true
        delay(4000)
        showChannelNumber = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF0A1F3C), Color(0xFF051020))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Visualizer
            RadioVisualizer(isPlaying = isPlaying && !isLoading)

            Spacer(modifier = Modifier.height(32.dp))

            // Channel Logo
            Box(
                modifier = Modifier
                    .size(180.dp)
                    .shadow(16.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Color.White),
                contentAlignment = Alignment.Center
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        color = Color(0xFF00BCD4),
                        modifier = Modifier.size(60.dp)
                    )
                } else {
                    if (channel.logo.isNotEmpty()) {
                        AsyncImage(
                            model = channel.logo,
                            contentDescription = channel.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp)
                        )
                    } else {
                        Text(
                            text = channel.name.take(2).uppercase(),
                            fontSize = 48.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF00BCD4)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            // Channel Name
            Text(
                text = channel.name,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
            
            Text(
                text = "RADIO BROADCAST",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF00BCD4),
                modifier = Modifier.padding(top = 8.dp)
            )

            Spacer(modifier = Modifier.height(48.dp))

            // Controls
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                ControlButton(
                    icon = Icons.Default.SkipPrevious,
                    onClick = onPrevious,
                    focusRequester = prevFocus,
                    nextFocusRight = playPauseFocus,
                    nextFocusLeft = nextFocus // Wrap around
                )

                ControlButton(
                    icon = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    onClick = onPlayPause,
                    focusRequester = playPauseFocus,
                    isMain = true,
                    nextFocusLeft = prevFocus,
                    nextFocusRight = nextFocus
                )

                ControlButton(
                    icon = Icons.Default.SkipNext,
                    onClick = onNext,
                    focusRequester = nextFocus,
                    nextFocusLeft = playPauseFocus,
                    nextFocusRight = prevFocus // Wrap around
                )
            }
        }
        
        // Channel Number Overlay
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.TopEnd
        ) {
            if (showChannelNumber) {
                Text(
                    text = (channelIndex + 1).toString(),
                    color = Color.White, // Lebih cerah
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
fun ControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    focusRequester: FocusRequester,
    nextFocusLeft: FocusRequester,
    nextFocusRight: FocusRequester,
    isMain: Boolean = false
) {
    var isFocused by remember { mutableStateOf(false) }
    
    val size = if (isMain) 72.dp else 56.dp
    val iconSize = if (isMain) 40.dp else 32.dp
    
    Box(
        modifier = Modifier
            .size(size)
            .focusRequester(focusRequester)
            .focusProperties {
                left = nextFocusLeft
                right = nextFocusRight
                up = FocusRequester.Cancel
                down = FocusRequester.Cancel
            }
            .onFocusChanged { isFocused = it.isFocused }
            .clip(CircleShape)
            .background(if (isFocused) Color(0xFF00BCD4) else Color(0x33FFFFFF))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
fun RadioVisualizer(isPlaying: Boolean) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.height(60.dp)
    ) {
        val barCount = 7
        for (i in 0 until barCount) {
            VisualizerBar(isPlaying = isPlaying, index = i)
        }
    }
}

@Composable
fun VisualizerBar(isPlaying: Boolean, index: Int) {
    val infiniteTransition = rememberInfiniteTransition()
    
    // Different random durations to make them move independently
    val duration = remember { Random.nextInt(400, 800) }
    
    val heightScale by infiniteTransition.animateFloat(
        initialValue = 0.2f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(duration, easing = LinearEasing, delayMillis = index * 100),
            repeatMode = RepeatMode.Reverse
        )
    )

    val actualHeight = if (isPlaying) (60 * heightScale).coerceAtLeast(10f) else 10f

    Box(
        modifier = Modifier
            .width(12.dp)
            .height(actualHeight.dp)
            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
            .background(Color(0xFF00BCD4))
    )
}
