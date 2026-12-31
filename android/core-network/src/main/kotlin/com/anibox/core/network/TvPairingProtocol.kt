package com.anibox.core.network

import com.anibox.core.model.FnSession
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AniBox TV <-> AniBox 手机端专属动态配对用途。
 */
enum class TvPairPurpose(val wire: String, val displayName: String) {
    LOGIN("login", "扫码授权登录"),
    CONFIG("config", "同步直播、短剧与服务配置"),
    SEARCH("search", "远程推送搜片词"),
    LOG_REPORT("log_report", "扫码发布电视报错日志"),
    ;

    companion object {
        fun fromWireOrNull(raw: String?): TvPairPurpose? =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }

        fun fromWire(raw: String?): TvPairPurpose =
            fromWireOrNull(raw) ?: LOGIN
    }
}

/**
 * 嵌入在 TV 端动态二维码中的跨网配对载荷（v2 端到端加密协议，仅 AniBox 手机端可识别）：
 * - 对称密钥 k（AES-256）由 TV 本地随机生成，绝不上传云端中继；
 * - 不携带任何局域网 IP 或端口，手机使用 5G / 不同 Wi-Fi 扫任意网络电视或模拟器均可直连。
 */
@Serializable
data class TvPairQrPayload(
    @SerialName("v") val version: Int = TvPairingProtocol.PROTOCOL_VERSION,
    @SerialName("id") val pairId: String,
    @SerialName("p") val purpose: String,
    @SerialName("k") val secretKey: String,
    @SerialName("exp") val expiresAtMs: Long,
    @SerialName("dev") val tvDevice: String = "AniBox TV",
    @SerialName("r") val relayBase: String = "",
) {
    val parsedPurpose: TvPairPurpose
        get() = TvPairPurpose.fromWire(purpose)

    val effectiveRelayBase: String
        get() = relayBase.trim().trimEnd('/').ifBlank { TvPairingProtocol.DEFAULT_RELAY_BASE_URL }

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs
}

/**
 * 手机端确认授权后的明文载荷（仅在手机与电视端本地存在，传输经 AES-256-GCM 密文封装）。
 */
@Serializable
data class TvPairCommitBody(
    val mode: String, // "session" | "credentials" | "config" | "search" | "log_report_ack"
    val session: FnSession? = null,
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val nasBaseUrl: String = "",
    val nasAuthCode: String = "",
    val customM3uUrl: String = "",
    val customDanmuUrl: String = "",
    val tvboxSyncProvided: Boolean = false,
    val tvboxPanelEnabled: Boolean = false,
    val tvboxLastConfigUrl: String = "",
    val tvboxVodSources: List<TvboxVodSource> = emptyList(),
    val tvboxLiveSources: List<TvboxLiveSource> = emptyList(),
    val keyword: String = "",
    val ticketId: String = "",
    val ticketSummary: String = "",
    val mobileDevice: String = "AniBox 手机端",
)

data class TvEncryptedBlob(
    val cipher: String,
    val iv: String,
)

@Serializable
data class TvRelayCreateRequest(
    val purpose: String,
    val tvDevice: String,
    val tvCipher: String = "",
    val tvIv: String = "",
)

@Serializable
data class TvRelayCreateResponse(
    val ok: Boolean = false,
    val code: String = "",
    val msg: String = "",
    val pairId: String = "",
    val tvToken: String = "",
    val purpose: String = "",
    val tvDevice: String = "",
    val expiresAtMs: Long = 0L,
)

@Serializable
data class TvRelayHandshakeRequest(
    val pairId: String,
    val mobileDevice: String = "AniBox 手机端",
    val mobileUser: String = "",
)

@Serializable
data class TvRelayCommitRequest(
    val pairId: String,
    val cipher: String,
    val iv: String,
    val mobileDevice: String = "AniBox 手机端",
)

@Serializable
data class TvRelayPollResponse(
    val ok: Boolean = false,
    val code: String = "",
    val msg: String = "",
    val status: String = "",
    val purpose: String = "",
    val seq: Int = 0,
    val cipher: String = "",
    val iv: String = "",
    val mobileDevice: String = "",
    val mobileUser: String = "",
    val expiresAtMs: Long = 0L,
)

