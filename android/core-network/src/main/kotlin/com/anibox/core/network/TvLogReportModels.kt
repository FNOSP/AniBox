package com.anibox.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 跨端统一隐私脱敏工具（供手机端与 TV 端共享，消除重复正则）：
 * 自动遮蔽 Bearer / password / token / secret / cookie / SESSDATA / X-Signature / 手机号 / 邮箱；
 * 保留局域网地址与域名，便于排查实际连接与播放故障。
 */
object DiagnosticsRedactor {
    private val sensitivePatterns: List<Pair<Regex, String>> = listOf(
        Regex("""(?i)(authorization\s*[:=]\s*bearer\s+)[^\s,"'&]+""") to "$1[REDACTED]",
        Regex("""(?i)("?(?:password|passwd|pwd|token|access_token|refresh_token|secret|appSecret|cookie|sessdata|x-signature|authCode|nasAuthCode)"?\s*[:=]\s*"?)([^"\s,&;]+)""") to "$1[REDACTED]",
        Regex("""(?i)([?&](?:token|key|secret|password|pwd|auth_code)=)([^&\s"']+)""") to "$1[REDACTED]",
        Regex("""\b1[3-9]\d{9}\b""") to "[PHONE_REDACTED]",
        Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""") to "[EMAIL_REDACTED]",
    )

    fun redact(raw: String): String {
        if (raw.isEmpty()) return raw
        var out = raw
        sensitivePatterns.forEach { (regex, replacement) ->
            out = regex.replace(out, replacement)
        }
        return out
    }
}

/**
 * TV 端经由端到端加密（E2EE）通道交付给手机端一键发布工单的日志载荷：
 * - 先在 TV 端脱敏并 GZIP 压缩，再用会话专属 AES-256-GCM 加密上传中继；
 * - 手机扫码后在本地解密解压，自动预填 TV 设备/系统/版本与报错摘要，一键提交至官方工单服务。
 */
@Serializable
data class TvLogReportPayload(
    @SerialName("v") val schemaVersion: Int = 1,
    val tvDevice: String = "AniBox TV",
    val tvModel: String = "",
    val tvAppVersion: String = "1.0.0",
    val tvBuildCode: Int = 1,
    val tvOsDesc: String = "Android TV",
    val tvArch: String = "arm64-v8a",
    val triggerSource: String = "问题诊断",
    val errorSummary: String = "",
    val errorCount: Int = 0,
    val logText: String = "",
    val capturedAtMs: Long = System.currentTimeMillis(),
) {
    /** 生成供手机端预填的简洁工单正文（用户可直接一键提交，也可在手机端补充细节）。 */
    fun buildDefaultTicketMessage(): String = buildString {
        append("[TV 端")
        if (triggerSource.isNotBlank()) {
            append(" / ")
            append(triggerSource.trim())
        }
        append("] ")
        val summary = errorSummary.trim()
        if (summary.isNotBlank()) {
            append(summary.take(360))
        } else if (errorCount > 0) {
            append("捕获到 $errorCount 条运行报错，已附带完整脱敏诊断日志")
        } else {
            append("上传电视端设备环境、能力检验与运行日志，请协助排查")
        }
    }.take(900)
}

internal object DiagnosticsGzip {
    private const val MAX_UNZIPPED_BYTES = 512 * 1024

    fun compress(raw: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(raw.size.coerceAtMost(32_768))
        GZIPOutputStream(baos).use { it.write(raw) }
        return baos.toByteArray()
    }

    fun decompress(compressed: ByteArray): ByteArray {
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gis ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = gis.read(buf)
                if (n <= 0) break
                total += n
                require(total <= MAX_UNZIPPED_BYTES) { "解压后日志体积超出安全上限" }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
