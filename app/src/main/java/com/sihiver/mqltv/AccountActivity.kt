package com.sihiver.mqltv

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import java.util.Locale

class AccountActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_account)

        val profileLetter: TextView = findViewById(R.id.account_profile_letter)
        val nameView: TextView = findViewById(R.id.account_name)
        val usernameView: TextView = findViewById(R.id.account_username)
        val statusView: TextView = findViewById(R.id.account_status)
        val packagesView: TextView = findViewById(R.id.account_packages)
        val expiresView: TextView = findViewById(R.id.account_expires)
        val closeBtn: Button = findViewById(R.id.account_close)
        val logoutBtn: Button = findViewById(R.id.account_logout)

        val username = AuthRepository.getUsername(this).ifBlank { "User" }
        val expiresAt = AuthRepository.getExpiresAtRaw(this).ifBlank { "-" }
        val isExpired = AuthRepository.isExpiredNow(this)

        profileLetter.text = username.take(1).uppercase(Locale.US)
        nameView.text = username
        usernameView.text = "@$username"
        packagesView.text = "Premium"
        expiresView.text = expiresAt

        if (isExpired) {
            statusView.text = "EXPIRED"
            statusView.setTextColor(Color.parseColor("#EF4444"))
            statusView.setBackgroundResource(R.drawable.account_badge_expired)
        } else {
            statusView.text = "AKTIF"
            statusView.setTextColor(Color.parseColor("#34D399"))
            statusView.setBackgroundResource(R.drawable.account_badge_active)
        }

        closeBtn.setOnClickListener {
            finish()
        }

        logoutBtn.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Keluar Akun")
                .setMessage("Yakin ingin logout dari akun MQLTV?")
                .setPositiveButton("Logout") { _, _ ->
                    AuthRepository.logoutAndNotifyBackend(this)
                    ChannelRepository.clearAllChannels(this)
                    ChannelRepository.clearRecentlyWatchedAndFavorites(this)
                    ChannelRepository.clearPlaylistUrls(this)
                    val intent = Intent(this, LoginActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    }
                    startActivity(intent)
                    finish()
                }
                .setNegativeButton("Batal", null)
                .show()
        }

        closeBtn.requestFocus()
    }
}
