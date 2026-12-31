package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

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
    val totalSize: Long = 0L,
    val isM3u8: Boolean = false,
    val isReachableMedia: Boolean = false,
    val resolvedHeaders: Map<String, String> = emptyMap(),
    val headBytes: ByteArray = ByteArray(0),
)

/**
 * STRM 与 302 重定向直链解析器：
 * 1. 基于 SharedHttpClient.newInsecureBuilder()（信任内网自签 HTTPS、复用连接池），彻底摆脱系统 HttpURLConnection 限制；
 * 2. 支持识别飞牛返回或用户输入的 `.strm` 文本直链（兼容 UTF-8 BOM 与未编码中文/空格 URL）；
 * 3. 支持追踪 301/302/303/307/308 重定向链（最多 6 跳，覆盖 Alist / OpenList / 115 / 夸克等网盘 302），
 *    跨主机时自动剥离飞牛内网 Authx / Authorization / Trim-MC-token 鉴权头，命中夸克 CDN 自动补全 Referer；
 * 4. 嗅探前 2KB 样本拦截 Alist/OpenList 假 200 JSON 报错与 HTML 错误页，明确输出 isReachableMedia 供调用方安全回退。
 */
object StrmResolver {
    private const val MAX_HOPS = 6
    private const val MAX_PROBE_BYTES = 2048
    private const val DEFAULT_BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"

    private val defaultClient: OkHttpClient by lazy {
        SharedHttpClient.newInsecureBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private val fastPrivateClient: OkHttpClient by lazy {
        SharedHttpClient.newInsecureBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(4500, TimeUnit.MILLISECONDS)
            .callTimeout(6000, TimeUnit.MILLISECONDS)
            .build()
    }

    /** 从 .strm 纯文本内容中提取第一条有效流媒体 URL */
    fun extractUrlFromStrmText(rawText: String): String? =
        StrmUrlSanitizer.extractUrlFromStrmText(rawText)

    /** 判断 URL 是否看起来像 .strm 文件 */
    fun looksLikeStrmUrl(url: String): Boolean {
        val safe = StrmUrlSanitizer.sanitizeUrl(url)
        val path = runCatching { URI(safe).rawPath.orEmpty() }.getOrDefault(safe)
        return path.endsWith(".strm", ignoreCase = true)
    }

    /** 判断两个 URL 是否属于不同主机（用于剥离飞牛内网鉴权头） */
    fun isDifferentHost(originUrl: String, targetUrl: String): Boolean =
        StrmUrlSanitizer.isDifferentHost(originUrl, targetUrl)

    /**
     * 探测并解析 STRM / 302 重定向播放地址（Range 轻探前 2KB，绝不下载完整视频文件）。
     *
     * @param preserveExternalHeaders 是否在跨出 originHostUrl 后保留调用方显式传入的非飞牛网盘头（如网盘 Cookie / Referer / UA）
     */
    suspend fun resolve(
        inputUrl: String,
        headers: Map<String, String> = emptyMap(),
        originHostUrl: String = inputUrl,
        preserveExternalHeaders: Boolean = false,
        fastTimeoutForDifferentPrivateHost: Boolean = true,
    ): StrmResolveTrace = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val hops = mutableListOf<String>()
        var current = inputUrl.removePrefix("\uFEFF").trim()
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
        } else {
            current = StrmUrlSanitizer.sanitizeUrl(current)
        }

        var lastCode = 0
        var lastType = ""
        var strmParsed = false
        var detectedTotalSize = 0L
        var detectedM3u8 = false
        var reachableMedia = false
        var resolvedHeaders: Map<String, String> = emptyMap()
        var capturedHead: ByteArray = ByteArray(0)
        var payloadError: String? = null

