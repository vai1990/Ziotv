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

        // 1. Build minimal encrypted init segment (moov -> trak -> tkhd + mdia/minf/stbl/stsd/encv/sinf)
        val tkhdPayload = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0) // version 0 + flags
            putInt(0) // creation
            putInt(0) // modification
            putInt(1) // trackId = 1
            putInt(0)
            putInt(0)
        }.array()

        val frma = box("frma", "avc1".toByteArray(Charsets.ISO_8859_1))
        val schmPayload = concat(ByteArray(4), "cenc".toByteArray(Charsets.ISO_8859_1), ByteArray(4))
        val schm = box("schm", schmPayload)
        val tencPayload = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0) // version 0 + flags
            put(0)    // reserved
            put(0)    // pattern
            put(1)    // isProtected = 1
            put(8)    // ivSize = 8
            put(kidBytes)
        }.array()
        val schi = box("schi", box("tenc", tencPayload))
        val sinf = box("sinf", concat(frma, schm, schi))

        val encvPayload = concat(ByteArray(78), sinf)
        val encv = box("encv", encvPayload)
        val stsd = box("stsd", concat(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(0).putInt(1).array(), encv))
        val stbl = box("stbl", stsd)
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", concat(box("tkhd", tkhdPayload), mdia))
        val pssh = box("pssh", ByteArray(20))
        val initSegment = concat(box("ftyp", "isom".toByteArray()), box("moov", concat(trak, pssh)))

        val clearKeys = mapOf(kidHex to keyBytes)
        val trackMap = ConcurrentHashMap<Int, TrackEncryptionInfo>()

        val decryptedInit = Mp4CencDecryptor.processSegment(initSegment, clearKeys, trackMap)
        assertEquals(initSegment.size, decryptedInit.size)
        val initAsLatin = String(decryptedInit, Charsets.ISO_8859_1)
        assertFalse(initAsLatin.contains("encv"))
        assertFalse(initAsLatin.contains("sinf"))
        assertFalse(initAsLatin.contains("pssh"))
        assertTrue(initAsLatin.contains("avc1"))
        assertEquals(kidHex, trackMap[1]?.defaultKidHex)
        assertEquals(8, trackMap[1]?.defaultPerSampleIvSize)

        // 2. Build encrypted media segment (moof + mdat) with 1 sample having 6 clear bytes + 32 encrypted bytes
        val clearPrefix = byteArrayOf(0, 0, 0, 1, 0x65, 0x88.toByte())
        val plainBody = "Hello PlusTV Direct Web Playback".toByteArray(Charsets.UTF_8) // 32 bytes
        val expectedPlainSample = concat(clearPrefix, plainBody)

        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv16))
        val encryptedBody = cipher.doFinal(plainBody)
        val encryptedSample = concat(clearPrefix, encryptedBody)

        val tfhd = box("tfhd", ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(0x020000).putInt(1).array())
        // senc with flags=0x02 (subsample encryption), 1 sample, 8-byte IV, 1 subsample (clear=6, enc=32)
        val sencPayload = ByteBuffer.allocate(8 + 8 + 2 + 6).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x000002)
            putInt(1)
            put(iv8)
            putShort(1)
            putShort(clearPrefix.size.toShort())
            putInt(encryptedBody.size)
        }.array()
        val senc = box("senc", sencPayload)

        // Precompute trun size (8 hdr + 4 flags + 4 count + 4 dataOffset + 4 sampleSize = 24)
        val trunSize = 24
        val moofSize = 8 + 8 + tfhd.size + trunSize + senc.size
        val dataOffsetToMdatPayload = moofSize + 8

        val trun = box("trun", ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x000201) // data_offset_present + sample_size_present
            putInt(1)
            putInt(dataOffsetToMdatPayload)
            putInt(encryptedSample.size)
        }.array())
        val traf = box("traf", concat(tfhd, trun, senc))
        val moof = box("moof", traf)
        assertEquals(moofSize, moof.size)
        val mdat = box("mdat", encryptedSample)
        val mediaSegment = concat(moof, mdat)

        val decryptedMedia = Mp4CencDecryptor.processSegment(mediaSegment, clearKeys, trackMap)
        assertEquals(mediaSegment.size, decryptedMedia.size)
        val mdatPayloadStart = moof.size + 8
        val actualPlainSample = decryptedMedia.copyOfRange(mdatPayloadStart, mdatPayloadStart + expectedPlainSample.size)
        assertArrayEquals(expectedPlainSample, actualPlainSample)
        assertFalse(String(decryptedMedia, 0, moof.size, Charsets.ISO_8859_1).contains("senc"))
    }
}
