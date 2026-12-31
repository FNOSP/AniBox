package com.anibox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvLogReportProtocolTest {

    @Test
    fun `encrypt and decrypt large tv log payload roundtrip succeeds and compresses strongly`() {
        val key = TvPairingProtocol.generateSecretKey()
        val repeatedLines = buildString {
            repeat(800) { idx ->
                appendLine("12-31 13:45:${"%02d".format(idx % 60)}.123 E/AniBoxTV: ExoPlayer decoder error frame=$idx server=http://192.168.1.10:5666")
            }
        }
        val original = TvLogReportPayload(
            tvDevice = "客厅索尼电视",
            tvModel = "Sony BRAVIA XR",
            tvAppVersion = "1.0.0",
            tvBuildCode = 1,
            tvOsDesc = "Android TV 12",
            tvArch = "arm64-v8a",
            triggerSource = "点播播放报错",
            errorSummary = "[TV播放] ExoPlayer 硬解初始化失败",
            errorCount = 3,
            logText = repeatedLines,
            capturedAtMs = 1_767_160_000_000L,
        )

        val blob = TvPairingProtocol.encryptTvLogPayload(key, original)
        // GZIP 压缩后 Base64 密文应远小于原始日志长度且远小于 128KB 中继上限
        assertTrue("期望压缩后密文大幅缩小，实际=${blob.cipher.length}", blob.cipher.length < 20_000)

        val decoded = TvPairingProtocol.decryptTvLogPayload(key, blob.cipher, blob.iv).getOrThrow()
        assertEquals(original, decoded)
    }

    @Test
    fun `decrypt tv log payload fails with wrong key or tampered cipher`() {
        val key1 = TvPairingProtocol.generateSecretKey()
        val key2 = TvPairingProtocol.generateSecretKey()
        val original = TvLogReportPayload(
            tvDevice = "测试电视",
            errorSummary = "网络超时",
            logText = "sample log text",
        )
        val blob = TvPairingProtocol.encryptTvLogPayload(key1, original)

        val wrongKeyRes = TvPairingProtocol.decryptTvLogPayload(key2, blob.cipher, blob.iv)
        assertTrue(wrongKeyRes.isFailure)

        val tampered = if (blob.cipher.first() == 'A') "B" + blob.cipher.drop(1) else "A" + blob.cipher.drop(1)
        val tamperedRes = TvPairingProtocol.decryptTvLogPayload(key1, tampered, blob.iv)
        assertTrue(tamperedRes.isFailure)
    }

    @Test
    fun `diagnostics redactor masks credentials phones emails while keeping lan address`() {
        val raw = """
            server=http://192.168.50.8:5666/v/api
            Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secretpayload
            {"password":"MyPass123","token":"tok_abc12345","nasAuthCode":"ABK1_secret99"}
            url=https://nas.example.com/play?token=xyz987&id=42
            phone=13812345678 email=user@example.com
        """.trimIndent()

        val safe = DiagnosticsRedactor.redact(raw)
        assertTrue(safe.contains("http://192.168.50.8:5666/v/api"))
        assertFalse(safe.contains("secretpayload"))
        assertFalse(safe.contains("MyPass123"))
        assertFalse(safe.contains("tok_abc12345"))
        assertFalse(safe.contains("ABK1_secret99"))
        assertFalse(safe.contains("xyz987"))
        assertFalse(safe.contains("13812345678"))
        assertFalse(safe.contains("user@example.com"))
        assertTrue(safe.contains("[REDACTED]"))
        assertTrue(safe.contains("[PHONE_REDACTED]"))
        assertTrue(safe.contains("[EMAIL_REDACTED]"))
    }

    @Test
    fun `parseQrContent rejects unknown purpose instead of silently falling back to login`() {
        val key = TvPairingProtocol.generateSecretKey()
        val qr = TvPairingProtocol.encodeQrContent(
            TvPairQrPayload(
                pairId = "abcdef0123456789abcdef01",
                purpose = "future_unknown_mode",
                secretKey = key,
                expiresAtMs = System.currentTimeMillis() + 60_000L,
            ),
        )
        val parsed = TvPairingProtocol.parseQrContent(qr)
        assertTrue("未知 purpose 必须明确报错提示更新，不能静默回退登录", parsed.isFailure)
    }
}
