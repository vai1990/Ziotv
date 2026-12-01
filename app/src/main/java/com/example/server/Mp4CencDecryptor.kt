package com.example.server

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Per-track encryption metadata extracted from an fMP4 init segment's `tenc` + `schm` boxes.
 */
data class TrackEncryptionInfo(
    val trackId: Int,
    val schemeType: String,           // "cenc" (AES-CTR) or "cbcs" (AES-CBC pattern)
    val defaultIsProtected: Int,
    val defaultPerSampleIvSize: Int,  // 8, 16, or 0 (when using constantIv)
    val defaultKidHex: String,        // 32-char lowercase hex
    val constantIv: ByteArray?,
    val cryptByteBlock: Int,
    val skipByteBlock: Int,
    val defaultSampleSize: Int = 0,
)

/**
 * Pure-Kotlin ISO BMFF (fMP4) ClearKey CENC / CBCS decryptor.
 *
 * Supports:
 * - Standard ISO 23001-7 `senc`, `saiz`+`saio`, AND Broadpeak/Microsoft PIFF `uuid` (`a2394f52-...`) sample encryption boxes.
 * - Scoped track metadata keys (`trackScope:trackId`) so separate DASH video/audio init segments that
 *   both declare `trackId = 1` never overwrite each other's KID or IV size.
 * - Automatic 8-byte vs 16-byte IV size boundary validation in `senc` even if a media segment arrives before init.
 * - Zero byte-offset shifts (replaces `sinf`, `pssh`, `senc`, `saiz`, `saio`, PIFF `uuid` in-place with `free`).
 */
object Mp4CencDecryptor {

    private val KNOWN_TOP_BOXES = setOf(
        "ftyp", "styp", "moov", "moof", "mdat", "sidx", "ssix", "emsg", "prft", "free", "skip", "meta",
    )

    // PIFF Sample Encryption UUID: a2394f52-5a9b-4f14-a244-6c427c648df4
    private val PIFF_SENC_UUID = byteArrayOf(
        0xa2.toByte(), 0x39, 0x4f, 0x52,
        0x5a, 0x9b.toByte(), 0x4f, 0x14,
        0xa2.toByte(), 0x44, 0x6c, 0x42,
        0x7c, 0x64, 0x8d.toByte(), 0xf4.toByte(),
    )

    // PIFF PSSH UUID: d08a4f18-10f3-4a82-b6c8-32d8abc183d2
    private val PIFF_PSSH_UUID = byteArrayOf(
        0xd0.toByte(), 0x8a.toByte(), 0x4f, 0x18,
        0x10, 0xf3.toByte(), 0x4a, 0x82.toByte(),
        0xb6.toByte(), 0xc8.toByte(), 0x32, 0xd8.toByte(),
        0xab.toByte(), 0xc1.toByte(), 0x83.toByte(), 0xd2.toByte(),
    )

    private data class BoxRange(
        val type: String,
        val start: Int,
        val headerSize: Int,
        val end: Int,
    )

    private data class Subsample(
        val clearBytes: Int,
        val encryptedBytes: Int,
    )

    private data class SampleEncEntry(
        val iv: ByteArray,
        val subsamples: List<Subsample>,
    )

    private data class SampleSpan(
        val offset: Int,
        val size: Int,
    )

    fun looksLikeIsoBmff(data: ByteArray): Boolean {
        if (data.size < 8) return false
        val type = readFourCC(data, 4)
        return type in KNOWN_TOP_BOXES
    }

    /**
     * Strips `<ContentProtection ...>` tags from a DASH MPD manifest so browsers (`dash.js` / Shaka)
     * and VLC play the server-decrypted stream as standard unencrypted DASH over plain HTTP.
     */
    fun stripContentProtectionFromMpd(mpd: String): String {
        var result = mpd
        result = result.replace(
            Regex("""<([a-zA-Z0-9_]+:)?ContentProtection\b[^>]*>[\s\S]*?</([a-zA-Z0-9_]+:)?ContentProtection>""", RegexOption.IGNORE_CASE),
            "",
        )
        result = result.replace(
            Regex("""<([a-zA-Z0-9_]+:)?ContentProtection\b[^>]*/>""", RegexOption.IGNORE_CASE),
            "",
        )
        return result
    }

