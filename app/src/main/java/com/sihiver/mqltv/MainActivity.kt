package com.sihiver.mqltv

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Button as Material3Button
import androidx.compose.material3.ButtonDefaults as Material3ButtonDefaults
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.tv.material3.*
import androidx.compose.material3.Card as Material3Card
import androidx.compose.material3.CardDefaults as Material3CardDefaults
import androidx.compose.material3.Text as Material3Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.ui.theme.MQLTVTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val PREFS_VIDEO_SETTINGS = "video_settings"
private const val KEY_FORCE_TV_MODE = "force_tv_mode"

val LocalIsTvMode = staticCompositionLocalOf { false }
private val AppGlobalBackgroundBrush = Brush.verticalGradient(
    colors = listOf(
        Color(0xFF1E070A), // Premium dark wine red
        Color(0xFF070405)  // Premium dark charcoal
    )
)

@androidx.media3.common.util.UnstableApi
class MainActivity : ComponentActivity() {
    private var expiryWatcherJob: Job? = null
    private var playlistAutoRefreshJob: Job? = null

    private fun startPlaylistAutoRefresh() {
        playlistAutoRefreshJob?.cancel()
        playlistAutoRefreshJob = lifecycleScope.launch {
            val intervalMs = 5 * 60 * 1000L
            // Tunda sedikit agar UI sudah muncul saat pertama buka app.
            delay(15_000)
            while (true) {
                if (!AuthRepository.isLoggedIn(this@MainActivity)) return@launch

                try {
                    val authPlaylist = AuthRepository.getResolvedPlaylistUrl(this@MainActivity).trim()
                    val urls = ChannelRepository.collectPlaylistRefreshUrls(this@MainActivity)
                    if (urls.isNotEmpty()) {
                        urls.forEach { playlistUrl ->
                            val isAccountPlaylist = authPlaylist.isNotBlank() &&
                                (playlistUrl.trim() == authPlaylist ||
                                    playlistUrl.trim().replace("/playlist.m3u", "/playlist.json", ignoreCase = true) ==
                                    authPlaylist.replace("/playlist.m3u", "/playlist.json", ignoreCase = true))
                            android.util.Log.d("MainActivity", "Auto-refreshing playlist from: $playlistUrl (forceFull=$isAccountPlaylist)")
                            ChannelRepository.refreshPlaylistFromServer(
                                this@MainActivity,
                                playlistUrl,
                                forceFullFetch = isAccountPlaylist,
                            )
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MainActivity", "Auto-refresh failed", e)
                }

                delay(intervalMs)
            }
        }
    }

    private fun stopPlaylistAutoRefresh() {
        playlistAutoRefreshJob?.cancel()
        playlistAutoRefreshJob = null
    }

    private fun startExpiryWatcher() {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = lifecycleScope.launch {
            // Cek login lokal dulu (tanpa network) — hanya untuk pastikan sesi ada.
            if (!AuthRepository.isLoggedIn(this@MainActivity)) {
                startActivity(
                    Intent(this@MainActivity, LoginActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                finish()
                return@launch
            }

            // Tunda probe network — jangan langsung saat buka app supaya UI sempat muncul
            // dan tidak salah anggap expired hanya karena cache stale atau network flaky sesaat.
            delay(60_000)

            while (true) {
                if (!AuthRepository.isLoggedIn(this@MainActivity)) {
                    startActivity(
                        Intent(this@MainActivity, LoginActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                // Probe network dulu untuk update status akurat; isExpiredNow pakai hasil probe terbaru.
                AuthRepository.probeExpiredFromPlaylistUrl(this@MainActivity)

                if (AuthRepository.isExpiredNow(this@MainActivity)) {
                    startActivity(
                        Intent(this@MainActivity, ExpiredActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                if (AuthRepository.probeExpiredFromLoginIfNeeded(this@MainActivity)) {
                    startActivity(
                        Intent(this@MainActivity, ExpiredActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finish()
                    return@launch
                }

                delay(30_000)
            }
        }
    }

    private fun stopExpiryWatcher() {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = null
    }

    @OptIn(ExperimentalTvMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // installSplashScreen harus dipanggil SEBELUM super.onCreate().
        // setKeepOnScreenCondition menahan splash sampai UI Compose siap ditampilkan.
        var uiReadyForSplash = false
        val splashScreen = installSplashScreen()
        splashScreen.setKeepOnScreenCondition { !uiReadyForSplash }

        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (!AuthRepository.isLoggedIn(this)) {
            uiReadyForSplash = true
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        // Bersihkan flag expired stale yang mungkin tersimpan dari probe sebelumnya yang salah.
        // Status akurat akan di-probe ulang oleh ExpiryWatcher setelah 60 detik.
        AuthRepository.markNotExpiredServer(this)

        // Make status bar transparent with light icons (for dark theme)
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false // Light icons for dark theme
        }

        // Load saved channels
        ChannelRepository.loadChannels(this)

        val authPlaylistUrl = AuthRepository.getResolvedPlaylistUrl(this).trim()
        val loggedIn = AuthRepository.isLoggedIn(this)
        if (loggedIn && authPlaylistUrl.isNotBlank()) {
            // Hanya playlist akun — jangan campur playlist sampel 192.168… (banyak channel).
            ChannelRepository.addPlaylistUrl(this, authPlaylistUrl)
            ChannelRepository.removeDefaultSamplePlaylistForLoggedInUser(this)
        } else {
            ChannelRepository.ensureDefaultPlaylistUrl(this)
            if (authPlaylistUrl.isNotBlank()) {
                ChannelRepository.addPlaylistUrl(this, authPlaylistUrl)
            }
        }
        
        setContent {
            MQLTVTheme {
                // uiReady: false = loading screen statis, true = UI penuh
                var uiReady by remember { mutableStateOf(false) }

                LaunchedEffect(Unit) {
                    // Dismiss splash di frame pertama (loading screen sudah terrender)
                    uiReadyForSplash = true
                    // Biarkan loading screen tampil sebentar sebelum JIT compilation dimulai
                    kotlinx.coroutines.delay(300)
                    uiReady = true
                }

                if (!uiReady) {
                    // Loading screen STATIS — tidak ada elemen bergerak sehingga tidak terlihat "stuck"
                    // Spinner dihindari karena main thread akan blocked 6-7 detik saat JIT compile
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF0A1F3C)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(20.dp)
                        ) {
                            androidx.compose.foundation.Image(
                                painter = painterResource(id = R.drawable.splash_icon),
                                contentDescription = null,
                                modifier = Modifier.size(72.dp),
                                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color(0xFF4FC3F7))
                            )
                            Material3Text(
                                text = "MQLTV",
                                color = Color.White,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp
                            )
                            Material3Text(
                                text = "Memuat antarmuka...",
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 13.sp
                            )
                        }
                    }
                    return@MQLTVTheme
                }

                var selectedTab by remember { mutableStateOf(0) }
                var showExitDialog by remember { mutableStateOf(false) }
                val prefs = remember { getSharedPreferences(PREFS_VIDEO_SETTINGS, Context.MODE_PRIVATE) }
                var forceTvMode by remember { mutableStateOf(prefs.getBoolean(KEY_FORCE_TV_MODE, false)) }
                val actualTvDevice = (LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
                val isTvDevice = actualTvDevice || forceTvMode

                CompositionLocalProvider(LocalIsTvMode provides isTvDevice) {

                val performLogout = {
                    AuthRepository.logout(this@MainActivity)
                    ChannelRepository.clearPlaylistUrls(this@MainActivity)

                    android.widget.Toast.makeText(
                        this@MainActivity,
                        "Logged out",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()

                    startActivity(Intent(this@MainActivity, LoginActivity::class.java))
                    finish()
                }

                BackHandler(enabled = !showExitDialog) {
                    showExitDialog = true
                }

                if (showExitDialog) {
                    BackHandler {
                        showExitDialog = false
                    }

                    AlertDialog(
                        onDismissRequest = { showExitDialog = false },
                        title = { Material3Text("Keluar aplikasi?") },
                        text = { Material3Text("Tekan Keluar untuk menutup aplikasi.") },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showExitDialog = false
                                    this@MainActivity.finish()
                                }
                            ) {
                                Material3Text("Keluar")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showExitDialog = false }) {
                                Material3Text("Batal")
                            }
                        }
                    )
                }
                
                // Auto-refresh is handled by an Activity lifecycle job (see startPlaylistAutoRefresh).
                
                val content: @Composable () -> Unit = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(AppGlobalBackgroundBrush)
                    ) {
                        when (selectedTab) {
                            0 -> LiveChannelsScreen(
                                onChannelClick = { channel ->
                                    try {
                                        ChannelRepository.addToRecentlyWatched(this@MainActivity, channel.id)
                                        if (!isTvDevice) {
                                            startActivity(
                                                PortraitLiveGuideActivity.createIntent(this@MainActivity, channel.id)
                                            )
                                        } else {
                                            val prefs = getSharedPreferences("video_settings", android.content.Context.MODE_PRIVATE)
                                            val playerType = prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"
                                            val intent = when (playerType) {
                                                "VLC" -> Intent(this@MainActivity, PlayerActivityVLC::class.java)
                                                "Native" -> Intent(this@MainActivity, PlayerActivityNative::class.java)
                                                else -> Intent(this@MainActivity, PlayerActivityExo::class.java)
                                            }
                                            intent.putExtra("CHANNEL_ID", channel.id)
                                            startActivity(intent)
                                        }
                                    } catch (e: Exception) {
                                        android.util.Log.e("MainActivity", "Error starting PlayerActivity", e)
                                    }
                                }
                            )
                            1 -> MovieChannelsScreen(
                                onChannelClick = { channel ->
                                    try {
                                        ChannelRepository.addToRecentlyWatched(this@MainActivity, channel.id)
                                        if (!isTvDevice) {
                                            startActivity(
                                                PortraitLiveGuideActivity.createIntent(this@MainActivity, channel.id)
                                            )
                                        } else {
                                            val prefs = getSharedPreferences("video_settings", android.content.Context.MODE_PRIVATE)
                                            val playerType = prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"
                                            val intent = when (playerType) {
                                                "VLC" -> Intent(this@MainActivity, PlayerActivityVLC::class.java)
                                                "Native" -> Intent(this@MainActivity, PlayerActivityNative::class.java)
                                                else -> Intent(this@MainActivity, PlayerActivityExo::class.java)
                                            }
                                            intent.putExtra("CHANNEL_ID", channel.id)
                                            startActivity(intent)
                                        }
                                    } catch (e: Exception) {
                                        android.util.Log.e("MainActivity", "Error starting PlayerActivity", e)
                                    }
                                }
                            )
                            3 -> ProfileScreen(
                                onLogout = performLogout,
                            )
                            4 -> SettingsScreen(
                                onClearPlaylist = {
                                    ChannelRepository.clearAllChannels(this@MainActivity)
                                    android.widget.Toast.makeText(
                                        this@MainActivity,
                                        "Playlist cleared",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onLogout = {
                                    performLogout()
                                },
                                forceTvMode = forceTvMode,
                                onForceTvModeChanged = { enabled ->
                                    forceTvMode = enabled
                                    prefs.edit().putBoolean(KEY_FORCE_TV_MODE, enabled).apply()
                                },
                            )
                        }
                    }
                }

                if (isTvDevice) {
                    // TV: menu pindah ke kiri (kecil saat awal, lebar saat difokuskan)
                    val scope = rememberCoroutineScope()
                    var sidebarExpanded by remember { mutableStateOf(false) }
                    var collapseJob by remember { mutableStateOf<Job?>(null) }
                    val headerSearchFocusRequester = remember { FocusRequester() }
                    val headerRefreshFocusRequester = remember { FocusRequester() }
                    val headerFavoritesFocusRequester = remember { FocusRequester() }
                    val liveGridEntryFocusRequester = remember { FocusRequester() }
                    val sidebarWidth by animateDpAsState(
                        targetValue = if (sidebarExpanded) 220.dp else 72.dp,
                        animationSpec = tween(
                            durationMillis = 250,
                            easing = FastOutSlowInEasing
                        ),
                        label = "tvSidebarWidth"
                    )

                    fun requestExpand() {
                        collapseJob?.cancel()
                        sidebarExpanded = true
                    }

                    fun requestCollapseLater() {
                        collapseJob?.cancel()
                        collapseJob = scope.launch {
                            delay(250)
                            sidebarExpanded = false
                        }
                    }

                    // Konten pakai padding kiri = rail collapsed; sidebar di-overlay saat melebar
                    // supaya lebar grid (6 kolom) tidak ikut menyempit.
                    val tvCollapsedSidebarWidth = 72.dp
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(AppGlobalBackgroundBrush)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = tvCollapsedSidebarWidth)
                        ) {
                            when (selectedTab) {
                                0 -> LiveChannelsScreen(
                                    onChannelClick = { channel ->
                                        try {
                                            ChannelRepository.addToRecentlyWatched(this@MainActivity, channel.id)

                                            val prefs = getSharedPreferences("video_settings", android.content.Context.MODE_PRIVATE)
                                            val playerType = prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"

                                            val intent = when (playerType) {
                                                "VLC" -> Intent(this@MainActivity, PlayerActivityVLC::class.java)
                                                "Native" -> Intent(this@MainActivity, PlayerActivityNative::class.java)
                                                else -> Intent(this@MainActivity, PlayerActivityExo::class.java)
                                            }
                                            intent.putExtra("CHANNEL_ID", channel.id)
                                            startActivity(intent)
                                        } catch (e: Exception) {
                                            android.util.Log.e("MainActivity", "Error starting PlayerActivity", e)
                                        }
                                    },
                                    headerSearchFocusRequester = headerSearchFocusRequester,
                                    headerRefreshFocusRequester = headerRefreshFocusRequester,
                                    headerFavoritesFocusRequester = headerFavoritesFocusRequester,
                                    gridEntryFocusRequester = liveGridEntryFocusRequester,
                                )
                                1 -> MovieChannelsScreen(
                                    onChannelClick = { channel ->
                                        try {
                                            ChannelRepository.addToRecentlyWatched(this@MainActivity, channel.id)

                                            val prefs = getSharedPreferences("video_settings", android.content.Context.MODE_PRIVATE)
                                            val playerType = prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"

                                            val intent = when (playerType) {
                                                "VLC" -> Intent(this@MainActivity, PlayerActivityVLC::class.java)
                                                "Native" -> Intent(this@MainActivity, PlayerActivityNative::class.java)
                                                else -> Intent(this@MainActivity, PlayerActivityExo::class.java)
                                            }
                                            intent.putExtra("CHANNEL_ID", channel.id)
                                            startActivity(intent)
                                        } catch (e: Exception) {
                                            android.util.Log.e("MainActivity", "Error starting PlayerActivity", e)
                                        }
                                    },
                                    headerSearchFocusRequester = headerSearchFocusRequester,
                                    headerRefreshFocusRequester = headerRefreshFocusRequester,
                                    headerFavoritesFocusRequester = headerFavoritesFocusRequester,
                                    gridEntryFocusRequester = liveGridEntryFocusRequester,
                                )
                                3 -> ProfileScreen(
                                    onLogout = performLogout,
                                )
                                4 -> SettingsScreen(
                                    onClearPlaylist = {
                                        ChannelRepository.clearAllChannels(this@MainActivity)
                                        android.widget.Toast.makeText(
                                            this@MainActivity,
                                            "Playlist cleared",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    onLogout = {
                                        performLogout()
                                    },
                                    forceTvMode = forceTvMode,
                                    onForceTvModeChanged = { enabled ->
                                        forceTvMode = enabled
                                        prefs.edit().putBoolean(KEY_FORCE_TV_MODE, enabled).apply()
                                    },
                                )
                            }
                        }
                        val sidebarBrush = Brush.verticalGradient(
                            colors = listOf(
                                Color(0xF2161214), // Dark wine black
                                Color(0xF20F0D0E)  // Dark charcoal black
                            )
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxHeight()
                                .width(sidebarWidth)
                                .zIndex(1f)
                                .background(sidebarBrush)
                                .border(
                                    width = (0.5).dp,
                                    brush = Brush.verticalGradient(
                                        listOf(
                                            Color(0x26FFFFFF),
                                            Color(0x05FFFFFF)
                                        )
                                    ),
                                    shape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp)
                                )
                                .padding(vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Branded Header
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(72.dp)
                                    .padding(horizontal = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (sidebarWidth > 140.dp) {
                                    val headerAlpha by animateFloatAsState(
                                        targetValue = if (sidebarExpanded) 1f else 0f,
                                        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
                                        label = "sidebarHeaderAlpha"
                                    )
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                        modifier = Modifier.alpha(headerAlpha)
                                    ) {
                                        Material3Text(
                                            text = "MQLTV",
                                            color = Color(0xFFE50914),
                                            fontSize = 26.sp,
                                            fontWeight = FontWeight.Black,
                                            letterSpacing = 2.sp
                                        )
                                        Material3Text(
                                            text = "PREMIUM IPTV",
                                            color = Color(0xFF888888),
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 1.5.sp
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .background(Color(0x33E50914), RoundedCornerShape(8.dp))
                                            .border(1.dp, Color(0xFFE50914), RoundedCornerShape(8.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Material3Text(
                                            text = "M",
                                            color = Color(0xFFE50914),
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.Black
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            @Composable
                            fun TvMenuItem(
                                index: Int,
                                label: String,
                                icon: @Composable () -> Unit,
                                selected: Boolean,
                                onClick: () -> Unit
                            ) {
                                var focused by remember { mutableStateOf(false) }
                                val indicatorHeight by animateDpAsState(
                                    targetValue = if (selected) 20.dp else 0.dp,
                                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                                    label = "sidebarIndicatorHeight"
                                )
                                val itemScale by animateFloatAsState(
                                    targetValue = if (focused) 1.04f else 1.0f,
                                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                                    label = "sidebarItemScale"
                                )

                                val cardPaddingHorizontal = if (sidebarExpanded) 10.dp else 6.dp
                                val rowPaddingHorizontal = if (sidebarExpanded) 12.dp else 10.dp

                                fun activate() {
                                    onClick()
                                }
                                Material3Card(
                                    onClick = onClick,
                                    modifier = Modifier
                                        .padding(horizontal = cardPaddingHorizontal)
                                        .fillMaxWidth()
                                        .height(50.dp)
                                        .then(
                                            if (focused) Modifier.scale(itemScale) else Modifier
                                        )
                                        .onKeyEvent { event ->
                                            if (event.key == Key.DirectionRight) {
                                                if (selectedTab == 0 && event.type == KeyEventType.KeyDown) {
                                                    val ok = runCatching {
                                                        liveGridEntryFocusRequester.requestFocus()
                                                    }.isSuccess || runCatching {
                                                        headerSearchFocusRequester.requestFocus()
                                                    }.isSuccess
                                                    return@onKeyEvent ok
                                                }
                                                return@onKeyEvent false
                                            }
                                            if (event.type == KeyEventType.KeyUp &&
                                                (event.key == Key.DirectionCenter ||
                                                    event.key == Key.Enter ||
                                                    event.key == Key.NumPadEnter)
                                            ) {
                                                activate()
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                        .onFocusChanged {
                                            focused = it.isFocused
                                            if (it.isFocused) requestExpand() else requestCollapseLater()
                                        }
                                        .focusable(),
                                    colors = Material3CardDefaults.cardColors(
                                        containerColor = when {
                                            focused -> Color(0x1FFFFFFF)
                                            selected -> Color(0x12E50914)
                                            else -> Color.Transparent
                                        }
                                    ),
                                    border = if (focused) BorderStroke(1.dp, Color(0xFFE50914)) else null,
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = rowPaddingHorizontal),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = if (sidebarExpanded) Arrangement.Start else Arrangement.Center
                                    ) {
                                        // Left indicator pill (only drawn when selected to save space)
                                        if (selected) {
                                            Box(
                                                modifier = Modifier
                                                    .width(4.dp)
                                                    .height(indicatorHeight)
                                                    .background(Color(0xFFE50914), RoundedCornerShape(2.dp))
                                            )
                                            Spacer(modifier = Modifier.width(if (sidebarExpanded) 12.dp else 6.dp))
                                        }

                                        icon()

                                        if (sidebarWidth > 140.dp) {
                                            val textAlpha by animateFloatAsState(
                                                targetValue = if (sidebarExpanded) 1f else 0f,
                                                animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
                                                label = "sidebarTextAlpha"
                                            )
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Material3Text(
                                                text = label,
                                                color = if (selected || focused) Color.White else Color(0xFFAAAAAA),
                                                fontSize = 14.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.alpha(textAlpha)
                                            )
                                        }
                                    }
                                }
                            }

                            TvMenuItem(
                                index = 0,
                                label = "Live",
                                icon = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_live_tv),
                                        contentDescription = "Live",
                                        tint = if (selectedTab == 0) Color(0xFFE50914) else Color.White
                                    )
                                },
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 }
                            )
                            TvMenuItem(
                                index = 1,
                                label = "MOVIES",
                                icon = {
                                    Icon(
                                        Icons.Default.Movie,
                                        contentDescription = "MOVIES",
                                        tint = if (selectedTab == 1) Color(0xFFE50914) else Color.White
                                    )
                                },
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 }
                            )
                            TvMenuItem(
                                index = 2,
                                label = "Add",
                                icon = {
                                    Icon(
                                        Icons.Default.Add,
                                        contentDescription = "Add",
                                        tint = Color(0xFFE50914)
                                    )
                                },
                                selected = false,
                                onClick = {
                                    val intent = Intent(this@MainActivity, AddChannelActivity::class.java)
                                    startActivity(intent)
                                }
                            )

                            Spacer(modifier = Modifier.weight(1f))

                            TvMenuItem(
                                index = 3,
                                label = "Profile",
                                icon = {
                                    Icon(
                                        Icons.Default.AccountCircle,
                                        contentDescription = "Profile",
                                        tint = if (selectedTab == 3) Color(0xFFE50914) else Color.White
                                    )
                                },
                                selected = selectedTab == 3,
                                onClick = { selectedTab = 3 }
                            )
                            TvMenuItem(
                                index = 4,
                                label = "Settings",
                                icon = {
                                    Icon(
                                        Icons.Default.Settings,
                                        contentDescription = "Settings",
                                        tint = if (selectedTab == 4) Color(0xFFE50914) else Color.White
                                    )
                                },
                                selected = selectedTab == 4,
                                onClick = { selectedTab = 4 }
                            )
                        }
                    }
                } else {
                    // Phone/Tablet: menu tetap di bawah
                    Scaffold(
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        bottomBar = {
                            NavigationBar(
                                containerColor = Color(0xFF1A1A1A),
                                contentColor = Color.White
                            ) {
                                NavigationBarItem(
                                    icon = {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_live_tv),
                                            contentDescription = "Live",
                                            tint = if (selectedTab == 0) Color(0xFFE50914) else Color.Gray
                                        )
                                    },
                                    label = { Material3Text("Live", color = if (selectedTab == 0) Color(0xFFE50914) else Color.Gray) },
                                    selected = selectedTab == 0,
                                    onClick = { selectedTab = 0 }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Movie, contentDescription = "MOVIES", tint = if (selectedTab == 1) Color(0xFFE50914) else Color.Gray) },
                                    label = { Material3Text("MOVIES", color = if (selectedTab == 1) Color(0xFFE50914) else Color.Gray) },
                                    selected = selectedTab == 1,
                                    onClick = { selectedTab = 1 }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Add, contentDescription = "Add", tint = Color(0xFFE50914)) },
                                    label = { },
                                    selected = false,
                                    onClick = {
                                        val intent = Intent(this@MainActivity, AddChannelActivity::class.java)
                                        startActivity(intent)
                                    }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.AccountCircle, contentDescription = "Profile", tint = if (selectedTab == 3) Color(0xFFE50914) else Color.Gray) },
                                    label = { Material3Text("Profile", color = if (selectedTab == 3) Color(0xFFE50914) else Color.Gray) },
                                    selected = selectedTab == 3,
                                    onClick = { selectedTab = 3 }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Settings, contentDescription = "Settings", tint = if (selectedTab == 4) Color(0xFFE50914) else Color.Gray) },
                                    label = { Material3Text("Settings", color = if (selectedTab == 4) Color(0xFFE50914) else Color.Gray) },
                                    selected = selectedTab == 4,
                                    onClick = { selectedTab = 4 }
                                )
                            }
                        }
                    ) { paddingValues ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(paddingValues)
                        ) {
                            content()
                        }
                    }
                }

                }
            }
        }
    }
    
    override fun onUserLeaveHint() {
        com.sihiver.mqltv.tv.TvHomeRecommendations.syncForLauncherRefreshBlocking(applicationContext)
        super.onUserLeaveHint()
    }

    override fun onResume() {
        super.onResume()
        ChannelRepository.loadChannels(this)
        // Sinkron DRM dari playlist.json akun (M3U tidak membawa url_license)
        if (AuthRepository.isLoggedIn(this)) {
            lifecycleScope.launch {
                try {
                    ChannelRepository.syncAccountPlaylistJsonDrm(this@MainActivity)
                } catch (e: Exception) {
                    android.util.Log.w("MainActivity", "syncAccountPlaylistJsonDrm failed", e)
                }
            }
        }
        ChannelRepository.loadRecentlyWatched(this)
        com.sihiver.mqltv.tv.TvHomeRecommendations.syncAsync(this, activity = this)
        startExpiryWatcher()
        startPlaylistAutoRefresh()
    }

    override fun onPause() {
        super.onPause()
        stopExpiryWatcher()
        stopPlaylistAutoRefresh()
    }
}

