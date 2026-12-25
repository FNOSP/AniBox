package com.anibox.core.network

import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.DanmakuMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class DandanplayEpisodeCandidate(
    val episodeId: Long,
    val episodeTitle: String,
)

data class DandanplayAnimeCandidate(
    val animeId: Long,
    val animeTitle: String,
    val typeDescription: String,
    val episodes: List<DandanplayEpisodeCandidate>,
    val sourceBaseUrl: String = "",
    val sourceToken: String = "",
    val sourceName: String = "",
)

data class DandanplayMatchResult(
    val animeTitle: String = "",
    val episodeTitle: String = "",
    val episodeId: Long = 0L,
    val items: List<DanmakuItem> = emptyList(),
    val statusNote: String = "",
    val sourceBaseUrl: String = "",
    val sourceToken: String = "",
    val sourceName: String = "",
)

/**
 * 弹弹play Open API v2 真实弹幕客户端（对齐桌面端 fpk/src/go/internal/bridge/dandanplay.go）：
 * - X-AppId / X-Timestamp / X-Signature = Base64(SHA-256(AppId + Timestamp + Path + AppSecret))
 * - /api/v2/search/episodes?anime=<剧名> -> 匹配分集 -> /api/v2/comment/{episodeId}?withRelated=true
 */
class DandanplayClient(
    private val appId: String,
    private val appSecret: String,
    private val baseUrl: String = "https://api.dandanplay.net",
    private val token: String = "",
    private val sourceName: String = "",
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val normalizedBaseUrl: String = baseUrl.trim().trimEnd('/')
    private val isOfficialDandanplay: Boolean =
        normalizedBaseUrl.contains("api.dandanplay.net", ignoreCase = true)

    private val http = buildHttpClient()

    /**
     * 官方 api.dandanplay.net 需要 AppId + AppSecret 签名；
     * 自建 danmu_api / 兼容 v2 端点无需官方凭据，只要地址非空即可直接请求。
     */
    val isConfigured: Boolean
        get() = if (isOfficialDandanplay) {
            appId.isNotBlank() && appSecret.isNotBlank()
        } else {
            normalizedBaseUrl.startsWith("http://", true) || normalizedBaseUrl.startsWith("https://", true)
        }

    suspend fun fetchDanmakuForEpisode(
        seriesTitle: String,
        episodeNumber: Int,
        seasonNumber: Int = 1,
    ): DandanplayMatchResult = withContext(Dispatchers.IO) {
        if (!isConfigured) {
            return@withContext DandanplayMatchResult(statusNote = "弹幕凭据未配置")
        }
        val queries = buildSearchQueries(seriesTitle, seasonNumber)
        if (queries.isEmpty()) {
            return@withContext DandanplayMatchResult(statusNote = "缺少作品名")
        }

        val triedEpisodeIds = HashSet<Long>()
        var fallbackMatch: Triple<String, String, Long>? = null
        var fetchAttempts = 0

        for (q in queries) {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val root = signedGet("/api/v2/search/episodes", "anime=$encoded") ?: continue
            val animes = root["animes"] as? JsonArray ?: continue
            if (animes.isEmpty()) continue

            val rankedCandidates = pickRankedEpisodes(
                animes = animes,
                queryTitle = q,
                episodeNumber = episodeNumber,
                seasonNumber = seasonNumber,
            )
            for (cand in rankedCandidates) {
                val (animeTitle, epTitle, epId) = cand
                if (epId <= 0L || !triedEpisodeIds.add(epId)) continue
                if (fallbackMatch == null) fallbackMatch = cand

                fetchAttempts++
                val commentRoot = signedGet(
                    path = "/api/v2/comment/$epId",
                    query = "withRelated=true",
                )
                val comments = commentRoot?.get("comments") as? JsonArray
                if (comments != null && comments.isNotEmpty()) {
                    val items = parseComments(comments)
                    if (items.isNotEmpty()) {
                        return@withContext DandanplayMatchResult(
                            animeTitle = animeTitle,
                            episodeTitle = epTitle,
                            episodeId = epId,
                            items = items,
                            statusNote = "已匹配 ${items.size} 条弹幕",
                        )
                    }
                }
                if (fetchAttempts >= 4) break
            }
            if (fetchAttempts >= 4) break
        }

        val best = fallbackMatch ?: return@withContext DandanplayMatchResult(statusNote = "未匹配到弹幕源")
        DandanplayMatchResult(
            animeTitle = best.first,
            episodeTitle = best.second,
            episodeId = best.third,
            items = emptyList(),
            statusNote = "该集暂无弹幕",
        )
    }

    /** 手动搜索弹弹play 作品与分集候选列表 */
    suspend fun searchAnimes(keyword: String): List<DandanplayAnimeCandidate> = withContext(Dispatchers.IO) {
        val q = keyword.trim()
        if (!isConfigured || q.isEmpty()) return@withContext emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        val root = signedGet("/api/v2/search/episodes", "anime=$encoded") ?: return@withContext emptyList()
        val animes = root["animes"] as? JsonArray ?: return@withContext emptyList()
        animes.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val animeId = obj["animeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            val title = obj["animeTitle"]?.jsonPrimitive?.content.orEmpty()
            val typeDesc = obj["typeDescription"]?.jsonPrimitive?.content.orEmpty()
            val eps = (obj["episodes"] as? JsonArray).orEmpty().mapNotNull { epEl ->
                val epObj = epEl as? JsonObject ?: return@mapNotNull null
                val epId = epObj["episodeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                val epTitle = epObj["episodeTitle"]?.jsonPrimitive?.content.orEmpty()
                if (epId > 0L) DandanplayEpisodeCandidate(epId, epTitle) else null
            }
            if (title.isNotBlank() && eps.isNotEmpty()) {
                DandanplayAnimeCandidate(
                    animeId = animeId,
                    animeTitle = title,
                    typeDescription = typeDesc,
                    episodes = eps,
                    sourceBaseUrl = normalizedBaseUrl,
                    sourceToken = token,
                    sourceName = sourceName,
                )
            } else {
                null
            }
        }
    }

    /** 按手动选中的 episodeId 拉取真实全网整合弹幕 */
    suspend fun fetchCommentsByEpisodeId(
        episodeId: Long,
        animeTitle: String,
        episodeTitle: String,
    ): DandanplayMatchResult = withContext(Dispatchers.IO) {
        if (!isConfigured || episodeId <= 0L) {
            return@withContext DandanplayMatchResult(statusNote = "参数无效")
        }
        val commentRoot = signedGet(
            path = "/api/v2/comment/$episodeId",
            query = "withRelated=true",
        ) ?: return@withContext DandanplayMatchResult(
            animeTitle = animeTitle,
            episodeTitle = episodeTitle,
            episodeId = episodeId,
            statusNote = "弹幕拉取失败",
        )
        val comments = commentRoot["comments"] as? JsonArray ?: JsonArray(emptyList())
        val items = parseComments(comments)
        DandanplayMatchResult(
            animeTitle = animeTitle,
            episodeTitle = episodeTitle,
            episodeId = episodeId,
            items = items,
            statusNote = if (items.isNotEmpty()) "已加载 ${items.size} 条弹幕" else "该集暂无弹幕",
        )
    }

    /**
     * 通过自建 danmu_api 端点按视频直链拉取原生弹幕（如红果短剧 `https://hongguoduanju.com/player/{seriesId}/{vid}`）：
     * - 绕过剧名模糊搜索，零误匹配直拉对应单集原生弹幕，且自动命中服务端 L2 缓存；
     * - 官方 api.dandanplay.net 不支持按 URL 直拉，自动跳过返回空结果。
     */
    suspend fun fetchCommentsByUrl(
        videoUrl: String,
        animeTitle: String = "",
        episodeTitle: String = "",
        readTimeoutSec: Long = 30L,
    ): DandanplayMatchResult = withContext(Dispatchers.IO) {
        val cleanUrl = videoUrl.trim()
        if (!isConfigured || isOfficialDandanplay || cleanUrl.isEmpty()) {
            return@withContext DandanplayMatchResult(
                animeTitle = animeTitle,
                episodeTitle = episodeTitle,
                statusNote = "当前源不支持链接直拉",
            )
        }
        val encoded = URLEncoder.encode(cleanUrl, "UTF-8")
        val commentRoot = signedGet(
            path = "/api/v2/comment",
            query = "url=$encoded&format=json",
            readTimeoutSec = readTimeoutSec,
        ) ?: return@withContext DandanplayMatchResult(
            animeTitle = animeTitle,
            episodeTitle = episodeTitle,
            statusNote = "弹幕直拉失败",
        )
        val comments = commentRoot["comments"] as? JsonArray ?: JsonArray(emptyList())
        val items = parseComments(comments)
        DandanplayMatchResult(
            animeTitle = animeTitle,
            episodeTitle = episodeTitle,
            items = items,
            statusNote = if (items.isNotEmpty()) "已加载 ${items.size} 条弹幕" else "该集暂无弹幕",
            sourceBaseUrl = normalizedBaseUrl,
            sourceToken = token,
            sourceName = sourceName,
        )
    }

    private fun signedGet(path: String, query: String, readTimeoutSec: Long? = null): JsonObject? {
        val cleanToken = token.trim().trim('/')
        val effectiveBase = if (
            !isOfficialDandanplay &&
            cleanToken.isNotBlank() &&
            !normalizedBaseUrl.endsWith("/$cleanToken")
        ) {
            "$normalizedBaseUrl/$cleanToken"
        } else {
            normalizedBaseUrl
        }
        val url = if (query.isNotBlank()) "$effectiveBase$path?$query" else "$effectiveBase$path"
        val rb = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "AniBox-Android/1.0")
        if (appId.isNotBlank() && appSecret.isNotBlank()) {
            val ts = System.currentTimeMillis() / 1000L
            val sig = sign(path, ts)
            rb.header("X-AppId", appId)
                .header("X-Timestamp", ts.toString())
                .header("X-Signature", sig)
        }
        if (cleanToken.isNotBlank()) {
            rb.header("Authorization", "Bearer $cleanToken")
        }
        val req = rb.build()
        val client = if (readTimeoutSec != null && readTimeoutSec > 0L) {
            http.newBuilder().readTimeout(readTimeoutSec, TimeUnit.SECONDS).build()
        } else {
            http
        }
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) null else json.parseToJsonElement(body).jsonObject
            }
        }.getOrNull()
    }

    private fun buildHttpClient(): OkHttpClient {
        val trustAll = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )
        val ssl = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
        return OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trustAll[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun sign(path: String, timestampSec: Long): String {
        val raw = "$appId$timestampSec$path$appSecret"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(digest)
    }

    private fun buildSearchQueries(rawTitle: String, seasonNumber: Int): List<String> {
        val base = rawTitle.trim()
            .replace(Regex("\\s*[·•]\\s*.*$"), "")
            .replace(Regex("\\s*第\\s*\\d+\\s*[集话話].*$"), "")
            .replace(Regex("\\s*S\\d+E\\d+.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*[（(]\\s*(?:19|20)\\d{2}\\s*[)）]\\s*$"), "")
            .trim()
        if (base.isBlank()) return emptyList()
        val stripped = base
            .replace(Regex("[【\\[（(][^】\\]）)]*[】\\]）)]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val shortHead = stripped.split(Regex("[:：\\-—]")).firstOrNull()?.trim().orEmpty()
        return buildList {
            if (seasonNumber > 1) add("$base 第${seasonNumber}季")
            add(base)
            if (stripped.isNotBlank() && stripped != base) add(stripped)
            if (shortHead.length >= 2 && shortHead != stripped && shortHead != base) add(shortHead)
        }.distinct()
    }

    private fun normalizeTitleForCompare(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[【\\[（(][^】\\]）)]*[】\\]）)]"), "")
            .replace(Regex("[\\s·•:：\\-—_.,，。!！?？'\"《》]"), "")
            .trim()
    }

    private fun pickRankedEpisodes(
        animes: JsonArray,
        queryTitle: String,
        episodeNumber: Int,
        seasonNumber: Int,
    ): List<Triple<String, String, Long>> {
        val targetEp = episodeNumber.coerceAtLeast(1)
        val normQuery = normalizeTitleForCompare(queryTitle)

        val scoredAnimes = animes.mapNotNull { it as? JsonObject }.map { anime ->
            val rawTitle = anime["animeTitle"]?.jsonPrimitive?.content.orEmpty()
            val normTitle = normalizeTitleForCompare(rawTitle)
            var score = 0
            when {
                normQuery.isNotBlank() && normTitle == normQuery -> score += 100
                normQuery.isNotBlank() && (normTitle.startsWith(normQuery) || normQuery.startsWith(normTitle)) -> score += 65
                normQuery.isNotBlank() && (normTitle.contains(normQuery) || normQuery.contains(normTitle)) -> score += 40
            }
            if (seasonNumber > 1 && (
                    rawTitle.contains("第${seasonNumber}季") ||
                        rawTitle.contains("Season $seasonNumber", true) ||
                        Regex("\\bS0?$seasonNumber\\b", RegexOption.IGNORE_CASE).containsMatchIn(rawTitle) ||
                        rawTitle.trimEnd().endsWith(" $seasonNumber")
                    )
            ) {
                score += 30
            } else if (seasonNumber == 1 && !Regex("第[2-9]季|Season\\s*[2-9]", RegexOption.IGNORE_CASE).containsMatchIn(rawTitle)) {
                score += 10
            }
            if (Regex("预告|花絮|特辑|彩蛋|PV", RegexOption.IGNORE_CASE).containsMatchIn(rawTitle)) {
                score -= 40
            }
            anime to score
        }.sortedByDescending { it.second }

        val results = mutableListOf<Triple<String, String, Long>>()
        for ((anime, _) in scoredAnimes.take(6)) {
            val animeTitle = anime["animeTitle"]?.jsonPrimitive?.content.orEmpty()
            val animeId = anime["animeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            var eps = anime["episodes"] as? JsonArray
            // 自建源或部分条目在 search/episodes 中仅返回基础信息、无分集列表时，兜底拉取 /api/v2/bangumi/{animeId}
            if ((eps == null || eps.isEmpty()) && animeId > 0L) {
                val bangumiRoot = signedGet("/api/v2/bangumi/$animeId", "")
                val bangumiObj = bangumiRoot?.get("bangumi") as? JsonObject
                eps = bangumiObj?.get("episodes") as? JsonArray
            }
            if (eps == null || eps.isEmpty()) continue

            val chosen = pickEpisodeFromArray(eps, targetEp) ?: continue
            val epId = chosen["episodeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            val epTitle = chosen["episodeTitle"]?.jsonPrimitive?.content.orEmpty()
            if (epId > 0L) {
                results += Triple(animeTitle, epTitle, epId)
            }
        }
        return results
    }

    private fun pickEpisodeFromArray(eps: JsonArray, targetEp: Int): JsonObject? {
        val epObjs = eps.mapNotNull { it as? JsonObject }
        if (epObjs.isEmpty()) return null

        // 1. 优先匹配 episodeNumber 字段（兼容数字型与字符串型）
        val byEpNum = epObjs.firstOrNull { ep ->
            val rawNum = ep["episodeNumber"]?.jsonPrimitive?.content?.trim().orEmpty()
            rawNum.toIntOrNull() == targetEp ||
                Regex("^0*$targetEp$").matches(rawNum)
        }
        if (byEpNum != null) return byEpNum

        // 2. 按分集标题中的集号精准匹配（第X集 / 第X话 / EP01 / E01 / 行首数字）
        val byTitle = epObjs.firstOrNull { ep ->
            val epTitle = ep["episodeTitle"]?.jsonPrimitive?.content.orEmpty().trim()
            Regex("第\\s*0*$targetEp\\s*[话集話]").containsMatchIn(epTitle) ||
                Regex("\\b(?:EP|E)\\s*0*$targetEp\\b", RegexOption.IGNORE_CASE).containsMatchIn(epTitle) ||
                Regex("^0*$targetEp(?:\\b|\\s|\\.|、|:|：)").containsMatchIn(epTitle)
        }
        if (byTitle != null) return byTitle

        // 3. 仅官方弹弹play 使用 episodeId 尾数规则（自建 danmu_api 的 episodeId 往往为顺序或哈希值，不能取模）
        if (isOfficialDandanplay) {
            val byIdTail = epObjs.firstOrNull { ep ->
                val epId = ep["episodeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                epId > 0L && (epId % 10000L).toInt() == targetEp
            }
            if (byIdTail != null) return byIdTail
        }

        // 4. 电影/单集或按列表序号兜底
        if (epObjs.size == 1 && targetEp == 1) return epObjs.first()
        return epObjs.getOrNull(targetEp - 1)
    }

    private fun parseComments(comments: JsonArray): List<DanmakuItem> {
        val list = ArrayList<DanmakuItem>(comments.size)
        for (el in comments) {
            val obj = el as? JsonObject ?: continue
            val p = obj["p"]?.jsonPrimitive?.content.orEmpty()
            val text = obj["m"]?.jsonPrimitive?.content.orEmpty().trim()
            if (p.isBlank() || text.isBlank()) continue
            val parts = p.split(",")
            if (parts.size < 3) continue
            val timeSec = parts[0].toDoubleOrNull() ?: continue
            val modeCode = parts[1].toIntOrNull() ?: 1
            val colorInt = parts[2].toIntOrNull() ?: 0xFFFFFF
            val mode = when (modeCode) {
                4 -> DanmakuMode.BOTTOM
                5 -> DanmakuMode.TOP
                else -> DanmakuMode.SCROLL
            }
            list += DanmakuItem(
                timeSec = timeSec,
                text = text,
                colorRgb = colorInt and 0xFFFFFF,
                mode = mode,
            )
        }
        list.sortBy { it.timeSec }
        return list
    }
}
