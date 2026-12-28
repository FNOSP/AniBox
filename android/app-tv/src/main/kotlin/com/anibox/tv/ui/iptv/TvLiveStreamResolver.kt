package com.anibox.tv.ui.iptv

import com.anibox.core.network.SharedHttpClient
import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.data.TvIptvSourceLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * TV 端直播流解析与容灾策略（纯解析逻辑 + 轻量预检）：
 * 1. 修复 NAS 内置 akiralereal/iptv 反代央视频（`/iptv/relay/ysp-*.m3u8`）下发单行主清单
 *    `/ysp-cast/cast/ysp-*.m3u8` 缺失 `/iptv` 前缀或投屏引擎 503 导致黑屏的问题：
 *    自动补齐 `/iptv` 前缀探测投屏流，不可用时无缝降级至 `/iptv/ysp-cast/main/ysp-*.m3u8` 原方案高清流；
 * 2. 聚合当前频道自有线路与全量频道库中同名跨分组频道的额外线路，供单线故障时自动无感切线兜底。
 */
internal object TvLiveStreamResolver {

    private val yspCastPathRegex = Regex("""^/ysp-cast/(cast|main)/(ysp-[a-z0-9]+\.m3u8)$""", RegexOption.IGNORE_CASE)

    private val probeHttp by lazy {
        SharedHttpClient.newInsecureBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /**
     * 为指定频道组装完整可用线路表：
     * - 优先保留该频道自身所有线路（原序）；
     * - 再从全量频道池中补充“归一化台名一致”的其他分组线路作为备用线路，防止单分组源失效直接黑屏。
     */
    fun buildEffectiveLines(
        channel: TvIptvChannel,
        allChannels: List<TvIptvChannel>,
    ): List<TvIptvSourceLine> {
        val result = ArrayList<TvIptvSourceLine>(channel.sources.size + 4)
        val seenUrls = HashSet<String>()
        channel.sources.forEach { line ->
            val u = line.url.trim()
            if (u.isNotEmpty() && seenUrls.add(u)) {
                result += line.copy(url = u)
            }
        }
        val targetKey = normalizeChannelName(channel.name)
        if (targetKey.isEmpty() || allChannels.isEmpty()) return result

        allChannels.forEach { other ->
            if (other.id == channel.id) return@forEach
            if (normalizeChannelName(other.name) != targetKey) return@forEach
            other.sources.forEach { src ->
                val u = src.url.trim()
                if (u.isNotEmpty() && seenUrls.add(u)) {
                    val hint = other.group.trim().ifBlank { "备用" }
                    result += TvIptvSourceLine(
                        url = u,
                        label = "备用($hint)",
                    )
                }
            }
        }
        return result
    }

    /** 归一化频道台名，用于精准匹配跨分组同名备用源（例如 `CCTV-1 综合` 与 `CCTV1综合`）。 */
    fun normalizeChannelName(raw: String): String {
        return raw.trim()
            .lowercase()
            .replace(Regex("""[\s\-_·•()（）\[\]【】]+"""), "")
    }

    /** 判断该 URL 是否属于 NAS 代理的央视频 relay 入口（仅此类入口才需要轻量预检，其他直链零延迟直通）。 */
    fun needsYspRelayProbe(rawUrl: String): Boolean {
        val lower = rawUrl.trim().lowercase()
        return lower.contains("/iptv/relay/ysp-") && lower.contains(".m3u8")
    }

    /**
     * 从单行主清单文本中提取 `/ysp-cast/(cast|main)/ysp-xxx.m3u8` 相对路径，并按原 URL 的代理前缀改写：
     * - `castUrl`：补齐 `/iptv`（或 `/app/anibox/iptv`）前缀的投屏流地址；
     * - `mainUrl`：同源原方案高清流地址（`/iptv/ysp-cast/main/ysp-xxx.m3u8`）。
     * 若清单本身已是可直接播放的媒体分片清单（含 `#EXTINF:`）则返回 null，原样直播。
     */
    fun extractYspCastTargets(originalUrl: String, playlistBody: String): Pair<String, String>? {
        val trimmed = playlistBody.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (!trimmed.startsWith("#EXTM3U", ignoreCase = true)) return null
        if (trimmed.contains("#EXTINF:", ignoreCase = true)) return null

        val uriLine = trimmed.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?: return null

        val match = yspCastPathRegex.matchEntire(uriLine) ?: return null
        val mode = match.groupValues[1].lowercase()
        val file = match.groupValues[2]
        val uri = runCatching { URI(originalUrl) }.getOrNull() ?: return null
        val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: return null
        val authority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
        val rawPath = uri.rawPath.orEmpty()
        val iptvIdx = rawPath.indexOf("/iptv/", ignoreCase = true)
        val prefix = if (iptvIdx >= 0) rawPath.substring(0, iptvIdx + "/iptv".length) else ""
        val originPrefix = "$scheme://$authority$prefix"
        val primary = "$originPrefix/ysp-cast/$mode/$file"
        val mainFallback = "$originPrefix/ysp-cast/main/$file"
        return primary to mainFallback
    }

    /**
     * 异步解析最终可播直播地址：
     * - 普通直播直链直接原样返回（零额外网络请求）；
     * - 央视频 `/iptv/relay/ysp-*.m3u8` 预检其返回清单：
     *   若已直接返回媒体分片清单则原样返回；
     *   若返回缺失前缀的 `/ysp-cast/cast/...`，优先验证补齐前缀后的 `castUrl`，
     *   一旦返回 503 或非合法 `#EXTM3U`，立即无缝返回 `mainUrl` 原方案高清流。
     */
    suspend fun resolvePlayableUrl(rawUrl: String): String = withContext(Dispatchers.IO) {
        val clean = rawUrl.trim()
        if (!needsYspRelayProbe(clean)) return@withContext clean

        val firstBody = fetchSmallText(clean) ?: return@withContext clean
        val (primaryTarget, mainFallback) = extractYspCastTargets(clean, firstBody)
            ?: return@withContext clean

        if (primaryTarget == mainFallback) {
            return@withContext mainFallback
        }
        // 探测投屏通道是否真实可用（已配置投屏引擎则优先走投屏 4K/超清；503 立即回退原方案）
        val castBody = fetchSmallText(primaryTarget)
        if (castBody != null && castBody.trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U", ignoreCase = true)) {
            return@withContext primaryTarget
        }
        mainFallback
    }

    private fun fetchSmallText(url: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "AniBox/1.0")
                .build()
            probeHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.contains("text/html")) return@use null
                resp.body?.string()?.take(64 * 1024)
            }
        }.getOrNull()
    }
}
