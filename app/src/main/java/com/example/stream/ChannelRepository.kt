package com.example.stream

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class ChannelFetchResult(
    val rawJson: String?,
    val source: String, // "live", "cache", "fallback", "error"
    val errorDetail: String? = null,
)

class ChannelRepository(context: Context) {

    private val appContext = context.applicationContext.also { LegacyTlsHelper.init(it) }
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Prefers IPv4 addresses first so devices on mobile networks with broken IPv6 routes
     * to Cloudflare do not hang or time out while fetching the channel directory.
     */
    private val ipv4FirstDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = Dns.SYSTEM.lookup(hostname)
            val v4 = all.filterIsInstance<Inet4Address>()
            val v6 = all.filterNot { it is Inet4Address }
            return if (v4.isNotEmpty()) v4 + v6 else all
        }
    }

    private val client: OkHttpClient = LegacyTlsHelper.configureBuilder(
        OkHttpClient.Builder()
            .dns(ipv4FirstDns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true),
        includeResilientDns = false,
    ).build()

    private val dohLookupClient: OkHttpClient = LegacyTlsHelper.configureBuilder(
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true),
        includeResilientDns = false,
    ).build()

    /**
     * Returns immediately from SharedPreferences cache, or from the bundled real directory
     * snapshot on a fresh device install so the UI never starts blank.
     */
    fun getCachedOrSeedRawJson(): Pair<String?, String> {
        val cached = prefs.getString(CACHE_KEY, null)?.trim()
        if (!cached.isNullOrEmpty()) {
            return cached to "cache"
        }
        val seed = readBundledFallbackJson()
        if (!seed.isNullOrEmpty()) {
            return seed to "fallback"
        }
        return null to "empty"
    }

    fun fetchRawJsonWithSource(): ChannelFetchResult {
        var lastError: String? = null

        // Stage 1: Standard IPv4-first OkHttp fetch with standard Chrome mobile User-Agent
        val primary = executeFetch(client)
        if (primary.first != null) {
            saveToCache(primary.first!!)
            return ChannelFetchResult(rawJson = primary.first, source = "live")
        }
        lastError = primary.second

        // Stage 2: DNS-over-HTTPS fallback (bypasses ISP DNS blocks on api.npoint.io)
        val dohIps = resolveHostViaDoh(API_HOST)
        if (dohIps.isNotEmpty()) {
            val dohClient = client.newBuilder()
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        return if (hostname.equals(API_HOST, ignoreCase = true)) {
                            dohIps
                        } else {
                            ipv4FirstDns.lookup(hostname)
                        }
                    }
                })
                .build()
            val viaDoh = executeFetch(dohClient)
            if (viaDoh.first != null) {
                saveToCache(viaDoh.first!!)
                return ChannelFetchResult(rawJson = viaDoh.first, source = "live")
            }
            lastError = viaDoh.second ?: lastError
        }

        // Stage 3: Cached SharedPreferences JSON or bundled fallback snapshot
        val (fallbackJson, fallbackSource) = getCachedOrSeedRawJson()
        if (!fallbackJson.isNullOrEmpty()) {
            return ChannelFetchResult(
                rawJson = fallbackJson,
                source = fallbackSource,
                errorDetail = lastError,
            )
        }
        return ChannelFetchResult(rawJson = null, source = "error", errorDetail = lastError)
    }

    fun fetchRawJsonSync(): String? {
        return fetchRawJsonWithSource().rawJson
    }

    fun getCachedChannels(): List<Channel> {
        val (raw, _) = getCachedOrSeedRawJson()
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { ChannelParser.parseChannelList(raw) }.getOrDefault(emptyList())
    }

    suspend fun loadChannelListFromApi(): List<Channel> = withContext(Dispatchers.IO) {
        val raw = fetchRawJsonSync() ?: return@withContext emptyList()
        runCatching { ChannelParser.parseChannelList(raw) }.getOrDefault(emptyList())
    }

    private fun executeFetch(httpClient: OkHttpClient): Pair<String?, String?> {
        val request = Request.Builder()
            .url(CHANNEL_LIST_API)
            .header("Accept", "application/json, text/plain, */*")
            .header("User-Agent", StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT)
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string()?.trim()
                    if (!body.isNullOrEmpty() && (body.startsWith("[") || body.startsWith("{"))) {
                        body to null
                    } else {
                        null to "Empty or invalid JSON payload"
                    }
                } else {
                    null to "HTTP ${response.code}"
                }
            }
        } catch (e: Exception) {
            null to (e.javaClass.simpleName + ": " + (e.localizedMessage ?: "network error"))
        }
    }

    private fun resolveHostViaDoh(host: String): List<InetAddress> {
        val dohEndpoints = listOf(
            "https://dns.google/resolve?name=$host&type=A",
            "https://cloudflare-dns.com/dns-query?name=$host&type=A",
            "https://1.1.1.1/dns-query?name=$host&type=A",
        )
        for (url in dohEndpoints) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-json")
                    .header("User-Agent", StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT)
                    .build()
                dohLookupClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val text = resp.body?.string().orEmpty()
                    val root = JSONObject(text)
                    val answers = root.optJSONArray("Answer") ?: return@use
                    val ips = ArrayList<InetAddress>()
                    for (i in 0 until answers.length()) {
                        val item = answers.optJSONObject(i) ?: continue
                        if (item.optInt("type") == 1) { // A record (IPv4)
                            val ipStr = item.optString("data").trim()
                            if (ipStr.isNotEmpty()) {
                                runCatching { ips.add(InetAddress.getByName(ipStr)) }
                            }
                        }
                    }
                    if (ips.isNotEmpty()) return ips
                }
            } catch (_: Exception) {
                // Try next DoH resolver
            }
        }
        return emptyList()
    }

    private fun saveToCache(rawJson: String) {
        prefs.edit().putString(CACHE_KEY, rawJson).apply()
    }

    private fun readBundledFallbackJson(): String? {
        return runCatching {
            appContext.assets.open(FALLBACK_ASSET_NAME)
                .bufferedReader(StandardCharsets.UTF_8)
                .use { it.readText().trim() }
                .takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    companion object {
        const val API_HOST = "api.npoint.io"
        const val CHANNEL_LIST_API = "https://api.npoint.io/9db02feba76eb297fc65"
        private const val FALLBACK_ASSET_NAME = "channels_fallback.json"
        private const val PREFS_NAME = "plustv_prefs"
        private const val CACHE_KEY = "plustv_cache"
    }
}