        runCatching {
            for (step in 0 until MAX_HOPS) {
                val differentFromOrigin = isDifferentHost(originHostUrl, current)
                val reqHeaders = buildStepHeaders(
                    baseHeaders = headers,
                    targetUrl = current,
                    differentFromOrigin = differentFromOrigin,
                    preserveExternalHeaders = preserveExternalHeaders,
                )
                resolvedHeaders = reqHeaders

                val useFastPrivate = fastTimeoutForDifferentPrivateHost &&
                    differentFromOrigin &&
                    StrmUrlSanitizer.isPrivateUrl(current)
                val client = if (useFastPrivate) fastPrivateClient else defaultClient

                val rb = Request.Builder()
                    .url(current)
                    .get()
                    .header("Range", "bytes=0-${MAX_PROBE_BYTES - 1}")
                    .header("Accept-Encoding", "identity")
                reqHeaders.forEach { (k, v) -> rb.header(k, v) }

                val call = client.newCall(rb.build())
                call.execute().use { resp ->
                    lastCode = resp.code
                    lastType = resp.header("Content-Type").orEmpty()
                    if (lastCode in setOf(301, 302, 303, 307, 308)) {
                        val loc = resp.header("Location").orEmpty().trim()
                        if (loc.isBlank()) {
                            payloadError = "重定向缺少 Location ($lastCode)"
                            return@use
                        }
                        val nextUrl = StrmUrlSanitizer.resolveRedirectUrl(current, loc)
                        if (nextUrl.isNullOrBlank()) {
                            payloadError = "重定向目标地址非法: $loc"
                            return@use
                        }
                        hops.add("$lastCode -> $nextUrl")
                        current = nextUrl
                        // 重定向目标将继续下一跳
                        return@use
                    }

                    if (lastCode !in 200..299) {
                        payloadError = "HTTP $lastCode"
                        return@use
                    }

                    // 读取最多 MAX_PROBE_BYTES 样本后立刻取消连接，防止 200 OK 整文件拉流
                    val sample = readUpTo(resp.body?.byteStream(), MAX_PROBE_BYTES)
                    runCatching { call.cancel() }
                    capturedHead = if (sample.size > 32) sample.copyOf(32) else sample

                    val isM3u8Now = StrmUrlSanitizer.looksLikeM3u8(current, lastType, sample) ||
                        FnStreamRoutingPolicy.sniffHlsPrefix(sample)
                    val isTextLike = lastType.startsWith("text/", ignoreCase = true) ||
                        looksLikeStrmUrl(current)

                    // 200/206 且返回 text/plain 或 .strm 文件 → 尝试按 STRM 文本提取真实视频直链
                    if (!isM3u8Now && isTextLike) {
                        val bodyText = sample.toString(Charsets.UTF_8)
                        val extracted = extractUrlFromStrmText(bodyText)
                        if (!extracted.isNullOrBlank() && extracted != current) {
                            strmParsed = true
                            hops.add("STRM 解析 -> $extracted")
                            current = extracted
                            return@use
                        }
                    }

                    // 拦截 OpenList/Alist 假 200 JSON 报错或 HTML 网页响应
                    val badPayload = StrmUrlSanitizer.detectNonMediaPayloadError(current, lastType, sample)
                    if (badPayload != null) {
                        payloadError = badPayload
                        return@use
                    }

                    detectedM3u8 = isM3u8Now
                    detectedTotalSize = parseTotalSize(
                        contentRange = resp.header("Content-Range").orEmpty(),
                        contentLength = resp.header("Content-Length").orEmpty(),
                        statusCode = lastCode,
                    )
                    reachableMedia = true
                    return@use
                }

                // 若刚刚发生了 30x 或 STRM 文本解析且未出错，则进入下一跳
                if (payloadError != null || reachableMedia) {
                    break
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
                totalSize = detectedTotalSize,
                isM3u8 = detectedM3u8,
                isReachableMedia = false,
                resolvedHeaders = resolvedHeaders,
            )
        }

        val finalErr = payloadError ?: if (!reachableMedia && lastCode in setOf(301, 302, 303, 307, 308)) {
            "重定向次数过多"
        } else {
            null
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
            error = finalErr,
            totalSize = detectedTotalSize,
            isM3u8 = detectedM3u8,
            isReachableMedia = reachableMedia && finalErr == null,
            resolvedHeaders = resolvedHeaders,
            headBytes = capturedHead,
        )
    }

    /**
     * 64 字节轻嗅探（对齐 Zerk-Play FnOsPlayback._sniffMime）：
     * 当飞牛 media/range 或无扩展名链接实际返回 #EXTM3U 播放列表时，显式返回 application/x-mpegURL，
     * 防止 Android Media3 因缺少 .m3u8 后缀按 progressive 解析报 PARSING_CONTAINER_UNSUPPORTED。
     */
    suspend fun sniffMimeType(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        runCatching {
            val trace = resolve(
                inputUrl = url,
                headers = headers,
                originHostUrl = url,
                preserveExternalHeaders = true,
                fastTimeoutForDifferentPrivateHost = true,
            )
            if (trace.isM3u8 || FnStreamRoutingPolicy.sniffHlsPrefix(trace.headBytes)) {
                FnStreamRoutingPolicy.MIME_HLS
            } else {
                null
            }
        }.getOrNull()
    }

