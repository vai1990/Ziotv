package com.example.stream

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class StreamRequestContext(
    val activeCookie: String = "",
    val provider: ResolverProvider = ResolverProvider.GENERIC,
    val customUserAgent: String = "",
    val customReferer: String = "",
    val customOrigin: String = "",
)

/**
 * In-memory per-session CookieJar so Set-Cookie responses from redirects or manifests
 * are automatically sent on subsequent DASH/HLS segment fetches.
 */
class SessionCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val hostKey = url.host.lowercase()
        val list = store.getOrPut(hostKey) { mutableListOf() }
        synchronized(list) {
            cookies.forEach { incoming ->
                list.removeAll { it.name == incoming.name && it.path == incoming.path }
                if (incoming.expiresAt > System.currentTimeMillis()) {
                    list.add(incoming)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val result = mutableListOf<Cookie>()
        store.values.forEach { list ->
            synchronized(list) {
                list.removeAll { it.expiresAt <= now }
                list.forEach { cookie ->
                    if (cookie.matches(url)) {
                        result.add(cookie)
                    }
                }
            }
        }
        return result
    }

    fun clear() {
        store.clear()
    }
}

object StreamOkHttpFactory {

    const val CHROME_PIXEL9_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"

    const val DESKTOP_CHROME_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val JIOTV_PLAYTV_USER_AGENT =
        "plaYtv/7.1.5 (Linux;Android 14) ExoPlayerLib/2.11.6"

    const val SUNNXT_USER_AGENT =
        "SunNXT/1.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

    const val SUNNXT_REFERER = "https://www.sunnxt.com/"
    const val SUNNXT_ORIGIN = "https://www.sunnxt.com"

    const val TIVIMATE_USER_AGENT = "TiviMate/5.1.0 (Linux; Android 11)"

    fun createResolverClient(followRedirects: Boolean = true): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(followRedirects)
            .followSslRedirects(followRedirects)
            .retryOnConnectionFailure(true)
        LegacyTlsHelper.configureBuilder(builder, includeResilientDns = true)
        return builder.build()
    }

    fun createPlaybackClient(
        cookieJar: SessionCookieJar,
        contextProvider: () -> StreamRequestContext,
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .cookieJar(cookieJar)
            .addInterceptor(DynamicStreamHeaderInterceptor(contextProvider))
        LegacyTlsHelper.configureBuilder(builder, includeResilientDns = true)
        return builder.build()
    }

    private class DynamicStreamHeaderInterceptor(
        private val contextProvider: () -> StreamRequestContext,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            val url = original.url.toString()
            val lowerUrl = url.lowercase()
            val ctx = contextProvider()
            val normalizedCookie = ClearKeyDrmHelper.normalizeCookie(ctx.activeCookie)

            val builder = original.newBuilder()

            val isJio = lowerUrl.contains("jio.com") ||
                lowerUrl.contains("jiotv") ||
                ctx.provider == ResolverProvider.JIO
            val isSunNxt = lowerUrl.contains("sunnxt.com") ||
                ctx.provider == ResolverProvider.SUNNXT

            val resolvedUa = when {
                ctx.customUserAgent.isNotBlank() -> ctx.customUserAgent
                isJio -> CHROME_PIXEL9_USER_AGENT
                isSunNxt -> SUNNXT_USER_AGENT
                else -> TIVIMATE_USER_AGENT
            }
            builder.header("User-Agent", resolvedUa)

            when {
                ctx.customReferer.isNotBlank() -> {
                    builder.header("Referer", ctx.customReferer)
                    if (ctx.customOrigin.isNotBlank()) {
                        builder.header("Origin", ctx.customOrigin)
                    }
                }
                isSunNxt -> {
                    builder.header("Referer", SUNNXT_REFERER)
                    builder.header("Origin", SUNNXT_ORIGIN)
                }
                ctx.customOrigin.isNotBlank() -> {
                    builder.header("Origin", ctx.customOrigin)
                }
            }

            if (normalizedCookie.isNotEmpty()) {
                val existing = original.header("Cookie").orEmpty().trim()
                val mergedCookie = when {
                    existing.isEmpty() -> normalizedCookie
                    existing.contains(normalizedCookie) -> existing
                    else -> "$existing; $normalizedCookie"
                }
                builder.header("Cookie", mergedCookie)
            }

            if (original.header("Accept").isNullOrBlank()) {
                builder.header("Accept", "*/*")
            }

            return chain.proceed(builder.build())
        }
    }
}
