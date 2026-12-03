package com.sihiver.mqltv.playback

import android.content.Context
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.sihiver.mqltv.model.Channel
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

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
    private const val LIC_HDR_SEGMENT = "lichdr:"

    /** Window live DASH lama (channel tersimpan sebelum v216 tanpa query di JSON). */
    private const val LIVE_WINDOW_SEC = 7800L

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                val resp = chain.proceed(req)
                if (resp.code >= 400) {
                    val bodyPreview = try {
                        resp.peekBody(256).string().replace('\n', ' ')
                    } catch (_: Exception) {
                        ""
                    }
                    android.util.Log.w(
                        "DrmPlaybackHelper",
                        "OkHttp HTTP ${resp.code} for ${req.method} ${req.url}" +
                            " | x-cache=${resp.header("x-cache")}" +
                            " | server=${resp.header("server")}" +
                            " | reqHeaders=${req.headers.toMultimap()}" +
                            " | body=$bodyPreview"
                    )
                }
                resp
            }
            .build()
    }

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
    ): HttpDataSource.Factory {
        val rawHeaders = parseStreamHeaders(drmLicenseUrl)
        val headers = rawHeaders.filterValues {
            it.isNotBlank() && !it.equals("null", ignoreCase = true) && !it.equals("none", ignoreCase = true)
        }
        val customUa = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        val effectiveUa = customUa.takeIf { !it.isNullOrBlank() } ?: userAgent
        val nonUaHeaders = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }

        android.util.Log.d("DrmPlaybackHelper", "createHttpDataSourceFactory: effectiveUa=$effectiveUa, headers=$nonUaHeaders")

        val factory = OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent(effectiveUa)
        if (nonUaHeaders.isNotEmpty()) {
            factory.setDefaultRequestProperties(nonUaHeaders)
        }
        return factory
    }

    /** DASH manifest (.mpd), termasuk URL dengan query `?start=&end=` seperti iNews. */
    fun isDashMpdUrl(streamUrl: String): Boolean {
        val path = streamUrl.trim().substringBefore('#').substringBefore('?')
        return path.endsWith(".mpd", ignoreCase = true)
    }

    /** URL manifest tanpa fragment `#` untuk unduh MPD. Query parameter seperti `?id=...` tetap dipertahankan. */
    fun manifestUrlForPlayback(streamUrl: String): String {
        return streamUrl.trim().substringBefore('#')
    }

    /**
     * Normalisasi URL stream sebelum putar/impor.
     * DRM + header mengikuti [resolveV216JsonDrmLicenseUrl] (sama field v216: `url_license`, `header_iptv`).
     */
    fun resolveChannelForPlayback(channel: Channel): Channel {
        var url = channel.url.trim()
        var drmLicenseUrl = channel.drmLicenseUrl.trim()

        // Jika URL stream mengandung header pipe `url|User-Agent=...` atau `url|hdr:...`
        if (url.contains("|")) {
            val parts = url.split("|")
            val cleanUrl = parts.first().trim()
            val pipePart = parts.drop(1).joinToString("|")
            val (extractedDrm, extractedHeaders) = splitDrmAndHeaders(pipePart)
            url = cleanUrl
            if (extractedHeaders.isNotEmpty() || extractedDrm.isNotBlank()) {
                val currentHeaders = parseStreamHeaders(drmLicenseUrl).toMutableMap()
                currentHeaders.putAll(extractedHeaders)
                val currentDrm = splitDrmAndHeaders(drmLicenseUrl).first.ifBlank { extractedDrm }
                drmLicenseUrl = encodeDrmLicenseUrl(currentDrm, currentHeaders)
            }
        }

        if (!isDashMpdUrl(url)) {
            return if (url != channel.url || drmLicenseUrl != channel.drmLicenseUrl) {
                channel.copy(url = url, drmLicenseUrl = drmLicenseUrl)
            } else {
                channel
            }
        }

        val normalized = when {
            url.contains("start=", ignoreCase = true) -> resolveLiveWindowUrl(url)
            else -> manifestUrlForPlayback(url)
        }
        return channel.copy(url = normalized, drmLicenseUrl = drmLicenseUrl)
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
        val liveConfig = MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(5_000L)
            .setMinOffsetMs(2_000L)
            .setMaxOffsetMs(15_000L)
            .setMinPlaybackSpeed(0.98f)
            .setMaxPlaybackSpeed(1.02f)
            .build()

        if (!isDashMpdUrl(streamUrl)) {
            val builder = MediaItem.Builder()
                .setUri(streamUrl)
                .setLiveConfiguration(liveConfig)
            if (streamUrl.contains(".m3u8", ignoreCase = true)) {
                builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            return builder.build()
        }

        val builder = MediaItem.Builder()
            .setUri(streamUrl)
            .setMimeType(MimeTypes.APPLICATION_MPD)
            .setLiveConfiguration(liveConfig)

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

    fun buildMediaSource(
        context: Context,
        channel: Channel,
    ): MediaSource {
        val resolved = resolveChannelForPlayback(channel)
        val mediaItem = createMediaItem(resolved)
        val effectiveDrm = sanitizeForPlayback(resolved.drmLicenseUrl)
        val httpFactory = createHttpDataSourceFactory(effectiveDrm)
        val drmSessionManager = createDrmSessionManager(effectiveDrm)

        val streamUrl = resolved.url.trim().lowercase(Locale.US)
        return when {
            streamUrl.contains(".mpd") || isDashMpdUrl(streamUrl) -> {
                val factory = DashMediaSource.Factory(httpFactory)
                if (drmSessionManager != null) {
                    factory.setDrmSessionManagerProvider { drmSessionManager }
                }
                factory.createMediaSource(mediaItem)
            }
            streamUrl.contains(".m3u8") -> {
                val factory = HlsMediaSource.Factory(httpFactory)
                    .setAllowChunklessPreparation(true)
                if (drmSessionManager != null) {
                    factory.setDrmSessionManagerProvider { drmSessionManager }
                }
                factory.createMediaSource(mediaItem)
            }
            else -> {
                val factory = ProgressiveMediaSource.Factory(httpFactory)
                if (drmSessionManager != null) {
                    factory.setDrmSessionManagerProvider { drmSessionManager }
                }
                factory.createMediaSource(mediaItem)
            }
        }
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

    /** Untuk impor JSON v216 / VisionPlus. */
    fun resolveV216JsonDrmLicenseUrl(item: JSONObject): String {
        val streamHeaders = parseV216StreamHeaders(item)
        val jenis = item.optString("jenis", "").ifBlank {
            val drmType = item.optString("drm_type", "").ifBlank { item.optString("drmType", "") }
            if (drmType.contains("clearkey", ignoreCase = true)) "dash-clearkey"
            else if (drmType.contains("widevine", ignoreCase = true)) "dash-widevine"
            else drmType
        }.trim().lowercase(Locale.US)

        val drmPart = when {
            jenis.contains("clearkey") -> resolveV216ClearKeyDrmPart(item)
            jenis.contains("widevine") -> resolveV216WidevineDrmPart(item)
            else -> resolveV216ClearKeyDrmPart(item).ifBlank { resolveV216WidevineDrmPart(item) }
        }

        return encodeDrmLicenseUrl(drmPart, streamHeaders)
    }

    /**
     * Channel `dash-clearkey` (MNCTV, SCTV, TransTV, …) sering punya URL Widevine di
     * `header_license` hanya sebagai metadata; kunci sebenarnya ada di `url_license` atau `drm_key`.
     */
    private fun resolveV216ClearKeyDrmPart(item: JSONObject): String {
        val urlLicense = item.optString("url_license", "").ifBlank {
            item.optString("drm_key", "").ifBlank { item.optString("drmKey", "") }
        }.trim()

        if (urlLicense.startsWith(PREFIX_CLEARKEY_HEX, ignoreCase = true) ||
            urlLicense.startsWith(PREFIX_CLEARKEY, ignoreCase = true)
        ) {
            return urlLicense
        }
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

    fun requiresExoDrm(channel: Channel): Boolean {
        val sanitized = sanitizeForPlayback(channel.drmLicenseUrl)
        if (sanitized.isBlank()) return false
        return stripNonDrmSegments(sanitized).trim().isNotBlank()
    }

    private fun extractJsonObjectOrString(item: JSONObject, vararg keys: String): String {
        for (k in keys) {
            if (!item.has(k) || item.isNull(k)) continue
            val raw = item.opt(k)
            if (raw is JSONObject) return raw.toString()
            if (raw is String) {
                val s = raw.trim()
                if (s.isNotBlank() && !s.equals("null", ignoreCase = true) && s != "{}") return s
            }
        }
        return ""
    }

    private fun resolveV216WidevineDrmPart(item: JSONObject): String {
        val headerLicenseRaw = extractJsonObjectOrString(
            item,
            "header_license",
            "headerLicense",
            "licenseHeaders",
            "drmHeaders",
        )
        var widevineUrl = ""
        val licenseHeaders = mutableMapOf<String, String>()
        if (headerLicenseRaw.isNotBlank() && !headerLicenseRaw.equals("none", ignoreCase = true)) {
            val decoded = decodeHeaderMap(headerLicenseRaw)
            decoded.forEach { (k, v) ->
                if (k.equals("widevine", ignoreCase = true)) {
                    if (v.startsWith("http://", ignoreCase = true) || v.startsWith("https://", ignoreCase = true)) {
                        widevineUrl = v
                    }
                } else if (!k.equals("old_key", ignoreCase = true)) {
                    licenseHeaders[k] = v
                }
            }
        }
        if (widevineUrl.isBlank()) {
            val urlLicense = item.optString("url_license", "")
                .ifBlank { item.optString("urlLicense", "") }
                .ifBlank { item.optString("licenseUrl", "") }
                .ifBlank { item.optString("license_url", "") }
                .ifBlank { item.optString("drm_key", "") }
                .ifBlank { item.optString("drmKey", "") }
                .trim()
            if (urlLicense.startsWith("http://", ignoreCase = true) ||
                urlLicense.startsWith("https://", ignoreCase = true)
            ) {
                widevineUrl = urlLicense
            }
        }
        if (widevineUrl.isBlank()) return ""
        if (licenseHeaders.isEmpty()) return widevineUrl
        val licHdrJson = JSONObject()
        licenseHeaders.forEach { (k, v) -> licHdrJson.put(k, v) }
        val encodedLicHdr = LIC_HDR_SEGMENT + Base64.encodeToString(
            licHdrJson.toString().toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP,
        )
        return "$widevineUrl|$encodedLicHdr"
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

    fun parseV216StreamHeaders(item: JSONObject): Map<String, String> {
        val headerIptvRaw = item.optString("header_iptv", "").trim()
        val headers = mutableMapOf<String, String>()
        if (headerIptvRaw.isNotBlank() && !headerIptvRaw.equals("none", ignoreCase = true)) {
            try {
                val json = JSONObject(headerIptvRaw)
                json.keys().forEach { key ->
                    val value = json.optString(key, "").trim()
                    if (key.isNotBlank() && value.isNotBlank() && !value.equals("none", ignoreCase = true)) {
                        headers[key] = value
                    }
                }
            } catch (_: Exception) {
                // ignore
            }
        }

        // Top-level fallbacks (misal: "user_agent": "Mozilla/5.0")
        val ua = item.optString("user_agent", "").ifBlank { item.optString("userAgent", "") }.trim()
        if (ua.isNotBlank() && !headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
            headers["User-Agent"] = ua
        }
        val ref = item.optString("referer", "").ifBlank { item.optString("Referer", "") }.trim()
        if (ref.isNotBlank() && !headers.keys.any { it.equals("Referer", ignoreCase = true) }) {
            headers["Referer"] = ref
        }
        val orig = item.optString("origin", "").ifBlank { item.optString("Origin", "") }.trim()
        if (orig.isNotBlank() && !headers.keys.any { it.equals("Origin", ignoreCase = true) }) {
            headers["Origin"] = orig
        }

        return headers
    }

    /** Pisahkan bagian DRM (termasuk `lichdr:` / header lisensi Widevine) dari segmen `hdr:` atau stream `Key=Value`. */
    private fun splitDrmAndHeaders(raw: String): Pair<String, Map<String, String>> {
        val drmParts = mutableListOf<String>()
        val streamHeaders = mutableMapOf<String, String>()
        for (part in raw.split("|")) {
            val p = part.trim()
            if (p.isBlank()) continue
            if (p.startsWith(LIC_HDR_SEGMENT, ignoreCase = true)) {
                drmParts.add(p)
            } else if (p.startsWith(HDR_SEGMENT, ignoreCase = true)) {
                streamHeaders.putAll(decodeHeaderMap(p.removePrefix(HDR_SEGMENT).trim()))
            } else if (p.contains("=") && !p.startsWith("http://", ignoreCase = true) && !p.startsWith("https://", ignoreCase = true)) {
                val key = p.substringBefore("=").trim()
                val value = p.substringAfter("=").trim()
                val hasWidevineUrl = drmParts.firstOrNull()?.let {
                    it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
                } == true
                val isVlcStreamOpt = key.equals("http-user-agent", ignoreCase = true) ||
                    key.equals("http-referrer", ignoreCase = true)
                if (hasWidevineUrl && !isVlcStreamOpt && key.isNotBlank() && value.isNotBlank()) {
                    // Preserve legacy inline `https://widevine.url|Authorization=...` license headers
                    drmParts.add(p)
                } else {
                    val headerName = when {
                        key.equals("http-user-agent", ignoreCase = true) || key.equals("user-agent", ignoreCase = true) || key.equals("ua", ignoreCase = true) -> "User-Agent"
                        key.equals("http-referrer", ignoreCase = true) || key.equals("referer", ignoreCase = true) || key.equals("referrer", ignoreCase = true) -> "Referer"
                        key.equals("origin", ignoreCase = true) -> "Origin"
                        key.equals("authorization", ignoreCase = true) || key.equals("auth", ignoreCase = true) -> "Authorization"
                        else -> key
                    }
                    if (headerName.isNotBlank() && value.isNotBlank()) {
                        streamHeaders[headerName] = value
                    } else {
                        drmParts.add(p)
                    }
                }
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
        var jsonText = if (payload.startsWith("{")) {
            payload
        } else {
            try {
                String(Base64.decode(payload, Base64.DEFAULT), Charsets.UTF_8)
            } catch (_: Exception) {
                return emptyMap()
            }
        }
        jsonText = jsonText.trim()
        if (jsonText.startsWith("\uFEFF")) {
            jsonText = jsonText.substring(1).trim()
        }
        if (jsonText.startsWith("\"")) {
            try {
                jsonText = JSONObject("{\"v\":$jsonText}").optString("v", jsonText)
            } catch (_: Exception) {
                // ignore
            }
        }
        return try {
            val json = JSONObject(jsonText)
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
                parts.drop(1).forEach { segment ->
                    val trimmed = segment.trim()
                    when {
                        trimmed.startsWith(HDR_SEGMENT, ignoreCase = true) -> Unit
                        trimmed.startsWith(LIC_HDR_SEGMENT, ignoreCase = true) -> {
                            customHeaders.putAll(
                                decodeHeaderMap(trimmed.removePrefix(LIC_HDR_SEGMENT).trim())
                            )
                        }
                        else -> {
                            val keyValue = trimmed.split("=", limit = 2)
                            if (keyValue.size == 2) {
                                customHeaders[keyValue[0].trim()] = keyValue[1].trim()
                            }
                        }
                    }
                }
            }
            val customUa = customHeaders.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value
                ?.takeIf { it.isNotBlank() }
                ?: "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36"
            val httpFactory = OkHttpDataSource.Factory(okHttpClient)
                .setUserAgent(customUa)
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
