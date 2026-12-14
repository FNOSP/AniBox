package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class StrmResolveTrace(
    val inputUrl: String,
    val finalUrl: String,
    val hops: List<String>,
    val statusCode: Int,
    val contentType: String,
    val isStrmText: Boolean,
    val isExternalRedirect: Boolean,
    val latencyMs: Long,
    val error: String? = null,
)

/**
 * STRM 与 302 重定向直链解析器：
 * 1. 支持识别飞牛返回或用户输入的 `.strm` 文本直链（读取文本第一条合法 http/https URL）
 * 2. 支持追踪 301/302/303/307/308 重定向链（最多 6 跳，覆盖 Alist / OpenList / 115 / 夸克等网盘 302）
 * 3. 判断最终目标是否跨出原始 NAS 主机，跨主机时由调用方剥离飞牛内网 Authx 鉴权头避免外部 CDN 403
 */
object StrmResolver {
    private const val MAX_HOPS = 6
    private const val MAX_STRM_BYTES = 4096

    /** 从 .strm 纯文本内容中提取第一条有效流媒体 URL */
    fun extractUrlFromStrmText(rawText: String): String? {
        return rawText
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { line ->
                line.isNotEmpty() &&
                    !line.startsWith("#") &&
                    (line.startsWith("http://", ignoreCase = true) ||
                        line.startsWith("https://", ignoreCase = true) ||
                        line.startsWith("rtsp://", ignoreCase = true) ||
                        line.startsWith("rtmp://", ignoreCase = true))
            }
    }

    /** 判断 URL 是否看起来像 .strm 文件 */
    fun looksLikeStrmUrl(url: String): Boolean {
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault(url)
        return path.endsWith(".strm", ignoreCase = true)
    }

    /** 判断两个 URL 是否属于不同主机（用于剥离飞牛内网鉴权头） */
    fun isDifferentHost(originUrl: String, targetUrl: String): Boolean {
        val h1 = runCatching { URI(originUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        val h2 = runCatching { URI(targetUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        return h1.isNotBlank() && h2.isNotBlank() && h1 != h2
    }

    /**
     * 探测并解析 STRM / 302 重定向播放地址（HEAD/Range 轻探，绝不下载完整视频文件）。
     */
    suspend fun resolve(
        inputUrl: String,
        headers: Map<String, String> = emptyMap(),
        originHostUrl: String = inputUrl,
    ): StrmResolveTrace = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val hops = mutableListOf<String>()
        var current = inputUrl.trim()
        if (current.isBlank()) {
            return@withContext StrmResolveTrace(
                inputUrl = inputUrl,
                finalUrl = "",
                hops = emptyList(),
                statusCode = 0,
                contentType = "",
                isStrmText = false,
                isExternalRedirect = false,
                latencyMs = 0L,
                error = "地址为空",
            )
        }

        // 若用户输入本身就是多行/单行 STRM 文本而非直接 URL
        if (!current.startsWith("http://", true) && !current.startsWith("https://", true)) {
            val extracted = extractUrlFromStrmText(current)
            if (extracted != null) {
                hops.add("STRM 文本 -> $extracted")
                current = extracted
            }
        }

        var lastCode = 0
        var lastType = ""
        var strmParsed = false

        runCatching {
            for (step in 0 until MAX_HOPS) {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 7000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", "AniBox-Mobile/1.0")
                    setRequestProperty("Range", "bytes=0-2047")
                    // 仅在同主机下附带飞牛鉴权头，跳转到外域后自动剥离
                    if (!isDifferentHost(originHostUrl, current)) {
                        headers.forEach { (k, v) -> setRequestProperty(k, v) }
                    }
                }
                try {
                    lastCode = conn.responseCode
                    lastType = conn.contentType.orEmpty()
                    if (lastCode in setOf(301, 302, 303, 307, 308)) {
                        val loc = conn.getHeaderField("Location").orEmpty().trim()
                        if (loc.isBlank()) break
                        val nextUrl = runCatching { URL(URL(current), loc).toString() }.getOrDefault(loc)
                        hops.add("$lastCode -> $nextUrl")
                        current = nextUrl
                        continue
                    }

                    // 200/206 且返回 text/plain 或 URL 以 .strm 结尾 → 尝试按 STRM 文本提取真实视频直链
                    val isTextLike = lastType.startsWith("text/", ignoreCase = true) ||
                        looksLikeStrmUrl(current)
                    if (lastCode in 200..299 && isTextLike && !lastType.contains("mpegurl", ignoreCase = true)) {
                        val bytes = conn.inputStream?.use { ins ->
                            val buf = ByteArray(MAX_STRM_BYTES)
                            val n = ins.read(buf)
                            if (n > 0) buf.copyOf(n) else ByteArray(0)
                        } ?: ByteArray(0)
                        val bodyText = bytes.toString(Charsets.UTF_8)
                        val extracted = extractUrlFromStrmText(bodyText)
                        if (!extracted.isNullOrBlank() && extracted != current) {
                            strmParsed = true
                            hops.add("STRM 解析 -> $extracted")
                            current = extracted
                            continue
                        }
                    }
                    break
                } finally {
                    conn.disconnect()
                }
            }
        }.onFailure { e ->
            return@withContext StrmResolveTrace(
                inputUrl = inputUrl,
                finalUrl = current,
                hops = hops,
                statusCode = lastCode,
                contentType = lastType,
                isStrmText = strmParsed,
                isExternalRedirect = isDifferentHost(originHostUrl, current),
                latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
                error = e.message ?: e.javaClass.simpleName,
            )
        }

        StrmResolveTrace(
            inputUrl = inputUrl,
            finalUrl = current,
            hops = hops,
            statusCode = lastCode,
            contentType = lastType,
            isStrmText = strmParsed,
            isExternalRedirect = isDifferentHost(originHostUrl, current),
            latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
        )
    }
}
