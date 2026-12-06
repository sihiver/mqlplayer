@file:Suppress("DEPRECATION")

package com.sihiver.mqltv.repository

import android.content.Context
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max

object AuthRepository {
    private const val DEFAULT_PUBLIC_SERVER_BASE_URL = "https://tv.mqlspot.my.id"

    private const val PREFS_AUTH = "mqltv_auth"
    private const val PREFS_SECURE = "mqltv_secure"

    private const val KEY_LOGGED_IN = "logged_in"
    private const val KEY_SERVER_BASE_URL = "server_base_url"
    private const val KEY_USERNAME = "username"
    private const val KEY_PLAYLIST_URL = "playlist_url"
    /** >0 = pakai GET /public/m3u/{id}.m3u (mql_manager). -1 = tidak dipakai. */
    private const val KEY_PLAYLIST_ID = "playlist_id"
    private const val KEY_APP_KEY = "app_key"

    private const val KEY_EXPIRES_AT_RAW = "expires_at_raw"
    private const val KEY_EXPIRES_AT_MILLIS = "expires_at_millis"
    private const val KEY_IS_EXPIRED_SERVER = "is_expired_server"
    private const val KEY_LAST_STATUS_CHECKED_AT = "last_status_checked_at"

    private const val KEY_PASSWORD = "password"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_LAST_LOGIN_PROBE_AT = "last_login_probe_at"
    private const val KEY_LAST_PLAYLIST_SYNCED_AT = "last_playlist_synced_at"
    private val tokenRefreshMutex = Mutex()

    private fun securePrefs(context: Context) = EncryptedSharedPreferences.create(
        context,
        PREFS_SECURE,
        MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    suspend fun savePassword(context: Context, password: String) = withContext(Dispatchers.IO) {
        val trimmed = password.trim()
        if (trimmed.isBlank()) return@withContext
        securePrefs(context).edit { putString(KEY_PASSWORD, trimmed) }
    }

    suspend fun getPassword(context: Context): String = withContext(Dispatchers.IO) {
        try {
            securePrefs(context).getString(KEY_PASSWORD, "")?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun isLoggedIn(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_LOGGED_IN, false)
    }

    fun getServerBaseUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SERVER_BASE_URL, "")?.trim().orEmpty()
        return normalizeServerBaseUrl(raw)
    }

    fun isLikelyLocalDevUrl(rawInput: String): Boolean {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return false

        val withoutScheme = trimmed.substringAfter("://", trimmed)
        val hostPort = withoutScheme.substringBefore('/').trim()
        val host = hostPort.substringBefore(':').trim().lowercase(Locale.US)

        if (host == "localhost" || host == "127.0.0.1") return true
        if (host.startsWith("192.168.")) return true
        if (host.startsWith("10.")) return true
        if (host.startsWith("172.")) return true

        return false
    }

    fun normalizeServerBaseUrl(rawInput: String): String {
        val trimmed = rawInput.trim()
        val base = trimmed.ifBlank { DEFAULT_PUBLIC_SERVER_BASE_URL }

        val withScheme = if (base.contains("://")) {
            base
        } else {
            if (isLikelyLocalDevUrl(base)) {
                "http://$base"
            } else {
                "https://$base"
            }
        }

        return withScheme.removeSuffix("/")
    }

    fun getUsername(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        return prefs.getString(KEY_USERNAME, "")?.trim().orEmpty()
    }

