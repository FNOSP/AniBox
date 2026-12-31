package com.anibox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FnStreamRoutingPolicyTest {
    @Test
    fun buildMediaRangeUrlAppendsQualityIndexWhenNonNegative() {
        assertEquals(
            "http://192.168.1.10:5666/v/api/v1/media/range/m-1",
            FnStreamRoutingPolicy.buildMediaRangeUrl("http://192.168.1.10:5666/", "m-1"),
        )
        assertEquals(
            "http://192.168.1.10:5666/v/api/v1/media/range/m-1?direct_link_quality_index=0",
            FnStreamRoutingPolicy.buildMediaRangeUrl("http://192.168.1.10:5666/", "m-1", 0),
        )
        assertEquals(
            "http://192.168.1.10:5666/v/api/v1/media/range/m-1?direct_link_quality_index=2",
            FnStreamRoutingPolicy.buildMediaRangeUrl("http://192.168.1.10:5666", "m-1", 2),
        )
    }

    @Test
    fun buildWpM3u8UrlEncodesOriginalUrlAndOptionalAudioTrack() {
        val raw = "https://cdn.115.com/v/play.m3u8?k=abc&t=123"
        val proxied = FnStreamRoutingPolicy.buildWpM3u8Url("https://nas.example.com/", raw)
        assertTrue(proxied.startsWith("https://nas.example.com/v/api/v1/wp/m3u8?originalUrl="))
        assertTrue(proxied.contains("https%3A%2F%2Fcdn.115.com%2Fv%2Fplay.m3u8%3Fk%3Dabc%26t%3D123"))

        val withAudio = FnStreamRoutingPolicy.buildWpM3u8Url("https://nas.example.com", raw, 1)
        assertTrue(withAudio.contains("audio_track%3D1"))
    }

    @Test
    fun buildNasProxyFallbackHeadersAttachesWpHeaderAndBrowserUa() {
        val base = mapOf("Authorization" to "tok-1", "Cookie" to "Trim-MC-token=tok-1")
        val hdrs = FnStreamRoutingPolicy.buildNasProxyFallbackHeaders(base, """{"Cookie":["__puus=abc"]}""")
        assertEquals("tok-1", hdrs["Authorization"])
        assertEquals("""{"Cookie":["__puus=abc"]}""", hdrs["X-Wp-Header"])
        assertEquals(FnStreamRoutingPolicy.DEFAULT_WEB_USER_AGENT, hdrs["User-Agent"])

        val emptyWp = FnStreamRoutingPolicy.buildNasProxyFallbackHeaders(base, "{}")
        assertFalse(emptyWp.containsKey("X-Wp-Header"))
    }

    @Test
    fun looksLikeMediaContainerDetectsValidContainersAndRejectsHtmlJson() {
        // EBML / Matroska
        assertTrue(FnStreamRoutingPolicy.looksLikeMediaContainer(byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0x01, 0x00, 0x00, 0x00)))
        // ISO-BMFF ftyp
        assertTrue(FnStreamRoutingPolicy.looksLikeMediaContainer(byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70)))
        // MPEG-TS sync byte
        assertTrue(FnStreamRoutingPolicy.looksLikeMediaContainer(byteArrayOf(0x47, 0x40, 0x00, 0x10)))
        // HTML / JSON error payload
        assertFalse(FnStreamRoutingPolicy.looksLikeMediaContainer("<html><body>403</body></html>".toByteArray()))
        assertFalse(FnStreamRoutingPolicy.looksLikeMediaContainer("""{"code":403,"message":"denied"}""".toByteArray()))
    }

    @Test
    fun sniffHlsPrefixHandlesBomAndLeadingWhitespace() {
        assertTrue(FnStreamRoutingPolicy.sniffHlsPrefix("#EXTM3U\n#EXT-X-VERSION:3".toByteArray()))
        assertTrue(
            FnStreamRoutingPolicy.sniffHlsPrefix(
                byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "  \r\n#EXTM3U\n".toByteArray(),
            ),
        )
        assertFalse(FnStreamRoutingPolicy.sniffHlsPrefix(byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte())))
    }

    @Test
    fun formatHeadDiagnosticIncludesTransportStatusContentTypeAndHexAscii() {
        val text = FnStreamRoutingPolicy.formatHeadDiagnostic(
            transportTag = "cdn",
            reason = "HTTP 403",
            statusCode = 403,
            contentType = "text/html",
            mimeHint = null,
            head = "<html>deny".toByteArray(),
        )
        assertTrue(text.contains("[cdn] HTTP 403"))
        assertTrue(text.contains("http=403 ctype=text/html mime=-"))
        assertTrue(text.contains("3c68746d6c3e64656e79"))
        assertTrue(text.contains("(<html>deny)"))
    }
}
