package com.anibox.core.network

import java.net.URLEncoder

/**
 * 飞牛（fnOS trimemedia）STRM 与多云盘统一路由策略、容器魔数校验、HLS 嗅探与头诊断格式化
 * （融合 Zerk-Play-2.0 / FlyNarwhal 路由矩阵与 AniBox 已有增强项）。
 */
object FnStreamRoutingPolicy {
    const val CLOUD_TYPE_LOCAL = 0
    const val CLOUD_TYPE_BAIDU = 1
    const val CLOUD_TYPE_ALI = 2
    const val CLOUD_TYPE_115 = 3
    const val CLOUD_TYPE_QUARK = 4
    const val CLOUD_TYPE_123 = 5
    const val CLOUD_TYPE_STRM = 9001

    const val MIME_HLS = "application/x-mpegURL"

    const val DEFAULT_WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"

    /** 构造飞牛 NAS /v/api/v1/media/range/{mediaGuid}（可选拼 direct_link_quality_index，对齐 Zerk-Play directStreamUrl）。 */
    fun buildMediaRangeUrl(serverBase: String, mediaGuid: String, qualityIndex: Int? = null): String {
        val base = FnServerUrl.normalize(serverBase)
        val path = "/v/api/v1/media/range/$mediaGuid"
        val idx = qualityIndex
        return if (idx == null || idx < 0) {
            "$base$path"
        } else {
            "$base$path?direct_link_quality_index=$idx"
        }
    }

    /** 构造飞牛 115 m3u8 代理路径 /v/api/v1/wp/m3u8?originalUrl=<encoded>（对齐 Zerk-Play wpM3u8Url）。 */
    fun buildWpM3u8Url(serverBase: String, qualityUrl: String, audioTrackIndex: Int? = null): String {
        val base = FnServerUrl.normalize(serverBase)
        val target = if (audioTrackIndex != null && audioTrackIndex >= 0) {
            val sep = if (qualityUrl.contains('?')) "&" else "?"
            "${qualityUrl.trim()}${sep}audio_track=$audioTrackIndex"
        } else {
            qualityUrl.trim()
        }
        val encoded = URLEncoder.encode(target, "UTF-8").replace("+", "%20")
        return "$base/v/api/v1/wp/m3u8?originalUrl=$encoded"
    }

    /** 为飞牛 NAS media/range 中转回退补齐 X-Wp-Header 与浏览器 UA（对齐 Zerk-Play _prepareRetry）。 */
    fun buildNasProxyFallbackHeaders(
        baseNasHeaders: Map<String, String>,
        wpHeaderJson: String,
    ): Map<String, String> = buildMap {
        putAll(baseNasHeaders)
        put("User-Agent", DEFAULT_WEB_USER_AGENT)
        val cleaned = wpHeaderJson.trim()
        if (cleaned.isNotEmpty() && cleaned != "{}" && cleaned != "null") {
            put("X-Wp-Header", cleaned)
        }
    }

    /**
     * 校验前 16 字节是否命中常见音视频容器魔数（对齐 Zerk-Play QuarkCdnProxy._looksLikeMedia）：
     * EBML(MKV/WebM)、ISO-BMFF(ftyp)、RIFF、MPEG-TS(0x47)、FLV、OggS、ID3、MPEG-PS/video。
     */
    fun looksLikeMediaContainer(head: ByteArray): Boolean {
        fun at(offset: Int, vararg sig: Int): Boolean {
            if (head.size < offset + sig.size) return false
            for (i in sig.indices) {
                if ((head[offset + i].toInt() and 0xFF) != sig[i]) return false
            }
            return true
        }
        return at(0, 0x1a, 0x45, 0xdf, 0xa3) || // EBML / Matroska / WebM
            at(4, 0x66, 0x74, 0x79, 0x70) || // ....ftyp (MP4 / MOV / M4V)
            at(0, 0x52, 0x49, 0x46, 0x46) || // RIFF
            at(0, 0x47) || // MPEG-TS sync byte
            at(0, 0x46, 0x4c, 0x56) || // FLV
            at(0, 0x4f, 0x67, 0x67, 0x53) || // OggS
            at(0, 0x49, 0x44, 0x33) || // ID3
            at(0, 0x00, 0x00, 0x01, 0xba) || // MPEG-PS
            at(0, 0x00, 0x00, 0x01, 0xb3) // MPEG video sequence
    }

    /** 忽略 UTF-8 BOM 与前导空白，判断前 64 字节是否为 #EXTM3U 播放列表（对齐 Zerk-Play _sniffMime）。 */
    fun sniffHlsPrefix(head: ByteArray): Boolean {
        if (head.isEmpty()) return false
        val text = head.toString(Charsets.ISO_8859_1)
            .removePrefix("\u00EF\u00BB\u00BF")
            .trimStart()
        return text.startsWith("#EXTM3U")
    }

    /** 生成与 Zerk-Play FnOsPlayback._inspectHead 对齐的可读流诊断摘要。 */
    fun formatHeadDiagnostic(
        transportTag: String,
        reason: String?,
        statusCode: Int,
        contentType: String,
        mimeHint: String?,
        head: ByteArray,
    ): String {
        val tag = transportTag.ifBlank { "stream" }
        val takeLen = minOf(head.size, 32)
        val hex = buildString(takeLen * 2) {
            for (i in 0 until takeLen) {
                append("%02x".format(head[i].toInt() and 0xFF))
            }
        }
        val asciiLen = minOf(head.size, 16)
        val ascii = buildString(asciiLen) {
            for (i in 0 until asciiLen) {
                val b = head[i].toInt() and 0xFF
                append(if (b in 32..126) b.toChar() else '.')
            }
        }
        val ct = contentType.ifBlank { "-" }
        val mime = mimeHint?.ifBlank { "-" } ?: "-"
        val headerLine = if (reason.isNullOrBlank()) "[$tag]" else "[$tag] $reason"
        return if (statusCode > 0) {
            "$headerLine\nhttp=$statusCode ctype=$ct mime=$mime head=$hex ($ascii)"
        } else {
            headerLine
        }
    }
}
