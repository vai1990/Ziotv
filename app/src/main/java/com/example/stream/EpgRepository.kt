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
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder
import java.net.UnknownHostException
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
    fun toJson(isLive: Boolean = false): JSONObject = JSONObject()
        .put("channelId", channelId)
        .put("title", title)
        .put("description", description)
        .put("category", category)
        .put("poster", posterUrl)
        .put("startMs", startEpochMs)
        .put("endMs", endEpochMs)
        .put("startLabel", formatClockTime(startEpochMs))
        .put("endLabel", formatClockTime(endEpochMs))
        .put("isLive", isLive)

    companion object {
        fun formatClockTime(epochMs: Long): String {
            if (epochMs <= 0L) return ""
            val fmt = SimpleDateFormat("hh:mm a", Locale.US)
            fmt.timeZone = TimeZone.getDefault()
            return fmt.format(Date(epochMs))
        }
    }
}

data class EpgNowNext(
    val epgId: String,
    val title: String,
    val description: String,
    val category: String,
    val posterUrl: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val startLabel: String,
    val endLabel: String,
    val nextTitle: String = "",
    val nextStartLabel: String = "",
)

/**
 * Electronic Program Guide (EPG) repository powered primarily by
 * `https://avkb.short.gy/jioepg.xml.gz` (XMLTV JioTV EPG feed).
 *
 * Features:
 * - Downloads and caches `https://avkb.short.gy/jioepg.xml.gz` on disk with IPv4-first + DoH DNS
 *   fallback and automatic GZIP/plain-XML detection.
 * - Indexes both `<channel id><display-name>` and `<programme>` elements so schedules match by
 *   channel ID, exact display name, or HD/SD-normalized channel name.
 * - Serves both bulk Now/Next summaries and per-channel Yesterday / Today / Tomorrow schedules
 *   directly from the cached XMLTV feed (instant open, zero geo-block timeouts).
 */
class EpgRepository(context: Context) {

    private val appContext = context.applicationContext.also { LegacyTlsHelper.init(it) }

