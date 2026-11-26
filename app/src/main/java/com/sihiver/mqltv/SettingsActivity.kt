package com.sihiver.mqltv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.sihiver.mqltv.repository.ChannelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class SettingsActivity : FragmentActivity() {

    private var wallpaperBg: ImageView? = null
    private var wallpaperStatus: TextView? = null

    private val pickWallpaperLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data ?: return@registerForActivityResult
            saveWallpaperFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.fragment_settings)

        wallpaperBg = findViewById(R.id.settings_wallpaper)
        wallpaperStatus = findViewById(R.id.wallpaper_status)

        setupAppVersion()
        setupWallpaperBackground()

        // Initialize content settings first so groups & checked states are established
        setupGeneralSettings()
        setupWallpaperSettings()
        setupVlcSettings()

        // Then wire up tab menus and navigation
        setupMenuNavigation()
    }

    private fun setupAppVersion() {
        try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            findViewById<TextView?>(R.id.tv_app_version)?.text = "Versi MQLTV: ${pInfo.versionName}"
        } catch (_: Exception) {}
    }

    private fun setupWallpaperBackground() {
        val wp = wallpaperBg ?: return
        val cached = LauncherWallpaper.getCachedBitmap()
        if (cached != null) {
            wp.setImageBitmap(cached)
        } else {
            lifecycleScope.launch(Dispatchers.IO) {
                val bmp = LauncherWallpaper.tryLoad(this@SettingsActivity)
                if (bmp != null) {
                    withContext(Dispatchers.Main) {
                        wp.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun setupMenuNavigation() {
        val menuGeneral = findViewById<Button>(R.id.menu_general)
        val menuWallpaper = findViewById<Button>(R.id.menu_wallpaper)
        val menuVlc = findViewById<Button>(R.id.menu_vlc)
        val btnAccount = findViewById<Button?>(R.id.btn_account)
        val btnRefreshPlaylist = findViewById<Button?>(R.id.btn_refresh_playlist)
        val btnCheckUpdate = findViewById<Button>(R.id.btn_check_update)

        val contentGeneral = findViewById<View>(R.id.content_general)
        val contentWallpaper = findViewById<View>(R.id.content_wallpaper)
        val contentVlc = findViewById<View>(R.id.content_vlc)

        fun selectTab(active: View) {
            contentGeneral?.visibility = if (active == menuGeneral) View.VISIBLE else View.GONE
            contentWallpaper?.visibility = if (active == menuWallpaper) View.VISIBLE else View.GONE
            contentVlc?.visibility = if (active == menuVlc) View.VISIBLE else View.GONE

            menuGeneral?.isSelected = (active == menuGeneral)
            menuWallpaper?.isSelected = (active == menuWallpaper)
            menuVlc?.isSelected = (active == menuVlc)
        }

        val focusListener = View.OnFocusChangeListener { view, hasFocus ->
            if (hasFocus) {
                selectTab(view)
            }
        }

        val moveToContentGeneral = {
            selectTab(menuGeneral)
            val group = findViewById<RadioGroup>(R.id.player_mode_group)
            val checkedId = group?.checkedRadioButtonId ?: View.NO_ID
            val target = if (checkedId != View.NO_ID && checkedId != -1) {
                findViewById<View>(checkedId)
            } else {
                findViewById<View>(R.id.player_mode_exo) ?: findViewById<View>(R.id.player_mode_auto)
            }
            val focused = target?.requestFocus() ?: false
            if (!focused) {
                findViewById<View?>(R.id.player_mode_auto)?.requestFocus()
                    ?: findViewById<View?>(R.id.player_mode_exo)?.requestFocus()
            }
        }

        val moveToContentWallpaper = {
            selectTab(menuWallpaper)
            findViewById<View?>(R.id.wallpaper_pick_button)?.requestFocus()
        }

        val moveToContentVlc = {
            selectTab(menuVlc)
            val group = findViewById<RadioGroup>(R.id.vlc_hw_group)
            val checkedId = group?.checkedRadioButtonId ?: View.NO_ID
            val target = if (checkedId != View.NO_ID && checkedId != -1) {
                findViewById<View>(checkedId)
            } else {
                findViewById<View>(R.id.vlc_hw_auto) ?: findViewById<View>(R.id.vlc_hw_on)
            }
            val focused = target?.requestFocus() ?: false
            if (!focused) {
                findViewById<View?>(R.id.vlc_hw_auto)?.requestFocus()
            }
        }

        menuGeneral?.apply {
            isSelected = true
            onFocusChangeListener = focusListener
            setOnClickListener { moveToContentGeneral() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                        moveToContentGeneral()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        menuWallpaper?.requestFocus()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        menuWallpaper?.apply {
            onFocusChangeListener = focusListener
            setOnClickListener { moveToContentWallpaper() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                        moveToContentWallpaper()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        menuGeneral?.requestFocus()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        menuVlc?.requestFocus()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        menuVlc?.apply {
            onFocusChangeListener = focusListener
            setOnClickListener { moveToContentVlc() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                        moveToContentVlc()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        menuWallpaper?.requestFocus()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        (btnRefreshPlaylist ?: btnAccount)?.requestFocus()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        btnRefreshPlaylist?.apply {
            setOnClickListener {
                if (!isEnabled) return@setOnClickListener
                isEnabled = false
                text = "Memuat Ulang..."
                Toast.makeText(this@SettingsActivity, "Memperbarui daftar saluran...", Toast.LENGTH_SHORT).show()
                ChannelRepository.warmUpOrRevalidateAsync(applicationContext, force = true) { ok, count ->
                    isEnabled = true
                    text = "Muat Ulang Saluran"
                    if (isFinishing || isDestroyed) return@warmUpOrRevalidateAsync
                    val msg = if (ok) "Daftar saluran diperbarui ($count saluran)" else "Gagal memperbarui saluran. Periksa koneksi."
                    Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        menuVlc?.requestFocus()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        btnAccount?.requestFocus()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        btnAccount?.apply {
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, AccountActivity::class.java))
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        (btnRefreshPlaylist ?: menuVlc)?.requestFocus()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        btnCheckUpdate?.requestFocus()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        btnCheckUpdate?.apply {
            setOnClickListener {
                lifecycleScope.launch {
                    AppUpdater.checkForUpdate(this@SettingsActivity, manual = true)
                }
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        btnAccount?.requestFocus()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        menuGeneral?.post {
            menuGeneral.requestFocus()
        }
    }

    private fun setupGeneralSettings() {
        val videoPrefs = getSharedPreferences("video_settings", Context.MODE_PRIVATE)
        val mqltvPrefs = getSharedPreferences("mqltv_settings", Context.MODE_PRIVATE)

        // 1. Playback Engine
        val playerGroup = findViewById<RadioGroup>(R.id.player_mode_group)
        val playerMode = videoPrefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"
        val playerCheckId = when {
            playerMode.equals("VLC", ignoreCase = true) -> R.id.player_mode_vlc
            playerMode.equals("Native", ignoreCase = true) -> R.id.player_mode_native
            playerMode.equals("Auto", ignoreCase = true) -> R.id.player_mode_auto
            else -> R.id.player_mode_exo
        }
        playerGroup?.check(playerCheckId)

        playerGroup?.setOnCheckedChangeListener { _, checkedId ->
            val (modeStr, modeInt, label) = when (checkedId) {
                R.id.player_mode_auto -> Triple("Auto", 0, "Otomatis")
                R.id.player_mode_exo -> Triple("ExoPlayer", 1, "ExoPlayer (Media3)")
                R.id.player_mode_native -> Triple("Native", 4, "Native (MediaPlayer)")
                R.id.player_mode_vlc -> Triple("VLC", 2, "VLC")
                else -> Triple("ExoPlayer", 1, "ExoPlayer (Media3)")
            }
            videoPrefs.edit()
                .putString("player_type", modeStr)
                .putInt("pref_player_mode", modeInt)
                .apply()
            Toast.makeText(this, "Pemutar: $label", Toast.LENGTH_SHORT).show()
        }

        // 2. MX Player Switch
        val mxSwitch = findViewById<Switch>(R.id.setting_use_mx_player)
        mxSwitch?.isChecked = mqltvPrefs.getBoolean("use_mx_player", false)
        mxSwitch?.setOnCheckedChangeListener { _, isChecked ->
            mqltvPrefs.edit().putBoolean("use_mx_player", isChecked).apply()
            Toast.makeText(this, if (isChecked) "Akan putar di MX Player" else "Putar di player internal", Toast.LENGTH_SHORT).show()
        }

        // 3. Limit 480p Switch
        val limitSwitch = findViewById<Switch>(R.id.setting_exo_limit_480p)
        limitSwitch?.isChecked = videoPrefs.getBoolean("pref_exo_limit_480p", false)
        limitSwitch?.setOnCheckedChangeListener { _, isChecked ->
            videoPrefs.edit().putBoolean("pref_exo_limit_480p", isChecked).apply()
            Toast.makeText(this, if (isChecked) "Exo: Limit 480p AKTIF" else "Exo: Limit 480p NONAKTIF", Toast.LENGTH_SHORT).show()
        }

        // 4. Idle Timeout Group
        val idleGroup = findViewById<RadioGroup>(R.id.idle_timeout_group)
        val idleHours = videoPrefs.getInt("idle_close_hours", 2)
        val idleMinutes = videoPrefs.getInt("idle_close_minutes", -1)
        val idleCheckId = when {
            idleMinutes == 1 || idleHours == -1 -> R.id.idle_timeout_1m
            idleMinutes == 0 || idleHours == 0 -> R.id.idle_timeout_off
            idleHours == 1 || idleMinutes == 60 -> R.id.idle_timeout_1h
            idleHours == 3 || idleMinutes == 180 -> R.id.idle_timeout_3h
            idleHours == 4 || idleMinutes == 240 -> R.id.idle_timeout_4h
            else -> R.id.idle_timeout_2h
        }
        idleGroup?.check(idleCheckId)

        idleGroup?.setOnCheckedChangeListener { _, checkedId ->
            val (h, m, label) = when (checkedId) {
                R.id.idle_timeout_off -> Triple(0, 0, "Nonaktif")
                R.id.idle_timeout_1m -> Triple(-1, 1, "1 Menit (Tes)")
                R.id.idle_timeout_1h -> Triple(1, 60, "1 Jam")
                R.id.idle_timeout_2h -> Triple(2, 120, "2 Jam")
                R.id.idle_timeout_3h -> Triple(3, 180, "3 Jam")
                R.id.idle_timeout_4h -> Triple(4, 240, "4 Jam")
                else -> Triple(2, 120, "2 Jam")
            }
            videoPrefs.edit()
                .putInt("idle_close_hours", h)
                .putInt("idle_close_minutes", m)
                .apply()
            Toast.makeText(this, "Auto exit: $label", Toast.LENGTH_SHORT).show()
        }

        // 5. Video Display Group (Aspect Ratio)
        val displayGroup = findViewById<RadioGroup>(R.id.video_display_group)
        val aspect = videoPrefs.getString("aspect_ratio", "Fit") ?: "Fit"
        val displayCheckId = when {
            aspect.equals("Fill", ignoreCase = true) -> R.id.video_display_fill
            aspect.equals("Zoom", ignoreCase = true) -> R.id.video_display_zoom
            aspect.equals("16:9", ignoreCase = true) -> R.id.video_display_16_9
            aspect.equals("4:3", ignoreCase = true) -> R.id.video_display_4_3
            else -> R.id.video_display_fit
        }
        displayGroup?.check(displayCheckId)

        displayGroup?.setOnCheckedChangeListener { _, checkedId ->
            val (ratioStr, modeInt, label) = when (checkedId) {
                R.id.video_display_fill -> Triple("Fill", 1, "Fill")
                R.id.video_display_zoom -> Triple("Zoom", 2, "Zoom")
                R.id.video_display_16_9 -> Triple("16:9", 3, "16:9")
                R.id.video_display_4_3 -> Triple("4:3", 4, "4:3")
                else -> Triple("Fit", 0, "Fit")
            }
            videoPrefs.edit()
                .putString("aspect_ratio", ratioStr)
                .putInt("pref_video_display", modeInt)
                .apply()
            Toast.makeText(this, "Skala video: $label", Toast.LENGTH_SHORT).show()
        }

        // 6. Vision Quality Group
        val qualityGroup = findViewById<RadioGroup>(R.id.vision_quality_group)
        val quality = videoPrefs.getInt("pref_vision_video_quality", 0)
        val qualityCheckId = when (quality) {
            1080 -> R.id.vision_quality_1080
            720 -> R.id.vision_quality_720
            480 -> R.id.vision_quality_480
            360 -> R.id.vision_quality_360
            -1 -> R.id.vision_quality_lowest
            else -> R.id.vision_quality_auto
        }
        qualityGroup?.check(qualityCheckId)

        qualityGroup?.setOnCheckedChangeListener { _, checkedId ->
            val (qInt, label) = when (checkedId) {
                R.id.vision_quality_1080 -> Pair(1080, "1080p")
                R.id.vision_quality_720 -> Pair(720, "720p")
                R.id.vision_quality_480 -> Pair(480, "480p")
                R.id.vision_quality_360 -> Pair(360, "360p")
                R.id.vision_quality_lowest -> Pair(-1, "Terendah")
                else -> Pair(0, "Auto")
            }
            videoPrefs.edit().putInt("pref_vision_video_quality", qInt).apply()
            Toast.makeText(this, "Kualitas: $label", Toast.LENGTH_SHORT).show()
        }

        // Attach DPAD_LEFT listener to all focusable items in content_general to return to menu_general
        val backToMenuGeneral = View.OnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                findViewById<View?>(R.id.menu_general)?.requestFocus()
                return@OnKeyListener true
            }
            false
        }

        val generalViews = listOf(
            R.id.player_mode_auto, R.id.player_mode_exo, R.id.player_mode_native, R.id.player_mode_vlc,
            R.id.setting_use_mx_player, R.id.setting_exo_limit_480p,
            R.id.idle_timeout_off, R.id.idle_timeout_1m, R.id.idle_timeout_1h, R.id.idle_timeout_2h, R.id.idle_timeout_3h, R.id.idle_timeout_4h,
            R.id.video_display_fit, R.id.video_display_fill, R.id.video_display_zoom, R.id.video_display_16_9, R.id.video_display_4_3,
            R.id.vision_quality_auto, R.id.vision_quality_1080, R.id.vision_quality_720, R.id.vision_quality_480, R.id.vision_quality_360, R.id.vision_quality_lowest
        )
        for (id in generalViews) {
            findViewById<View?>(id)?.setOnKeyListener(backToMenuGeneral)
        }
    }

    private fun setupWallpaperSettings() {
        updateWallpaperStatusText()

        val backToMenuWallpaper = View.OnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                findViewById<View?>(R.id.menu_wallpaper)?.requestFocus()
                return@OnKeyListener true
            }
            false
        }

        findViewById<View?>(R.id.wallpaper_pick_button)?.apply {
            setOnClickListener { pickWallpaperFile() }
            setOnKeyListener(backToMenuWallpaper)
        }

        findViewById<View?>(R.id.wallpaper_set_url_button)?.apply {
            setOnClickListener { showWallpaperUrlDialog() }
            setOnKeyListener(backToMenuWallpaper)
        }

        findViewById<View?>(R.id.wallpaper_reset_button)?.apply {
            setOnClickListener {
                val ok = LauncherWallpaper.clear(this@SettingsActivity)
                updateWallpaperStatusText()
                setupWallpaperBackground()
                Toast.makeText(this@SettingsActivity, if (ok) "Wallpaper di-reset ke bawaan" else "Gagal reset wallpaper", Toast.LENGTH_SHORT).show()
            }
            setOnKeyListener(backToMenuWallpaper)
        }
    }

    private fun updateWallpaperStatusText() {
        val tv = wallpaperStatus ?: return
        try {
            val src = LauncherWallpaper.getSource(this)
            val cf = LauncherWallpaper.getFile(this)
            val bf = LauncherWallpaper.getBingFile(this)

            if (LauncherWallpaper.SOURCE_CUSTOM == src && cf.exists() && cf.length() > 0) {
                val kb = Math.max(1, cf.length() / 1024)
                tv.text = "Status: Kustom ($kb KB)"
                return
            }

            if (bf.exists() && bf.length() > 0) {
                val date = LauncherWallpaper.getBingDate(this)
                tv.text = if (!date.isNullOrEmpty()) "Status: Bing ($date)" else "Status: Bing"
                return
            }

            if (cf.exists() && cf.length() > 0) {
                val kb = Math.max(1, cf.length() / 1024)
                tv.text = "Status: Kustom ($kb KB)"
                return
            }

            tv.text = "Status: Default"
        } catch (_: Exception) {
            tv.text = "Status: Default"
        }
    }

    private fun pickWallpaperFile() {
        try {
            val intent = if (Build.VERSION.SDK_INT >= 19) {
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
            } else {
                Intent(Intent.ACTION_GET_CONTENT).apply {
                    type = "image/*"
                }
            }
            pickWallpaperLauncher.launch(Intent.createChooser(intent, "Pilih Wallpaper"))
        } catch (_: Exception) {
            Toast.makeText(this, "Tidak ada aplikasi untuk memilih file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveWallpaperFromUri(uri: Uri) {
        Toast.makeText(this, "Menyimpan wallpaper...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            var ok = false
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    ok = LauncherWallpaper.save(this@SettingsActivity, stream)
                }
            } catch (_: Exception) {
                ok = false
            }

            withContext(Dispatchers.Main) {
                updateWallpaperStatusText()
                setupWallpaperBackground()
                Toast.makeText(this@SettingsActivity, if (ok) "Wallpaper berhasil disimpan" else "Gagal simpan wallpaper", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showWallpaperUrlDialog() {
        val input = EditText(this).apply {
            hint = "https://example.com/wallpaper.jpg"
            isSingleLine = true
        }

        AlertDialog.Builder(this)
            .setTitle("Set Wallpaper dari URL")
            .setMessage("Masukkan tautan URL gambar (JPG / PNG):")
            .setView(input)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Unduh") { _, _ ->
                val url = input.text?.toString()?.trim() ?: ""
                if (url.isEmpty() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
                    Toast.makeText(this, "URL tidak valid", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                downloadWallpaperFromUrl(url)
            }
            .show()
    }

    private fun downloadWallpaperFromUrl(urlStr: String) {
        Toast.makeText(this, "Mengunduh wallpaper...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            var ok = false
            var errorMsg: String? = null
            var conn: HttpURLConnection? = null
            try {
                val url = URL(urlStr)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                if (conn.responseCode in 200..299) {
                    val len = conn.contentLength
                    if (len > 25 * 1024 * 1024) {
                        errorMsg = "File terlalu besar (>25MB)"
                    } else {
                        conn.inputStream.use { input ->
                            ok = LauncherWallpaper.save(this@SettingsActivity, input)
                        }
                    }
                } else {
                    errorMsg = "HTTP ${conn.responseCode}"
                }
            } catch (e: Exception) {
                errorMsg = e.message
            } finally {
                conn?.disconnect()
            }

            withContext(Dispatchers.Main) {
                updateWallpaperStatusText()
                setupWallpaperBackground()
                if (ok) {
                    Toast.makeText(this@SettingsActivity, "Wallpaper berhasil diunduh", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@SettingsActivity, "Gagal: ${errorMsg ?: "Error"}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setupVlcSettings() {
        val prefs = getSharedPreferences("video_settings", Context.MODE_PRIVATE)

        // 1. VLC HW Decoder Mode
        val hwGroup = findViewById<RadioGroup>(R.id.vlc_hw_group)
        val hwMode = prefs.getInt("pref_vlc_hw_decoder", 1) // default 1 = ON
        val hwCheckId = when (hwMode) {
            1 -> R.id.vlc_hw_on
            3 -> R.id.vlc_hw_plus
            2 -> R.id.vlc_hw_off
            else -> R.id.vlc_hw_auto
        }
        hwGroup?.check(hwCheckId)

        hwGroup?.setOnCheckedChangeListener { _, checkedId ->
            val (modeInt, accelStr, label) = when (checkedId) {
                R.id.vlc_hw_on -> Triple(1, "HW (Hardware)", "HW ON")
                R.id.vlc_hw_plus -> Triple(3, "HW+ (Hardware+)", "HW+")
                R.id.vlc_hw_off -> Triple(2, "SW (Software)", "HW OFF")
                else -> Triple(0, "HW (Hardware)", "Auto")
            }
            prefs.edit()
                .putInt("pref_vlc_hw_decoder", modeInt)
                .putString("acceleration", accelStr)
                .apply()
            Toast.makeText(this, "VLC HW: $label", Toast.LENGTH_SHORT).show()
        }

        // 2. VLC HW Impl Group
        val hwImplGroup = findViewById<RadioGroup>(R.id.vlc_hw_impl_group)
        val hwImpl = prefs.getInt("pref_vlc_hw_impl", 0)
        val hwImplCheckId = when (hwImpl) {
            1 -> R.id.vlc_hw_impl_mediacodec
            2 -> R.id.vlc_hw_impl_mediacodec_ndk
            else -> R.id.vlc_hw_impl_auto
        }
        hwImplGroup?.check(hwImplCheckId)

        hwImplGroup?.setOnCheckedChangeListener { _, checkedId ->
            val (implInt, label) = when (checkedId) {
                R.id.vlc_hw_impl_mediacodec -> Pair(1, "mediacodec")
                R.id.vlc_hw_impl_mediacodec_ndk -> Pair(2, "mediacodec_ndk")
                else -> Pair(0, "Auto")
            }
            prefs.edit().putInt("pref_vlc_hw_impl", implInt).apply()
            Toast.makeText(this, "VLC HW impl: $label", Toast.LENGTH_SHORT).show()
        }

        // 3. Switches
        val forceHwSwitch = findViewById<Switch>(R.id.setting_vlc_hw_force_only)
        forceHwSwitch?.isChecked = prefs.getBoolean("pref_vlc_hw_force_only", false)
        forceHwSwitch?.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("pref_vlc_hw_force_only", isChecked).apply()
            Toast.makeText(this, if (isChecked) "VLC: Force HW only" else "VLC: Fallback HW/SW", Toast.LENGTH_SHORT).show()
        }

        val textureSwitch = findViewById<Switch>(R.id.setting_vlc_texture)
        textureSwitch?.isChecked = prefs.getBoolean("pref_vlc_use_texture", false)
        textureSwitch?.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("pref_vlc_use_texture", isChecked).apply()
            Toast.makeText(this, if (isChecked) "VLC: TextureView" else "VLC: SurfaceView", Toast.LENGTH_SHORT).show()
        }

        val deinterlaceSwitch = findViewById<Switch>(R.id.setting_vlc_deinterlace)
        deinterlaceSwitch?.isChecked = prefs.getBoolean("pref_vlc_deinterlace", false)
        deinterlaceSwitch?.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("pref_vlc_deinterlace", isChecked).apply()
            Toast.makeText(this, if (isChecked) "VLC deinterlace: ON" else "VLC deinterlace: OFF", Toast.LENGTH_SHORT).show()
        }

        // 4. VLC Vout Group
        val voutGroup = findViewById<RadioGroup>(R.id.vlc_vout_group)
        val vout = prefs.getInt("pref_vlc_vout", 0)
        val voutCheckId = when (vout) {
            1 -> R.id.vlc_vout_android_display
            2 -> R.id.vlc_vout_android_surface
            3 -> R.id.vlc_vout_gles2
            else -> R.id.vlc_vout_auto
        }
        voutGroup?.check(voutCheckId)

        voutGroup?.setOnCheckedChangeListener { _, checkedId ->
            val (vInt, label) = when (checkedId) {
                R.id.vlc_vout_android_display -> Pair(1, "android_display")
                R.id.vlc_vout_android_surface -> Pair(2, "android_surface")
                R.id.vlc_vout_gles2 -> Pair(3, "gles2")
                else -> Pair(0, "Auto")
            }
            prefs.edit().putInt("pref_vlc_vout", vInt).apply()
            Toast.makeText(this, "VLC vout: $label", Toast.LENGTH_SHORT).show()
        }

        // 5. VLC Caching Group
        val cachingGroup = findViewById<RadioGroup>(R.id.vlc_caching_group)
        val caching = prefs.getInt("pref_vlc_network_caching", 1500)
        val cachingCheckId = when (caching) {
            3000 -> R.id.vlc_caching_3000
            5000 -> R.id.vlc_caching_5000
            10000 -> R.id.vlc_caching_10000
            else -> R.id.vlc_caching_1500
        }
        cachingGroup?.check(cachingCheckId)

        cachingGroup?.setOnCheckedChangeListener { _, checkedId ->
            val ms = when (checkedId) {
                R.id.vlc_caching_3000 -> 3000
                R.id.vlc_caching_5000 -> 5000
                R.id.vlc_caching_10000 -> 10000
                else -> 1500
            }
            prefs.edit().putInt("pref_vlc_network_caching", ms).apply()
            Toast.makeText(this, "VLC caching: $ms ms", Toast.LENGTH_SHORT).show()
        }

        // 6. Reset VLC Button
        findViewById<View?>(R.id.vlc_reset_button)?.setOnClickListener {
            prefs.edit()
                .putInt("pref_vlc_hw_decoder", 0)
                .putString("acceleration", "HW (Hardware)")
                .putInt("pref_vlc_hw_impl", 0)
                .putBoolean("pref_vlc_hw_force_only", false)
                .putBoolean("pref_vlc_use_texture", false)
                .putBoolean("pref_vlc_deinterlace", false)
                .putInt("pref_vlc_vout", 0)
                .putInt("pref_vlc_network_caching", 1500)
                .apply()

            hwGroup?.check(R.id.vlc_hw_auto)
            hwImplGroup?.check(R.id.vlc_hw_impl_auto)
            forceHwSwitch?.isChecked = false
            textureSwitch?.isChecked = false
            deinterlaceSwitch?.isChecked = false
            voutGroup?.check(R.id.vlc_vout_auto)
            cachingGroup?.check(R.id.vlc_caching_1500)

            Toast.makeText(this, "Setelan VLC di-reset", Toast.LENGTH_SHORT).show()
        }

        // Attach DPAD_LEFT listener to all focusable items in content_vlc to return to menu_vlc
        val backToMenuVlc = View.OnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                findViewById<View?>(R.id.menu_vlc)?.requestFocus()
                return@OnKeyListener true
            }
            false
        }

        val vlcViews = listOf(
            R.id.vlc_hw_auto, R.id.vlc_hw_on, R.id.vlc_hw_plus, R.id.vlc_hw_off,
            R.id.vlc_hw_impl_auto, R.id.vlc_hw_impl_mediacodec, R.id.vlc_hw_impl_mediacodec_ndk,
            R.id.setting_vlc_hw_force_only, R.id.setting_vlc_texture, R.id.setting_vlc_deinterlace,
            R.id.vlc_vout_auto, R.id.vlc_vout_android_display, R.id.vlc_vout_android_surface, R.id.vlc_vout_gles2,
            R.id.vlc_caching_1500, R.id.vlc_caching_3000, R.id.vlc_caching_5000, R.id.vlc_caching_10000,
            R.id.vlc_reset_button
        )
        for (id in vlcViews) {
            findViewById<View?>(id)?.setOnKeyListener(backToMenuVlc)
        }
    }
}
