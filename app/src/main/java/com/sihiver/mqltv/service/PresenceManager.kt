package com.sihiver.mqltv.service

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

/**
 * Presence ke backend (`POST .../public/presence`).
 *
 * Menggunakan pelacakan `sessionId` global agar:
 * 1. Saat user menekan tombol HOME (`onStop` dengan `isFinishing == false`), heartbeat langsung berhenti
 *    DAN sinyal `"offline"` langsung dikirim ke server tanpa menunggu `onDestroy` (nol zombie!).
 * 2. Jika user kembali lagi ke player dari Recent Apps (`onStart`), sesi baru langsung aktif kembali.
 * 3. Saat handoff antar player (mis. VLC -> Exo untuk DRM), player lama tidak menimpa sesi player baru.
 */
class PresenceManager(context: Context) {
    private val context: Context = context.applicationContext

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 30_000L // 30 detik (selaras dengan WATCH_ACTIVE_MINUTES = 2)
        private const val TAG = "PresenceManager"
        private val offlineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val externalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val sessionCounter = AtomicLong(0L)

        @Volatile
        private var currentActiveSessionId: Long = 0L

        @Volatile
        private var externalSessionId: Long = 0L
        private var externalHeartbeatJob: Job? = null

        @JvmStatic
        fun startExternalPresence(context: Context, channelTitle: String, channelUrl: String) {
            val appCtx = context.applicationContext
            val sid = sessionCounter.incrementAndGet()
            currentActiveSessionId = sid
            externalSessionId = sid
            externalHeartbeatJob?.cancel()
            externalHeartbeatJob = externalScope.launch {
                postStaticPresence(appCtx, "online", channelTitle, channelUrl)
                while (isActive && currentActiveSessionId == sid && externalSessionId == sid) {
                    delay(HEARTBEAT_INTERVAL_MS)
                    if (currentActiveSessionId == sid && externalSessionId == sid) {
                        postStaticPresence(appCtx, "heartbeat", channelTitle, channelUrl)
                    }
                }
            }
        }

        @JvmStatic
        fun stopExternalPresenceIfActive(context: Context) {
            val sid = externalSessionId
            if (sid == 0L) return
            externalSessionId = 0L
            externalHeartbeatJob?.cancel()
            externalHeartbeatJob = null
            if (currentActiveSessionId == sid) {
                currentActiveSessionId = 0L
                val appCtx = context.applicationContext
                offlineScope.launch {
                    postStaticPresence(appCtx, "offline", null, null)
                }
            }
        }

