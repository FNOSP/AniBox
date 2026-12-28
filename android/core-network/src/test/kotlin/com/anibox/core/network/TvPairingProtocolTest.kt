package com.anibox.core.network

import com.anibox.core.model.FnSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPairingProtocolTest {

    @Test
    fun encodeAndParseV2RoundTrip() {
        val now = System.currentTimeMillis()
        val payload = TvPairQrPayload(
            pairId = "0123456789abcdef01234567",
            purpose = TvPairPurpose.LOGIN.wire,
            secretKey = TvPairingProtocol.generateSecretKey(),
            expiresAtMs = now + 180_000L,
            tvDevice = "客厅电视",
        )
        val encoded = TvPairingProtocol.encodeQrContent(payload)
        assertTrue(encoded.startsWith(TvPairingProtocol.SCHEME_PREFIX))
        assertFalse(encoded.startsWith("http://"))
        assertEquals(TvPairingProtocol.DEFAULT_RELAY_BASE_URL, payload.effectiveRelayBase)

        val parsed = TvPairingProtocol.parseQrContent(encoded).getOrThrow()
        assertEquals(payload, parsed)
        assertEquals(TvPairPurpose.LOGIN, parsed.parsedPurpose)
        assertFalse(parsed.isExpired(now + 10_000L))
        assertTrue(parsed.isExpired(now + 181_000L))
    }

    @Test
    fun rejectNonAniBoxOrLegacyV1QrCode() {
        assertTrue(TvPairingProtocol.parseQrContent("http://192.168.1.10:18666/?tab=login").isFailure)
        assertTrue(TvPairingProtocol.parseQrContent("https://example.com/login").isFailure)
        assertTrue(TvPairingProtocol.parseQrContent("anibox-tv://pair/v1?d=abc").isFailure)
    }

    @Test
    fun aes256GcmRoundTripAndTamperRejection() {
        val key = TvPairingProtocol.generateSecretKey()
        val wrongKey = TvPairingProtocol.generateSecretKey()
        assertNotEquals(key, wrongKey)

        val pairId = "aabbccddeeff001122334455"
        val body = TvPairCommitBody(
            mode = "session",
            session = FnSession(
                server = "http://192.168.31.170:17777",
                username = "EIKO",
                token = "demo-token-xyz",
                lanServer = "http://192.168.31.170:17777",
                wanServer = "https://nas.example.com:5667",
            ),
            nasBaseUrl = "http://192.168.31.170:8096",
            nasAuthCode = "ABK1_demo",
            mobileDevice = "OnePlus 13",
        )

        val blob = TvPairingProtocol.encryptCommitBody(key, pairId, "login", body)
        assertFalse(blob.cipher.contains("EIKO"))
        assertFalse(blob.cipher.contains("demo-token-xyz"))

        val decrypted = TvPairingProtocol.decryptCommitBody(key, pairId, "login", blob.cipher, blob.iv).getOrThrow()
        assertEquals(body, decrypted)

        // 错误密钥解密必须失败
        assertTrue(TvPairingProtocol.decryptCommitBody(wrongKey, pairId, "login", blob.cipher, blob.iv).isFailure)
        // 跨会话 pairId 或 purpose 不匹配（AAD 校验）必须失败
        assertTrue(TvPairingProtocol.decryptCommitBody(key, "otherpairid", "login", blob.cipher, blob.iv).isFailure)
        assertTrue(TvPairingProtocol.decryptCommitBody(key, pairId, "config", blob.cipher, blob.iv).isFailure)
        // 篡改密文首字节必须失败（避开无填充 Base64 尾字符低位零填充）
        val tampered = (if (blob.cipher.first() == 'A') 'B' else 'A') + blob.cipher.drop(1)
        assertTrue(TvPairingProtocol.decryptCommitBody(key, pairId, "login", tampered, blob.iv).isFailure)
    }

    @Test
    fun syncOnlineSourcesRoundTrip() {
        val key = TvPairingProtocol.generateSecretKey()
        val pairId = "11223344556677889900aabb"
        val body = TvPairCommitBody(
            mode = "config",
            tvboxSyncProvided = true,
            tvboxPanelEnabled = true,
            tvboxLastConfigUrl = "https://example.com/tvbox.json",
            tvboxVodSources = listOf(
                TvboxVodSource(
                    id = "builtin_modu",
                    name = "魔都动漫",
                    kind = TvboxSourceKind.MACCMS,
                    api = "https://www.mdzyapi.com/api.php/provide/vod",
                    enabled = true,
                ),
                TvboxVodSource(
                    id = "custom_csp",
                    name = "巴士动漫",
                    kind = TvboxSourceKind.CSP,
                    api = "csp_Dm84Guard",
                    jar = "https://example.com/spider.jar",
                    enabled = false,
                ),
            ),
            tvboxLiveSources = listOf(
                TvboxLiveSource(name = "备用直播", url = "https://example.com/live.m3u"),
            ),
            mobileDevice = "OnePlus 13",
        )

        val blob = TvPairingProtocol.encryptCommitBody(key, pairId, "config", body)
        val decrypted = TvPairingProtocol.decryptCommitBody(key, pairId, "config", blob.cipher, blob.iv).getOrThrow()
        assertEquals(body, decrypted)
        assertTrue(decrypted.tvboxSyncProvided)
        assertTrue(decrypted.tvboxPanelEnabled)
        assertEquals(2, decrypted.tvboxVodSources.size)
        assertEquals(1, decrypted.tvboxLiveSources.size)
    }
}
