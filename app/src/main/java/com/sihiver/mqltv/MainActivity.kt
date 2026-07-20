package com.sihiver.mqltv

import android.content.Context
import android.content.Intent
import android.util.Log
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.os.ConfigurationCompat
import androidx.core.content.edit
import android.widget.Toast
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ColorFilter
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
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
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.ui.theme.MQLTVTheme
import com.sihiver.mqltv.tv.TvHomeRecommendations
import java.util.Locale

private const val PREFS_VIDEO_SETTINGS = "video_settings"
private const val KEY_FORCE_TV_MODE = "force_tv_mode"

val LocalIsTvMode = staticCompositionLocalOf { false }
private val AppGlobalBackgroundBrush = Brush.verticalGradient(
    colors = listOf(
        Color(0xFF0A1F3C), // Navy biru gelap — sama dengan splash screen
        Color(0xFF060F1E)  // Varian lebih gelap untuk gradien bawah
    )
)

/**
 * Periksa apakah perangkat memiliki koneksi internet yang aktif.
 * Menghindari sinkronisasi channel sia-sia saat Android TV sedang offline.
 */
private fun isNetworkAvailable(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } else {
        @Suppress("DEPRECATION")
        cm.activeNetworkInfo?.isConnected == true
    }
}

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {

    private var pickedM3uUri: android.net.Uri? = null
    private var pickedJsonUri: android.net.Uri? = null
    var tvM3uFileName: android.widget.TextView? = null
    var tvJsonFileName: android.widget.TextView? = null

    val m3uPickerLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pickedM3uUri = uri
            try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            tvM3uFileName?.text = "Selected: $uri"
        }
    }

    val jsonPickerLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pickedJsonUri = uri
            try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            tvJsonFileName?.text = "Selected: $uri"
        }
    }

    fun getPickedM3u() = pickedM3uUri
    fun getPickedJson() = pickedJsonUri

    private var expiryWatcherJob: Job? = null
    private var playlistAutoRefreshJob: Job? = null

    private fun startPlaylistAutoRefresh() {
        playlistAutoRefreshJob?.cancel()
        playlistAutoRefreshJob = lifecycleScope.launch {
            val intervalMs = 5 * 60 * 1000L
            // Tunda sedikit agar UI sudah muncul saat pertama buka app.
            delay(15_000.milliseconds)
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
                            Log.d("MainActivity", "Auto-refreshing playlist from: $playlistUrl (forceFull=$isAccountPlaylist)")
                            ChannelRepository.refreshPlaylistFromServer(
                                this@MainActivity,
                                playlistUrl,
                                forceFullFetch = isAccountPlaylist,
                            )
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e // Allow coroutine to cancel gracefully without logging error
                } catch (e: Exception) {
                    Log.e("MainActivity", "Auto-refresh failed", e)
                }

                delay(intervalMs.milliseconds)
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
            delay(60_000.milliseconds)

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

                delay(30_000.milliseconds)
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

        val isTvDevice = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        if (isTvDevice) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }

        // Bersihkan flag expired stale yang mungkin tersimpan dari probe sebelumnya yang salah.
        // Status akurat akan di-probe ulang oleh ExpiryWatcher setelah 60 detik.
        AuthRepository.markNotExpiredServer(this)

        // Make status bar transparent with light icons (for dark theme)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false // Light icons for dark theme
        }

        // Load saved channels on IO thread to avoid blocking main thread
        lifecycleScope.launch(Dispatchers.IO) {
            // Check for OTA app update
            AppUpdater.checkForUpdate(this@MainActivity)

            ChannelRepository.loadChannels(this@MainActivity)
            
            // Auto update channels in background — delayed slightly to let UI render first
            kotlinx.coroutines.delay(2_000)
            // Hanya sync jika ada koneksi internet aktif — hemat resource saat TV offline
            if (isNetworkAvailable(this@MainActivity)) {
                try {
                    ChannelRepository.syncAllPlaylistsFromServer(this@MainActivity, forceFullFetch = true)
                } catch (e: Exception) {
                    android.util.Log.e("MainActivity", "Auto update channels failed", e)
                }
            } else {
                android.util.Log.d("MainActivity", "Skipping sync: network unavailable")
            }
        }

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
                    // Dismiss splash screen immediately when first frame renders
                    uiReadyForSplash = true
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
                            Image(
                                painter = painterResource(id = R.drawable.splash_icon),
                                contentDescription = null,
                                modifier = Modifier.size(72.dp),
                                colorFilter = ColorFilter.tint(Color(0xFF4FC3F7))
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

                var selectedTab by remember { mutableIntStateOf(0) }
                var showExitDialog by remember { mutableStateOf(false) }
                val prefs = remember { getSharedPreferences(PREFS_VIDEO_SETTINGS, MODE_PRIVATE) }
                var forceTvMode by remember { mutableStateOf(prefs.getBoolean(KEY_FORCE_TV_MODE, false)) }
                val actualTvDevice = (LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
                val isTvDevice = actualTvDevice || forceTvMode

                CompositionLocalProvider(LocalIsTvMode provides isTvDevice) {

                val performLogout = {
                    AuthRepository.logout(this@MainActivity)
                    ChannelRepository.clearPlaylistUrls(this@MainActivity)

                    Toast.makeText(
                        this@MainActivity,
                        "Logged out",
                        Toast.LENGTH_SHORT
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
                                            val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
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
                                        Log.e("MainActivity", "Error starting PlayerActivity", e)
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
                                            val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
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
                                        Log.e("MainActivity", "Error starting PlayerActivity", e)
                                    }
                                }
                            )
                            2 -> RadioChannelsScreen(
                                onChannelClick = { channel ->
                                    try {
                                        ChannelRepository.addToRecentlyWatched(this@MainActivity, channel.id)
                                        val intent = Intent(this@MainActivity, PlayerActivityRadio::class.java)
                                        intent.putExtra("CHANNEL_ID", channel.id)
                                        startActivity(intent)
                                    } catch (e: Exception) {
                                        Log.e("MainActivity", "Error starting PlayerActivityRadio", e)
                                    }
                                }
                            )
                            -1 -> AddChannelScreenXML(onChannelAdded = { selectedTab = 0 })
                            3 -> ProfileScreen(
                                onLogout = performLogout,
                            )
                            4 -> AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { context ->
                                    val view = android.view.LayoutInflater.from(context)
                                        .inflate(R.layout.layout_tv_settings, null, false)
                                    setupSettingsUi(
                                        view = view,
                                        context = context,
                                        prefs = prefs,
                                        onClearPlaylist = {
                                            ChannelRepository.clearAllChannels(this@MainActivity)
                                            Toast.makeText(this@MainActivity, "Playlist cleared", Toast.LENGTH_SHORT).show()
                                        },
                                        onLogout = { performLogout() },
                                        onForceTvModeChanged = { enabled ->
                                            forceTvMode = enabled
                                            prefs.edit { putBoolean(KEY_FORCE_TV_MODE, enabled) }
                                        }
                                    )
                                    view
                                },
                                update = { view ->
                                    updateSettingsUi(view, prefs, forceTvMode)
                                }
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
                    val profileFocusRequester = remember { FocusRequester() }
                    val settingsFocusRequester = remember { FocusRequester() }
                    val addChannelFocusRequester = remember { FocusRequester() }

                    LaunchedEffect(selectedTab) {
                        when (selectedTab) {
                            0, 1, 2 -> {
                                delay(100)
                                runCatching { liveGridEntryFocusRequester.requestFocus() }
                            }
                            -1 -> {
                                delay(100)
                                runCatching { addChannelFocusRequester.requestFocus() }
                            }
                            3 -> {
                                delay(100)
                                runCatching { profileFocusRequester.requestFocus() }
                            }
                            4 -> {
                                delay(100)
                                runCatching { settingsFocusRequester.requestFocus() }
                            }
                        }
                    }

                    val sidebarWidth by animateDpAsState(
                        targetValue = if (sidebarExpanded) 160.dp else 56.dp,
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
                            delay(250.milliseconds)
                            sidebarExpanded = false
                        }
                    }

                    // Konten pakai padding kiri = rail collapsed; sidebar di-overlay saat melebar
                    // supaya lebar grid (6 kolom) tidak ikut menyempit.
                    val tvCollapsedSidebarWidth = 56.dp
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

                                            val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
                                            val playerType = prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"

                                            val intent = when (playerType) {
                                                "VLC" -> Intent(this@MainActivity, PlayerActivityVLC::class.java)
                                                "Native" -> Intent(this@MainActivity, PlayerActivityNative::class.java)
                                                else -> Intent(this@MainActivity, PlayerActivityExo::class.java)
                                            }
                                            intent.putExtra("CHANNEL_ID", channel.id)
                                            startActivity(intent)
                                        } catch (e: Exception) {
                                            Log.e("MainActivity", "Error starting PlayerActivity", e)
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

                                            val prefs = getSharedPreferences("video_settings", MODE_PRIVATE)
                                            val playerType = prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"

                                            val intent = when (playerType) {
                                                "VLC" -> Intent(this@MainActivity, PlayerActivityVLC::class.java)
                                                "Native" -> Intent(this@MainActivity, PlayerActivityNative::class.java)
                                                else -> Intent(this@MainActivity, PlayerActivityExo::class.java)
                                            }
                                            intent.putExtra("CHANNEL_ID", channel.id)
                                            startActivity(intent)
                                        } catch (e: Exception) {
                                            Log.e("MainActivity", "Error starting PlayerActivity", e)
                                        }
                                    },
                                    headerSearchFocusRequester = headerSearchFocusRequester,
                                    headerRefreshFocusRequester = headerRefreshFocusRequester,
                                    headerFavoritesFocusRequester = headerFavoritesFocusRequester,
                                    gridEntryFocusRequester = liveGridEntryFocusRequester,
                                )
                                2 -> RadioChannelsScreen(
                                    onChannelClick = { channel ->
                                        try {
                                            ChannelRepository.addToRecentlyWatched(this@MainActivity, channel.id)
                                            val intent = Intent(this@MainActivity, PlayerActivityRadio::class.java)
                                            intent.putExtra("CHANNEL_ID", channel.id)
                                            startActivity(intent)
                                        } catch (e: Exception) {
                                            Log.e("MainActivity", "Error starting PlayerActivityRadio", e)
                                        }
                                    },
                                    headerSearchFocusRequester = headerSearchFocusRequester,
                                    headerRefreshFocusRequester = headerRefreshFocusRequester,
                                    headerFavoritesFocusRequester = headerFavoritesFocusRequester,
                                    gridEntryFocusRequester = liveGridEntryFocusRequester,
                                )
                                -1 -> AddChannelScreenXML(
                                    onChannelAdded = { selectedTab = 0 },
                                    modifier = Modifier.focusRequester(addChannelFocusRequester)
                                )
                                3 -> ProfileScreen(
                                    onLogout = performLogout,
                                    focusRequester = profileFocusRequester
                                )
                                4 -> AndroidView(
                                    modifier = Modifier.fillMaxSize().focusRequester(settingsFocusRequester),
                                    factory = { context ->
                                        val view = android.view.LayoutInflater.from(context)
                                            .inflate(R.layout.layout_tv_settings, null, false)
                                        setupSettingsUi(
                                            view = view,
                                            context = context,
                                            prefs = prefs,
                                            onClearPlaylist = {
                                                ChannelRepository.clearAllChannels(this@MainActivity)
                                                Toast.makeText(this@MainActivity, "Playlist cleared", Toast.LENGTH_SHORT).show()
                                            },
                                            onLogout = { performLogout() },
                                            onForceTvModeChanged = { enabled ->
                                                forceTvMode = enabled
                                                prefs.edit { putBoolean(KEY_FORCE_TV_MODE, enabled) }
                                            }
                                        )
                                        view
                                    },
                                    update = { view ->
                                        updateSettingsUi(view, prefs, forceTvMode)
                                    }
                                )
                            }
                        }
                        AndroidView(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxHeight()
                                .width(sidebarWidth)
                                .zIndex(1f),
                            factory = { context: android.content.Context ->
                                android.view.LayoutInflater.from(context)
                                    .inflate(R.layout.layout_tv_sidebar, null).apply {
                                        val views = listOf(
                                            Triple(R.id.nav_live, 0, R.drawable.ic_live_tv),
                                            Triple(R.id.nav_movies, 1, R.drawable.ic_movie),
                                            Triple(R.id.nav_radio, 2, R.drawable.ic_radio),
                                            Triple(R.id.nav_add, -1, R.drawable.ic_add),
                                            Triple(R.id.nav_profile, 3, R.drawable.ic_profile),
                                            Triple(R.id.nav_settings, 4, R.drawable.ic_settings)
                                        )

                                        val titles = mapOf(
                                            0 to "Live",
                                            1 to "MOVIES",
                                            2 to "RADIO",
                                            -1 to "Add",
                                            3 to "Profile",
                                            4 to "Settings"
                                        )

                                        views.forEach { (viewId, tabIndex, iconRes) ->
                                            val item = findViewById<android.view.View>(viewId)
                                            val icon = item.findViewById<android.widget.ImageView>(R.id.icon)
                                            val label = item.findViewById<android.widget.TextView>(R.id.label)
                                            
                                            icon.setImageResource(iconRes)
                                            label.text = titles[tabIndex]
                                            
                                            item.onFocusChangeListener = android.view.View.OnFocusChangeListener { _, hasFocus ->
                                                if (hasFocus) requestExpand() else requestCollapseLater()
                                            }
                                            
                                            item.setOnClickListener {
                                                selectedTab = tabIndex
                                            }

                                            item.setOnKeyListener { _, keyCode, event ->
                                                if (event.action == android.view.KeyEvent.ACTION_DOWN && keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) {
                                                    if (selectedTab == 0) {
                                                        runCatching { liveGridEntryFocusRequester.requestFocus() }.isSuccess ||
                                                        runCatching { headerSearchFocusRequester.requestFocus() }.isSuccess
                                                    } else {
                                                        false
                                                    }
                                                } else {
                                                    false
                                                }
                                            }
                                        }

                                        // Paksa fokus D-Pad melewati spacer weight antara nav_add dan nav_profile
                                        // Sekaligus mengunci navigasi atas/bawah agar tidak keluar dari sidebar.
                                        val navLive     = findViewById<android.view.View>(R.id.nav_live)
                                        val navMovies   = findViewById<android.view.View>(R.id.nav_movies)
                                        val navRadio    = findViewById<android.view.View>(R.id.nav_radio)
                                        val navAdd      = findViewById<android.view.View>(R.id.nav_add)
                                        val navProfile  = findViewById<android.view.View>(R.id.nav_profile)
                                        val navSettings = findViewById<android.view.View>(R.id.nav_settings)

                                        // Rantai DOWN: live → movies → radio → add → profile → settings → (diam di settings)
                                        navLive.nextFocusDownId     = R.id.nav_movies
                                        navMovies.nextFocusDownId   = R.id.nav_radio
                                        navRadio.nextFocusDownId    = R.id.nav_add
                                        navAdd.nextFocusDownId      = R.id.nav_profile
                                        navProfile.nextFocusDownId  = R.id.nav_settings
                                        navSettings.nextFocusDownId = R.id.nav_settings  // kunci batas bawah

                                        // Rantai UP: settings → profile → add → radio → movies → live → (diam di live)
                                        navSettings.nextFocusUpId = R.id.nav_profile
                                        navProfile.nextFocusUpId  = R.id.nav_add
                                        navAdd.nextFocusUpId      = R.id.nav_radio
                                        navRadio.nextFocusUpId    = R.id.nav_movies
                                        navMovies.nextFocusUpId   = R.id.nav_live
                                        navLive.nextFocusUpId     = R.id.nav_live         // kunci batas atas
                                    }
                            },
                            update = { view: android.view.View ->
                                val logoCollapsed = view.findViewById<android.view.View>(R.id.tv_logo_collapsed)
                                val logoExpanded = view.findViewById<android.view.View>(R.id.ll_logo_expanded)
                                logoCollapsed.setAlpha(if (sidebarExpanded) 0f else 1f)
                                logoExpanded.setAlpha(if (sidebarExpanded) 1f else 0f)
                                
                                val views = listOf(
                                    R.id.nav_live to 0,
                                    R.id.nav_movies to 1,
                                    R.id.nav_radio to 2,
                                    R.id.nav_add to -1,
                                    R.id.nav_profile to 3,
                                    R.id.nav_settings to 4
                                )

                                views.forEach { (viewId, tabIndex) ->
                                    val item = view.findViewById<android.view.View>(viewId)
                                    val isSelectedTab = (selectedTab == tabIndex)
                                    
                                    item.isSelected = isSelectedTab
                                    
                                    val indicator = item.findViewById<android.view.View>(R.id.indicator)
                                    indicator.visibility = if (isSelectedTab) android.view.View.VISIBLE else android.view.View.INVISIBLE
                                    
                                    val label = item.findViewById<android.widget.TextView>(R.id.label)
                                    label.setAlpha(if (sidebarExpanded) 1f else 0f)
                                }
                            }
                        )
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
                                    icon = { Icon(painterResource(R.drawable.ic_radio), contentDescription = "RADIO", tint = if (selectedTab == 2) Color(0xFFE50914) else Color.Gray) },
                                    label = { Material3Text("RADIO", color = if (selectedTab == 2) Color(0xFFE50914) else Color.Gray) },
                                    selected = selectedTab == 2,
                                    onClick = { selectedTab = 2 }
                                )
                                NavigationBarItem(
                                    icon = { Icon(Icons.Default.Add, contentDescription = "Add", tint = Color(0xFFE50914)) },
                                    label = { },
                                    selected = false,
                                    onClick = { selectedTab = -1 }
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
        TvHomeRecommendations.syncForLauncherRefreshBlocking(applicationContext)
        super.onUserLeaveHint()
    }

    override fun onResume() {
        super.onResume()
        // Load from disk on IO thread — don't block main thread
        lifecycleScope.launch(Dispatchers.IO) {
            ChannelRepository.loadChannels(this@MainActivity)
            ChannelRepository.loadRecentlyWatched(this@MainActivity)
        }
        // Sinkron DRM dari playlist.json akun (M3U tidak membawa url_license)
        if (AuthRepository.isLoggedIn(this)) {
            lifecycleScope.launch {
                try {
                    ChannelRepository.syncAccountPlaylistJsonDrm(this@MainActivity)
                } catch (e: Exception) {
                    Log.w("MainActivity", "syncAccountPlaylistJsonDrm failed", e)
                }
            }
        }
        // Defer TvHomeRecommendations agar tidak bersaing dengan sync awal
        lifecycleScope.launch {
            kotlinx.coroutines.delay(3_000)
            TvHomeRecommendations.syncAsync(this@MainActivity, activity = this@MainActivity)
        }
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
fun ProfileScreen(
    onLogout: () -> Unit,
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    val context = LocalContext.current
    val isTvMode = LocalIsTvMode.current
    val configuration = LocalConfiguration.current
    val locale = remember(configuration) {
        ConfigurationCompat.getLocales(configuration).get(0) ?: Locale.getDefault()
    }

    val username = AuthRepository.getUsername(context)
    val expiresAtRaw = AuthRepository.getExpiresAtRaw(context)
    val expiresAtFormatted = remember(expiresAtRaw) {
        val millis = AuthRepository.parseExpiresAtMillis(expiresAtRaw)
        if (millis > 0L) {
            java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
                .apply { timeZone = java.util.TimeZone.getDefault() }
                .format(java.util.Date(millis))
        } else {
            expiresAtRaw.ifBlank { "-" }
        }
    }
    val serverBaseUrl = AuthRepository.getServerBaseUrl(context)
    val appKey = AuthRepository.getAppKey(context)


    val screenPadding = if (isTvMode) 40.dp else 20.dp
    val cardPadding = if (isTvMode) 32.dp else 18.dp
    val titleSize = if (isTvMode) 28.sp else 24.sp

    // Color palette — same as Settings
    val accentCyan = Color(0xFF00BCD4)
    val accentOrange = Color(0xFFFF7F3A)
    val navyBg = Color(0xFF0A1F3C)
    val panelBg = Color(0x22FFFFFF)

    @Composable
    fun InfoRow(icon: ImageVector, label: String, value: String) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(panelBg, RoundedCornerShape(12.dp))
                .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(Color(0x2200BCD4), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = accentCyan,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Material3Text(
                    text = label.uppercase(locale),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentOrange,
                    letterSpacing = 1.sp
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
                containerColor = Color(0xCC0A1828),
            ),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, Color(0x3300BCD4)),
            elevation = Material3CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            if (isLandscape) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(cardPadding),
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left Pane: Avatar + identity + logout
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // Avatar circle
                        Box(
                            modifier = Modifier
                                .size(if (isTvMode) 90.dp else 76.dp)
                                .background(
                                    brush = Brush.radialGradient(
                                        colors = listOf(Color(0xFF00BCD4), Color(0x0000BCD4))
                                    ),
                                    shape = CircleShape
                                )
                                .border(2.dp, accentCyan, CircleShape),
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
                            verticalArrangement = Arrangement.spacedBy(4.dp)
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
                                color = accentOrange,
                            )
                        }

                        // Divider
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.6f)
                                .height(1.dp)
                                .background(Color(0x3300BCD4))
                        )

                        var buttonFocused by remember { mutableStateOf(false) }
                        val buttonScale by animateFloatAsState(
                            targetValue = if (buttonFocused) 1.04f else 1.0f,
                            label = "logoutBtnScale"
                        )

                        Material3Button(
                            onClick = onLogout,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (isTvMode) 50.dp else 44.dp)
                                .scale(buttonScale)
                                .focusRequester(focusRequester)
                                .onFocusChanged { buttonFocused = it.isFocused },
                            shape = RoundedCornerShape(10.dp),
                            colors = Material3ButtonDefaults.buttonColors(
                                containerColor = if (buttonFocused) accentCyan else Color(0x1A00BCD4),
                                contentColor = Color.White,
                            ),
                            border = BorderStroke(1.2.dp, if (buttonFocused) Color.White else Color(0x5500BCD4)),
                        ) {
                            Material3Text(
                                text = "Keluar",
                                fontSize = if (isTvMode) 16.sp else 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    // Vertical divider
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(200.dp)
                            .background(Color(0x2200BCD4))
                    )

                    // Right Pane: Info rows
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
                            color = accentOrange,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )

                        InfoRow(icon = Icons.Default.Person, label = "Username", value = username)
                        InfoRow(icon = Icons.Default.Schedule, label = "Masa Aktif", value = expiresAtFormatted)
                        InfoRow(icon = Icons.Default.Dns, label = "Server Address", value = serverBaseUrl)
                        InfoRow(icon = Icons.Default.VpnKey, label = "Token Akses", value = appKey)
                    }
                }
            } else {
                // Mobile portrait — vertical stack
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
                                    colors = listOf(Color(0xFF00BCD4), Color(0x0000BCD4))
                                ),
                                shape = CircleShape
                            )
                            .border(2.dp, accentCyan, CircleShape),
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
                            color = accentOrange,
                        )
                    }

                    Material3Text(
                        text = "Informasi Akun",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentOrange,
                        modifier = Modifier.fillMaxWidth()
                    )

                    InfoRow(icon = Icons.Default.Person, label = "Username", value = username)
                    InfoRow(icon = Icons.Default.Schedule, label = "Masa Aktif", value = expiresAtFormatted)
                    InfoRow(icon = Icons.Default.Dns, label = "Server Address", value = serverBaseUrl)
                    InfoRow(icon = Icons.Default.VpnKey, label = "Token Akses", value = appKey)

                    Spacer(modifier = Modifier.height(4.dp))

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
                            containerColor = if (buttonFocused) accentCyan else Color(0x1A00BCD4),
                            contentColor = Color.White,
                        ),
                        border = BorderStroke(1.2.dp, if (buttonFocused) Color.White else Color(0x5500BCD4)),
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


