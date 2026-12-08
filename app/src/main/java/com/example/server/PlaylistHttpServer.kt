package com.example.server

import android.content.Context
import android.util.Base64
import androidx.media3.common.MimeTypes
import com.example.stream.Channel
import com.example.stream.ChannelRepository
import com.example.stream.ClearKeyDrmHelper
import com.example.stream.EpgRepository
import com.example.stream.HybridStreamResolver
import com.example.stream.ResolvedStreamConfig
import com.example.stream.ResolverProvider
import com.example.stream.StreamOkHttpFactory
import com.example.stream.StreamResolutionOutcome
import com.example.update.AppUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Lightweight embedded HTTP/1.1 Web App, M3U playlist, and stream proxy server.
 *
 * Endpoints:
 * - GET /                      : Full PlusTV Web App (in-browser Shaka/HLS live player + VLC M3U links)
 * - GET /api/channels          : JSON channel directory for the Web App
 * - GET /api/resolve?id=<idx>  : Resolves stream URL, cookies, and ClearKey DRM keys for Web Player
 * - GET /vlc.m3u               : VLC-ready M3U playlist (proxied HLS/direct streams)
 * - GET /playlist.m3u          : Full M3U playlist (all channels with proxy + #EXTVLCOPT + #KODIPROP)
 * - GET /stream/<idx>/...      : Live stream entry & relative DASH/HLS segment proxy
 * - GET /proxy?id=<idx>&u=...  : Upstream manifest/segment/key proxy injecting per-channel headers & cookies
 */
class PlaylistHttpServer(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val channelRepository = ChannelRepository(appContext)
    private val epgRepository = EpgRepository(appContext)
    private val appUpdateManager = AppUpdateManager(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val proxyClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private var serverSocket: ServerSocket? = null
    @Volatile
    private var channelsCache: List<Channel> = emptyList()

    private data class CachedSession(
        val config: ResolvedStreamConfig,
        val upstreamBaseUrl: String,
        val resolvedAtMs: Long,
        val isDashSession: Boolean = false,
        val manifestQueryToken: String = "",
        val clearKeys: Map<String, ByteArray> = emptyMap(),
        val trackMap: ConcurrentHashMap<String, TrackEncryptionInfo> = ConcurrentHashMap(),
        @Volatile var activeCookie: String = config.activeCookie,
    )

    private val sessionCache = ConcurrentHashMap<Int, CachedSession>()

    fun start(preferredPort: Int = ServerUiState.DEFAULT_PORT): Int {
        stop()

        val initial = channelRepository.getCachedChannels()
        if (initial.isNotEmpty()) {
            channelsCache = initial
        }

        // Bind preferred port or fall back cleanly to 8081..8095
        var boundSocket: ServerSocket? = null
        var boundPort = preferredPort
        for (port in preferredPort..(preferredPort + 15)) {
            try {
                boundSocket = ServerSocket(port, 128, InetAddress.getByName("0.0.0.0")).apply {
                    reuseAddress = true
                }
                boundPort = port
                break
            } catch (_: Exception) {
                // Try next port
            }
        }
        val socket = boundSocket ?: throw IllegalStateException("Unable to bind local server port")
        serverSocket = socket

        val ip = NetworkIpUtils.getLocalIpv4Address()
        val vlcCount = channelsCache.count { isVlcFriendlyChannel(it) }
        LocalServerState.update {
            it.copy(
                isRunning = true,
                isStarting = false,
                ipAddress = ip,
                port = boundPort,
                totalChannels = channelsCache.size,
                vlcReadyChannels = vlcCount,
                errorMessage = null,
            )
        }

        // Refresh channel list & bulk EPG in background
        scope.launch {
            val fresh = channelRepository.loadChannelListFromApi()
            if (fresh.isNotEmpty()) {
                channelsCache = fresh
                LocalServerState.update {
                    it.copy(
                        totalChannels = fresh.size,
                        vlcReadyChannels = fresh.count { ch -> isVlcFriendlyChannel(ch) },
                    )
                }
            }
        }
        scope.launch {
            runCatching { epgRepository.ensureBulkEpgLoaded(false) }
        }

        // Accept loop
        scope.launch {
            while (isActive && !socket.isClosed) {
                try {
                    val client = socket.accept()
                    scope.launch { handleClient(client) }
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }

        return boundPort
    }

    fun refreshIpAndChannels() {
        val ip = NetworkIpUtils.getLocalIpv4Address()
        LocalServerState.update { it.copy(ipAddress = ip) }
        scope.launch {
            val fresh = channelRepository.loadChannelListFromApi()
            if (fresh.isNotEmpty()) {
                channelsCache = fresh
                LocalServerState.update {
                    it.copy(
                        ipAddress = NetworkIpUtils.getLocalIpv4Address(),
                        totalChannels = fresh.size,
                        vlcReadyChannels = fresh.count { ch -> isVlcFriendlyChannel(ch) },
                    )
                }
            }
        }
    }

    fun stop() {
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        sessionCache.clear()
        LocalServerState.update {
            it.copy(isRunning = false, isStarting = false)
        }
    }

    fun destroy() {
        stop()
        scope.cancel()
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 20_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawTarget = parts[1]

            val reqHeaders = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    reqHeaders[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            if (method == "OPTIONS") {
                sendTextResponse(
                    output = output,
                    code = 204,
                    reason = "No Content",
                    contentType = "text/plain",
                    body = "",
                    headOnly = true,
                    extraHeaders = mapOf(
                        "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
                        "Access-Control-Allow-Headers" to "*",
                        "Access-Control-Max-Age" to "86400",
                    ),
                )
                return
            }

            if (method != "GET" && method != "HEAD") {
                sendTextResponse(output, 405, "Method Not Allowed", "text/plain", "Method Not Allowed")
                return
            }

            val hostHeader = reqHeaders["host"]?.takeIf { it.isNotBlank() }
                ?: "${LocalServerState.state.value.ipAddress}:${LocalServerState.state.value.port}"
            val serverBaseUrl = "http://$hostHeader"
            val headOnly = method == "HEAD"

            val path = rawTarget.substringBefore('?')
            val query = rawTarget.substringAfter('?', "")
            val queryParams = parseQueryParams(query)

            // Ensure channels are loaded if cache was empty at startup
            if (channelsCache.isEmpty()) {
                val fresh = channelRepository.loadChannelListFromApi()
                if (fresh.isNotEmpty()) {
                    channelsCache = fresh
                    LocalServerState.update {
                        it.copy(
                            totalChannels = fresh.size,
                            vlcReadyChannels = fresh.count { ch -> isVlcFriendlyChannel(ch) },
                        )
                    }
                }
            }

            when {
                path == "/" || path == "/index.html" -> {
                    LocalServerState.recordRequest("Web App")
                    val html = loadWebAppHtml(serverBaseUrl, channelsCache)
                    sendTextResponse(output, 200, "OK", "text/html; charset=utf-8", html, headOnly)
                }

                path == "/api/channels" -> {
                    val json = buildChannelsApiJson(serverBaseUrl, channelsCache)
                    sendTextResponse(output, 200, "OK", "application/json; charset=utf-8", json, headOnly)
                }

                path == "/api/epg" -> {
                    val channelId = queryParams["channel_id"].orEmpty().trim()
                    val channelName = queryParams["channel_name"].orEmpty().trim()
                    val dayOffset = queryParams["offset"]?.toIntOrNull()?.coerceIn(-2, 2) ?: 0
                    val force = queryParams["refresh"] == "1"
                    val json = if (channelId.isNotEmpty() || channelName.isNotEmpty()) {
                        epgRepository.fetchChannelScheduleJson(channelId, dayOffset, channelName)
                    } else {
                        epgRepository.buildNowNextSummaryJson(force)
                    }
                    sendTextResponse(output, 200, "OK", "application/json; charset=utf-8", json, headOnly)
                }

                path == "/api/update" -> {
                    val force = queryParams["refresh"] == "1"
                    val info = appUpdateManager.checkForUpdate(forceRefresh = force)
                    sendTextResponse(output, 200, "OK", "application/json; charset=utf-8", info.toJsonString(), headOnly)
                }

                path == "/api/resolve" -> {
                    val idx = queryParams["id"]?.toIntOrNull()
                    val forceRefresh = queryParams["refresh"] == "1" || queryParams["refresh"] == "true"
                    if (idx == null || idx !in channelsCache.indices) {
                        sendTextResponse(
                            output,
                            404,
                            "Not Found",
                            "application/json; charset=utf-8",
                            JSONObject().put("ok", false).put("error", "Channel not found").toString(),
                            headOnly,
                        )
                        return
                    }
                    handleApiResolve(output, idx, forceRefresh, headOnly)
                }

                path == "/playlist.m3u" || path == "/playlist.m3u8" -> {
                    LocalServerState.recordRequest("All Channels Playlist")
                    val m3u = buildM3uPlaylist(serverBaseUrl, channelsCache, vlcOnly = false)
                    sendTextResponse(
                        output = output,
                        code = 200,
                        reason = "OK",
                        contentType = "audio/x-mpegurl; charset=utf-8",
                        body = m3u,
                        headOnly = headOnly,
                        extraHeaders = mapOf("Content-Disposition" to "inline; filename=\"plustv-all.m3u\""),
                    )
                }

                path == "/vlc.m3u" || path == "/vlc.m3u8" -> {
                    LocalServerState.recordRequest("VLC-Ready Playlist")
                    val m3u = buildM3uPlaylist(serverBaseUrl, channelsCache, vlcOnly = true)
                    sendTextResponse(
                        output = output,
                        code = 200,
                        reason = "OK",
                        contentType = "audio/x-mpegurl; charset=utf-8",
                        body = m3u,
                        headOnly = headOnly,
                        extraHeaders = mapOf("Content-Disposition" to "inline; filename=\"plustv-vlc.m3u\""),
                    )
                }

                path.startsWith("/p/") -> {
                    // Format: /p/<idx>/<b64BaseDir>/<relativePath>?<query>
                    // Path-based proxy preserving RFC 3986 relative URL resolution for DASH BaseURL & templates
                    val partsAfterP = path.removePrefix("/p/").split("/", limit = 3)
                    val idx = partsAfterP.getOrNull(0)?.toIntOrNull()
                    val b64Base = partsAfterP.getOrNull(1).orEmpty()
                    val relPath = partsAfterP.getOrNull(2).orEmpty()
                    val decodedBase = decodeBase64Url(b64Base)
                    if (idx == null || idx !in channelsCache.indices || decodedBase.isBlank()) {
                        sendTextResponse(output, 400, "Bad Request", "text/plain", "Invalid path proxy parameters")
                        return
                    }
                    val suffix = if (query.isNotBlank()) "$relPath?$query" else relPath
                    val targetUrl = if (suffix.isBlank()) {
                        decodedBase
                    } else {
                        decodedBase.toHttpUrlOrNull()?.resolve(suffix)?.toString()
                            ?: "${decodedBase.trimEnd('/')}/${suffix.trimStart('/')}"
                    }
                    handleProxyRequest(
                        output = output,
                        channelIndex = idx,
                        upstreamUrl = targetUrl,
                        serverBaseUrl = serverBaseUrl,
                        clientRange = reqHeaders["range"],
                        headOnly = headOnly,
                    )
                }

                path == "/proxy" -> {
                    val idx = queryParams["id"]?.toIntOrNull()
                    val encodedUrl = queryParams["u"].orEmpty()
                    val upstreamUrl = decodeBase64Url(encodedUrl)
                    if (idx == null || upstreamUrl.isBlank()) {
                        sendTextResponse(output, 400, "Bad Request", "text/plain", "Invalid proxy parameters")
                        return
                    }
                    handleProxyRequest(
                        output = output,
                        channelIndex = idx,
                        upstreamUrl = upstreamUrl,
                        serverBaseUrl = serverBaseUrl,
                        clientRange = reqHeaders["range"],
                        headOnly = headOnly,
                    )
                }

                path.startsWith("/stream/") -> {
                    // Format: /stream/<idx>/index.m3u8  OR  /stream/<idx>/index.mpd  OR  /stream/<idx>/<relative_segment>
                    val segments = path.removePrefix("/stream/").split("/", limit = 2)
                    val idx = segments.firstOrNull()?.toIntOrNull()
                    val subPath = segments.getOrNull(1).orEmpty()
                    if (idx == null || idx !in channelsCache.indices) {
                        sendTextResponse(output, 404, "Not Found", "text/plain", "Channel not found")
                        return
                    }
                    handleStreamRequest(
                        output = output,
                        channelIndex = idx,
                        subPath = subPath,
                        rawQuery = query,
                        serverBaseUrl = serverBaseUrl,
                        clientRange = reqHeaders["range"],
                        headOnly = headOnly,
                    )
                }

                else -> {
                    sendTextResponse(output, 404, "Not Found", "text/plain", "Not Found")
                }
            }
        }
    }

    private suspend fun handleStreamRequest(
        output: OutputStream,
        channelIndex: Int,
        subPath: String,
        rawQuery: String,
        serverBaseUrl: String,
        clientRange: String?,
        headOnly: Boolean,
    ) {
        val channel = channelsCache.getOrNull(channelIndex) ?: run {
            sendTextResponse(output, 404, "Not Found", "text/plain", "Channel not found")
            return
        }

        val isRootManifest = subPath.isEmpty() ||
            subPath.equals("index.m3u8", ignoreCase = true) ||
            subPath.equals("index.mpd", ignoreCase = true) ||
            subPath.equals("live", ignoreCase = true)

        val session = getOrResolveSession(channelIndex, channel)
        if (session == null) {
            sendTextResponse(output, 502, "Bad Gateway", "text/plain", "Failed to resolve stream for ${channel.name}")
            return
        }

        val targetUrl = if (isRootManifest) {
            LocalServerState.recordRequest(channel.name)
            session.config.streamUrl
        } else {
            val suffix = if (rawQuery.isNotBlank()) "$subPath?$rawQuery" else subPath
            val resolved = session.upstreamBaseUrl.toHttpUrlOrNull()?.resolve(suffix)?.toString()
                ?: "${session.upstreamBaseUrl}$suffix"
            appendSessionQueryTokenIfNeeded(resolved, session.manifestQueryToken)
        }

        val refreshedOk = proxyUpstream(
            output = output,
            channelIndex = channelIndex,
            session = session,
            upstreamUrl = targetUrl,
            serverBaseUrl = serverBaseUrl,
            clientRange = clientRange,
            headOnly = headOnly,
            allowRetryOnAuthError = isRootManifest,
        )
        if (!refreshedOk && isRootManifest) {
            sessionCache.remove(channelIndex)
            val freshSession = getOrResolveSession(channelIndex, channel)
            if (freshSession != null) {
                proxyUpstream(
                    output = output,
                    channelIndex = channelIndex,
                    session = freshSession,
                    upstreamUrl = freshSession.config.streamUrl,
                    serverBaseUrl = serverBaseUrl,
                    clientRange = clientRange,
                    headOnly = headOnly,
                    allowRetryOnAuthError = false,
                )
            } else {
                sendTextResponse(output, 502, "Bad Gateway", "text/plain", "Failed to refresh stream for ${channel.name}")
            }
        }
    }

    private suspend fun handleProxyRequest(
        output: OutputStream,
        channelIndex: Int,
        upstreamUrl: String,
        serverBaseUrl: String,
        clientRange: String?,
        headOnly: Boolean,
    ) {
        val channel = channelsCache.getOrNull(channelIndex) ?: run {
            sendTextResponse(output, 404, "Not Found", "text/plain", "Channel not found")
            return
        }
        val session = getOrResolveSession(channelIndex, channel) ?: run {
            sendTextResponse(output, 502, "Bad Gateway", "text/plain", "Session unavailable")
            return
        }
        val effectiveUrl = appendSessionQueryTokenIfNeeded(upstreamUrl, session.manifestQueryToken)
        proxyUpstream(
            output = output,
            channelIndex = channelIndex,
            session = session,
            upstreamUrl = effectiveUrl,
            serverBaseUrl = serverBaseUrl,
            clientRange = clientRange,
            headOnly = headOnly,
        )
    }

    private suspend fun handleApiResolve(
        output: OutputStream,
        channelIndex: Int,
        forceRefresh: Boolean,
        headOnly: Boolean,
    ) {
        val channel = channelsCache.getOrNull(channelIndex) ?: return
        if (forceRefresh) {
            sessionCache.remove(channelIndex)
        }
        val session = getOrResolveSession(channelIndex, channel)
        if (session == null) {
            val errJson = JSONObject()
                .put("ok", false)
                .put("error", "Could not resolve live stream for ${channel.name}")
                .toString()
            sendTextResponse(output, 502, "Bad Gateway", "application/json; charset=utf-8", errJson, headOnly)
            return
        }

        val cfg = session.config
        val isDash = session.isDashSession ||
            cfg.mimeType == MimeTypes.APPLICATION_MPD ||
            cfg.streamUrl.substringBefore('?').endsWith(".mpd", ignoreCase = true)
        val ext = if (isDash) "index.mpd" else "index.m3u8"
        val clearKeysObj = JSONObject()
        if (isDash) {
            extractClearKeyHexPairs(cfg.clearKeyPayloadJson, channel).forEach { (kidHex, keyHex) ->
                clearKeysObj.put(kidHex, keyHex)
            }
        }

        val payload = JSONObject()
            .put("ok", true)
            .put("index", channelIndex)
            .put("name", channel.name)
            .put("streamUrl", "/stream/$channelIndex/$ext")
            .put("mimeType", cfg.mimeType)
            .put("isDash", isDash)
            .put("serverDecrypted", isDash && session.clearKeys.isNotEmpty())
            .put("clearKeys", clearKeysObj)
            .put("licenseUrl", cfg.licenseUrl)
            .put("requiresAutoRefresh", cfg.requiresAutoRefresh)
            .put("sourceLabel", cfg.sourceLabel)
            .toString()

        LocalServerState.recordRequest(channel.name)
        sendTextResponse(output, 200, "OK", "application/json; charset=utf-8", payload, headOnly)
    }

    private fun extractClearKeyHexPairs(
        clearKeyPayloadJson: String?,
        channel: Channel,
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        if (!clearKeyPayloadJson.isNullOrBlank()) {
            runCatching {
                val root = JSONObject(clearKeyPayloadJson)
                val keys = root.optJSONArray("keys") ?: return@runCatching
                for (i in 0 until keys.length()) {
                    val item = keys.optJSONObject(i) ?: continue
                    val kidB64 = item.optString("kid")
                    val kB64 = item.optString("k")
                    if (kidB64.isNotBlank() && kB64.isNotBlank()) {
                        val kidHex = base64UrlToHex(kidB64)
                        val kHex = base64UrlToHex(kB64)
                        if (kidHex.isNotBlank() && kHex.isNotBlank()) {
                            result[kidHex] = kHex
                        }
                    }
                }
            }
        }
        if (result.isEmpty()) {
            channel.allKeys.forEach { (kid, k) ->
                if (kid.isNotBlank() && k.isNotBlank()) {
                    result[kid.replace("-", "").lowercase()] = k.replace("-", "").lowercase()
                }
            }
        }
        if (result.isEmpty() && channel.keyId.isNotBlank() && channel.key.isNotBlank()) {
            result[channel.keyId.replace("-", "").lowercase()] = channel.key.replace("-", "").lowercase()
        }
        return result
    }

    private fun extractClearKeyByteMap(
        clearKeyPayloadJson: String?,
        channel: Channel,
    ): Map<String, ByteArray> {
        val hexMap = extractClearKeyHexPairs(clearKeyPayloadJson, channel)
        val out = LinkedHashMap<String, ByteArray>()
        hexMap.forEach { (kidHex, keyHex) ->
            val keyBytes = hexToBytes(keyHex)
            if (keyBytes != null && keyBytes.size == 16) {
                out[kidHex.lowercase()] = keyBytes
            }
        }
        return out
    }

    private fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.replace("-", "").trim()
        if (clean.length != 32) return null
        return runCatching {
            ByteArray(16) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }

    private fun base64UrlToHex(b64Url: String): String {
        return runCatching {
            val bytes = Base64.decode(b64Url, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            bytes.joinToString("") { "%02x".format(it) }
        }.getOrDefault("")
    }

    private suspend fun getOrResolveSession(channelIndex: Int, channel: Channel): CachedSession? {
        val now = System.currentTimeMillis()
        val cached = sessionCache[channelIndex]
        if (cached != null && (now - cached.resolvedAtMs) < SESSION_CACHE_TTL_MS) {
            return cached
        }

        val resolver = HybridStreamResolver(onContextUpdated = {})
        return when (val outcome = resolver.runHybridAutomation(channel)) {
            is StreamResolutionOutcome.Success -> {
                val cfg = outcome.config
                val base = computeBaseDirectoryUrl(cfg.streamUrl)
                val isDash = cfg.mimeType == MimeTypes.APPLICATION_MPD ||
                    cfg.streamUrl.substringBefore('?').endsWith(".mpd", ignoreCase = true)
                val keyMap = if (isDash) extractClearKeyByteMap(cfg.clearKeyPayloadJson, channel) else emptyMap()
                val queryToken = extractSessionQueryToken(cfg.streamUrl)
                val freshSession = CachedSession(
                    config = cfg,
                    upstreamBaseUrl = base,
                    resolvedAtMs = now,
                    isDashSession = isDash,
                    manifestQueryToken = queryToken,
                    clearKeys = keyMap,
                    activeCookie = cfg.activeCookie,
                )
                sessionCache[channelIndex] = freshSession
                freshSession
            }
            is StreamResolutionOutcome.AccessBlocked -> {
                val parsed = ClearKeyDrmHelper.extractEmbeddedParams(channel.url)
                if (parsed.cleanUrl.isBlank()) return null
                val mime = resolver.detectStreamMimeType(parsed.cleanUrl)
                val isDash = mime == MimeTypes.APPLICATION_MPD ||
                    parsed.cleanUrl.substringBefore('?').endsWith(".mpd", ignoreCase = true)
                val fallbackConfig = ResolvedStreamConfig(
                    streamUrl = parsed.cleanUrl,
                    annotatedUrl = channel.url,
                    mimeType = mime,
                    activeCookie = channel.cookie.ifBlank { parsed.embeddedCookie },
                    customUserAgent = channel.userAgent.ifBlank { StreamOkHttpFactory.TIVIMATE_USER_AGENT },
                    customReferer = channel.referer,
                    customOrigin = channel.origin,
                    clearKeyPayloadJson = null,
                    licenseUrl = channel.licenseUrl,
                    provider = ResolverProvider.GENERIC,
                    requiresAutoRefresh = false,
                    sourceLabel = "Direct",
                )
                val keyMap = if (isDash) extractClearKeyByteMap(null, channel) else emptyMap()
                CachedSession(
                    config = fallbackConfig,
                    upstreamBaseUrl = computeBaseDirectoryUrl(parsed.cleanUrl),
                    resolvedAtMs = now,
                    isDashSession = isDash,
                    manifestQueryToken = extractSessionQueryToken(parsed.cleanUrl),
                    clearKeys = keyMap,
                    activeCookie = fallbackConfig.activeCookie,
                )
            }
        }
    }

    private fun extractSessionQueryToken(url: String): String {
        val query = url.substringAfter('?', "")
        if (query.isBlank()) return ""
        return if (query.contains("__hdnea__", ignoreCase = true) ||
            query.contains("hdntl", ignoreCase = true) ||
            query.contains("token=", ignoreCase = true)
        ) {
            query
        } else {
            ""
        }
    }

    private fun appendSessionQueryTokenIfNeeded(url: String, queryToken: String): String {
        if (queryToken.isBlank()) return url
        if (url.contains("__hdnea__", ignoreCase = true) || url.contains("hdntl", ignoreCase = true)) {
            return url
        }
        val sep = if (url.contains('?')) "&" else "?"
        return "$url$sep$queryToken"
    }

    private fun proxyUpstream(
        output: OutputStream,
        channelIndex: Int,
        session: CachedSession,
        upstreamUrl: String,
        serverBaseUrl: String,
        clientRange: String?,
        headOnly: Boolean,
        allowRetryOnAuthError: Boolean = false,
    ): Boolean {
        val cfg = session.config
        val lowerUrl = upstreamUrl.lowercase()
        val isJio = lowerUrl.contains("jio.com") || lowerUrl.contains("jiotv") || cfg.provider == ResolverProvider.JIO
        val isSunNxt = lowerUrl.contains("sunnxt.com") || cfg.provider == ResolverProvider.SUNNXT

        val ua = when {
            cfg.customUserAgent.isNotBlank() -> cfg.customUserAgent
            isJio -> StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT
            isSunNxt -> StreamOkHttpFactory.SUNNXT_USER_AGENT
            else -> StreamOkHttpFactory.TIVIMATE_USER_AGENT
        }

        val reqBuilder = Request.Builder()
            .url(upstreamUrl)
            .header("User-Agent", ua)
            .header("Accept", "*/*")

        if (cfg.customReferer.isNotBlank()) {
            reqBuilder.header("Referer", cfg.customReferer)
        } else if (isSunNxt) {
            reqBuilder.header("Referer", StreamOkHttpFactory.SUNNXT_REFERER)
        }

        if (cfg.customOrigin.isNotBlank()) {
            reqBuilder.header("Origin", cfg.customOrigin)
        } else if (isSunNxt) {
            reqBuilder.header("Origin", StreamOkHttpFactory.SUNNXT_ORIGIN)
        }

        val cookie = ClearKeyDrmHelper.normalizeCookie(session.activeCookie)
        if (cookie.isNotBlank()) {
            reqBuilder.header("Cookie", cookie)
        }
        if (!clientRange.isNullOrBlank()) {
            reqBuilder.header("Range", clientRange)
        }

        try {
            proxyClient.newCall(reqBuilder.build()).execute().use { resp ->
                val code = resp.code
                val reason = resp.message.ifBlank { "OK" }
                val contentType = resp.header("Content-Type") ?: "application/octet-stream"
                val finalUpstreamUrl = resp.request.url.toString()

                // Merge any Set-Cookie returned by CDN into active session cookie for subsequent segments
                val setCookies = resp.headers("Set-Cookie")
                if (setCookies.isNotEmpty()) {
                    val freshCookiePairs = setCookies
                        .mapNotNull { raw -> ClearKeyDrmHelper.normalizeCookie(raw).takeIf { it.isNotBlank() } }
                        .joinToString("; ")
                    if (freshCookiePairs.isNotBlank()) {
                        session.activeCookie = mergeCookieStrings(session.activeCookie, freshCookiePairs)
                    }
                }

                // If upstream returned 403/401, evict cached session so caller or next retry resolves fresh tokens
                if (code == 403 || code == 401) {
                    sessionCache.remove(channelIndex)
                    if (allowRetryOnAuthError) {
                        return false
                    }
                }

                val isM3u8ByMeta = contentType.contains("mpegurl", ignoreCase = true) ||
                    finalUpstreamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
                val isMpdByMeta = contentType.contains("dash+xml", ignoreCase = true) ||
                    finalUpstreamUrl.substringBefore('?').endsWith(".mpd", ignoreCase = true)
                val maybeTextManifest = !isM3u8ByMeta && !isMpdByMeta &&
                    (contentType.contains("text/plain", ignoreCase = true) || contentType.contains("xml", ignoreCase = true)) &&
                    (resp.body?.contentLength() ?: -1L) in 0L..512_000L

                if (code in 200..299 && (isM3u8ByMeta || maybeTextManifest)) {
                    val rawText = resp.body?.string().orEmpty()
                    val trimmed = rawText.trimStart()
                    if (isM3u8ByMeta || trimmed.startsWith("#EXTM3U")) {
                        val rewritten = rewriteHlsPlaylist(rawText, finalUpstreamUrl, serverBaseUrl, channelIndex)
                        sendTextResponse(
                            output = output,
                            code = code,
                            reason = reason,
                            contentType = "application/vnd.apple.mpegurl; charset=utf-8",
                            body = rewritten,
                            headOnly = headOnly,
                        )
                        return true
                    }
                    if (trimmed.startsWith("<MPD") || trimmed.contains("<MPD")) {
                        val redirectedBase = computeBaseDirectoryUrl(finalUpstreamUrl)
                        val redirectedToken = extractSessionQueryToken(finalUpstreamUrl).ifBlank { session.manifestQueryToken }
                        if (redirectedBase != session.upstreamBaseUrl || redirectedToken != session.manifestQueryToken) {
                            sessionCache[channelIndex] = session.copy(
                                upstreamBaseUrl = redirectedBase,
                                manifestQueryToken = redirectedToken,
                            )
                        }
                        val rewritten = rewriteDashManifest(
                            mpd = rawText,
                            manifestUrl = finalUpstreamUrl,
                            serverBaseUrl = serverBaseUrl,
                            channelIndex = channelIndex,
                            stripDrm = session.clearKeys.isNotEmpty(),
                        )
                        sendTextResponse(
                            output = output,
                            code = code,
                            reason = reason,
                            contentType = "application/dash+xml; charset=utf-8",
                            body = rewritten,
                            headOnly = headOnly,
                        )
                        return true
                    }
                    sendTextResponse(
                        output = output,
                        code = code,
                        reason = reason,
                        contentType = contentType,
                        body = rawText,
                        headOnly = headOnly,
                    )
                    return true
                }

                if (code in 200..299 && isMpdByMeta) {
                    val rawMpd = resp.body?.string().orEmpty()
                    // Keep session base directory & token synced with any final CDN redirect so relative DASH segments resolve cleanly
                    val redirectedBase = computeBaseDirectoryUrl(finalUpstreamUrl)
                    val redirectedToken = extractSessionQueryToken(finalUpstreamUrl).ifBlank { session.manifestQueryToken }
                    if (redirectedBase != session.upstreamBaseUrl || redirectedToken != session.manifestQueryToken) {
                        sessionCache[channelIndex] = session.copy(
                            upstreamBaseUrl = redirectedBase,
                            manifestQueryToken = redirectedToken,
                        )
                    }
                    val rewritten = rewriteDashManifest(
                        mpd = rawMpd,
                        manifestUrl = finalUpstreamUrl,
                        serverBaseUrl = serverBaseUrl,
                        channelIndex = channelIndex,
                        stripDrm = session.clearKeys.isNotEmpty(),
                    )
                    sendTextResponse(
                        output = output,
                        code = code,
                        reason = reason,
                        contentType = "application/dash+xml; charset=utf-8",
                        body = rewritten,
                        headOnly = headOnly,
                    )
                    return true
                }

                // Stream binary video/audio/key bytes directly to VLC / Web Browser
                val body = resp.body
                val contentLength = body?.contentLength() ?: -1L
                val shouldDecryptMp4 = !headOnly &&
                    code in 200..299 &&
                    session.isDashSession &&
                    session.clearKeys.isNotEmpty() &&
                    body != null &&
                    (contentLength < 0L || contentLength <= MAX_DECRYPT_SEGMENT_BYTES)

                if (shouldDecryptMp4 && body != null) {
                    val rawBytes = body.bytes()
                    val trackScope = Mp4CencDecryptor.deriveTrackScope(finalUpstreamUrl)
                    val outBytes = if (Mp4CencDecryptor.looksLikeIsoBmff(rawBytes)) {
                        Mp4CencDecryptor.processSegment(
                            rawBytes = rawBytes,
                            clearKeys = session.clearKeys,
                            trackMap = session.trackMap,
                            trackScope = trackScope,
                        )
                    } else {
                        rawBytes
                    }
                    val headers = buildString {
                        append("HTTP/1.1 $code $reason\r\n")
                        append("Content-Type: $contentType\r\n")
                        append("Content-Length: ${outBytes.size}\r\n")
                        append("Cache-Control: no-store\r\n")
                        resp.header("Content-Range")?.let { append("Content-Range: $it\r\n") }
                        resp.header("Accept-Ranges")?.let { append("Accept-Ranges: $it\r\n") }
                        append("Access-Control-Allow-Origin: *\r\n")
                        append("Access-Control-Expose-Headers: Content-Length, Content-Range, Content-Type\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    output.write(headers.toByteArray(StandardCharsets.UTF_8))
                    if (outBytes.isNotEmpty()) {
                        output.write(outBytes)
                    }
                    output.flush()
                    return true
                }

                val headers = buildString {
                    append("HTTP/1.1 $code $reason\r\n")
                    append("Content-Type: $contentType\r\n")
                    if (contentLength >= 0L) {
                        append("Content-Length: $contentLength\r\n")
                    }
                    append("Cache-Control: no-store\r\n")
                    resp.header("Content-Range")?.let { append("Content-Range: $it\r\n") }
                    resp.header("Accept-Ranges")?.let { append("Accept-Ranges: $it\r\n") }
                    append("Access-Control-Allow-Origin: *\r\n")
                    append("Access-Control-Expose-Headers: Content-Length, Content-Range, Content-Type\r\n")
                    append("Connection: close\r\n\r\n")
                }
                output.write(headers.toByteArray(StandardCharsets.UTF_8))

                if (!headOnly && body != null) {
                    body.byteStream().use { upstreamStream ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = upstreamStream.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
                output.flush()
                return true
            }
        } catch (e: Exception) {
            runCatching {
                sendTextResponse(
                    output = output,
                    code = 502,
                    reason = "Bad Gateway",
                    contentType = "text/plain",
                    body = "Proxy error: ${e.localizedMessage ?: "upstream unreachable"}",
                )
            }
            return true
        }
    }

    private fun mergeCookieStrings(existing: String, incoming: String): String {
        val map = LinkedHashMap<String, String>()
        listOf(existing, incoming).forEach { str ->
            str.split(';').forEach { part ->
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    map[trimmed.substring(0, eq).trim()] = trimmed.substring(eq + 1).trim()
                }
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /**
     * Rewrites all segment, variant playlist, and URI="..." links inside an HLS .m3u8
     * so every subsequent VLC request flows through our local proxy with proper headers & cookies.
     */
    private fun rewriteHlsPlaylist(
        playlist: String,
        manifestUrl: String,
        serverBaseUrl: String,
        channelIndex: Int,
    ): String {
        val baseHttpUrl = manifestUrl.toHttpUrlOrNull()
        val uriAttrRegex = Regex("""URI="([^"]+)"""")

        return playlist.lines().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> {
                    if (trimmed.contains("URI=\"")) {
                        uriAttrRegex.replace(line) { match ->
                            val rawUri = match.groupValues[1]
                            val resolved = baseHttpUrl?.resolve(rawUri)?.toString() ?: rawUri
                            val proxied = buildProxyUrl(serverBaseUrl, channelIndex, resolved)
                            "URI=\"$proxied\""
                        }
                    } else {
                        line
                    }
                }
                else -> {
                    val resolved = baseHttpUrl?.resolve(trimmed)?.toString() ?: trimmed
                    buildProxyUrl(serverBaseUrl, channelIndex, resolved)
                }
            }
        }
    }

    /**
     * Rewrites DASH .mpd manifests so:
     * 1. When ClearKey keys are known, `<ContentProtection>` tags are stripped so Web Browsers & VLC
     *    play the server-decrypted fMP4 segments directly over plain HTTP without EME DRM restrictions.
     * 2. `<BaseURL>` and absolute `media`/`initialization` URLs use `/p/<idx>/<b64BaseDir>/` path-based
     *    proxying so relative DASH segment paths resolve cleanly per RFC 3986.
     */
    private fun rewriteDashManifest(
        mpd: String,
        manifestUrl: String,
        serverBaseUrl: String,
        channelIndex: Int,
        stripDrm: Boolean,
    ): String {
        var result = if (stripDrm) {
            Mp4CencDecryptor.stripContentProtectionFromMpd(mpd)
        } else {
            mpd
        }
        // Replace external HTTP UTCTiming tags with direct server UTC ISO time so browsers never stall on CORS clock fetches
        val utcIso = formatUtcIso8601()
        val utcTimingRegex = Regex(
            """<UTCTiming\b[^>]*schemeIdUri="urn:mpeg:dash:utc:http-[^"]*"[^>]*(?:/>|>.*?</UTCTiming>)""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        result = utcTimingRegex.replace(
            result,
            """<UTCTiming schemeIdUri="urn:mpeg:dash:utc:direct:2014" value="$utcIso"/>""",
        )
        val baseHttpUrl = manifestUrl.toHttpUrlOrNull()

        // Rewrite <BaseURL ...>...</BaseURL> with path-prefix proxy ending in '/'
        val baseUrlRegex = Regex("""<BaseURL([^>]*)>([^<]+)</BaseURL>""")
        result = baseUrlRegex.replace(result) { match ->
            val attrs = match.groupValues[1]
            val raw = unescapeXml(match.groupValues[2].trim())
            val resolved = baseHttpUrl?.resolve(raw)?.toString() ?: raw
            val dirUrl = if (resolved.endsWith("/")) resolved else computeBaseDirectoryUrl(resolved)
            val tailFile = if (resolved.endsWith("/")) "" else resolved.substringAfterLast('/')
            val proxied = buildPathProxyPrefix(serverBaseUrl, channelIndex, dirUrl) + tailFile
            "<BaseURL$attrs>${escapeXml(proxied)}</BaseURL>"
        }

        // Rewrite absolute URLs inside media="..." and initialization="..." attributes
        val absAttrRegex = Regex("""\b(media|initialization)="(https?://[^"]+)"""")
        result = absAttrRegex.replace(result) { match ->
            val attrName = match.groupValues[1]
            val rawUrl = unescapeXml(match.groupValues[2])
            val lastSlash = rawUrl.lastIndexOf('/')
            if (lastSlash > 8) {
                val dirPart = rawUrl.substring(0, lastSlash + 1)
                val fileTemplate = rawUrl.substring(lastSlash + 1)
                val proxied = buildPathProxyPrefix(serverBaseUrl, channelIndex, dirPart) + fileTemplate
                "$attrName=\"${escapeXml(proxied)}\""
            } else {
                match.value
            }
        }
        return result
    }

    private fun buildPathProxyPrefix(serverBaseUrl: String, channelIndex: Int, baseDirUrl: String): String {
        val normalized = if (baseDirUrl.endsWith("/")) baseDirUrl else "$baseDirUrl/"
        val encoded = Base64.encodeToString(
            normalized.toByteArray(StandardCharsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
        return "$serverBaseUrl/p/$channelIndex/$encoded/"
    }

    private fun unescapeXml(s: String): String =
        s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")

    private fun buildM3uPlaylist(
        serverBaseUrl: String,
        channels: List<Channel>,
        vlcOnly: Boolean,
    ): String {
        val hasVlcFriendly = channels.any { isVlcFriendlyChannel(it) }
        val effectiveVlcOnly = vlcOnly && hasVlcFriendly
        val sb = StringBuilder(channels.size * 200)
        sb.append("#EXTM3U\n")
        channels.forEachIndexed { index, ch ->
            if (effectiveVlcOnly && !isVlcFriendlyChannel(ch)) return@forEachIndexed
            val safeName = ch.name.replace(",", " ").replace("\n", " ").trim()
            val safeCat = ch.cat.replace("\"", "'").replace("\n", " ").trim()
            val safeLogo = ch.logo.replace("\"", "").trim()
            val safeId = ch.id.ifBlank { index.toString() }.replace("\"", "")

            sb.append("#EXTINF:-1 tvg-id=\"$safeId\" tvg-name=\"$safeName\" tvg-logo=\"$safeLogo\" group-title=\"$safeCat\",$safeName\n")
            sb.append("#EXTVLCOPT:network-caching=2000\n")

            val lowerUrl = ch.url.lowercase()
            val isDash = lowerUrl.contains(".mpd") || lowerUrl.contains("/mpd/") || lowerUrl.contains("jio.com")
            if (isDash) {
                val clearKeyArg = when {
                    ch.allKeys.isNotEmpty() -> ch.allKeys.entries.first().let { "${it.key}:${it.value}" }
                    ch.keyId.isNotBlank() && ch.key.isNotBlank() -> "${ch.keyId}:${ch.key}"
                    ch.licenseUrl.isNotBlank() -> ch.licenseUrl
                    else -> ""
                }
                if (clearKeyArg.isNotBlank()) {
                    sb.append("#KODIPROP:inputstream.adaptive.license_type=clearkey\n")
                    sb.append("#KODIPROP:inputstream.adaptive.license_key=$clearKeyArg\n")
                }
            }

            val ext = if (isDash) "index.mpd" else "index.m3u8"
            sb.append("$serverBaseUrl/stream/$index/$ext\n")
        }
        return sb.toString()
    }

    private fun loadWebAppHtml(serverBaseUrl: String, channels: List<Channel>): String {
        return runCatching {
            appContext.assets.open("webapp.html").bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        }.getOrElse {
            buildPcDashboardHtml(serverBaseUrl, channels)
        }
    }

    private fun buildChannelsApiJson(serverBaseUrl: String, channels: List<Channel>): String {
        val arr = JSONArray()
        channels.forEachIndexed { idx, ch ->
            val lower = ch.url.lowercase()
            val isDash = lower.contains(".mpd") || lower.contains("/mpd/") || lower.contains("jio.com")
            val hasDrm = ch.keyId.isNotBlank() || ch.key.isNotBlank() || ch.keyUrl.isNotBlank() ||
                ch.licenseUrl.isNotBlank() || ch.allKeys.isNotEmpty() || lower.contains("jio.com")
            val vlcOk = isVlcFriendlyChannel(ch)
            val ext = if (isDash) "index.mpd" else "index.m3u8"
            arr.put(
                JSONObject()
                    .put("index", idx)
                    .put("id", ch.id)
                    .put("name", ch.name)
                    .put("logo", ch.logo)
                    .put("cat", ch.cat)
                    .put("isDash", isDash)
                    .put("hasDrm", hasDrm)
                    .put("vlcReady", vlcOk)
                    .put("streamPath", "/stream/$idx/$ext")
            )
        }
        return JSONObject()
            .put("total", channels.size)
            .put("vlcReady", channels.count { isVlcFriendlyChannel(it) })
            .put("serverUrl", serverBaseUrl)
            .put("channels", arr)
            .toString()
    }

    private fun buildPcDashboardHtml(serverBaseUrl: String, channels: List<Channel>): String {
        val vlcCount = channels.count { isVlcFriendlyChannel(it) }
        val rows = StringBuilder()
        channels.forEachIndexed { idx, ch ->
            val vlcOk = isVlcFriendlyChannel(ch)
            val ext = if (ch.url.lowercase().contains(".mpd") || ch.url.lowercase().contains("jio.com")) "index.mpd" else "index.m3u8"
            val streamUrl = "$serverBaseUrl/stream/$idx/$ext"
            val badge = if (vlcOk) "<span class=\"b hls\">VLC READY</span>" else "<span class=\"b drm\">DASH/DRM</span>"
            rows.append(
                "<tr data-q=\"${escapeHtmlAttr("${ch.name} ${ch.cat}".lowercase())}\" data-vlc=\"${if (vlcOk) "1" else "0"}\">" +
                    "<td><strong>${escapeHtml(ch.name)}</strong><div class=\"sub\">${escapeHtml(ch.cat)}</div></td>" +
                    "<td>$badge</td>" +
                    "<td><button class=\"btn\" onclick=\"copyText('${escapeHtmlAttr(streamUrl)}')\">Copy VLC URL</button></td>" +
                    "</tr>"
            )
        }

        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>PlusTV — PC / VLC Playlist Server</title>
              <style>
                body{margin:0;background:#090c14;color:#f4f7fc;font-family:-apple-system,Segoe UI,Roboto,sans-serif;padding:24px;}
                .wrap{max-width:960px;margin:0 auto;}
                .card{background:#111624;border:1px solid #26324d;border-radius:16px;padding:20px;margin-bottom:18px;}
                h1{margin:0 0 6px;font-size:24px;} h1 span{color:#00d4ff;}
                .sub{color:#94a3b8;font-size:13px;}
                .url-row{display:flex;gap:10px;align-items:center;margin-top:10px;flex-wrap:wrap;}
                code{background:#090c14;border:1px solid #26324d;padding:10px 12px;border-radius:10px;color:#00d4ff;font-size:13px;flex:1;word-break:break-all;}
                .btn{background:#ff2e54;color:#fff;border:none;border-radius:10px;padding:10px 16px;font-weight:700;cursor:pointer;text-decoration:none;font-size:13px;}
                .btn.sec{background:#1a2236;border:1px solid #2d3a57;}
                input{width:100%;box-sizing:border-box;padding:11px 14px;border-radius:10px;border:1px solid #26324d;background:#090c14;color:#fff;margin-bottom:12px;}
                table{width:100%;border-collapse:collapse;}
                td{padding:10px 8px;border-bottom:1px solid #1c263d;}
                .b{font-size:11px;font-weight:700;padding:4px 8px;border-radius:6px;}
                .b.hls{background:rgba(34,197,94,.16);color:#4ade80;}
                .b.drm{background:rgba(168,85,247,.18);color:#c084fc;}
              </style>
            </head>
            <body>
              <div class="wrap">
                <div class="card">
                  <h1>Plus<span>TV</span> PC / VLC Server</h1>
                  <div class="sub">${channels.size} total channels • $vlcCount VLC-ready HLS streams</div>
                  <div class="url-row">
                    <code>$serverBaseUrl/vlc.m3u</code>
                    <button class="btn" onclick="copyText('$serverBaseUrl/vlc.m3u')">Copy VLC URL</button>
                    <a class="btn sec" href="/vlc.m3u" download="plustv-vlc.m3u">Download vlc.m3u</a>
                  </div>
                  <div class="url-row">
                    <code>$serverBaseUrl/playlist.m3u</code>
                    <button class="btn" onclick="copyText('$serverBaseUrl/playlist.m3u')">Copy All M3U</button>
                    <a class="btn sec" href="/playlist.m3u" download="plustv-all.m3u">Download playlist.m3u</a>
                  </div>
                  <p class="sub" style="margin-top:12px;">In VLC on PC: Press <strong>Ctrl+N</strong> (Open Network Stream), paste the URL above, click <strong>Play</strong>, then press <strong>Ctrl+L</strong> to open the Playlist sidebar.</p>
                </div>
                <div class="card">
                  <input id="q" placeholder="Search channels…" oninput="filterRows()" />
                  <label class="sub"><input type="checkbox" id="onlyVlc" style="width:auto;margin-right:6px;" onchange="filterRows()">Show VLC-ready HLS channels only</label>
                  <table><tbody id="tb">$rows</tbody></table>
                </div>
              </div>
              <script>
                function copyText(t){navigator.clipboard.writeText(t).then(()=>alert('Copied: '+t)).catch(()=>prompt('Copy URL:',t));}
                function filterRows(){
                  const q=document.getElementById('q').value.trim().toLowerCase();
                  const v=document.getElementById('onlyVlc').checked;
                  document.querySelectorAll('#tb tr').forEach(tr=>{
                    const okQ=!q||tr.dataset.q.includes(q);
                    const okV=!v||tr.dataset.vlc==='1';
                    tr.style.display=(okQ&&okV)?'':'none';
                  });
                }
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun isVlcFriendlyChannel(ch: Channel): Boolean {
        val lower = ch.url.lowercase()
        if (lower.isBlank()) return false
        val looksLikeHls = lower.contains(".m3u8") ||
            (!lower.contains(".mpd") && !lower.contains("/mpd/") && !lower.contains("jio.com") && !lower.contains("jiotv"))
        val hasDashDrm = lower.contains(".mpd") || lower.contains("jio.com") || lower.contains("jiotv")
        return looksLikeHls && !hasDashDrm
    }

    private fun buildProxyUrl(serverBaseUrl: String, channelIndex: Int, upstreamUrl: String): String {
        val encoded = Base64.encodeToString(
            upstreamUrl.toByteArray(StandardCharsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
        return "$serverBaseUrl/proxy?id=$channelIndex&u=${URLEncoder.encode(encoded, "UTF-8")}"
    }

    private fun decodeBase64Url(encoded: String): String {
        if (encoded.isBlank()) return ""
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            String(bytes, StandardCharsets.UTF_8)
        }.getOrDefault("")
    }

    private fun computeBaseDirectoryUrl(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#')
        val lastSlash = clean.lastIndexOf('/')
        return if (lastSlash > 8) clean.substring(0, lastSlash + 1) else "$clean/"
    }

    private fun sendTextResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: String,
        headOnly: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val httpDate = formatHttpDate()
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Date: $httpDate\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Expose-Headers: Date, Content-Length, Content-Type\r\n")
            append("Cache-Control: no-cache\r\n")
            extraHeaders.forEach { (k, v) -> append("$k: $v\r\n") }
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.UTF_8))
        if (!headOnly && bodyBytes.isNotEmpty()) {
            output.write(bodyBytes)
        }
        output.flush()
    }

    private fun formatUtcIso8601(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    private fun formatHttpDate(): String {
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("GMT")
        return fmt.format(Date())
    }

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            b = input.read()
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        query.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault(pair.substring(0, idx))
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault(pair.substring(idx + 1))
                map[k] = v
            }
        }
        return map
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun escapeHtmlAttr(s: String): String =
        escapeHtml(s).replace("\"", "&quot;").replace("'", "&#39;")

    companion object {
        private const val SESSION_CACHE_TTL_MS = 300_000L // 5 minutes (refreshes before 6-min Jio token expiry)
        private const val MAX_DECRYPT_SEGMENT_BYTES = 16L * 1024L * 1024L
    }
}
