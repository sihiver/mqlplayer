package com.sihiver.mqltv.playback

import android.net.Uri
import android.os.Handler
import android.view.View
import java.util.Locale

/**
 * Controls the player buffering spinner so internet streams show loading feedback
 * while local/LAN streams preserve instant satellite-style playback without a spinner.
 */
class StreamLoadingHelper(
    private val handler: Handler,
    private val loadingView: View?,
) {
    private var internetStream: Boolean = false

    private val showRunnable = Runnable {
        if (loadingView != null && internetStream) {
            loadingView.visibility = View.VISIBLE
        }
    }

    fun setStreamUrl(url: String?) {
        internetStream = !isLocalUrl(url)
        if (!internetStream) {
            hideNow()
        }
    }

    fun isInternetStream(): Boolean = internetStream

    fun scheduleShow(delayMs: Long = DEFAULT_SHOW_DELAY_MS) {
        if (loadingView == null || !internetStream) {
            hideNow()
            return
        }
        if (loadingView.visibility == View.VISIBLE) {
            return
        }
        handler.removeCallbacks(showRunnable)
        if (delayMs <= 0L) {
            loadingView.visibility = View.VISIBLE
        } else {
            handler.postDelayed(showRunnable, delayMs)
        }
    }

    fun hideNow() {
        handler.removeCallbacks(showRunnable)
        if (loadingView != null && loadingView.visibility != View.GONE) {
            loadingView.visibility = View.GONE
        }
    }

    companion object {
        const val DEFAULT_SHOW_DELAY_MS = 400L

        /** Returns true for file/local/LAN URLs and false for public internet stream URLs. */
        fun isLocalUrl(rawUrl: String?): Boolean {
            if (rawUrl.isNullOrBlank()) return true
            val uri = try {
                Uri.parse(rawUrl.trim())
            } catch (_: Exception) {
                return false
            }

            val scheme = uri.scheme?.lowercase(Locale.US)
            if (scheme == "file" || scheme == "content" || scheme == "android.resource") {
                return true
            }

            val rawHost = uri.host
            if (rawHost.isNullOrBlank()) {
                return true
            }
            var host = rawHost.trim().lowercase(Locale.US)
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length - 1)
            }
            if (host == "localhost" || host == "::1" || host == "127.0.0.1" ||
                host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home") ||
                host.endsWith(".internal") || !host.contains(".")
            ) {
                return true
            }

            return isPrivateIpv4(host)
        }

        private fun isPrivateIpv4(host: String): Boolean {
            val parts = host.split(".")
            if (parts.size != 4) return false
            val octets = IntArray(4)
            for (i in 0 until 4) {
                if (parts[i].isEmpty() || parts[i].length > 3) return false
                val v = parts[i].toIntOrNull() ?: return false
                if (v < 0 || v > 255) return false
                octets[i] = v
            }
            val a = octets[0]
            val b = octets[1]
            return a == 10 ||
                a == 127 ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254) ||
                (a == 172 && b in 16..31)
        }
    }
}

