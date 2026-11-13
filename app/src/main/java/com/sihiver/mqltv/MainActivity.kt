package com.sihiver.mqltv

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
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
        window.decorView.postDelayed({
            if (currentFocus == null) {
                val frag = supportFragmentManager.findFragmentById(R.id.content_container) as? LiveTvFragment
                frag?.restoreFocus()
            }
        }, 120)
    }

    override fun onResume() {
        super.onResume()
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
        return super.onKeyDown(keyCode, event)
    }

    override fun onBackPressed() {
        AlertDialog.Builder(this)
            .setTitle("Keluar aplikasi?")
            .setMessage("Tekan Keluar untuk menutup aplikasi.")
            .setPositiveButton("Keluar") { _, _ ->
                finish()
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
