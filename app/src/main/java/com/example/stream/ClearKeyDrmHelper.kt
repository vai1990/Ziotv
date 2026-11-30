package com.example.stream

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

data class ParsedStreamUrl(
    val cleanUrl: String,
    val embeddedCookie: String = "",
    val embeddedUserAgent: String = "",
    val embeddedReferer: String = "",
    val embeddedOrigin: String = "",
    val embeddedKeyId: String = "",
    val embeddedKey: String = "",
    val embeddedLicenseUrl: String = "",
)

object ClearKeyDrmHelper {

    private val hexRegex = Regex("^[0-9a-fA-F]+$")
    private val cookieAttrPrefixes = setOf(
        "path", "domain", "expires", "max-age", "secure", "httponly", "samesite", "priority"
    )

    /**
     * Normalizes raw cookie strings returned by workers, Set-Cookie headers, or playlists:
     * - Strips accidental "Cookie:" prefix, quotes, newlines
     * - Strips response attributes like Path=/, Domain=..., Expires=..., HttpOnly
     * - Prefixes bare Akamai tokens ("st=...~hmac=...") with "__hdnea__="
     */
    fun normalizeCookie(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var text = raw.trim()
            .replace("\r", "")
            .replace("\n", "")
            .trim('"', '\'')

        if (text.startsWith("cookie:", ignoreCase = true)) {
            text = text.substringAfter(':').trim()
        }
        if (text.startsWith("__hdnea__%3D", ignoreCase = true) ||
            text.startsWith("__hdnea__%3d", ignoreCase = true)
        ) {
            text = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)
        }

        // Split by ';' and drop response cookie directives (Path, Domain, Expires, etc.)
        val pairs = text.split(';')
            .map { it.trim() }
            .filter { part ->
                if (part.isEmpty()) return@filter false
                val key = part.substringBefore('=').trim().lowercase()
                key !in cookieAttrPrefixes
            }

        val cleaned = pairs.joinToString("; ").trim()
        if (cleaned.isEmpty()) return ""

