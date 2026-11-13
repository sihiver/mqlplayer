package com.sihiver.mqltv

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object TimeSync {
    private const val TAG = "TimeSync"

    @Volatile
    private var sTimeOffsetMs: Long = 0

    @Volatile
    private var sSynced: Boolean = false

    private val NTP_SERVERS = arrayOf(
        "time.google.com",
        "id.pool.ntp.org",
        "pool.ntp.org",
        "time.cloudflare.com"
    )

    private val HTTP_TIME_SERVERS = arrayOf(
        "https://www.google.com/generate_204",
        "https://www.bing.com",
        "https://www.cloudflare.com"
    )

    @JvmStatic
    fun getDate(): Date = Date(currentTimeMillis())

    @JvmStatic
    fun currentTimeMillis(): Long {
        if (!sSynced) {
            return System.currentTimeMillis()
        }
        return SystemClock.elapsedRealtime() + sTimeOffsetMs
    }

    @JvmStatic
    fun isSynced(): Boolean = sSynced

    @Synchronized
    @JvmStatic
    fun updateServerTime(serverEpochMs: Long) {
        if (serverEpochMs <= 0) return
        val elapsed = SystemClock.elapsedRealtime()
        val newOffset = serverEpochMs - elapsed

        val sysDiff = Math.abs(serverEpochMs - System.currentTimeMillis())
        if (sysDiff > 60_000) {
            Log.w(TAG, "Device clock is out of sync by ${sysDiff / 1000}s! Applying TimeSync offset.")
        }
        sTimeOffsetMs = newOffset
        sSynced = true
    }

    @JvmStatic
    fun syncAsync(context: Context?) {
        Thread({
            if (context != null) {
                try {
                    Settings.Global.putString(context.contentResolver, "ntp_server", "time.google.com")
                    Settings.Global.putInt(context.contentResolver, "auto_time", 1)
                } catch (_: Exception) {}
            }

            for (server in NTP_SERVERS) {
                try {
                    val ntpTime = requestNtpTime(server, 3000)
                    if (ntpTime > 0) {
                        updateServerTime(ntpTime)
                        Log.i(TAG, "Time successfully synced via NTP ($server): ${Date(ntpTime)}")
                        return@Thread
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "NTP $server failed: ${e.message}")
                }
            }

            val rfc1123 = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }

            for (serverUrl in HTTP_TIME_SERVERS) {
                var conn: HttpURLConnection? = null
                try {
                    val url = URL(serverUrl)
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "HEAD"
                        connectTimeout = 3000
                        readTimeout = 3000
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }
                    val dateHeader = conn.getHeaderField("Date")
                    if (!dateHeader.isNullOrBlank()) {
                        val d = rfc1123.parse(dateHeader.trim())
                        if (d != null && d.time > 0) {
                            updateServerTime(d.time)
                            Log.i(TAG, "Time successfully synced via HTTP Date ($serverUrl): $d")
                            return@Thread
                        }
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "HTTP time $serverUrl failed: ${e.message}")
                } finally {
                    conn?.disconnect()
                }
            }
        }, "TimeSyncThread").start()
    }

    private fun requestNtpTime(host: String, timeoutMs: Int): Long {
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket()
            socket.soTimeout = timeoutMs
            val address = InetAddress.getByName(host)

            val buffer = ByteArray(48)
            buffer[0] = 0x1B

            val requestTime = System.currentTimeMillis()
            writeTimeStamp(buffer, 40, requestTime)

            val request = DatagramPacket(buffer, buffer.size, address, 123)
            socket.send(request)

            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)

            val responseTime = System.currentTimeMillis()

            val originateTime = readTimeStamp(buffer, 24)
            val receiveTime = readTimeStamp(buffer, 32)
            val transmitTime = readTimeStamp(buffer, 40)

            val clockOffset = ((receiveTime - originateTime) + (transmitTime - responseTime)) / 2
            return responseTime + clockOffset
        } finally {
            socket?.close()
        }
    }

    private fun readTimeStamp(buffer: ByteArray, offset: Int): Long {
        var seconds: Long = 0
        for (i in 0..3) {
            seconds = (seconds shl 8) or (buffer[offset + i].toLong() and 0xFF)
        }
        var fraction: Long = 0
        for (i in 4..7) {
            fraction = (fraction shl 8) or (buffer[offset + i].toLong() and 0xFF)
        }
        return ((seconds - 2208988800L) * 1000) + ((fraction * 1000) / 0x100000000L)
    }

    private fun writeTimeStamp(buffer: ByteArray, offset: Int, time: Long) {
        var off = offset
        val seconds = time / 1000L + 2208988800L
        buffer[off++] = (seconds shr 24).toByte()
        buffer[off++] = (seconds shr 16).toByte()
        buffer[off++] = (seconds shr 8).toByte()
        buffer[off++] = seconds.toByte()

        val fraction = ((time % 1000L) * 0x100000000L) / 1000L
        buffer[off++] = (fraction shr 24).toByte()
        buffer[off++] = (fraction shr 16).toByte()
        buffer[off++] = (fraction shr 8).toByte()
        buffer[off] = fraction.toByte()
    }
}

