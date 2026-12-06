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
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Presence ke backend (`POST .../public/presence`).
 *
 * Flow:
 * 1. User clicks channel → sendOnlinePresence()
 * 2. After playback starts → startHeartbeat() (langsung ping, lalu tiap 60 detik)
 * 3. Player closes → sendOfflinePresence()
 *
 * Coroutine: satu [scope] anak [SupervisorJob] + IO; panggil [dispose] saat Activity/Composable
 * selesai agar job dibatalkan.
 */
class PresenceManager(context: Context) {
    private val context: Context = context.applicationContext

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 60_000L // 60 seconds
        private const val TAG = "PresenceManager"
        private val offlineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private val supervisorJob = SupervisorJob()
    private val scope = CoroutineScope(supervisorJob + Dispatchers.IO)

    private var heartbeatJob: Job? = null
    private var currentChannelTitle: String? = null
    private var currentChannelUrl: String? = null

    /** Flag idempotent — STATE_READY ExoPlayer bisa dipanggil berkali-kali
     *  (buffering selesai, dll); tanpa guard ini timer terus direset dan
     *  ping tidak pernah terkirim tepat waktu. */
    @Volatile
    private var isHeartbeatRunning = false

    @Volatile
    private var finalized = false

    /**
     * Sends "online" presence when user clicks on a channel to play.
     * Should be called when playback is about to start or channel is selected.
     */
    fun sendOnlinePresence(channelTitle: String, channelUrl: String) {
        if (!supervisorJob.isActive) return
        currentChannelTitle = channelTitle
        currentChannelUrl = channelUrl

        Log.d(TAG, "Sending online presence for channel: $channelTitle")

        sendPresence(
            status = "online",
            channelTitle = channelTitle,
            channelUrl = channelUrl
        )
    }

    /**
     * Starts periodic heartbeat.
     *
     * FIX 1 — Ping langsung di awal (sebelum delay) agar user tampil di dashboard
     *          segera setelah mulai nonton, bukan 60 detik kemudian.
     *
     * FIX 2 — Idempotent: jika heartbeat sudah berjalan, tidak restart timer.
     *          STATE_READY ExoPlayer bisa dipanggil berkali-kali saat buffering selesai;
     *          tanpa guard ini timer direset terus → interval jadi acak.
     */
    fun startHeartbeat() {
        if (!supervisorJob.isActive) return
        // Jika sudah berjalan, jangan restart — biarkan timer tetap konsisten
        if (isHeartbeatRunning && heartbeatJob?.isActive == true) {
            Log.d(TAG, "Heartbeat already running, skipping restart")
            return
        }
        stopHeartbeat()
        isHeartbeatRunning = true

        Log.d(TAG, "Starting heartbeat (immediate first ping)")
        heartbeatJob = scope.launch {
            while (isActive) {
                // Ping langsung — user tampil di dashboard segera tanpa nunggu 60 detik
                sendPresence(
                    status = "heartbeat",
                    channelTitle = currentChannelTitle,
                    channelUrl = currentChannelUrl
                )
                // Baru delay untuk ping berikutnya
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    /**
     * Stops the heartbeat timer.
     */
    fun stopHeartbeat() {
        if (heartbeatJob?.isActive == true) {
            Log.d(TAG, "Stopping heartbeat")
            heartbeatJob?.cancel()
        }
        heartbeatJob = null
        isHeartbeatRunning = false
    }

    /**
     * Update channel info saat user ganti channel tanpa stop heartbeat.
     * Heartbeat tetap berjalan; channel baru dikirim segera.
     */
    fun updateChannel(channelTitle: String, channelUrl: String) {
        currentChannelTitle = channelTitle
        currentChannelUrl = channelUrl
        sendPresence(status = "online", channelTitle = channelTitle, channelUrl = channelUrl)
    }

    /**
     * Sends "offline" presence when player is closed.
     * Should be called in closePlayerAndFinish() or onDestroy().
     */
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

        stopHeartbeat()
        supervisorJob.cancelChildren()

        Log.d(TAG, "Sending offline presence (async)")

        currentChannelTitle = null
        currentChannelUrl = null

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

    /**
     * Batalkan semua coroutine presence. Panggil dari [onDispose]/[onDestroy].
     * Jika [sendOfflinePresence] belum pernah dipanggil, kirim offline dulu (best-effort).
     */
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
        if (!supervisorJob.isActive) return
        scope.launch {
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