    /**
     * Derives a stable per-representation scope key from a segment URL so video and audio
     * representations that both use `trackId = 1` keep separate `TrackEncryptionInfo` entries.
     */
    fun deriveTrackScope(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#')
        val withoutHost = clean.substringAfter("://").substringAfter('/', clean)
        val dir = withoutHost.substringBeforeLast('/', "")
        val file = withoutHost.substringAfterLast('/')
        // Strip trailing numeric segment counters & extensions (e.g. video_1200_1732901.m4s -> video_1200)
        val normalizedFile = file
            .replace(Regex("""\.(m4s|mp4|cmfv|cmfa|dash|init|m4v|m4a)$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""([_\-/])(init|seg|chunk|frag)?\d+$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\d{5,}$"""), "")
        return "$dir/$normalizedFile".lowercase()
    }

    /**
     * Decrypts an fMP4 init segment (`moov`) or media segment (`moof` + `mdat`) in-place.
     * Safe to call on unencrypted MP4 segments (returns original data untouched).
     */
    fun processSegment(
        rawBytes: ByteArray,
        clearKeys: Map<String, ByteArray>,
        trackMap: ConcurrentHashMap<String, TrackEncryptionInfo>,
        trackScope: String = "",
    ): ByteArray {
        if (clearKeys.isEmpty() || !looksLikeIsoBmff(rawBytes)) return rawBytes

        val data = rawBytes.copyOf()
        val topBoxes = listChildBoxes(data, 0, data.size)

        for (box in topBoxes) {
            when (box.type) {
                "moov" -> processMoov(data, box, trackMap, trackScope)
                "moof" -> processMoof(data, box, clearKeys, trackMap, trackScope)
                "pssh" -> overwriteBoxAsFree(data, box)
                "uuid" -> if (matchesUuid(data, box, PIFF_PSSH_UUID)) overwriteBoxAsFree(data, box)
            }
        }
        return data
    }

    private fun processMoov(
        data: ByteArray,
        moov: BoxRange,
        trackMap: ConcurrentHashMap<String, TrackEncryptionInfo>,
        trackScope: String,
    ) {
        val children = listChildBoxes(data, moov.start + moov.headerSize, moov.end)
        val trexDefaultSampleSizes = HashMap<Int, Int>()

        // Parse mvex -> trex default_sample_size if present
        children.firstOrNull { it.type == "mvex" }?.let { mvex ->
            listChildBoxes(data, mvex.start + mvex.headerSize, mvex.end)
                .filter { it.type == "trex" }
                .forEach { trex ->
                    val p = trex.start + trex.headerSize
                    if (p + 20 <= trex.end) {
                        val tid = readIntBE(data, p + 4)
                        val defSize = readIntBE(data, p + 16)
                        if (defSize > 0) trexDefaultSampleSizes[tid] = defSize
                    }
                }
        }

        for (child in children) {
            when (child.type) {
                "pssh" -> overwriteBoxAsFree(data, child)
                "uuid" -> if (matchesUuid(data, child, PIFF_PSSH_UUID)) overwriteBoxAsFree(data, child)
                "trak" -> processTrak(data, child, trackMap, trackScope, trexDefaultSampleSizes)
            }
        }
    }

    private fun processTrak(
        data: ByteArray,
        trak: BoxRange,
        trackMap: ConcurrentHashMap<String, TrackEncryptionInfo>,
        trackScope: String,
        trexDefaultSampleSizes: Map<Int, Int>,
    ) {
        val children = listChildBoxes(data, trak.start + trak.headerSize, trak.end)
        var trackId = 0

        for (child in children) {
            if (child.type == "tkhd") {
                trackId = parseTkhdTrackId(data, child)
            }
        }

        for (child in children) {
            if (child.type == "mdia") {
                val mdiaChildren = listChildBoxes(data, child.start + child.headerSize, child.end)
                val minf = mdiaChildren.firstOrNull { it.type == "minf" } ?: continue
                val minfChildren = listChildBoxes(data, minf.start + minf.headerSize, minf.end)
                val stbl = minfChildren.firstOrNull { it.type == "stbl" } ?: continue
                val stblChildren = listChildBoxes(data, stbl.start + stbl.headerSize, stbl.end)
                val stsd = stblChildren.firstOrNull { it.type == "stsd" } ?: continue
                processStsd(data, stsd, trackId, trackMap, trackScope, trexDefaultSampleSizes[trackId] ?: 0)
            }
        }
    }