    fun getPlaylistUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        return prefs.getString(KEY_PLAYLIST_URL, "")?.trim().orEmpty()
    }

    fun getPlaylistId(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_PLAYLIST_ID, -1L)
    }

    /**
     * URL unduhan M3U publik sesuai **mql_manager**:
     * - Jika [getPlaylistId] > 0: `GET /public/m3u/{playlistId}.m3u`
     * - Jika tidak: `GET /public/users/{appKey}/playlist.m3u`
     * - Fallback: [getPlaylistUrl]
     */
    fun getResolvedPlaylistUrl(context: Context): String {
        val base = getServerBaseUrl(context).trim()
        return if (base.isNotBlank()) {
            "$base/api/channels?limit=10000"
        } else {
            getPlaylistUrl(context)
        }
    }

    fun getAppKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        return prefs.getString(KEY_APP_KEY, "")?.trim().orEmpty()
    }

    fun getRefreshToken(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        return prefs.getString(KEY_REFRESH_TOKEN, "")?.trim().orEmpty()
    }

    private enum class BackendAuthError {
        NONE,
        SESSION_REVOKED,
        ACCOUNT_BANNED,
        REFRESH_INVALID,
        INVALID_CREDENTIALS,
    }

    private fun classifyBackendAuthError(httpCode: Int, bodyStr: String?): BackendAuthError {
        if (httpCode != 401 && httpCode != 403) return BackendAuthError.NONE
        val trimmed = bodyStr?.trim().orEmpty()
        if (!trimmed.startsWith("{")) return BackendAuthError.NONE
        return try {
            val json = JSONObject(trimmed)
            val code = json.optString("code", "").trim().uppercase(Locale.US)
            val err = json.optString("error", "").trim().lowercase(Locale.US)
            when {
                code == "SESSION_REVOKED" || err.contains("sesi telah diakhiri") || err.contains("sesi telah berakhir") ->
                    BackendAuthError.SESSION_REVOKED
                code == "ACCOUNT_BANNED" || err.contains("akun ini telah diblokir") ->
                    BackendAuthError.ACCOUNT_BANNED
                code == "INVALID_CREDENTIALS" || err.contains("email atau password salah") ->
                    BackendAuthError.INVALID_CREDENTIALS
                code == "REFRESH_INVALID" || err.contains("refresh token tidak valid") ->
                    BackendAuthError.REFRESH_INVALID
                else -> BackendAuthError.NONE
            }
        } catch (_: Exception) {
            BackendAuthError.NONE
        }
    }

    private fun syncServerClockFromResponse(conn: HttpURLConnection?, json: JSONObject?) {
        try {
            val serverTimeIso = json?.optString("serverTime", "")?.trim().orEmpty()
            if (serverTimeIso.isNotBlank()) {
                val ms = parseExpiresAtMillis(serverTimeIso)
                if (ms > 0L) {
                    com.sihiver.mqltv.TimeSync.updateServerTime(ms)
                    return
                }
            }
            val dateHdr = conn?.getHeaderField("Date")?.trim().orEmpty()
            if (dateHdr.isNotBlank()) {
                val rfc1123 = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }
                val parsed = rfc1123.parse(dateHdr)
                if (parsed != null && parsed.time > 0L) {
                    com.sihiver.mqltv.TimeSync.updateServerTime(parsed.time)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun computeIsExpired(userOrRoot: JSONObject?, expiresAtMillis: Long): Boolean {
        if (userOrRoot != null && userOrRoot.has("subscriptionActive") && !userOrRoot.isNull("subscriptionActive")) {
            val subActive = userOrRoot.optBoolean("subscriptionActive", true)
            if (!subActive) return true
            if (expiresAtMillis > 0L) {
                return com.sihiver.mqltv.TimeSync.currentTimeMillis() >= expiresAtMillis
            }
            return false
        }
        return expiresAtMillis > 0L && com.sihiver.mqltv.TimeSync.currentTimeMillis() >= expiresAtMillis
    }

    fun forceLogoutToLogin(context: Context) {
        val appCtx = context.applicationContext
        logout(appCtx)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val intent = android.content.Intent(appCtx, com.sihiver.mqltv.LoginActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            appCtx.startActivity(intent)
        }
    }

    /**
     * Attempts to silently refresh an expired JWT access token on HTTP 401 via:
     * 1) `POST /api/auth/refresh` using stored `refreshToken`
     * 2) Fallback `POST /api/auth/login` using stored credentials
     * Returns true if a fresh valid access token was obtained.
     * Never logs out on network/proxy/captive-portal errors; only logs out when backend
     * explicitly returns SESSION_REVOKED, ACCOUNT_BANNED, or INVALID_CREDENTIALS.
     */
    suspend fun tryRefreshSessionToken(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isLoggedIn(context)) return@withContext false
        val tokenBefore = getAppKey(context)
        tokenRefreshMutex.withLock {
            if (!isLoggedIn(context)) return@withLock false
            val currentToken = getAppKey(context)
            if (currentToken.isNotBlank() && currentToken != tokenBefore) {
                // Another coroutine already refreshed the token while we were waiting on the mutex
                return@withLock true
            }

            val base = getServerBaseUrl(context).trim().removeSuffix("/")
            if (base.isBlank()) return@withLock false

            // 1. Try /api/auth/refresh first
            var refreshError = BackendAuthError.NONE
            var shouldFallbackToLogin = false
            val refreshTok = getRefreshToken(context)
            if (refreshTok.isNotBlank()) {
                try {
                    val conn = (URL("$base/api/auth/refresh").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 8000
                        readTimeout = 8000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("Accept", "application/json")
                    }
                    val payload = JSONObject().put("refreshToken", refreshTok).toString()
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val body = try {
                        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                        stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    if (code in 200..299 && body.isNotBlank()) {
                        val json = JSONObject(body)
                        syncServerClockFromResponse(conn, json)
                        val newToken = json.optString("token", "").trim()
                        val newRefresh = json.optString("refreshToken", json.optString("refresh_token", "")).trim()
                        if (newToken.isNotBlank()) {
                            val hasSubActive = json.has("subscriptionActive") && !json.isNull("subscriptionActive")
                            val expRaw = if (json.has("expiresAt") && !json.isNull("expiresAt")) json.optString("expiresAt", "").trim() else null
                            val expMs = if (!expRaw.isNullOrBlank()) parseExpiresAtMillis(expRaw) else 0L
                            context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE).edit {
                                putString(KEY_APP_KEY, newToken)
                                if (newRefresh.isNotBlank()) {
                                    putString(KEY_REFRESH_TOKEN, newRefresh)
                                }
                                if (expRaw != null) {
                                    putString(KEY_EXPIRES_AT_RAW, expRaw)
                                    putLong(KEY_EXPIRES_AT_MILLIS, expMs)
                                }
                                if (hasSubActive) {
                                    val expiredNow = computeIsExpired(json, expMs)
                                    putBoolean(KEY_IS_EXPIRED_SERVER, expiredNow)
                                    putLong(KEY_LAST_STATUS_CHECKED_AT, System.currentTimeMillis())
                                }
                            }
                            return@withLock true
                        }
                    } else {
                        refreshError = classifyBackendAuthError(code, body)
                        if (refreshError == BackendAuthError.SESSION_REVOKED || refreshError == BackendAuthError.ACCOUNT_BANNED) {
                            android.util.Log.w("AuthRepository", "Session revoked/banned by backend ($refreshError). Logging out.")
                            forceLogoutToLogin(context)
                            return@withLock false
                        }
                        if (refreshError == BackendAuthError.REFRESH_INVALID) {
                            shouldFallbackToLogin = true
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("AuthRepository", "Silent /api/auth/refresh failed (transient): ${e.message}")
                }
            } else {
                shouldFallbackToLogin = true
            }

            if (!shouldFallbackToLogin) return@withLock false

            // 2. Fallback: silent re-login using stored username + password
            val username = getUsername(context).trim()
            val password = getPassword(context).trim()
            if (username.isBlank() || password.isBlank()) {
                if (refreshError == BackendAuthError.REFRESH_INVALID) {
                    android.util.Log.e("AuthRepository", "Refresh token invalid and no stored password. Logging out.")
                    forceLogoutToLogin(context)
                }
                return@withLock false
            }

            try {
                val conn = (URL("$base/api/auth/login").openConnection() as HttpURLConnection).apply {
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
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val body = try {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                } catch (_: Exception) {
                    ""
                }
                if (code in 200..299 && body.isNotBlank()) {
                    val json = JSONObject(body)
                    syncServerClockFromResponse(conn, json)
                    val newToken = json.optString("token", "").trim()
                    val newRefresh = json.optString("refreshToken", json.optString("refresh_token", "")).trim()
                    val user = json.optJSONObject("user")
                    val expiresAtRaw = if (user != null && !user.isNull("expiresAt")) user.optString("expiresAt", "").trim() else ""
                    val expiresAtMillis = parseExpiresAtMillis(expiresAtRaw)
                    val isExpired = computeIsExpired(user, expiresAtMillis)
                    if (newToken.isNotBlank()) {
                        context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE).edit {
                            putString(KEY_APP_KEY, newToken)
                            if (newRefresh.isNotBlank()) putString(KEY_REFRESH_TOKEN, newRefresh)
                            putString(KEY_EXPIRES_AT_RAW, expiresAtRaw)
                            putLong(KEY_EXPIRES_AT_MILLIS, expiresAtMillis)
                            putBoolean(KEY_IS_EXPIRED_SERVER, isExpired)
                            putLong(KEY_LAST_STATUS_CHECKED_AT, System.currentTimeMillis())
                        }
                        return@withLock !isExpired
                    }
                } else {
                    val loginError = classifyBackendAuthError(code, body)
                    if (loginError == BackendAuthError.INVALID_CREDENTIALS || loginError == BackendAuthError.ACCOUNT_BANNED) {
                        android.util.Log.e("AuthRepository", "Credentials rejected by backend ($loginError). Logging out.")
                        forceLogoutToLogin(context)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("AuthRepository", "Silent re-login fallback failed (transient): ${e.message}")
            }
            false
        }
    }

    /** `GET /public/users/{appKey}/playlist.m3u` — mql_manager public API. */
    fun buildPublicPlaylistM3uUrl(serverBaseUrl: String, appKey: String): String {
        val base = normalizeServerBaseUrl(serverBaseUrl).trim().removeSuffix("/")
        val key = appKey.trim()
        return "$base/public/users/$key/playlist.m3u"
    }

    /** `GET /public/m3u/{playlistId}.m3u` — mql_manager public API. */
    fun buildPublicM3uByPlaylistId(serverBaseUrl: String, playlistId: Long): String {
        val base = normalizeServerBaseUrl(serverBaseUrl).trim().removeSuffix("/")
        return "$base/public/m3u/$playlistId.m3u"
    }

    /** Baca `playlistId` dari body JSON login (akar atau di dalam `user`). */
    fun parsePlaylistIdFromLoginJson(json: JSONObject, user: JSONObject?): Long {
        var id = json.optLong("playlistId", -1L)
        if (id <= 0L) id = json.optLong("playlist_id", -1L)
        if (id <= 0L && user != null) {
            id = user.optLong("playlistId", -1L)
            if (id <= 0L) id = user.optLong("playlist_id", -1L)
        }
        return id
    }

    fun getExpiresAtRaw(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        return prefs.getString(KEY_EXPIRES_AT_RAW, "")?.trim().orEmpty()
    }

    fun isExpiredNow(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        val serverExpired = prefs.getBoolean(KEY_IS_EXPIRED_SERVER, false)
        if (serverExpired) {
            android.util.Log.d("AuthRepository", "Expired: server flag true")
            return true
        }

        var expiresAtMillis = prefs.getLong(KEY_EXPIRES_AT_MILLIS, 0L)
        if (expiresAtMillis <= 0L) {
            val raw = prefs.getString(KEY_EXPIRES_AT_RAW, "")?.trim().orEmpty()
            if (raw.isNotBlank()) {
                expiresAtMillis = parseExpiresAtMillis(raw)
                if (expiresAtMillis > 0L) {
                    android.util.Log.d(
                        "AuthRepository",
                        "Recomputed expiresAtMillis from raw: raw='$raw', millis=$expiresAtMillis"
                    )
                    prefs.edit { putLong(KEY_EXPIRES_AT_MILLIS, expiresAtMillis) }
                }
            }
        }

        val nowMs = com.sihiver.mqltv.TimeSync.currentTimeMillis()
        val expired = expiresAtMillis > 0L && nowMs >= expiresAtMillis
        if (expired) {
            android.util.Log.d(
                "AuthRepository",
                "Expired by time: syncedNow=$nowMs >= expiresAtMillis=$expiresAtMillis"
            )
        }
        return expired
    }

    fun markExpiredServer(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        prefs.edit {
            putBoolean(KEY_IS_EXPIRED_SERVER, true)
            putLong(KEY_LAST_STATUS_CHECKED_AT, System.currentTimeMillis())
        }
    }

    fun markNotExpiredServer(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        prefs.edit {
            putBoolean(KEY_IS_EXPIRED_SERVER, false)
            putLong(KEY_LAST_STATUS_CHECKED_AT, System.currentTimeMillis())
        }
    }

    /**
     * Mengecek status langganan terbaru dari `/api/auth/me` (dengan auto-refresh token bila 401).
     * Mengembalikan `true` bila akun masih expired, `false` bila aktif.
     * Jika jaringan gagal sementara, mengembalikan status lokal [isExpiredNow] agar layar Expired
     * tidak tertutup salah saat WiFi putus.
     */
    suspend fun refreshAccountStatusNow(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isLoggedIn(context)) return@withContext false
        val wasExpired = isExpiredNow(context)

        var currentKey = getAppKey(context)
        if (currentKey.isNotBlank()) {
            var byStatus = probeExpiredFromPublicStatus(context, currentKey)
            if (byStatus == null && isLoggedIn(context)) {
                // Mungkin access token 401: coba refresh lalu ulangi /api/auth/me sekali
                val refreshed = tryRefreshSessionToken(context)
                val nextKey = getAppKey(context)
                if (refreshed && nextKey.isNotBlank()) {
                    byStatus = probeExpiredFromPublicStatus(context, nextKey)
                }
            }
            if (byStatus != null) {
                if (wasExpired && !byStatus) {
                    ChannelRepository.warmUpOrRevalidateAsync(context.applicationContext, force = true)
                }
                return@withContext byStatus
            }
        }

        isExpiredNow(context)
    }

    suspend fun probeExpiredFromPlaylistUrl(context: Context): Boolean {
        val playlistUrl = getResolvedPlaylistUrl(context)
        if (playlistUrl.isBlank()) return false

        // Endpoint REST `/api/channels` selalu mengembalikan 200 OK (katalog channel tetap tampil meski expired),
        // sehingga tidak boleh dipakai untuk mereset flag expired; gunakan `/api/auth/me` sebagai gantinya.
        if (playlistUrl.contains("/api/channels")) {
            return refreshAccountStatusNow(context)
        }

        return withContext(Dispatchers.IO) {
            try {
                val appKey = getAppKey(context).trim()
                val connection = (URL(playlistUrl).openConnection() as HttpURLConnection).apply {
                    // Some servers don't support HEAD well; GET with small timeouts is safer.
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 5000
                    readTimeout = 5000
                    if (appKey.isNotEmpty()) {
                        setRequestProperty("Authorization", "Bearer $appKey")
                    }
                }

                val status = try {
                    connection.responseCode
                } catch (_: Exception) {
                    -1
                }

                if (status in 200..299) {
                    // If user is renewed server-side, playlist may become accessible again.
                    // Clear the cached server-expired flag so app can recover without re-login.
                    markNotExpiredServer(context)
                    android.util.Log.d("AuthRepository", "Probe playlist OK (HTTP $status). Cleared expired flag.")
                    return@withContext false
                }

                if (status == 401) {
                    if (tryRefreshSessionToken(context)) {
                        return@withContext false
                    }
                }
                if (status == 403) {
                    android.util.Log.w(
                        "AuthRepository",
                        "Probe playlist got HTTP 403. Marking session expired. url='$playlistUrl'"
                    )
                    markExpiredServer(context)
                    return@withContext true
                }

                if (status == 404) {
                    android.util.Log.d("AuthRepository", "Probe playlist HTTP 404 — NOT marking expired. url='$playlistUrl'")
                    return@withContext false
                }

                android.util.Log.d("AuthRepository", "Probe playlist HTTP $status")
                false
            } catch (e: Exception) {
                android.util.Log.w("AuthRepository", "Probe playlist failed: ${e.message}")
                false
            }
        }
    }

    /**
     * Probe akun (throttled).
     *
     * Dokumentasi mql_manager hanya mencantumkan publik:
     * `POST /public/login`, `GET /public/m3u/{id}.m3u`, `GET /public/users/{appKey}/playlist.m3u`.
     * Endpoint `GET /public/users/{appKey}/status` bersifat opsional: jika **404**, tidak dianggap expired
     * dan akan lanjut ke **POST /public/login**.
     */
    suspend fun probeExpiredFromLoginIfNeeded(context: Context, minIntervalMs: Long = 5 * 60 * 1000L): Boolean = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_LOGIN_PROBE_AT, 0L)
        val now = System.currentTimeMillis()
        if (now - last < minIntervalMs) return@withContext false

        prefs.edit { putLong(KEY_LAST_LOGIN_PROBE_AT, now) }

        // Prefer status endpoint if possible (no password needed)
        val appKey = getAppKey(context)
        if (appKey.isNotBlank()) {
            var byStatus = probeExpiredFromPublicStatus(context, appKey)
            if (byStatus == null && isLoggedIn(context)) {
                if (tryRefreshSessionToken(context)) {
                    val refreshedKey = getAppKey(context)
                    if (refreshedKey.isNotBlank()) {
                        byStatus = probeExpiredFromPublicStatus(context, refreshedKey)
                    }
                }
            }
            if (byStatus != null) return@withContext byStatus
        }

        probeExpiredFromPublicLogin(context)
    }

    private suspend fun probeExpiredFromPublicStatus(context: Context, appKey: String): Boolean? {
        val serverBaseUrl = getServerBaseUrl(context).trim().ifBlank { return null }.removeSuffix("/")

        return withContext(Dispatchers.IO) {
            fun runProbe(baseUrl: String, redirectCount: Int = 0): Boolean? {
                if (redirectCount > 3) return null
                val url = URL("$baseUrl/api/auth/me")
                val connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    instanceFollowRedirects = false
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Authorization", "Bearer ${appKey.trim()}")
                }

                val status = try {
                    connection.responseCode
                } catch (_: Exception) {
                    -1
                }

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
                            context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
                                .edit { putString(KEY_SERVER_BASE_URL, newBaseUrl) }
                            return runProbe(newBaseUrl, redirectCount + 1)
                        }
                    }
                }

                val body = try {
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                } catch (_: Exception) {
                    ""
                }

                if (status !in 200..299) {
                    if (status == 401) {
                        val authErr = classifyBackendAuthError(status, body)
                        if (authErr == BackendAuthError.SESSION_REVOKED || authErr == BackendAuthError.ACCOUNT_BANNED) {
                            forceLogoutToLogin(context)
                            return false
                        }
                        // JWT expired: let caller refresh token and retry /api/auth/me
                        return null
                    }
                    if (status == 403) {
                        val trimmed = body.trim()
                        if (trimmed.startsWith("{") && trimmed.lowercase(Locale.US).contains("subscription tidak aktif")) {
                            android.util.Log.w("AuthRepository", "Status probe HTTP 403 (subscription inactive).")
                            markExpiredServer(context)
                            return true
                        }
                        return null
                    }
                    android.util.Log.d("AuthRepository", "Status probe HTTP $status — lewati.")
                    return null
                }

                val json = try {
                    if (body.isNotBlank()) JSONObject(body) else JSONObject()
                } catch (_: Exception) {
                    JSONObject()
                }
                syncServerClockFromResponse(connection, json)

                val expiresAtRaw = if (!json.isNull("expiresAt")) json.optString("expiresAt", "").trim() else ""
                val expiresAtMillis = parseExpiresAtMillis(expiresAtRaw)
                val isExpired = computeIsExpired(json, expiresAtMillis)

                val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
                val oldExpires = prefs.getString(KEY_EXPIRES_AT_RAW, "")?.trim().orEmpty()
                val oldExpiredFlag = prefs.getBoolean(KEY_IS_EXPIRED_SERVER, false)
                prefs.edit {
                    putString(KEY_EXPIRES_AT_RAW, expiresAtRaw)
                    putLong(KEY_EXPIRES_AT_MILLIS, expiresAtMillis)
                    putBoolean(KEY_IS_EXPIRED_SERVER, isExpired)
                    putLong(KEY_LAST_STATUS_CHECKED_AT, System.currentTimeMillis())
                }

                if ((oldExpiredFlag != isExpired || oldExpires != expiresAtRaw) && !isExpired) {
                    ChannelRepository.warmUpOrRevalidateAsync(context.applicationContext, force = true)
                }

                if (isExpired) {
                    android.util.Log.w("AuthRepository", "Status probe indicates expired for appKey=$appKey")
                } else {
                    android.util.Log.d("AuthRepository", "Status probe OK for appKey=$appKey")
                }

                return isExpired
            }

            try {
                runProbe(serverBaseUrl)
            } catch (e: Exception) {
                // One-time fallback for environments where HTTPS is blocked but HTTP works.
                if (serverBaseUrl.startsWith("https://")) {
                    val httpBaseUrl = "http://" + serverBaseUrl.removePrefix("https://")
                    try {
                        val result = runProbe(httpBaseUrl)
                        if (isLikelyLocalDevUrl(serverBaseUrl)) {
                            context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
                                .edit { putString(KEY_SERVER_BASE_URL, httpBaseUrl) }
                        }
                        result
                    } catch (_: Exception) {
                        android.util.Log.w("AuthRepository", "Status probe failed: ${e.message}")
                        null
                    }
                } else {
                    android.util.Log.w("AuthRepository", "Status probe failed: ${e.message}")
                    null
                }
            }
        }
    }

    private suspend fun probeExpiredFromPublicLogin(context: Context): Boolean = withContext(Dispatchers.IO) {
        val serverBaseUrl = getServerBaseUrl(context).trim().ifBlank { return@withContext false }.removeSuffix("/")
        val username = getUsername(context).trim().ifBlank { return@withContext false }
        val password = getPassword(context).trim().ifBlank { return@withContext false }

        fun runLogin(baseUrl: String, redirectCount: Int = 0): Boolean {
            if (redirectCount > 3) return false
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

            val status = try { connection.responseCode } catch (_: Exception) { -1 }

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
                        context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
                            .edit { putString(KEY_SERVER_BASE_URL, newBaseUrl) }
                        return runLogin(newBaseUrl, redirectCount + 1)
                    }
                }
            }
            val body = try {
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            } catch (_: Exception) {
                ""
            }

            val json = try {
                if (body.isNotBlank()) JSONObject(body) else JSONObject()
            } catch (_: Exception) {
                JSONObject()
            }

            if (status !in 200..299) {
                return false
            }

            syncServerClockFromResponse(connection, json)
            val user = json.optJSONObject("user")
            val expiresAtRaw = if (user != null && !user.isNull("expiresAt")) user.optString("expiresAt", "").trim() else ""
            val expiresAtMillis = parseExpiresAtMillis(expiresAtRaw)
            val isExpired = computeIsExpired(user, expiresAtMillis)

            val token = json.optString("token", "").trim()
            if (token.isNotBlank()) {
                context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
                    .edit { putString(KEY_APP_KEY, token) }
            }

            val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
            prefs.edit {
                putString(KEY_EXPIRES_AT_RAW, expiresAtRaw)
                putLong(KEY_EXPIRES_AT_MILLIS, expiresAtMillis)
                putBoolean(KEY_IS_EXPIRED_SERVER, isExpired)
                putLong(KEY_LAST_STATUS_CHECKED_AT, System.currentTimeMillis())
            }

            if (isExpired) {
                android.util.Log.w("AuthRepository", "Public login probe indicates expired. status=$status user=$username")
            } else {
                android.util.Log.d("AuthRepository", "Public login probe OK. status=$status user=$username")
            }

            return isExpired
        }

        try {
            runLogin(serverBaseUrl)
        } catch (e: Exception) {
            if (serverBaseUrl.startsWith("https://")) {
                val httpBaseUrl = "http://" + serverBaseUrl.removePrefix("https://")
                try {
                    val result = runLogin(httpBaseUrl)
                    if (isLikelyLocalDevUrl(serverBaseUrl)) {
                        context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
                            .edit { putString(KEY_SERVER_BASE_URL, httpBaseUrl) }
                    }
                    result
                } catch (_: Exception) {
                    android.util.Log.w("AuthRepository", "Public login probe failed: ${e.message}")
                    false
                }
            } else {
                android.util.Log.w("AuthRepository", "Public login probe failed: ${e.message}")
                false
            }
        }
    }

    fun parseExpiresAtMillis(raw: String): Long {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return 0L

        val normalized = normalizeToMillisIso(trimmed)

        // Prefer the most standard form first.
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", // Z or +07:00
            "yyyy-MM-dd'T'HH:mm:ss.SSSX",   // Z or +0700 or +07
        )

        for (pattern in patterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = sdf.parse(normalized)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }

        return 0L
    }

    private fun normalizeToMillisIso(input: String): String {
        val raw = input.trim()
        if (raw.isBlank()) return ""

        // Split datetime and timezone safely (avoid '-' in date part)
        val tIndex = raw.indexOf('T')
        val endsWithZ = raw.endsWith('Z')

        val zoneStartIndex = when {
            endsWithZ -> raw.length - 1
            else -> {
                val plus = raw.lastIndexOf('+')
                val minus = raw.lastIndexOf('-')
                val candidate = max(plus, minus)
                if (candidate > tIndex) candidate else -1
            }
        }

        val dateTimePart: String
        val zonePartRaw: String

        if (zoneStartIndex >= 0) {
            if (endsWithZ) {
                dateTimePart = raw.substring(0, zoneStartIndex)
                zonePartRaw = "Z"
            } else {
                dateTimePart = raw.substring(0, zoneStartIndex)
                zonePartRaw = raw.substring(zoneStartIndex)
            }
        } else {
            dateTimePart = raw
            zonePartRaw = "+00:00"
        }

        val zonePart = when {
            zonePartRaw == "Z" -> "Z"
            // +07:00 already OK
            zonePartRaw.length == 6 && (zonePartRaw[0] == '+' || zonePartRaw[0] == '-') && zonePartRaw[3] == ':' -> zonePartRaw
            // +0700 -> +07:00
            zonePartRaw.length == 5 && (zonePartRaw[0] == '+' || zonePartRaw[0] == '-') ->
                zonePartRaw.substring(0, 3) + ":" + zonePartRaw.substring(3)
            // +07 -> +07:00
            zonePartRaw.length == 3 && (zonePartRaw[0] == '+' || zonePartRaw[0] == '-') ->
                zonePartRaw + ":00"
            else -> zonePartRaw
        }

        // Normalize fractional seconds to exactly 3 digits
        val dotIndex = dateTimePart.indexOf('.')
        val dateTimeWithMillis = if (dotIndex == -1) {
            // no fractional seconds
            "$dateTimePart.000"
        } else {
            val base = dateTimePart.substring(0, dotIndex)
            val fraction = dateTimePart.substring(dotIndex + 1)
            val millis = (fraction + "000").take(3)
            "$base.$millis"
        }

        return dateTimeWithMillis + zonePart
    }

    /**
     * Memanggil ulang **POST /public/login** (kredensial tersimpan) agar [KEY_PLAYLIST_URL] dan
     * **publicPlaylistUrl** selaras dengan server sebelum unduh .m3u.
     * Tanpa ini, klien hanya GET ke URL lama — jika API mengubah path/token playlist, daftar channel tidak pernah terbarui.
     */
    suspend fun syncPlaylistUrlFromLoginApi(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isLoggedIn(context)) return@withContext false
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        val lastSynced = prefs.getLong(KEY_LAST_PLAYLIST_SYNCED_AT, 0L)
        if (System.currentTimeMillis() - lastSynced < 10 * 60 * 1000L) {
            android.util.Log.d("AuthRepository", "syncPlaylistUrlFromLoginApi skipped (recently synced)")
            return@withContext true
        }

        val username = getUsername(context).trim()
        val password = getPassword(context).trim()
        if (username.isBlank() || password.isBlank()) {
            android.util.Log.w(
                "AuthRepository",
                "syncPlaylistUrlFromLoginApi: butuh username + password tersimpan (login ulang jika perlu).",
            )
            return@withContext false
        }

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
                        context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
                            .edit { putString(KEY_SERVER_BASE_URL, newBaseUrl) }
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

        var usedBase = getServerBaseUrl(context).trim().removeSuffix("/")
        if (usedBase.isBlank()) return@withContext false

        val (status, json) = try {
            doLogin(usedBase)
        } catch (e: Exception) {
            if (usedBase.startsWith("https://")) {
                val httpBase = "http://" + usedBase.removePrefix("https://")
                if (isLikelyLocalDevUrl(usedBase)) {
                    context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
                        .edit { putString(KEY_SERVER_BASE_URL, httpBase) }
                }
                usedBase = httpBase
                try {
                    doLogin(usedBase)
                } catch (e2: Exception) {
                    android.util.Log.e("AuthRepository", "syncPlaylistUrlFromLoginApi login failed", e2)
                    return@withContext false
                }
            } else {
                android.util.Log.e("AuthRepository", "syncPlaylistUrlFromLoginApi login failed", e)
                return@withContext false
            }
        }

        if (status !in 200..299) {
            android.util.Log.w("AuthRepository", "syncPlaylistUrlFromLoginApi HTTP $status")
            return@withContext false
        }

        val user = json.optJSONObject("user")
            ?: run {
                android.util.Log.w("AuthRepository", "syncPlaylistUrlFromLoginApi: user kosong")
                return@withContext false
            }

        val appKey = json.optString("token", "").trim()
        val refreshToken = json.optString("refreshToken", json.optString("refresh_token", "")).trim()
        if (appKey.isBlank()) {
            android.util.Log.w("AuthRepository", "syncPlaylistUrlFromLoginApi: token kosong")
            return@withContext false
        }

        val expiresAtRaw = if (!user.isNull("expiresAt")) user.optString("expiresAt", "").trim() else ""
        val expiresAtMillis = parseExpiresAtMillis(expiresAtRaw)
        val isExpired = computeIsExpired(user, expiresAtMillis)

        val fullPlaylistUrl = "$usedBase/api/channels?limit=10000"

        saveSession(
            context = context,
            serverBaseUrl = usedBase,
            username = username,
            playlistUrl = fullPlaylistUrl,
            appKey = appKey,
            expiresAtRaw = expiresAtRaw,
            expiresAtMillis = expiresAtMillis,
            isExpiredServer = isExpired,
            playlistId = -1L,
            refreshToken = refreshToken,
        )

        ChannelRepository.addPlaylistUrl(context, fullPlaylistUrl)

        android.util.Log.d(
            "AuthRepository",
            "Playlist URL disegarkan dari API /api/auth/login: $fullPlaylistUrl",
        )
        true
    }

    suspend fun saveSession(
        context: Context,
        serverBaseUrl: String,
        username: String,
        playlistUrl: String,
        appKey: String = "",
        expiresAtRaw: String = "",
        expiresAtMillis: Long = 0L,
        isExpiredServer: Boolean = false,
        /** >0: unduh dari `GET /public/m3u/{id}.m3u` (mql_manager). ≤0: pakai REST /api/channels. */
        playlistId: Long = -1L,
        refreshToken: String = "",
    ) = withContext(Dispatchers.IO) {
        val normalizedServerBaseUrl = normalizeServerBaseUrl(serverBaseUrl)
        val normalizedRaw = expiresAtRaw.trim()
        val normalizedMillis = if (expiresAtMillis > 0L) {
            expiresAtMillis
        } else if (normalizedRaw.isNotBlank()) {
            parseExpiresAtMillis(normalizedRaw)
        } else {
            0L
        }

        val keyTrim = appKey.trim()
        val refreshTrim = refreshToken.trim()
        val pid = playlistId.coerceAtLeast(-1L)
        val playlistToStore = when {
            playlistUrl.trim().contains("/api/channels") -> playlistUrl.trim()
            pid > 0L -> buildPublicM3uByPlaylistId(normalizedServerBaseUrl, pid)
            playlistUrl.trim().isNotBlank() -> playlistUrl.trim()
            keyTrim.isNotBlank() -> "$normalizedServerBaseUrl/api/channels?limit=10000"
            else -> ""
        }

        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        prefs.edit {
            putBoolean(KEY_LOGGED_IN, true)
            putString(KEY_SERVER_BASE_URL, normalizedServerBaseUrl)
            putString(KEY_USERNAME, username.trim())
            putString(KEY_PLAYLIST_URL, playlistToStore)
            putString(KEY_APP_KEY, keyTrim)
            if (refreshTrim.isNotBlank()) {
                putString(KEY_REFRESH_TOKEN, refreshTrim)
            }
            putLong(KEY_PLAYLIST_ID, if (pid > 0L) pid else -1L)
            putString(KEY_EXPIRES_AT_RAW, normalizedRaw)
            putLong(KEY_EXPIRES_AT_MILLIS, normalizedMillis)
            putBoolean(KEY_IS_EXPIRED_SERVER, isExpiredServer)
            putLong(KEY_LAST_STATUS_CHECKED_AT, System.currentTimeMillis())
            putLong(KEY_LAST_PLAYLIST_SYNCED_AT, System.currentTimeMillis())
        }
    }

    /**
     * Logs out locally AND notifies backend `POST /api/auth/logout` + offline presence asynchronously
     * so refresh token on server is permanently revoked.
     */
    fun logoutAndNotifyBackend(context: Context) {
        val appCtx = context.applicationContext
        val baseUrl = getServerBaseUrl(appCtx).trim().removeSuffix("/")
        val accessToken = getAppKey(appCtx).trim()
        val refreshToken = getRefreshToken(appCtx).trim()

        logout(appCtx)

        if (baseUrl.isBlank() || (accessToken.isBlank() && refreshToken.isBlank())) return

        Thread {
            if (accessToken.isNotBlank()) {
                try {
                    val presencePayload = JSONObject()
                        .put("appKey", accessToken)
                        .put("status", "offline")
                        .toString()
                    val pConn = (URL("$baseUrl/public/presence").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 5000
                        readTimeout = 5000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("Authorization", "Bearer $accessToken")
                    }
                    pConn.outputStream.use { it.write(presencePayload.toByteArray(Charsets.UTF_8)) }
                    pConn.responseCode
                    pConn.disconnect()
                } catch (_: Exception) {
                }
            }

            try {
                val logoutPayload = JSONObject().apply {
                    if (refreshToken.isNotBlank()) put("refreshToken", refreshToken)
                }.toString()
                val lConn = (URL("$baseUrl/api/auth/logout").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    if (accessToken.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer $accessToken")
                    }
                }
                lConn.outputStream.use { it.write(logoutPayload.toByteArray(Charsets.UTF_8)) }
                lConn.responseCode
                lConn.disconnect()
            } catch (_: Exception) {
            }
        }.start()
    }

    /**
     * Logs out by clearing session/expiry state, while keeping remembered credentials
     * (username/server base URL and encrypted password) so user doesn't need to retype.
     */
    fun logout(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        prefs.edit {
            putBoolean(KEY_LOGGED_IN, false)
            remove(KEY_PLAYLIST_URL)
            remove(KEY_PLAYLIST_ID)
            remove(KEY_APP_KEY)
            remove(KEY_REFRESH_TOKEN)
            remove(KEY_EXPIRES_AT_RAW)
            remove(KEY_EXPIRES_AT_MILLIS)
            remove(KEY_IS_EXPIRED_SERVER)
            remove(KEY_LAST_STATUS_CHECKED_AT)
            remove(KEY_LAST_LOGIN_PROBE_AT)
            remove(KEY_LAST_PLAYLIST_SYNCED_AT)
        }
    }

    suspend fun clearSession(context: Context) = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS_AUTH, Context.MODE_PRIVATE)
        prefs.edit { clear() }

        try {
            securePrefs(context).edit { clear() }
        } catch (_: Exception) {
        }
    }
}