        private suspend fun postStaticPresence(
            appCtx: Context,
            status: String,
            channelTitle: String?,
            channelUrl: String?,
        ) {
            try {
                val appKey = com.sihiver.mqltv.repository.AuthRepository.getAppKey(appCtx).trim()
                if (appKey.isBlank()) return
                val serverBaseUrl = com.sihiver.mqltv.repository.AuthRepository.getServerBaseUrl(appCtx)
                    .trim()
                    .removeSuffix("/")
                if (serverBaseUrl.isBlank()) return

                val payload = JSONObject().apply {
                    put("appKey", appKey)
                    put("status", status)
                    if (channelTitle != null) put("channelTitle", channelTitle)
                    if (channelUrl != null) put("channelUrl", channelUrl)
                }
                val conn = (URL("$serverBaseUrl/public/presence").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Authorization", "Bearer $appKey")
                }
                conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                conn.responseCode
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private val supervisorJob = SupervisorJob()
    private val scope = CoroutineScope(supervisorJob + Dispatchers.IO)

    private var heartbeatJob: Job? = null
    private var currentChannelTitle: String? = null
    private var currentChannelUrl: String? = null

    @Volatile
    private var mySessionId: Long = 0L

    @Volatile
    private var isHeartbeatRunning = false

    @Volatile
    private var finalized = false

    private fun claimSession(): Long {
        var sid = mySessionId
        if (sid == 0L) {
            sid = sessionCounter.incrementAndGet()
            mySessionId = sid
        }
        externalSessionId = 0L
        externalHeartbeatJob?.cancel()
        externalHeartbeatJob = null
        currentActiveSessionId = sid
        return sid
    }

    fun sendOnlinePresence(channelTitle: String, channelUrl: String) {
        if (!supervisorJob.isActive || finalized) return
        claimSession()
        currentChannelTitle = channelTitle
        currentChannelUrl = channelUrl

        Log.d(TAG, "Sending online presence for channel: $channelTitle")
        sendPresence(
            status = "online",
            channelTitle = channelTitle,
            channelUrl = channelUrl,
        )
    }

    fun startHeartbeat() {
        if (!supervisorJob.isActive || finalized) return
        val sid = claimSession()
        if (isHeartbeatRunning && heartbeatJob?.isActive == true) {
            Log.d(TAG, "Heartbeat already running, skipping restart")
            return
        }
        stopHeartbeat()
        isHeartbeatRunning = true

        Log.d(TAG, "Starting heartbeat (immediate first ping)")
        heartbeatJob = scope.launch {
            while (isActive && currentActiveSessionId == sid) {
                sendPresence(
                    status = "heartbeat",
                    channelTitle = currentChannelTitle,
                    channelUrl = currentChannelUrl,
                )
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    fun stopHeartbeat() {
        if (heartbeatJob?.isActive == true) {
            Log.d(TAG, "Stopping heartbeat")
            heartbeatJob?.cancel()
        }
        heartbeatJob = null
        isHeartbeatRunning = false
    }

    fun updateChannel(channelTitle: String, channelUrl: String) {
        if (!supervisorJob.isActive || finalized) return
        claimSession()
        currentChannelTitle = channelTitle
        currentChannelUrl = channelUrl
        sendPresence(status = "online", channelTitle = channelTitle, channelUrl = channelUrl)
    }

    /**
     * Dipanggil dari `Activity.onStop()` (baik saat tekan BACK maupun tekan HOME!).
     * Menghentikan heartbeat & mengirim `"offline"` segera jika tidak ada player baru yang mengambil alih,
     * sambil tetap menjaga `supervisorJob` tetap hidup bila `!isFinishing` agar resume dari background tetap jalan.
     */
    fun onPlayerStopped(isFinishing: Boolean) {
        if (isFinishing) {
            sendOfflinePresence()
            return
        }

        val sid = mySessionId
        mySessionId = 0L
        stopHeartbeat()
        supervisorJob.cancelChildren()

        if (sid != 0L && currentActiveSessionId == sid) {
            currentActiveSessionId = 0L
            offlineScope.launch {
                try {
                    postPresenceSuspend(
                        status = "offline",
                        channelTitle = null,
                        channelUrl = null,
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Error sending offline presence on background stop: ${e.message}")
                }
            }
        }
    }

    fun sendOfflinePresence() {
        val shouldRun = synchronized(this) {
            if (finalized) {
                false
            } else {
                finalized = true
                true
            }
        }
        if (!shouldRun) return

        val sid = mySessionId
        mySessionId = 0L
        stopHeartbeat()
        supervisorJob.cancelChildren()

        currentChannelTitle = null
        currentChannelUrl = null

        if (sid != 0L && currentActiveSessionId == sid) {
            currentActiveSessionId = 0L
            Log.d(TAG, "Sending offline presence (async)")
            offlineScope.launch {
                try {
                    postPresenceSuspend(
                        status = "offline",
                        channelTitle = null,
                        channelUrl = null,
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Error sending offline presence: ${e.message}", e)
                }
            }
        }
    }

    fun dispose() {
        if (!finalized) {
            sendOfflinePresence()
        } else {
            stopHeartbeat()
        }
        supervisorJob.cancel()
    }

    private fun sendPresence(
        status: String,
        channelTitle: String?,
        channelUrl: String?,
    ) {
        if (!supervisorJob.isActive || finalized) return
        val sid = mySessionId
        scope.launch {
            if (status != "offline" && (sid == 0L || currentActiveSessionId != sid)) return@launch
            try {
                postPresenceSuspend(status, channelTitle, channelUrl)
            } catch (e: Exception) {
                Log.e(TAG, "Error sending presence: ${e.message}", e)
            }
        }
    }

    private suspend fun postPresenceSuspend(
        status: String,
        channelTitle: String?,
        channelUrl: String?,
    ) {
        val appKey = com.sihiver.mqltv.repository.AuthRepository.getAppKey(context).trim()
        if (appKey.isBlank()) {
            Log.w(TAG, "AppKey is empty, cannot send presence")
            return
        }

        val serverBaseUrl = com.sihiver.mqltv.repository.AuthRepository.getServerBaseUrl(context)
            .trim()
            .removeSuffix("/")
        if (serverBaseUrl.isBlank()) {
            Log.w(TAG, "Server base URL is empty, cannot send presence")
            return
        }

        val presenceUrl = "$serverBaseUrl/public/presence"
        Log.d(TAG, "Sending presence to: $presenceUrl (status=$status)")

        val payload = JSONObject().apply {
            put("appKey", appKey)
            put("status", status)
            if (channelTitle != null) put("channelTitle", channelTitle)
            if (channelUrl != null) put("channelUrl", channelUrl)
        }

        val connection = (URL(presenceUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 10_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $appKey")
        }

        connection.outputStream.use { os ->
            os.write(payload.toString().toByteArray(Charsets.UTF_8))
        }

        val responseCode = connection.responseCode
        val responseStream = if (responseCode in 200..299) {
            connection.inputStream
        } else {
            connection.errorStream
        }

        val response = responseStream?.bufferedReader()?.use { it.readText() }.orEmpty()

        if (responseCode in 200..299) {
            Log.d(TAG, "Presence sent successfully: status=$status, response=$response")
        } else {
            Log.w(TAG, "Failed to send presence: HTTP $responseCode, response=$response")
            if (responseCode == 401 && status != "offline") {
                val trimmed = response.trim()
                val isRevokedOrBanned = trimmed.startsWith("{") && try {
                    val json = JSONObject(trimmed)
                    val code = json.optString("code", "").uppercase()
                    code == "SESSION_REVOKED" || code == "ACCOUNT_BANNED"
                } catch (_: Exception) {
                    false
                }
                if (isRevokedOrBanned) {
                    stopHeartbeat()
                    com.sihiver.mqltv.repository.AuthRepository.forceLogoutToLogin(context)
                } else {
                    com.sihiver.mqltv.repository.AuthRepository.tryRefreshSessionToken(context)
                }
            } else if (responseCode == 403 && status != "offline") {
                val trimmed = response.trim()
                val isSubExpired = trimmed.startsWith("{") && try {
                    val json = JSONObject(trimmed)
                    val code = json.optString("code", "").uppercase()
                    val err = json.optString("error", "").lowercase()
                    code == "SUBSCRIPTION_EXPIRED" || err.contains("subscription tidak aktif")
                } catch (_: Exception) {
                    false
                }
                if (isSubExpired) {
                    stopHeartbeat()
                    com.sihiver.mqltv.repository.AuthRepository.markExpiredServer(context)
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        val intent = android.content.Intent(context, com.sihiver.mqltv.ExpiredActivity::class.java).apply {
                            flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        context.startActivity(intent)
                    }
                }
            }
        }

        connection.disconnect()
    }
}