    private fun parseTkhdTrackId(data: ByteArray, tkhd: BoxRange): Int {
        val body = tkhd.start + tkhd.headerSize
        if (body + 16 > tkhd.end) return 0
        val version = data[body].toInt() and 0xFF
        val trackIdOffset = if (version == 1) body + 20 else body + 12
        return if (trackIdOffset + 4 <= tkhd.end) readIntBE(data, trackIdOffset) else 0
    }

    private fun processStsd(
        data: ByteArray,
        stsd: BoxRange,
        trackId: Int,
        trackMap: ConcurrentHashMap<String, TrackEncryptionInfo>,
        trackScope: String,
        trexDefaultSampleSize: Int,
    ) {
        val entriesStart = stsd.start + stsd.headerSize + 8
        if (entriesStart >= stsd.end) return

        val entries = listChildBoxes(data, entriesStart, stsd.end)
        for (entry in entries) {
            if (entry.type != "encv" && entry.type != "enca") continue

            val childStart = computeSampleEntryChildOffset(data, entry)
            if (childStart < 0 || childStart >= entry.end) continue

            val subBoxes = listChildBoxes(data, childStart, entry.end)
            val sinf = subBoxes.firstOrNull { it.type == "sinf" } ?: continue

            var originalFormat: String? = null
            var schemeType = "cenc"
            var parsedTenc: TrackEncryptionInfo? = null

            val sinfChildren = listChildBoxes(data, sinf.start + sinf.headerSize, sinf.end)
            for (sc in sinfChildren) {
                when (sc.type) {
                    "frma" -> {
                        val p = sc.start + sc.headerSize
                        if (p + 4 <= sc.end) {
                            originalFormat = readFourCC(data, p)
                        }
                    }
                    "schm" -> {
                        val p = sc.start + sc.headerSize + 4
                        if (p + 4 <= sc.end) {
                            schemeType = readFourCC(data, p)
                        }
                    }
                    "schi" -> {
                        val schiChildren = listChildBoxes(data, sc.start + sc.headerSize, sc.end)
                        val tenc = schiChildren.firstOrNull { it.type == "tenc" }
                        if (tenc != null) {
                            parsedTenc = parseTenc(data, tenc, trackId, schemeType, trexDefaultSampleSize)
                        }
                    }
                }
            }

            if (parsedTenc != null) {
                val finalInfo = parsedTenc.copy(schemeType = schemeType, defaultSampleSize = trexDefaultSampleSize)
                if (trackScope.isNotBlank()) {
                    trackMap["$trackScope:$trackId"] = finalInfo
                }
                trackMap["id:$trackId"] = finalInfo
                if (!trackMap.containsKey("default")) {
                    trackMap["default"] = finalInfo
                }
            }

            if (originalFormat != null && originalFormat.length == 4) {
                writeFourCC(data, entry.start + 4, originalFormat)
            }

            overwriteBoxAsFree(data, sinf)
        }
    }

    private fun computeSampleEntryChildOffset(data: ByteArray, entry: BoxRange): Int {
        val payloadStart = entry.start + entry.headerSize
        return when (entry.type) {
            "encv" -> payloadStart + 78
            "enca" -> {
                if (payloadStart + 10 > entry.end) return -1
                val audioVersion = readUShortBE(data, payloadStart + 8)
                when (audioVersion) {
                    1 -> payloadStart + 28 + 16
                    2 -> payloadStart + 28 + 36
                    else -> payloadStart + 28
                }
            }
            else -> -1
        }
    }