@Serializable
data class TvPairApiResponse(
    val ok: Boolean = false,
    val code: String = if (ok) "OK" else "ERROR",
    val msg: String = "",
    val tvDevice: String = "",
    val purpose: String = "",
    val expiresAtMs: Long = 0L,
    val seq: Int = 0,
    val tvCipher: String = "",
    val tvIv: String = "",
)

/**
 * AniBox 专属跨网 TV 扫码联动协议 v2（零知识端到端加密）：
 * - 自定义 Scheme：`anibox-tv://pair/v2?d=<Base64URL>`（非 HTTP 网址，微信/相机扫不出内容）；
 * - 通过官网云端中继（`https://690075.xyz/api/rc/tv-pair/`）实现跨网络互通，手机 5G/Wi-Fi 随时可扫；
 * - 传输载荷采用 AES-256-GCM 端到端加密（密钥仅在屏幕二维码与手机间流转，中继服务器仅存密文且阅后即焚）。
 */
object TvPairingProtocol {
    const val PROTOCOL_VERSION = 2
    const val SCHEME_PREFIX = "anibox-tv://pair/v2?d="
    const val DEFAULT_RELAY_BASE_URL = "https://690075.xyz"
    const val CLIENT_HEADER = "X-AniBox-Client"
    const val CAPABILITIES_HEADER = "X-AniBox-Capabilities"
    const val TV_CLIENT_VALUE = "anibox-tv/2.1"
    const val MOBILE_CLIENT_VALUE = "anibox-mobile/2.1"
    const val MOBILE_CAPABILITIES_VALUE = "login,config,search,log_report"
    const val TV_TOKEN_HEADER = "X-AniBox-Tv-Token"
    const val PATH_CREATE = "/api/rc/tv-pair/create"
    const val PATH_HANDSHAKE = "/api/rc/tv-pair/handshake"
    const val PATH_COMMIT = "/api/rc/tv-pair/commit"
    const val PATH_POLL = "/api/rc/tv-pair/poll"
    const val DEFAULT_TTL_MS = 600_000L
    const val MANUAL_REFRESH_COOLDOWN_MS = 10_000L

    private const val AES_KEY_BYTES = 32
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private val random = SecureRandom()

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    /** 生成 256-bit 端到端对称加密密钥（Base64URL 无填充，仅本地保留与扫码传递）。 */
    fun generateSecretKey(): String {
        val bytes = ByteArray(AES_KEY_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun encodeQrContent(payload: TvPairQrPayload): String {
        val raw = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        return "$SCHEME_PREFIX$encoded"
    }

    /**
     * 解析二维码内容。非 AniBox TV 专属码、旧版局域网码或格式损坏时返回明确中文提示。
     */
    fun parseQrContent(rawText: String): Result<TvPairQrPayload> = runCatching {
        val trimmed = rawText.trim()
        if (trimmed.startsWith("anibox-tv://pair/v1?")) {
            error("电视端版本较旧，请将 AniBox TV 更新至最新版后重新扫码")
        }
        require(trimmed.startsWith(SCHEME_PREFIX)) {
            "请使用 AniBox 手机端扫描 AniBox TV 页面中的专属二维码"
        }
        val b64 = trimmed.removePrefix(SCHEME_PREFIX).trim()
        require(b64.isNotEmpty()) { "二维码内容不完整" }
        val decodedBytes = Base64.getUrlDecoder().decode(b64)
        val payload = json.decodeFromString<TvPairQrPayload>(decodedBytes.toString(Charsets.UTF_8))
        require(payload.version == PROTOCOL_VERSION) {
            "电视端配对协议版本（v${payload.version}）暂不支持，请更新客户端"
        }
        require(TvPairPurpose.fromWireOrNull(payload.purpose) != null) {
            "当前手机端暂不支持电视二维码用途（${payload.purpose}），请更新 AniBox 手机端"
        }
        require(payload.pairId.isNotBlank() && payload.secretKey.isNotBlank()) { "二维码凭证缺失" }
        val keyBytes = Base64.getUrlDecoder().decode(payload.secretKey)
        require(keyBytes.size == AES_KEY_BYTES) { "二维码加密密钥长度无效" }
        payload
    }

    /**
     * 手机端使用二维码中的 AES-256 密钥加密授权数据（AAD 绑定 pairId 与 purpose 防跨会话替换）。
     */
    fun encryptCommitBody(
        secretKeyB64: String,
        pairId: String,
        purpose: String,
        body: TvPairCommitBody,
    ): TvEncryptedBlob {
        val keyBytes = Base64.getUrlDecoder().decode(secretKeyB64)
        require(keyBytes.size == AES_KEY_BYTES) { "无效的加密密钥" }
        val iv = ByteArray(GCM_IV_BYTES)
        random.nextBytes(iv)
        val plaintext = json.encodeToString(body).toByteArray(Charsets.UTF_8)
        val aad = "ANIBOX_TV_PAIR_V2|$pairId|$purpose".toByteArray(Charsets.UTF_8)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val encrypted = cipher.doFinal(plaintext)

        val enc = Base64.getUrlEncoder().withoutPadding()
        return TvEncryptedBlob(
            cipher = enc.encodeToString(encrypted),
            iv = enc.encodeToString(iv),
        )
    }

    /**
     * TV 端使用本地持有的 AES-256 密钥解密云端中继取回的密文。
     */
    fun decryptCommitBody(
        secretKeyB64: String,
        pairId: String,
        purpose: String,
        cipherB64: String,
        ivB64: String,
    ): Result<TvPairCommitBody> = runCatching {
        val dec = Base64.getUrlDecoder()
        val keyBytes = dec.decode(secretKeyB64)
        val cipherBytes = dec.decode(cipherB64)
        val ivBytes = dec.decode(ivB64)
        require(keyBytes.size == AES_KEY_BYTES && ivBytes.size == GCM_IV_BYTES) { "密文参数无效" }

        val aad = "ANIBOX_TV_PAIR_V2|$pairId|$purpose".toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, ivBytes))
        cipher.updateAAD(aad)
        val plainBytes = cipher.doFinal(cipherBytes)
        json.decodeFromString<TvPairCommitBody>(plainBytes.toString(Charsets.UTF_8))
    }

