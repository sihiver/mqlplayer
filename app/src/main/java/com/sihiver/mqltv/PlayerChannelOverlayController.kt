package com.sihiver.mqltv

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.ChannelRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.Executors

class PlayerChannelOverlayController(
    private val activity: Activity,
    private val rootLayout: ViewGroup,
    private val launcher: PlayerLauncher
) {

    fun interface PlayerLauncher {
        fun play(channel: Channel)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val revisionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var manualRefreshInFlight = false

    private var root: FrameLayout? = null
    private var scrim: View? = null
    private var panel: View? = null
    private var infoCard: View? = null
    private var header: View? = null
    private var categoryText: TextView? = null
    private var list: RecyclerView? = null

    private var infoLogoImg: ImageView? = null
    private var infoLogoText: TextView? = null
    private var infoNumber: TextView? = null
    private var infoTitle: TextView? = null
    private var infoProgress: ProgressBar? = null
    private var infoNowTime: TextView? = null
    private var infoNowTitle: TextView? = null
    private var infoNextTime: TextView? = null
    private var infoNextTitle: TextView? = null

    private var typedNumberView: TextView? = null

    private val adapter = ChannelAdapter()

    @Volatile
    private var allChannels: List<Channel> = emptyList()
    private val categories = ArrayList<String>()
    private val byCategory = LinkedHashMap<String, ArrayList<Channel>>()
    private var categoryIndex = 0

    private var currentId = 0
    private val numberBuffer = StringBuilder(4)
    private val hideInfoRunnable = Runnable { hideInfo() }
    private val commitNumberRunnable = Runnable { commitPendingChannelNumber() }
    private val hideNumberRunnable = Runnable { hideTypedNumber() }

    init {
        val overlayView = LayoutInflater.from(activity).inflate(
            R.layout.view_player_channel_overlay,
            rootLayout,
            false
        )
        rootLayout.addView(overlayView)

        root = overlayView.findViewById(R.id.player_channel_overlay_root)
        scrim = overlayView.findViewById(R.id.player_channel_overlay_scrim)
        panel = overlayView.findViewById(R.id.player_channel_overlay_panel)
        infoCard = overlayView.findViewById(R.id.player_channel_overlay_info)
        header = overlayView.findViewById(R.id.player_channel_overlay_header)
        categoryText = overlayView.findViewById(R.id.player_channel_overlay_category)
        list = overlayView.findViewById(R.id.player_channel_overlay_list)

        val infoLogo: View? = overlayView.findViewById(R.id.player_channel_overlay_info_logo)
        if (infoLogo != null) {
            infoLogoImg = infoLogo.findViewById(R.id.player_channel_overlay_info_logo_img)
            infoLogoText = infoLogo.findViewById(R.id.player_channel_overlay_info_logo_text)
        }
        infoNumber = overlayView.findViewById(R.id.player_channel_overlay_info_number)
        infoTitle = overlayView.findViewById(R.id.player_channel_overlay_info_title)
        infoProgress = overlayView.findViewById(R.id.player_channel_overlay_info_progress)
        infoNowTime = overlayView.findViewById(R.id.player_channel_overlay_info_now_time)
        infoNowTitle = overlayView.findViewById(R.id.player_channel_overlay_info_now_title)
        infoNextTime = overlayView.findViewById(R.id.player_channel_overlay_info_next_time)
        infoNextTitle = overlayView.findViewById(R.id.player_channel_overlay_info_next_title)

        val numberBadgeView = LayoutInflater.from(activity).inflate(
            R.layout.view_player_live_badge_number,
            rootLayout,
            false
        )
        rootLayout.addView(numberBadgeView)
        typedNumberView = numberBadgeView.findViewById(R.id.player_overlay_typed_number)

        list?.apply {
            layoutManager = LinearLayoutManager(activity, LinearLayoutManager.VERTICAL, false)
            adapter = this@PlayerChannelOverlayController.adapter
            setHasFixedSize(false)
            setItemViewCacheSize(18)
            itemAnimator = null
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            isFocusable = true
            isFocusableInTouchMode = true
        }

        header?.apply {
            isFocusable = false
            isFocusableInTouchMode = false
        }
        categoryText?.apply {
            isFocusable = false
            isFocusableInTouchMode = false
        }

        overlayView.findViewById<View?>(R.id.player_channel_overlay_arrow_left)?.setOnClickListener { prevCategory() }
        overlayView.findViewById<View?>(R.id.player_channel_overlay_arrow_right)?.setOnClickListener { nextCategory() }

        root?.setOnClickListener { hide() }
        scrim?.setOnClickListener { hide() }

        adapter.onFocusChanged = { pos ->
            focusedAdapterPosition = pos
        }
        adapter.listener = object : ChannelAdapter.Listener {
            override fun onChannelFocused(c: Channel, absoluteIndex: Int) {
                bindInfo(c, absoluteIndex)
            }

            override fun onChannelClicked(c: Channel) {
                playChannelIfChanged(c)
            }
        }

        loadChannelsAsync()

        // Auto-reload overlay list whenever playlist data changes.
        revisionScope.launch {
            ChannelRepository.channelsRevision.drop(1).collectLatest {
                delay(200)
                loadChannelsAsync()
            }
        }
        overlayView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                revisionScope.cancel()
            }
        })
    }

    fun destroy() {
        revisionScope.cancel()
        mainHandler.removeCallbacks(hideInfoRunnable)
        mainHandler.removeCallbacks(commitNumberRunnable)
        mainHandler.removeCallbacks(hideNumberRunnable)
        pendingFocusRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingFocusRunnable = null
        worker.shutdownNow()
    }

    private fun triggerManualRefresh() {
        if (manualRefreshInFlight) return
        manualRefreshInFlight = true
        Toast.makeText(activity, "Memperbarui daftar saluran...", Toast.LENGTH_SHORT).show()
        ChannelRepository.warmUpOrRevalidateAsync(activity.applicationContext, force = true) { ok, count ->
            manualRefreshInFlight = false
            if (activity.isFinishing) return@warmUpOrRevalidateAsync
            val msg = if (ok) "Daftar saluran diperbarui ($count saluran)" else "Gagal memperbarui saluran. Periksa koneksi."
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    fun setCurrentChannelId(id: Int) {
        currentId = id
        adapter.setCurrentId(id)
        val channel = allChannels.find { it.id == id }
        if (channel != null) {
            val idx = allChannels.indexOf(channel)
            if (!isVisible()) {
                showInfoOnly(channel, idx)
            } else {
                infoCard?.visibility = View.GONE
            }
        }
    }

    fun isVisible(): Boolean {
        return root?.visibility == View.VISIBLE && panel?.visibility == View.VISIBLE
    }

    fun show() {
        mainHandler.removeCallbacks(hideInfoRunnable)
        infoCard?.visibility = View.GONE
        root?.visibility = View.VISIBLE
        panel?.visibility = View.VISIBLE
        scrim?.visibility = View.VISIBLE
        focusCurrentChannel()
    }

    fun hide() {
        root?.visibility = View.GONE
        panel?.visibility = View.GONE
        scrim?.visibility = View.GONE
        infoCard?.visibility = View.GONE
        mainHandler.removeCallbacks(hideInfoRunnable)
        pendingFocusRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingFocusRunnable = null
        pendingFocusPosition = RecyclerView.NO_POSITION
    }

    fun showInfoOnly(channel: Channel, absoluteIndex: Int) {
        if (isVisible()) {
            infoCard?.visibility = View.GONE
            return
        }
        root?.visibility = View.VISIBLE
        panel?.visibility = View.GONE
        scrim?.visibility = View.GONE
        bindInfo(channel, absoluteIndex)
        infoCard?.visibility = View.VISIBLE

        mainHandler.removeCallbacks(hideInfoRunnable)
        mainHandler.postDelayed(hideInfoRunnable, 3500)
    }

    fun hideInfo() {
        infoCard?.visibility = View.GONE
        if (!isVisible()) {
            root?.visibility = View.GONE
        }
    }

    private fun bindInfo(c: Channel, absoluteIndex: Int) {
        infoNumber?.text = String.format(Locale.US, "%03d", absoluteIndex + 1)
        infoTitle?.text = c.name

        if (c.logo.isNotBlank()) {
            infoLogoImg?.visibility = View.VISIBLE
            infoLogoText?.visibility = View.GONE
            infoLogoImg?.load(c.logo)
        } else {
            infoLogoImg?.visibility = View.GONE
            infoLogoText?.visibility = View.VISIBLE
            infoLogoText?.text = c.name.take(1).uppercase(Locale.US)
        }

        val now = Date()
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        infoNowTime?.text = timeFmt.format(now)
        infoNowTitle?.text = "Siaran Langsung"
        infoNextTime?.text = ""
        infoNextTitle?.text = ""
        infoProgress?.progress = 50
    }

    private fun isLocalGroup(group: String?): Boolean {
        if (group == null) return false
        val u = group.trim().uppercase(Locale.US)
        return u == "LOCAL" || u.startsWith("LOCAL ") || u.startsWith("LOCAL|") ||
                u.contains("|LOCAL") || u.contains("LOCAL|")
    }

    private fun isSportsGroup(group: String?): Boolean {
        if (group == null) return false
        val u = group.trim().uppercase(Locale.US)
        return u.contains("SPORT") || u.contains("OLAHRAGA")
    }

    private fun loadChannelsAsync() {
        worker.execute {
            ChannelRepository.ensureLoaded(activity.applicationContext)
            val channels = ChannelRepository.getAllChannels()

            // 1. Sort "Semua Saluran" list to match front page: Local -> Sports -> Rest
            val allSorted = ArrayList<Channel>(channels.size)
            val localChannels = ArrayList<Channel>()
            val sportsChannels = ArrayList<Channel>()
            val restChannels = ArrayList<Channel>()
            for (c in channels) {
                when {
                    isLocalGroup(c.category) -> localChannels.add(c)
                    isSportsGroup(c.category) -> sportsChannels.add(c)
                    else -> restChannels.add(c)
                }
            }
            allSorted.addAll(localChannels)
            allSorted.addAll(sportsChannels)
            allSorted.addAll(restChannels)

            allChannels = allSorted

            // 2. Build categories: Semua Saluran -> Local -> Sports -> Others
            val rawCategories = LinkedHashMap<String, ArrayList<Channel>>()
            for (c in channels) {
                val g = c.category.trim().ifBlank { "Lainnya" }
                rawCategories.getOrPut(g) { ArrayList() }.add(c)
            }

            val catMap = LinkedHashMap<String, ArrayList<Channel>>()
            catMap["Semua Saluran"] = allSorted

            // Add Local categories first
            for ((key, list) in rawCategories) {
                if (isLocalGroup(key)) {
                    catMap[key] = list
                }
            }
            // Add Sports categories right after Local
            for ((key, list) in rawCategories) {
                if (isSportsGroup(key) && !catMap.containsKey(key)) {
                    catMap[key] = list
                }
            }
            // Add the remaining categories in stable order
            for ((key, list) in rawCategories) {
                if (!catMap.containsKey(key)) {
                    catMap[key] = list
                }
            }

            mainHandler.post {
                val prevCategory = categories.getOrNull(categoryIndex)
                categories.clear()
                categories.addAll(catMap.keys)
                byCategory.clear()
                byCategory.putAll(catMap)
                categoryIndex = prevCategory?.let { categories.indexOf(it) }?.takeIf { it >= 0 } ?: 0
                updateCategoryDisplay()
            }
        }
    }

    private fun updateCategoryDisplay() {
        if (categories.isEmpty()) return
        val cat = categories[categoryIndex]
        categoryText?.text = cat
        val listChannels = byCategory[cat] ?: emptyList<Channel>()
        adapter.submit(listChannels)
    }

    private var pendingFocusPosition = RecyclerView.NO_POSITION
    private var focusedAdapterPosition = RecyclerView.NO_POSITION
    private var focusRetryCount = 0
    private var pendingFocusRunnable: Runnable? = null
    private var lastDirectionalNavAtMs = 0L
    private var lastDirectionalNavKey = KeyEvent.KEYCODE_UNKNOWN

    private fun shouldThrottleDirectionalNav(key: Int, repeat: Int, eventTime: Long): Boolean {
        if (repeat <= 0) {
            lastDirectionalNavKey = key
            lastDirectionalNavAtMs = eventTime
            return false
        }
        if (key != lastDirectionalNavKey) {
            lastDirectionalNavKey = key
            lastDirectionalNavAtMs = eventTime
            return false
        }
        if (eventTime - lastDirectionalNavAtMs < 150L) {
            return true
        }
        lastDirectionalNavAtMs = eventTime
        return false
    }

    private fun prevCategory() {
        if (categories.isEmpty()) return
        categoryIndex = if (categoryIndex > 0) categoryIndex - 1 else categories.size - 1
        updateCategoryDisplay()
        focusCurrentChannel()
    }

    private fun nextCategory() {
        if (categories.isEmpty()) return
        categoryIndex = if (categoryIndex < categories.size - 1) categoryIndex + 1 else 0
        updateCategoryDisplay()
        focusCurrentChannel()
    }

    private fun focusCurrentChannel() {
        val cat = categories.getOrNull(categoryIndex) ?: return
        val listChannels = byCategory[cat] ?: return
        val idx = listChannels.indexOfFirst { it.id == currentId }
        val targetPos = if (idx >= 0) idx else 0
        focusAdapterPosition(targetPos)
    }

    private fun focusAdapterPosition(target: Int) {
        val l = list ?: return
        val count = adapter.itemCount
        if (count <= 0) return
        val pos = target.coerceIn(0, count - 1)

        pendingFocusRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingFocusPosition = pos
        focusedAdapterPosition = pos
        focusRetryCount = 0

        l.scrollToPosition(pos)
        l.post { requestFocusForPosition(pos) }
    }

    private fun requestFocusForPosition(pos: Int) {
        val l = list ?: return
        if (pos != pendingFocusPosition) return

        val vh = l.findViewHolderForAdapterPosition(pos)
        if (vh?.itemView != null && vh.itemView.requestFocus()) {
            focusRetryCount = 0
            pendingFocusPosition = RecyclerView.NO_POSITION
            pendingFocusRunnable = null
            focusedAdapterPosition = pos
            return
        }

        attemptFocusRetry(pos)
    }

    private fun attemptFocusRetry(pos: Int) {
        val l = list ?: return
        if (pos != pendingFocusPosition) return

        if (focusRetryCount >= 12) {
            val child = l.getChildAt(0)
            if (child != null && child.requestFocus()) {
                val adapterPos = l.getChildAdapterPosition(child)
                if (adapterPos != RecyclerView.NO_POSITION) focusedAdapterPosition = adapterPos
            }
            pendingFocusPosition = RecyclerView.NO_POSITION
            return
        }

        focusRetryCount++
        val delay = 25L + (focusRetryCount * 10L)
        val runnable = Runnable {
            if (pos != pendingFocusPosition) return@Runnable
            val vh = l.findViewHolderForAdapterPosition(pos)
            if (vh?.itemView != null && vh.itemView.requestFocus()) {
                focusRetryCount = 0
                pendingFocusPosition = RecyclerView.NO_POSITION
                pendingFocusRunnable = null
                focusedAdapterPosition = pos
            } else {
                attemptFocusRetry(pos)
            }
        }
        pendingFocusRunnable = runnable
        mainHandler.postDelayed(runnable, delay)
    }

    private fun moveFocusByDelta(delta: Int) {
        val l = list ?: return
        val count = adapter.itemCount
        if (count <= 0) return

        val currentFocus = activity.currentFocus
        if (currentFocus == l) {
            var startPos = focusedAdapterPosition
            if (startPos == RecyclerView.NO_POSITION) startPos = adapter.findPositionById(currentId)
            if (startPos == RecyclerView.NO_POSITION) startPos = 0
            focusAdapterPosition(startPos)
            return
        }

        var current = RecyclerView.NO_POSITION
        if (currentFocus != null) {
            val item = l.findContainingItemView(currentFocus)
            if (item != null) {
                current = l.getChildAdapterPosition(item)
            }
        }
        if (current == RecyclerView.NO_POSITION) {
            current = focusedAdapterPosition
        }
        if (current == RecyclerView.NO_POSITION) {
            current = adapter.findPositionById(currentId)
        }
        if (current == RecyclerView.NO_POSITION) {
            current = 0
        }

        val next = current + delta
        if (next !in 0 until count) {
            return
        }

        var stepPx = 0
        val refChild = (if (currentFocus != null) l.findContainingItemView(currentFocus) else null)
            ?: if (l.childCount > 0) l.getChildAt(0) else null
        if (refChild != null) {
            val lp = refChild.layoutParams as? RecyclerView.LayoutParams
            stepPx = refChild.height + (lp?.let { it.topMargin + it.bottomMargin } ?: 0)
        }
        if (stepPx <= 0) {
            stepPx = Math.round(56f * activity.resources.displayMetrics.density)
        }

        var vh = l.findViewHolderForAdapterPosition(next)
        if (vh == null) {
            l.scrollBy(0, if (delta > 0) stepPx else -stepPx)
            vh = l.findViewHolderForAdapterPosition(next)
        }

        val itemView = vh?.itemView
        if (itemView != null) {
            val lp = itemView.layoutParams as? RecyclerView.LayoutParams
            val topMargin = lp?.topMargin ?: 0
            val bottomMargin = lp?.bottomMargin ?: 0
            val itemTop = itemView.top - topMargin
            val itemBottom = itemView.bottom + bottomMargin
            val minTop = l.paddingTop
            val maxBottom = l.height - l.paddingBottom

            if (itemTop < minTop) {
                l.scrollBy(0, itemTop - minTop)
            } else if (itemBottom > maxBottom) {
                l.scrollBy(0, itemBottom - maxBottom)
            }

            if (itemView.requestFocus()) {
                focusedAdapterPosition = next
                pendingFocusPosition = RecyclerView.NO_POSITION
                pendingFocusRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingFocusRunnable = null
                return
            }
        }

        focusAdapterPosition(next)
    }

    private fun playChannelIfChanged(channel: Channel) {
        currentId = channel.id
        adapter.setCurrentId(currentId)
        launcher.play(channel)
        val idx = allChannels.indexOf(channel)
        // Selecting a channel from the list closes the overlay and shows the info banner.
        if (isVisible()) hide()
        showInfoOnly(channel, idx)
    }

    private var backConsumedOnDown = false

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode

        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (numberBuffer.isNotEmpty()) {
                    clearTypedNumber()
                    backConsumedOnDown = true
                    return true
                }
                if (isVisible()) {
                    hide()
                    backConsumedOnDown = true
                    return true
                }
                backConsumedOnDown = false
                return false
            } else if (event.action == KeyEvent.ACTION_UP) {
                if (backConsumedOnDown) {
                    backConsumedOnDown = false
                    return true
                }
            }
            return false
        }

        if (event.action != KeyEvent.ACTION_DOWN) return false

        // Number input
        val digit = digitFromKeyCode(keyCode)
        if (digit != null) {
            handleNumberDigit(digit)
            return true
        }

        if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
            if (numberBuffer.isNotEmpty()) {
                numberBuffer.deleteCharAt(numberBuffer.length - 1)
                updateTypedNumberUi()
                mainHandler.removeCallbacks(commitNumberRunnable)
                mainHandler.removeCallbacks(hideNumberRunnable)
                if (numberBuffer.isNotEmpty()) {
                    mainHandler.postDelayed(commitNumberRunnable, 1200)
                    mainHandler.postDelayed(hideNumberRunnable, 2000)
                } else {
                    hideTypedNumber()
                }
                return true
            }
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            keyCode == KeyEvent.KEYCODE_BUTTON_A
        ) {
            if (numberBuffer.isNotEmpty()) {
                commitPendingChannelNumber()
                return true
            }
            if (isVisible()) {
                val focused = list?.findFocus()
                if (focused != null) {
                    focused.performClick()
                    return true
                }
                val ch = adapter.getSelectedChannel()
                if (ch != null) {
                    playChannelIfChanged(ch)
                    return true
                }
                return true
            } else {
                show()
                return true
            }
        }

        // Overlay is visible
        if (isVisible()) {
            val repeat = event.repeatCount
            when (keyCode) {
                KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_PROG_YELLOW -> {
                    if (event.action == KeyEvent.ACTION_DOWN && repeat == 0) triggerManualRefresh()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (shouldThrottleDirectionalNav(keyCode, repeat, event.eventTime)) return true
                    prevCategory()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (shouldThrottleDirectionalNav(keyCode, repeat, event.eventTime)) return true
                    nextCategory()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (shouldThrottleDirectionalNav(keyCode, repeat, event.eventTime)) return true
                    moveFocusByDelta(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (shouldThrottleDirectionalNav(keyCode, repeat, event.eventTime)) return true
                    moveFocusByDelta(1)
                    return true
                }
            }
            return false
        }

        // Overlay is not visible
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                // Channel prev in active live category
                changeChannelRelative(-1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                // Channel next in active live category
                changeChannelRelative(1)
                return true
            }
            KeyEvent.KEYCODE_INFO -> {
                val current = allChannels.find { it.id == currentId }
                if (current != null) {
                    val idx = allChannels.indexOf(current)
                    showInfoOnly(current, idx)
                }
                return true
            }
        }

        return false
    }

    private fun changeChannelRelative(delta: Int) {
        val ordered = ChannelRepository.getChannelsOrderedForActiveLiveTab(activity, currentId)
            .ifEmpty { allChannels }
        if (ordered.isEmpty()) return
        val currentIdx = ordered.indexOfFirst { it.id == currentId }
        val newIdx = if (currentIdx >= 0) {
            (currentIdx + delta + ordered.size) % ordered.size
        } else {
            0
        }
        val target = ordered[newIdx]
        playChannelIfChanged(target)
    }

    private fun digitFromKeyCode(keyCode: Int): Int? {
        return when (keyCode) {
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> 0
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> 1
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> 2
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> 3
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> 4
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> 5
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> 6
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> 7
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> 8
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> 9
            else -> null
        }
    }

    private fun handleNumberDigit(digit: Int) {
        android.util.Log.d("PlayerOverlay", "handleNumberDigit: $digit, current buffer before: $numberBuffer")
        if (numberBuffer.length >= 4) {
            numberBuffer.delete(0, numberBuffer.length - 3)
        }
        numberBuffer.append(digit)
        android.util.Log.d("PlayerOverlay", "handleNumberDigit: buffer now: $numberBuffer")
        updateTypedNumberUi()

        mainHandler.removeCallbacks(commitNumberRunnable)
        mainHandler.removeCallbacks(hideNumberRunnable)
        mainHandler.postDelayed(commitNumberRunnable, 1500)
        mainHandler.postDelayed(hideNumberRunnable, 2500)
    }

    private fun updateTypedNumberUi() {
        if (typedNumberView == null) return
        if (numberBuffer.isEmpty()) {
            typedNumberView?.visibility = View.GONE
            return
        }
        typedNumberView?.apply {
            text = numberBuffer.toString()
            visibility = View.VISIBLE
            bringToFront()
        }
    }

    private fun clearTypedNumber() {
        numberBuffer.setLength(0)
        mainHandler.removeCallbacks(commitNumberRunnable)
        mainHandler.removeCallbacks(hideNumberRunnable)
        hideTypedNumber()
    }

    private fun commitPendingChannelNumber() {
        android.util.Log.d("PlayerOverlay", "commitPendingChannelNumber: buffer=$numberBuffer")
        if (numberBuffer.isEmpty()) return
        val num = numberBuffer.toString().toIntOrNull() ?: return
        numberBuffer.setLength(0)

        mainHandler.removeCallbacks(commitNumberRunnable)
        mainHandler.removeCallbacks(hideNumberRunnable)
        mainHandler.postDelayed(hideNumberRunnable, 650L)

        if (num <= 0) return

        val targetIdx = num - 1
        val targetList = ChannelRepository.getChannelsOrderedForActiveLiveTab(activity, currentId)
            .ifEmpty { allChannels }
        android.util.Log.d("PlayerOverlay", "commitPendingChannelNumber: targetIdx=$targetIdx, targetList.size=${targetList.size}")
        if (targetIdx in targetList.indices) {
            val ch = targetList[targetIdx]
            android.util.Log.d("PlayerOverlay", "commitPendingChannelNumber: playing ch #${targetIdx+1} ${ch.name}")
            playChannelIfChanged(ch)
            if (isVisible()) {
                val currentCat = categories.getOrNull(categoryIndex)
                val currentList = if (currentCat != null) byCategory[currentCat] else null
                if (currentList != null && currentList.any { it.id == ch.id }) {
                    focusCurrentChannel()
                } else {
                    categoryIndex = 0
                    updateCategoryDisplay()
                    focusCurrentChannel()
                }
            }
        } else {
            Toast.makeText(activity, "Channel $num tidak ada", Toast.LENGTH_SHORT).show()
            android.util.Log.w("PlayerOverlay", "commitPendingChannelNumber: targetIdx $targetIdx OUT OF RANGE (0..${targetList.size - 1})")
        }
    }

    private fun currentCategoryChannels(): List<Channel>? {
        if (categories.isEmpty() || categoryIndex !in categories.indices) return null
        return byCategory[categories[categoryIndex]]
    }

    private fun hideTypedNumber() {
        typedNumberView?.visibility = View.GONE
        numberBuffer.setLength(0)
    }

    private class ChannelAdapter : RecyclerView.Adapter<ChannelAdapter.VH>() {
        interface Listener {
            fun onChannelFocused(c: Channel, absoluteIndex: Int)
            fun onChannelClicked(c: Channel)
        }

        var listener: Listener? = null
        var onFocusChanged: ((Int) -> Unit)? = null
        private var currentId: Int = 0
        var selectedPosition: Int = 0
        private val items = ArrayList<Channel>()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long {
            if (position in items.indices) {
                return items[position].id.toLong()
            }
            return RecyclerView.NO_ID
        }

        fun setCurrentId(id: Int) {
            val prev = currentId
            if (prev == id) return
            val prevPos = findPositionById(prev)
            currentId = id
            val newPos = findPositionById(id)
            if (prevPos >= 0) notifyItemChanged(prevPos)
            if (newPos >= 0 && newPos != prevPos) notifyItemChanged(newPos)
        }

        fun getCurrentId(): Int = currentId

        fun findPositionById(id: Int): Int {
            if (id == 0) return -1
            return items.indexOfFirst { it.id == id }
        }

        fun getSelectedChannel(): Channel? {
            if (selectedPosition in items.indices) {
                return items[selectedPosition]
            }
            return items.firstOrNull()
        }

        fun submit(newItems: List<Channel>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(
                R.layout.item_player_channel_overlay_row,
                parent,
                false
            )
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val c = items[position]
            holder.number.text = String.format(Locale.US, "%03d", position + 1)
            holder.title.text = c.name

            val group = c.category.trim().ifBlank { "LIVE TV" }
            holder.subtitle?.text = "Siaran Langsung · $group"
            val now = System.currentTimeMillis()
            val p = ((now / 1000L) % 1000L).toInt()
            holder.progress?.progress = p

            val isCurrent = c.id != 0 && c.id == currentId
            holder.itemView.isActivated = isCurrent
            holder.itemView.isSelected = holder.itemView.hasFocus()

            if (c.logo.isNotBlank()) {
                holder.logoImg?.visibility = View.VISIBLE
                holder.logoText?.visibility = View.GONE
                holder.logoImg?.load(c.logo)
            } else {
                holder.logoImg?.visibility = View.GONE
                holder.logoText?.visibility = View.VISIBLE
                holder.logoText?.text = c.name.take(1).uppercase(Locale.US)
            }

            holder.itemView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                val fresh = if (pos != RecyclerView.NO_POSITION && pos in items.indices) items[pos] else c
                listener?.onChannelClicked(fresh)
            }

            holder.itemView.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_BUTTON_A)
                ) {
                    val pos = holder.bindingAdapterPosition
                    val fresh = if (pos != RecyclerView.NO_POSITION && pos in items.indices) items[pos] else c
                    listener?.onChannelClicked(fresh)
                    return@setOnKeyListener true
                }
                false
            }

            holder.itemView.setOnFocusChangeListener { _, hasFocus ->
                holder.itemView.isSelected = hasFocus
                if (hasFocus) {
                    val pos = holder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION && pos in items.indices) {
                        val fresh = items[pos]
                        selectedPosition = pos
                        onFocusChanged?.invoke(pos)
                        listener?.onChannelFocused(fresh, pos)
                    }
                }
            }
        }

        override fun getItemCount(): Int = items.size

        class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val number: TextView = itemView.findViewById(R.id.player_channel_row_number)
            val title: TextView = itemView.findViewById(R.id.player_channel_row_title)
            val logoImg: ImageView? = itemView.findViewById(R.id.player_channel_row_logo_img)
            val logoText: TextView? = itemView.findViewById(R.id.player_channel_row_logo_text)
            val subtitle: TextView? = itemView.findViewById(R.id.player_channel_row_subtitle)
            val progress: ProgressBar? = itemView.findViewById(R.id.player_channel_row_progress)
        }
    }
}

