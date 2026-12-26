package com.anibox.core.network

import okhttp3.Request
import java.security.MessageDigest
import java.util.Base64

/**
 * 镜像准入签名（与 src-tauri/src/mirror_sign.rs 逐字节对齐）：
 *   bodyDigestHex = hex(sha256(body))
 *   sign = base64(sha256("fntv-plus" + ts + METHOD + pathWithQuery + bodyDigestHex + secret))
 */
object MirrorSigner {
    const val APP_ID = "fntv-plus"
    const val HEADER_APP = "x-fntv-app"
    const val HEADER_TS = "x-fntv-ts"
    const val HEADER_SIGN = "x-fntv-sign"

    private fun sha256(input: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append("0123456789abcdef"[v ushr 4])
            append("0123456789abcdef"[v and 0x0F])
        }
    }

    fun sign(
        secret: String,
        tsSec: Long,
        method: String,
        pathWithQuery: String,
        body: String = "",
    ): String {
        val bodyDigestHex = hex(sha256(body))
        val payload = "$APP_ID$tsSec$method$pathWithQuery$bodyDigestHex$secret"
        return Base64.getEncoder().encodeToString(sha256(payload))
    }

    /**
     * 为官方自建服务（inbox / stats / iptv 等路径级空 body 软硬验签）挂上标准三件套请求头。
     * 统一使用 x-fntv-app / x-fntv-ts / x-fntv-sign，避免与 Worker 校验字段漂移。
     */
    fun applyOwnPathAuth(
        builder: Request.Builder,
        secret: String,
        method: String,
        pathWithQuery: String,
        tsSec: Long = System.currentTimeMillis() / 1000L,
    ): Request.Builder {
        val sign = sign(
            secret = secret,
            tsSec = tsSec,
            method = method.uppercase(),
            pathWithQuery = pathWithQuery,
            body = "",
        )
        return builder
            .header(HEADER_APP, APP_ID)
            .header(HEADER_TS, tsSec.toString())
            .header(HEADER_SIGN, sign)
    }
}