        // If bare Akamai token without "__hdnea__=" key, add it
        if (!cleaned.contains("__hdnea__=") &&
            (cleaned.startsWith("st=") || cleaned.startsWith("exp=")) &&
            cleaned.contains("~hmac=")
        ) {
            return "__hdnea__=$cleaned"
        }
        return cleaned
    }

    /**
     * Extracts IPTV-style appended parameters such as:
     *   https://.../stream.mpd?|drmScheme=clearkey&drmLicense=<keyId>:<key>
     *   https://.../stream.mpd|Cookie=__hdnea__=...&User-Agent=...&Referer=...
     */
    fun extractEmbeddedParams(rawUrl: String): ParsedStreamUrl {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ParsedStreamUrl("")

        var cleanUrl = trimmed
        var paramBlock = ""

        val qPipeIdx = trimmed.indexOf("?|")
        val pipeIdx = trimmed.indexOf('|')
        when {
            qPipeIdx >= 0 -> {
                cleanUrl = trimmed.substring(0, qPipeIdx)
                paramBlock = trimmed.substring(qPipeIdx + 2)
            }
            pipeIdx >= 0 -> {
                cleanUrl = trimmed.substring(0, pipeIdx)
                paramBlock = trimmed.substring(pipeIdx + 1)
            }
        }

        var cookie = ""
        var userAgent = ""
        var referer = ""
        var origin = ""
        var keyId = ""
        var key = ""
        var licenseUrl = ""

        if (paramBlock.isNotBlank()) {
            paramBlock.split("&").forEach { segment ->
                val idx = segment.indexOf('=')
                if (idx <= 0) return@forEach
                val k = segment.substring(0, idx).trim()
                val rawVal = segment.substring(idx + 1).trim()
                val v = if (rawVal.contains("%")) {
                    runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
                } else {
                    rawVal
                }
                when {
                    k.equals("Cookie", ignoreCase = true) -> {
                        if (v.isNotEmpty()) cookie = normalizeCookie(v)
                    }
                    k.equals("User-Agent", ignoreCase = true) || k.equals("UserAgent", ignoreCase = true) -> {
                        if (v.isNotEmpty()) userAgent = v
                    }
                    k.equals("Referer", ignoreCase = true) || k.equals("Referrer", ignoreCase = true) -> {
                        if (v.isNotEmpty()) referer = v
                    }
                    k.equals("Origin", ignoreCase = true) -> {
                        if (v.isNotEmpty()) origin = v
                    }
                    k.equals("drmLicense", ignoreCase = true) -> {
                        if (v.startsWith("http://", ignoreCase = true) ||
                            v.startsWith("https://", ignoreCase = true)
                        ) {
                            licenseUrl = v
                        } else if (v.contains(':')) {
                            // Keep full comma-separated list in embeddedKeyId if multiple pairs exist
                            if (v.contains(',')) {
                                keyId = v
                                key = ""
                            } else {
                                val parts = v.split(":", limit = 2)
                                keyId = parts[0].trim()
                                key = parts[1].trim()
                            }
                        }
                    }
                }
            }
        }

        if (cookie.isBlank()) {
            cookie = extractHdneaToken(cleanUrl)
        }

        return ParsedStreamUrl(
            cleanUrl = cleanUrl,
            embeddedCookie = cookie,
            embeddedUserAgent = userAgent,
            embeddedReferer = referer,
            embeddedOrigin = origin,
            embeddedKeyId = keyId,
            embeddedKey = key,
            embeddedLicenseUrl = licenseUrl,
        )
    }

    fun extractHdneaToken(url: String): String {
        val marker = "__hdnea__="
        val idx = url.indexOf(marker)
        if (idx < 0) return ""
        val after = url.substring(idx)
        val endIdx = after.indexOfFirst { it == '&' || it == '|' || it == ' ' || it == '#' }
        val token = if (endIdx > 0) after.substring(0, endIdx).trim() else after.trim()
        return normalizeCookie(token)
    }

    fun toClearKeyBase64Url(input: String): String {
        val cleaned = input.trim().replace("-", "").replace(" ", "")
        if (cleaned.isEmpty()) return ""
        return if (cleaned.length % 2 == 0 && hexRegex.matches(cleaned) && cleaned.length >= 16) {
            val bytes = ByteArray(cleaned.length / 2)
            for (i in bytes.indices) {
                val hi = Character.digit(cleaned[i * 2], 16)
                val lo = Character.digit(cleaned[i * 2 + 1], 16)
                bytes[i] = ((hi shl 4) + lo).toByte()
            }
            Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        } else {
            cleaned
                .replace('+', '-')
                .replace('/', '_')
                .trimEnd('=')
        }
    }

    fun buildClearKeyPayload(
        allKeys: Map<String, String> = emptyMap(),
        keyId: String = "",
        key: String = "",
    ): String? {
        val merged = LinkedHashMap<String, String>()
        allKeys.forEach { (kid, k) ->
            val cleanKid = kid.trim()
            val cleanKey = k.trim()
            if (cleanKid.isNotEmpty() && cleanKey.isNotEmpty()) {
                merged[cleanKid] = cleanKey
            }
        }
        if (keyId.contains(':')) {
            merged.putAll(ChannelParser.extractKeysMap(keyId))
        } else if (keyId.isNotBlank() && key.isNotBlank()) {
            merged[keyId.trim()] = key.trim()
        }
        if (merged.isEmpty()) return null

        val keysArray = JSONArray()
        merged.forEach { (kid, k) ->
            val b64Kid = toClearKeyBase64Url(kid)
            val b64Key = toClearKeyBase64Url(k)
            if (b64Kid.isNotEmpty() && b64Key.isNotEmpty()) {
                keysArray.put(
                    JSONObject().apply {
                        put("kty", "oct")
                        put("k", b64Key)
                        put("kid", b64Kid)
                    }
                )
            }
        }
        if (keysArray.length() == 0) return null

        return JSONObject().apply {
            put("keys", keysArray)
            put("type", "temporary")
        }.toString()
    }

    fun fetchAndSyncKeys(
        client: OkHttpClient,
        keyUrl: String,
        activeCookie: String,
        fallbackAllKeys: Map<String, String>,
        fallbackKeyId: String,
        fallbackKey: String,
    ): String? {
        if (keyUrl.isNotBlank()) {
            try {
                val reqBuilder = Request.Builder()
                    .url(keyUrl)
                    .header("User-Agent", StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT)
                    .header("Accept", "application/json, text/plain, */*")
                if (activeCookie.isNotBlank()) {
                    reqBuilder.header("Cookie", activeCookie)
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string()?.trim().orEmpty()
                        val parsed = parseRemoteKeyBody(body)
                        if (!parsed.isNullOrBlank()) return parsed
                    }
                }
            } catch (_: Exception) {
                // Fall back to locally available keys below
            }
        }
        return buildClearKeyPayload(
            allKeys = fallbackAllKeys,
            keyId = fallbackKeyId,
            key = fallbackKey,
        )
    }

    internal fun parseRemoteKeyBody(body: String): String? {
        if (body.isBlank()) return null

        if (body.startsWith("{")) {
            val obj = runCatching { JSONObject(body) }.getOrNull() ?: return null
            val existingKeys = obj.optJSONArray("keys")
            if (existingKeys != null && existingKeys.length() > 0) {
                val first = existingKeys.optJSONObject(0)
                if (first != null && first.has("k") && first.has("kid")) {
                    val normalized = JSONArray()
                    for (i in 0 until existingKeys.length()) {
                        val item = existingKeys.optJSONObject(i) ?: continue
                        val kid = toClearKeyBase64Url(item.optString("kid"))
                        val k = toClearKeyBase64Url(item.optString("k"))
                        if (kid.isNotEmpty() && k.isNotEmpty()) {
                            normalized.put(
                                JSONObject().apply {
                                    put("kty", item.optString("kty", "oct").ifBlank { "oct" })
                                    put("k", k)
                                    put("kid", kid)
                                }
                            )
                        }
                    }
                    if (normalized.length() > 0) {
                        return JSONObject().apply {
                            put("keys", normalized)
                            put("type", obj.optString("type", "temporary").ifBlank { "temporary" })
                        }.toString()
                    }
                }
            }

            val allKeysMap = ChannelParser.extractKeysMap(obj.opt("all_keys") ?: obj.opt("keys") ?: obj.opt("clearkey"))
            val singleKid = obj.optFirstString("keyId", "key_id", "kid")
            val singleKey = obj.optFirstString("key", "k")
            if (allKeysMap.isNotEmpty() || (singleKid.isNotBlank() && singleKey.isNotBlank())) {
                return buildClearKeyPayload(allKeysMap, singleKid, singleKey)
            }

            val directMap = ChannelParser.extractKeysMap(obj)
            if (directMap.isNotEmpty()) {
                return buildClearKeyPayload(allKeys = directMap)
            }
        }

        if (body.startsWith("[")) {
            val arr = runCatching { JSONArray(body) }.getOrNull() ?: return null
            val map = ChannelParser.extractKeysMap(arr)
            if (map.isNotEmpty()) return buildClearKeyPayload(allKeys = map)
        }

        val textMap = ChannelParser.extractKeysMap(body)
        if (textMap.isNotEmpty()) return buildClearKeyPayload(allKeys = textMap)

        return null
    }
}