    /**
     * TV 端将脱敏诊断日志包先 GZIP 压缩，再使用会话本地随机 AES-256 密钥进行 GCM 加密后上传中继。
     * 密钥仅流转于电视屏幕二维码与手机摄像头之间，中继服务器全程无法读取明文。
     */
    fun encryptTvLogPayload(
        secretKeyB64: String,
        payload: TvLogReportPayload,
    ): TvEncryptedBlob {
        val keyBytes = Base64.getUrlDecoder().decode(secretKeyB64)
        require(keyBytes.size == AES_KEY_BYTES) { "无效的加密密钥" }
        val iv = ByteArray(GCM_IV_BYTES)
        random.nextBytes(iv)
        val rawJson = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        val compressed = DiagnosticsGzip.compress(rawJson)
        val aad = "ANIBOX_TV_LOG_V2|${TvPairPurpose.LOG_REPORT.wire}".toByteArray(Charsets.UTF_8)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val encrypted = cipher.doFinal(compressed)

        val enc = Base64.getUrlEncoder().withoutPadding()
        return TvEncryptedBlob(
            cipher = enc.encodeToString(encrypted),
            iv = enc.encodeToString(iv),
        )
    }

    /**
     * 手机端扫码握手取回 TV 加密日志后，使用二维码中的 AES-256 密钥本地解密并 GZIP 解压还原。
     */
    fun decryptTvLogPayload(
        secretKeyB64: String,
        cipherB64: String,
        ivB64: String,
    ): Result<TvLogReportPayload> = runCatching {
        val dec = Base64.getUrlDecoder()
        val keyBytes = dec.decode(secretKeyB64)
        val cipherBytes = dec.decode(cipherB64)
        val ivBytes = dec.decode(ivB64)
        require(keyBytes.size == AES_KEY_BYTES && ivBytes.size == GCM_IV_BYTES) { "日志密文参数无效" }

        val aad = "ANIBOX_TV_LOG_V2|${TvPairPurpose.LOG_REPORT.wire}".toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, ivBytes))
        cipher.updateAAD(aad)
        val compressed = cipher.doFinal(cipherBytes)
        val plainBytes = DiagnosticsGzip.decompress(compressed)
        json.decodeFromString<TvLogReportPayload>(plainBytes.toString(Charsets.UTF_8))
    }
}
