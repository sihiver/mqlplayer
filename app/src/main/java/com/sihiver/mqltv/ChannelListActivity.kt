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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.ui.player.ChannelOverlayAdapter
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

        ChannelRepository.loadChannels(this)
        ChannelRepository.loadFavorites(this)

        currentChannelId = intent.getIntExtra(EXTRA_CURRENT_CHANNEL_ID, -1)
        selectedCategory = ChannelRepository.resolveInitialChannelListOverlayCategory(this, currentChannelId)
        
        allChannels = ChannelRepository.getAllChannels()
        categoryKeys = buildCategoryKeys(allChannels)
        if (categoryKeys.isEmpty()) {
            categoryKeys = listOf("all")
        }

        setupRecyclerView()
        updateHeaderAndList()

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
        
        // Initial focus
        val initialIndex = ChannelRepository.getInitialChannelListOverlayListIndex(currentChannelId, selectedCategory)
        if (initialIndex >= 0 && initialIndex < recyclerChannels.adapter!!.itemCount) {
            recyclerChannels.layoutManager?.scrollToPosition(initialIndex)
            recyclerChannels.postDelayed({
                recyclerChannels.findViewHolderForAdapterPosition(initialIndex)?.itemView?.requestFocus()
                    ?: recyclerChannels.requestFocus()
            }, 100)
        } else {
            recyclerChannels.postDelayed({
                recyclerChannels.requestFocus()
            }, 100)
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
        
        val filteredChannels = ChannelRepository.getFilteredChannelsForOverlayCategoryKey(selectedCategory)
        adapter.updateData(filteredChannels, selectedCategory)
    }

    private fun returnResult(channel: Channel) {
        if (channel.id == currentChannelId) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        ChannelRepository.loadChannels(this)
        val overlayKey = selectedCategory.trim()
        val tabKey = ChannelRepository.liveGridTabKeyAfterOverlayChannelPick(overlayKey, channel)
        ChannelRepository.setPendingLiveGridCategoryTab(this, tabKey)
        ChannelRepository.setLastLiveGridTabWhenOpeningPlayer(this, tabKey)
        
        // Jeda sangat singkat (20ms) agar efek klik ripple/seleksi tervisualisasi
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            setResult(
                RESULT_OK,
                Intent().putExtra(EXTRA_SELECTED_CHANNEL_ID, channel.id),
            )
            finish()
        }, 20)
    }

    private fun buildCategoryKeys(channels: List<Channel>): List<String> {
        val categories = channels
            .map { it.category.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .filterNot { it.contains("movie", ignoreCase = true) || it.contains("radio", ignoreCase = true) }

        val priorityLabels = listOf("Local", "Sports")
        val usedLower = mutableSetOf<String>()
        val prioritized = mutableListOf<String>()
        for (label in priorityLabels) {
            val match = categories.firstOrNull { it.equals(label, ignoreCase = true) }
            if (match != null) {
                val key = match.lowercase(Locale.ROOT)
                if (key !in usedLower) {
                    usedLower.add(key)
                    prioritized.add(match)
                }
            }
        }
        val rest = categories
            .filter { it.lowercase(Locale.ROOT) !in usedLower }
            .sortedBy { it.lowercase(Locale.ROOT) }

        val ordered = prioritized + rest

        return buildList {
            add("all")
            add("favorites")
            add("recent")
            addAll(ordered)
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
