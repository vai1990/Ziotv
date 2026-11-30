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
)

/**
 * Pure-Kotlin ISO BMFF (fMP4) ClearKey CENC / CBCS decryptor.
 *
 * Allows encrypted DASH streams whose ClearKey AES-128 keys are known to be decrypted on-the-fly
 * inside the local HTTP proxy, so ANY standard Web Browser (over plain LAN HTTP without EME)
 * and PC VLC Media Player can play channels directly.
 *
 * Strategy (zero byte-offset shifts):
 * - Init segment (`moov`): restores `encv`/`enca` sample entry 4CC to original `frma` codec
 *   (e.g. `avc1`, `hvc1`, `mp4a`) and replaces `sinf` & `pssh` boxes in-place with `free` boxes
 *   of identical length.
 * - Media segment (`moof` + `mdat`): parses `tfhd`, `trun`, and `senc` (or `saiz`/`saio`),
 *   decrypts each sample / subsample in-place inside `mdat` using hardware-accelerated
 *   `javax.crypto.Cipher`, and replaces `senc`/`saiz`/`saio`/`pssh` in-place with `free` boxes.
 */
object Mp4CencDecryptor {

    private val KNOWN_TOP_BOXES = setOf(
        "ftyp", "styp", "moov", "moof", "mdat", "sidx", "ssix", "emsg", "prft", "free", "skip", "meta",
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
     * Strips `<ContentProtection ...>` tags from a DASH MPD manifest so browsers & VLC
     * play the server-decrypted stream as standard unencrypted DASH.
     */
    fun stripContentProtectionFromMpd(mpd: String): String {
        var result = mpd
        // Remove paired <ContentProtection ...>...</ContentProtection> (including namespace prefixes)
        result = result.replace(
            Regex("""<([a-zA-Z0-9_]+:)?ContentProtection\b[^>]*>[\s\S]*?</([a-zA-Z0-9_]+:)?ContentProtection>""", RegexOption.IGNORE_CASE),
            "",
        )
        // Remove self-closing <ContentProtection .../>
        result = result.replace(
            Regex("""<([a-zA-Z0-9_]+:)?ContentProtection\b[^>]*/>""", RegexOption.IGNORE_CASE),
            "",
        )
        return result
    }

    /**
     * Decrypts an fMP4 init segment (`moov`) or media segment (`moof` + `mdat`) in-place.
     * Safe to call on unencrypted MP4 segments (returns original data untouched).
     */
    fun processSegment(
        rawBytes: ByteArray,
        clearKeys: Map<String, ByteArray>,
        trackMap: ConcurrentHashMap<Int, TrackEncryptionInfo>,
    ): ByteArray {
        if (clearKeys.isEmpty() || !looksLikeIsoBmff(rawBytes)) return rawBytes

        val data = rawBytes.copyOf()
        val topBoxes = listChildBoxes(data, 0, data.size)

        for (box in topBoxes) {
            when (box.type) {
                "moov" -> processMoov(data, box, trackMap)
                "moof" -> processMoof(data, box, clearKeys, trackMap)
                "pssh" -> overwriteBoxAsFree(data, box)
            }
        }
        return data
    }

    private fun processMoov(
        data: ByteArray,
        moov: BoxRange,
        trackMap: ConcurrentHashMap<Int, TrackEncryptionInfo>,
    ) {
        val children = listChildBoxes(data, moov.start + moov.headerSize, moov.end)
        for (child in children) {
            when (child.type) {
                "pssh" -> overwriteBoxAsFree(data, child)
                "trak" -> processTrak(data, child, trackMap)
            }
        }
    }

    private fun processTrak(
        data: ByteArray,
        trak: BoxRange,
        trackMap: ConcurrentHashMap<Int, TrackEncryptionInfo>,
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
                processStsd(data, stsd, trackId, trackMap)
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
        trackMap: ConcurrentHashMap<Int, TrackEncryptionInfo>,
    ) {
        // FullBox: version(1) + flags(3) + entry_count(4)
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
                        // FullBox: version(1) + flags(3) + scheme_type(4)
                        val p = sc.start + sc.headerSize + 4
                        if (p + 4 <= sc.end) {
                            schemeType = readFourCC(data, p)
                        }
                    }
                    "schi" -> {
                        val schiChildren = listChildBoxes(data, sc.start + sc.headerSize, sc.end)
                        val tenc = schiChildren.firstOrNull { it.type == "tenc" }
                        if (tenc != null) {
                            parsedTenc = parseTenc(data, tenc, trackId, schemeType)
                        }
                    }
                }
            }

            if (parsedTenc != null) {
                val finalInfo = parsedTenc.copy(schemeType = schemeType)
                trackMap[trackId] = finalInfo
                if (trackId != 0 && !trackMap.containsKey(0)) {
                    trackMap[0] = finalInfo
                }
            }

            // Restore original codec FourCC (encv -> avc1/hvc1, enca -> mp4a/ec-3)
            if (originalFormat != null && originalFormat.length == 4) {
                writeFourCC(data, entry.start + 4, originalFormat)
            }

            // Neutralize sinf in-place without changing any box offsets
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
        )
    }

    private fun processMoof(
        data: ByteArray,
        moof: BoxRange,
        clearKeys: Map<String, ByteArray>,
        trackMap: ConcurrentHashMap<Int, TrackEncryptionInfo>,
    ) {
        val children = listChildBoxes(data, moof.start + moof.headerSize, moof.end)
        for (child in children) {
            when (child.type) {
                "pssh" -> overwriteBoxAsFree(data, child)
                "traf" -> processTraf(data, moof, child, clearKeys, trackMap)
            }
        }
    }

    private fun processTraf(
        data: ByteArray,
        moof: BoxRange,
        traf: BoxRange,
        clearKeys: Map<String, ByteArray>,
        trackMap: ConcurrentHashMap<Int, TrackEncryptionInfo>,
    ) {
        val children = listChildBoxes(data, traf.start + traf.headerSize, traf.end)

        var trackId = 0
        var baseDataOffset = moof.start.toLong()
        var defaultSampleSize = 0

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
                    defaultSampleSize = readIntBE(data, cur)
                    cur += 4
                }
            }
        }

        val trackInfo = trackMap[trackId]
            ?: trackMap.values.firstOrNull()
            ?: TrackEncryptionInfo(
                trackId = trackId,
                schemeType = "cenc",
                defaultIsProtected = 1,
                defaultPerSampleIvSize = 8,
                defaultKidHex = "",
                constantIv = null,
                cryptByteBlock = 0,
                skipByteBlock = 0,
            )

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
                    defaultSampleSize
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

        // Parse encryption entries from senc (or fallback to saiz + saio)
        val senc = children.firstOrNull { it.type == "senc" }
        val saiz = children.firstOrNull { it.type == "saiz" }
        val saio = children.firstOrNull { it.type == "saio" }

        val encEntries: List<SampleEncEntry> = when {
            senc != null -> parseSenc(data, senc, trackInfo)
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
            if (child.type == "senc" || child.type == "saiz" || child.type == "saio" || child.type == "pssh") {
                overwriteBoxAsFree(data, child)
            }
        }
    }

    private fun parseSenc(
        data: ByteArray,
        senc: BoxRange,
        trackInfo: TrackEncryptionInfo,
    ): List<SampleEncEntry> {
        val p = senc.start + senc.headerSize
        if (p + 8 > senc.end) return emptyList()
        val flags = readUInt24BE(data, p + 1)
        val useSubsamples = (flags and 0x000002) != 0
        val sampleCount = readIntBE(data, p + 4)
        if (sampleCount <= 0) return emptyList()

        // Determine per-sample IV size (8 or 16); auto-infer when init wasn't seen yet
        val ivSize = if (trackInfo.defaultPerSampleIvSize > 0) {
            trackInfo.defaultPerSampleIvSize
        } else if (trackInfo.constantIv != null) {
            0
        } else {
            val remaining = senc.end - (p + 8)
            if (!useSubsamples && sampleCount > 0 && remaining == sampleCount * 16) 16 else 8
        }

        val entries = ArrayList<SampleEncEntry>(sampleCount)
        var cur = p + 8
        for (i in 0 until sampleCount) {
            if (cur + ivSize > senc.end) break
            val iv = if (ivSize > 0) {
                val v = data.copyOfRange(cur, cur + ivSize)
                cur += ivSize
                v
            } else {
                trackInfo.constantIv ?: ByteArray(16)
            }

            val subsamples = if (useSubsamples) {
                if (cur + 2 > senc.end) break
                val subCount = readUShortBE(data, cur)
                cur += 2
                val list = ArrayList<Subsample>(subCount)
                for (j in 0 until subCount) {
                    if (cur + 6 > senc.end) break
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