@Composable
fun CenterMessage(message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppGlobalBackgroundBrush),
        contentAlignment = Alignment.Center
    ) {
        Material3Text(
            text = message,
            fontSize = 20.sp,
            color = Color.Gray
        )
    }
}

@Composable
fun ProfileScreen(
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
    val isTvMode = LocalIsTvMode.current

    val username = AuthRepository.getUsername(context)
    val expiresAtRaw = AuthRepository.getExpiresAtRaw(context)
    val serverBaseUrl = AuthRepository.getServerBaseUrl(context)
    val appKey = AuthRepository.getAppKey(context)

    val screenPadding = if (isTvMode) 40.dp else 20.dp
    val cardPadding = if (isTvMode) 32.dp else 18.dp
    val titleSize = if (isTvMode) 28.sp else 24.sp

    // InfoRow Helper inside scope
    @Composable
    fun InfoRow(icon: ImageVector, label: String, value: String) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0x0AFFFFFF), RoundedCornerShape(12.dp))
                .border(1.dp, Color(0x10FFFFFF), RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color(0xFFE50914),
                modifier = Modifier.size(24.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Material3Text(
                    text = label.uppercase(Locale.getDefault()),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF888888),
                    letterSpacing = 0.5.sp
                )
                Material3Text(
                    text = value.ifBlank { "-" },
                    fontSize = if (isTvMode) 16.sp else 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppGlobalBackgroundBrush)
            .padding(screenPadding),
        contentAlignment = Alignment.Center,
    ) {
        val isLandscape = isTvMode || LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

        Material3Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = if (isTvMode) 960.dp else 480.dp),
            colors = Material3CardDefaults.cardColors(
                containerColor = Color(0xCC181516), // Premium dark glassmorphism
            ),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, Color(0x1BFFFFFF)),
            elevation = Material3CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            if (isLandscape) {
                // TV & Landscape split-pane Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(cardPadding),
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left Pane: Identity and Action
                    Column(
                        modifier = Modifier
                            .weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (isTvMode) 90.dp else 76.dp)
                                .background(
                                    brush = Brush.radialGradient(
                                        colors = listOf(Color(0xFFE50914), Color(0x00E50914))
                                    ),
                                    shape = CircleShape
                                )
                                .border(2.dp, Color(0xFFE50914), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.AccountCircle,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(if (isTvMode) 60.dp else 50.dp)
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Material3Text(
                                text = "Akun MQLTV",
                                fontSize = titleSize,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            Material3Text(
                                text = "Premium Member",
                                fontSize = if (isTvMode) 14.sp else 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFE50914),
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        var buttonFocused by remember { mutableStateOf(false) }
                        val buttonScale by animateFloatAsState(
                            targetValue = if (buttonFocused) 1.03f else 1.0f,
                            label = "logoutBtnScale"
                        )

                        Material3Button(
                            onClick = onLogout,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (isTvMode) 50.dp else 44.dp)
                                .scale(buttonScale)
                                .onFocusChanged { buttonFocused = it.isFocused },
                            shape = RoundedCornerShape(10.dp),
                            colors = Material3ButtonDefaults.buttonColors(
                                containerColor = if (buttonFocused) Color(0xFFE50914) else Color(0x12E50914),
                                contentColor = Color.White,
                            ),
                            border = BorderStroke(1.2.dp, if (buttonFocused) Color.White else Color(0x33E50914)),
                        ) {
                            Material3Text(
                                text = "Keluar",
                                fontSize = if (isTvMode) 16.sp else 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    // Right Pane: Details
                    Column(
                        modifier = Modifier
                            .weight(1.3f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Material3Text(
                            text = "Informasi Akun",
                            fontSize = if (isTvMode) 20.sp else 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )

                        InfoRow(
                            icon = Icons.Default.Person,
                            label = "Username",
                            value = username
                        )

                        InfoRow(
                            icon = Icons.Default.Schedule,
                            label = "Masa Aktif",
                            value = expiresAtRaw
                        )

                        InfoRow(
                            icon = Icons.Default.Dns,
                            label = "Server Address",
                            value = serverBaseUrl
                        )

                        InfoRow(
                            icon = Icons.Default.VpnKey,
                            label = "Token Akses",
                            value = appKey
                        )
                    }
                }
            } else {
                // Mobile & Portrait vertical Column stack
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(cardPadding)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(70.dp)
                            .background(
                                brush = Brush.radialGradient(
                                    colors = listOf(Color(0xFFE50914), Color(0x00E50914))
                                ),
                                shape = CircleShape
                            )
                            .border(2.dp, Color(0xFFE50914), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.AccountCircle,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(46.dp)
                        )
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Material3Text(
                            text = "Akun MQLTV",
                            fontSize = titleSize,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Material3Text(
                            text = "Premium Member",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFE50914),
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    InfoRow(
                        icon = Icons.Default.Person,
                        label = "Username",
                        value = username
                    )

                    InfoRow(
                        icon = Icons.Default.Schedule,
                        label = "Masa Aktif",
                        value = expiresAtRaw
                    )

                    InfoRow(
                        icon = Icons.Default.Dns,
                        label = "Server Address",
                        value = serverBaseUrl
                    )

                    InfoRow(
                        icon = Icons.Default.VpnKey,
                        label = "Token Akses",
                        value = appKey
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    var buttonFocused by remember { mutableStateOf(false) }
                    val buttonScale by animateFloatAsState(
                        targetValue = if (buttonFocused) 1.03f else 1.0f,
                        label = "logoutBtnScale"
                    )

                    Material3Button(
                        onClick = onLogout,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .scale(buttonScale)
                            .onFocusChanged { buttonFocused = it.isFocused },
                        shape = RoundedCornerShape(10.dp),
                        colors = Material3ButtonDefaults.buttonColors(
                            containerColor = if (buttonFocused) Color(0xFFE50914) else Color(0x12E50914),
                            contentColor = Color.White,
                        ),
                        border = BorderStroke(1.2.dp, if (buttonFocused) Color.White else Color(0x33E50914)),
                    ) {
                        Material3Text(
                            text = "Keluar",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    onClearPlaylist: () -> Unit,
    onLogout: () -> Unit,
    forceTvMode: Boolean,
    onForceTvModeChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val isTv = LocalIsTvMode.current
    val prefs = context.getSharedPreferences(PREFS_VIDEO_SETTINGS, Context.MODE_PRIVATE)
    val settingsAccent = Color(0xFFFF7F3A)
    val settingsMuted = Color(0xFFD6E3FF)
    val settingsCardGlass = Color(0x9920437E)
    val settingsCardGlassFocused = Color(0xCC2A62B8)
    val settingsDialogBg = Color(0xE6123A79)

    @Composable
    fun FocusableSettingsCard(
        onActivate: () -> Unit,
        modifier: Modifier = Modifier,
        content: @Composable () -> Unit
    ) {
        var focused by remember { mutableStateOf(false) }
        Material3Card(
            onClick = onActivate,
            modifier = modifier
                .fillMaxWidth()
                .onKeyEvent { event ->
                    if (event.type == KeyEventType.KeyUp &&
                        (event.key == Key.DirectionCenter ||
                            event.key == Key.Enter ||
                            event.key == Key.NumPadEnter)
                    ) {
                        onActivate()
                        true
                    } else {
                        false
                    }
                }
                .onFocusChanged { focused = it.isFocused }
                .focusable(),
            shape = RoundedCornerShape(12.dp),
            colors = Material3CardDefaults.cardColors(
                containerColor = if (focused) settingsCardGlassFocused else settingsCardGlass
            ),
            border = if (focused) BorderStroke(2.dp, settingsAccent) else BorderStroke(1.dp, Color(0x662A4A86)),
            elevation = Material3CardDefaults.cardElevation(defaultElevation = 0.dp)
        ) {
            content()
        }
    }
    
    var showOrientationDialog by remember { mutableStateOf(false) }
    var showAccelerationDialog by remember { mutableStateOf(false) }
    var showAspectRatioDialog by remember { mutableStateOf(false) }
    var showPlayerDialog by remember { mutableStateOf(false) }
    var showIdleCloseDialog by remember { mutableStateOf(false) }
    
    val orientationOptions = listOf("Auto", "Portrait", "Landscape", "Sensor Landscape")
    val accelerationOptions = listOf("HW (Hardware)", "HW+ (Hardware+)", "SW (Software)")
    val aspectRatioOptions = listOf("Fit", "Fill", "Zoom", "16:9", "4:3")
    val playerOptions = listOf("ExoPlayer", "VLC", "Native")
    val idleCloseMinutesOptions = listOf(0, 1, 15, 30, 60, 120, 240, 480, 720)
    
    val currentOrientation = prefs.getString("orientation", "Sensor Landscape") ?: "Sensor Landscape"
    val currentAcceleration = prefs.getString("acceleration", "HW (Hardware)") ?: "HW (Hardware)"
    val currentAspectRatio = prefs.getString("aspect_ratio", "Fit") ?: "Fit"
    val currentPlayer = prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"
    val currentIdleCloseMinutes = run {
        val storedMinutes = prefs.getInt("idle_close_minutes", -1)
        if (storedMinutes >= 0) {
            storedMinutes
        } else {
            // Backward compat: old setting stored as hours.
            val hours = prefs.getInt("idle_close_hours", 0)
            (hours.coerceAtLeast(0)) * 60
        }
    }

    fun idleCloseLabel(minutes: Int): String {
        if (minutes <= 0) return "Off"
        return if (minutes < 60) {
            "$minutes Menit"
        } else {
            val hours = minutes / 60
            "$hours Jam"
        }
    }
    
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppGlobalBackgroundBrush)
            .statusBarsPadding()
            .padding(horizontal = if (isTv) 28.dp else 20.dp, vertical = if (isTv) 20.dp else 16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(if (isTv) 14.dp else 12.dp)
    ) {
        Material3Text(
            text = "Pengaturan",
            fontSize = if (isTv) 32.sp else 26.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        Material3Text(
            text = "Sesuaikan pemutar, tampilan, dan akun.",
            fontSize = if (isTv) 15.sp else 13.sp,
            color = settingsMuted,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        FocusableSettingsCard(
            onActivate = { onForceTvModeChanged(!forceTvMode) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTv) 20.dp else 16.dp, vertical = if (isTv) 18.dp else 16.dp)
            ) {
                Material3Text(
                    text = "Mode TV paksa (pratinjau)",
                    fontSize = if (isTv) 17.sp else 16.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
                Material3Text(
                    text = if (forceTvMode) "Aktif" else "Nonaktif",
                    fontSize = 14.sp,
                    color = settingsMuted,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        
        // Video Preferences Section
        Material3Text(
            text = "Preferensi video",
            fontSize = if (isTv) 20.sp else 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = settingsAccent,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
        )
        
        // Player Type Setting
        FocusableSettingsCard(
            onActivate = { showPlayerDialog = true }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTv) 20.dp else 16.dp, vertical = if (isTv) 18.dp else 16.dp)
            ) {
                Material3Text(
                    text = "Player",
                    fontSize = if (isTv) 17.sp else 16.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
                Material3Text(
                    text = currentPlayer,
                    fontSize = 14.sp,
                    color = settingsMuted,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        
        // Orientation Setting
        FocusableSettingsCard(
            onActivate = { showOrientationDialog = true }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTv) 20.dp else 16.dp, vertical = if (isTv) 18.dp else 16.dp)
            ) {
                Material3Text(
                    text = "Orientasi layar",
                    fontSize = if (isTv) 17.sp else 16.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
                Material3Text(
                    text = currentOrientation,
                    fontSize = 14.sp,
                    color = settingsMuted,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        
        // Acceleration Mode Setting
        FocusableSettingsCard(
            onActivate = { showAccelerationDialog = true }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTv) 20.dp else 16.dp, vertical = if (isTv) 18.dp else 16.dp)
            ) {
                Material3Text(
                    text = "Mode akselerasi",
                    fontSize = if (isTv) 17.sp else 16.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
                Material3Text(
                    text = currentAcceleration,
                    fontSize = 14.sp,
                    color = settingsMuted,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        
        // Aspect Ratio Setting
        FocusableSettingsCard(
            onActivate = { showAspectRatioDialog = true }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTv) 20.dp else 16.dp, vertical = if (isTv) 18.dp else 16.dp)
            ) {
                Material3Text(
                    text = "Rasio aspek",
                    fontSize = if (isTv) 17.sp else 16.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
                Material3Text(
                    text = currentAspectRatio,
                    fontSize = 14.sp,
                    color = settingsMuted,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

        // Idle Auto Close Player
        FocusableSettingsCard(
            onActivate = { showIdleCloseDialog = true }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTv) 20.dp else 16.dp, vertical = if (isTv) 18.dp else 16.dp)
            ) {
                Material3Text(
                    text = "Tutup player otomatis",
                    fontSize = if (isTv) 17.sp else 16.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
                Material3Text(
                    text = "Jika tidak ada interaksi: ${idleCloseLabel(currentIdleCloseMinutes)}",
                    fontSize = 14.sp,
                    color = settingsMuted,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        
        // Playlist Section
        Material3Text(
            text = "Daftar putar",
            fontSize = if (isTv) 20.sp else 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = settingsAccent,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
        )
        
        FocusableSettingsCard(
            onActivate = { onClearPlaylist() }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTv) 20.dp else 16.dp, vertical = if (isTv) 18.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Material3Text(
                    text = "Hapus playlist",
                    fontSize = if (isTv) 17.sp else 16.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Material3Text(
                    text = "›",
                    fontSize = 24.sp,
                    color = settingsAccent
                )
            }
        }

        // Account Section
        Material3Text(
            text = "Akun",
            fontSize = if (isTv) 20.sp else 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = settingsAccent,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
        )

        FocusableSettingsCard(
            onActivate = { onLogout() }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTv) 20.dp else 16.dp, vertical = if (isTv) 18.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Material3Text(
                    text = "Keluar",
                    fontSize = if (isTv) 17.sp else 16.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Material3Text(
                    text = "›",
                    fontSize = 24.sp,
                    color = settingsAccent
                )
            }
        }
    }
    
    // Orientation Dialog
    if (showOrientationDialog) {
        AlertDialog(
            onDismissRequest = { showOrientationDialog = false },
            title = { Material3Text("Pilih Orientasi Layar", color = Color.White) },
            text = {
                Column {
                    orientationOptions.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    prefs.edit().putString("orientation", option).apply()
                                    showOrientationDialog = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = option == currentOrientation,
                                onClick = {
                                    prefs.edit().putString("orientation", option).apply()
                                    showOrientationDialog = false
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = settingsAccent,
                                    unselectedColor = settingsMuted
                                )
                            )
                            Material3Text(
                                text = option,
                                color = Color.White,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showOrientationDialog = false }) {
                    Material3Text("Tutup", color = settingsAccent)
                }
            },
            containerColor = settingsDialogBg
        )
    }
    
    // Acceleration Dialog
    if (showAccelerationDialog) {
        AlertDialog(
            onDismissRequest = { showAccelerationDialog = false },
            title = { Material3Text("Pilih Mode Akselerasi", color = Color.White) },
            text = {
                Column {
                    accelerationOptions.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    prefs.edit().putString("acceleration", option).apply()
                                    showAccelerationDialog = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = option == currentAcceleration,
                                onClick = {
                                    prefs.edit().putString("acceleration", option).apply()
                                    showAccelerationDialog = false
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = settingsAccent,
                                    unselectedColor = settingsMuted
                                )
                            )
                            Material3Text(
                                text = option,
                                color = Color.White,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAccelerationDialog = false }) {
                    Material3Text("Tutup", color = settingsAccent)
                }
            },
            containerColor = settingsDialogBg
        )
    }
    
    // Aspect Ratio Dialog
    if (showAspectRatioDialog) {
        AlertDialog(
            onDismissRequest = { showAspectRatioDialog = false },
            title = { Material3Text("Pilih Rasio Aspek", color = Color.White) },
            text = {
                Column {
                    aspectRatioOptions.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    prefs.edit().putString("aspect_ratio", option).apply()
                                    showAspectRatioDialog = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = option == currentAspectRatio,
                                onClick = {
                                    prefs.edit().putString("aspect_ratio", option).apply()
                                    showAspectRatioDialog = false
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = settingsAccent,
                                    unselectedColor = settingsMuted
                                )
                            )
                            Material3Text(
                                text = option,
                                color = Color.White,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAspectRatioDialog = false }) {
                    Material3Text("Tutup", color = settingsAccent)
                }
            },
            containerColor = settingsDialogBg
        )
    }
    
    // Player Selection Dialog
    if (showPlayerDialog) {
        AlertDialog(
            onDismissRequest = { showPlayerDialog = false },
            title = { Material3Text("Pilih Player", color = Color.White) },
            text = {
                Column {
                    playerOptions.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    prefs.edit().putString("player_type", option).apply()
                                    showPlayerDialog = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = option == currentPlayer,
                                onClick = {
                                    prefs.edit().putString("player_type", option).apply()
                                    showPlayerDialog = false
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = settingsAccent,
                                    unselectedColor = settingsMuted
                                )
                            )
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Material3Text(
                                    text = option,
                                    color = Color.White
                                )
                                Material3Text(
                                    text = when (option) {
                                        "VLC" -> "Lebih stabil untuk 1080p"
                                        "Native" -> "Android native VideoView"
                                        else -> "Default player"
                                    },
                                    color = settingsMuted,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPlayerDialog = false }) {
                    Material3Text("Tutup", color = settingsAccent)
                }
            },
            containerColor = settingsDialogBg
        )
    }

    // Idle Auto Close Dialog
    if (showIdleCloseDialog) {
        AlertDialog(
            onDismissRequest = { showIdleCloseDialog = false },
            title = { Material3Text("Auto Close Player", color = Color.White) },
            text = {
                Column {
                    idleCloseMinutesOptions.forEach { minutes ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    prefs.edit().putInt("idle_close_minutes", minutes).apply()
                                    showIdleCloseDialog = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = minutes == currentIdleCloseMinutes,
                                onClick = {
                                    prefs.edit().putInt("idle_close_minutes", minutes).apply()
                                    showIdleCloseDialog = false
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = settingsAccent,
                                    unselectedColor = settingsMuted
                                )
                            )
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Material3Text(
                                    text = idleCloseLabel(minutes),
                                    color = Color.White
                                )
                                if (minutes <= 0) {
                                    Material3Text(
                                        text = "Tidak otomatis menutup player",
                                        color = settingsMuted,
                                        fontSize = 12.sp
                                    )
                                } else {
                                    val label = if (minutes < 60) {
                                        "$minutes menit"
                                    } else {
                                        "${minutes / 60} jam"
                                    }
                                    Material3Text(
                                        text = "Menutup player setelah $label tanpa interaksi",
                                        color = settingsMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showIdleCloseDialog = false }) {
                    Material3Text("Tutup", color = settingsAccent)
                }
            },
            containerColor = settingsDialogBg
        )
    }
}

@Composable
fun LiveChannelsScreen(
    onChannelClick: (Channel) -> Unit,
    headerSearchFocusRequester: FocusRequester? = null,
    headerRefreshFocusRequester: FocusRequester? = null,
    headerFavoritesFocusRequester: FocusRequester? = null,
    gridEntryFocusRequester: FocusRequester? = null,
) {
    val context = LocalContext.current
    var channels by remember { mutableStateOf(ChannelRepository.getAllChannels()) }
    val channelsRevision by ChannelRepository.channelsRevision.collectAsState(initial = 0)
    var refreshKey by remember { mutableStateOf(0) }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(refreshKey, channelsRevision) {
        ChannelRepository.loadChannels(context)
        ChannelRepository.loadRecentlyWatched(context)
        ChannelRepository.loadFavorites(context)
        channels = ChannelRepository.getAllChannels()
    }

    LiveStyleCategoryGridScreen(
        channelPool = channels,
        reloadGeneration = refreshKey,
        channelsRevision = channelsRevision,
        onPlaylistRefreshFinished = { refreshKey++ },
        onChannelClick = onChannelClick,
        headerSearchFocusRequester = headerSearchFocusRequester,
        headerRefreshFocusRequester = headerRefreshFocusRequester,
        headerFavoritesFocusRequester = headerFavoritesFocusRequester,
        gridEntryFocusRequester = gridEntryFocusRequester,
        singleSectionTitle = null,
    )
}

@Composable
@Suppress("UNUSED_PARAMETER")
private fun LiveStyleCategoryGridScreen(
    channelPool: List<Channel>,
    reloadGeneration: Int,
    channelsRevision: Int,
    onPlaylistRefreshFinished: () -> Unit,
    onChannelClick: (Channel) -> Unit,
    headerSearchFocusRequester: FocusRequester? = null,
    headerRefreshFocusRequester: FocusRequester? = null,
    headerFavoritesFocusRequester: FocusRequester? = null,
    gridEntryFocusRequester: FocusRequester? = null,
    /** Jika diisi (mis. "Movie"): tanpa bar tab, hanya label + grid penuh dari [channelPool]. */
    singleSectionTitle: String? = null,
) {
    val context = LocalContext.current
    var showSearchDialog by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showSearchResults by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var searchResultsTitle by remember { mutableStateOf("Search") }
    val isTv = LocalIsTvMode.current
    val density = LocalDensity.current
    val tabRowScrollState = rememberScrollState()
    val gridFirstItemFocusRequester = remember { FocusRequester() }
    val sidebarGridEntryFocusRequester = gridEntryFocusRequester ?: remember { FocusRequester() }
    var initialFocusRequested by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf("ALL_CHANNELS") }
    var lastFocusedChannelId by remember { mutableStateOf<Int?>(null) }

    // Manual refresh state (refresh button next to search)
    var isRefreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val searchActionFocusRequester = headerSearchFocusRequester ?: remember { FocusRequester() }
    val refreshActionFocusRequester = headerRefreshFocusRequester ?: remember { FocusRequester() }
    var isSearchFocused by remember { mutableStateOf(false) }
    var isRefreshFocused by remember { mutableStateOf(false) }

    LaunchedEffect(reloadGeneration, channelsRevision) {
        if (singleSectionTitle != null) return@LaunchedEffect
        val pending = ChannelRepository.peekPendingLiveGridCategoryTab(context)
        if (pending != null) {
            val keys = ChannelRepository.getLiveScreenCategoryTabKeys()
            val resolved = keys.find { it.equals(pending, ignoreCase = true) }
            if (resolved != null) {
                selectedCategory = resolved
                ChannelRepository.clearPendingLiveGridCategoryTab(context)
            }
        }
    }

    val categoryTabs = remember(channelPool, singleSectionTitle) {
        if (singleSectionTitle != null) emptyList()
        else ChannelRepository.getLiveScreenCategoryTabKeys()
    }

    val filteredChannels = remember(channelPool, selectedCategory, singleSectionTitle) {
        if (singleSectionTitle != null) {
            ChannelRepository.sortLiveChannelsLocalSportsFirst(channelPool)
        } else if (selectedCategory == "ALL_CHANNELS") {
            ChannelRepository.sortLiveChannelsLocalSportsFirst(channelPool)
        } else {
            channelPool.filter { it.category.trim().equals(selectedCategory, ignoreCase = true) }
        }
    }
    val firstFilteredChannelId = filteredChannels.firstOrNull()?.id
    val sidebarEntryTargetId = lastFocusedChannelId ?: firstFilteredChannelId
    val tabToGridFocusRequester =
        if (isTv && firstFilteredChannelId != null && sidebarEntryTargetId == firstFilteredChannelId) {
            sidebarGridEntryFocusRequester
        } else {
            gridFirstItemFocusRequester
        }

    // FocusRequester per kategori dijaga stabil (tidak di-reset tiap refresh daftar tab).
    val tabFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    for (category in categoryTabs) {
        if (!tabFocusRequesters.containsKey(category)) {
            tabFocusRequesters[category] = FocusRequester()
        }
    }
    // Baca selectedCategory saat dipanggil — fokus+scroll ke tab yang sedang aktif (filter).
    // Dipakai dari baris pertama grid (UP) dan dari header (DOWN); hindari traversal spasial yang salah.
    val focusSelectedCategoryTabAndScroll: () -> Unit = {
        val fr = tabFocusRequesters[selectedCategory]
            ?: categoryTabs.firstOrNull()?.let { tabFocusRequesters[it] }
        if (fr != null) {
            runCatching { fr.requestFocus() }
        }
        scope.launch {
            kotlinx.coroutines.delay(48)
            val idx = categoryTabs.indexOf(selectedCategory).coerceAtLeast(0)
            val stridePx = with(density) { 132.dp.roundToPx() }
            val target = (idx * stridePx).coerceIn(0, tabRowScrollState.maxValue)
            tabRowScrollState.animateScrollTo(target)
        }
    }

    val navigateUpFromFirstGridRow: () -> Unit =
        if (singleSectionTitle != null) {
            { runCatching { searchActionFocusRequester.requestFocus() } }
        } else {
            focusSelectedCategoryTabAndScroll
        }

    val tvNavigateDownFromHeader: () -> Unit = {
        if (singleSectionTitle != null) {
            runCatching { tabToGridFocusRequester.requestFocus() }
        } else {
            focusSelectedCategoryTabAndScroll()
        }
    }

    val playFromLiveGrid: (Channel) -> Unit = { ch ->
        if (singleSectionTitle != null) {
            ChannelRepository.setLastLiveGridTabWhenOpeningPlayer(context, "ALL_CHANNELS")
        } else {
            ChannelRepository.setLastLiveGridTabWhenOpeningPlayer(context, selectedCategory)
        }
        onChannelClick(ch)
    }

    if (showSearchResults) {
        FullChannelListScreen(
            title = searchResultsTitle,
            channels = searchResults,
            onChannelClick = playFromLiveGrid,
            onBack = { showSearchResults = false }
        )
        return
    }
    
    if (showSearchDialog) {
        AlertDialog(
            onDismissRequest = { showSearchDialog = false },
            title = { Material3Text(text = "Cari Channel", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Material3Text(
                        text = "Ketik nama channel, lalu tekan OK.",
                        color = Color.Gray,
                        fontSize = 13.sp
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        label = { androidx.compose.material3.Text("Nama channel") },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Search
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onSearch = {
                                val q = searchQuery.trim()
                                val results = if (q.isBlank()) emptyList() else channelPool.filter {
                                    it.name.contains(q, ignoreCase = true)
                                }
                                searchResults = results
                                searchResultsTitle = if (q.isBlank()) "Search" else "Search: $q"
                                showSearchDialog = false
                                showSearchResults = true
                            }
                        )
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val q = searchQuery.trim()
                        val results = if (q.isBlank()) emptyList() else channelPool.filter {
                            it.name.contains(q, ignoreCase = true)
                        }
                        searchResults = results
                        searchResultsTitle = if (q.isBlank()) "Search" else "Search: $q"
                        showSearchDialog = false
                        showSearchResults = true
                    }
                ) {
                    Material3Text("OK", color = Color(0xFF00BCD4))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSearchDialog = false }) {
                    Material3Text("Batal", color = Color.Gray)
                }
            },
            containerColor = Color(0xFF1E1E1E)
        )
    }
    
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppGlobalBackgroundBrush)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Material3Text(
                text = "MQL TV",
                fontSize = if (isTv) 32.sp else 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isTv) 44.dp else 36.dp)
                        .clip(CircleShape)
                        .background(if (isSearchFocused) Color(0x33FFFFFF) else Color.Transparent)
                        .focusRequester(searchActionFocusRequester)
                        .onFocusChanged { isSearchFocused = it.isFocused }
                        .onTvHeaderNavigateDownToActiveTab(isTv, tvNavigateDownFromHeader)
                        .focusable()
                        .focusProperties {
                            right = refreshActionFocusRequester
                        }
                        .onKeyEvent { event ->
                            if (!isTv || event.type != KeyEventType.KeyUp) return@onKeyEvent false
                            when (event.key) {
                                Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                                    showSearchDialog = true
                                    true
                                }
                                else -> false
                            }
                        }
                        .clickable { showSearchDialog = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(if (isTv) 44.dp else 36.dp)
                        .clip(CircleShape)
                        .background(if (isRefreshFocused) Color(0x33FFFFFF) else Color.Transparent)
                        .focusRequester(refreshActionFocusRequester)
                        .onFocusChanged { isRefreshFocused = it.isFocused }
                        .onTvHeaderNavigateDownToActiveTab(isTv, tvNavigateDownFromHeader)
                        .focusable()
                        .focusProperties {
                            left = searchActionFocusRequester
                        }
                        .onKeyEvent { event ->
                            if (!isTv || event.type != KeyEventType.KeyUp) return@onKeyEvent false
                            when (event.key) {
                                Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                                    if (isRefreshing) return@onKeyEvent true
                                    isRefreshing = true
                                    scope.launch {
                                        try {
                                            ChannelRepository.syncAllPlaylistsFromServer(
                                                context,
                                                forceFullFetch = true,
                                            )
                                            onPlaylistRefreshFinished()
                                        } finally {
                                            isRefreshing = false
                                        }
                                    }
                                    true
                                }
                                else -> false
                            }
                        }
                        .clickable {
                            if (isRefreshing) return@clickable
                            isRefreshing = true
                            scope.launch {
                                try {
                                    ChannelRepository.syncAllPlaylistsFromServer(
                                        context,
                                        forceFullFetch = true,
                                    )
                                    onPlaylistRefreshFinished()
                                } finally {
                                    isRefreshing = false
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

            }
        }

        when {
            singleSectionTitle != null -> {
                Material3Text(
                    text = singleSectionTitle,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    fontSize = if (isTv) 22.sp else 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
            isTv -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(tabRowScrollState)
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    categoryTabs.forEach { category ->
                        val tabFr = tabFocusRequesters.getValue(category)
                        LiveCategoryChip(
                            text = formatLiveCategoryTabLabel(category),
                            selected = selectedCategory == category,
                            onClick = { selectedCategory = category },
                            onFocusSelect = { selectedCategory = category },
                            focusRequester = tabFr,
                            focusUp = searchActionFocusRequester,
                            focusDown = if (filteredChannels.isNotEmpty()) {
                                tabToGridFocusRequester
                            } else {
                                null
                            },
                            isTv = true,
                        )
                    }
                }
            }
            else -> {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(categoryTabs) { _, category ->
                        LiveCategoryChip(
                            text = formatLiveCategoryTabLabel(category),
                            selected = selectedCategory == category,
                            onClick = { selectedCategory = category },
                            isTv = false,
                        )
                    }
                }
            }
        }

        val gridColumns = if (isTv) 6 else 3
        LazyVerticalGrid(
            columns = if (isTv) GridCells.Fixed(6) else GridCells.Fixed(3),
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp)
        ) {
            gridItemsIndexed(filteredChannels) { index, channel ->
                val isFirstGridRow = index < gridColumns
                val shouldAttachSidebarEntryRequester = isTv &&
                    sidebarEntryTargetId != null &&
                    channel.id == sidebarEntryTargetId
                val shouldAttachFirstItemRequester = isTv &&
                    index == 0 &&
                    (!shouldAttachSidebarEntryRequester || tabToGridFocusRequester === gridFirstItemFocusRequester)
                LiveChannelGridCard(
                    channel = channel,
                    channelNumber = index + 1,
                    modifier = Modifier
                        .then(
                            // Selalu pasang requester di sel pertama selama grid ada isi — jika tidak,
                            // focusDown dari tab mengarah ke requester yang tidak pernah di-attach (crash).
                            if (shouldAttachFirstItemRequester) {
                                Modifier.focusRequester(gridFirstItemFocusRequester)
                            } else {
                                Modifier
                            }
                        )
                        .then(
                            if (shouldAttachSidebarEntryRequester) {
                                Modifier.focusRequester(sidebarGridEntryFocusRequester)
                            } else {
                                Modifier
                            }
                        ),
                    onClick = playFromLiveGrid,
                    onNavigateUpFromFirstRow = if (isTv) navigateUpFromFirstGridRow else null,
                    isFirstGridRow = isFirstGridRow,
                    onFocused = {
                        lastFocusedChannelId = channel.id
                    },
                )
            }
        }
    }

    LaunchedEffect(isTv, filteredChannels.size, singleSectionTitle) {
        if (isTv && filteredChannels.isNotEmpty() && !initialFocusRequested) {
            runCatching { tabToGridFocusRequester.requestFocus() }
            initialFocusRequested = true
        }
    }
}

@Composable
private fun LiveCategoryChip(
    text: String,
    /** Tab aktif = filter yang dipakai (tetap terlihat saat fokus di grid). */
    selected: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    focusUp: FocusRequester? = null,
    focusDown: FocusRequester? = null,
    /** TV: panggil saat chip mendapat fokus (D-pad) agar filter/grid ikut tab yang difokus. */
    onFocusSelect: (() -> Unit)? = null,
    isTv: Boolean = false,
) {
    var isFocused by remember { mutableStateOf(false) }
    val accent = Color(0xFFFF7F3A)
    val chipBg = Color(0xFF17336A)
    val shape = RoundedCornerShape(10.dp)
    Surface(
        onClick = onClick,
        modifier = Modifier
            .height(40.dp)
            .defaultMinSize(minWidth = 110.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { state ->
                isFocused = state.isFocused
                if (isTv && state.isFocused) {
                    onFocusSelect?.invoke()
                }
            }
            // Jangan pakai focusProperties up/down ke FocusRequester: grid lazy bisa belum attach → crash focusSearch.
            .onPreviewKeyEvent { event ->
                if (!isTv) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> {
                        val target = focusDown ?: return@onPreviewKeyEvent false
                        when (event.type) {
                            KeyEventType.KeyDown -> {
                                runCatching { target.requestFocus() }
                                true
                            }
                            KeyEventType.KeyUp -> true
                            else -> false
                        }
                    }
                    Key.DirectionUp -> {
                        val target = focusUp ?: return@onPreviewKeyEvent false
                        when (event.type) {
                            KeyEventType.KeyDown -> {
                                runCatching { target.requestFocus() }
                                true
                            }
                            KeyEventType.KeyUp -> true
                            else -> false
                        }
                    }
                    else -> false
                }
            }
            .focusable()
            .then(
                if (isTv && isFocused) {
                    Modifier.border(width = 2.dp, color = accent, shape = shape)
                } else {
                    Modifier
                }
            ),
        shape = shape,
        color = chipBg,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Material3Text(
                text = text,
                color = if (selected) accent else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 13.sp,
                    textDecoration = if (selected) TextDecoration.Underline else TextDecoration.None,
                    platformStyle = PlatformTextStyle(
                        includeFontPadding = false,
                    ),
                    lineHeightStyle = LineHeightStyle(
                        alignment = LineHeightStyle.Alignment.Center,
                        trim = LineHeightStyle.Trim.Both,
                    ),
                ),
            )
        }
    }
}

