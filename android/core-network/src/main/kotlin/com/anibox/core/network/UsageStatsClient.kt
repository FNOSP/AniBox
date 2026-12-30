package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * 匿名使用统计协议结果（单次 /ping 尝试）。
 */
data class UsageStatsPingOutcome(
    val ok: Boolean,
    val reportedDays: Int = 0,
    val endpointUsed: String = "",
    val error: String = "",
)

/**
 * AniBox 匿名使用统计客户端（与桌面端 `src-tauri/src/usage_stats.rs`、Web 端 `fpk/src/go/internal/stats/stats.go`
 * 及服务端 `stats-server/worker.js` 逐字段对齐）：
 *
 * 隐私硬约束：
 * 1. 匿名 ID 优先取设备稳定标识做 SHA-256 前 31 位小写 hex（不可逆，不含明文硬件信息），拿不到时回退 32 位随机 hex；
 * 2. 上报载荷严格仅包含 6 个白名单字段：`aid` / `v` / `os` / `arch` / `d` / `days`，绝不含账号、IP、媒体库或播放内容；
 * 3. 仅官方构建（持有 `FNTV_BGM_SECRET`）向默认端点上报，第三方 fork 未注入密钥时不发任何请求；
 * 4. 请求挂标准路径级空 body 准入签名（`MirrorSigner.applyOwnPathAuth`），主域名失败自动降级备用域名。
 */
