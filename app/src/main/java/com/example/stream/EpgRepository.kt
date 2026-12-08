package com.example.stream

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class EpgProgram(
    val channelId: String,
    val title: String,
    val description: String,
    val category: String,
    val posterUrl: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("channelId", channelId)
        .put("title", title)
        .put("description", description)
        .put("category", category)
        .put("poster", posterUrl)
        .put("startMs", startEpochMs)
        .put("endMs", endEpochMs)
        .put("startLabel", formatClockTime(startEpochMs))
        .put("endLabel", formatClockTime(endEpochMs))

    companion object {
        fun formatClockTime(epochMs: Long): String {
            if (epochMs <= 0L) return ""
            val fmt = SimpleDateFormat("hh:mm a", Locale.US)
            fmt.timeZone = TimeZone.getDefault()
            return fmt.format(Date(epochMs))
        }
    }
}

/**
 * Real Electronic Program Guide (EPG) repository for JioTV & Indian TV channels.
 *
 * Strategy:
 * 1. Official JioTV JSON EPG API (`jiotvapi.cdn.jio.com/apis/v1.3/getepg/get`) for
 *    real-time, per-channel schedules (Yesterday / Today / Tomorrow) on Indian networks.
 * 2. Bulk XMLTV JioTV EPG (`avkb.short.gy/jioepg.xml.gz`) stream-parsed with XmlPullParser
 *    and cached locally so Now Playing / Up Next badges populate across all channels at once
 *    and act as an automatic fallback whenever Jio's direct EPG API is geo-restricted.
 */
class EpgRepository(context: Context) {

    private val appContext = context.applicationContext