    private fun parseTenc(
        data: ByteArray,
        tenc: BoxRange,
        trackId: Int,
        schemeType: String,
        trexDefaultSampleSize: Int,
    ): TrackEncryptionInfo? {
        val p = tenc.start + tenc.headerSize
        if (p + 24 > tenc.end) return null
        val version = data[p].toInt() and 0xFF
        val patternByte = data[p + 5].toInt() and 0xFF
        val cryptBlock = if (version >= 1) (patternByte ushr 4) and 0x0F else 0
        val skipBlock = if (version >= 1) patternByte and 0x0F else 0
        val isProtected = data[p + 6].toInt() and 0xFF
        val ivSize = data[p + 7].toInt() and 0xFF
        val kidBytes = data.copyOfRange(p + 8, p + 24)
        val kidHex = kidBytes.joinToString("") { "%02x".format(it) }

        var constantIv: ByteArray? = null
        if (isProtected != 0 && ivSize == 0 && p + 25 <= tenc.end) {
            val constSize = data[p + 24].toInt() and 0xFF
            if (p + 25 + constSize <= tenc.end) {
                constantIv = data.copyOfRange(p + 25, p + 25 + constSize)
            }
        }

        return TrackEncryptionInfo(
            trackId = trackId,
            schemeType = schemeType,
            defaultIsProtected = isProtected,
            defaultPerSampleIvSize = ivSize,
            defaultKidHex = kidHex,
            constantIv = constantIv,
            cryptByteBlock = cryptBlock,
            skipByteBlock = skipBlock,
            defaultSampleSize = trexDefaultSampleSize,
        )
    }

    private fun processMoof(
        data: ByteArray,
        moof: BoxRange,
        clearKeys: Map<String, ByteArray>,
        trackMap: ConcurrentHashMap<String, TrackEncryptionInfo>,
        trackScope: String,
    ) {
        val children = listChildBoxes(data, moof.start + moof.headerSize, moof.end)
        for (child in children) {
            when (child.type) {
                "pssh" -> overwriteBoxAsFree(data, child)
                "uuid" -> if (matchesUuid(data, child, PIFF_PSSH_UUID)) overwriteBoxAsFree(data, child)
                "traf" -> processTraf(data, moof, child, clearKeys, trackMap, trackScope)
            }
        }
    }

