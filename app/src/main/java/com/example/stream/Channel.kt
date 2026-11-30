package com.example.stream

import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

data class Channel(
    val id: String = "",
    val name: String = "",
    val logo: String = "",
    val cat: String = "Live TV",
    val language: String = "",
    val url: String = "",
    val keyId: String = "",
    val key: String = "",
    val keyUrl: String = "",
    val licenseUrl: String = "",
    val cookie: String = "",
    val userAgent: String = "",
    val referer: String = "",
    val origin: String = "",
    val allKeys: Map<String, String> = emptyMap(),
) {
    val stableKey: String
        get() = id.ifBlank { name.ifBlank { url } }

    fun toIntentExtras(intent: Intent): Intent = intent.apply {
        putExtra(EXTRA_URL, url)
        putExtra(EXTRA_NAME, name)
        putExtra(EXTRA_CHANNEL_ID, id)
        putExtra(EXTRA_KEY_ID, keyId)
        putExtra(EXTRA_KEY, key)
        putExtra(EXTRA_KEY_URL, keyUrl)
        putExtra(EXTRA_LOGO, logo)
        putExtra(EXTRA_CATEGORY, cat)
        putExtra(EXTRA_LANGUAGE, language)
        putExtra(EXTRA_LICENSE_URL, licenseUrl)
        putExtra(EXTRA_COOKIE, cookie)
        putExtra(EXTRA_USER_AGENT, userAgent)
        putExtra(EXTRA_REFERER, referer)
        putExtra(EXTRA_ORIGIN, origin)
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_NAME = "channel_name"
        const val EXTRA_CHANNEL_ID = "channel_id"
        const val EXTRA_KEY_ID = "keyId"
        const val EXTRA_KEY = "key"
        const val EXTRA_KEY_URL = "key_url"
        const val EXTRA_LOGO = "logo"
        const val EXTRA_CATEGORY = "cat"
        const val EXTRA_LANGUAGE = "language"
        const val EXTRA_LICENSE_URL = "license_url"
        const val EXTRA_COOKIE = "cookie"
        const val EXTRA_USER_AGENT = "user_agent"
        const val EXTRA_REFERER = "referer"
        const val EXTRA_ORIGIN = "origin"

        fun fromIntent(intent: Intent?): Channel? {
            if (intent == null) return null
            val url = intent.getStringExtra(EXTRA_URL).orEmpty().trim()
            val id = intent.getStringExtra(EXTRA_CHANNEL_ID).orEmpty().trim()
            if (url.isBlank() && id.isBlank()) return null
            val rawKeyId = intent.getStringExtra(EXTRA_KEY_ID).orEmpty().trim()
            val rawKey = intent.getStringExtra(EXTRA_KEY).orEmpty().trim()
            val parsedFromKeyId = if (rawKeyId.contains(':')) {
                ChannelParser.extractKeysMap(rawKeyId)
            } else {
                emptyMap()
            }
            return Channel(
                id = id,
                name = intent.getStringExtra(EXTRA_NAME).orEmpty().trim().ifBlank { "Live Channel" },
                logo = intent.getStringExtra(EXTRA_LOGO).orEmpty().trim(),
                cat = intent.getStringExtra(EXTRA_CATEGORY).orEmpty().trim().ifBlank { "Live TV" },
                language = intent.getStringExtra(EXTRA_LANGUAGE).orEmpty().trim(),
                url = url,
                keyId = if (parsedFromKeyId.isNotEmpty()) "" else rawKeyId,
                key = if (parsedFromKeyId.isNotEmpty()) "" else rawKey,
                keyUrl = intent.getStringExtra(EXTRA_KEY_URL).orEmpty().trim(),
                licenseUrl = intent.getStringExtra(EXTRA_LICENSE_URL).orEmpty().trim(),
                cookie = intent.getStringExtra(EXTRA_COOKIE).orEmpty().trim(),
                userAgent = intent.getStringExtra(EXTRA_USER_AGENT).orEmpty().trim(),
                referer = intent.getStringExtra(EXTRA_REFERER).orEmpty().trim(),
                origin = intent.getStringExtra(EXTRA_ORIGIN).orEmpty().trim(),
                allKeys = parsedFromKeyId,
            )
        }
    }
}

object ChannelParser {
    fun parseChannelList(rawJson: String): List<Channel> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()

