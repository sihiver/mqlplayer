package com.sihiver.mqltv

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.ChannelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.LinkedHashMap
import java.util.Locale

class LiveTvFragment : Fragment() {

    companion object {
        private const val CAT_ALL = "__ALL__"
        private const val ARG_IS_RADIO_MODE = "is_radio_mode"
        private const val GRID_SPAN_COUNT = 6
        private const val DPAD_REPEAT_THROTTLE_MS = 150L
        private const val FOCUS_RETRY_DELAY_MS = 45L
        private const val MAX_FOCUS_RETRIES = 12

        @JvmStatic
        fun newInstance(isRadioMode: Boolean = false): LiveTvFragment {
            return LiveTvFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_IS_RADIO_MODE, isRadioMode)
                }
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private var title: TextView? = null
    private var countText: TextView? = null
    private var time: TextView? = null
    private var wallpaperBg: ImageView? = null
    private var categoryAdapter: LiveTvCategoryAdapter? = null
    private var gridAdapter: LiveTvChannelGridAdapter? = null
    private var categoryList: RecyclerView? = null
    private var grid: RecyclerView? = null
    private var refreshBtn: View? = null
    private var manualRefreshInFlight = false

    private var selectedCategoryPosition = 0
    private var lastFocusedGridPosition = 0
    private var categoryUnlocked = false
    private var pendingGridFocusPos = RecyclerView.NO_POSITION
    private var gridFocusRetryCount = 0
    private var pendingGridFocusRunnable: Runnable? = null
    private var lastDirectionalNavAtMs = 0L
    private var lastDirectionalNavKey = KeyEvent.KEYCODE_UNKNOWN

    private val categoryKeys = ArrayList<String>()
    private val categoryLabels = ArrayList<String>()

    @Volatile
    private var allChannels: List<Channel> = emptyList()

