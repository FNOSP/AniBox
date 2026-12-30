package com.anibox.core.network

import java.net.URI
import java.nio.charset.StandardCharsets

/**
 * STRM / 网盘直链 URL 清洗、主机识别与非视频载荷嗅探纯函数集：
 * 1. 剥离 UTF-8 BOM 与控制字符，对未编码的空格/中文/全角标点做安全 RFC 3986 编码，
 *    同时完整保留已有的 `%XX` 编码与 query 中的 `=` / `&` / `:`（如 OpenList `?sign=...:0`）；
 * 2. 识别夸克/UC CDN、Alist/OpenList 路径特征，决定探活与分片代理策略；
 * 3. 嗅探 HTTP 200/206 响应头与样本字节，拦截 Alist/OpenList 假 200 JSON 报错页或 HTML 拦截页。
 */
object StrmUrlSanitizer {
    private val HEX_CHARS = "0123456789ABCDEF".toCharArray()
    private val QUARK_HOST_HINTS = listOf("quark.cn", "uc.cn", "ucweb.com")
    private val CLOUD_115_HOST_HINTS = listOf("115.com", "115cdn.net", "115cdn.com", "anxia.com")

    /**
     * 清理并安全编码 URL：
     * - 去掉 UTF-8 BOM (`\uFEFF`) 与首尾空白/换行；
     * - 仅对未编码的非 ASCII 或非法 URI 字符（空格、方括号、大括号、双引号、尖括号等）做百分号编码；
     * - 已有的合法 `%XX` 序列保持原样，绝不二次编码；
     * - 保留 `:`, `/`, `?`, `&`, `=`, `+`, `-`, `.`, `_`, `~`, `!`, `$`, `'`, `(`, `)`, `*`, `,`, `;`, `@` 等合法 URI 字符。
     */
    fun sanitizeUrl(raw: String): String {
        val cleaned = raw
            .removePrefix("\uFEFF")
            .trim()
            .filter { ch -> ch >= ' ' && ch != '\u007F' && ch != '\uFEFF' }
        if (cleaned.isEmpty()) return ""
        val schemeEnd = cleaned.indexOf("://")
        val authorityStart = if (schemeEnd >= 0) schemeEnd + 3 else -1
        val authorityEnd = if (authorityStart >= 0) {
            val slash = cleaned.indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
            if (slash >= 0) slash else cleaned.length
        } else {
            -1
        }
        val sb = StringBuilder(cleaned.length + 16)
        var i = 0
        while (i < cleaned.length) {
            val ch = cleaned[i]
            if (ch == '%' && i + 2 < cleaned.length &&
                isHexDigit(cleaned[i + 1]) && isHexDigit(cleaned[i + 2])
            ) {
                sb.append(ch).append(cleaned[i + 1]).append(cleaned[i + 2])
                i += 3
                continue
            }
            val inAuthority = authorityStart >= 0 && i in authorityStart until authorityEnd
            if (isAllowedUriAscii(ch, allowBrackets = inAuthority)) {
                sb.append(ch)
                i++
                continue
            }
            // 对单个码点（含代理对）按 UTF-8 编码为 %XX
            val cp = cleaned.codePointAt(i)
            val charCount = Character.charCount(cp)
            val utf8 = cleaned.substring(i, i + charCount).toByteArray(StandardCharsets.UTF_8)
            for (b in utf8) {
                val v = b.toInt() and 0xFF
                sb.append('%').append(HEX_CHARS[v ushr 4]).append(HEX_CHARS[v and 0x0F])
            }
            i += charCount
        }
        return sb.toString()
    }

    /** 从 .strm 文本中提取第一条有效流媒体 URL（兼容 UTF-8 BOM 与注释行） */
    fun extractUrlFromStrmText(rawText: String): String? {
        return rawText
            .removePrefix("\uFEFF")
            .lineSequence()
            .map { it.removePrefix("\uFEFF").trim() }
            .firstOrNull { line ->
                line.isNotEmpty() &&
                    !line.startsWith("#") &&
                    (line.startsWith("http://", ignoreCase = true) ||
                        line.startsWith("https://", ignoreCase = true) ||
                        line.startsWith("rtsp://", ignoreCase = true) ||
                        line.startsWith("rtmp://", ignoreCase = true))
            }
            ?.let(::sanitizeUrl)
            ?.takeIf { it.isNotEmpty() }
    }