    private fun processTraf(
        data: ByteArray,
        moof: BoxRange,
        traf: BoxRange,
        clearKeys: Map<String, ByteArray>,
        trackMap: ConcurrentHashMap<String, TrackEncryptionInfo>,
        trackScope: String,
    ) {
        val children = listChildBoxes(data, traf.start + traf.headerSize, traf.end)

        var trackId = 0
        var baseDataOffset = moof.start.toLong()
        var tfhdDefaultSampleSize = 0

        val tfhd = children.firstOrNull { it.type == "tfhd" }
        if (tfhd != null) {
            val p = tfhd.start + tfhd.headerSize
            if (p + 8 <= tfhd.end) {
                val flags = readUInt24BE(data, p + 1)
                trackId = readIntBE(data, p + 4)
                var cur = p + 8
                if ((flags and 0x000001) != 0 && cur + 8 <= tfhd.end) {
                    val bdo = readLongBE(data, cur)
                    if (bdo in 0L until data.size.toLong()) {
                        baseDataOffset = bdo
                    }
                    cur += 8
                }
                if ((flags and 0x000002) != 0) cur += 4 // sample_description_index
                if ((flags and 0x000008) != 0) cur += 4 // default_sample_duration
                if ((flags and 0x000010) != 0 && cur + 4 <= tfhd.end) {
                    tfhdDefaultSampleSize = readIntBE(data, cur)
                    cur += 4
                }
            }
        }

        val trackInfo = (if (trackScope.isNotBlank()) trackMap["$trackScope:$trackId"] else null)
            ?: trackMap["id:$trackId"]
            ?: trackMap["default"]
            ?: TrackEncryptionInfo(
                trackId = trackId,
                schemeType = "cenc",
                defaultIsProtected = 1,
                defaultPerSampleIvSize = 0, // Auto-detect 8 vs 16 from senc payload
                defaultKidHex = "",
                constantIv = null,
                cryptByteBlock = 0,
                skipByteBlock = 0,
            )

        val effectiveDefaultSampleSize = if (tfhdDefaultSampleSize > 0) {
            tfhdDefaultSampleSize
        } else {
            trackInfo.defaultSampleSize
        }

        // Collect sample spans from all trun boxes in this traf
        val samples = mutableListOf<SampleSpan>()
        var runningOffset = baseDataOffset.toInt()
        for (child in children) {
            if (child.type != "trun") continue
            val p = child.start + child.headerSize
            if (p + 8 > child.end) continue
            val flags = readUInt24BE(data, p + 1)
            val sampleCount = readIntBE(data, p + 4)
            var cur = p + 8
            if ((flags and 0x000001) != 0 && cur + 4 <= child.end) {
                val dataOffset = readIntBE(data, cur)
                runningOffset = baseDataOffset.toInt() + dataOffset
                cur += 4
            }
            if ((flags and 0x000004) != 0) cur += 4 // first_sample_flags

            val hasDuration = (flags and 0x000100) != 0
            val hasSize = (flags and 0x000200) != 0
            val hasFlags = (flags and 0x000400) != 0
            val hasCto = (flags and 0x000800) != 0

            for (i in 0 until sampleCount) {
                if (hasDuration) cur += 4
                val sz = if (hasSize && cur + 4 <= child.end) {
                    val v = readIntBE(data, cur)
                    cur += 4
                    v
                } else {
                    effectiveDefaultSampleSize
                }
                if (hasFlags) cur += 4
                if (hasCto) cur += 4
                if (sz > 0) {
                    samples.add(SampleSpan(runningOffset, sz))
                    runningOffset += sz
                } else {
                    samples.add(SampleSpan(runningOffset, 0))
                }
            }
        }

        // Parse encryption entries from senc, PIFF uuid senc, or saiz + saio
        val senc = children.firstOrNull { it.type == "senc" }
        val piffSenc = children.firstOrNull { it.type == "uuid" && matchesUuid(data, it, PIFF_SENC_UUID) }
        val saiz = children.firstOrNull { it.type == "saiz" }
        val saio = children.firstOrNull { it.type == "saio" }

        val encEntries: List<SampleEncEntry> = when {
            senc != null -> parseSencBody(data, senc.start + senc.headerSize, senc.end, trackInfo)
            piffSenc != null -> parseSencBody(data, piffSenc.start + piffSenc.headerSize + 16, piffSenc.end, trackInfo)
            saiz != null && saio != null -> parseSaizSaio(data, moof.start, saiz, saio, trackInfo)
            trackInfo.defaultIsProtected != 0 && trackInfo.constantIv != null -> {
                List(samples.size) { SampleEncEntry(trackInfo.constantIv, emptyList()) }
            }
            else -> emptyList()
        }

        if (encEntries.isNotEmpty() && samples.isNotEmpty()) {
            val keyBytes = clearKeys[trackInfo.defaultKidHex]
                ?: clearKeys.values.firstOrNull()

            if (keyBytes != null && keyBytes.size == 16) {
                val keySpec = SecretKeySpec(keyBytes, "AES")
                val count = minOf(samples.size, encEntries.size)
                for (i in 0 until count) {
                    val span = samples[i]
                    val enc = encEntries[i]
                    if (span.size <= 0 || span.offset < 0 || span.offset + span.size > data.size) continue
                    when (trackInfo.schemeType) {
                        "cbcs" -> decryptSampleCbcs(data, span, enc, keySpec, trackInfo)
                        else -> decryptSampleCenc(data, span, enc, keySpec)
                    }
                }
            }
        }

        // Neutralize encryption metadata boxes in-place so player sees clean unencrypted fMP4
        for (child in children) {
            if (child.type == "senc" ||
                child.type == "saiz" ||
                child.type == "saio" ||
                child.type == "pssh" ||
                (child.type == "uuid" && (matchesUuid(data, child, PIFF_SENC_UUID) || matchesUuid(data, child, PIFF_PSSH_UUID)))
            ) {
                overwriteBoxAsFree(data, child)
            }
        }
    }

