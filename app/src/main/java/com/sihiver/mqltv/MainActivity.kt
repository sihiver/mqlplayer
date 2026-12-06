package com.sihiver.mqltv

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.sihiver.mqltv.repository.AuthRepository
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!AuthRepository.isLoggedIn(this)) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleExitBackPressed()
            }
        })

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.content_container, LiveTvFragment.newInstance(false))
                .commit()
        }

        TimeSync.syncAsync(this)

        lifecycleScope.launch {
            try {
                AppUpdater.checkForUpdate(this@MainActivity)
            } catch (_: Exception) {}
        }
    }

    override fun onResume() {
        super.onResume()
        com.sihiver.mqltv.service.PresenceManager.stopExternalPresenceIfActive(applicationContext)
        window.decorView.postDelayed({
            if (currentFocus == null) {
                val frag = supportFragmentManager.findFragmentById(R.id.content_container) as? LiveTvFragment
                frag?.restoreFocus()
            }
        }, 120)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) {
            startActivity(Intent(this, SettingsActivity::class.java))
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_GREEN) {
            val frag = supportFragmentManager.findFragmentById(R.id.content_container) as? LiveTvFragment
            frag?.triggerManualRefresh()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private var lastBackPressedAt = 0L
    private var exitToast: Toast? = null

    private fun handleExitBackPressed() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBackPressedAt < EXIT_BACK_INTERVAL_MS) {
            exitToast?.cancel()
            finish()
            return
        }
        lastBackPressedAt = now
        exitToast?.cancel()
        exitToast = Toast.makeText(this, "Tekan KEMBALI sekali lagi untuk keluar", Toast.LENGTH_SHORT).also { it.show() }
    }

    companion object {
        private const val EXIT_BACK_INTERVAL_MS = 2000L
    }
}
