package com.example

import com.example.stream.ChannelParser
import com.example.stream.ClearKeyDrmHelper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamResolverDiagnosticTest {

    @Test
    fun parsesBothChannelSchemasAndCommaSeparatedClearKeys() {
        val sampleJson = """
            [
              {
                "key": "65783311644973348f359dc154bb41db",
                "keyId": "6f7b7241b2935a909d389fe318e5baaa",
                "language": "HINDI",
                "channel_id": "1132",
                "channel_url": "https://jiotvpllive.cdn.jio.com/bpk-tv/Star_Plus_HD_BTS/WDVLive/index.mpd",
                "channel_logo": "https://jiotvimages.cdn.jio.com/dare_images/images/Star_Plus_HD.png",
                "channel_name": "Star Plus HD",
                "channel_genre": "Entertainment"
              },
              {
                "cat": "Entertainment",
                "url": "https://live-dangal.akamaized.net/liveabr/playlist.m3u8",
                "logo": "https://example.com/dangal.png",
                "name": "Dangal",
                "key_url": "https://example.com/key"
              },
              {
                "channel_id": "901",
                "channel_name": "SET HD",
                "channel_url": "https://sliv.tgaadi.workers.dev/mpd/123",
                "keyId": "bcf05cebf2fa54d88c616ec4e0ee9f3f:4d472e18de3e253e42cd38d28fc4bb18,28b4378cd69a5c528751e41ad0c4f8ef:d5c47fdb05578c155b5d7b75909df84f"
              }
            ]
        """.trimIndent()

        val channels = ChannelParser.parseChannelList(sampleJson)
        assertEquals(3, channels.size)
        assertEquals("1132", channels[0].id)
        assertEquals("Star Plus HD", channels[0].name)
        assertEquals("https://jiotvpllive.cdn.jio.com/bpk-tv/Star_Plus_HD_BTS/WDVLive/index.mpd", channels[0].url)

        assertEquals(2, channels[2].allKeys.size)
        val payload = ClearKeyDrmHelper.buildClearKeyPayload(allKeys = channels[2].allKeys)
        assertNotNull(payload)
        val json = JSONObject(payload!!)
        assertEquals(2, json.getJSONArray("keys").length())
        assertTrue(ClearKeyDrmHelper.normalizeCookie("Cookie: __hdnea__=st=1~hmac=xyz; Path=/").startsWith("__hdnea__="))
    }
}
