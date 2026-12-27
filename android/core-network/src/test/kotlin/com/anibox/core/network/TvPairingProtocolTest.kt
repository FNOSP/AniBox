package com.anibox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPairingProtocolTest {

    @Test
    fun encodeAndParseRoundTrip() {
        val now = System.currentTimeMillis()
        val payload = TvPairQrPayload(
            pairId = TvPairingProtocol.generatePairId(),
            purpose = TvPairPurpose.LOGIN.wire,
            hosts = listOf("192.168.1.25", "192.168.50.8"),
            port = 43210,
            secretKey = TvPairingProtocol.generateSecretKey(),
            expiresAtMs = now + 180_000L,
            tvDevice = "客厅电视",
        )
        val encoded = TvPairingProtocol.encodeQrContent(payload)
        assertTrue(encoded.startsWith(TvPairingProtocol.SCHEME_PREFIX))
        assertFalse(encoded.startsWith("http://"))

        val parsed = TvPairingProtocol.parseQrContent(encoded).getOrThrow()
        assertEquals(payload, parsed)
        assertEquals(TvPairPurpose.LOGIN, parsed.parsedPurpose)
        assertFalse(parsed.isExpired(now + 10_000L))
        assertTrue(parsed.isExpired(now + 181_000L))
    }

    @Test
    fun rejectNonAniBoxHttpQrCode() {
        val res1 = TvPairingProtocol.parseQrContent("http://192.168.1.10:18666/?tab=login")
        assertTrue(res1.isFailure)

        val res2 = TvPairingProtocol.parseQrContent("https://example.com/login")
        assertTrue(res2.isFailure)
    }

    @Test
    fun dynamicTokensNeverRepeat() {
        val id1 = TvPairingProtocol.generatePairId()
        val id2 = TvPairingProtocol.generatePairId()
        val k1 = TvPairingProtocol.generateSecretKey()
        val k2 = TvPairingProtocol.generateSecretKey()
        assertNotEquals(id1, id2)
        assertNotEquals(k1, k2)
    }

    @Test
    fun hmacSignatureVerifiesAndRejectsTampering() {
        val pairId = TvPairingProtocol.generatePairId()
        val secret = TvPairingProtocol.generateSecretKey()
        val ts = 1_760_000_000_000L
        val body = """{"mode":"search","keyword":"芙莉莲"}""".toByteArray(Charsets.UTF_8)
        val sig = TvPairingProtocol.signRequest(secret, pairId, ts, "POST", TvPairingProtocol.PATH_COMMIT, body)

        assertTrue(
            TvPairingProtocol.verifyRequest(
                secretKey = secret,
                expectedPairId = pairId,
                headerClient = TvPairingProtocol.CLIENT_VALUE,
                headerPairId = pairId,
                headerTs = ts.toString(),
                headerSig = sig,
                method = "POST",
                path = TvPairingProtocol.PATH_COMMIT,
                bodyBytes = body,
                nowMs = ts + 5_000L,
            ),
        )

        // 篡改 body 必须失败
        val tampered = """{"mode":"search","keyword":"篡改"}""".toByteArray(Charsets.UTF_8)
        assertFalse(
            TvPairingProtocol.verifyRequest(
                secretKey = secret,
                expectedPairId = pairId,
                headerClient = TvPairingProtocol.CLIENT_VALUE,
                headerPairId = pairId,
                headerTs = ts.toString(),
                headerSig = sig,
                method = "POST",
                path = TvPairingProtocol.PATH_COMMIT,
                bodyBytes = tampered,
                nowMs = ts + 5_000L,
            ),
        )

        // 非手机端 Client 头必须失败
        assertFalse(
            TvPairingProtocol.verifyRequest(
                secretKey = secret,
                expectedPairId = pairId,
                headerClient = "Mozilla/5.0",
                headerPairId = pairId,
                headerTs = ts.toString(),
                headerSig = sig,
                method = "POST",
                path = TvPairingProtocol.PATH_COMMIT,
                bodyBytes = body,
                nowMs = ts + 5_000L,
            ),
        )

        // 超过时钟偏移窗口必须失败
        assertFalse(
            TvPairingProtocol.verifyRequest(
                secretKey = secret,
                expectedPairId = pairId,
                headerClient = TvPairingProtocol.CLIENT_VALUE,
                headerPairId = pairId,
                headerTs = ts.toString(),
                headerSig = sig,
                method = "POST",
                path = TvPairingProtocol.PATH_COMMIT,
                bodyBytes = body,
                nowMs = ts + 300_000L,
            ),
        )
    }
}