    private val dohClient: OkHttpClient by lazy {
        LegacyTlsHelper.configureBuilder(
            OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS),
            includeResilientDns = false,
        ).build()
    }

    private val resilientDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            try {
                val all = Dns.SYSTEM.lookup(hostname)
                val v4 = all.filterIsInstance<Inet4Address>()
                val v6 = all.filterNot { it is Inet4Address }
                val ordered = if (v4.isNotEmpty()) v4 + v6 else all
                if (ordered.isNotEmpty()) return ordered
            } catch (_: Exception) {
                // Fall back to DoH below
            }
            val dohIps = resolveViaDoh(hostname)
            if (dohIps.isNotEmpty()) return dohIps
            throw UnknownHostException("Unable to resolve host: $hostname")
        }
    }

    private val httpClient: OkHttpClient = LegacyTlsHelper.configureBuilder(
        OkHttpClient.Builder()
            .dns(resilientDns)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true),
        includeResilientDns = false,
    ).build()

    private fun resolveViaDoh(hostname: String): List<InetAddress> {
        val encoded = URLEncoder.encode(hostname, "UTF-8")
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$encoded&type=A",
            "https://8.8.8.8/resolve?name=$encoded&type=A",
        )
        for (url in endpoints) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-json")
                    .build()
                dohClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    val answers = JSONObject(body).optJSONArray("Answer") ?: return@use
                    val list = ArrayList<InetAddress>()
                    for (i in 0 until answers.length()) {
                        val obj = answers.optJSONObject(i) ?: continue
                        if (obj.optInt("type") == 1) {
                            val ip = obj.optString("data").trim()
                            if (ip.isNotEmpty()) {
                                runCatching { InetAddress.getByName(ip) }.getOrNull()?.let { list.add(it) }
                            }
                        }
                    }
                    if (list.isNotEmpty()) return list
                }
            } catch (_: Exception) {
                // Try next DoH resolver
            }
        }
        return emptyList()
    }

    /**
     * Ensures `https://avkb.short.gy/jioepg.xml.gz` is downloaded (cached 3 hours on disk)
     * and indexed in memory.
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
                val parsed = runCatching { parseXmltvFile(cacheFile) }.getOrNull()
                if (parsed != null && parsed.programsById.isNotEmpty()) {
                    bulkIndex.clear()
                    bulkIndex.putAll(parsed.programsById)
                    nameToIdExact.clear()
                    nameToIdExact.putAll(parsed.nameToIdExact)
                    nameToIdBase.clear()
                    nameToIdBase.putAll(parsed.nameToIdBase)
                    bulkLoadedAtMs = System.currentTimeMillis()
                    lastSourceUrl = PRIMARY_EPG_URL
                    return@withLock true
                } else {
                    // Corrupt/truncated cache file: remove so next call retries cleanly
                    runCatching { cacheFile.delete() }
                }
            }
            return@withLock bulkIndex.isNotEmpty()
        }
    }

    /**
     * Builds a compact JSON map keyed by channelId AND `name:<normalized>` for fast Now/Next
     * lookup across all channels in the JioTV grid and TV Guide.
     */
    suspend fun buildNowNextSummaryJson(forceRefresh: Boolean = false): String = withContext(Dispatchers.IO) {
        ensureBulkEpgLoaded(forceRefresh)
        val now = System.currentTimeMillis()
        val root = JSONObject()

        val idToSummary = HashMap<String, JSONObject>(bulkIndex.size)
        for ((chId, list) in bulkIndex) {
            if (list.isEmpty()) continue
            val (current, next) = pickCurrentAndNext(list, now)
            if (current != null) {
                val entry = JSONObject()
                    .put("epgId", chId)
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
                idToSummary[chId] = entry
                root.put(chId, entry)
            }
        }

        // Also expose normalized channel-name lookup keys so channels with differing IDs still show EPG
        for ((normName, chId) in nameToIdExact) {
            val summary = idToSummary[chId] ?: continue
            root.put("name:$normName", summary)
        }
        for ((baseName, chId) in nameToIdBase) {
            val key = "name:$baseName"
            if (!root.has(key)) {
                val summary = idToSummary[chId] ?: continue
                root.put(key, summary)
            }
        }

        root.toString()
    }

    /**
     * Builds a typed Kotlin map of Now/Next EPG summaries keyed by channelId and `name:<normalized>`
     * so native Compose screens render live EPG with zero JSON parsing overhead.
     */
    suspend fun buildNowNextSummaryMap(forceRefresh: Boolean = false): Map<String, EpgNowNext> =
        withContext(Dispatchers.IO) {
            ensureBulkEpgLoaded(forceRefresh)
            val now = System.currentTimeMillis()
            val out = HashMap<String, EpgNowNext>(bulkIndex.size * 2)
            val idToSummary = HashMap<String, EpgNowNext>(bulkIndex.size)

            for ((chId, list) in bulkIndex) {
                if (list.isEmpty()) continue
                val (current, next) = pickCurrentAndNext(list, now)
                if (current != null) {
                    val entry = EpgNowNext(
                        epgId = chId,
                        title = current.title,
                        description = current.description,
                        category = current.category,
                        posterUrl = current.posterUrl,
                        startEpochMs = current.startEpochMs,
                        endEpochMs = current.endEpochMs,
                        startLabel = EpgProgram.formatClockTime(current.startEpochMs),
                        endLabel = EpgProgram.formatClockTime(current.endEpochMs),
                        nextTitle = next?.title.orEmpty(),
                        nextStartLabel = next?.let { EpgProgram.formatClockTime(it.startEpochMs) }.orEmpty(),
                    )
                    idToSummary[chId] = entry
                    out[chId] = entry
                }
            }

            for ((normName, chId) in nameToIdExact) {
                val summary = idToSummary[chId] ?: continue
                out["name:$normName"] = summary
            }
            for ((baseName, chId) in nameToIdBase) {
                val key = "name:$baseName"
                if (!out.containsKey(key)) {
                    val summary = idToSummary[chId] ?: continue
                    out[key] = summary
                }
            }
            out
        }

    /**
     * Fetches the typed list of programs for a channel and dayOffset (-1, 0, +1).
     */
    suspend fun fetchChannelSchedulePrograms(
        channelId: String,
        dayOffset: Int = 0,
        channelName: String = "",
    ): List<EpgProgram> = withContext(Dispatchers.IO) {
        val cleanId = channelId.trim()
        val cleanName = channelName.trim()
        ensureBulkEpgLoaded(false)

        val resolvedId = resolveEpgChannelId(cleanId, cleanName)
        val now = System.currentTimeMillis()
        if (resolvedId != null) {
            val allProgs = bulkIndex[resolvedId].orEmpty()
            val dayList = selectProgramsForDay(allProgs, dayOffset, now)
            if (dayList.isNotEmpty()) {
                return@withContext dayList
            }
        }
        if (cleanId.isNotEmpty()) {
            val fallbackDirect = fetchOfficialJioEpgFallback(cleanId, dayOffset)
            if (fallbackDirect.isNotEmpty()) {
                return@withContext fallbackDirect
            }
        }
        emptyList()
    }

    /**
     * Fetches the schedule for a specific channel & dayOffset (-1 = Yesterday, 0 = Today, +1 = Tomorrow)
     * directly from `https://avkb.short.gy/jioepg.xml.gz`, matching by channelId or channelName.
     */
    suspend fun fetchChannelScheduleJson(
        channelId: String,
        dayOffset: Int = 0,
        channelName: String = "",
    ): String = withContext(Dispatchers.IO) {
        val cleanId = channelId.trim()
        val cleanName = channelName.trim()

        ensureBulkEpgLoaded(false)

        val resolvedId = resolveEpgChannelId(cleanId, cleanName)
        val now = System.currentTimeMillis()

        if (resolvedId != null) {
            val allProgs = bulkIndex[resolvedId].orEmpty()
            val dayList = selectProgramsForDay(allProgs, dayOffset, now)
            if (dayList.isNotEmpty()) {
                val liveProgram = if (dayOffset == 0) pickCurrentAndNext(dayList, now).first else null
                return@withContext buildScheduleResponse(
                    requestKey = cleanId.ifEmpty { cleanName },
                    resolvedId = resolvedId,
                    dayOffset = dayOffset,
                    programs = dayList,
                    liveProgram = liveProgram,
                    source = "jioepg.xml.gz",
                )
            }
        }

        // Optional fallback to official JioTV API only if channel was missing from jioepg.xml.gz
        if (cleanId.isNotEmpty()) {
            val fallbackDirect = fetchOfficialJioEpgFallback(cleanId, dayOffset)
            if (fallbackDirect.isNotEmpty()) {
                val liveProgram = if (dayOffset == 0) pickCurrentAndNext(fallbackDirect, now).first else null
                return@withContext buildScheduleResponse(
                    requestKey = cleanId,
                    resolvedId = cleanId,
                    dayOffset = dayOffset,
                    programs = fallbackDirect,
                    liveProgram = liveProgram,
                    source = "jiotv",
                )
            }
        }

        JSONObject()
            .put("ok", true)
            .put("channelId", cleanId)
            .put("resolvedId", resolvedId.orEmpty())
            .put("offset", dayOffset)
            .put("source", if (bulkIndex.isEmpty()) "epg_unavailable" else "not_found")
            .put("epgUrl", PRIMARY_EPG_URL)
            .put("programs", JSONArray())
            .toString()
    }

    private fun resolveEpgChannelId(channelId: String, channelName: String): String? {
        if (channelId.isNotEmpty() && !bulkIndex[channelId].isNullOrEmpty()) {
            return channelId
        }
        val numericOnly = channelId.filter { it.isDigit() }
        if (numericOnly.isNotEmpty() && !bulkIndex[numericOnly].isNullOrEmpty()) {
            return numericOnly
        }
        if (channelName.isNotEmpty()) {
            val exactKey = normalizeChannelName(channelName)
            nameToIdExact[exactKey]?.let { matchedId ->
                if (!bulkIndex[matchedId].isNullOrEmpty()) return matchedId
            }
            val baseKey = normalizeBaseChannelName(channelName)
            nameToIdBase[baseKey]?.let { matchedId ->
                if (!bulkIndex[matchedId].isNullOrEmpty()) return matchedId
            }
        }
        return null
    }

    private fun buildScheduleResponse(
        requestKey: String,
        resolvedId: String,
        dayOffset: Int,
        programs: List<EpgProgram>,
        liveProgram: EpgProgram?,
        source: String,
    ): String {
        val arr = JSONArray()
        programs.forEach { prog ->
            val isLive = liveProgram != null &&
                prog.startEpochMs == liveProgram.startEpochMs &&
                prog.title == liveProgram.title
            arr.put(prog.toJson(isLive = isLive))
        }
        return JSONObject()
            .put("ok", true)
            .put("channelId", requestKey)
            .put("resolvedId", resolvedId)
            .put("offset", dayOffset)
            .put("source", source)
            .put("epgUrl", PRIMARY_EPG_URL)
            .put("programs", arr)
            .toString()
    }

    private fun downloadBulkXmltv(targetFile: File): Boolean {
        for (url in BULK_XMLTV_URLS) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", StreamOkHttpFactory.CHROME_PIXEL9_USER_AGENT)
                    .header("Accept", "*/*")
                    // Prevent transparent double-decompression so GZIP bytes remain intact
                    .header("Accept-Encoding", "identity")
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
                        if (!tmpFile.renameTo(targetFile)) {
                            tmpFile.copyTo(targetFile, overwrite = true)
                            tmpFile.delete()
                        }
                        return true
                    } else {
                        tmpFile.delete()
                    }
                }
            } catch (_: Exception) {
                // Try next mirror URL
            }
        }
        return false
    }

    private data class ParsedXmltvData(
        val programsById: Map<String, List<EpgProgram>>,
        val nameToIdExact: Map<String, String>,
        val nameToIdBase: Map<String, String>,
    )

    private fun parseXmltvFile(file: File): ParsedXmltvData {
        val programsMap = HashMap<String, MutableList<EpgProgram>>(1200)
        val exactNames = HashMap<String, String>(1200)
        val baseNames = HashMap<String, String>(1200)

        // Inspect first 2 bytes for GZIP magic header (0x1F 0x8B) so both .xml.gz and plain .xml work
        FileInputStream(file).use { fis ->
            val buffered = BufferedInputStream(fis, 32 * 1024)
            buffered.mark(4)
            val b0 = buffered.read()
            val b1 = buffered.read()
            buffered.reset()
            val isGzip = (b0 == 0x1F && b1 == 0x8B)

            val xmlStream: InputStream = if (isGzip) {
                GZIPInputStream(buffered, 32 * 1024)
            } else {
                buffered
            }

            xmlStream.use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")

                var inChannel = false
                var channelMetaId = ""
                var channelDisplayName = ""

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
                            if (tag == "channel") {
                                inChannel = true
                                channelMetaId = parser.getAttributeValue(null, "id")?.trim().orEmpty()
                                channelDisplayName = ""
                                currentTag = ""
                            } else if (tag == "programme") {
                                inProgramme = true
                                channelId = parser.getAttributeValue(null, "channel")?.trim().orEmpty()
                                startMs = parseXmltvTimeFast(parser.getAttributeValue(null, "start"))
                                endMs = parseXmltvTimeFast(parser.getAttributeValue(null, "stop"))
                                title = ""
                                desc = ""
                                category = ""
                                poster = ""
                                currentTag = ""
                            } else if (inChannel) {
                                currentTag = tag
                            } else if (inProgramme) {
                                currentTag = tag
                                if (tag == "icon") {
                                    poster = parser.getAttributeValue(null, "src")?.trim().orEmpty()
                                }
                            }
                        }

                        XmlPullParser.TEXT -> {
                            if (inChannel && currentTag == "display-name") {
                                channelDisplayName += parser.text.orEmpty()
                            } else if (inProgramme && currentTag.isNotEmpty()) {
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
                            if (tag == "channel" && inChannel) {
                                val cleanName = channelDisplayName.trim()
                                if (channelMetaId.isNotEmpty() && cleanName.isNotEmpty()) {
                                    val exactKey = normalizeChannelName(cleanName)
                                    if (exactKey.isNotEmpty() && !exactNames.containsKey(exactKey)) {
                                        exactNames[exactKey] = channelMetaId
                                    }
                                    val baseKey = normalizeBaseChannelName(cleanName)
                                    if (baseKey.isNotEmpty() && !baseNames.containsKey(baseKey)) {
                                        baseNames[baseKey] = channelMetaId
                                    }
                                }
                                inChannel = false
                                currentTag = ""
                            } else if (tag == "programme" && inProgramme) {
                                val cleanTitle = title.trim()
                                if (channelId.isNotEmpty() && cleanTitle.isNotEmpty() && startMs > 0L) {
                                    val list = programsMap.getOrPut(channelId) { ArrayList(32) }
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
                            } else if ((inProgramme || inChannel) && tag == currentTag) {
                                currentTag = ""
                            }
                        }
                    }
                    eventType = parser.next()
                }
            }
        }

        programsMap.values.forEach { it.sortBy { p -> p.startEpochMs } }
        return ParsedXmltvData(programsMap, exactNames, baseNames)
    }

    /**
     * Fast, allocation-minimal XMLTV timestamp parser supporting formats like
     * `20261123183000 +0000`, `20261123183000 +0530`, or `20261123183000`.
     */
    private fun parseXmltvTimeFast(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val s = raw.trim()
        if (s.length < 14) return 0L
        return try {
            val year = s.substring(0, 4).toInt()
            val month = s.substring(4, 6).toInt() - 1
            val day = s.substring(6, 8).toInt()
            val hour = s.substring(8, 10).toInt()
            val minute = s.substring(10, 12).toInt()
            val second = s.substring(12, 14).toInt()

            var offsetMillis = 0L
            val tzPart = s.substring(14).trim()
            if (tzPart.length >= 5 && (tzPart[0] == '+' || tzPart[0] == '-')) {
                val sign = if (tzPart[0] == '-') -1 else 1
                val tzH = tzPart.substring(1, 3).toInt()
                val tzM = tzPart.substring(3, 5).toInt()
                offsetMillis = sign * ((tzH * 60L) + tzM) * 60_000L
            }

            val cal = utcCalendarThreadLocal.get() ?: Calendar.getInstance(TimeZone.getTimeZone("UTC")).also {
                utcCalendarThreadLocal.set(it)
            }
            cal.clear()
            cal.set(year, month, day, hour, minute, second)
            cal.timeInMillis - offsetMillis
        } catch (_: Exception) {
            0L
        }
    }

    private fun pickCurrentAndNext(
        programs: List<EpgProgram>,
        nowMs: Long,
    ): Pair<EpgProgram?, EpgProgram?> {
        if (programs.isEmpty()) return null to null

        // 1. Exact live timestamp match
        for (i in programs.indices) {
            val p = programs[i]
            if (p.startEpochMs <= nowMs && nowMs < p.endEpochMs) {
                return p to programs.getOrNull(i + 1)
            }
        }

        // 2. Align by local time-of-day when XMLTV snapshot date differs from device date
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

    private fun selectProgramsForDay(
        programs: List<EpgProgram>,
        dayOffset: Int,
        nowMs: Long,
    ): List<EpgProgram> {
        if (programs.isEmpty()) return emptyList()

        // 1. Try exact local calendar day match first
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

        // 2. Group available programs in XMLTV by their local calendar day so Yesterday / Today / Tomorrow
        //    tabs always display meaningful schedule data from jioepg.xml.gz
        val byLocalDay = LinkedHashMap<String, MutableList<EpgProgram>>()
        val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getDefault() }
        for (p in programs) {
            val key = dayFmt.format(Date(p.startEpochMs))
            byLocalDay.getOrPut(key) { ArrayList() }.add(p)
        }
        val dayBuckets = byLocalDay.values.toList()
        if (dayBuckets.isEmpty()) return programs.take(50)

        return when {
            dayOffset < 0 -> dayBuckets.first()
            dayOffset > 0 -> dayBuckets.last()
            else -> {
                // Today: prefer the bucket with the most complete 24-hour schedule
                dayBuckets.maxByOrNull { it.size } ?: dayBuckets.first()
            }
        }
    }

    private fun fetchOfficialJioEpgFallback(channelId: String, dayOffset: Int): List<EpgProgram> {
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

    private fun minuteOfDayLocal(epochMs: Long): Int {
        val cal = Calendar.getInstance().apply { timeInMillis = epochMs }
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    companion object {
        const val PRIMARY_EPG_URL = "https://avkb.short.gy/jioepg.xml.gz"
        private const val JIO_EPG_API = "https://jiotvapi.cdn.jio.com/apis/v1.3/getepg/get"
        private const val JIO_SHOW_POSTER_BASE = "https://jiotv.catchup.cdn.jio.com/dare_images/shows/"

        private val BULK_XMLTV_URLS = listOf(
            PRIMARY_EPG_URL,
            "https://mitthu786.github.io/tvepg/jiotv/epg.xml.gz",
            "https://avkb.short.gy/epg.xml.gz",
        )
        private const val BULK_CACHE_FILENAME = "jioepg_v2_cache.xml.gz"
        private const val MEMORY_TTL_MS = 30 * 60 * 1000L // 30 minutes
        private const val DISK_TTL_MS = 3 * 60 * 60 * 1000L // 3 hours

        private val bulkMutex = Mutex()
        private val bulkIndex = ConcurrentHashMap<String, List<EpgProgram>>()
        private val nameToIdExact = ConcurrentHashMap<String, String>()
        private val nameToIdBase = ConcurrentHashMap<String, String>()

        @Volatile
        private var bulkLoadedAtMs: Long = 0L

        @Volatile
        var lastSourceUrl: String = PRIMARY_EPG_URL
            private set

        private val utcCalendarThreadLocal = ThreadLocal<Calendar>()

        internal fun normalizeChannelName(raw: String): String {
            return raw.lowercase(Locale.US)
                .replace("&", "and")
                .replace(Regex("[^a-z0-9]+"), "")
                .trim()
        }

        internal fun normalizeBaseChannelName(raw: String): String {
            return raw.lowercase(Locale.US)
                .replace("&", "and")
                .replace(Regex("\\b(hd|sd|fhd|uhd|4k|plus|tv)\\b"), " ")
                .replace(Regex("[^a-z0-9]+"), "")
                .trim()
        }
    }
}
