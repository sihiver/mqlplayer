package com.sihiver.mqltv

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.ui.player.ChannelOverlayAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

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
    private var selectedCategory: String = "all"
    private var categoryKeys = listOf<String>()
    
    private lateinit var recyclerChannels: RecyclerView
    private lateinit var tvHeaderCategory: TextView
    private lateinit var headerContainer: View
    private lateinit var viewOutsideClick: View
    
    private lateinit var adapter: ChannelOverlayAdapter
    private var allChannels = listOf<Channel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val isTvDevice = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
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
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        } catch (_: Exception) {}

        setContentView(R.layout.activity_channel_list)

        recyclerChannels = findViewById(R.id.recycler_channels)
        tvHeaderCategory = findViewById(R.id.tv_header_category)
        headerContainer = findViewById(R.id.header_container)
        viewOutsideClick = findViewById(R.id.view_outside_click)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                setResult(RESULT_CANCELED)
                finish()
            }
        })

        viewOutsideClick.isFocusable = false
        viewOutsideClick.isFocusableInTouchMode = false
        viewOutsideClick.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }

        headerContainer.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        cycleCategory(-1)
                        return@setOnKeyListener true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        cycleCategory(1)
                        return@setOnKeyListener true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        recyclerChannels.requestFocus()
                        return@setOnKeyListener true
                    }
                }
            }
            false
        }

        // Muat data disk di IO thread agar tidak blok main thread, lalu setup UI di main
        lifecycleScope.launch(Dispatchers.IO) {
            ChannelRepository.loadChannels(this@ChannelListActivity)
            ChannelRepository.loadFavorites(this@ChannelListActivity)
            withContext(Dispatchers.Main) {
                currentChannelId = intent.getIntExtra(EXTRA_CURRENT_CHANNEL_ID, -1)
                selectedCategory = ChannelRepository.resolveInitialChannelListOverlayCategory(this@ChannelListActivity, currentChannelId)
                allChannels = ChannelRepository.getAllChannels()
                categoryKeys = ChannelRepository.getChannelListOverlayCategoryKeys(currentChannelId)
                if (categoryKeys.isEmpty()) categoryKeys = listOf("all")
                setupRecyclerView()
                updateHeaderAndList()
                setInitialFocus()
            }
        }
    }
    
    private fun setupRecyclerView() {
        adapter = ChannelOverlayAdapter(
            channels = emptyList(),
            currentChannelId = currentChannelId,
            favoriteIds = ChannelRepository.getFavorites().map { it.id }.toSet(),
            selectedCategory = selectedCategory
        ) { channel ->
            returnResult(channel)
        }
        
        recyclerChannels.layoutManager = LinearLayoutManager(this)
        recyclerChannels.adapter = adapter
    }

    private fun cycleCategory(delta: Int) {
        val currentIndex = categoryKeys.indexOf(selectedCategory).let { if (it >= 0) it else 0 }
        val newIndex = (currentIndex + delta).mod(categoryKeys.size)
        selectedCategory = categoryKeys[newIndex]
        updateHeaderAndList()
    }

    private fun updateHeaderAndList() {
        tvHeaderCategory.text = categoryLabel(selectedCategory)
        
        val filteredChannels = ChannelRepository.getFilteredChannelsForOverlayCategoryKey(selectedCategory, currentChannelId)
        adapter.updateData(filteredChannels, selectedCategory)
    }

    private fun setInitialFocus() {
        val initialIndex = ChannelRepository.getInitialChannelListOverlayListIndex(currentChannelId, selectedCategory)
        if (initialIndex >= 0 && initialIndex < (recyclerChannels.adapter?.itemCount ?: 0)) {
            recyclerChannels.layoutManager?.scrollToPosition(initialIndex)
            recyclerChannels.postDelayed({
                recyclerChannels.findViewHolderForAdapterPosition(initialIndex)?.itemView?.requestFocus()
                    ?: recyclerChannels.requestFocus()
            }, 100)
        } else {
            recyclerChannels.postDelayed({ recyclerChannels.requestFocus() }, 100)
        }
    }

    private fun returnResult(channel: Channel) {
        if (channel.id == currentChannelId) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        val overlayKey = selectedCategory.trim()
        val tabKey = ChannelRepository.liveGridTabKeyAfterOverlayChannelPick(overlayKey, channel)
        ChannelRepository.setPendingLiveGridCategoryTab(this, tabKey)
        ChannelRepository.setLastLiveGridTabWhenOpeningPlayer(this, tabKey)

        // Jeda singkat (20ms) agar efek ripple/seleksi tervisualisasi, dibatalkan otomatis jika activity destroyed
        lifecycleScope.launch {
            delay(20)
            setResult(
                RESULT_OK,
                Intent().putExtra(EXTRA_SELECTED_CHANNEL_ID, channel.id),
            )
            finish()
        }
    }


    private fun categoryLabel(key: String): String {
        return when {
            key == "all" -> "Semua Channel"
            key == "favorites" -> "Favorit"
            key == "recent" -> "Terakhir Ditonton"
            key.trim().equals("event", ignoreCase = true) -> "EVENTS"
            key.trim().equals("movie", ignoreCase = true) -> "MOVIES"
            else -> key
        }
    }
}