    /** 安全解析重定向 Location（兼容含未编码空格/中文的相对或绝对跳转地址） */
    fun resolveRedirectUrl(baseUrl: String, location: String): String? {
        val rawLoc = location.trim()
        if (rawLoc.isEmpty()) return null
        val safeBase = sanitizeUrl(baseUrl)
        val safeLoc = sanitizeUrl(rawLoc)
        return runCatching {
            URI(safeBase).resolve(safeLoc).toString()
        }.getOrNull()?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }
    }

    fun hostOf(rawUrl: String): String {
        val safe = sanitizeUrl(rawUrl)
        if (safe.isEmpty()) return ""
        return runCatching { URI(safe).host?.lowercase().orEmpty() }.getOrDefault("")
    }

    fun isDifferentHost(originUrl: String, targetUrl: String): Boolean {
        val h1 = hostOf(originUrl)
        val h2 = hostOf(targetUrl)
        return h1.isNotBlank() && h2.isNotBlank() && h1 != h2
    }

    fun isPrivateUrl(rawUrl: String): Boolean {
        val host = hostOf(rawUrl)
        return host.isNotBlank() && FnServerUrl.isPrivateHost(host)
    }

    fun looksLikeQuarkUrl(rawUrl: String): Boolean {
        val host = hostOf(rawUrl)
        return host.isNotBlank() && QUARK_HOST_HINTS.any { host.contains(it) }
    }

    fun looksLike115Url(rawUrl: String): Boolean {
        val host = hostOf(rawUrl)
        return host.isNotBlank() && CLOUD_115_HOST_HINTS.any { host.contains(it) }
    }

    /** 识别 Alist / OpenList 典型下载直链路径（`/d/...`、`/p/...`） */
    fun looksLikeAlistOrOpenListUrl(rawUrl: String): Boolean {
        val safe = sanitizeUrl(rawUrl)
        if (safe.isEmpty()) return false
        val path = runCatching { URI(safe).rawPath.orEmpty() }.getOrDefault("")
        return path.startsWith("/d/") || path.startsWith("/p/")
    }

    fun looksLikeM3u8(rawUrl: String, contentType: String = "", bodySample: ByteArray = ByteArray(0)): Boolean {
        val ct = contentType.lowercase()
        if (ct.contains("mpegurl") || ct.contains("mpeg-url")) return true
        val path = runCatching { URI(sanitizeUrl(rawUrl)).rawPath.orEmpty().lowercase() }.getOrDefault(rawUrl.lowercase())
        if (path.endsWith(".m3u8") || path.endsWith(".m3u")) return true
        if (bodySample.isNotEmpty()) {
            val head = bodySample.toString(StandardCharsets.UTF_8).removePrefix("\uFEFF").trimStart()
            if (head.startsWith("#EXTM3U", ignoreCase = true)) return true
        }
        return false
    }

    /**
     * 识别 HTTP 200/206 响应是否为伪装成功的非视频错误体（如 Alist/OpenList 返回的 JSON 报错或反代 HTML 页）。
     * 返回非空字符串表示具体错误原因；返回 null 表示响应看起来是正常音视频或播放列表流。
     */
    fun detectNonMediaPayloadError(
        rawUrl: String,
        contentType: String,
        bodySample: ByteArray,
    ): String? {
        if (looksLikeM3u8(rawUrl, contentType, bodySample)) return null
        val ct = contentType.lowercase().substringBefore(';').trim()
        val textHead = if (bodySample.isNotEmpty()) {
            bodySample.toString(StandardCharsets.UTF_8).removePrefix("\uFEFF").trimStart()
        } else {
            ""
        }
        if (ct == "application/json" || ct.endsWith("+json")) {
            val snippet = textHead.replace(Regex("\\s+"), " ").take(96)
            return if (snippet.isNotEmpty()) "上游返回 JSON 错误: $snippet" else "上游返回 JSON 响应而非视频流"
        }
        if (ct == "text/html" || ct == "application/xhtml+xml") {
            return "上游返回 HTML 网页而非视频流"
        }
        if (ct == "application/xml" || ct == "text/xml") {
            return "上游返回 XML 错误响应而非视频流"
        }
        if (textHead.isNotEmpty()) {
            val lowerHead = textHead.lowercase()
            if (lowerHead.startsWith("<!doctype html") ||
                lowerHead.startsWith("<html") ||
                lowerHead.startsWith("<?xml") ||
                lowerHead.startsWith("<error")
            ) {
                return "上游响应体为 HTML/XML 错误页而非视频流"
            }
            if ((lowerHead.startsWith("{") || lowerHead.startsWith("[")) &&
                (lowerHead.contains("\"code\"") || lowerHead.contains("\"error\"") || lowerHead.contains("\"message\"") || lowerHead.contains("\"msg\""))
            ) {
                val snippet = textHead.replace(Regex("\\s+"), " ").take(96)
                return "上游响应体为 JSON 错误: $snippet"
            }
        }
        return null
    }

    private fun isHexDigit(c: Char): Boolean =
        (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')

    private fun isAllowedUriAscii(c: Char, allowBrackets: Boolean): Boolean {
        if (c.code >= 0x80) return false
        if ((c == '[' || c == ']') && allowBrackets) return true
        return (c in 'a'..'z') ||
            (c in 'A'..'Z') ||
            (c in '0'..'9') ||
            c in ALLOWED_ASCII_PUNCTUATION
    }

    private val ALLOWED_ASCII_PUNCTUATION = setOf(
        '-', '.', '_', '~', ':', '/', '?', '#', '@', '!', '$', '&', '\'', '(', ')', '*', '+', ',', ';', '=',
    )
}
