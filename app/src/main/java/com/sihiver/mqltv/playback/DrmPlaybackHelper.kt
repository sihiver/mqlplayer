package com.sihiver.mqltv.playback

import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import com.sihiver.mqltv.model.Channel
import org.json.JSONObject
import java.util.Locale

/**
 * DRM + header HTTP untuk stream v216 / Widevine.
 *
 * [Channel.drmLicenseUrl] dapat berisi:
 * - `clearkey:` + payload (base64 JSON keys, atau JSON keys mentah)
 * - `clearkey-hex:` + `kidHex:keyHex`
 * - URL Widevine (+ opsional `|key=value` header license)
 * - Segmen `|hdr:` + JSON/base64 header untuk manifest & segment (dari `header_iptv` v216)
 */
@OptIn(UnstableApi::class)
object DrmPlaybackHelper {

    private const val PREFIX_CLEARKEY = "clearkey:"
    private const val PREFIX_CLEARKEY_HEX = "clearkey-hex:"
    private const val HDR_SEGMENT = "hdr:"

    /** Window live DASH lama (channel tersimpan sebelum v216 tanpa query di JSON). */
    private const val LIVE_WINDOW_SEC = 7800L

    data class ParsedPlaybackDrm(
        val drmSessionManager: DrmSessionManager?,
        val streamHeaders: Map<String, String>,
    )

    fun parseStreamHeaders(drmLicenseUrl: String): Map<String, String> {
        return splitDrmAndHeaders(drmLicenseUrl.trim()).second
    }