// (SettingsScreen has been migrated to XML View System - setupSettingsUi and updateSettingsUi)


// (SettingsScreen has been migrated to XML View System - setupSettingsUi and updateSettingsUi)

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
    var refreshKey by remember { mutableIntStateOf(0) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(refreshKey, channelsRevision) {
        withContext(Dispatchers.IO) {
            ChannelRepository.loadChannels(context)
            ChannelRepository.loadRecentlyWatched(context)
            ChannelRepository.loadFavorites(context)
        }
        channels = ChannelRepository.getAllChannels()
    }

    val livePool = remember(channels) {
        channels.filter { 
            !it.category.contains("radio", ignoreCase = true) && 
            !it.category.contains("movie", ignoreCase = true) 
        }
    }

    LiveStyleCategoryGridScreen(
        channelPool = livePool,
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
        else ChannelRepository.getLiveScreenCategoryTabKeys().filter {
            !it.contains("radio", ignoreCase = true)
        }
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

    // FocusRequester untuk parent AndroidView Tabs (khusus TV)
    val tvTabsFocusRequester = remember { FocusRequester() }
    
    // FocusRequester per kategori dijaga stabil (tidak di-reset tiap refresh daftar tab).
    val tabFocusRequesters = remember(categoryTabs) {
        categoryTabs.associateWith { FocusRequester() }
    }
    // Stable reference ke RecyclerView tabs (diisi dari factory block) — dipakai langsung oleh navigasi D-Pad.
    val rvTabsRef = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<androidx.recyclerview.widget.RecyclerView?>(null) }

    // Baca selectedCategory saat dipanggil — fokus+scroll ke tab yang sedang aktif (filter).
    // Dipakai dari baris pertama grid (UP) dan dari header (DOWN); hindari traversal spasial yang salah.
    val focusSelectedCategoryTabAndScroll: () -> Unit = {
        if (isTv) {
            val rv = rvTabsRef.value
            if (rv != null && rv.childCount > 0) {
                val idx = categoryTabs.indexOf(selectedCategory).let { if (it != -1) it else 0 }
                rv.scrollToPosition(idx)
                var retries = 0
                fun tryFocus() {
                    val target = rv.layoutManager?.findViewByPosition(idx)
                    if (target != null) {
                        target.requestFocus()
                    } else if (retries < 10) {
                        retries++
                        rv.postDelayed({ tryFocus() }, 16)
                    } else {
                        rv.getChildAt(0)?.requestFocus()
                    }
                }
                rv.post { tryFocus() }
            } else {
                runCatching { tvTabsFocusRequester.requestFocus() }
            }
        } else {
            val fr = tabFocusRequesters[selectedCategory]
                ?: categoryTabs.firstOrNull()?.let { tabFocusRequesters[it] }
            if (fr != null) {
                runCatching { fr.requestFocus() }
            }
            scope.launch {
                delay(48.milliseconds)
                val idx = categoryTabs.indexOf(selectedCategory).coerceAtLeast(0)
                val stridePx = with(density) { 132.dp.roundToPx() }
                val target = (idx * stridePx).coerceIn(0, tabRowScrollState.maxValue)
                tabRowScrollState.animateScrollTo(target)
            }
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
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        label = { Material3Text("Nama channel") },
                        keyboardOptions = KeyboardOptions(
                            imeAction = ImeAction.Search
                        ),
                        keyboardActions = KeyboardActions(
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
        if (isTv) {
            androidx.compose.ui.viewinterop.AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(searchActionFocusRequester)
                    .focusProperties {
                        down = tvTabsFocusRequester
                    },
                factory = { ctx ->
                    val view = android.view.LayoutInflater.from(ctx)
                        .inflate(R.layout.layout_tv_header, null, false)
                    
                    val btnSearch = view.findViewById<android.widget.ImageButton>(R.id.btn_search)
                    val btnRefresh = view.findViewById<android.widget.ImageButton>(R.id.btn_refresh)
                    
                    btnSearch.setOnClickListener { showSearchDialog = true }
                    
                    btnRefresh.setOnClickListener {
                        if (!isRefreshing) {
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
                        }
                    }
                    
                    val onKeyDownListener = android.view.View.OnKeyListener { _, keyCode, event ->
                        if (event.action == android.view.KeyEvent.ACTION_DOWN && keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                            tvNavigateDownFromHeader()
                            true
                        } else {
                            false
                        }
                    }
                    
                    btnSearch.setOnKeyListener(onKeyDownListener)
                    btnRefresh.setOnKeyListener(onKeyDownListener)
                    
                    view
                }
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Material3Text(
                    text = "MQL TV",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (isSearchFocused) Color(0x33FFFFFF) else Color.Transparent)
                            .focusRequester(searchActionFocusRequester)
                            .onFocusChanged { isSearchFocused = it.isFocused }
                            .focusable()
                            .focusProperties {
                                right = refreshActionFocusRequester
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
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (isRefreshFocused) Color(0x33FFFFFF) else Color.Transparent)
                            .focusRequester(refreshActionFocusRequester)
                            .onFocusChanged { isRefreshFocused = it.isFocused }
                            .focusable()
                            .focusProperties {
                                left = searchActionFocusRequester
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
                androidx.compose.ui.viewinterop.AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight()
                        .focusRequester(tvTabsFocusRequester)
                        .focusProperties {
                            up = searchActionFocusRequester
                            down = if (filteredChannels.isNotEmpty()) tabToGridFocusRequester else FocusRequester.Default
                        },
                    factory = { ctx ->
                        val view = android.view.LayoutInflater.from(ctx)
                            .inflate(R.layout.layout_tv_category_tabs, null, false)
                        val rvTabs = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rv_category_tabs)
                        rvTabs.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(ctx, androidx.recyclerview.widget.RecyclerView.HORIZONTAL, false)
                        rvTabs.itemAnimator = null
                        
                        val adapter = com.sihiver.mqltv.ui.live.TvCategoryTabAdapter(
                            categories = categoryTabs,
                            selectedCategory = selectedCategory,
                            onCategoryFocused = { newCategory ->
                                selectedCategory = newCategory
                            },
                            onCategoryClicked = { newCategory ->
                                selectedCategory = newCategory
                            },
                            onNavigateUp = {
                                searchActionFocusRequester.requestFocus()
                            },
                            onNavigateDown = {
                                if (filteredChannels.isNotEmpty()) {
                                    tabToGridFocusRequester.requestFocus()
                                }
                            }
                        )
                        rvTabs.adapter = adapter
                        
                        // Store stable reference so we can directly focus correct tab from outside factory
                        rvTabsRef.value = rvTabs
                        
                        view
                    },
                    update = { view ->
                        val rvTabs = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rv_category_tabs)
                        val adapter = rvTabs.adapter as? com.sihiver.mqltv.ui.live.TvCategoryTabAdapter
                        adapter?.updateData(categoryTabs, selectedCategory)
                        
                        // Auto scroll to selected position
                        val idx = categoryTabs.indexOf(selectedCategory)
                        if (idx != -1) {
                            rvTabs.smoothScrollToPosition(idx)
                        }
                    }
                )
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
        if (isTv) {
            androidx.compose.ui.viewinterop.AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    // Allow focus requester so sidebar can jump back to this grid container
                    .focusRequester(sidebarGridEntryFocusRequester)
                    // First item focus requester used when jumping from top tabs
                    .focusRequester(gridFirstItemFocusRequester),
                factory = { ctx ->
                    val view = android.view.LayoutInflater.from(ctx)
                        .inflate(R.layout.layout_tv_grid, null, false)
                    val recyclerView = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rv_channels)
                    recyclerView.layoutManager = androidx.recyclerview.widget.GridLayoutManager(ctx, gridColumns)
                    recyclerView.itemAnimator = null
                    val adapter = com.sihiver.mqltv.ui.live.TvChannelGridAdapter(
                        context = ctx,
                        onClick = playFromLiveGrid,
                        onNavigateUpFromFirstRow = navigateUpFromFirstGridRow,
                        onFocused = { ch -> lastFocusedChannelId = ch.id },
                        columns = gridColumns
                    )
                    recyclerView.adapter = adapter
                    
                    // Add item decoration for spacing
                    val spacing = (14 * ctx.resources.displayMetrics.density).toInt()
                    recyclerView.addItemDecoration(object : androidx.recyclerview.widget.RecyclerView.ItemDecoration() {
                        override fun getItemOffsets(
                            outRect: android.graphics.Rect,
                            view: android.view.View,
                            parent: androidx.recyclerview.widget.RecyclerView,
                            state: androidx.recyclerview.widget.RecyclerView.State
                        ) {
                            outRect.left = spacing / 2
                            outRect.right = spacing / 2
                            outRect.top = spacing / 2
                            outRect.bottom = spacing / 2
                        }
                    })
                    
                    view
                },
                update = { view ->
                    val recyclerView = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rv_channels)
                    val adapter = recyclerView.adapter as com.sihiver.mqltv.ui.live.TvChannelGridAdapter
                    adapter.submitList(filteredChannels)
                }
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 20.dp)
            ) {
                gridItemsIndexed(filteredChannels) { index, channel ->
                    LiveChannelGridCard(
                        channel = channel,
                        channelNumber = index + 1,
                        onClick = playFromLiveGrid,
                        isFirstGridRow = index < 3,
                    )
                }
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

fun formatLiveCategoryTabLabel(rawCategory: String): String {
    if (rawCategory == "ALL_CHANNELS") return "All Channels"

    val normalized = rawCategory
        .trim()
        .replace("_", " ")
        .replace("-", " ")
        .replace(Regex("\\s+"), " ")

    val lower = normalized.lowercase(Locale.ROOT)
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
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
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
                    .padding(0.dp),
                contentAlignment = Alignment.Center
            ) {
                if (channel.logo.isNotBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(channel.logo)
                            .crossfade(true)
                            .allowHardware(!isTv)
                            .size(200) // Decode sesuai ukuran grid cell, bukan resolusi asli — hemat memori
                            .build(),
                        contentDescription = channel.name,
                        modifier = Modifier
                            .fillMaxSize(),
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
    var refreshKey by remember { mutableIntStateOf(0) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(refreshKey, channelsRevision) {
        withContext(Dispatchers.IO) {
            ChannelRepository.loadChannels(context)
            ChannelRepository.loadRecentlyWatched(context)
            ChannelRepository.loadFavorites(context)
        }
        channels = ChannelRepository.getAllChannels()
    }

    val moviePool = remember(channels) {
        channels.filter { it.category.contains("movie", ignoreCase = true) }
    }

    if (moviePool.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0A1828)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Movie,
                    contentDescription = null,
                    tint = Color.Gray.copy(alpha = 0.5f),
                    modifier = Modifier.size(80.dp)
                )
                Material3Text(
                    text = "Tidak ada saluran Movie tersedia.",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Material3Text(
                    text = "Pastikan playlist Anda memiliki channel dengan kategori 'Movie'.",
                    color = Color.Gray,
                    fontSize = 14.sp
                )
            }
        }
    } else {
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
}

@Composable
fun RadioChannelsScreen(
    onChannelClick: (Channel) -> Unit,
    headerSearchFocusRequester: FocusRequester? = null,
    headerRefreshFocusRequester: FocusRequester? = null,
    headerFavoritesFocusRequester: FocusRequester? = null,
    gridEntryFocusRequester: FocusRequester? = null,
) {
    val context = LocalContext.current
    var channels by remember { mutableStateOf(ChannelRepository.getAllChannels()) }
    val channelsRevision by ChannelRepository.channelsRevision.collectAsState(initial = 0)
    var refreshKey by remember { mutableIntStateOf(0) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(refreshKey, channelsRevision) {
        withContext(Dispatchers.IO) {
            ChannelRepository.loadChannels(context)
            ChannelRepository.loadRecentlyWatched(context)
            ChannelRepository.loadFavorites(context)
        }
        channels = ChannelRepository.getAllChannels()
    }

    val radioPool = remember(channels) {
        channels.filter { it.category.contains("radio", ignoreCase = true) }
    }

    if (radioPool.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0A1828)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_radio),
                    contentDescription = null,
                    tint = Color.Gray.copy(alpha = 0.5f),
                    modifier = Modifier.size(80.dp)
                )
                Material3Text(
                    text = "Tidak ada saluran Radio tersedia.",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Material3Text(
                    text = "Pastikan playlist Anda memiliki channel dengan kategori 'Radio'.",
                    color = Color.Gray,
                    fontSize = 14.sp
                )
            }
        }
    } else {
        LiveStyleCategoryGridScreen(
            channelPool = radioPool,
            reloadGeneration = refreshKey,
            channelsRevision = channelsRevision,
            onPlaylistRefreshFinished = { refreshKey++ },
            onChannelClick = onChannelClick,
            headerSearchFocusRequester = headerSearchFocusRequester,
            headerRefreshFocusRequester = headerRefreshFocusRequester,
            headerFavoritesFocusRequester = headerFavoritesFocusRequester,
            gridEntryFocusRequester = gridEntryFocusRequester,
            singleSectionTitle = "Radio",
        )
    }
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