    /**
     * 失败头诊断（对齐 Zerk-Play FnOsPlayback._inspectHead）：
     * 重放一次 Range: bytes=0-31 轻请求，收集 HTTP 状态码、Content-Type 与前 32 字节 Hex/ASCII。
     */
    suspend fun inspectHeadDiagnostic(
        url: String,
        headers: Map<String, String>,
        transportTag: String,
        mimeHint: String?,
        reason: String? = null,
    ): String = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext FnStreamRoutingPolicy.formatHeadDiagnostic(
                transportTag = transportTag,
                reason = reason ?: "播放地址为空",
                statusCode = 0,
                contentType = "",
                mimeHint = mimeHint,
                head = ByteArray(0),
            )
        }
        val trace = runCatching {
            resolve(
                inputUrl = url,
                headers = headers,
                originHostUrl = url,
                preserveExternalHeaders = true,
                fastTimeoutForDifferentPrivateHost = true,
            )
        }.getOrNull()
        if (trace == null) {
            return@withContext FnStreamRoutingPolicy.formatHeadDiagnostic(
                transportTag = transportTag,
                reason = reason ?: "探针请求异常",
                statusCode = 0,
                contentType = "",
                mimeHint = mimeHint,
                head = ByteArray(0),
            )
        }
        val combinedReason = listOfNotNull(
            reason?.takeIf { it.isNotBlank() },
            trace.error?.takeIf { it.isNotBlank() && it != reason },
        ).joinToString(" / ")
        FnStreamRoutingPolicy.formatHeadDiagnostic(
            transportTag = transportTag,
            reason = combinedReason.ifBlank { null },
            statusCode = trace.statusCode,
            contentType = trace.contentType,
            mimeHint = mimeHint,
            head = trace.headBytes,
        )
    }

    internal fun buildStepHeaders(
        baseHeaders: Map<String, String>,
        targetUrl: String,
        differentFromOrigin: Boolean,
        preserveExternalHeaders: Boolean,
    ): Map<String, String> = buildMap {
        if (!differentFromOrigin) {
            baseHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) put(k.trim(), v.trim())
            }
            if (keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                put("User-Agent", DEFAULT_BROWSER_UA)
            }
        } else {
            if (preserveExternalHeaders) {
                baseHeaders.forEach { (rawK, rawV) ->
                    val k = rawK.trim()
                    val v = rawV.trim()
                    if (k.isEmpty() || v.isEmpty()) return@forEach
                    val lower = k.lowercase()
                    // 严禁将飞牛 NAS 私密鉴权头或 Trim-MC-token 泄露给跨主机目标
                    if (lower == "authorization" ||
                        lower == "authx" ||
                        lower == "signx" ||
                        lower == "host" ||
                        lower.startsWith("x-trim-") ||
                        lower.startsWith("x-fn-") ||
                        lower.startsWith("x-nas-")
                    ) {
                        return@forEach
                    }
                    if (lower == "cookie" && v.contains("Trim-MC-token=", ignoreCase = true)) {
                        return@forEach
                    }
                    put(k, v)
                }
            }
            val existingUa = entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value.orEmpty()
            if (existingUa.isBlank() ||
                existingUa.equals("trim_player", ignoreCase = true) ||
                existingUa.contains("AniBox", ignoreCase = true)
            ) {
                val it = entries.iterator()
                while (it.hasNext()) {
                    if (it.next().key.equals("User-Agent", ignoreCase = true)) {
                        it.remove()
                    }
                }
                put("User-Agent", DEFAULT_BROWSER_UA)
            }
            if (StrmUrlSanitizer.looksLikeQuarkUrl(targetUrl) &&
                keys.none { it.equals("Referer", ignoreCase = true) }
            ) {
                put("Referer", "https://pan.quark.cn/")
            }
        }
    }

    private fun readUpTo(ins: java.io.InputStream?, maxBytes: Int): ByteArray {
        if (ins == null || maxBytes <= 0) return ByteArray(0)
        val buf = ByteArray(maxBytes)
        var offset = 0
        try {
            while (offset < maxBytes) {
                val n = ins.read(buf, offset, maxBytes - offset)
                if (n <= 0) break
                offset += n
            }
        } catch (_: Exception) {
            // 提前读到部分字节即可用于嗅探
        }
        return if (offset == buf.size) buf else buf.copyOf(offset)
    }

    private fun parseTotalSize(contentRange: String, contentLength: String, statusCode: Int): Long {
        if (contentRange.isNotBlank()) {
            val slash = contentRange.lastIndexOf('/')
            if (slash >= 0 && slash + 1 < contentRange.length) {
                contentRange.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0L }?.let { return it }
            }
        }
        if (statusCode == 200) {
            contentLength.trim().toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        }
        return 0L
    }
}