    private val ipv4FirstDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = Dns.SYSTEM.lookup(hostname)
            val v4 = all.filterIsInstance<Inet4Address>()
            val v6 = all.filterNot { it is Inet4Address }
            return if (v4.isNotEmpty()) v4 + v6 else all
        }
    }

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(ipv4FirstDns)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Ensures the bulk XMLTV guide is downloaded (cached for 3 hours on disk) and indexed in memory.
     */
    suspend fun ensureBulkEpgLoaded(forceRefresh: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!forceRefresh && bulkIndex.isNotEmpty() && (now - bulkLoadedAtMs) < MEMORY_TTL_MS) {
            return@withContext true
        }
        bulkMutex.withLock {
            val recheckNow = System.currentTimeMillis()
            if (!forceRefresh && bulkIndex.isNotEmpty() && (recheckNow - bulkLoadedAtMs) < MEMORY_TTL_MS) {
                return@withLock true
            }

            val cacheFile = File(appContext.cacheDir, BULK_CACHE_FILENAME)
            val needsDownload = forceRefresh ||
                !cacheFile.exists() ||
                cacheFile.length() < 10_000L ||
                (recheckNow - cacheFile.lastModified()) > DISK_TTL_MS

            if (needsDownload) {
                downloadBulkXmltv(cacheFile)
            }

            if (cacheFile.exists() && cacheFile.length() > 10_000L) {
                val parsed = runCatching { parseXmltvGzip(cacheFile) }.getOrNull()
                if (!parsed.isNullOrEmpty()) {
                    bulkIndex.clear()
                    bulkIndex.putAll(parsed)
                    bulkLoadedAtMs = System.currentTimeMillis()
                    return@withLock true
                }
            }
            return@withLock bulkIndex.isNotEmpty()
        }
    }

    /**
     * Returns a compact JSON object mapping channelId -> current & next program info
     * for fast rendering across the entire JioTV channel grid and TV Guide.
     */
    suspend fun buildNowNextSummaryJson(forceRefresh: Boolean = false): String = withContext(Dispatchers.IO) {
        ensureBulkEpgLoaded(forceRefresh)
        val now = System.currentTimeMillis()
        val root = JSONObject()

        // Include direct per-channel fetched programs first (highest freshness)
        val allChannelIds = LinkedHashSet<String>()
        allChannelIds.addAll(bulkIndex.keys)
        directCache.keys.forEach { key ->
            val chId = key.substringBefore(':')
            if (chId.isNotEmpty()) allChannelIds.add(chId)
        }

        for (chId in allChannelIds) {
            val directToday = directCache["$chId:0"]?.takeIf { (now - it.fetchedAtMs) < DIRECT_TTL_MS }?.programs
            val list = if (!directToday.isNullOrEmpty()) directToday else bulkIndex[chId]
            if (list.isNullOrEmpty()) continue

            val (current, next) = pickCurrentAndNext(list, now)
            if (current != null) {
                val entry = JSONObject()
                    .put("title", current.title)
                    .put("desc", current.description)
                    .put("cat", current.category)
                    .put("poster", current.posterUrl)
                    .put("startMs", current.startEpochMs)
                    .put("endMs", current.endEpochMs)
                    .put("start", EpgProgram.formatClockTime(current.startEpochMs))
                    .put("end", EpgProgram.formatClockTime(current.endEpochMs))
                if (next != null) {
                    entry.put("nextTitle", next.title)
                    entry.put("nextStart", EpgProgram.formatClockTime(next.startEpochMs))
                }
                root.put(chId, entry)
            }
        }
        root.toString()
    }

    /**
     * Fetches the full day schedule for a specific channelId & dayOffset (-1, 0, +1).
     * Tries the official JioTV JSON EPG API first, then falls back cleanly to the bulk XMLTV guide.
     */
    suspend fun fetchChannelScheduleJson(
        channelId: String,
        dayOffset: Int = 0,
    ): String = withContext(Dispatchers.IO) {
        val cleanId = channelId.trim()
        if (cleanId.isEmpty()) {
            return@withContext JSONObject()
                .put("ok", false)
                .put("channelId", "")
                .put("offset", dayOffset)
                .put("programs", JSONArray())
                .toString()
        }

        val cacheKey = "$cleanId:$dayOffset"
        val now = System.currentTimeMillis()
        val cached = directCache[cacheKey]
        if (cached != null && (now - cached.fetchedAtMs) < DIRECT_TTL_MS) {
            return@withContext buildScheduleResponse(cleanId, dayOffset, cached.programs, cached.source)
        }

        // 1) Try official JioTV EPG API directly (real-time exact schedule on Indian IPs)
        val directPrograms = fetchOfficialJioEpg(cleanId, dayOffset)
        if (directPrograms.isNotEmpty()) {
            directCache[cacheKey] = CachedDirectEpg(directPrograms, now, "jiotv")
            return@withContext buildScheduleResponse(cleanId, dayOffset, directPrograms, "jiotv")
        }

        // 2) Fallback to bulk XMLTV EPG mirror
        ensureBulkEpgLoaded(false)
        val bulkList = bulkIndex[cleanId].orEmpty()
        val filtered = filterOrShiftBulkForDay(bulkList, dayOffset, now)
        if (filtered.isNotEmpty()) {
            directCache[cacheKey] = CachedDirectEpg(filtered, now, "xmltv")
            return@withContext buildScheduleResponse(cleanId, dayOffset, filtered, "xmltv")
        }

        JSONObject()
            .put("ok", true)
            .put("channelId", cleanId)
            .put("offset", dayOffset)
            .put("source", "none")
            .put("programs", JSONArray())
            .toString()
    }

    private fun buildScheduleResponse(
        channelId: String,
        dayOffset: Int,
        programs: List<EpgProgram>,
        source: String,
    ): String {
        val arr = JSONArray()
        programs.forEach { arr.put(it.toJson()) }
        return JSONObject()
            .put("ok", true)
            .put("channelId", channelId)
            .put("offset", dayOffset)
            .put("source", source)
            .put("programs", arr)
            .toString()
    }

    private fun fetchOfficialJioEpg(channelId: String, dayOffset: Int): List<EpgProgram> {
        val url = "$JIO_EPG_API?offset=$dayOffset&channel_id=$channelId"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT)
            .build()

        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string()?.trim().orEmpty()
                if (!body.startsWith("{")) return emptyList()
                val root = JSONObject(body)
                val epgArr = root.optJSONArray("epg") ?: return emptyList()
                val list = ArrayList<EpgProgram>(epgArr.length())
                for (i in 0 until epgArr.length()) {
                    val obj = epgArr.optJSONObject(i) ?: continue
                    val title = obj.optString("showname").trim()
                    if (title.isEmpty()) continue
                    val startMs = obj.optLong("startEpoch", 0L)
                    val endMs = obj.optLong("endEpoch", 0L)
                    val rawPoster = obj.optString("episodePoster").trim()
                    val posterUrl = when {
                        rawPoster.isEmpty() -> ""
                        rawPoster.startsWith("http", ignoreCase = true) -> rawPoster
                        else -> "$JIO_SHOW_POSTER_BASE${rawPoster.trimStart('/')}"
                    }
                    list.add(
                        EpgProgram(
                            channelId = channelId,
                            title = title,
                            description = obj.optString("description").trim(),
                            category = obj.optString("showCategory").trim(),
                            posterUrl = posterUrl,
                            startEpochMs = startMs,
                            endEpochMs = endMs,
                        )
                    )
                }
                list.sortedBy { it.startEpochMs }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun downloadBulkXmltv(targetFile: File): Boolean {
        for (url in BULK_XMLTV_URLS) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT)
                    .header("Accept", "*/*")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body ?: return@use
                    val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
                    body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                            }
                        }
                    }
                    if (tmpFile.length() > 10_000L) {
                        if (targetFile.exists()) targetFile.delete()
                        tmpFile.renameTo(targetFile)
                        return true
                    } else {
                        tmpFile.delete()
                    }
                }
            } catch (_: Exception) {
                // Try next mirror
            }
        }
        return false
    }

    private fun parseXmltvGzip(gzipFile: File): Map<String, List<EpgProgram>> {
        val map = HashMap<String, MutableList<EpgProgram>>(1024)
        val xmlDateFormat = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)

        FileInputStream(gzipFile).use { fis ->
            GZIPInputStream(fis, 32 * 1024).use { gzis ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(gzis, "UTF-8")

                var inProgramme = false
                var channelId = ""
                var startMs = 0L
                var endMs = 0L
                var title = ""
                var desc = ""
                var category = ""
                var poster = ""
                var currentTag = ""

                var eventType = parser.eventType
                while (eventType != XmlPullParser.END_DOCUMENT) {
                    when (eventType) {
                        XmlPullParser.START_TAG -> {
                            val tag = parser.name
                            if (tag == "programme") {
                                inProgramme = true
                                channelId = parser.getAttributeValue(null, "channel")?.trim().orEmpty()
                                startMs = parseXmltvTime(parser.getAttributeValue(null, "start"), xmlDateFormat)
                                endMs = parseXmltvTime(parser.getAttributeValue(null, "stop"), xmlDateFormat)
                                title = ""
                                desc = ""
                                category = ""
                                poster = ""
                                currentTag = ""
                            } else if (inProgramme) {
                                currentTag = tag
                                if (tag == "icon") {
                                    poster = parser.getAttributeValue(null, "src")?.trim().orEmpty()
                                }
                            }
                        }

                        XmlPullParser.TEXT -> {
                            if (inProgramme && currentTag.isNotEmpty()) {
                                val text = parser.text.orEmpty()
                                when (currentTag) {
                                    "title" -> title += text
                                    "desc" -> desc += text
                                    "category" -> if (category.isEmpty()) category = text.trim()
                                }
                            }
                        }

                        XmlPullParser.END_TAG -> {
                            val tag = parser.name
                            if (tag == "programme" && inProgramme) {
                                val cleanTitle = title.trim()
                                if (channelId.isNotEmpty() && cleanTitle.isNotEmpty() && startMs > 0L) {
                                    val list = map.getOrPut(channelId) { ArrayList(24) }
                                    list.add(
                                        EpgProgram(
                                            channelId = channelId,
                                            title = cleanTitle,
                                            description = desc.trim(),
                                            category = category,
                                            posterUrl = poster,
                                            startEpochMs = startMs,
                                            endEpochMs = if (endMs > startMs) endMs else startMs + 1_800_000L,
                                        )
                                    )
                                }
                                inProgramme = false
                                currentTag = ""
                            } else if (inProgramme && tag == currentTag) {
                                currentTag = ""
                            }
                        }
                    }
                    eventType = parser.next()
                }
            }
        }

        map.values.forEach { it.sortBy { p -> p.startEpochMs } }
        return map
    }

    private fun parseXmltvTime(raw: String?, fmt: SimpleDateFormat): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { fmt.parse(raw.trim())?.time ?: 0L }.getOrDefault(0L)
    }

    private fun pickCurrentAndNext(
        programs: List<EpgProgram>,
        nowMs: Long,
    ): Pair<EpgProgram?, EpgProgram?> {
        if (programs.isEmpty()) return null to null

        // Exact live timestamp match first
        for (i in programs.indices) {
            val p = programs[i]
            if (p.startEpochMs <= nowMs && nowMs < p.endEpochMs) {
                return p to programs.getOrNull(i + 1)
            }
        }

        // If bulk XMLTV mirror date differs from device clock, align by time-of-day so users still see schedule context
        val targetMinOfDay = minuteOfDayLocal(nowMs)
        var bestIdx = -1
        for (i in programs.indices) {
            val p = programs[i]
            val startMin = minuteOfDayLocal(p.startEpochMs)
            val endMin = minuteOfDayLocal(p.endEpochMs).let { if (it <= startMin) it + 1440 else it }
            val probeMin = if (targetMinOfDay < startMin && endMin > 1440) targetMinOfDay + 1440 else targetMinOfDay
            if (probeMin in startMin until endMin) {
                bestIdx = i
                break
            }
        }
        if (bestIdx >= 0) {
            return programs[bestIdx] to programs.getOrNull(bestIdx + 1)
        }
        return programs.first() to programs.getOrNull(1)
    }

    private fun filterOrShiftBulkForDay(
        programs: List<EpgProgram>,
        dayOffset: Int,
        nowMs: Long,
    ): List<EpgProgram> {
        if (programs.isEmpty()) return emptyList()
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, dayOffset)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayStart = cal.timeInMillis
        val dayEnd = dayStart + 86_400_000L

        val exactDay = programs.filter { it.endEpochMs > dayStart && it.startEpochMs < dayEnd }
        if (exactDay.isNotEmpty()) return exactDay

        // Return up to 40 programs from available XMLTV feed when dates are offset
        return programs.take(40)
    }

    private fun minuteOfDayLocal(epochMs: Long): Int {
        val cal = Calendar.getInstance().apply { timeInMillis = epochMs }
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    private data class CachedDirectEpg(
        val programs: List<EpgProgram>,
        val fetchedAtMs: Long,
        val source: String,
    )

    companion object {
        private const val JIO_EPG_API = "https://jiotvapi.cdn.jio.com/apis/v1.3/getepg/get"
        private const val JIO_SHOW_POSTER_BASE = "https://jiotv.catchup.cdn.jio.com/dare_images/shows/"
        private val BULK_XMLTV_URLS = listOf(
            "https://avkb.short.gy/jioepg.xml.gz",
            "https://avkb.short.gy/epg.xml.gz",
        )
        private const val BULK_CACHE_FILENAME = "jioepg_cache.xml.gz"
        private const val MEMORY_TTL_MS = 30 * 60 * 1000L // 30 minutes
        private const val DISK_TTL_MS = 3 * 60 * 60 * 1000L // 3 hours
        private const val DIRECT_TTL_MS = 15 * 60 * 1000L // 15 minutes

        private val bulkMutex = Mutex()
        private val bulkIndex = ConcurrentHashMap<String, List<EpgProgram>>()
        @Volatile
        private var bulkLoadedAtMs: Long = 0L

        private val directCache = ConcurrentHashMap<String, CachedDirectEpg>()
    }
}
