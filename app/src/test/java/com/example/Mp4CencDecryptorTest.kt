package com.example

import com.example.server.Mp4CencDecryptor
import com.example.server.TrackEncryptionInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class Mp4CencDecryptorTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
        out.putInt(8 + payload.size)
        out.put(type.toByteArray(Charsets.ISO_8859_1))
        out.put(payload)
        return out.array()
    }

    private fun concat(vararg chunks: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        chunks.forEach { baos.write(it) }
        return baos.toByteArray()
    }

    private fun buildEncryptedInitSegment(
        trackId: Int,
        sampleEntryType: String,
        originalFormat: String,
        kidBytes: ByteArray,
        ivSize: Int = 8,
    ): ByteArray {
        val tkhdPayload = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0) // version 0 + flags
            putInt(0) // creation
            putInt(0) // modification
            putInt(trackId)
            putInt(0)
            putInt(0)
        }.array()

        val frma = box("frma", originalFormat.toByteArray(Charsets.ISO_8859_1))
        val schmPayload = concat(ByteArray(4), "cenc".toByteArray(Charsets.ISO_8859_1), ByteArray(4))
        val schm = box("schm", schmPayload)
        val tencPayload = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0) // version 0 + flags
            put(0) // reserved
            put(0) // pattern
            put(1) // isProtected = 1
            put(ivSize.toByte())
            put(kidBytes)
        }.array()
        val schi = box("schi", box("tenc", tencPayload))
        val sinf = box("sinf", concat(frma, schm, schi))

        val entryHeaderLen = if (sampleEntryType == "enca") 28 else 78
        val entryBox = box(sampleEntryType, concat(ByteArray(entryHeaderLen), sinf))
        val stsd = box("stsd", concat(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(0).putInt(1).array(), entryBox))
        val stbl = box("stbl", stsd)
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", concat(box("tkhd", tkhdPayload), mdia))
        val pssh = box("pssh", ByteArray(20))
        return concat(box("ftyp", "isom".toByteArray()), box("moov", concat(trak, pssh)))
    }

    @Test
    fun stripsContentProtectionElementsFromDashMpd() {
        val sampleMpd = """
            <MPD>
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc" cenc:default_KID="00112233-4455-6677-8899-aabbccddeeff"/>
                  <ContentProtection schemeIdUri="urn:uuid:e2719d58-a985-b3c9-781a-b030af78d30e">
                    <cenc:pssh>AAAA</cenc:pssh>
                  </ContentProtection>
                  <Representation id="1" bandwidth="1000000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val cleaned = Mp4CencDecryptor.stripContentProtectionFromMpd(sampleMpd)
        assertFalse(cleaned.contains("ContentProtection"))
        assertTrue(cleaned.contains("<Representation id=\"1\" bandwidth=\"1000000\"/>"))
    }

    @Test
    fun decryptsInitAndCencSubsampleMediaSegmentByteAccurately() {
        val kidBytes = ByteArray(16) { (it + 1).toByte() }
        val kidHex = kidBytes.joinToString("") { "%02x".format(it) }
        val keyBytes = ByteArray(16) { (0xA0 + it).toByte() }
        val iv8 = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val iv16 = ByteArray(16).also { System.arraycopy(iv8, 0, it, 0, 8) }

        val initSegment = buildEncryptedInitSegment(
            trackId = 1,
            sampleEntryType = "encv",
            originalFormat = "avc1",
            kidBytes = kidBytes,
            ivSize = 8,
        )

        val clearKeys = mapOf(kidHex to keyBytes)
        val trackMap = ConcurrentHashMap<String, TrackEncryptionInfo>()
        val videoScope = Mp4CencDecryptor.deriveTrackScope("https://cdn.example/bpk-tv/channel/video_1080/init.mp4")

        val decryptedInit = Mp4CencDecryptor.processSegment(initSegment, clearKeys, trackMap, videoScope)
        assertEquals(initSegment.size, decryptedInit.size)
        val initAsLatin = String(decryptedInit, Charsets.ISO_8859_1)
        assertFalse(initAsLatin.contains("encv"))
        assertFalse(initAsLatin.contains("sinf"))
        assertFalse(initAsLatin.contains("pssh"))
        assertTrue(initAsLatin.contains("avc1"))
        assertEquals(kidHex, trackMap["$videoScope:1"]?.defaultKidHex)
        assertEquals(8, trackMap["$videoScope:1"]?.defaultPerSampleIvSize)

        val clearPrefix = byteArrayOf(0, 0, 0, 1, 0x65, 0x88.toByte())
        val plainBody = "Hello PlusTV Direct Web Playback".toByteArray(Charsets.UTF_8) // 32 bytes
        val expectedPlainSample = concat(clearPrefix, plainBody)

        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv16))
        val encryptedBody = cipher.doFinal(plainBody)
        val encryptedSample = concat(clearPrefix, encryptedBody)

        val tfhd = box("tfhd", ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(0x020000).putInt(1).array())
        val sencPayload = ByteBuffer.allocate(8 + 8 + 2 + 6).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x000002)
            putInt(1)
            put(iv8)
            putShort(1)
            putShort(clearPrefix.size.toShort())
            putInt(encryptedBody.size)
        }.array()
        val senc = box("senc", sencPayload)

        val trunSize = 24
        val moofSize = 8 + 8 + tfhd.size + trunSize + senc.size
        val dataOffsetToMdatPayload = moofSize + 8

        val trun = box("trun", ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x000201)
            putInt(1)
            putInt(dataOffsetToMdatPayload)
            putInt(encryptedSample.size)
        }.array())
        val traf = box("traf", concat(tfhd, trun, senc))
        val moof = box("moof", traf)
        assertEquals(moofSize, moof.size)
        val mdat = box("mdat", encryptedSample)
        val mediaSegment = concat(moof, mdat)

        val decryptedMedia = Mp4CencDecryptor.processSegment(mediaSegment, clearKeys, trackMap, videoScope)
        assertEquals(mediaSegment.size, decryptedMedia.size)
        val mdatPayloadStart = moof.size + 8
        val actualPlainSample = decryptedMedia.copyOfRange(mdatPayloadStart, mdatPayloadStart + expectedPlainSample.size)
        assertArrayEquals(expectedPlainSample, actualPlainSample)
        assertFalse(String(decryptedMedia, 0, moof.size, Charsets.ISO_8859_1).contains("senc"))
    }

    @Test
    fun decryptsBroadpeakPiffUuidSencAndIsolatesVideoAudioTrackIdOne() {
        val videoKid = ByteArray(16) { (0x10 + it).toByte() }
        val audioKid = ByteArray(16) { (0x20 + it).toByte() }
        val videoKidHex = videoKid.joinToString("") { "%02x".format(it) }
        val audioKidHex = audioKid.joinToString("") { "%02x".format(it) }
        val videoKey = ByteArray(16) { (0xB0 + it).toByte() }
        val audioKey = ByteArray(16) { (0xC0 + it).toByte() }

        val clearKeys = mapOf(videoKidHex to videoKey, audioKidHex to audioKey)
        val trackMap = ConcurrentHashMap<String, TrackEncryptionInfo>()

        val videoScope = Mp4CencDecryptor.deriveTrackScope("https://cdn.jio.com/bpk-tv/Star_Plus/WDVLive/video/init.m4s")
        val audioScope = Mp4CencDecryptor.deriveTrackScope("https://cdn.jio.com/bpk-tv/Star_Plus/WDVLive/audio/init.m4s")

        // Both video and audio init segments declare trackId = 1 (standard in Broadpeak DASH)
        val videoInit = buildEncryptedInitSegment(1, "encv", "avc1", videoKid, ivSize = 8)
        val audioInit = buildEncryptedInitSegment(1, "enca", "mp4a", audioKid, ivSize = 8)

        Mp4CencDecryptor.processSegment(videoInit, clearKeys, trackMap, videoScope)
        Mp4CencDecryptor.processSegment(audioInit, clearKeys, trackMap, audioScope)

        // Ensure audio init did NOT overwrite video init's trackId=1 KID!
        assertEquals(videoKidHex, trackMap["$videoScope:1"]?.defaultKidHex)
        assertEquals(audioKidHex, trackMap["$audioScope:1"]?.defaultKidHex)

        // Build a Broadpeak-style media segment using PIFF uuid (a2394f52-5a9b-4f14-a244-6c427c648df4)
        val piffSencUuid = byteArrayOf(
            0xA2.toByte(), 0x39, 0x4F, 0x52,
            0x5A, 0x9B.toByte(), 0x4F, 0x14,
            0xA2.toByte(), 0x44, 0x6C, 0x42,
            0x7C, 0x64, 0x8D.toByte(), 0xF4.toByte(),
        )
        val iv8 = byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2)
        val iv16 = ByteArray(16).also { System.arraycopy(iv8, 0, it, 0, 8) }
        val plainVideoPayload = "Broadpeak PIFF UUID Video Frame!".toByteArray(Charsets.UTF_8) // 32 bytes

        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(videoKey, "AES"), IvParameterSpec(iv16))
        val encryptedVideoPayload = cipher.doFinal(plainVideoPayload)

        val tfhd = box("tfhd", ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(0x020000).putInt(1).array())
        val piffBody = ByteBuffer.allocate(16 + 8 + 8).order(ByteOrder.BIG_ENDIAN).apply {
            put(piffSencUuid)
            putInt(0x000000) // full-sample encryption (no subsamples)
            putInt(1)
            put(iv8)
        }.array()
        val piffUuidBox = box("uuid", piffBody)

        val trunSize = 24
        val moofSize = 8 + 8 + tfhd.size + trunSize + piffUuidBox.size
        val dataOffset = moofSize + 8
        val trun = box("trun", ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x000201)
            putInt(1)
            putInt(dataOffset)
            putInt(encryptedVideoPayload.size)
        }.array())
        val moof = box("moof", box("traf", concat(tfhd, trun, piffUuidBox)))
        val segment = concat(moof, box("mdat", encryptedVideoPayload))

        val decrypted = Mp4CencDecryptor.processSegment(segment, clearKeys, trackMap, videoScope)
        val actualPlain = decrypted.copyOfRange(moof.size + 8, moof.size + 8 + plainVideoPayload.size)
        assertArrayEquals(plainVideoPayload, actualPlain)
        assertFalse(String(decrypted, 0, moof.size, Charsets.ISO_8859_1).contains("uuid"))
    }
}
