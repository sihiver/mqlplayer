package com.sihiver.mqltv

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.ChannelRepository

object PlayerIntents {

    @JvmStatic
    fun launchPlayer(context: Context?, channel: Channel?, onLaunched: Runnable? = null) {
        if (context == null || channel == null) return

        ChannelRepository.addToRecentlyWatched(context, channel.id)

        val prefs = context.getSharedPreferences("video_settings", Context.MODE_PRIVATE)
        val playerType = prefs.getString("player_type", "ExoPlayer") ?: "ExoPlayer"

        val group = channel.category
        val intent = when {
            group.contains("radio", ignoreCase = true) -> {
                Intent(context, PlayerActivityRadio::class.java)
            }
            playerType.equals("VLC", ignoreCase = true) -> {
                Intent(context, PlayerActivityVLC::class.java)
            }
            playerType.equals("Native", ignoreCase = true) -> {
                Intent(context, PlayerActivityNative::class.java)
            }
            else -> {
                Intent(context, PlayerActivityExo::class.java)
            }
        }

        intent.putExtra("CHANNEL_ID", channel.id)
        intent.putExtra("EXTRA_CHANNEL_ID", channel.id)
        intent.putExtra("EXTRA_TITLE", channel.name)
        intent.putExtra("EXTRA_URL", channel.url)
        intent.putExtra("EXTRA_LOGO", channel.logo)
        intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)

        onLaunched?.run()
    }
}
