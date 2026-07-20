package com.sihiver.mqltv

import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.sihiver.mqltv.repository.AuthRepository
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ExpiredActivity : ComponentActivity() {

    private val clockHandler = Handler(Looper.getMainLooper())
    private var clockView: TextView? = null
    private var mediaPlayer: MediaPlayer? = null

    private val clockTick = object : Runnable {
        override fun run() {
            clockView?.let {
                val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                it.text = time
            }
            clockHandler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_expired)

        // If user is not logged in, go back to login.
        if (!AuthRepository.isLoggedIn(this)) {
            val i = Intent(this, LoginActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            startActivity(i)
            finish()
            return
        }

        clockView = findViewById(R.id.expired_clock)

        // Aktifkan marquee (harus selected = true agar berjalan)
        val marquee = findViewById<TextView>(R.id.expired_marquee)
        marquee?.isSelected = true

        val img = findViewById<ImageView>(R.id.expired_image)
        val content = findViewById<View>(R.id.expired_content)

        val resId = resources.getIdentifier("subscription_expired", "drawable", packageName)
        if (resId != 0 && img != null) {
            img.setImageResource(resId)
            img.visibility = View.VISIBLE
            content?.visibility = View.GONE
        } else {
            img?.visibility = View.GONE
            content?.visibility = View.VISIBLE
        }

        val btn = findViewById<Button>(R.id.expired_btn_refresh)
        btn?.setOnClickListener {
            AuthRepository.logout(this@ExpiredActivity)
            val i = Intent(this@ExpiredActivity, LoginActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            startActivity(i)
            finish()
        }

        // TV-friendly focus
        btn?.requestFocus()
    }

    override fun onResume() {
        super.onResume()

        // Jika admin sudah perpanjang, refresh status dan tutup layar expired.
        if (AuthRepository.isLoggedIn(this)) {
            android.util.Log.d("ExpiredActivity", "onResume: refreshing account status")
            lifecycleScope.launch {
                val expired = AuthRepository.probeExpiredFromPlaylistUrl(this@ExpiredActivity) ||
                        AuthRepository.probeExpiredFromLoginIfNeeded(this@ExpiredActivity, minIntervalMs = 0L)
                android.util.Log.d("ExpiredActivity", "onResume: refresh done. still expired=$expired")
                if (!expired) {
                    android.util.Log.d("ExpiredActivity", "onResume: finishing because subscription is active")
                    finish()
                }
            }
        }

        // Mulai jam saat layar aktif kembali
        clockHandler.removeCallbacks(clockTick)
        clockHandler.post(clockTick)

        // Mulai backsound
        startBacksound()
    }

    override fun onPause() {
        super.onPause()
        // Hentikan jam saat layar tidak terlihat (hemat CPU)
        clockHandler.removeCallbacks(clockTick)
        // Pause backsound saat layar tidak aktif
        stopBacksound()
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseBacksound()
    }

    private fun startBacksound() {
        if (mediaPlayer != null) {
            if (mediaPlayer?.isPlaying == false) mediaPlayer?.start()
            return
        }
        val resId = resources.getIdentifier("expired_bg", "raw", packageName)
        if (resId == 0) return // File tidak ada — lewati saja
        try {
            mediaPlayer = MediaPlayer.create(this, resId).apply {
                isLooping = true
                setVolume(0.6f, 0.6f) // Volume 60% kiri & kanan
                start()
            }
        } catch (ignored: Exception) {
            // Jika terjadi error, abaikan saja — layar tetap tampil
        }
    }

    private fun stopBacksound() {
        try {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
            }
        } catch (ignored: Exception) {}
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Tombol back di remote TV → kembali ke layar sebelumnya.
                finish()
            }
        })
    }

    private fun releaseBacksound() {
        try {
            mediaPlayer?.let {
                it.stop()
                it.release()
                mediaPlayer = null
            }
        } catch (ignored: Exception) {}
    }

}
