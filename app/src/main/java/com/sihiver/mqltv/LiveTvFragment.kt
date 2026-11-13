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
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.ChannelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.LinkedHashMap
import java.util.Locale

class LiveTvFragment : Fragment() {

    companion object {
        private const val CAT_ALL = "__ALL__"
        private const val ARG_IS_RADIO_MODE = "is_radio_mode"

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

    private var selectedCategoryPosition = 0
    private var lastFocusedGridPosition = 0
    private var categoryUnlocked = false
    private var pendingGridFocusPos = RecyclerView.NO_POSITION
    private var pendingGridFocusRunnable: Runnable? = null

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
        settingsBtn?.setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        settingsBtn?.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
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
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            val adapter = LiveTvCategoryAdapter { pos -> applyCategory(appContext, pos) }
            categoryAdapter = adapter
            this.adapter = adapter

            addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    view.setOnKeyListener { _, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            settingsBtn?.requestFocus()
                            return@setOnKeyListener true
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            categoryAdapter?.flushPendingSelection()
                            focusGridPosition(0)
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
            layoutManager = GridLayoutManager(context, 6)
            setHasFixedSize(false)
            setItemViewCacheSize(24)
            clipToPadding = false
            val d = dpToPx(v)
            addItemDecoration(GridSpacingItemDecoration(d, d, d))
            preserveFocusAfterLayout = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            val adapter = LiveTvChannelGridAdapter()
            adapter.onChannelFocusChanged = { pos, _ ->
                lastFocusedGridPosition = pos
            }
            gridAdapter = adapter
            this.adapter = adapter

            TopFade.attach(this, 28f * resources.displayMetrics.density)

            addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    view.setOnKeyListener { v1, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        val lm = grid?.layoutManager as? GridLayoutManager ?: return@setOnKeyListener false
                        val spanCount = Math.max(1, lm.spanCount)
                        val pos = grid?.getChildAdapterPosition(v1) ?: RecyclerView.NO_POSITION
                        if (pos == RecyclerView.NO_POSITION) return@setOnKeyListener false
                        val count = gridAdapter?.itemCount ?: 0

                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> {
                                if (pos < spanCount) {
                                    unlockAndFocusCategory()
                                    return@setOnKeyListener true
                                } else {
                                    navigateGrid(pos, -spanCount)
                                    return@setOnKeyListener true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                val target = pos + spanCount
                                if (target < count) {
                                    navigateGrid(pos, spanCount)
                                }
                                return@setOnKeyListener true
                            }
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (pos % spanCount == 0) {
                                    return@setOnKeyListener true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (pos % spanCount == spanCount - 1 || pos + 1 >= count) {
                                    return@setOnKeyListener true
                                }
                            }
                        }
                        false
                    }
                }

                override fun onChildViewDetachedFromWindow(view: View) {
                    view.setOnKeyListener(null)
                }
            })
        }

        load(appContext)

        return v
    }

    private fun load(context: Context) {
        lifecycleScope.launch(Dispatchers.IO) {
            val isRadioMode = arguments?.getBoolean(ARG_IS_RADIO_MODE, false) ?: false
            var all = ChannelRepository.getAllChannels()
            if (all.isEmpty()) {
                ChannelRepository.loadChannels(context)
                all = ChannelRepository.getAllChannels()
            }
            if (all.isEmpty()) {
                try {
                    ChannelRepository.syncAllPlaylistsFromServer(context, forceFullFetch = true)
                    all = ChannelRepository.getAllChannels()
                } catch (_: Exception) {}
            }

            val filtered = ArrayList<Channel>()
            for (c in all) {
                val isRadio = c.category.contains("radio", ignoreCase = true)
                if (isRadioMode == isRadio) {
                    filtered.add(c)
                }
            }
            allChannels = filtered

            val cats = buildCategories(filtered)
            withContext(Dispatchers.Main) {
                categoryKeys.clear()
                categoryKeys.addAll(cats.keys)
                categoryLabels.clear()
                categoryLabels.addAll(cats.labels)
                categoryAdapter?.submit(categoryLabels)
                categoryAdapter?.setSelected(0)
                applyCategory(context, 0)
                focusGridPosition(0)
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun applyCategory(context: Context, position: Int) {
        if (position < 0 || position >= categoryKeys.size) return
        categoryAdapter?.setSelected(position)
        selectedCategoryPosition = position

        val key = categoryKeys[position]

        if (title != null && position < categoryLabels.size) {
            val label = categoryLabels[position]
            title?.text = if ("ALL CHANNELS".equals(label, ignoreCase = true)) "Semua Saluran" else label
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
    }

    override fun onResume() {
        super.onResume()
        restoreFocus()
    }

    fun restoreFocus() {
        view?.postDelayed({
            val activityFocus = activity?.currentFocus
            if (activityFocus == null || activityFocus == view) {
                focusGridPosition(lastFocusedGridPosition)
            }
        }, 80)
    }

    private fun focusGridPosition(targetPos: Int, retryCount: Int = 0) {
        val g = grid ?: return
        val count = gridAdapter?.itemCount ?: 0
        if (count <= 0) return
        val pos = targetPos.coerceIn(0, count - 1)

        g.scrollToPosition(pos)
        val vh = g.findViewHolderForAdapterPosition(pos)
        if (vh?.itemView != null && vh.itemView.requestFocus()) {
            lastFocusedGridPosition = pos
            lockCategoryFocus()
            return
        }

        if (retryCount < 10) {
            g.postDelayed({
                focusGridPosition(pos, retryCount + 1)
            }, 30L + (retryCount * 10L))
        } else {
            val first = g.getChildAt(0)
            if (first != null && first.requestFocus()) {
                lastFocusedGridPosition = 0
                lockCategoryFocus()
            }
        }
    }

    private fun navigateGrid(fromPos: Int, delta: Int): Boolean {
        val g = grid ?: return false
        val count = gridAdapter?.itemCount ?: 0
        if (count <= 0) return false
        val target = (fromPos + delta).coerceIn(0, count - 1)

        pendingGridFocusRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingGridFocusPos = target

        val vh = g.findViewHolderForAdapterPosition(target)
        if (vh?.itemView != null && vh.itemView.requestFocus()) {
            pendingGridFocusPos = RecyclerView.NO_POSITION
            return true
        }

        g.scrollToPosition(target)
        val r = Runnable {
            if (pendingGridFocusPos != target) return@Runnable
            val targetVh = g.findViewHolderForAdapterPosition(target)
            if (targetVh?.itemView != null && targetVh.itemView.requestFocus()) {
                pendingGridFocusPos = RecyclerView.NO_POSITION
            } else {
                g.postDelayed({
                    if (pendingGridFocusPos == target) {
                        g.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                        pendingGridFocusPos = RecyclerView.NO_POSITION
                    }
                }, 30)
            }
        }
        pendingGridFocusRunnable = r
        g.post(r)
        return true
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
    }
}
