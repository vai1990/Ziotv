package com.example.stream

import androidx.media3.common.MimeTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

enum class ResolverProvider {
    JIO,
    SUNNXT,
    GENERIC,
}

data class ResolvedStreamConfig(
    val streamUrl: String,
    val annotatedUrl: String,
    val mimeType: String,
    val activeCookie: String,
    val customUserAgent: String,
    val customReferer: String,
    val customOrigin: String,
    val clearKeyPayloadJson: String?,
    val licenseUrl: String,
    val provider: ResolverProvider,
    val requiresAutoRefresh: Boolean,
    val sourceLabel: String,
)

sealed interface StreamResolutionOutcome {
    data class Success(val config: ResolvedStreamConfig) : StreamResolutionOutcome
    data class AccessBlocked(
        val httpCode: Int,
        val host: String,
        val message: String,
    ) : StreamResolutionOutcome
}

class HybridStreamResolver(
    private val resolverClient: OkHttpClient = StreamOkHttpFactory.createResolverClient(followRedirects = true),
    private val noRedirectClient: OkHttpClient = StreamOkHttpFactory.createResolverClient(followRedirects = false),
    private val onContextUpdated: (StreamRequestContext) -> Unit,
) {

    private data class CandidateStream(
        val url: String,
        val annotatedUrl: String,
        val cookie: String,
        val userAgent: String,
        val referer: String,
        val origin: String,
        val provider: ResolverProvider,
        val sourceLabel: String,
        val keyId: String,
        val key: String,
        val keyUrl: String,
        val licenseUrl: String,
        val allKeys: Map<String, String>,
    )

    private data class PreflightResult(
        val httpCode: Int,
        val finalUrl: String,
        val responseCookie: String,
        val detectedMimeType: String?,
        val networkFailed: Boolean = false,
    )

    /**
     * Resolves stream URL, cookies, headers, ClearKey DRM, and MIME type across all 3 paths
     * (Jio Workers, SunNXT, Generic HLS/DASH), and pre-flights candidate URL/header profiles
     * BEFORE handing the stream to ExoPlayer so 403/401 failovers happen silently and cleanly.
     */
    suspend fun runHybridAutomation(
        channel: Channel,
        onStatus: (String) -> Unit = {},
    ): StreamResolutionOutcome = withContext(Dispatchers.IO) {
        val parsedInitial = ClearKeyDrmHelper.extractEmbeddedParams(channel.url)
        val initialCleanUrl = parsedInitial.cleanUrl
        val initialCookie = ClearKeyDrmHelper.normalizeCookie(
            channel.cookie.ifBlank { parsedInitial.embeddedCookie }
        )
        val initialUa = channel.userAgent.ifBlank { parsedInitial.embeddedUserAgent }
        val initialReferer = channel.referer.ifBlank { parsedInitial.embeddedReferer }
        val initialOrigin = channel.origin.ifBlank { parsedInitial.embeddedOrigin }
        val initialKeyId = channel.keyId.ifBlank { parsedInitial.embeddedKeyId }
        val initialKey = channel.key.ifBlank { parsedInitial.embeddedKey }
        val initialLicenseUrl = channel.licenseUrl.ifBlank { parsedInitial.embeddedLicenseUrl }

        val lowerInitialUrl = channel.url.lowercase()
        val isJio = channel.id.isNotBlank() && (
            lowerInitialUrl.contains("jio.com") ||
                lowerInitialUrl.contains("jiotv") ||
                initialCleanUrl.isBlank()
            )
        val isSunNxt = lowerInitialUrl.contains("sunnxt.com")

        val candidates = mutableListOf<CandidateStream>()

        when {
            isJio -> {
                onStatus("Resolving Jio stream…")
                val workerResults = fetchJioWorkersSequentially(channel.id)
                for (w in workerResults) {
                    val urlsToTry = listOf(w.mpdUrl, w.readyToUseLink)
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()

                    for (rawWorkerUrl in urlsToTry) {
                        val parsed = ClearKeyDrmHelper.extractEmbeddedParams(rawWorkerUrl)
                        val url = parsed.cleanUrl
                        if (url.isBlank()) continue
                        val cookie = ClearKeyDrmHelper.normalizeCookie(
                            w.cookie.ifBlank { parsed.embeddedCookie }.ifBlank { initialCookie }
                        )
                        val mergedKeys = LinkedHashMap<String, String>(channel.allKeys).apply {
                            putAll(w.allKeys)
                        }
                        val kid = w.keyId.ifBlank { parsed.embeddedKeyId }.ifBlank { initialKeyId }
                        val k = w.key.ifBlank { parsed.embeddedKey }.ifBlank { initialKey }
                        val kUrl = w.keyUrl.ifBlank { channel.keyUrl }
                        val licUrl = w.licenseUrl.ifBlank { parsed.embeddedLicenseUrl }.ifBlank { initialLicenseUrl }
                        val baseUa = w.userAgent.ifBlank { parsed.embeddedUserAgent }.ifBlank { initialUa }
                        val ref = w.referer.ifBlank { parsed.embeddedReferer }.ifBlank { initialReferer }
                        val orig = w.origin.ifBlank { parsed.embeddedOrigin }.ifBlank { initialOrigin }

                        // Candidate 1: Chrome Pixel 9 UA (per spec) + Cookie
                        candidates.add(
                            CandidateStream(
                                url = url,
                                annotatedUrl = rawWorkerUrl,
                                cookie = cookie,
                                userAgent = baseUa.ifBlank { StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT },
                                referer = ref,
                                origin = orig,
                                provider = ResolverProvider.JIO,
                                sourceLabel = w.workerName,
                                keyId = kid,
                                key = k,
                                keyUrl = kUrl,
                                licenseUrl = licUrl,
                                allKeys = mergedKeys,
                            )
                        )
                        // Candidate 2: JioTV official plaYtv UA + Cookie (with __hdnea__ query param if missing)
                        val urlWithToken = appendHdneaIfMissing(url, cookie)
                        candidates.add(
                            CandidateStream(
                                url = urlWithToken,
                                annotatedUrl = rawWorkerUrl,
                                cookie = cookie,
                                userAgent = StreamOkHttpFactory.JIOTV_PLAYTV_USER_AGENT,
                                referer = ref,
                                origin = orig,
                                provider = ResolverProvider.JIO,
                                sourceLabel = "${w.workerName} (JioUA)",
                                keyId = kid,
                                key = k,
                                keyUrl = kUrl,
                                licenseUrl = licUrl,
                                allKeys = mergedKeys,
                            )
                        )
                    }
                }

                // Fallback to channel's original URL if workers returned nothing
                if (initialCleanUrl.isNotBlank() && !initialCleanUrl.contains("://jiotvpl/", ignoreCase = true)) {
                    candidates.add(
                        CandidateStream(
                            url = initialCleanUrl,
                            annotatedUrl = channel.url,
                            cookie = initialCookie,
                            userAgent = initialUa.ifBlank { StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT },
                            referer = initialReferer,
                            origin = initialOrigin,
                            provider = ResolverProvider.JIO,
                            sourceLabel = "Jio Direct",
                            keyId = initialKeyId,
                            key = initialKey,
                            keyUrl = channel.keyUrl,
                            licenseUrl = initialLicenseUrl,
                            allKeys = channel.allKeys,
                        )
                    )
                }
            }

            isSunNxt -> {
                onStatus("Preparing SunNXT stream…")
                val annotated = if (initialCleanUrl.lowercase().contains(".mpd") &&
                    initialKeyId.isNotBlank() &&
                    initialKey.isNotBlank()
                ) {
                    "$initialCleanUrl?|drmScheme=clearkey&drmLicense=$initialKeyId:$initialKey"
                } else {
                    channel.url
                }

                val uaProfiles = listOf(
                    initialUa.ifBlank { StreamOkHttpFactory.SUNNXT_USER_AGENT },
                    StreamOkHttpFactory.DESKTOP_CHROME_USER_AGENT,
                    StreamOkHttpFactory.TIVIMATE_USER_AGENT,
                ).distinct()

                for (ua in uaProfiles) {
                    candidates.add(
                        CandidateStream(
                            url = initialCleanUrl,
                            annotatedUrl = annotated,
                            cookie = initialCookie,
                            userAgent = ua,
                            referer = initialReferer.ifBlank { StreamOkHttpFactory.SUNNXT_REFERER },
                            origin = initialOrigin.ifBlank { StreamOkHttpFactory.SUNNXT_ORIGIN },
                            provider = ResolverProvider.SUNNXT,
                            sourceLabel = "SunNXT Direct",
                            keyId = initialKeyId,
                            key = initialKey,
                            keyUrl = channel.keyUrl,
                            licenseUrl = initialLicenseUrl,
                            allKeys = channel.allKeys,
                        )
                    )
                }
            }

            else -> {
                onStatus("Resolving stream & tokens…")
                var resolvedUrl = initialCleanUrl
                var activeCookie = initialCookie
                var provider = ResolverProvider.GENERIC
                var sourceLabel = "Direct Stream"

                val lowerResolved = resolvedUrl.lowercase()
                val shouldResolveRedirect = lowerResolved.contains(".mpd") ||
                    lowerResolved.contains("workers.dev") ||
                    lowerResolved.contains("/mpd/")

                if (shouldResolveRedirect && resolvedUrl.startsWith("http", ignoreCase = true)) {
                    val redirectResult = walkRedirectsAndCookies(
                        initialUrl = resolvedUrl,
                        existingCookie = activeCookie,
                        userAgent = initialUa.ifBlank { StreamOkHttpFactory.TIVIMATE_USER_AGENT },
                        referer = initialReferer,
                        origin = initialOrigin,
                    )
                    if (redirectResult.finalUrl.isNotBlank()) {
                        resolvedUrl = redirectResult.finalUrl
                    }
                    if (redirectResult.cookie.isNotBlank()) {
                        activeCookie = ClearKeyDrmHelper.normalizeCookie(redirectResult.cookie)
                    }
                    val lowerFinal = resolvedUrl.lowercase()
                    if (lowerFinal.contains("jio.com") || lowerFinal.contains("jiotv")) {
                        provider = ResolverProvider.JIO
                    } else if (lowerFinal.contains("sunnxt.com")) {
                        provider = ResolverProvider.SUNNXT
                    }
                    sourceLabel = "Redirect Resolved"
                }

                if (activeCookie.isBlank()) {
                    activeCookie = ClearKeyDrmHelper.extractHdneaToken(resolvedUrl)
                }

                // Candidate 1: Spec default (TiviMate/5.1.0 or provider/channel UA)
                candidates.add(
                    CandidateStream(
                        url = resolvedUrl,
                        annotatedUrl = resolvedUrl,
                        cookie = activeCookie,
                        userAgent = initialUa.ifBlank {
                            when (provider) {
                                ResolverProvider.JIO -> StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT
                                ResolverProvider.SUNNXT -> StreamOkHttpFactory.SUNNXT_USER_AGENT
                                ResolverProvider.GENERIC -> StreamOkHttpFactory.TIVIMATE_USER_AGENT
                            }
                        },
                        referer = initialReferer.ifBlank {
                            if (provider == ResolverProvider.SUNNXT) StreamOkHttpFactory.SUNNXT_REFERER else ""
                        },
                        origin = initialOrigin.ifBlank {
                            if (provider == ResolverProvider.SUNNXT) StreamOkHttpFactory.SUNNXT_ORIGIN else ""
                        },
                        provider = provider,
                        sourceLabel = sourceLabel,
                        keyId = initialKeyId,
                        key = initialKey,
                        keyUrl = channel.keyUrl,
                        licenseUrl = initialLicenseUrl,
                        allKeys = channel.allKeys,
                    )
                )

                // Candidate 2: Chrome Pixel 9 UA fallback
                val hostOrigin = extractOrigin(resolvedUrl)
                candidates.add(
                    CandidateStream(
                        url = appendHdneaIfMissing(resolvedUrl, activeCookie),
                        annotatedUrl = resolvedUrl,
                        cookie = activeCookie,
                        userAgent = StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT,
                        referer = initialReferer.ifBlank { if (hostOrigin.isNotBlank()) "$hostOrigin/" else "" },
                        origin = initialOrigin.ifBlank { hostOrigin },
                        provider = provider,
                        sourceLabel = "$sourceLabel (Browser)",
                        keyId = initialKeyId,
                        key = initialKey,
                        keyUrl = channel.keyUrl,
                        licenseUrl = initialLicenseUrl,
                        allKeys = channel.allKeys,
                    )
                )
            }
        }

        if (candidates.isEmpty()) {
            return@withContext StreamResolutionOutcome.AccessBlocked(
                httpCode = 404,
                host = "",
                message = "No playable stream URL was found for this channel.",
            )
        }

        // Pre-flight candidates so we pick the first working 200 OK URL/header combo
        // and never hand a guaranteed-403 stream directly to ExoPlayer.
        onStatus("Verifying stream access…")
        var winningCandidate: CandidateStream? = null
        var winningPreflight: PreflightResult? = null
        var lastHttpFailureCode = 0
        var lastFailedHost = ""

        val dedupedCandidates = candidates.distinctBy {
            "${it.url}|${it.userAgent}|${it.referer}|${it.cookie}"
        }

        for (candidate in dedupedCandidates) {
            if (!candidate.url.startsWith("http", ignoreCase = true)) {
                winningCandidate = candidate
                break
            }
            val result = preflightManifest(candidate)
            if (result.httpCode in 200..299) {
                winningCandidate = candidate
                winningPreflight = result
                break
            } else if (result.networkFailed) {
                // Network hiccup (not a definitive 4xx rejection): keep as fallback if nothing returns 200
                if (winningCandidate == null) {
                    winningCandidate = candidate
                }
            } else {
                lastHttpFailureCode = result.httpCode
                lastFailedHost = candidate.url.toHttpUrlOrNull()?.host.orEmpty()
            }
        }

        // If every candidate received a definitive HTTP 403/401/404/410/451 from upstream CDN,
        // surface a clean UI error without triggering ExoPlayerImplInternal crashes.
        if (winningCandidate == null && lastHttpFailureCode in setOf(401, 403, 404, 410, 451)) {
            val message = when (lastHttpFailureCode) {
                403 -> buildString {
                    append("Stream rejected by server (HTTP 403 Forbidden).")
                    if (lastFailedHost.isNotBlank()) append(" Host: $lastFailedHost.")
                    append(" This channel may be geo-restricted to India or its token is currently blocked on this network.")
                }
                401 -> "Stream session unauthorized (HTTP 401). Tap Retry to request a fresh token."
                451 -> "Stream unavailable in this region (HTTP 451)."
                else -> "Stream is currently offline (HTTP $lastHttpFailureCode)."
            }
            return@withContext StreamResolutionOutcome.AccessBlocked(
                httpCode = lastHttpFailureCode,
                host = lastFailedHost,
                message = message,
            )
        }

        val chosen = winningCandidate ?: dedupedCandidates.first()
        val finalUrl = winningPreflight?.finalUrl?.takeIf { it.isNotBlank() } ?: chosen.url
        val finalCookie = ClearKeyDrmHelper.normalizeCookie(
            winningPreflight?.responseCookie?.takeIf { it.isNotBlank() }
                ?: chosen.cookie
                .ifBlank { ClearKeyDrmHelper.extractHdneaToken(finalUrl) }
        )

        val finalProvider = when {
            finalUrl.lowercase().contains("jio.com") || finalUrl.lowercase().contains("jiotv") -> ResolverProvider.JIO
            finalUrl.lowercase().contains("sunnxt.com") -> ResolverProvider.SUNNXT
            else -> chosen.provider
        }

        onContextUpdated(
            StreamRequestContext(
                activeCookie = finalCookie,
                provider = finalProvider,
                customUserAgent = chosen.userAgent,
                customReferer = chosen.referer,
                customOrigin = chosen.origin,
            )
        )

        // Stage 4a: ClearKey DRM payload resolution
        var clearKeyPayload: String? = null
        if (chosen.licenseUrl.isBlank()) {
            val hasAnyKeySource = chosen.allKeys.isNotEmpty() ||
                (chosen.keyId.isNotBlank() && chosen.key.isNotBlank()) ||
                chosen.keyUrl.isNotBlank()
            if (hasAnyKeySource) {
                onStatus("Syncing ClearKey DRM…")
                clearKeyPayload = if (chosen.keyUrl.isNotBlank()) {
                    ClearKeyDrmHelper.fetchAndSyncKeys(
                        client = resolverClient,
                        keyUrl = chosen.keyUrl,
                        activeCookie = finalCookie,
                        fallbackAllKeys = chosen.allKeys,
                        fallbackKeyId = chosen.keyId,
                        fallbackKey = chosen.key,
                    )
                } else {
                    ClearKeyDrmHelper.buildClearKeyPayload(
                        allKeys = chosen.allKeys,
                        keyId = chosen.keyId,
                        key = chosen.key,
                    )
                }
            }
        }

        // Stage 4b: Stream format detection (reusing preflight result when available!)
        val mimeType = winningPreflight?.detectedMimeType
            ?: detectStreamMimeType(
                url = finalUrl,
                hasClearKey = !clearKeyPayload.isNullOrBlank() || chosen.licenseUrl.isNotBlank(),
            )

        StreamResolutionOutcome.Success(
            ResolvedStreamConfig(
                streamUrl = finalUrl,
                annotatedUrl = chosen.annotatedUrl,
                mimeType = mimeType,
                activeCookie = finalCookie,
                customUserAgent = chosen.userAgent,
                customReferer = chosen.referer,
                customOrigin = chosen.origin,
                clearKeyPayloadJson = clearKeyPayload,
                licenseUrl = chosen.licenseUrl,
                provider = finalProvider,
                requiresAutoRefresh = channel.id.isNotBlank() &&
                    (isJio || finalProvider == ResolverProvider.JIO),
                sourceLabel = chosen.sourceLabel,
            )
        )
    }

    private fun preflightManifest(candidate: CandidateStream): PreflightResult {
        return try {
            val reqBuilder = Request.Builder()
                .url(candidate.url)
                .header("User-Agent", candidate.userAgent)
                .header("Accept", "*/*")
            if (candidate.cookie.isNotBlank()) {
                reqBuilder.header("Cookie", candidate.cookie)
            }
            if (candidate.referer.isNotBlank()) {
                reqBuilder.header("Referer", candidate.referer)
            }
            if (candidate.origin.isNotBlank()) {
                reqBuilder.header("Origin", candidate.origin)
            }

            resolverClient.newCall(reqBuilder.build()).execute().use { response ->
                val code = response.code
                val finalUrl = response.request.url.toString()

                val setCookies = response.headers("Set-Cookie")
                    .map { ClearKeyDrmHelper.normalizeCookie(it) }
                    .filter { it.isNotBlank() }
                val hdneaFromSetCookie = setCookies.firstOrNull { it.contains("__hdnea__=") }.orEmpty()
                val hdneaFromUrl = ClearKeyDrmHelper.extractHdneaToken(finalUrl)
                val mergedCookie = when {
                    hdneaFromSetCookie.isNotBlank() -> hdneaFromSetCookie
                    hdneaFromUrl.isNotBlank() -> hdneaFromUrl
                    setCookies.isNotEmpty() && candidate.cookie.isBlank() -> setCookies.joinToString("; ")
                    else -> candidate.cookie
                }

                var detectedMime: String? = null
                if (code in 200..299) {
                    val contentType = response.header("Content-Type").orEmpty().lowercase()
                    detectedMime = when {
                        contentType.contains("dash+xml") || contentType.contains("mpd") -> MimeTypes.APPLICATION_MPD
                        contentType.contains("mpegurl") || contentType.contains("m3u8") -> MimeTypes.APPLICATION_M3U8
                        else -> {
                            val snippet = runCatching { response.peekBody(1024).string() }.getOrDefault("")
                            when {
                                snippet.contains("#EXTM3U", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8
                                snippet.contains("<MPD", ignoreCase = true) -> MimeTypes.APPLICATION_MPD
                                else -> null
                            }
                        }
                    }
                }

                PreflightResult(
                    httpCode = code,
                    finalUrl = finalUrl,
                    responseCookie = mergedCookie,
                    detectedMimeType = detectedMime,
                )
            }
        } catch (_: Exception) {
            PreflightResult(
                httpCode = 0,
                finalUrl = candidate.url,
                responseCookie = candidate.cookie,
                detectedMimeType = null,
                networkFailed = true,
            )
        }
    }

    private data class JioWorkerResult(
        val workerName: String,
        val mpdUrl: String,
        val readyToUseLink: String,
        val cookie: String,
        val userAgent: String,
        val referer: String,
        val origin: String,
        val keyId: String,
        val key: String,
        val keyUrl: String,
        val licenseUrl: String,
        val allKeys: Map<String, String>,
    )

    private fun fetchJioWorkersSequentially(channelId: String): List<JioWorkerResult> {
        val encodedId = URLEncoder.encode(channelId, "UTF-8")
        val endpoints = listOf(
            "Elite Worker" to "$JIO_WORKER_PRIMARY$encodedId",
            "GeoLive Worker" to "$JIO_WORKER_SECONDARY$encodedId",
        )
        val results = mutableListOf<JioWorkerResult>()

        for ((label, endpoint) in endpoints) {
            try {
                val request = Request.Builder()
                    .url(endpoint)
                    .header("Accept", "application/json, */*")
                    .header("User-Agent", StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT)
                    .build()

                resolverClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val body = response.body?.string()?.trim().orEmpty()
                    val matchedObj = extractMatchingWorkerObject(body, channelId) ?: return@use
                    val nested = matchedObj.optJSONObject("data") ?: matchedObj
                    val headersObj = nested.optJSONObject("headers") ?: matchedObj.optJSONObject("headers")
                    val drmObj = nested.optJSONObject("drm") ?: matchedObj.optJSONObject("drm")

                    val mpdUrl = nested.optFirstString("mpd_url", "channel_url", "mpd", "stream_url", "playUrl", "url")
                        .ifBlank { matchedObj.optFirstString("mpd_url", "channel_url", "mpd", "stream_url", "playUrl", "url") }
                    val readyLink = nested.optFirstString("ready_to_use_link", "link")
                        .ifBlank { matchedObj.optFirstString("ready_to_use_link", "link") }

                    val rawCookie = nested.optFirstString("cookie", "Cookie", "cookies", "hdnea", "token")
                        .ifBlank { matchedObj.optFirstString("cookie", "Cookie", "cookies", "hdnea") }
                        .ifBlank { headersObj?.optFirstString("Cookie", "cookie").orEmpty() }
                    val cookie = ClearKeyDrmHelper.normalizeCookie(rawCookie)

                    val ua = nested.optFirstString("user_agent", "userAgent", "User-Agent")
                        .ifBlank { headersObj?.optFirstString("User-Agent", "user-agent", "userAgent").orEmpty() }
                    val referer = nested.optFirstString("referer", "Referer")
                        .ifBlank { headersObj?.optFirstString("Referer", "referer").orEmpty() }
                    val origin = nested.optFirstString("origin", "Origin")
                        .ifBlank { headersObj?.optFirstString("Origin", "origin").orEmpty() }

                    val rawKeyId = nested.optFirstString("keyId", "key_id", "kid")
                        .ifBlank { drmObj?.optFirstString("keyId", "key_id", "kid").orEmpty() }
                        .ifBlank { matchedObj.optFirstString("keyId", "key_id", "kid") }
                    val rawKey = nested.optFirstString("key", "k")
                        .ifBlank { drmObj?.optFirstString("key", "k").orEmpty() }
                        .ifBlank { matchedObj.optFirstString("key", "k") }
                    val keyUrl = nested.optFirstString("key_url", "keyUrl")
                        .ifBlank { matchedObj.optFirstString("key_url", "keyUrl") }
                    val licenseUrl = nested.optFirstString("license_url", "licenseUrl")
                        .ifBlank { drmObj?.optFirstString("license_url", "licenseUrl").orEmpty() }
                        .ifBlank { matchedObj.optFirstString("license_url", "licenseUrl") }

                    val allKeys = LinkedHashMap<String, String>().apply {
                        putAll(ChannelParser.extractKeysMap(matchedObj.opt("all_keys") ?: matchedObj.opt("keys") ?: matchedObj.opt("clearkey")))
                        putAll(ChannelParser.extractKeysMap(nested.opt("all_keys") ?: nested.opt("keys") ?: nested.opt("clearkey")))
                        if (drmObj != null) {
                            putAll(ChannelParser.extractKeysMap(drmObj.opt("all_keys") ?: drmObj.opt("keys")))
                        }
                        if (rawKeyId.contains(':')) {
                            putAll(ChannelParser.extractKeysMap(rawKeyId))
                        }
                    }

                    if (mpdUrl.isNotBlank() || readyLink.isNotBlank()) {
                        results.add(
                            JioWorkerResult(
                                workerName = label,
                                mpdUrl = mpdUrl,
                                readyToUseLink = readyLink,
                                cookie = cookie,
                                userAgent = ua,
                                referer = referer,
                                origin = origin,
                                keyId = if (rawKeyId.contains(':')) "" else rawKeyId,
                                key = if (rawKeyId.contains(':')) "" else rawKey,
                                keyUrl = keyUrl,
                                licenseUrl = licenseUrl,
                                allKeys = allKeys,
                            )
                        )
                        // Fast path: if primary worker returned a valid stream URL + cookie, skip downloading large secondary list
                        if (cookie.isNotBlank()) return results
                    }
                }
            } catch (_: Exception) {
                // Continue to next worker endpoint
            }
        }
        return results
    }

    private fun extractMatchingWorkerObject(body: String, channelId: String): JSONObject? {
        val cleaned = extractBalancedJson(body) ?: return null
        return when {
            cleaned.startsWith("{") -> runCatching { JSONObject(cleaned) }.getOrNull()
            cleaned.startsWith("[") -> {
                val arr = runCatching { org.json.JSONArray(cleaned) }.getOrNull() ?: return null
                if (arr.length() == 0) return null
                if (arr.length() == 1) return arr.optJSONObject(0)
                // Multi-channel worker array (e.g. geolive): find exact matching channel_id / id
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val itemId = item.optFirstString("channel_id", "id", "channelId")
                    if (itemId == channelId) return item
                }
                null
            }
            else -> null
        }
    }

    private fun extractBalancedJson(raw: String): String? {
        val trimmed = raw.trim().removePrefix("\uFEFF")
        val startIdx = trimmed.indexOfFirst { it == '[' || it == '{' }
        if (startIdx < 0) return null
        val openChar = trimmed[startIdx]
        val closeChar = if (openChar == '[') ']' else '}'
        var depth = 0
        var inString = false
        var escape = false
        for (i in startIdx until trimmed.length) {
            val c = trimmed[i]
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\' && inString) {
                escape = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == openChar) {
                    depth++
                } else if (c == closeChar) {
                    depth--
                    if (depth == 0) {
                        return trimmed.substring(startIdx, i + 1)
                    }
                }
            }
        }
        return trimmed.substring(startIdx)
    }

    private data class RedirectProbeResult(
        val finalUrl: String,
        val cookie: String,
    )

    private fun walkRedirectsAndCookies(
        initialUrl: String,
        existingCookie: String,
        userAgent: String,
        referer: String,
        origin: String,
    ): RedirectProbeResult {
        var currentUrl = initialUrl
        var accumulatedCookie = ClearKeyDrmHelper.normalizeCookie(existingCookie)

        try {
            repeat(6) {
                val lowerCurrent = currentUrl.lowercase()
                val hopUa = when {
                    lowerCurrent.contains("jio.com") || lowerCurrent.contains("jiotv") ->
                        StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT
                    lowerCurrent.contains("sunnxt.com") ->
                        StreamOkHttpFactory.SUNNXT_USER_AGENT
                    else -> userAgent
                }

                val reqBuilder = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", hopUa)
                    .header("Accept", "*/*")
                if (accumulatedCookie.isNotBlank()) {
                    reqBuilder.header("Cookie", accumulatedCookie)
                }
                if (referer.isNotBlank()) {
                    reqBuilder.header("Referer", referer)
                } else if (lowerCurrent.contains("sunnxt.com")) {
                    reqBuilder.header("Referer", StreamOkHttpFactory.SUNNXT_REFERER)
                }
                if (origin.isNotBlank()) {
                    reqBuilder.header("Origin", origin)
                } else if (lowerCurrent.contains("sunnxt.com")) {
                    reqBuilder.header("Origin", StreamOkHttpFactory.SUNNXT_ORIGIN)
                }

                noRedirectClient.newCall(reqBuilder.build()).execute().use { response ->
                    val setCookies = response.headers("Set-Cookie")
                    if (setCookies.isNotEmpty()) {
                        val hdneaHeader = setCookies
                            .map { ClearKeyDrmHelper.normalizeCookie(it) }
                            .firstOrNull { it.contains("__hdnea__=") }
                        if (!hdneaHeader.isNullOrBlank()) {
                            accumulatedCookie = hdneaHeader
                        } else {
                            val combined = setCookies
                                .map { ClearKeyDrmHelper.normalizeCookie(it) }
                                .filter { it.isNotBlank() }
                                .joinToString("; ")
                            if (combined.isNotBlank() && accumulatedCookie.isBlank()) {
                                accumulatedCookie = combined
                            }
                        }
                    }

                    val code = response.code
                    val location = response.header("Location")?.trim()
                    if (code in 300..399 && !location.isNullOrBlank()) {
                        val nextUrl = response.request.url.resolve(location)?.toString() ?: location
                        val nextHdnea = ClearKeyDrmHelper.extractHdneaToken(nextUrl)
                        if (nextHdnea.isNotBlank()) {
                            accumulatedCookie = nextHdnea
                        }
                        currentUrl = nextUrl

                        val lowerNext = nextUrl.lowercase()
                        if ((lowerNext.contains(".mpd") || lowerNext.contains(".m3u8")) &&
                            !lowerNext.contains("workers.dev")
                        ) {
                            return RedirectProbeResult(finalUrl = currentUrl, cookie = accumulatedCookie)
                        }
                    } else {
                        val finalUrl = response.request.url.toString()
                        val finalHdnea = ClearKeyDrmHelper.extractHdneaToken(finalUrl)
                        if (finalHdnea.isNotBlank()) {
                            accumulatedCookie = finalHdnea
                        }
                        return RedirectProbeResult(finalUrl = finalUrl, cookie = accumulatedCookie)
                    }
                }
            }
        } catch (_: Exception) {
            // Return best URL & cookie discovered so far
        }

        return RedirectProbeResult(finalUrl = currentUrl, cookie = accumulatedCookie)
    }

    fun detectStreamMimeType(
        url: String,
        hasClearKey: Boolean = false,
    ): String {
        val lower = url.lowercase()
        val pathOnly = lower.substringBefore('?').substringBefore('|')
        return when {
            pathOnly.endsWith(".m3u8") || lower.contains(".m3u8") -> MimeTypes.APPLICATION_M3U8
            pathOnly.endsWith(".mpd") || lower.contains(".mpd") -> MimeTypes.APPLICATION_MPD
            hasClearKey || lower.contains("/mpd/") || lower.contains("dash") -> MimeTypes.APPLICATION_MPD
            else -> MimeTypes.APPLICATION_M3U8
        }
    }

    private fun appendHdneaIfMissing(url: String, cookie: String): String {
        if (url.isBlank() || cookie.isBlank()) return url
        if (url.contains("__hdnea__=")) return url
        val hdnea = ClearKeyDrmHelper.extractHdneaToken(cookie)
        if (hdnea.isBlank()) return url
        val sep = if (url.contains('?')) '&' else '?'
        return "$url$sep$hdnea"
    }

    private fun extractOrigin(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return ""
        return "${parsed.scheme}://${parsed.host}"
    }

    companion object {
        const val JIO_WORKER_PRIMARY = "https://eliteapiyash.streamxlive.workers.dev/?id="
        const val JIO_WORKER_SECONDARY = "https://geolive.streamxlive.workers.dev/?id="
        const val JIO_AUTO_REFRESH_INTERVAL_MS = 360_000L
    }
}