    fun createHttpDataSourceFactory(
        drmLicenseUrl: String,
        userAgent: String = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36",
    ): DefaultHttpDataSource.Factory {
        val factory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setConnectTimeoutMs(30_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(true)
        val headers = parseStreamHeaders(drmLicenseUrl)
        if (headers.isNotEmpty()) {
            factory.setDefaultRequestProperties(headers)
        }
        return factory
    }

    /** DASH manifest (.mpd), termasuk URL dengan query `?start=&end=` seperti iNews. */
    fun isDashMpdUrl(streamUrl: String): Boolean {
        val path = streamUrl.trim().substringBefore('#').substringBefore('?')
        return path.endsWith(".mpd", ignoreCase = true)
    }

    /** URL manifest tanpa window `?start=` / `?end=` untuk unduh MPD. */
    fun manifestUrlForPlayback(streamUrl: String): String {
        val trimmed = streamUrl.trim()
        return if (isDashMpdUrl(trimmed)) {
            trimmed.substringBefore('#').substringBefore('?')
        } else {
            trimmed
        }
    }

    /**
     * Normalisasi URL stream sebelum putar/impor.
     * DRM + header mengikuti [resolveV216JsonDrmLicenseUrl] (sama field v216: `url_license`, `header_iptv`).
     */
    fun resolveChannelForPlayback(channel: Channel): Channel {
        val url = channel.url.trim()
        if (!isDashMpdUrl(url)) return channel
        val normalized = when {
            url.contains("start=", ignoreCase = true) -> resolveLiveWindowUrl(url)
            else -> manifestUrlForPlayback(url)
        }
        return if (normalized != url) channel.copy(url = normalized) else channel
    }

    fun applyV216ImportOverrides(channel: Channel): Channel = resolveChannelForPlayback(channel)

    private fun resolveLiveWindowUrl(url: String): String {
        if (!url.contains("start=", ignoreCase = true)) return url
        val base = url.substringBefore("?")
        val now = System.currentTimeMillis() / 1000
        val start = now - 300
        val end = now + LIVE_WINDOW_SEC
        return "${base}?start=$start&end=$end"
    }

    fun createMediaItem(channel: Channel): MediaItem {
        val streamUrl = channel.url.trim()
        val drmRaw = stripNonDrmSegments(channel.drmLicenseUrl.trim())

        if (!isDashMpdUrl(streamUrl)) {
            return MediaItem.fromUri(streamUrl)
        }

        val builder = MediaItem.Builder()
            .setUri(streamUrl)
            .setMimeType(MimeTypes.APPLICATION_MPD)

        if (drmRaw.isBlank()) {
            return builder.build()
        }

        when {
            drmRaw.startsWith(PREFIX_CLEARKEY_HEX, ignoreCase = true) ||
                drmRaw.startsWith(PREFIX_CLEARKEY, ignoreCase = true) ||
                looksLikeClearKeyPayload(drmRaw) -> {
                builder.setDrmConfiguration(
                    MediaItem.DrmConfiguration.Builder(C.CLEARKEY_UUID).build(),
                )
            }
            isStaleVerspectiveWidevine(drmRaw) -> {
                android.util.Log.e(
                    "DrmPlaybackHelper",
                    "Skip Widevine Verspective on MediaItem for ${channel.name}",
                )
            }
            drmRaw.startsWith("http://", ignoreCase = true) ||
                drmRaw.startsWith("https://", ignoreCase = true) -> {
                val licenseUri = drmRaw.split("|").first().trim()
                builder.setDrmConfiguration(
                    MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
                        .setLicenseUri(licenseUri)
                        .build(),
                )
            }
        }

        return builder.build()
    }

    fun createPlaybackDrm(drmLicenseUrl: String): ParsedPlaybackDrm {
        return createPlaybackDrmInternal(sanitizeForPlayback(drmLicenseUrl))
    }

    private fun createPlaybackDrmInternal(raw: String): ParsedPlaybackDrm {
        if (raw.isBlank()) {
            return ParsedPlaybackDrm(null, emptyMap())
        }
        val (drmPart, streamHeaders) = splitDrmAndHeaders(raw)

        if (drmPart.isBlank()) {
            return ParsedPlaybackDrm(null, streamHeaders)
        }

        val manager = when {
            drmPart.startsWith(PREFIX_CLEARKEY_HEX, ignoreCase = true) -> {
                createClearKeyFromHex(drmPart.removePrefix(PREFIX_CLEARKEY_HEX).trim())
            }
            drmPart.startsWith(PREFIX_CLEARKEY, ignoreCase = true) -> {
                val payload = drmPart.removePrefix(PREFIX_CLEARKEY).trim()
                when {
                    looksLikeClearKeyHexPair(payload) -> createClearKeyFromHex(payload)
                    else -> createClearKeyFromPayload(payload)
                }
            }
            isStaleVerspectiveWidevine(drmPart) -> {
                android.util.Log.e(
                    "DrmPlaybackHelper",
                    "DRM Widevine Verspective diabaikan (channel harus ClearKey). Impor ulang JSON v216.",
                )
                null
            }
            drmPart.startsWith("http://", ignoreCase = true) ||
                drmPart.startsWith("https://", ignoreCase = true) -> {
                createWidevine(drmPart)
            }
            looksLikeClearKeyPayload(drmPart) -> createClearKeyFromPayload(drmPart)
            else -> null
        }

        return ParsedPlaybackDrm(manager, streamHeaders)
    }

    fun createDrmSessionManager(drmLicenseUrl: String): DrmSessionManager? {
        return createPlaybackDrm(drmLicenseUrl).drmSessionManager
    }

    /** Channel lama tersimpan dengan URL Widevine Verspective padahal stream pakai ClearKey. */
    fun isStaleVerspectiveWidevine(drmPart: String): Boolean {
        val p = drmPart.trim()
        return p.contains("verspective.net", ignoreCase = true) &&
            !p.startsWith(PREFIX_CLEARKEY, ignoreCase = true)
    }

    fun needsVerspectiveDrmRepair(drmLicenseUrl: String): Boolean {
        val (drmPart, _) = splitDrmAndHeaders(drmLicenseUrl.trim())
        return isStaleVerspectiveWidevine(drmPart)
    }

    /** Jangan panggil license server Verspective untuk data DRM yang salah. */
    fun sanitizeForPlayback(drmLicenseUrl: String): String {
        val (drmPart, streamHeaders) = splitDrmAndHeaders(drmLicenseUrl.trim())
        if (!isStaleVerspectiveWidevine(drmPart)) return drmLicenseUrl.trim()
        return encodeDrmLicenseUrl("", streamHeaders)
    }

    /** Gabungkan bagian DRM + header stream untuk disimpan di [Channel.drmLicenseUrl]. */
    fun encodeDrmLicenseUrl(
        drmPart: String,
        streamHeaders: Map<String, String>,
    ): String {
        val drm = drmPart.trim()
        if (streamHeaders.isEmpty()) return drm
        val hdrJson = JSONObject()
        streamHeaders.forEach { (k, v) -> hdrJson.put(k, v) }
        val hdrSegment = HDR_SEGMENT + Base64.encodeToString(
            hdrJson.toString().toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP,
        )
        return if (drm.isBlank()) hdrSegment else "$drm|$hdrSegment"
    }

    /** Untuk impor JSON v216. */
    fun resolveV216JsonDrmLicenseUrl(item: JSONObject): String {
        val streamHeaders = parseV216StreamHeaders(item.optString("header_iptv", "").trim())
        val jenis = item.optString("jenis", "").trim().lowercase(Locale.US)

        val drmPart = when {
            jenis.contains("clearkey") -> resolveV216ClearKeyDrmPart(item)
            jenis.contains("widevine") -> resolveV216WidevineDrmPart(item)
            else -> resolveV216ClearKeyDrmPart(item).ifBlank { resolveV216WidevineDrmPart(item) }
        }

        return encodeDrmLicenseUrl(drmPart, streamHeaders)
    }

    /**
     * Channel `dash-clearkey` (MNCTV, SCTV, TransTV, …) sering punya URL Widevine di
     * `header_license` hanya sebagai metadata; kunci sebenarnya ada di `url_license`.
     * Jangan pakai Widevine untuk channel tersebut — itu penyebab ANTV jalan, RCTI/MNC gagal.
     */
    private fun resolveV216ClearKeyDrmPart(item: JSONObject): String {
        val urlLicense = item.optString("url_license", "").trim()
        if (looksLikeClearKeyHexPair(urlLicense)) {
            return "$PREFIX_CLEARKEY_HEX$urlLicense"
        }
        if (looksLikeClearKeyPayload(urlLicense)) {
            return "$PREFIX_CLEARKEY$urlLicense"
        }

        val headerLicenseRaw = item.optString("header_license", "").trim()
        if (headerLicenseRaw.isNotBlank() && !headerLicenseRaw.equals("none", ignoreCase = true)) {
            try {
                val oldKey = JSONObject(headerLicenseRaw).optString("old_key", "").trim()
                if (oldKey.contains(":") && !oldKey.equals("none", ignoreCase = true)) {
                    return "$PREFIX_CLEARKEY_HEX$oldKey"
                }
            } catch (_: Exception) {
                // ignore
            }
        }
        return ""
    }

    private fun resolveV216WidevineDrmPart(item: JSONObject): String {
        val headerLicenseRaw = item.optString("header_license", "").trim()
        if (headerLicenseRaw.isNotBlank() && !headerLicenseRaw.equals("none", ignoreCase = true)) {
            try {
                val widevine = JSONObject(headerLicenseRaw).optString("widevine", "").trim()
                if (widevine.startsWith("http://", ignoreCase = true) ||
                    widevine.startsWith("https://", ignoreCase = true)
                ) {
                    return widevine
                }
            } catch (_: Exception) {
                // ignore
            }
        }
        val urlLicense = item.optString("url_license", "").trim()
        if (urlLicense.startsWith("http://", ignoreCase = true) ||
            urlLicense.startsWith("https://", ignoreCase = true)
        ) {
            return urlLicense
        }
        return ""
    }

    fun looksLikeClearKeyPayload(value: String): Boolean {
        val v = value.trim()
        if (v.isBlank() || v.equals("none", ignoreCase = true)) return false
        if (v.startsWith("http://", ignoreCase = true) || v.startsWith("https://", ignoreCase = true)) {
            return false
        }
        if (v.startsWith("{")) return true
        if (looksLikeClearKeyHexPair(v)) {
            return true
        }
        return v.startsWith("eyJ") // base64 JSON
    }

    private fun looksLikeClearKeyHexPair(value: String): Boolean {
        val v = value.trim()
        if (!v.contains(":")) return false
        val parts = v.split(":", limit = 2)
        if (parts.size != 2) return false
        val kid = parts[0].trim()
        val key = parts[1].trim()
        if (kid.length != 32 || key.length != 32) return false
        return kid.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } &&
            key.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
    }

