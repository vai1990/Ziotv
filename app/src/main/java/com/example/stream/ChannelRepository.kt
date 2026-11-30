package com.example.stream

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class ChannelRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun fetchRawJsonSync(): String? {
        val request = Request.Builder()
            .url(CHANNEL_LIST_API)
            .header("Accept", "application/json")
            .header("User-Agent", StreamOkHttpFactory.TIVIMATE_USER_AGENT)
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string()?.trim()
                    if (!body.isNullOrEmpty()) {
                        prefs.edit().putString(CACHE_KEY, body).apply()
                        body
                    } else {
                        prefs.getString(CACHE_KEY, null)
                    }
                } else {
                    prefs.getString(CACHE_KEY, null)
                }
            }
        } catch (_: Exception) {
            prefs.getString(CACHE_KEY, null)
        }
    }

    fun getCachedChannels(): List<Channel> {
        val cached = prefs.getString(CACHE_KEY, null) ?: return emptyList()
        return runCatching { ChannelParser.parseChannelList(cached) }.getOrDefault(emptyList())
    }

    suspend fun loadChannelListFromApi(): List<Channel> = withContext(Dispatchers.IO) {
        val raw = fetchRawJsonSync() ?: return@withContext emptyList()
        runCatching { ChannelParser.parseChannelList(raw) }.getOrDefault(emptyList())
    }

    companion object {
        const val CHANNEL_LIST_API = "https://api.npoint.io/9db02feba76eb297fc65"
        private const val PREFS_NAME = "plustv_prefs"
        private const val CACHE_KEY = "plustv_cache"
    }
}
