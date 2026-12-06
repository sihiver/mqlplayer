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
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

class ExpiredActivity : ComponentActivity() {

    companion object {
        private const val STATUS_POLL_INTERVAL_MS = 10_000L
    }

    private val clockHandler = Handler(Looper.getMainLooper())
    private var clockView: TextView? = null
    private var mediaPlayer: MediaPlayer? = null
    private var pollJob: Job? = null

    private val clockTick = object : Runnable {
        override fun run() {
            clockView?.let {
                val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(TimeSync.getDate())
                it.text = time
            }
            clockHandler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_expired)

        if (!AuthRepository.isLoggedIn(this)) {
            val i = Intent(this, LoginActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            startActivity(i)
            finish()
            return
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Tombol back di remote TV → kembali ke layar sebelumnya tanpa logout.
                lifecycleScope.launch {
                    AuthRepository.refreshAccountStatusNow(applicationContext)
                }
                finish()
            }
        })

        clockView = findViewById(R.id.expired_clock)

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
            // Kembali ke daftar channel tanpa melakukan logout!
            // Sekaligus cek status terbaru di latar belakang bila admin baru saja memperpanjang.
            lifecycleScope.launch {
                AuthRepository.refreshAccountStatusNow(applicationContext)
            }
            finish()
        }

        btn?.requestFocus()
    }

    override fun onResume() {
        super.onResume()

        // Polling otomatis segera & tiap 10 detik: begitu admin memperpanjang langganan,
        // layar Expired langsung menutup otomatis & me-refresh daftar channel paket baru.
        pollJob?.cancel()
        if (AuthRepository.isLoggedIn(this)) {
            pollJob = lifecycleScope.launch {
                while (isActive) {
                    if (!AuthRepository.isLoggedIn(this@ExpiredActivity)) {
                        finish()
                        return@launch
                    }
                    val stillExpired = AuthRepository.refreshAccountStatusNow(this@ExpiredActivity)
                    android.util.Log.d("ExpiredActivity", "Status poll done. still expired=$stillExpired")
                    if (!stillExpired) {
                        android.util.Log.d("ExpiredActivity", "Subscription renewed! Closing ExpiredActivity.")
                        ChannelRepository.warmUpOrRevalidateAsync(applicationContext, force = true)
                        finish()
                        return@launch
                    }
                    delay(STATUS_POLL_INTERVAL_MS)
                }
            }
        }

        clockHandler.removeCallbacks(clockTick)
        clockHandler.post(clockTick)
        startBacksound()
    }

    override fun onPause() {
        super.onPause()
        pollJob?.cancel()
        pollJob = null
        clockHandler.removeCallbacks(clockTick)
        stopBacksound()
    }

    override fun onDestroy() {
        super.onDestroy()
        pollJob?.cancel()
        clockHandler.removeCallbacksAndMessages(null)
        releaseBacksound()
    }

    private fun startBacksound() {
        if (mediaPlayer != null) {
            if (mediaPlayer?.isPlaying == false) mediaPlayer?.start()
            return
        }
        val resId = resources.getIdentifier("expired_bg", "raw", packageName)
        if (resId == 0) return
        try {
            mediaPlayer = MediaPlayer.create(this, resId).apply {
                isLooping = true
                setVolume(0.6f, 0.6f)
                start()
            }
        } catch (_: Exception) {
        }
    }

    private fun stopBacksound() {
        try {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseBacksound() {
        try {
            mediaPlayer?.let {
                it.stop()
                it.release()
                mediaPlayer = null
            }
        } catch (_: Exception) {
        }
    }
}