    private val timeTicker = object : Runnable {
        override fun run() {
            time?.let {
                try {
                    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
                    it.text = fmt.format(TimeSync.getDate())
                } catch (_: Exception) {}
            }
            mainHandler.postDelayed(this, 30_000)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val v = inflater.inflate(R.layout.fragment_live_tv, container, false)
        val appContext = v.context.applicationContext

        title = v.findViewById(R.id.live_tv_title)
        countText = v.findViewById(R.id.live_tv_count)
        time = v.findViewById(R.id.live_tv_time)
        wallpaperBg = v.findViewById(R.id.live_tv_wallpaper)

        val settingsBtn = v.findViewById<View?>(R.id.live_tv_settings_btn)
        val refresh = v.findViewById<View?>(R.id.live_tv_refresh_btn)
        refreshBtn = refresh
        settingsBtn?.setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        refresh?.setOnClickListener { triggerManualRefresh() }
        refresh?.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    settingsBtn?.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    unlockAndFocusCategory()
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT -> true
                else -> false
            }
        }
        settingsBtn?.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && refresh != null) {
                refresh.requestFocus()
                return@setOnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
            ) {
                return@setOnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                unlockAndFocusCategory()
                return@setOnKeyListener true
            }
            false
        }

        wallpaperBg?.let { wp ->
            val cached = LauncherWallpaper.getCachedBitmap()
            if (cached != null) {
                wp.setImageBitmap(cached)
            } else {
                lifecycleScope.launch(Dispatchers.IO) {
                    val bmp = LauncherWallpaper.tryLoad(appContext)
                    if (bmp != null) {
                        withContext(Dispatchers.Main) {
                            wp.setImageBitmap(bmp)
                        }
                    }
                }
            }
        }

        mainHandler.removeCallbacks(timeTicker)
        mainHandler.post(timeTicker)

        categoryList = v.findViewById(R.id.live_tv_categories)
        categoryList?.apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            setHasFixedSize(false)
            setItemViewCacheSize(12)
            itemAnimator = null
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            val adapter = LiveTvCategoryAdapter { pos -> applyCategory(appContext, pos) }
            categoryAdapter = adapter
            this.adapter = adapter

            addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    view.setOnKeyListener { _, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        val repeat = event.repeatCount
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            (refresh ?: settingsBtn)?.requestFocus()
                            return@setOnKeyListener true
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            categoryAdapter?.flushPendingSelection()
                            lockCategoryFocus()
                            focusGridPosition(0)
                            return@setOnKeyListener true
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                            if (shouldThrottleDirectionalNav(keyCode, repeat, event.eventTime)) return@setOnKeyListener true
                            moveCategoryFocusByDelta(-1)
                            return@setOnKeyListener true
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (shouldThrottleDirectionalNav(keyCode, repeat, event.eventTime)) return@setOnKeyListener true
                            moveCategoryFocusByDelta(1)
                            return@setOnKeyListener true
                        }
                        false
                    }
                }

                override fun onChildViewDetachedFromWindow(view: View) {
                    view.setOnKeyListener(null)
                }
            })
        }

        grid = v.findViewById(R.id.live_tv_grid)
        grid?.apply {
            layoutManager = GridLayoutManager(context, GRID_SPAN_COUNT)
            setHasFixedSize(false)
            setItemViewCacheSize(24)
            itemAnimator = null
            clipToPadding = false
            val d = dpToPx(v)
            addItemDecoration(GridSpacingItemDecoration(d, d, d))
            preserveFocusAfterLayout = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            isFocusable = true
            isFocusableInTouchMode = true
            val adapter = LiveTvChannelGridAdapter()
            adapter.onChannelFocusChanged = { pos, _ ->
                lastFocusedGridPosition = pos
                pendingGridFocusPos = RecyclerView.NO_POSITION
                pendingGridFocusRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingGridFocusRunnable = null
            }
            gridAdapter = adapter
            this.adapter = adapter

            TopFade.attach(this, 28f * resources.displayMetrics.density)

            val gridKeyListener = View.OnKeyListener { _, keyCode, event ->
                handleGridKeyEvent(keyCode, event)
            }
            setOnKeyListener(gridKeyListener)

            addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    view.setOnKeyListener(gridKeyListener)
                }

                override fun onChildViewDetachedFromWindow(view: View) {
                    view.setOnKeyListener(null)
                }
            })
        }

        load(appContext)

        // Re-render whenever the repository publishes new playlist data
        // (background revalidation, manual refresh, login, etc.).
        viewLifecycleOwner.lifecycleScope.launch {
            ChannelRepository.channelsRevision.drop(1).collectLatest {
                delay(150)
                render(appContext, preserveState = true)
            }
        }

        return v
    }

    private fun load(context: Context) {
        lifecycleScope.launch(Dispatchers.IO) {
            // 1. Render disk cache immediately.
            ChannelRepository.ensureLoaded(context)
            val cachedEmpty = ChannelRepository.getAllChannels().isEmpty()
            if (!cachedEmpty) {
                render(context, preserveState = false)
                // 2. Stale-while-revalidate (no-op while the 3-minute TTL is fresh).
                ChannelRepository.warmUpOrRevalidateAsync(context, force = false)
                return@launch
            }
            // 3. Cold start without cache: fetch blocking, then render.
            try {
                ChannelRepository.syncAllPlaylistsFromServer(context, forceFullFetch = true)
            } catch (_: Exception) {}
            render(context, preserveState = false)
        }
    }

    private suspend fun render(context: Context, preserveState: Boolean) {
        val all = withContext(Dispatchers.IO) { ChannelRepository.getAllChannels() }
        withContext(Dispatchers.Default) {
            val isRadioMode = arguments?.getBoolean(ARG_IS_RADIO_MODE, false) ?: false
            val filtered = ArrayList<Channel>()
            for (c in all) {
                val isRadio = c.category.contains("radio", ignoreCase = true)
                if (isRadioMode == isRadio) {
                    filtered.add(c)
                }
            }
            val cats = buildCategories(filtered)
            withContext(Dispatchers.Main) {
                if (view == null) return@withContext
                val prevKey = categoryKeys.getOrNull(selectedCategoryPosition)
                val gridHadFocus = grid?.hasFocus() == true
                val prevFocusPos = lastFocusedGridPosition

                allChannels = filtered
                categoryKeys.clear()
                categoryKeys.addAll(cats.keys)
                categoryLabels.clear()
                categoryLabels.addAll(cats.labels)
                categoryAdapter?.submit(categoryLabels)

                if (preserveState && prevKey != null) {
                    val found = categoryKeys.indexOf(prevKey)
                    val idx = if (found >= 0) found else 0
                    // Same category still exists => mark as current so applyCategory
                    // does not reset focus/scroll position.
                    if (found >= 0) selectedCategoryPosition = idx
                    applyCategory(context, idx)
                    val count = gridAdapter?.itemCount ?: 0
                    lastFocusedGridPosition =
                        if (found >= 0 && count > 0) prevFocusPos.coerceIn(0, count - 1) else 0
                    if (gridHadFocus) focusGridPosition(lastFocusedGridPosition)
                } else {
                    categoryAdapter?.setSelected(0)
                    applyCategory(context, 0)
                    focusGridPosition(0)
                }
            }
        }
    }

    /** Manual playlist refresh (refresh button / GREEN key). */
    fun triggerManualRefresh() {
        if (manualRefreshInFlight) return
        val ctx = context ?: return
        manualRefreshInFlight = true
        refreshBtn?.animate()?.rotationBy(360f)?.setDuration(700)?.start()
        Toast.makeText(ctx, "Memperbarui daftar saluran...", Toast.LENGTH_SHORT).show()
        ChannelRepository.warmUpOrRevalidateAsync(ctx.applicationContext, force = true) { ok, _ ->
            manualRefreshInFlight = false
            val c = context ?: return@warmUpOrRevalidateAsync
            val msg = if (ok) {
                "Daftar saluran diperbarui (${allChannels.size} saluran)"
            } else {
                "Gagal memperbarui saluran. Periksa koneksi."
            }
            Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("SetTextI18n")
    private fun applyCategory(context: Context, position: Int) {
        if (position < 0 || position >= categoryKeys.size) return
        val prevCategoryPos = selectedCategoryPosition
        categoryAdapter?.setSelected(position)
        selectedCategoryPosition = position

        val key = categoryKeys[position]

        if (title != null && position < categoryLabels.size) {
            val label = categoryLabels[position]
            title?.text = if ("ALL CHANNELS".equals(label, ignoreCase = true)) {
                val isRadioMode = arguments?.getBoolean(ARG_IS_RADIO_MODE, false) ?: false
                if (isRadioMode) "Semua Radio" else "Semua Saluran"
            } else {
                label
            }
        }

        val base = allChannels
        val out = ArrayList<Channel>()

        if (CAT_ALL == key) {
            val local = ArrayList<Channel>()
            val sports = ArrayList<Channel>()
            val rest = ArrayList<Channel>()
            for (c in base) {
                when {
                    isLocalGroup(c.category) -> local.add(c)
                    isSportsGroup(c.category) -> sports.add(c)
                    else -> rest.add(c)
                }
            }
            out.addAll(local)
            out.addAll(sports)
            out.addAll(rest)
        } else {
            for (c in base) {
                if (c.category.equals(key, ignoreCase = true)) {
                    out.add(c)
                }
            }
        }

        countText?.text = "· ${out.size} Saluran"
        gridAdapter?.submit(out)
        if (position != prevCategoryPos) {
            lastFocusedGridPosition = 0
            pendingGridFocusPos = RecyclerView.NO_POSITION
            pendingGridFocusRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingGridFocusRunnable = null
            grid?.scrollToPosition(0)
        }
    }

    override fun onResume() {
        super.onResume()
        restoreFocus()
        context?.applicationContext?.let {
            com.sihiver.mqltv.service.PresenceManager.stopExternalPresenceIfActive(it)
            ChannelRepository.warmUpOrRevalidateAsync(it, force = false)
        }
    }

    fun restoreFocus() {
        view?.postDelayed({
            val activityFocus = activity?.currentFocus
            if (activityFocus == null || activityFocus == view) {
                focusGridPosition(lastFocusedGridPosition)
            }
        }, 80)
    }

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
        if (eventTime - lastDirectionalNavAtMs < DPAD_REPEAT_THROTTLE_MS) {
            return true
        }
        lastDirectionalNavAtMs = eventTime
        return false
    }

    private fun moveCategoryFocusByDelta(delta: Int) {
        val cl = categoryList ?: return
        val adapter = categoryAdapter ?: return
        val count = adapter.itemCount
        if (count <= 0) return

        val focused = activity?.currentFocus
        var current = RecyclerView.NO_POSITION
        if (focused != null) {
            val itemView = cl.findContainingItemView(focused)
            if (itemView != null) current = cl.getChildAdapterPosition(itemView)
        }
        if (current == RecyclerView.NO_POSITION) current = selectedCategoryPosition
        if (current < 0) current = 0

        val next = current + delta
        if (next !in 0 until count) return

        val lm = cl.layoutManager
        var stepPx = 0
        val refChild = (if (focused != null) cl.findContainingItemView(focused) else null)
            ?: if (cl.childCount > 0) cl.getChildAt(0) else null
        if (refChild != null && lm != null) {
            stepPx = lm.getDecoratedMeasuredWidth(refChild)
        }
        if (stepPx <= 0) {
            stepPx = Math.round(120f * resources.displayMetrics.density)
        }

        var vh = cl.findViewHolderForAdapterPosition(next)
        if (vh == null) {
            cl.scrollBy(if (delta > 0) stepPx else -stepPx, 0)
            vh = cl.findViewHolderForAdapterPosition(next)
        }

        val itemView = vh?.itemView
        if (itemView != null) {
            val itemLeft = lm?.getDecoratedLeft(itemView) ?: itemView.left
            val itemRight = lm?.getDecoratedRight(itemView) ?: itemView.right
            val minLeft = cl.paddingLeft
            val maxRight = cl.width - cl.paddingRight

            if (itemLeft < minLeft) {
                cl.scrollBy(itemLeft - minLeft, 0)
            } else if (itemRight > maxRight) {
                cl.scrollBy(itemRight - maxRight, 0)
            }

            if (itemView.requestFocus()) {
                return
            }
        }

        cl.scrollToPosition(next)
        cl.post {
            cl.findViewHolderForAdapterPosition(next)?.itemView?.requestFocus()
        }
    }

    private fun handleGridKeyEvent(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (keyCode != KeyEvent.KEYCODE_DPAD_UP &&
            keyCode != KeyEvent.KEYCODE_DPAD_DOWN &&
            keyCode != KeyEvent.KEYCODE_DPAD_LEFT &&
            keyCode != KeyEvent.KEYCODE_DPAD_RIGHT
        ) {
            return false
        }
        val g = grid ?: return false
        val count = gridAdapter?.itemCount ?: 0
        if (count <= 0) return false

        if (shouldThrottleDirectionalNav(keyCode, event.repeatCount, event.eventTime)) {
            return true
        }

        val focused = activity?.currentFocus
        if (focused == g) {
            val startPos = if (lastFocusedGridPosition in 0 until count) lastFocusedGridPosition else 0
            focusGridPosition(startPos)
            return true
        }

        var current = getGridAdapterPositionForView(focused)
        if (current == RecyclerView.NO_POSITION) {
            current = lastFocusedGridPosition
        }
        if (current !in 0 until count) {
            current = 0
        }

        val lm = g.layoutManager
        val spanCount = if (lm is GridLayoutManager) Math.max(1, lm.spanCount) else GRID_SPAN_COUNT

        val next = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (current < spanCount) {
                    g.scrollToPosition(0)
                    unlockAndFocusCategory()
                    return true
                }
                current - spanCount
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val curRow = current / spanCount
                val lastRow = (count - 1) / spanCount
                if (curRow >= lastRow) {
                    ensureGridItemFullyVisible(lm, current)
                    return true
                }
                minOf(current + spanCount, count - 1)
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (current % spanCount == 0) return true
                current - 1
            }
            else -> {
                if (current % spanCount == spanCount - 1 || current + 1 >= count) return true
                current + 1
            }
        }

        moveGridFocusToTarget(lm, focused, current, next)
        return true
    }

    private fun moveGridFocusToTarget(
        lm: RecyclerView.LayoutManager?,
        focused: View?,
        current: Int,
        next: Int
    ) {
        val g = grid ?: return

        var stepPx = 0
        val refChild = (if (focused != null) g.findContainingItemView(focused) else null)
            ?: if (g.childCount > 0) g.getChildAt(0) else null
        if (refChild != null && lm != null) {
            stepPx = lm.getDecoratedMeasuredHeight(refChild)
        } else if (refChild != null) {
            val lp = refChild.layoutParams as? RecyclerView.LayoutParams
            stepPx = refChild.height + (lp?.let { it.topMargin + it.bottomMargin } ?: 0)
        }
        if (stepPx <= 0) {
            stepPx = Math.round(160f * resources.displayMetrics.density)
        }

        var vh = g.findViewHolderForAdapterPosition(next)
        if (vh == null && next != current) {
            g.scrollBy(0, if (next > current) stepPx else -stepPx)
            vh = g.findViewHolderForAdapterPosition(next)
        }

        val itemView = vh?.itemView
        if (itemView != null) {
            alignGridItemWithinViewport(lm, itemView)
            if (itemView.requestFocus()) {
                lastFocusedGridPosition = next
                pendingGridFocusPos = RecyclerView.NO_POSITION
                pendingGridFocusRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingGridFocusRunnable = null
                lockCategoryFocus()
                return
            }
        }

        focusGridPosition(next)
    }

    private fun ensureGridItemFullyVisible(lm: RecyclerView.LayoutManager?, position: Int) {
        val g = grid ?: return
        val vh = g.findViewHolderForAdapterPosition(position)
        if (vh?.itemView != null) {
            alignGridItemWithinViewport(lm, vh.itemView)
        }
    }

    private fun alignGridItemWithinViewport(lm: RecyclerView.LayoutManager?, itemView: View) {
        val g = grid ?: return
        val itemTop: Int
        val itemBottom: Int
        if (lm != null) {
            itemTop = lm.getDecoratedTop(itemView)
            itemBottom = lm.getDecoratedBottom(itemView)
        } else {
            val lp = itemView.layoutParams as? RecyclerView.LayoutParams
            val topMargin = lp?.topMargin ?: 0
            val bottomMargin = lp?.bottomMargin ?: 0
            itemTop = itemView.top - topMargin
            itemBottom = itemView.bottom + bottomMargin
        }
        val minTop = g.paddingTop
        val maxBottom = g.height - g.paddingBottom

        if (itemTop < minTop) {
            g.scrollBy(0, itemTop - minTop)
        } else if (itemBottom > maxBottom) {
            g.scrollBy(0, itemBottom - maxBottom)
        }
    }

    private fun getGridAdapterPositionForView(v: View?): Int {
        val g = grid ?: return RecyclerView.NO_POSITION
        if (v == null) return RecyclerView.NO_POSITION
        val itemView = g.findContainingItemView(v) ?: return RecyclerView.NO_POSITION
        return g.getChildAdapterPosition(itemView)
    }

    private fun focusGridPosition(targetPos: Int) {
        val g = grid ?: return
        val count = gridAdapter?.itemCount ?: 0
        if (count <= 0) return
        val pos = targetPos.coerceIn(0, count - 1)

        pendingGridFocusRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingGridFocusRunnable = null
        pendingGridFocusPos = pos
        lastFocusedGridPosition = pos
        gridFocusRetryCount = 0

        g.scrollToPosition(pos)
        g.post { requestGridFocusForPosition(pos) }
    }

    private fun requestGridFocusForPosition(pos: Int) {
        val g = grid ?: return
        if (pos != pendingGridFocusPos) return

        val vh = g.findViewHolderForAdapterPosition(pos)
        if (vh?.itemView != null) {
            alignGridItemWithinViewport(g.layoutManager, vh.itemView)
            if (vh.itemView.requestFocus()) {
                gridFocusRetryCount = 0
                pendingGridFocusPos = RecyclerView.NO_POSITION
                pendingGridFocusRunnable = null
                lastFocusedGridPosition = pos
                lockCategoryFocus()
                return
            }
        }

        if (gridFocusRetryCount < MAX_FOCUS_RETRIES) {
            gridFocusRetryCount++
            g.scrollToPosition(pos)
            val r = Runnable { requestGridFocusForPosition(pos) }
            pendingGridFocusRunnable = r
            mainHandler.postDelayed(r, FOCUS_RETRY_DELAY_MS)
        } else {
            gridFocusRetryCount = 0
            pendingGridFocusPos = RecyclerView.NO_POSITION
            pendingGridFocusRunnable = null
            val first = g.getChildAt(0)
            if (first != null && first.requestFocus()) {
                val adapterPos = g.getChildAdapterPosition(first)
                if (adapterPos != RecyclerView.NO_POSITION) lastFocusedGridPosition = adapterPos
                lockCategoryFocus()
            }
        }
    }

    private fun lockCategoryFocus() {
        categoryUnlocked = false
        categoryList?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }

    private fun unlockAndFocusCategory(retryCount: Int = 0) {
        val cl = categoryList ?: return
        cl.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        categoryUnlocked = true

        val pos = selectedCategoryPosition.coerceAtLeast(0)
        cl.scrollToPosition(pos)
        val target = cl.findViewHolderForAdapterPosition(pos)?.itemView
            ?: cl.layoutManager?.findViewByPosition(pos)
        if (target != null && target.requestFocus()) {
            return
        }

        if (retryCount < 8) {
            cl.postDelayed({
                unlockAndFocusCategory(retryCount + 1)
            }, 30L + (retryCount * 10L))
        } else {
            val fallback = cl.getChildAt(0)
            fallback?.requestFocus()
        }
    }

    private data class CategoryData(val keys: List<String>, val labels: List<String>)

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

    private fun buildCategories(channels: List<Channel>?): CategoryData {
        val keys = ArrayList<String>()
        val labels = ArrayList<String>()

        keys.add(CAT_ALL)
        labels.add("ALL CHANNELS")

        val seen = LinkedHashMap<String, String>()
        val localSeen = LinkedHashMap<String, String>()
        val sportsSeen = LinkedHashMap<String, String>()

        if (channels != null) {
            for (c in channels) {
                val g = c.category.trim()
                if (g.isEmpty()) continue
                val label = g.uppercase(Locale.US)
                when {
                    isLocalGroup(g) -> if (!localSeen.containsKey(label)) localSeen[label] = g
                    isSportsGroup(g) -> if (!sportsSeen.containsKey(label)) sportsSeen[label] = g
                    else -> if (!seen.containsKey(label)) seen[label] = g
                }
            }
        }

        for (e in localSeen.entries) {
            keys.add(e.value)
            labels.add(e.key)
        }
        for (e in sportsSeen.entries) {
            keys.add(e.value)
            labels.add(e.key)
        }
        for (e in seen.entries) {
            keys.add(e.value)
            labels.add(e.key)
        }
        return CategoryData(keys, labels)
    }

    private fun dpToPx(v: View): Int {
        val d = v.resources.displayMetrics.density
        return Math.round(14 * d)
    }

    private class GridSpacingItemDecoration(
        private val spacingX: Int,
        private val spacingY: Int,
        private val edge: Int
    ) : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(
            outRect: Rect,
            view: View,
            parent: RecyclerView,
            state: RecyclerView.State
        ) {
            val pos = parent.getChildAdapterPosition(view)
            if (pos == RecyclerView.NO_POSITION) return
            outRect.left = spacingX / 2
            outRect.right = spacingX / 2
            outRect.top = spacingY / 2
            outRect.bottom = spacingY / 2

            if (pos < 6) outRect.top = edge
            if (pos % 6 == 0) outRect.left = edge
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mainHandler.removeCallbacks(timeTicker)
        pendingGridFocusRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingGridFocusRunnable = null
        title = null
        countText = null
        time = null
        wallpaperBg = null
        categoryAdapter = null
        gridAdapter = null
        categoryList = null
        grid = null
        refreshBtn = null
    }
}
