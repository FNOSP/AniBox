package com.anibox.core.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64
import java.util.Random

class CompatBase64Test {
    @Test
    fun matchesJdkStandardAndUrlEncodersAcrossSizes() {
        val rng = Random(20261231L)
        for (size in 0..64) {
            val raw = ByteArray(size).also { rng.nextBytes(it) }

            val jdkStd = Base64.getEncoder().encodeToString(raw)
            val compatStd = CompatBase64.encode(raw)
            assertEquals("std encode mismatch at size=$size", jdkStd, compatStd)
            assertArrayEquals("std decode mismatch at size=$size", raw, CompatBase64.decode(compatStd))

            val jdkUrl = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
            val compatUrl = CompatBase64.encodeUrlNoPad(raw)
            assertEquals("url encode mismatch at size=$size", jdkUrl, compatUrl)
            assertArrayEquals("url decode mismatch at size=$size", raw, CompatBase64.decodeUrl(compatUrl))
        }
    }

    @Test
    fun handlesUrlSpecialCharsAndWhitespace() {
        val bytes = byteArrayOf(0xFB.toByte(), 0xEF.toByte(), 0xFF.toByte(), 0x00, 0x3F)
        val urlEncoded = CompatBase64.encodeUrlNoPad(bytes)
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), urlEncoded)
        assertArrayEquals(bytes, CompatBase64.decodeUrl("  $urlEncoded\r\n"))
    }
}
