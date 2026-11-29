package com.sihiver.mqltv.playback

import android.content.Context
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

object PlaybackSettings {

    private const val PREFS_VIDEO = "video_settings"
    private const val PREFS_MQLTV = "mqltv_settings"

    const val VLC_HW_AUTO = 0
    const val VLC_HW_ON = 1
    const val VLC_HW_OFF = 2
    const val VLC_HW_PLUS = 3

    const val VLC_IMPL_AUTO = 0
    const val VLC_IMPL_MEDIACODEC = 1
    const val VLC_IMPL_MEDIACODEC_NDK = 2

    const val VLC_VOUT_AUTO = 0
    const val VLC_VOUT_ANDROID_DISPLAY = 1
    const val VLC_VOUT_ANDROID_SURFACE = 2
    const val VLC_VOUT_GLES2 = 3

    // Linux input-event-codes.h raw scancodes for STB L/R / Audio / Language buttons
    private const val SCANCODE_KEY_LANGUAGE = 368
    private const val SCANCODE_KEY_AUDIO = 392

    // Vendor STB keycodes (Huawei HiSilicon EC6108V8/V9 & ZTE B760H/B860H IPTV L/R keys)
    private const val KEYCODE_HUAWEI_SOUND_CHANNEL = 1108
    private const val KEYCODE_HUAWEI_AUDIO_TRACK = 1109
    private const val KEYCODE_ZTE_LR = 1187

    private fun videoPrefs(context: Context) =
        context.getSharedPreferences(PREFS_VIDEO, Context.MODE_PRIVATE)

    private fun mqltvPrefs(context: Context) =
        context.getSharedPreferences(PREFS_MQLTV, Context.MODE_PRIVATE)

    fun isUseMxPlayer(context: Context): Boolean =
        mqltvPrefs(context).getBoolean("use_mx_player", false)

    fun getPlayerType(context: Context): String =
        videoPrefs(context).getString("player_type", "ExoPlayer") ?: "ExoPlayer"

    fun getExoAcceleration(context: Context): String =
        videoPrefs(context).getString("acceleration", "HW (Hardware)") ?: "HW (Hardware)"

    fun getAspectRatio(context: Context): String =
        videoPrefs(context).getString("aspect_ratio", "Fit") ?: "Fit"

    fun isExoLimit480p(context: Context): Boolean =
        videoPrefs(context).getBoolean("pref_exo_limit_480p", false)

    /** 0 = Auto, 1080, 720, 480, 360, -1 = Lowest */
    fun getVisionVideoQuality(context: Context): Int =
        videoPrefs(context).getInt("pref_vision_video_quality", 0)

    fun getAudioChannelMode(context: Context): Int =
        videoPrefs(context).getInt("pref_audio_channel_mode", ChannelMixerAudioProcessor.MODE_STEREO)

    fun setAudioChannelMode(context: Context, mode: Int) {
        videoPrefs(context).edit().putInt("pref_audio_channel_mode", mode).apply()
    }

    fun nextAudioChannelMode(currentMode: Int): Pair<Int, String> {
        return when (currentMode) {
            ChannelMixerAudioProcessor.MODE_STEREO ->
                ChannelMixerAudioProcessor.MODE_LEFT_ONLY to "Audio: Kiri (Bahasa Indonesia)"
            ChannelMixerAudioProcessor.MODE_LEFT_ONLY ->
                ChannelMixerAudioProcessor.MODE_RIGHT_ONLY to "Audio: Kanan (Bahasa Inggris / Original)"
            else ->
                ChannelMixerAudioProcessor.MODE_STEREO to "Audio: Stereo (Semua Bunyi)"
        }
    }

    /**
     * Detects the physical "L/R" (Left/Right Audio / Audio Track) button across Android TV,
     * ZTE B760H/B860H, Huawei EC6108V8/V9, and Fiberhome STB remotes.
     */
    fun isAudioLrKey(event: KeyEvent): Boolean {
        val scanCode = event.scanCode
        if (scanCode == SCANCODE_KEY_AUDIO || scanCode == SCANCODE_KEY_LANGUAGE) {
            return true
        }
        return when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK,
            KeyEvent.KEYCODE_TV_AUDIO_DESCRIPTION,
            KeyEvent.KEYCODE_LANGUAGE_SWITCH,
            KeyEvent.KEYCODE_SWITCH_CHARSET,
            KeyEvent.KEYCODE_MUSIC,
            KeyEvent.KEYCODE_F9,
            KeyEvent.KEYCODE_F10,
            KeyEvent.KEYCODE_PROG_RED,
            KEYCODE_HUAWEI_SOUND_CHANNEL,
            KEYCODE_HUAWEI_AUDIO_TRACK,
            KEYCODE_ZTE_LR -> true
            else -> false
        }
    }

    @OptIn(UnstableApi::class)
    fun applyTrackQuality(
        trackSelector: DefaultTrackSelector,
        context: Context,
        isTunnelingEnabled: Boolean,
        clearTrackOverrides: Boolean = false,
    ) {
        val quality = getVisionVideoQuality(context)
        val limit480p = isExoLimit480p(context)
        val effectiveQuality = if (quality == 0 && limit480p) 480 else quality

        val builder = trackSelector.buildUponParameters()
            .setTunnelingEnabled(isTunnelingEnabled)
            .setForceLowestBitrate(false)
            .setMaxVideoBitrate(Int.MAX_VALUE)
            .clearVideoSizeConstraints()

        if (clearTrackOverrides) {
            builder.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        }

        when (effectiveQuality) {
            1080 -> builder.setMaxVideoSize(1920, 1080)
            720 -> builder.setMaxVideoSize(1280, 720)
            480 -> builder.setMaxVideoSize(854, 480)
            360 -> builder.setMaxVideoSize(640, 360)
            -1 -> builder.setForceLowestBitrate(true)
        }
        trackSelector.setParameters(builder.build())
    }

    // --- VLC Preferences ---
    fun getVlcHwDecoderMode(context: Context): Int =
        videoPrefs(context).getInt("pref_vlc_hw_decoder", VLC_HW_ON)

    fun getVlcHwImpl(context: Context): Int =
        videoPrefs(context).getInt("pref_vlc_hw_impl", VLC_IMPL_AUTO)

    fun isVlcHwForceOnly(context: Context): Boolean =
        videoPrefs(context).getBoolean("pref_vlc_hw_force_only", false)

    fun isVlcUseTexture(context: Context): Boolean =
        videoPrefs(context).getBoolean("pref_vlc_use_texture", false)

    fun isVlcDeinterlace(context: Context): Boolean =
        videoPrefs(context).getBoolean("pref_vlc_deinterlace", false)

    fun getVlcVout(context: Context): Int =
        videoPrefs(context).getInt("pref_vlc_vout", VLC_VOUT_AUTO)

    fun getVlcNetworkCachingMs(context: Context): Int =
        videoPrefs(context).getInt("pref_vlc_network_caching", 1500).coerceIn(500, 15_000)
}