    private fun parseV216StreamHeaders(headerIptvRaw: String): Map<String, String> {
        if (headerIptvRaw.isBlank() || headerIptvRaw.equals("none", ignoreCase = true)) {
            return emptyMap()
        }
        return try {
            val json = JSONObject(headerIptvRaw)
            buildMap {
                json.keys().forEach { key ->
                    val value = json.optString(key, "").trim()
                    if (key.isNotBlank() && value.isNotBlank() && !value.equals("none", ignoreCase = true)) {
                        put(key, value)
                    }
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /** Pisahkan bagian DRM (boleh berisi `|` untuk header Widevine) dari segmen `hdr:`. */
    private fun splitDrmAndHeaders(raw: String): Pair<String, Map<String, String>> {
        val drmParts = mutableListOf<String>()
        var streamHeaders = emptyMap<String, String>()
        for (part in raw.split("|")) {
            val p = part.trim()
            if (p.isBlank()) continue
            if (p.startsWith(HDR_SEGMENT, ignoreCase = true)) {
                streamHeaders = decodeHeaderMap(p.removePrefix(HDR_SEGMENT).trim())
            } else {
                drmParts.add(p)
            }
        }
        return drmParts.joinToString("|") to streamHeaders
    }

    private fun stripNonDrmSegments(raw: String): String {
        return splitDrmAndHeaders(raw).first
    }

    private fun decodeHeaderMap(payload: String): Map<String, String> {
        if (payload.isBlank()) return emptyMap()
        val jsonText = if (payload.startsWith("{")) {
            payload
        } else {
            try {
                String(Base64.decode(payload, Base64.DEFAULT), Charsets.UTF_8)
            } catch (_: Exception) {
                return emptyMap()
            }
        }
        return try {
            val json = JSONObject(jsonText)
            buildMap {
                json.keys().forEach { key ->
                    val value = json.optString(key, "").trim()
                    if (key.isNotBlank() && value.isNotBlank()) put(key, value)
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun createClearKeyFromHex(hexPair: String): DrmSessionManager? {
        val parts = hexPair.split(":", limit = 2)
        if (parts.size != 2) return null
        val kidHex = parts[0].trim()
        val keyHex = parts[1].trim()
        val json = hexPairToClearKeyJson(kidHex, keyHex) ?: return null
        return buildClearKeySession(json)
    }

    private fun createClearKeyFromPayload(payload: String): DrmSessionManager? {
        if (looksLikeClearKeyHexPair(payload)) {
            return createClearKeyFromHex(payload)
        }
        val licenseBytes = when {
            payload.startsWith("{") -> payload.toByteArray(Charsets.UTF_8)
            else -> {
                try {
                    Base64.decode(padBase64(payload), Base64.DEFAULT)
                } catch (_: Exception) {
                    return null
                }
            }
        }
        return buildClearKeySessionFromBytes(licenseBytes)
    }

    private fun hexPairToClearKeyJson(kidHex: String, keyHex: String): String? {
        return try {
            val kidB64 = Base64.encodeToString(
                hexToBytes(kidHex),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
            )
            val kB64 = Base64.encodeToString(
                hexToBytes(keyHex),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
            )
            """{"keys":[{"kty":"oct","k":"$kB64","kid":"$kidB64"}]}"""
        } catch (_: Exception) {
            null
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim().lowercase(Locale.US)
        require(clean.length % 2 == 0)
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun buildClearKeySession(keySetJson: String): DrmSessionManager? {
        return buildClearKeySessionFromBytes(normalizeClearKeyJson(keySetJson).toByteArray(Charsets.UTF_8))
    }

    /** Sama seperti APK test: byte license langsung ke [LocalMediaDrmCallback]. */
    private fun buildClearKeySessionFromBytes(licenseBytes: ByteArray): DrmSessionManager? {
        return try {
            DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID) { uuid ->
                    FrameworkMediaDrm.newInstance(uuid)
                }
                .build(LocalMediaDrmCallback(licenseBytes))
        } catch (e: Exception) {
            android.util.Log.e("DrmPlaybackHelper", "ClearKey init failed", e)
            null
        }
    }

    /** Pastikan JSON keys memiliki field `type` dan kid/k ter-normalisasi. */
    private fun normalizeClearKeyJson(keySetJson: String): String {
        return try {
            val root = JSONObject(keySetJson.trim())
            if (!root.has("type")) {
                root.put("type", "temporary")
            }
            val keys = root.optJSONArray("keys") ?: return keySetJson
            for (i in 0 until keys.length()) {
                val entry = keys.optJSONObject(i) ?: continue
                if (!entry.has("kty")) entry.put("kty", "oct")
            }
            root.toString()
        } catch (_: Exception) {
            keySetJson
        }
    }

    private fun padBase64(value: String): String {
        val mod = value.length % 4
        return if (mod == 0) value else value + "=".repeat(4 - mod)
    }

    private fun createWidevine(licenseUrl: String): DrmSessionManager? {
        return try {
            val parts = licenseUrl.split("|")
            val actualLicenseUrl = parts[0].trim()
            if (actualLicenseUrl.isBlank()) {
                android.util.Log.w(
                    "DrmPlaybackHelper",
                    "Skip Widevine init because license URL is blank",
                )
                return null
            }
            val customHeaders = mutableMapOf<String, String>()
            if (parts.size > 1) {
                parts.drop(1).forEach { header ->
                    if (header.trim().startsWith(HDR_SEGMENT, ignoreCase = true)) return@forEach
                    val keyValue = header.split("=", limit = 2)
                    if (keyValue.size == 2) {
                        customHeaders[keyValue[0].trim()] = keyValue[1].trim()
                    }
                }
            }
            val httpFactory = DefaultHttpDataSource.Factory()
                .setUserAgent("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36")
                .setConnectTimeoutMs(30_000)
                .setReadTimeoutMs(30_000)
            val drmCallback = HttpMediaDrmCallback(actualLicenseUrl, httpFactory)
            customHeaders.forEach { (k, v) -> drmCallback.setKeyRequestProperty(k, v) }
            DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(drmCallback)
        } catch (e: Exception) {
            android.util.Log.e("DrmPlaybackHelper", "Widevine init failed", e)
            null
        }
    }
}