private fun setupSettingsUi(
    view: android.view.View,
    context: android.content.Context,
    prefs: android.content.SharedPreferences,
    onClearPlaylist: () -> Unit,
    onLogout: () -> Unit,
    onForceTvModeChanged: (Boolean) -> Unit
) {
    fun setItem(id: Int, title: String, leftFocusId: Int, onClick: () -> Unit) {
        val item = view.findViewById<android.view.View>(id)
        item?.findViewById<android.widget.TextView>(R.id.tv_setting_title)?.text = title
        item?.setOnClickListener { onClick() }
        // Intercept D-Pad LEFT to force focus to the correct left-pane tab
        item?.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                && event.action == android.view.KeyEvent.ACTION_DOWN) {
                view.findViewById<android.view.View>(leftFocusId)?.requestFocus()
                true // consume the event, prevent Compose from stealing focus
            } else false
        }
    }

    val tabGeneral = view.findViewById<android.widget.TextView>(R.id.tab_settings_general)
    val tabVideo = view.findViewById<android.widget.TextView>(R.id.tab_settings_video)
    val tabSystem = view.findViewById<android.widget.TextView>(R.id.tab_settings_system)

    val layoutGeneral = view.findViewById<android.view.View>(R.id.layout_settings_general)
    val layoutVideo = view.findViewById<android.view.View>(R.id.layout_settings_video)
    val layoutSystem = view.findViewById<android.view.View>(R.id.layout_settings_system)

    fun selectTab(index: Int) {
        tabGeneral?.isSelected = index == 0
        tabVideo?.isSelected = index == 1
        tabSystem?.isSelected = index == 2

        layoutGeneral?.visibility = if (index == 0) android.view.View.VISIBLE else android.view.View.GONE
        layoutVideo?.visibility = if (index == 1) android.view.View.VISIBLE else android.view.View.GONE
        layoutSystem?.visibility = if (index == 2) android.view.View.VISIBLE else android.view.View.GONE
    }

    tabGeneral?.setOnClickListener { selectTab(0) }
    tabVideo?.setOnClickListener { selectTab(1) }
    tabSystem?.setOnClickListener { selectTab(2) }

    selectTab(0)

    // Force TV
    setItem(R.id.setting_force_tv, "Mode TV paksa (pratinjau)", R.id.tab_settings_general) {
        val current = prefs.getBoolean("force_tv_mode", false)
        onForceTvModeChanged(!current)
    }

    // Player
    setItem(R.id.setting_player, "Player", R.id.tab_settings_video) {
        val options = arrayOf("ExoPlayer", "VLC", "Native")
        val current = prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"
        val checkedItem = options.indexOf(current).takeIf { it >= 0 } ?: 0
        android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Pilih Player")
            .setSingleChoiceItems(options, checkedItem) { dialog, which ->
                prefs.edit().putString("player_type", options[which]).apply()
                updateSettingsUi(view, prefs, prefs.getBoolean("force_tv_mode", false))
                dialog.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // Orientation
    setItem(R.id.setting_orientation, "Orientasi Layar", R.id.tab_settings_video) {
        val options = arrayOf("Sensor Landscape", "Landscape", "Sensor (Auto)", "Portrait")
        val current = prefs.getString("orientation", "Sensor Landscape") ?: "Sensor Landscape"
        val checkedItem = options.indexOf(current).takeIf { it >= 0 } ?: 0
        android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Pilih Orientasi Layar")
            .setSingleChoiceItems(options, checkedItem) { dialog, which ->
                prefs.edit().putString("orientation", options[which]).apply()
                updateSettingsUi(view, prefs, prefs.getBoolean("force_tv_mode", false))
                dialog.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // Acceleration
    setItem(R.id.setting_acceleration, "Akselerasi Video", R.id.tab_settings_video) {
        val options = arrayOf("HW (Hardware)", "HW+ (Tunneling)", "SW (Software)")
        val current = prefs.getString("acceleration", "HW (Hardware)") ?: "HW (Hardware)"
        val checkedItem = options.indexOf(current).takeIf { it >= 0 } ?: 0
        android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Pilih Mode Akselerasi")
            .setSingleChoiceItems(options, checkedItem) { dialog, which ->
                prefs.edit().putString("acceleration", options[which]).apply()
                updateSettingsUi(view, prefs, prefs.getBoolean("force_tv_mode", false))
                dialog.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // Aspect Ratio
    setItem(R.id.setting_aspect_ratio, "Rasio Aspek Default", R.id.tab_settings_video) {
        val options = arrayOf("Fit", "Fill", "Zoom", "16:9", "4:3")
        val current = prefs.getString("aspect_ratio", "Fit") ?: "Fit"
        val checkedItem = options.indexOf(current).takeIf { it >= 0 } ?: 0
        android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Pilih Rasio Aspek")
            .setSingleChoiceItems(options, checkedItem) { dialog, which ->
                prefs.edit().putString("aspect_ratio", options[which]).apply()
                updateSettingsUi(view, prefs, prefs.getBoolean("force_tv_mode", false))
                dialog.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // Idle Auto Close
    setItem(R.id.setting_idle, "Tutup player otomatis", R.id.tab_settings_video) {
        val values = intArrayOf(0, 1, 15, 30, 60, 120, 240, 480, 720)
        val options = values.map { if (it == 0) "Off" else if (it < 60) "$it Menit" else "${it / 60} Jam" }.toTypedArray()
        
        var current = prefs.getInt("idle_close_minutes", -1)
        if (current < 0) {
            val legacyHours = prefs.getInt("idle_close_hours", -1)
            current = if (legacyHours >= 0) legacyHours * 60 else 60
        }
        val checkedItem = values.indexOf(current).takeIf { it >= 0 } ?: 0
        
        android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Auto Close Player")
            .setSingleChoiceItems(options, checkedItem) { dialog, which ->
                prefs.edit().putInt("idle_close_minutes", values[which]).apply()
                updateSettingsUi(view, prefs, prefs.getBoolean("force_tv_mode", false))
                dialog.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // Clear Playlist
    setItem(R.id.setting_clear_playlist, "Hapus Semua Playlist", R.id.tab_settings_system) {
        android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Hapus Playlist")
            .setMessage("Anda yakin ingin menghapus semua channel dari daftar putar?")
            .setPositiveButton("Hapus") { _, _ -> onClearPlaylist() }
            .setNegativeButton("Batal", null)
            .show()
    }
    view.findViewById<android.view.View>(R.id.setting_clear_playlist)
        ?.findViewById<android.widget.TextView>(R.id.tv_setting_subtitle)?.text = "›"

    // Logout
    setItem(R.id.setting_logout, "Keluar (Logout)", R.id.tab_settings_system) {
        android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Keluar Akun")
            .setMessage("Anda yakin ingin keluar dari akun Anda?")
            .setPositiveButton("Keluar") { _, _ -> onLogout() }
            .setNegativeButton("Batal", null)
            .show()
    }
    view.findViewById<android.view.View>(R.id.setting_logout)
        ?.findViewById<android.widget.TextView>(R.id.tv_setting_subtitle)?.text = "›"

    // Focus chains mapping
    val items = listOf(
        R.id.setting_force_tv,
        R.id.setting_player,
        R.id.setting_orientation,
        R.id.setting_acceleration,
        R.id.setting_aspect_ratio,
        R.id.setting_idle,
        R.id.setting_clear_playlist,
        R.id.setting_logout
    )
    for (i in items.indices) {
        val currentItem = view.findViewById<android.view.View>(items[i])
        if (i < items.size - 1) currentItem?.nextFocusDownId = items[i + 1]
        if (i > 0) currentItem?.nextFocusUpId = items[i - 1]
        currentItem?.nextFocusLeftId = R.id.nav_settings
    }
}

private fun updateSettingsUi(
    view: android.view.View,
    prefs: android.content.SharedPreferences,
    forceTvMode: Boolean
) {
    fun setSubtitle(id: Int, subtitle: String) {
        view.findViewById<android.view.View>(id)
            ?.findViewById<android.widget.TextView>(R.id.tv_setting_subtitle)?.text = subtitle
    }

    setSubtitle(R.id.setting_force_tv, if (forceTvMode) "Aktif" else "Nonaktif")
    setSubtitle(R.id.setting_player, prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer")
    setSubtitle(R.id.setting_orientation, prefs.getString("orientation", "Sensor Landscape") ?: "Sensor Landscape")
    setSubtitle(R.id.setting_acceleration, prefs.getString("acceleration", "HW (Hardware)") ?: "HW (Hardware)")
    setSubtitle(R.id.setting_aspect_ratio, prefs.getString("aspect_ratio", "Fit") ?: "Fit")

    var minutes = prefs.getInt("idle_close_minutes", -1)
    if (minutes < 0) {
        val legacyHours = prefs.getInt("idle_close_hours", -1)
        minutes = if (legacyHours >= 0) legacyHours * 60 else 60
    }
    val idleLabel = if (minutes <= 0) "Off" else if (minutes < 60) "$minutes Menit" else "${minutes / 60} Jam"
    setSubtitle(R.id.setting_idle, "Jika tidak ada interaksi: $idleLabel")
}

@Composable
fun AddChannelScreenXML(
    onChannelAdded: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current as MainActivity
    val scope = rememberCoroutineScope()
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { ctx ->
            val view = android.view.LayoutInflater.from(ctx).inflate(R.layout.activity_add_channel, null, false)
            context.setupAddChannelUi(view, scope, onChannelAdded)
            view
        }
    )
}

fun MainActivity.setupAddChannelUi(
    view: android.view.View,
    scope: kotlinx.coroutines.CoroutineScope,
    onChannelAdded: () -> Unit
) {
    val tabManual = view.findViewById<android.widget.TextView>(R.id.tab_manual)
    val tabM3u = view.findViewById<android.widget.TextView>(R.id.tab_m3u)
    val tabJson = view.findViewById<android.widget.TextView>(R.id.tab_json)

    val layoutManual = view.findViewById<android.view.View>(R.id.layout_manual)
    val layoutM3u = view.findViewById<android.view.View>(R.id.layout_m3u)
    val layoutJson = view.findViewById<android.view.View>(R.id.layout_json)

    fun selectTab(index: Int) {
        tabManual.isSelected = index == 0
        tabM3u.isSelected = index == 1
        tabJson.isSelected = index == 2

        layoutManual.visibility = if (index == 0) android.view.View.VISIBLE else android.view.View.GONE
        layoutM3u.visibility = if (index == 1) android.view.View.VISIBLE else android.view.View.GONE
        layoutJson.visibility = if (index == 2) android.view.View.VISIBLE else android.view.View.GONE
    }

    tabManual.setOnClickListener { selectTab(0) }
    tabM3u.setOnClickListener { selectTab(1) }
    tabJson.setOnClickListener { selectTab(2) }

    selectTab(0)

    // Helper: intercept D-Pad LEFT on any form element to go back to left-pane tab
    fun android.view.View.forceFocusLeftTo(tabView: android.view.View) {
        setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                && event.action == android.view.KeyEvent.ACTION_DOWN) {
                tabView.requestFocus()
                true
            } else false
        }
    }

    // Manual Tab
    val etName = view.findViewById<android.widget.EditText>(R.id.et_manual_name)
    val etUrl = view.findViewById<android.widget.EditText>(R.id.et_manual_url)
    val etCategory = view.findViewById<android.widget.EditText>(R.id.et_manual_category)
    val etLogo = view.findViewById<android.widget.EditText>(R.id.et_manual_logo)
    val etDrm = view.findViewById<android.widget.EditText>(R.id.et_manual_drm)
    val btnManualCancel = view.findViewById<android.widget.Button>(R.id.btn_manual_cancel)
    val btnManualAdd = view.findViewById<android.widget.Button>(R.id.btn_manual_add)

    // Wire D-Pad LEFT → tab_manual
    etName.forceFocusLeftTo(tabManual)
    etUrl.forceFocusLeftTo(tabManual)
    etCategory.forceFocusLeftTo(tabManual)
    etLogo.forceFocusLeftTo(tabManual)
    etDrm.forceFocusLeftTo(tabManual)
    btnManualCancel.forceFocusLeftTo(tabManual)
    btnManualAdd.forceFocusLeftTo(tabManual)

    btnManualCancel.setOnClickListener { onChannelAdded() }
    btnManualAdd.setOnClickListener {
        val name = etName.text.toString().trim()
        val url = etUrl.text.toString().trim()
        if (name.isNotEmpty() && url.isNotEmpty()) {
            val channel = Channel(
                id = 0,
                name = name,
                url = url,
                logo = etLogo.text.toString().trim(),
                category = etCategory.text.toString().trim().ifEmpty { "Custom" },
                drmLicenseUrl = etDrm.text.toString().trim()
            )
            ChannelRepository.addChannel(channel)
            ChannelRepository.saveChannels(this)
            onChannelAdded()
        } else {
            android.widget.Toast.makeText(this, "Name and URL are required", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // M3U Tab
    var m3uMethod = "url"
    val btnM3uUrl = view.findViewById<android.widget.Button>(R.id.btn_m3u_method_url)
    val btnM3uPaste = view.findViewById<android.widget.Button>(R.id.btn_m3u_method_paste)
    val btnM3uFile = view.findViewById<android.widget.Button>(R.id.btn_m3u_method_file)
    val etM3uUrl = view.findViewById<android.widget.EditText>(R.id.et_m3u_url)
    val etM3uPaste = view.findViewById<android.widget.EditText>(R.id.et_m3u_paste)
    val llM3uFile = view.findViewById<android.widget.LinearLayout>(R.id.ll_m3u_file)
    val pbM3u = view.findViewById<android.widget.ProgressBar>(R.id.pb_m3u_loading)
    tvM3uFileName = view.findViewById<android.widget.TextView>(R.id.tv_m3u_file_name)

    fun selectM3uMethod(method: String) {
        m3uMethod = method
        btnM3uUrl.isSelected = method == "url"
        btnM3uPaste.isSelected = method == "paste"
        btnM3uFile.isSelected = method == "file"
        etM3uUrl.visibility = if (method == "url") android.view.View.VISIBLE else android.view.View.GONE
        etM3uPaste.visibility = if (method == "paste") android.view.View.VISIBLE else android.view.View.GONE
        llM3uFile.visibility = if (method == "file") android.view.View.VISIBLE else android.view.View.GONE
    }
    btnM3uUrl.setOnClickListener { selectM3uMethod("url") }
    btnM3uPaste.setOnClickListener { selectM3uMethod("paste") }
    btnM3uFile.setOnClickListener { selectM3uMethod("file") }
    selectM3uMethod("url")

    // Wire D-Pad LEFT → tab_m3u
    btnM3uUrl.forceFocusLeftTo(tabM3u)
    btnM3uPaste.forceFocusLeftTo(tabM3u)
    btnM3uFile.forceFocusLeftTo(tabM3u)
    etM3uUrl.forceFocusLeftTo(tabM3u)
    etM3uPaste.forceFocusLeftTo(tabM3u)
    view.findViewById<android.widget.Button>(R.id.btn_m3u_pick_file).forceFocusLeftTo(tabM3u)
    view.findViewById<android.widget.Button>(R.id.btn_m3u_cancel).forceFocusLeftTo(tabM3u)
    view.findViewById<android.widget.Button>(R.id.btn_m3u_add).forceFocusLeftTo(tabM3u)

    view.findViewById<android.widget.Button>(R.id.btn_m3u_pick_file).setOnClickListener {
        m3uPickerLauncher.launch(arrayOf("application/x-mpegURL", "application/vnd.apple.mpegurl", "audio/x-mpegurl", "text/plain", "*/*"))
    }
    view.findViewById<android.widget.Button>(R.id.btn_m3u_cancel).setOnClickListener { onChannelAdded() }
    view.findViewById<android.widget.Button>(R.id.btn_m3u_add).setOnClickListener {
        scope.launch {
            pbM3u.visibility = android.view.View.VISIBLE
            try {
                when (m3uMethod) {
                    "url" -> {
                        val url = etM3uUrl.text.toString().trim()
                        if (url.isNotEmpty()) {
                            ChannelRepository.addPlaylistUrl(this@setupAddChannelUi, url)
                            ChannelRepository.importFromM3UUrl(url)
                        }
                    }
                    "paste" -> {
                        val content = etM3uPaste.text.toString()
                        if (content.isNotEmpty()) ChannelRepository.importFromM3U(content)
                    }
                    "file" -> {
                        getPickedM3u()?.let { uri ->
                            val content = withContext(Dispatchers.IO) {
                                contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                            }
                            ChannelRepository.importFromM3U(content, source = uri.toString())
                        }
                    }
                }
                ChannelRepository.saveChannels(this@setupAddChannelUi)
                onChannelAdded()
            } catch (e: Exception) {
                android.widget.Toast.makeText(this@setupAddChannelUi, "Error: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
            } finally {
                pbM3u.visibility = android.view.View.GONE
            }
        }
    }

    // JSON Tab
    var jsonMethod = "url"
    val btnJsonUrl = view.findViewById<android.widget.Button>(R.id.btn_json_method_url)
    val btnJsonPaste = view.findViewById<android.widget.Button>(R.id.btn_json_method_paste)
    val btnJsonFile = view.findViewById<android.widget.Button>(R.id.btn_json_method_file)
    val etJsonUrl = view.findViewById<android.widget.EditText>(R.id.et_json_url)
    val etJsonPaste = view.findViewById<android.widget.EditText>(R.id.et_json_paste)
    val llJsonFile = view.findViewById<android.widget.LinearLayout>(R.id.ll_json_file)
    val pbJson = view.findViewById<android.widget.ProgressBar>(R.id.pb_json_loading)
    tvJsonFileName = view.findViewById<android.widget.TextView>(R.id.tv_json_file_name)

    fun selectJsonMethod(method: String) {
        jsonMethod = method
        btnJsonUrl.isSelected = method == "url"
        btnJsonPaste.isSelected = method == "paste"
        btnJsonFile.isSelected = method == "file"
        etJsonUrl.visibility = if (method == "url") android.view.View.VISIBLE else android.view.View.GONE
        etJsonPaste.visibility = if (method == "paste") android.view.View.VISIBLE else android.view.View.GONE
        llJsonFile.visibility = if (method == "file") android.view.View.VISIBLE else android.view.View.GONE
    }
    btnJsonUrl.setOnClickListener { selectJsonMethod("url") }
    btnJsonPaste.setOnClickListener { selectJsonMethod("paste") }
    btnJsonFile.setOnClickListener { selectJsonMethod("file") }
    selectJsonMethod("url")

    // Wire D-Pad LEFT → tab_json
    btnJsonUrl.forceFocusLeftTo(tabJson)
    btnJsonPaste.forceFocusLeftTo(tabJson)
    btnJsonFile.forceFocusLeftTo(tabJson)
    etJsonUrl.forceFocusLeftTo(tabJson)
    etJsonPaste.forceFocusLeftTo(tabJson)
    view.findViewById<android.widget.Button>(R.id.btn_json_pick_file).forceFocusLeftTo(tabJson)
    view.findViewById<android.widget.Button>(R.id.btn_json_cancel).forceFocusLeftTo(tabJson)
    view.findViewById<android.widget.Button>(R.id.btn_json_add).forceFocusLeftTo(tabJson)


    view.findViewById<android.widget.Button>(R.id.btn_json_pick_file).setOnClickListener {
        jsonPickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
    }
    view.findViewById<android.widget.Button>(R.id.btn_json_cancel).setOnClickListener { onChannelAdded() }
    view.findViewById<android.widget.Button>(R.id.btn_json_add).setOnClickListener {
        scope.launch {
            pbJson.visibility = android.view.View.VISIBLE
            try {
                when (jsonMethod) {
                    "url" -> {
                        val url = etJsonUrl.text.toString().trim()
                        if (url.isNotEmpty()) {
                            ChannelRepository.addPlaylistUrl(this@setupAddChannelUi, url)
                            ChannelRepository.importFromV216JsonUrl(url)
                        }
                    }
                    "paste" -> {
                        val content = etJsonPaste.text.toString()
                        if (content.isNotEmpty()) ChannelRepository.importFromV216Json(content)
                    }
                    "file" -> {
                        getPickedJson()?.let { uri ->
                            val content = withContext(Dispatchers.IO) {
                                contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                            }
                            ChannelRepository.importFromV216Json(content, source = uri.toString())
                        }
                    }
                }
                ChannelRepository.saveChannels(this@setupAddChannelUi)
                onChannelAdded()
            } catch (e: Exception) {
                android.widget.Toast.makeText(this@setupAddChannelUi, "Error: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
            } finally {
                pbJson.visibility = android.view.View.GONE
            }
        }
    }
}
