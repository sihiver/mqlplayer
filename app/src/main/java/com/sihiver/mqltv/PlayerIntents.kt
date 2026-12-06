package com.sihiver.mqltv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.playback.DrmPlaybackHelper
import com.sihiver.mqltv.playback.PlaybackSettings
import com.sihiver.mqltv.repository.ChannelRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object PlayerIntents {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeLaunchJob: Job? = null

    @JvmStatic
    fun launchPlayer(context: Context?, channel: Channel?, onLaunched: Runnable? = null) {
        if (context == null || channel == null) return

        ChannelRepository.addToRecentlyWatched(context, channel.id)

        // Radio always opens in Radio player
        if (channel.category.contains("radio", ignoreCase = true)) {
            startInternalActivity(context, PlayerActivityRadio::class.java, channel, onLaunched)
            return
        }

        val useMx = PlaybackSettings.isUseMxPlayer(context)
        val cachedOrDirect = if (channel.url.isNotBlank()) {
            channel
        } else {
            ChannelRepository.getCachedStreamInfo(channel.id)
        }

        // If MX Player is enabled and we need dynamic stream URL resolution first, resolve before launching MX
        if (useMx && cachedOrDirect == null && channel.id >= 1_000_000) {
            activeLaunchJob?.cancel()
            activeLaunchJob = scope.launch {
                val resolved = try {
                    ChannelRepository.fetchChannelStreamInfo(context.applicationContext, channel.id)
                } catch (_: Exception) {
                    null
                }
                if (resolved == null || resolved.url.isBlank()) {
                    Toast.makeText(context, "Gagal memuat stream channel", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                dispatchResolvedChannel(context, resolved, onLaunched)
            }
            return
        }

        dispatchResolvedChannel(context, cachedOrDirect ?: channel, onLaunched)
    }

    fun dispatchResolvedChannel(
        context: Context,
        channel: Channel,
        onLaunched: Runnable? = null,
    ) {
        val resolved = if (channel.url.isNotBlank()) {
            DrmPlaybackHelper.resolveChannelForPlayback(channel)
        } else {
            channel
        }
        val needsExoDrm = DrmPlaybackHelper.requiresExoDrm(resolved)

        if (PlaybackSettings.isUseMxPlayer(context)) {
            if (needsExoDrm) {
                mainHandler.post {
                    Toast.makeText(
                        context,
                        "Channel terenkripsi DRM, otomatis diputar di player internal",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            } else if (resolved.url.isNotBlank()) {
                val mxIntent = createMxPlayIntent(context, resolved)
                if (mxIntent != null) {
                    com.sihiver.mqltv.service.PresenceManager.startExternalPresence(
                        context,
                        resolved.name,
                        resolved.url,
                    )
                    context.startActivity(mxIntent)
                    onLaunched?.run()
                    return
                }
            }
        }

        val playerType = PlaybackSettings.getPlayerType(context)
        val isDash = resolved.url.isNotBlank() && DrmPlaybackHelper.isDashMpdUrl(resolved.url)
        val targetClass = when {
            needsExoDrm -> PlayerActivityExo::class.java
            playerType.equals("VLC", ignoreCase = true) -> PlayerActivityVLC::class.java
            playerType.equals("Native", ignoreCase = true) -> {
                if (isDash) PlayerActivityExo::class.java else PlayerActivityNative::class.java
            }
            else -> PlayerActivityExo::class.java
        }

        startInternalActivity(context, targetClass, resolved, onLaunched)
    }

    private fun startInternalActivity(
        context: Context,
        targetClass: Class<*>,
        channel: Channel,
        onLaunched: Runnable?,
    ) {
        val intent = Intent(context, targetClass).apply {
            putExtra("CHANNEL_ID", channel.id)
            putExtra("EXTRA_CHANNEL_ID", channel.id)
            putExtra("EXTRA_TITLE", channel.name)
            putExtra("EXTRA_URL", channel.url)
            putExtra("EXTRA_LOGO", channel.logo)
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
        if (context is Activity) {
            @Suppress("DEPRECATION")
            context.overridePendingTransition(0, 0)
        }
        onLaunched?.run()
    }

    @SuppressLint("QueryPermissionsNeeded")
    private fun createMxPlayIntent(context: Context, channel: Channel): Intent? {
        val url = channel.url.trim()
        if (url.isBlank()) return null

        val lower = url.lowercase()
        val mime = when {
            lower.contains(".m3u8") -> "application/x-mpegURL"
            lower.contains(".mpd") -> "application/dash+xml"
            else -> "video/*"
        }

        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(url), mime)
            putExtra(Intent.EXTRA_TITLE, channel.name)
            putExtra("title", channel.name)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        val headersMap = DrmPlaybackHelper.parseStreamHeaders(channel.drmLicenseUrl)
        if (headersMap.isNotEmpty()) {
            val hList = ArrayList<String>(headersMap.size * 2)
            headersMap.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) {
                    hList.add(k)
                    hList.add(v)
                    if (k.equals("User-Agent", ignoreCase = true)) {
                        base.putExtra("user_agent", v)
                        base.putExtra("User-Agent", v)
                    } else if (k.equals("Referer", ignoreCase = true)) {
                        base.putExtra("referer", v)
                        base.putExtra("Referer", v)
                    }
                }
            }
            base.putExtra("headers", hList.toTypedArray())
        }

        val pm = context.packageManager
        val preferredPackages = arrayOf(
            "com.mxtech.videoplayer.ad",
            "com.mxtech.videoplayer.pro",
            "com.mxtech.videoplayer.tv",
            "com.mxtech.videoplayer",
            "org.videolan.vlc",
            "com.brouken.player",
        )
        for (pkg in preferredPackages) {
            val candidate = Intent(base).setPackage(pkg)
            if (candidate.resolveActivity(pm) != null) return candidate
        }

        val resolves = pm.queryIntentActivities(base, 0)
        for (ri in resolves) {
            val ai = ri.activityInfo ?: continue
            if (ai.packageName != context.packageName) {
                return Intent(base).setClassName(ai.packageName, ai.name)
            }
        }
        return null
    }
}
