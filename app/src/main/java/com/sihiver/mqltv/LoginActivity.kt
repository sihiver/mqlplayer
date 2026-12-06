package com.sihiver.mqltv

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class LoginActivity : ComponentActivity() {

    private lateinit var bgWallpaper: ImageView
    private lateinit var baseUrlInput: EditText
    private lateinit var usernameInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var loginButton: Button
    private lateinit var loginStatus: TextView

    sealed class LoginResult {
        data class Success(
            val serverBaseUrl: String,
            val username: String,
            val playlistUrl: String,
            val appKey: String,
            val expiresAtRaw: String,
            val expiresAtMillis: Long,
            val isExpired: Boolean,
            val playlistId: Long = -1L,
            val refreshToken: String = "",
        ) : LoginResult()

        data class Expired(
            val serverBaseUrl: String,
            val username: String,
            val appKey: String,
            val expiresAtRaw: String,
            val expiresAtMillis: Long,
            val message: String,
            val playlistUrl: String = "",
            val playlistId: Long = -1L,
            val refreshToken: String = "",
        ) : LoginResult()

        data class Error(val message: String) : LoginResult()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Jika sudah login, langsung ke MainActivity
        if (AuthRepository.isLoggedIn(this)) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_login)

        bgWallpaper = findViewById(R.id.bg_wallpaper)
        baseUrlInput = findViewById(R.id.login_base_url)
        usernameInput = findViewById(R.id.login_username)
        passwordInput = findViewById(R.id.login_password)
        loginButton = findViewById(R.id.login_button)
        loginStatus = findViewById(R.id.login_status)

        // Inisialisasi data input
        lifecycleScope.launch {
            val serverBaseUrl = AuthRepository.getServerBaseUrl(this@LoginActivity)
            val savedUsername = AuthRepository.getUsername(this@LoginActivity)
            val savedPassword = AuthRepository.getPassword(this@LoginActivity)

            baseUrlInput.setText(serverBaseUrl)
            usernameInput.setText(savedUsername)
            passwordInput.setText(savedPassword)

            if (savedUsername.isNotBlank() && savedPassword.isNotBlank()) {
                loginButton.requestFocus()
            } else if (savedUsername.isNotBlank()) {
                passwordInput.requestFocus()
            } else {
                usernameInput.requestFocus()
            }
        }

        passwordInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                performLogin()
                true
            } else {
                false
            }
        }

        loginButton.setOnClickListener {
            performLogin()
        }
    }

    private fun setBusy(busy: Boolean) {
        loginButton.isEnabled = !busy
        usernameInput.isEnabled = !busy
        passwordInput.isEnabled = !busy
        baseUrlInput.isEnabled = !busy
        loginButton.text = if (busy) "Memproses..." else "Masuk Sekarang"
    }

    private fun performLogin() {
        val serverUrl = baseUrlInput.text.toString().trim()
        val username = usernameInput.text.toString().trim()
        val password = passwordInput.text.toString().trim()

        if (username.isBlank()) {
            loginStatus.text = "Username / Email wajib diisi"
            loginStatus.visibility = View.VISIBLE
            usernameInput.requestFocus()
            return
        }

        if (password.isBlank()) {
            loginStatus.text = "Password wajib diisi"
            loginStatus.visibility = View.VISIBLE
            passwordInput.requestFocus()
            return
        }

        setBusy(true)
        loginStatus.visibility = View.GONE

        lifecycleScope.launch {
            val result = try {
                login(serverUrl, username, password)
            } catch (e: Exception) {
                LoginResult.Error(e.message ?: "Login gagal")
            }

            setBusy(false)

            when (result) {
                is LoginResult.Success -> {
                    val prevUser = AuthRepository.getUsername(this@LoginActivity)
                    val prevBase = AuthRepository.getServerBaseUrl(this@LoginActivity)
                    val switchedAccount = (prevUser.isNotBlank() && !prevUser.equals(result.username, ignoreCase = true)) ||
                        (prevBase.isNotBlank() && !prevBase.equals(result.serverBaseUrl, ignoreCase = true))

                    AuthRepository.savePassword(this@LoginActivity, password)
                    AuthRepository.saveSession(
                        context = this@LoginActivity,
                        serverBaseUrl = result.serverBaseUrl,
                        username = result.username,
                        playlistUrl = result.playlistUrl,
                        appKey = result.appKey,
                        expiresAtRaw = result.expiresAtRaw,
                        expiresAtMillis = result.expiresAtMillis,
                        isExpiredServer = result.isExpired,
                        playlistId = result.playlistId,
                        refreshToken = result.refreshToken,
                    )

                    ChannelRepository.clearAllChannels(this@LoginActivity)
                    if (switchedAccount) {
                        ChannelRepository.clearRecentlyWatchedAndFavorites(this@LoginActivity)
                    }
                    ChannelRepository.clearPlaylistUrls(this@LoginActivity)
                    ChannelRepository.addPlaylistUrl(this@LoginActivity, result.playlistUrl)
                    ChannelRepository.removeDefaultSamplePlaylistForLoggedInUser(this@LoginActivity)

                    if (!result.isExpired) {
                        ChannelRepository.warmUpOrRevalidateAsync(applicationContext, force = true)
                    }

                    if (result.isExpired) {
                        startActivity(Intent(this@LoginActivity, ExpiredActivity::class.java))
                    } else {
                        startActivity(Intent(this@LoginActivity, MainActivity::class.java))
                    }
                    finish()
                }

                is LoginResult.Expired -> {
                    AuthRepository.savePassword(this@LoginActivity, password)
                    AuthRepository.saveSession(
                        context = this@LoginActivity,
                        serverBaseUrl = result.serverBaseUrl,
                        username = result.username,
                        playlistUrl = result.playlistUrl,
                        appKey = result.appKey,
                        expiresAtRaw = result.expiresAtRaw,
                        expiresAtMillis = result.expiresAtMillis,
                        isExpiredServer = true,
                        playlistId = result.playlistId,
                        refreshToken = result.refreshToken,
                    )

                    ChannelRepository.clearAllChannels(this@LoginActivity)
                    if (result.playlistUrl.isNotBlank()) {
                        ChannelRepository.clearPlaylistUrls(this@LoginActivity)
                        ChannelRepository.addPlaylistUrl(this@LoginActivity, result.playlistUrl)
                        ChannelRepository.removeDefaultSamplePlaylistForLoggedInUser(this@LoginActivity)
                    }

                    startActivity(Intent(this@LoginActivity, ExpiredActivity::class.java))
                    finish()
                }

                is LoginResult.Error -> {
                    loginStatus.text = result.message
                    loginStatus.visibility = View.VISIBLE
                }
            }
        }
    }

    private suspend fun login(serverBaseUrlRaw: String, usernameRaw: String, passwordRaw: String): LoginResult {
        val inputTrimmed = serverBaseUrlRaw.trim()
        val hadScheme = inputTrimmed.contains("://")
        val serverBaseUrl = AuthRepository.normalizeServerBaseUrl(inputTrimmed)
        val username = usernameRaw.trim()
        val password = passwordRaw.trim()

        if (username.isBlank()) return LoginResult.Error("Username/Email wajib diisi")
        if (password.isBlank()) return LoginResult.Error("Password wajib diisi")

        return withContext(Dispatchers.IO) {
            fun doLogin(baseUrl: String, redirectCount: Int = 0): Pair<Int, JSONObject> {
                if (redirectCount > 3) return 301 to JSONObject().put("error", "Terlalu banyak redirect")
                val url = URL("$baseUrl/api/auth/login")
                val connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 8000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                }

                val payload = JSONObject()
                    .put("email", username)
                    .put("password", password)
                    .toString()

                connection.outputStream.use { os ->
                    os.write(payload.toByteArray(Charsets.UTF_8))
                }

                val status = connection.responseCode

                if (status == 301 || status == 302 || status == 307 || status == 308) {
                    val redirectUrl = connection.getHeaderField("Location")
                    if (!redirectUrl.isNullOrBlank()) {
                        val newBaseUrl = try {
                            val parsedUrl = java.net.URL(redirectUrl)
                            val portStr = if (parsedUrl.port != -1) ":${parsedUrl.port}" else ""
                            "${parsedUrl.protocol}://${parsedUrl.host}$portStr"
                        } catch (_: Exception) {
                            ""
                        }
                        if (newBaseUrl.isNotBlank() && newBaseUrl != baseUrl) {
                            this@LoginActivity.getSharedPreferences("auth_prefs", Context.MODE_PRIVATE)
                                .edit().putString("server_base_url", newBaseUrl).apply()
                            return doLogin(newBaseUrl, redirectCount + 1)
                        }
                    }
                }

                val body = try {
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    BufferedReader(InputStreamReader(stream)).use { it.readText() }
                } catch (_: Exception) {
                    ""
                }

                val json = try {
                    if (body.isNotBlank()) JSONObject(body) else JSONObject()
                } catch (_: Exception) {
                    JSONObject()
                }

                return status to json
            }

            var usedBaseUrl = serverBaseUrl
            val (status, json) = try {
                doLogin(usedBaseUrl)
            } catch (e: Exception) {
                val host = inputTrimmed.ifBlank { "tv.mqlspot.my.id" }.removeSuffix("/")
                if (!hadScheme && AuthRepository.isLikelyLocalDevUrl(host)) {
                    val httpBase = AuthRepository.normalizeServerBaseUrl("http://$host")
                    usedBaseUrl = httpBase
                    try {
                        doLogin(usedBaseUrl)
                    } catch (_: Exception) {
                        throw e
                    }
                } else {
                    throw e
                }
            }

            if (status !in 200..299) {
                val message = json.optString("error", "").ifBlank { "HTTP $status" }
                return@withContext LoginResult.Error(message)
            }

            val appKey = json.optString("token", "").trim()
            val refreshToken = json.optString("refreshToken", json.optString("refresh_token", "")).trim()
            if (appKey.isBlank()) {
                return@withContext LoginResult.Error("Response tidak valid: token kosong")
            }

            val serverTimeRaw = json.optString("serverTime", "").trim()
            if (serverTimeRaw.isNotBlank()) {
                val serverMs = AuthRepository.parseExpiresAtMillis(serverTimeRaw)
                if (serverMs > 0L) {
                    TimeSync.updateServerTime(serverMs)
                }
            }

            val user = json.optJSONObject("user")
                ?: return@withContext LoginResult.Error("Response tidak valid: user kosong")

            val expiresAtRaw = if (!user.isNull("expiresAt")) user.optString("expiresAt", "").trim() else ""
            val expiresAtMillis = AuthRepository.parseExpiresAtMillis(expiresAtRaw)
            val isExpired = if (user.has("subscriptionActive") && !user.isNull("subscriptionActive")) {
                !user.optBoolean("subscriptionActive", true) ||
                        (expiresAtMillis > 0L && TimeSync.currentTimeMillis() >= expiresAtMillis)
            } else {
                expiresAtMillis > 0L && TimeSync.currentTimeMillis() >= expiresAtMillis
            }

            val fullPlaylistUrl = "$usedBaseUrl/api/channels?limit=10000"

            if (isExpired) {
                return@withContext LoginResult.Expired(
                    serverBaseUrl = usedBaseUrl,
                    username = username,
                    appKey = appKey,
                    expiresAtRaw = expiresAtRaw,
                    expiresAtMillis = expiresAtMillis,
                    message = "Akun sudah expired",
                    playlistUrl = fullPlaylistUrl,
                    playlistId = -1L,
                    refreshToken = refreshToken,
                )
            }

            LoginResult.Success(
                serverBaseUrl = usedBaseUrl,
                username = username,
                playlistUrl = fullPlaylistUrl,
                appKey = appKey,
                expiresAtRaw = expiresAtRaw,
                expiresAtMillis = expiresAtMillis,
                isExpired = false,
                playlistId = -1L,
                refreshToken = refreshToken,
            )
        }
    }
}