    /**
     * Parses a standard `senc` or PIFF `uuid` `senc` FullBox body starting at `bodyStart`.
     * Automatically validates 8-byte vs 16-byte IV size against exact `bodyEnd` if track init wasn't seen yet.
     */
    private fun parseSencBody(
        data: ByteArray,
        bodyStart: Int,
        bodyEnd: Int,
        trackInfo: TrackEncryptionInfo,
    ): List<SampleEncEntry> {
        if (bodyStart + 8 > bodyEnd) return emptyList()
        val flags = readUInt24BE(data, bodyStart + 1)
        val useSubsamples = (flags and 0x000002) != 0
        val sampleCount = readIntBE(data, bodyStart + 4)
        if (sampleCount <= 0) return emptyList()

        val candidateIvSizes = when {
            trackInfo.defaultPerSampleIvSize > 0 -> listOf(trackInfo.defaultPerSampleIvSize, 8, 16).distinct()
            trackInfo.constantIv != null -> listOf(0, 8, 16)
            else -> listOf(8, 16)
        }

        for (candidateIvSize in candidateIvSizes) {
            val parsed = tryParseSencEntries(
                data = data,
                entriesStart = bodyStart + 8,
                bodyEnd = bodyEnd,
                sampleCount = sampleCount,
                ivSize = candidateIvSize,
                useSubsamples = useSubsamples,
                constantIv = trackInfo.constantIv,
                requireExactEnd = true,
            )
            if (parsed != null) return parsed
        }

        // Lenient fallback with preferred IV size
        val fallbackIv = if (trackInfo.defaultPerSampleIvSize > 0) trackInfo.defaultPerSampleIvSize else 8
        return tryParseSencEntries(
            data = data,
            entriesStart = bodyStart + 8,
            bodyEnd = bodyEnd,
            sampleCount = sampleCount,
            ivSize = fallbackIv,
            useSubsamples = useSubsamples,
            constantIv = trackInfo.constantIv,
            requireExactEnd = false,
        ) ?: emptyList()
    }

    private fun tryParseSencEntries(
        data: ByteArray,
        entriesStart: Int,
        bodyEnd: Int,
        sampleCount: Int,
        ivSize: Int,
        useSubsamples: Boolean,
        constantIv: ByteArray?,
        requireExactEnd: Boolean,
    ): List<SampleEncEntry>? {
        val entries = ArrayList<SampleEncEntry>(sampleCount)
        var cur = entriesStart
        for (i in 0 until sampleCount) {
            if (cur + ivSize > bodyEnd) return if (requireExactEnd) null else entries
            val iv = if (ivSize > 0) {
                val v = data.copyOfRange(cur, cur + ivSize)
                cur += ivSize
                v
            } else {
                constantIv ?: ByteArray(16)
            }

            val subsamples = if (useSubsamples) {
                if (cur + 2 > bodyEnd) return if (requireExactEnd) null else entries
                val subCount = readUShortBE(data, cur)
                cur += 2
                if (cur + subCount * 6 > bodyEnd) return if (requireExactEnd) null else entries
                val list = ArrayList<Subsample>(subCount)
                for (j in 0 until subCount) {
                    val clearBytes = readUShortBE(data, cur)
                    val encBytes = readIntBE(data, cur + 2)
                    cur += 6
                    list.add(Subsample(clearBytes, encBytes))
                }
                list
            } else {
                emptyList()
            }
            entries.add(SampleEncEntry(iv, subsamples))
        }
        if (requireExactEnd && cur != bodyEnd) return null
        return entries
    }