class UsageStatsClient(
    private val bgmSecret: String,
    private val customEndpoints: String = "",
    private val http: OkHttpClient = defaultHttpClient(),
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /** 是否具备官方统计上报准入资格（配置了自定义端点，或持有官方 `FNTV_BGM_SECRET`）。 */
    val isConfigured: Boolean
        get() = resolveEndpoints().isNotEmpty()

    /** 解析生效端点列表：显式覆盖优先，其次仅官方构建使用默认主备双端点。 */
    fun resolveEndpoints(): List<String> {
        val override = parseEndpoints(customEndpoints)
        if (override.isNotEmpty()) return override
        return if (bgmSecret.isNotBlank()) parseEndpoints(DEFAULT_ENDPOINTS) else emptyList()
    }

    /** 发送单次匿名心跳；遍历主备端点，首个 2xx 即成功返回。 */
    suspend fun sendPing(
        aid: String,
        appVersion: String,
        osLabel: String,
        arch: String,
        today: String,
        days: List<String>,
    ): UsageStatsPingOutcome = withContext(Dispatchers.IO) {
        val endpoints = resolveEndpoints()
        if (endpoints.isEmpty()) {
            return@withContext UsageStatsPingOutcome(ok = false, error = "未配置官方统计准入")
        }
        if (!isAcceptableAnonId(aid) || days.isEmpty()) {
            return@withContext UsageStatsPingOutcome(ok = false, error = "统计参数无效")
        }

        val payload = buildPayload(
            aid = aid,
            appVersion = appVersion,
            osLabel = osLabel,
            arch = arch,
            today = today,
            days = days,
        ).toString()

        var lastErr = ""
        for (base in endpoints) {
            val url = "$base$PING_PATH"
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .post(payload.toRequestBody(jsonMediaType))
            if (isOwnServiceUrl(url) && bgmSecret.isNotBlank()) {
                MirrorSigner.applyOwnPathAuth(
                    builder = builder,
                    secret = bgmSecret,
                    method = "POST",
                    pathWithQuery = PING_PATH,
                )
            }
            val result = runCatching {
                http.newCall(builder.build()).execute().use { resp ->
                    resp.body?.close()
                    resp.isSuccessful to resp.code
                }
            }
            val pair = result.getOrNull()
            if (pair != null && pair.first) {
                return@withContext UsageStatsPingOutcome(
                    ok = true,
                    reportedDays = days.size,
                    endpointUsed = base,
                )
            }
            lastErr = when {
                pair != null -> "HTTP ${pair.second}"
                else -> result.exceptionOrNull()?.message ?: "网络请求失败"
            }
        }
        UsageStatsPingOutcome(ok = false, error = lastErr.ifBlank { "统计端点不可达" })
    }

    companion object {
        const val DEFAULT_ENDPOINTS =
            "https://stats.690075.xyz,https://fntv-stats.122983191.workers.dev"
        const val PING_PATH = "/ping"
        const val MAX_PENDING_DAYS = 7
        const val MAX_DAYS_PER_PING = 8
        const val BOOT_DELAY_MS = 20_000L
        const val CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

        private const val USER_AGENT = "AniBox/Android"
        private const val TIMEOUT_SECS = 6L
        private const val KNOWN_BAD_ANDROID_ID = "9774d56d682e549c"

        private val DAY_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
        private val MACHINE_ID_REGEX = Regex("""^[0-9a-f]{31}$""")
        private val ACCEPTABLE_AID_REGEX = Regex("""^[0-9a-zA-Z-]{8,64}$""")
        private val DAY_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
        private val SECURE_RANDOM = SecureRandom()

        private fun defaultHttpClient(): OkHttpClient =
            SharedHttpClient.newBuilder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(TIMEOUT_SECS, TimeUnit.SECONDS)
                .writeTimeout(TIMEOUT_SECS, TimeUnit.SECONDS)
                .callTimeout(TIMEOUT_SECS + 2L, TimeUnit.SECONDS)
                .build()

        fun parseEndpoints(raw: String): List<String> =
            raw.split(',')
                .map { it.trim().trimEnd('/') }
                .filter { it.isNotEmpty() }

        fun isOwnServiceUrl(rawUrl: String): Boolean {
            val host = runCatching { java.net.URI(rawUrl).host?.lowercase().orEmpty() }.getOrDefault("")
            return host == "690075.xyz" ||
                host.endsWith(".690075.xyz") ||
                host.endsWith(".122983191.workers.dev")
        }

        /**
         * 设备原始标识 → 不可逆匿名 ID（SHA-256 前 31 位小写 hex，与桌面端/Web 端完全一致）。
         * 过滤空白及早期模拟器固定占位值 `9774d56d682e549c`。
         */
        fun deriveAnonId(rawMachineId: String): String {
            val trimmed = rawMachineId.trim()
            if (trimmed.isEmpty() || trimmed.equals(KNOWN_BAD_ANDROID_ID, ignoreCase = true)) {
                return ""
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(trimmed.toByteArray(Charsets.UTF_8))
            val hex = buildString(digest.size * 2) {
                for (b in digest) {
                    val v = b.toInt() and 0xFF
                    append("0123456789abcdef"[v ushr 4])
                    append("0123456789abcdef"[v and 0x0F])
                }
            }
            return hex.take(31)
        }

        fun isMachineId(s: String): Boolean = MACHINE_ID_REGEX.matches(s)

        fun isAcceptableAnonId(s: String): Boolean = ACCEPTABLE_AID_REGEX.matches(s)

        /** 随机兜底匿名 ID（32 位小写 hex）。 */
        fun randomAnonId(): String {
            val bytes = ByteArray(16)
            SECURE_RANDOM.nextBytes(bytes)
            return buildString(32) {
                for (b in bytes) {
                    val v = b.toInt() and 0xFF
                    append("0123456789abcdef"[v ushr 4])
                    append("0123456789abcdef"[v and 0x0F])
                }
            }
        }

        fun isValidDay(day: String): Boolean = DAY_REGEX.matches(day.trim())

        fun todayLocal(): String = LocalDate.now().format(DAY_FMT)

        /** 归一化 Android ABI 为统一短架构名（对齐桌面端 `x64` / `arm64` 风格）。 */
        fun normalizeArch(rawAbi: String): String = when (rawAbi.trim().lowercase()) {
            "arm64-v8a", "aarch64", "arm64" -> "arm64"
            "armeabi-v7a", "armeabi", "armv7" -> "armv7"
            "x86_64", "amd64", "x64" -> "x64"
            "x86", "i386", "i686" -> "x86"
            "" -> "unknown"
            else -> rawAbi.trim().take(16)
        }

        /** 本次待报日期：今天优先 + 合法欠报日期（去重、最多 8 天）。 */
        fun daysToReport(today: String, pending: List<String>): List<String> {
            val out = ArrayList<String>(MAX_DAYS_PER_PING)
            if (isValidDay(today)) {
                out.add(today.trim())
            }
            for (raw in pending) {
                val d = raw.trim()
                if (isValidDay(d) && d !in out) {
                    out.add(d)
                    if (out.size >= MAX_DAYS_PER_PING) break
                }
            }
            return out
        }

        /** 上报失败后保留的欠报日期（最多 7 天）。 */
        fun pendingAfterFailure(days: List<String>): List<String> =
            days.asSequence()
                .map { it.trim() }
                .filter { isValidDay(it) }
                .distinct()
                .take(MAX_PENDING_DAYS)
                .toList()

        /**
         * 构造严格隐私白名单载荷（唯一离开本机的数据）。
         * 仅含 `aid` / `v` / `os` / `arch` / `d` / `days`，与服务端 `stats-server/worker.js` 一一对应。
         */
        fun buildPayload(
            aid: String,
            appVersion: String,
            osLabel: String,
            arch: String,
            today: String,
            days: List<String>,
        ): JsonObject = buildJsonObject {
            put("aid", JsonPrimitive(aid.trim().take(64)))
            put("v", JsonPrimitive(appVersion.trim().take(32)))
            put("os", JsonPrimitive(osLabel.trim().take(16)))
            put("arch", JsonPrimitive(arch.trim().take(16)))
            put("d", JsonPrimitive(today.trim().take(10)))
            put("days", JsonArray(days.take(MAX_DAYS_PER_PING).map { JsonPrimitive(it) }))
        }
    }
}