/** TV: DPAD bawah dari header — paksa ke tab sesuai kategori aktif (bukan tab pertama di viewport). */
private fun Modifier.onTvHeaderNavigateDownToActiveTab(
    isTv: Boolean,
    onNavigateDown: () -> Unit,
): Modifier {
    if (!isTv) return this
    return this.onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionDown) return@onPreviewKeyEvent false
        when (event.type) {
            KeyEventType.KeyDown -> {
                onNavigateDown()
                true
            }
            KeyEventType.KeyUp -> true
            else -> false
        }
    }
}

private fun formatLiveCategoryTabLabel(rawCategory: String): String {
    if (rawCategory == "ALL_CHANNELS") return "All Channels"

    val normalized = rawCategory
        .trim()
        .replace("_", " ")
        .replace("-", " ")
        .replace(Regex("\\s+"), " ")

    val lower = normalized.lowercase(Locale.getDefault())
    return when (lower) {
        "kids" -> "Kids"
        "knowledge" -> "Knowledge"
        "local" -> "Local"
        "religious" -> "Religious"
        "news" -> "News"
        "sports" -> "Sports"
        "entertainment" -> "Entertainment"
        "event" -> "Event"
        else -> normalized.split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
                }
            }
    }
}

@Composable
private fun LiveChannelGridCard(
    channel: Channel,
    channelNumber: Int,
    onClick: (Channel) -> Unit,
    modifier: Modifier = Modifier,
    /** TV: DPAD atas dari baris pertama — fokus + scroll ke tab kategori aktif (telan KeyDown/KeyUp agar tidak lompat acak). */
    onNavigateUpFromFirstRow: (() -> Unit)? = null,
    isFirstGridRow: Boolean = false,
    onFocused: (() -> Unit)? = null,
) {
    var isFocused by remember { mutableStateOf(false) }
    val isTv = LocalIsTvMode.current
    val context = LocalContext.current

    Material3Card(
        onClick = { onClick(channel) },
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) {
                    onFocused?.invoke()
                }
            }
            .onPreviewKeyEvent { event ->
                if (!isTv || !isFirstGridRow || onNavigateUpFromFirstRow == null) {
                    return@onPreviewKeyEvent false
                }
                if (event.key != Key.DirectionUp) return@onPreviewKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        onNavigateUpFromFirstRow()
                        true
                    }
                    KeyEventType.KeyUp -> true
                    else -> false
                }
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> {
                        onClick(channel)
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
        shape = RoundedCornerShape(10.dp),
        colors = Material3CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
        border = BorderStroke(
            width = if (isFocused) 2.5.dp else 1.dp,
            color = if (isFocused) Color(0xFFE31A2F) else Color(0xFF2A4A86)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(0.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
                    .background(Color.White)
                    .padding(10.dp),
                contentAlignment = Alignment.Center
            ) {
                if (channel.logo.isNotBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(channel.logo)
                            .crossfade(true)
                            .allowHardware(!isTv)
                            .build(),
                        contentDescription = channel.name,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Material3Text(
                        text = channel.name.take(5).uppercase(),
                        color = Color(0xFF123067),
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTv) 44.dp else 40.dp)
                    .background(if (isFocused) Color(0xFFE31A2F) else Color(0xBF50535A))
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Material3Text(
                    text = channel.name.ifBlank { "Channel $channelNumber" },
                    color = Color.White,
                    fontSize = if (isTv) 14.sp else 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun MovieChannelsScreen(
    onChannelClick: (Channel) -> Unit,
    headerSearchFocusRequester: FocusRequester? = null,
    headerRefreshFocusRequester: FocusRequester? = null,
    headerFavoritesFocusRequester: FocusRequester? = null,
    gridEntryFocusRequester: FocusRequester? = null,
) {
    val context = LocalContext.current
    var channels by remember { mutableStateOf(ChannelRepository.getAllChannels()) }
    val channelsRevision by ChannelRepository.channelsRevision.collectAsState(initial = 0)
    var refreshKey by remember { mutableStateOf(0) }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(refreshKey, channelsRevision) {
        ChannelRepository.loadChannels(context)
        ChannelRepository.loadRecentlyWatched(context)
        ChannelRepository.loadFavorites(context)
        channels = ChannelRepository.getAllChannels()
    }

    val moviePool = remember(channels) {
        channels.filter { it.category.contains("movie", ignoreCase = true) }
    }

    LiveStyleCategoryGridScreen(
        channelPool = moviePool,
        reloadGeneration = refreshKey,
        channelsRevision = channelsRevision,
        onPlaylistRefreshFinished = { refreshKey++ },
        onChannelClick = onChannelClick,
        headerSearchFocusRequester = headerSearchFocusRequester,
        headerRefreshFocusRequester = headerRefreshFocusRequester,
        headerFavoritesFocusRequester = headerFavoritesFocusRequester,
        gridEntryFocusRequester = gridEntryFocusRequester,
        singleSectionTitle = "Movie",
    )
}

@Composable
fun FullChannelListScreen(
    title: String,
    channels: List<Channel>,
    onChannelClick: (Channel) -> Unit,
    onBack: () -> Unit
) {
    val isTv = LocalIsTvMode.current
    val gridColumns = if (isTv) 6 else 3
    val subtitleMuted = Color(0xFFD6E3FF)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppGlobalBackgroundBrush)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Material3Text(
                text = "‹",
                fontSize = if (isTv) 36.sp else 32.sp,
                color = Color.White,
                modifier = Modifier
                    .clickable { onBack() }
                    .padding(end = 12.dp)
            )
            Column {
                Material3Text(
                    text = title,
                    fontSize = if (isTv) 28.sp else 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Material3Text(
                    text = "${channels.size} channel",
                    fontSize = 14.sp,
                    color = subtitleMuted
                )
            }
        }

        LazyVerticalGrid(
            columns = if (isTv) GridCells.Fixed(6) else GridCells.Fixed(3),
            modifier = Modifier
                .fillMaxSize()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp)
        ) {
            gridItemsIndexed(channels) { index, channel ->
                val isFirstGridRow = index < gridColumns
                LiveChannelGridCard(
                    channel = channel,
                    channelNumber = index + 1,
                    onClick = onChannelClick,
                    onNavigateUpFromFirstRow = null,
                    isFirstGridRow = isFirstGridRow,
                )
            }
        }
    }
}

@Composable
fun ChannelListItem(channel: Channel, onClick: (Channel) -> Unit) {
    val isTv = LocalIsTvMode.current
    val context = LocalContext.current

    Material3Card(
        onClick = { onClick(channel) },
        modifier = Modifier.fillMaxWidth(),
        colors = Material3CardDefaults.cardColors(
            containerColor = Color(0xFF1E1E1E)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Logo or icon
            if (channel.logo.isNotEmpty()) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(channel.logo)
                        .crossfade(true)
                        .allowHardware(!isTv)
                        .build(),
                    contentDescription = channel.name,
                    modifier = Modifier
                        .size(60.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1565C0)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }
            
            Spacer(modifier = Modifier.width(12.dp))
            
            // Channel info
            Column(modifier = Modifier.weight(1f)) {
                Material3Text(
                    text = channel.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                if (channel.category.isNotEmpty()) {
                    Material3Text(
                        text = channel.category,
                        fontSize = 14.sp,
                        color = Color.Gray
                    )
                }
            }
            
            // Arrow
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = "Play",
                tint = Color(0xFF2196F3),
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
fun ChannelCardCompact(
    channel: Channel,
    onClick: (Channel) -> Unit,
    modifier: Modifier = Modifier,
    onFavoriteClick: () -> Unit = {},
    isFavorite: Boolean = false
) {
    var isFocused by remember { mutableStateOf(false) }
    val isTv = LocalIsTvMode.current
    val context = LocalContext.current
    val cardWidth = if (isTv) 180.dp else 120.dp
    val cardHeight = if (isTv) 200.dp else 140.dp
    
    Material3Card(
        onClick = { onClick(channel) },
        modifier = modifier
            .width(cardWidth)
            .height(cardHeight)
            .onFocusChanged { isFocused = it.isFocused }
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> {
                            onClick(channel)
                            true
                        }
                        else -> false
                    }
                } else false
            }
            .focusable(),
        shape = RoundedCornerShape(8.dp),
        colors = Material3CardDefaults.cardColors(
            containerColor = Color(0xFF2A2A2A)
        ),
        border = if (isFocused) BorderStroke(3.dp, Color(0xFFE50914)) else null
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Logo/Icon - always show placeholder behind
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        when {
                            channel.category.contains("sport", ignoreCase = true) -> Color(0xFF1B5E20)
                            channel.category.contains("news", ignoreCase = true) -> Color(0xFFB71C1C)
                            channel.category.contains("movie", ignoreCase = true) -> Color(0xFF4A148C)
                            channel.category.contains("kids", ignoreCase = true) -> Color(0xFFFF6F00)
                            channel.category.contains("music", ignoreCase = true) -> Color(0xFF00838F)
                            else -> Color(0xFF1565C0)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                // Show first letter of channel name as fallback
                Material3Text(
                    text = channel.name.take(2).uppercase(),
                    fontSize = if (isTv) 34.sp else 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White.copy(alpha = 0.5f)
                )
            }
            
            // Logo image on top
            if (channel.logo.isNotEmpty()) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(channel.logo)
                        .crossfade(true)
                        .allowHardware(!isTv)
                        .build(),
                    contentDescription = channel.name,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
            }
            
            // Focus indicator overlay
            if (isFocused) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = 0.1f))
                )
            }
            
            // Channel name overlay (bottom)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(if (isFocused) Color(0xFFE50914).copy(alpha = 0.9f) else Color.Black.copy(alpha = 0.7f))
                    .padding(8.dp)
            ) {
                Material3Text(
                    text = channel.name,
                    fontSize = if (isTv) 14.sp else 12.sp,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ChannelCard(
    channel: Channel,
    onClick: () -> Unit,
    isTV: Boolean = false
) {
    var isFocused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    
    if (isTV) {
        // Use TV Material3 Card for TV
        Card(
            onClick = {
                android.util.Log.d("ChannelCard", "TV Card onClick triggered for: ${channel.name}")
                onClick()
            },
            modifier = Modifier
                .aspectRatio(1f)
                .focusRequester(focusRequester)
                .onFocusChanged { isFocused = it.isFocused }
                .focusable(),
            shape = CardDefaults.shape(RoundedCornerShape(12.dp)),
            colors = CardDefaults.colors(
                containerColor = if (isFocused) Color(0xFF3A3A3A) else Color(0xFF2A2A2A),
                focusedContainerColor = Color(0xFF3A3A3A)
            ),
            border = CardDefaults.border(
                focusedBorder = Border(
                    border = BorderStroke(width = 3.dp, color = Color(0xFF00BCD4))
                )
            ),
            scale = CardDefaults.scale(focusedScale = 1.05f)
        ) {
            ChannelCardContent(channel)
        }
    } else {
        // Use regular Material3 Card for smartphone
        Material3Card(
            onClick = {
                android.util.Log.d("ChannelCard", "Material3 Card onClick triggered for: ${channel.name}")
                onClick()
            },
            modifier = Modifier.aspectRatio(1f),
            shape = RoundedCornerShape(12.dp),
            colors = Material3CardDefaults.cardColors(
                containerColor = Color(0xFF2A2A2A)
            )
        ) {
            ChannelCardContent(channel)
        }
    }
}

@Composable
fun ChannelCardContent(channel: Channel) {
    val isTv = LocalIsTvMode.current
    val context = LocalContext.current

    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        // Channel Logo/Thumbnail
        if (channel.logo.isNotEmpty()) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(channel.logo)
                    .crossfade(true)
                    .allowHardware(!isTv)
                    .build(),
                contentDescription = channel.name,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(12.dp)),
                contentScale = ContentScale.Crop
            )
        }
        
        // Overlay gradient and text
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Color.Black.copy(alpha = 0.5f),
                    RoundedCornerShape(12.dp)
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Category badge
            Text(
                text = channel.category,
                fontSize = 12.sp,
                color = Color(0xFF00BCD4),
                modifier = Modifier
                    .background(
                        Color(0xFF00BCD4).copy(alpha = 0.2f),
                        RoundedCornerShape(4.dp)
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
            
            // Channel name
            Text(
                text = channel.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start
            )
        }
    }
}