    private fun parseSaizSaio(
        data: ByteArray,
        moofStart: Int,
        saiz: BoxRange,
        saio: BoxRange,
        trackInfo: TrackEncryptionInfo,
    ): List<SampleEncEntry> {
        val sp = saio.start + saio.headerSize
        if (sp + 12 > saio.end) return emptyList()
        val saioVersion = data[sp].toInt() and 0xFF
        val saioFlags = readUInt24BE(data, sp + 1)
        var saioCur = sp + 4
        if ((saioFlags and 0x01) != 0) saioCur += 8
        if (saioCur + 4 > saio.end) return emptyList()
        val entryCount = readIntBE(data, saioCur)
        saioCur += 4
        if (entryCount <= 0) return emptyList()
        val auxOffsetRel = if (saioVersion == 0) {
            if (saioCur + 4 > saio.end) return emptyList()
            readIntBE(data, saioCur).toLong()
        } else {
            if (saioCur + 8 > saio.end) return emptyList()
            readLongBE(data, saioCur)
        }
        val auxBase = (moofStart.toLong() + auxOffsetRel).toInt()
        if (auxBase < 0 || auxBase >= data.size) return emptyList()

        val zp = saiz.start + saiz.headerSize
        if (zp + 9 > saiz.end) return emptyList()
        val saizFlags = readUInt24BE(data, zp + 1)
        var zCur = zp + 4
        if ((saizFlags and 0x01) != 0) zCur += 8
        if (zCur + 5 > saiz.end) return emptyList()
        val defaultInfoSize = data[zCur].toInt() and 0xFF
        val sampleCount = readIntBE(data, zCur + 1)
        zCur += 5
        if (sampleCount <= 0) return emptyList()

        val ivSize = if (trackInfo.defaultPerSampleIvSize > 0) trackInfo.defaultPerSampleIvSize else 8
        val entries = ArrayList<SampleEncEntry>(sampleCount)
        var cur = auxBase
        for (i in 0 until sampleCount) {
            val infoSize = if (defaultInfoSize != 0) {
                defaultInfoSize
            } else {
                if (zCur >= saiz.end) break
                data[zCur++].toInt() and 0xFF
            }
            if (infoSize == 0 || cur + infoSize > data.size) {
                entries.add(SampleEncEntry(trackInfo.constantIv ?: ByteArray(16), emptyList()))
                cur += infoSize
                continue
            }
            val endOfInfo = cur + infoSize
            val iv = if (ivSize > 0 && cur + ivSize <= endOfInfo) {
                val v = data.copyOfRange(cur, cur + ivSize)
                cur += ivSize
                v
            } else {
                trackInfo.constantIv ?: ByteArray(16)
            }
            val subsamples = mutableListOf<Subsample>()
            if (cur + 2 <= endOfInfo) {
                val subCount = readUShortBE(data, cur)
                cur += 2
                for (j in 0 until subCount) {
                    if (cur + 6 > endOfInfo) break
                    val clearBytes = readUShortBE(data, cur)
                    val encBytes = readIntBE(data, cur + 2)
                    cur += 6
                    subsamples.add(Subsample(clearBytes, encBytes))
                }
            }
            cur = endOfInfo
            entries.add(SampleEncEntry(iv, subsamples))
        }
        return entries
    }

