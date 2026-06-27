package com.sihiver.mqltv

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.ui.player.PlayerChannelListNavState
import com.sihiver.mqltv.ui.player.PlayerChannelListOverlay
import com.sihiver.mqltv.ui.player.handlePlayerChannelListKeyEvent

class ChannelListActivity : ComponentActivity() {

    companion object {
        const val EXTRA_CURRENT_CHANNEL_ID = "EXTRA_CURRENT_CHANNEL_ID"
        const val EXTRA_SELECTED_CHANNEL_ID = "EXTRA_SELECTED_CHANNEL_ID"

        fun createIntent(context: android.content.Context, currentChannelId: Int): Intent {
            return Intent(context, ChannelListActivity::class.java).apply {
                putExtra(EXTRA_CURRENT_CHANNEL_ID, currentChannelId)
            }
        }
    }

    private var currentChannelId: Int = -1

    private val showChannelList = mutableStateOf(true)
    private val headerSelected = mutableStateOf(false)
    private val categoryNavDirection = mutableStateOf(0)
    private val selectedCategory = mutableStateOf("all")
    private val selectedListIndex = mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val baseCallback = window.callback
        window.callback = object : Window.Callback by baseCallback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                return if (handlePlayerKeyEvent(event)) true else baseCallback.dispatchKeyEvent(event)
            }
        }

        val isTvDevice = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION

        // Keep playback underneath visible and avoid transition flicker.
        window.setWindowAnimations(0)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (isTvDevice) {
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                // On mobile, keep navigation bar visible so BACK/Home buttons work.
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        } catch (_: Exception) {
            // Ignore
        }

        // Make system back behave like DPAD back (dismiss list first).
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                showChannelList.value = false
                headerSelected.value = false
                categoryNavDirection.value = 0
            }
        })

        ChannelRepository.loadChannels(this)
        ChannelRepository.loadFavorites(this)

        currentChannelId = intent.getIntExtra(EXTRA_CURRENT_CHANNEL_ID, -1)
        val initialOverlayCat = ChannelRepository.resolveInitialChannelListOverlayCategory(this, currentChannelId)
        selectedCategory.value = initialOverlayCat
        selectedListIndex.value =
            ChannelRepository.getInitialChannelListOverlayListIndex(currentChannelId, initialOverlayCat)

        val root = ComposeView(this).apply {
            setContent {
                val visible by showChannelList

                LaunchedEffect(visible) {
                    if (!visible) {
                        setResult(RESULT_CANCELED)
                        finish()
                    }
                }

                PlayerChannelListOverlay(
                    nav = PlayerChannelListNavState(
                        showChannelList = showChannelList,
                        headerSelected = headerSelected,
                        categoryNavDirection = categoryNavDirection,
                        selectedCategory = selectedCategory,
                        selectedListIndex = selectedListIndex,
                    ),
                    currentChannelId = currentChannelId,
                    onPlayChannel = { ch ->
                        returnResult(ch)
                    },
                )
            }
        }

        setContentView(root)
    }

    private fun handlePlayerKeyEvent(event: KeyEvent): Boolean {
        return handlePlayerChannelListKeyEvent(
            event = event,
            currentChannelId = currentChannelId,
            nav = PlayerChannelListNavState(
                showChannelList = showChannelList,
                headerSelected = headerSelected,
                categoryNavDirection = categoryNavDirection,
                selectedCategory = selectedCategory,
                selectedListIndex = selectedListIndex,
            ),
            onPlayChannel = { ch -> returnResult(ch) },
        )
    }

    private fun returnResult(channel: Channel) {
        if (channel.id == currentChannelId) {
            showChannelList.value = false
            return
        }
        ChannelRepository.loadChannels(this)
        val overlayKey = selectedCategory.value.trim()

        // Tab overlay "all" tetap ALL_CHANNELS — jangan turunkan ke group-title channel (mis. Local)
        // saat pilih RCTI/SCTV, supaya zapping & buka ulang overlay tidak loncat kategori.
        val tabKey = ChannelRepository.liveGridTabKeyAfterOverlayChannelPick(overlayKey, channel)

        ChannelRepository.setPendingLiveGridCategoryTab(this, tabKey)
        ChannelRepository.setLastLiveGridTabWhenOpeningPlayer(this, tabKey)
        setResult(
            RESULT_OK,
            Intent().putExtra(EXTRA_SELECTED_CHANNEL_ID, channel.id),
        )
        finish()
    }
}
