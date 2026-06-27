package com.sihiver.mqltv

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.ui.live.PortraitLiveGuideScreen
import com.sihiver.mqltv.ui.theme.MQLTVTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Halaman potret (video + panduan) setelah user memilih channel di grid Live — hanya untuk perangkat non-TV.
 */
@OptIn(UnstableApi::class)
class PortraitLiveGuideActivity : ComponentActivity() {

    companion object {
        const val EXTRA_CHANNEL_ID = "CHANNEL_ID"

        fun createIntent(context: Context, channelId: Int): Intent {
            return Intent(context, PortraitLiveGuideActivity::class.java).putExtra(EXTRA_CHANNEL_ID, channelId)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isTv =
            (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        if (isTv) {
            finish()
            return
        }

        val channelId = intent.getIntExtra(EXTRA_CHANNEL_ID, -1)
        if (channelId < 0) {
            finish()
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            ChannelRepository.loadChannels(this@PortraitLiveGuideActivity)
        }

        // Default: tetap portrait saat user masih di halaman potret.
        // Hanya fullscreen overlay yang boleh mendorong landscape.
        applyPortraitGuideOrientation(fullscreenLandscape = false)

        setContent {
            MQLTVTheme {
                PortraitLiveGuideScreen(
                    initialChannelId = channelId,
                    onClose = { finish() },
                    onInlineFullscreenChanged = { landscape ->
                        applyPortraitGuideOrientation(landscape)
                        applyPortraitGuideSystemUi(landscape)
                    },
                )
            }
        }

        applyPortraitGuideSystemUi(fullscreenLandscape = false)
    }

    private fun applyPortraitGuideSystemUi(fullscreenLandscape: Boolean) {
        WindowCompat.setDecorFitsSystemWindows(window, !fullscreenLandscape)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.apply {
            if (fullscreenLandscape) {
                hide(WindowInsetsCompat.Type.statusBars())
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                show(WindowInsetsCompat.Type.statusBars())
            }
        }
    }

    private fun applyPortraitGuideOrientation(fullscreenLandscape: Boolean) {
        requestedOrientation = if (fullscreenLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    override fun onResume() {
        super.onResume()
        if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            applyPortraitGuideOrientation(fullscreenLandscape = false)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onPause() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }
}
