package com.sihiver.mqltv

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sihiver.mqltv.repository.AuthRepository
import com.sihiver.mqltv.repository.ChannelRepository
import com.sihiver.mqltv.ui.theme.MQLTVTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen

@OptIn(UnstableApi::class)
class LoginActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // If already logged in, jump straight into app
        // Jika sudah login, langsung masuk app — ExpiryWatcher di MainActivity yang akan
        // menangani pengecekan expiry secara berkala (setelah delay) agar tidak salah kick-out
        // hanya karena server sesaat balas 401/403 saat buka app.
        if (AuthRepository.isLoggedIn(this)) {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            finish()
            return
        }

        setContent {
            MQLTVTheme {
                val scope = rememberCoroutineScope()

                val forceTvMode = remember {
                    getSharedPreferences("video_settings", MODE_PRIVATE)
                        .getBoolean("force_tv_mode", false)
                }
                val actualTvDevice =
                    (LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
                val isTvDevice = actualTvDevice || forceTvMode

                val usernameFocusRequester = remember { FocusRequester() }
                val passwordFocusRequester = remember { FocusRequester() }
                val loginButtonFocusRequester = remember { FocusRequester() }

                var serverBaseUrl by remember { mutableStateOf("") }
                var username by remember { mutableStateOf("") }
                var password by remember { mutableStateOf("") }

                LaunchedEffect(Unit) {
                    serverBaseUrl = AuthRepository.getServerBaseUrl(this@LoginActivity)
                    username = AuthRepository.getUsername(this@LoginActivity)
                    password = AuthRepository.getPassword(this@LoginActivity)
                }

                var isLoading by remember { mutableStateOf(false) }
                var errorMessage by remember { mutableStateOf("") }
                var loginFocused by remember { mutableStateOf(false) }
                val loginInteractionSource = remember { MutableInteractionSource() }

                var isPasswordVisible by remember { mutableStateOf(false) }

                val tvTextFieldColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFFE50914),
                    unfocusedBorderColor = Color(0x33FFFFFF),
                    focusedLabelColor = Color(0xFFE50914),
                    unfocusedLabelColor = Color(0xFFAAAAAA),
                    cursorColor = Color(0xFFE50914),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedContainerColor = Color(0x1AFFFFFF),
                    unfocusedContainerColor = Color(0x0DFFFFFF)
                )

                LaunchedEffect(isTvDevice) {
                    if (isTvDevice) {
                        usernameFocusRequester.requestFocus()
                    }
                }

                val titleFontSize = if (isTvDevice) 28.sp else 20.sp
                val fieldSpacing = if (isTvDevice) 16.dp else 12.dp
                val screenPadding = if (isTvDevice) 48.dp else 24.dp
                val buttonHeight = if (isTvDevice) 56.dp else 48.dp
                val cardMaxWidth = if (isTvDevice) 640.dp else 520.dp

                @Composable
                fun LoginFormCard() {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 0.dp)
                            .widthIn(max = cardMaxWidth),
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0x99181516),
                        ),
                        border = BorderStroke(1.dp, Color(0x1DFFFFFF)),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(if (isTvDevice) 32.dp else 24.dp),
                            verticalArrangement = Arrangement.spacedBy(fieldSpacing),
                        ) {
                            Text(
                                text = "Sign In",
                                fontSize = titleFontSize,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )

                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it },
                                label = { Text("Username") },
                                singleLine = true,
                                colors = tvTextFieldColors,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                keyboardActions = KeyboardActions(
                                    onNext = { passwordFocusRequester.requestFocus() }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(usernameFocusRequester)
                                    .onKeyEvent { event ->
                                        if (!isTvDevice) return@onKeyEvent false
                                        if (event.type != KeyEventType.KeyUp) return@onKeyEvent false
                                        when (event.key) {
                                            Key.DirectionDown -> {
                                                passwordFocusRequester.requestFocus()
                                                true
                                            }
                                            else -> false
                                        }
                                    }
                            )

                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text("Password") },
                                singleLine = true,
                                visualTransformation = if (isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    val icon = if (isPasswordVisible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff
                                    val desc = if (isPasswordVisible) "Hide password" else "Show password"
                                    IconButton(onClick = { isPasswordVisible = !isPasswordVisible }) {
                                        Icon(imageVector = icon, contentDescription = desc, tint = Color(0xFFAAAAAA))
                                    }
                                },
                                colors = tvTextFieldColors,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(passwordFocusRequester)
                                    .onKeyEvent { event ->
                                        if (!isTvDevice) return@onKeyEvent false
                                        if (event.type != KeyEventType.KeyUp) return@onKeyEvent false
                                        when (event.key) {
                                            Key.DirectionDown -> {
                                                loginButtonFocusRequester.requestFocus()
                                                true
                                            }
                                            Key.DirectionUp -> {
                                                usernameFocusRequester.requestFocus()
                                                true
                                            }
                                            else -> false
                                        }
                                    },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(
                                    onDone = { loginButtonFocusRequester.requestFocus() }
                                )
                            )

                            if (errorMessage.isNotBlank()) {
                                Text(
                                    text = errorMessage,
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = if (isTvDevice) 16.sp else 13.sp,
                                )
                            }

                            fun handleLoginClick() {
                                errorMessage = ""
                                isLoading = true
                                scope.launch {
                                    val result = try {
                                        login(serverBaseUrl, username, password)
                                    } catch (e: Exception) {
                                        LoginResult.Error(e.message ?: "Login failed")
                                    }

                                    when (result) {
                                        is LoginResult.Success -> {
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
                                            )

                                            ChannelRepository.clearPlaylistUrls(this@LoginActivity)
                                            ChannelRepository.addPlaylistUrl(this@LoginActivity, result.playlistUrl)
                                            ChannelRepository.removeDefaultSamplePlaylistForLoggedInUser(this@LoginActivity)

                                            if (result.isExpired) {
                                                startActivity(Intent(this@LoginActivity, ExpiredActivity::class.java))
                                                finish()
                                            } else {
                                                startActivity(Intent(this@LoginActivity, MainActivity::class.java))
                                                finish()
                                            }
                                        }

                                        is LoginResult.Error -> {
                                            isLoading = false
                                            errorMessage = result.message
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
                                            )

                                            if (result.playlistUrl.isNotBlank()) {
                                                ChannelRepository.clearPlaylistUrls(this@LoginActivity)
                                                ChannelRepository.addPlaylistUrl(this@LoginActivity, result.playlistUrl)
                                                ChannelRepository.removeDefaultSamplePlaylistForLoggedInUser(this@LoginActivity)
                                            }

                                            startActivity(Intent(this@LoginActivity, ExpiredActivity::class.java))
                                            finish()
                                        }
                                    }
                                }
                            }

                            val loginShape = RoundedCornerShape(12.dp)
                            val loginEnabled = !isLoading
                            val loginBackground = when {
                                isLoading -> Color(0xFF9E0810)
                                !loginEnabled -> Color(0xFF7A0C10)
                                loginFocused && isTvDevice -> Color(0xFFFF3B3B)
                                else -> Color(0xFFE50914)
                            }
                            val loginFocusBorder = if (isTvDevice && loginFocused) {
                                BorderStroke(3.dp, Color.White)
                            } else {
                                BorderStroke(0.dp, Color.Transparent)
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(buttonHeight)
                                    .alpha(if (isLoading) 0.85f else 1f)
                                    .then(
                                        if (isTvDevice && loginFocused && !isLoading) {
                                            Modifier.scale(1.03f)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .focusRequester(loginButtonFocusRequester)
                                    .onFocusChanged { loginFocused = it.isFocused }
                                    .focusable(
                                        enabled = loginEnabled,
                                        interactionSource = loginInteractionSource,
                                    )
                                    .onKeyEvent { event ->
                                        if (!isTvDevice) return@onKeyEvent false
                                        when (event.type) {
                                            KeyEventType.KeyDown -> when (event.key) {
                                                Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> {
                                                    if (loginEnabled) handleLoginClick()
                                                    true
                                                }
                                                else -> false
                                            }
                                            KeyEventType.KeyUp -> when (event.key) {
                                                Key.DirectionUp -> {
                                                    passwordFocusRequester.requestFocus()
                                                    true
                                                }
                                                else -> false
                                            }
                                            else -> false
                                        }
                                    }
                                    .clickable(
                                        enabled = loginEnabled,
                                        interactionSource = loginInteractionSource,
                                        indication = null,
                                    ) { handleLoginClick() }
                                    .border(loginFocusBorder, loginShape)
                                    .background(loginBackground, loginShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (isLoading) "Memproses..." else "Login",
                                    color = Color.White,
                                    fontSize = if (isTvDevice) 18.sp else 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                val backgroundBrush = Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF0A1F3C), // Navy biru gelap — sama dengan splash screen
                        Color(0xFF060F1E)  // Varian lebih gelap
                    )
                )

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color.Transparent
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(backgroundBrush)
                    ) {
                        val isLandscape = isTvDevice || LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

                        if (isLandscape) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(screenPadding),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 40.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.Start
                                ) {
                                    Text(
                                        text = "MQLTV",
                                        fontSize = 54.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFE50914),
                                        letterSpacing = 2.sp
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Text(
                                        text = "Premium IPTV Gateway",
                                        fontSize = 24.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = "Akses seluruh channel TV premium, serial, dan dynamic streaming Anda secara langsung dan cepat di mana saja.",
                                        fontSize = 16.sp,
                                        color = Color(0xFFB3B3B3),
                                        lineHeight = 24.sp
                                    )
                                }

                                Box(
                                    modifier = Modifier.weight(1.1f),
                                    contentAlignment = Alignment.Center
                                ) {
                                    LoginFormCard()
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(screenPadding),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "MQLTV",
                                    fontSize = 40.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFE50914),
                                    letterSpacing = 2.sp,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Premium IPTV Gateway",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFFAAAAAA),
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(36.dp))

                                LoginFormCard()
                            }
                        }

                        if (isLoading) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0xCC060F1E))
                                    .clickable(enabled = false) {}, // Intercept clicks
                                contentAlignment = Alignment.Center
                            ) {
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = Color(0xFF0E1A2C),
                                    ),
                                    border = BorderStroke(1.dp, Color(0x3300BCD4)),
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.padding(24.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 36.dp, vertical = 28.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            color = Color(0xFF00BCD4),
                                            strokeWidth = 4.dp
                                        )
                                        Text(
                                            text = "Menghubungkan ke Server...",
                                            color = Color.White,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private sealed class LoginResult {
        data class Success(
            val serverBaseUrl: String,
            val username: String,
            val playlistUrl: String,
            val appKey: String,
            val expiresAtRaw: String,
            val expiresAtMillis: Long,
            val isExpired: Boolean,
            /** >0: `GET /public/m3u/{id}.m3u` (mql_manager). */
            val playlistId: Long = -1L,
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
        ) : LoginResult()

        data class Error(val message: String) : LoginResult()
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
                    connectTimeout = 15000
                    readTimeout = 15000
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
                            this@LoginActivity.getSharedPreferences("auth_prefs", android.content.Context.MODE_PRIVATE)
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
                // If user entered a host without scheme, try http:// as fallback ONLY if it is a local dev URL.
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
            if (appKey.isBlank()) {
                return@withContext LoginResult.Error("Response tidak valid: token kosong")
            }

            val user = json.optJSONObject("user")
                ?: return@withContext LoginResult.Error("Response tidak valid: user kosong")

            val expiresAtRaw = user.optString("expiresAt", "").trim()
            val expiresAtMillis = AuthRepository.parseExpiresAtMillis(expiresAtRaw)
            val isExpired = expiresAtMillis > 0L && System.currentTimeMillis() >= expiresAtMillis

            val fullPlaylistUrl = "$usedBaseUrl/api/channels?limit=1000"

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
            )
        }
    }

}
