package com.anibox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StrmUrlSanitizerTest {
    private val sampleUserStrmUrl =
        "http://192.168.110.46:5255/d/%E5%A4%B8%E5%85%8BTV/%E5%BD%B1%E9%9F%B3/%E5%8A%A8%E6%BC%AB/%E5%9B%BD%E6%BC%AB/X%20%20%E9%9B%AA%E4%B8%AD%E6%82%8D%E5%88%80%E8%A1%8C%EF%BC%88%E5%8A%A8%E6%BC%AB%EF%BC%89/S01E06.2026.2160p.WEB-DL.H265.8bit.HiFi2.0.3Audios.mp4?sign=ocyD6vGGspp03dB8Nm6DRlVYkBLuEwkQRrbPfxi5VNI=:0"

    @Test
    fun preservesAlreadyEncodedOpenListStrmUrlVerbatim() {
        assertEquals(sampleUserStrmUrl, StrmUrlSanitizer.sanitizeUrl(sampleUserStrmUrl))
        assertTrue(StrmUrlSanitizer.isPrivateUrl(sampleUserStrmUrl))
        assertTrue(StrmUrlSanitizer.looksLikeAlistOrOpenListUrl(sampleUserStrmUrl))
        assertFalse(StrmUrlSanitizer.looksLikeQuarkUrl(sampleUserStrmUrl))
        assertFalse(StrmUrlSanitizer.looksLike115Url(sampleUserStrmUrl))
    }

    @Test
    fun stripsBomAndEncodesRawSpacesAndChineseWithoutDoubleEncoding() {
        val raw = "\uFEFFhttp://192.168.110.46:5255/d/夸克TV/X  雪中悍刀行（动漫）/[2160p] S01E06.mp4?sign=abc=:0"
        val sanitized = StrmUrlSanitizer.sanitizeUrl(raw)
        assertFalse(sanitized.contains(' '))
        assertFalse(sanitized.contains('['))
        assertFalse(sanitized.contains(']'))
        assertTrue(sanitized.contains("X%20%20"))
        assertTrue(sanitized.endsWith("?sign=abc=:0"))
        // 再次清洗必须幂等
        assertEquals(sanitized, StrmUrlSanitizer.sanitizeUrl(sanitized))
    }

    @Test
    fun preservesIpv6HostBrackets() {
        val ipv6 = "http://[::1]:5255/d/test file.mp4?sign=1:0"
        assertEquals("http://[::1]:5255/d/test%20file.mp4?sign=1:0", StrmUrlSanitizer.sanitizeUrl(ipv6))
    }

    @Test
    fun extractsUrlFromBomPrefixedStrmText() {
        val content = "\uFEFF# comment line\n\n$sampleUserStrmUrl\n"
        assertEquals(sampleUserStrmUrl, StrmUrlSanitizer.extractUrlFromStrmText(content))
    }

    @Test
    fun detectsFake200JsonAndHtmlErrorPayloadsWhileAllowingMediaAndM3u8() {
        val openListErr = """{"code":401,"message":"sign invalid","data":null}""".toByteArray()
        assertNotNull(
            StrmUrlSanitizer.detectNonMediaPayloadError(sampleUserStrmUrl, "application/json; charset=utf-8", openListErr),
        )
        assertNotNull(
            StrmUrlSanitizer.detectNonMediaPayloadError(sampleUserStrmUrl, "text/plain", openListErr),
        )

        val htmlErr = "<!DOCTYPE html><html><body>502 Bad Gateway</body></html>".toByteArray()
        assertNotNull(
            StrmUrlSanitizer.detectNonMediaPayloadError(sampleUserStrmUrl, "text/html", htmlErr),
        )

        val mp4Header = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        assertNull(
            StrmUrlSanitizer.detectNonMediaPayloadError(sampleUserStrmUrl, "video/mp4", mp4Header),
        )
        assertNull(
            StrmUrlSanitizer.detectNonMediaPayloadError(sampleUserStrmUrl, "application/octet-stream", mp4Header),
        )

        val m3u8 = "#EXTM3U\n#EXT-X-VERSION:3\n0.ts\n".toByteArray()
        assertNull(
            StrmUrlSanitizer.detectNonMediaPayloadError("http://example.com/live/index.m3u8", "text/plain", m3u8),
        )
        assertTrue(StrmUrlSanitizer.looksLikeM3u8("http://example.com/stream", "text/plain", m3u8))
    }
}