    private fun decryptSampleCenc(
        data: ByteArray,
        span: SampleSpan,
        enc: SampleEncEntry,
        keySpec: SecretKeySpec,
    ) {
        val iv16 = ByteArray(16)
        System.arraycopy(enc.iv, 0, iv16, 0, minOf(enc.iv.size, 16))
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv16))

        if (enc.subsamples.isEmpty()) {
            val decrypted = cipher.doFinal(data, span.offset, span.size)
            System.arraycopy(decrypted, 0, data, span.offset, minOf(decrypted.size, span.size))
            return
        }

        var pos = span.offset
        val limit = span.offset + span.size
        for (sub in enc.subsamples) {
            pos += sub.clearBytes
            if (pos >= limit) break
            val encLen = minOf(sub.encryptedBytes, limit - pos)
            if (encLen > 0) {
                val dec = cipher.update(data, pos, encLen)
                if (dec != null) {
                    System.arraycopy(dec, 0, data, pos, minOf(dec.size, encLen))
                }
                pos += encLen
            }
        }
    }

    private fun decryptSampleCbcs(
        data: ByteArray,
        span: SampleSpan,
        enc: SampleEncEntry,
        keySpec: SecretKeySpec,
        trackInfo: TrackEncryptionInfo,
    ) {
        val iv16 = ByteArray(16)
        val srcIv = if (enc.iv.isNotEmpty()) enc.iv else (trackInfo.constantIv ?: ByteArray(16))
        System.arraycopy(srcIv, 0, iv16, 0, minOf(srcIv.size, 16))

        fun decryptRegion(start: Int, length: Int) {
            val fullBlocks = length / 16
            if (fullBlocks <= 0) return
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv16))
            val cryptB = trackInfo.cryptByteBlock
            val skipB = trackInfo.skipByteBlock
            if (cryptB <= 0 || skipB <= 0) {
                val byteLen = fullBlocks * 16
                val dec = cipher.doFinal(data, start, byteLen)
                System.arraycopy(dec, 0, data, start, minOf(dec.size, byteLen))
            } else {
                var blockIdx = 0
                var pos = start
                val end = start + fullBlocks * 16
                while (pos + 16 <= end) {
                    val inCycle = blockIdx % (cryptB + skipB)
                    if (inCycle < cryptB) {
                        val dec = cipher.update(data, pos, 16)
                        if (dec != null && dec.size == 16) {
                            System.arraycopy(dec, 0, data, pos, 16)
                        }
                    }
                    pos += 16
                    blockIdx++
                }
            }
        }

        if (enc.subsamples.isEmpty()) {
            decryptRegion(span.offset, span.size)
            return
        }

        var pos = span.offset
        val limit = span.offset + span.size
        for (sub in enc.subsamples) {
            pos += sub.clearBytes
            if (pos >= limit) break
            val encLen = minOf(sub.encryptedBytes, limit - pos)
            if (encLen > 0) {
                decryptRegion(pos, encLen)
                pos += encLen
            }
        }
    }

    private fun matchesUuid(data: ByteArray, box: BoxRange, expectedUuid: ByteArray): Boolean {
        val uuidStart = box.start + box.headerSize
        if (uuidStart + 16 > box.end) return false
        for (i in 0 until 16) {
            if (data[uuidStart + i] != expectedUuid[i]) return false
        }
        return true
    }

    private fun listChildBoxes(data: ByteArray, start: Int, end: Int): List<BoxRange> {
        val result = mutableListOf<BoxRange>()
        var offset = start
        while (offset + 8 <= end) {
            val size32 = readUInt32BE(data, offset)
            val type = readFourCC(data, offset + 4)
            var headerSize = 8
            val boxSize: Long = when (size32) {
                0L -> (end - offset).toLong()
                1L -> {
                    if (offset + 16 > end) break
                    headerSize = 16
                    readLongBE(data, offset + 8)
                }
                else -> size32
            }
            if (boxSize < headerSize || offset + boxSize > end) break
            val boxEnd = (offset + boxSize).toInt()
            result.add(BoxRange(type, offset, headerSize, boxEnd))
            offset = boxEnd
        }
        return result
    }

    private fun overwriteBoxAsFree(data: ByteArray, box: BoxRange) {
        if (box.start + 8 > data.size || box.end > data.size) return
        writeFourCC(data, box.start + 4, "free")
        val payloadStart = box.start + box.headerSize
        if (payloadStart < box.end) {
            data.fill(0, payloadStart, box.end)
        }
    }

    private fun readFourCC(data: ByteArray, offset: Int): String =
        String(data, offset, 4, Charsets.ISO_8859_1)

    private fun writeFourCC(data: ByteArray, offset: Int, fourCC: String) {
        val bytes = fourCC.toByteArray(Charsets.ISO_8859_1)
        System.arraycopy(bytes, 0, data, offset, 4)
    }

    private fun readUShortBE(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun readUInt24BE(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 16) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            (data[offset + 2].toInt() and 0xFF)

    private fun readIntBE(data: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(data, offset, 4).order(ByteOrder.BIG_ENDIAN).int

    private fun readUInt32BE(data: ByteArray, offset: Int): Long =
        readIntBE(data, offset).toLong() and 0xFFFFFFFFL

    private fun readLongBE(data: ByteArray, offset: Int): Long =
        ByteBuffer.wrap(data, offset, 8).order(ByteOrder.BIG_ENDIAN).long
}
