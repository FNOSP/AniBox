package com.anibox.core.network

import okhttp3.Request
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

/**
 * 镜像图片请求路由结果：
 * - [url]：最终发出的请求 URL（有密钥走自建镜像，无密钥改写直连官方域）
 * - [signSecret]：非空时表示必须使用该密钥对 [signPath] 附加 x-fntv-* 签名三件套
 */
data class MirrorImagePlan(
    val url: String,
    val signSecret: String? = null,
    val signPath: String = "",
)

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

    private const val TMDB_DIRECT_BASE = "https://image.tmdb.org"
    private const val BGM_DIRECT_BASE = "https://lain.bgm.tv"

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

    /** 判断 URL 是否指向官方自建镜像/服务域（`*.690075.xyz` 或官方 `122983191.workers.dev`）。 */
    fun isOwnServiceUrl(rawUrl: String): Boolean {
        val host = runCatching { URI(rawUrl.trim()).host?.lowercase().orEmpty() }.getOrDefault("")
        return host == "690075.xyz" ||
            host.endsWith(".690075.xyz") ||
            host.endsWith(".122983191.workers.dev")
    }

    /** 从完整 URL 提取参与签名的 `path[?query]`（与实际发出 URL 逐字节一致）。 */
    fun extractPathWithQuery(rawUrl: String): String {
        val parsed = URI(rawUrl)
        return buildString {
            append(parsed.rawPath.orEmpty().ifEmpty { "/" })
            if (!parsed.rawQuery.isNullOrBlank()) {
                append('?').append(parsed.rawQuery)
            }
        }
    }

    /**
     * 解析外部图片 URL 的镜像鉴权与无密钥降级策略（Android 手机/TV 端唯一实现）：
     * - `tmdb.690075.xyz` / `fntv-tmdb-mirror.122983191.workers.dev`：
     *   有 [tmdbSecret] 时保留镜像并签名；无密钥（fork 构建）改写为官方 `https://image.tmdb.org/...` 直连；
     * - `bgm.690075.xyz` / `fntv-bgm-mirror.122983191.workers.dev`：
     *   有 [bgmSecret] 时保留镜像并签名；无密钥（fork 构建）改写为官方 `https://lain.bgm.tv/...` 直连；
     * - `img.690075.xyz`（官方社区图床）：无 [bgmSecret] 时返回 null 拒绝访问；
     * - 其它外链原样放行，不附带官方签名头。
     */
    fun resolveMirrorImageRequest(
        rawUrl: String,
        tmdbSecret: String,
        bgmSecret: String,
    ): MirrorImagePlan? {
        val trimmed = rawUrl.trim()
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return MirrorImagePlan(trimmed)
        val host = parsed.host?.lowercase().orEmpty()
        val pwq = extractPathWithQuery(trimmed)

        return when (host) {
            "tmdb.690075.xyz", "fntv-tmdb-mirror.122983191.workers.dev" -> {
                if (tmdbSecret.isNotBlank()) {
                    MirrorImagePlan(url = trimmed, signSecret = tmdbSecret, signPath = pwq)
                } else {
                    val directPath = pwq.removePrefix("/img").let { if (it.startsWith("/")) it else "/$it" }
                    MirrorImagePlan(url = "$TMDB_DIRECT_BASE$directPath")
                }
            }

            "bgm.690075.xyz", "fntv-bgm-mirror.122983191.workers.dev" -> {
                if (bgmSecret.isNotBlank()) {
                    MirrorImagePlan(url = trimmed, signSecret = bgmSecret, signPath = pwq)
                } else {
                    val directPath = pwq.removePrefix("/img").let { if (it.startsWith("/")) it else "/$it" }
                    MirrorImagePlan(url = "$BGM_DIRECT_BASE$directPath")
                }
            }

            "img.690075.xyz" -> {
                if (bgmSecret.isBlank()) {
                    null
                } else {
                    MirrorImagePlan(url = trimmed, signSecret = bgmSecret, signPath = pwq)
                }
            }

            else -> MirrorImagePlan(url = trimmed)
        }
    }

    /**
     * 为官方自建服务（inbox / stats / iptv / tv-pair / 镜像图片等路径级空 body 验签）挂上标准三件套请求头。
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
