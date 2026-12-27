package com.anibox.core.network

import com.anibox.core.model.FnSession
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * AniBox TV <-> AniBox 手机端专属动态配对用途。
 */
enum class TvPairPurpose(val wire: String, val displayName: String) {
    LOGIN("login", "扫码授权登录"),
    CONFIG("config", "同步直播与服务配置"),
    SEARCH("search", "远程推送搜片词"),
    ;

    companion object {
        fun fromWire(raw: String?): TvPairPurpose =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: LOGIN
    }
}

/**
 * 嵌入在 TV 端动态二维码中的紧凑配对载荷（仅由 AniBox 手机端识别解析）。
 * 每次刷新重新生成随机 id、一次性密钥 k 与过期时间 exp，绝不固定。
 */
@Serializable
data class TvPairQrPayload(
    @SerialName("v") val version: Int = TvPairingProtocol.PROTOCOL_VERSION,
    @SerialName("id") val pairId: String,
    @SerialName("p") val purpose: String,
    @SerialName("h") val hosts: List<String>,
    @SerialName("pt") val port: Int,
    @SerialName("k") val secretKey: String,
    @SerialName("exp") val expiresAtMs: Long,
    @SerialName("dev") val tvDevice: String = "AniBox TV",
) {
    val parsedPurpose: TvPairPurpose
        get() = TvPairPurpose.fromWire(purpose)

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs
}

/**
 * 手机扫码后向 TV 端发起的握手通知（触发电视端即时切出「手机已扫码，待确认」浮层）。
 */
@Serializable
data class TvPairHandshakeBody(
    val mobileDevice: String = "AniBox 手机端",
    val mobileUser: String = "",
    val mobileLoggedIn: Boolean = false,
)

/**
 * 手机端确认授权后提交给 TV 端的签名载荷。
 */
@Serializable
data class TvPairCommitBody(
    val mode: String, // "session" | "credentials" | "config" | "search"
    val session: FnSession? = null,
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val nasBaseUrl: String = "",
    val nasAuthCode: String = "",
    val customM3uUrl: String = "",
    val customDanmuUrl: String = "",
    val keyword: String = "",
    val mobileDevice: String = "AniBox 手机端",
)

/**
 * TV 端返回给手机端的统一 JSON 响应。
 */
@Serializable
data class TvPairApiResponse(
    val ok: Boolean,
    val code: String = if (ok) "OK" else "ERROR",
    val msg: String = "",
    val tvDevice: String = "",
    val purpose: String = "",
)

/**
 * AniBox 专属 TV 扫码联动协议编解码与 HMAC-SHA256 签名工具（TV 端与手机端共享单一事实源）：
 * - 使用专属自定义 Scheme：`anibox-tv://pair/v1?d=<Base64URL>`；
 * - 普通浏览器/微信/系统相机扫描无法打开任何网页，仅 AniBox 手机端内置扫一扫可识别并签名授权；
 * - 每次生成均含随机 pairId、一次性 secretKey 与有限有效期（默认 180 秒），绝不固定复用。
 */
object TvPairingProtocol {
    const val PROTOCOL_VERSION = 1
    const val SCHEME_PREFIX = "anibox-tv://pair/v1?d="
    const val CLIENT_HEADER = "X-AniBox-Client"
    const val CLIENT_VALUE = "anibox-mobile/1"
    const val PAIR_ID_HEADER = "X-AniBox-Pair-Id"
    const val TIMESTAMP_HEADER = "X-AniBox-Ts"
    const val SIGNATURE_HEADER = "X-AniBox-Sig"
    const val PATH_HANDSHAKE = "/anibox-tv/v1/handshake"
    const val PATH_COMMIT = "/anibox-tv/v1/commit"
    const val DEFAULT_TTL_MS = 180_000L
    const val MAX_CLOCK_SKEW_MS = 120_000L

    private val random = SecureRandom()

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun generatePairId(): String {
        val bytes = ByteArray(8)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun generateSecretKey(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun encodeQrContent(payload: TvPairQrPayload): String {
        val raw = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        return "$SCHEME_PREFIX$encoded"
    }

    /**
     * 解析二维码内容。非 AniBox TV 专属码、格式损坏或缺少关键字段时一律返回失败并附明确中文提示。
     */
    fun parseQrContent(rawText: String): Result<TvPairQrPayload> = runCatching {
        val trimmed = rawText.trim()
        require(trimmed.startsWith(SCHEME_PREFIX)) {
            "请使用 AniBox 手机端扫描 AniBox TV 页面中的专属二维码"
        }
        val b64 = trimmed.removePrefix(SCHEME_PREFIX).trim()
        require(b64.isNotEmpty()) { "二维码内容不完整" }
        val decodedBytes = Base64.getUrlDecoder().decode(b64)
        val payload = json.decodeFromString<TvPairQrPayload>(decodedBytes.toString(Charsets.UTF_8))
        require(payload.version == PROTOCOL_VERSION) {
            "电视端协议版本（v${payload.version}）暂不支持，请更新客户端"
        }
        require(payload.pairId.isNotBlank() && payload.secretKey.isNotBlank()) { "二维码凭证缺失" }
        require(payload.port in 1..65535 && payload.hosts.isNotEmpty()) { "二维码未包含有效的局域网连接地址" }
        payload
    }

    fun signRequest(
        secretKey: String,
        pairId: String,
        timestampMs: Long,
        method: String,
        path: String,
        bodyBytes: ByteArray,
    ): String {
        val bodyHash = sha256Hex(bodyBytes)
        val canonical = "ANIBOX_TV_PAIR_V1|$pairId|$timestampMs|${method.uppercase()}|$path|$bodyHash"
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun verifyRequest(
        secretKey: String,
        expectedPairId: String,
        headerClient: String,
        headerPairId: String,
        headerTs: String,
        headerSig: String,
        method: String,
        path: String,
        bodyBytes: ByteArray,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!headerClient.startsWith("anibox-mobile/")) return false
        if (headerPairId != expectedPairId) return false
        val ts = headerTs.toLongOrNull() ?: return false
        if (kotlin.math.abs(nowMs - ts) > MAX_CLOCK_SKEW_MS) return false
        if (headerSig.length != 64) return false
        val expected = signRequest(secretKey, expectedPairId, ts, method, path, bodyBytes)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            headerSig.lowercase().toByteArray(Charsets.UTF_8),
        )
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