        val jsonArray: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val root = JSONObject(trimmed)
                root.optJSONArray("channels")
                    ?: root.optJSONArray("data")
                    ?: root.optJSONArray("list")
                    ?: return emptyList()
            }
            else -> return emptyList()
        }

        val result = ArrayList<Channel>(jsonArray.length())
        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.optJSONObject(i) ?: continue
            val url = obj.optFirstString("channel_url", "url", "stream_url", "mpd_url", "link")
            val id = obj.optFirstString("channel_id", "id", "channelId")
            if (url.isBlank() && id.isBlank()) continue
            val name = obj.optFirstString("channel_name", "name", "title")
                .ifBlank { "Channel ${i + 1}" }
            val headersObj = obj.optJSONObject("headers")
            val rawKeyId = obj.optFirstString("keyId", "key_id", "kid")
            val rawKey = obj.optFirstString("key", "k")

            val allKeys = LinkedHashMap<String, String>()
            allKeys.putAll(extractKeysMap(obj.opt("all_keys") ?: obj.opt("keys") ?: obj.opt("clearkey")))
            if (rawKeyId.contains(':')) {
                allKeys.putAll(extractKeysMap(rawKeyId))
            }

            result.add(
                Channel(
                    id = id,
                    name = name,
                    logo = obj.optFirstString("channel_logo", "logo", "icon", "img"),
                    cat = obj.optFirstString("channel_genre", "cat", "category", "group")
                        .ifBlank { "Live TV" },
                    language = obj.optFirstString("language", "lang"),
                    url = url,
                    keyId = if (rawKeyId.contains(':')) "" else rawKeyId,
                    key = if (rawKeyId.contains(':')) "" else rawKey,
                    keyUrl = obj.optFirstString("key_url", "keyUrl"),
                    licenseUrl = obj.optFirstString("license_url", "licenseUrl"),
                    cookie = obj.optFirstString("cookie", "Cookie")
                        .ifBlank { headersObj?.optFirstString("Cookie", "cookie").orEmpty() },
                    userAgent = obj.optFirstString("user_agent", "userAgent", "ua", "User-Agent")
                        .ifBlank { headersObj?.optFirstString("User-Agent", "user-agent", "userAgent").orEmpty() },
                    referer = obj.optFirstString("referer", "Referer", "referrer")
                        .ifBlank { headersObj?.optFirstString("Referer", "referer", "referrer").orEmpty() },
                    origin = obj.optFirstString("origin", "Origin")
                        .ifBlank { headersObj?.optFirstString("Origin", "origin").orEmpty() },
                    allKeys = allKeys,
                )
            )
        }
        return result
    }

    /**
     * Parses ClearKey pairs from JSONObject, JSONArray, or comma/newline/semicolon-separated "kid:key" strings.
     */
    fun extractKeysMap(raw: Any?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        when (raw) {
            is JSONObject -> {
                val iter = raw.keys()
                while (iter.hasNext()) {
                    val k = iter.next().trim()
                    val v = raw.optString(k, "").trim()
                    if (k.isNotEmpty() && v.isNotEmpty() &&
                        !k.equals("type", ignoreCase = true) &&
                        !k.equals("kty", ignoreCase = true)
                    ) {
                        out[k] = v
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until raw.length()) {
                    when (val item = raw.opt(i)) {
                        is String -> parseDelimitedPairs(item, out)
                        is JSONObject -> {
                            val kid = item.optFirstString("kid", "keyId", "key_id")
                            val key = item.optFirstString("key", "k")
                            if (kid.isNotEmpty() && key.isNotEmpty()) out[kid] = key
                        }
                    }
                }
            }
            is String -> parseDelimitedPairs(raw, out)
        }
        return out
    }

    private fun parseDelimitedPairs(text: String, target: MutableMap<String, String>) {
        text.split(',', '\n', '\r', ';').forEach { token ->
            val trimmed = token.trim()
            if (trimmed.isEmpty()) return@forEach
            val idx = trimmed.indexOf(':')
            if (idx > 0 && idx < trimmed.length - 1) {
                val kid = trimmed.substring(0, idx).trim()
                val key = trimmed.substring(idx + 1).trim()
                if (kid.isNotEmpty() && key.isNotEmpty()) {
                    target[kid] = key
                }
            }
        }
    }
}

internal fun JSONObject.optFirstString(vararg keys: String): String {
    for (k in keys) {
        if (has(k) && !isNull(k)) {
            val v = opt(k)?.toString()?.trim().orEmpty()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                return v
            }
        }
    }
    return ""
}
