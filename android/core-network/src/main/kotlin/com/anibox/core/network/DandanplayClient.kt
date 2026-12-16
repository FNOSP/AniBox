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

        var matchedAnimeTitle = ""
        var matchedEpTitle = ""
        var matchedEpisodeId = 0L

        for (q in queries) {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val root = signedGet("/api/v2/search/episodes", "anime=$encoded") ?: continue
            val animes = root["animes"] as? JsonArray ?: continue
            if (animes.isEmpty()) continue

            val picked = pickBestEpisode(animes, episodeNumber, seasonNumber)
            if (picked != null) {
                matchedAnimeTitle = picked.first
                matchedEpTitle = picked.second
                matchedEpisodeId = picked.third
                break
            }
        }

        if (matchedEpisodeId <= 0L) {
            return@withContext DandanplayMatchResult(statusNote = "未匹配到弹幕源")
        }

        val commentRoot = signedGet(
            path = "/api/v2/comment/$matchedEpisodeId",
            query = "withRelated=true",
        ) ?: return@withContext DandanplayMatchResult(
            animeTitle = matchedAnimeTitle,
            episodeTitle = matchedEpTitle,
            episodeId = matchedEpisodeId,
            statusNote = "弹幕拉取失败",
        )

        val comments = commentRoot["comments"] as? JsonArray ?: JsonArray(emptyList())
        val items = parseComments(comments)
        DandanplayMatchResult(
            animeTitle = matchedAnimeTitle,
            episodeTitle = matchedEpTitle,
            episodeId = matchedEpisodeId,
            items = items,
            statusNote = if (items.isNotEmpty()) "已匹配 ${items.size} 条弹幕" else "该集暂无弹幕",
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

    private fun signedGet(path: String, query: String): JsonObject? {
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
        return runCatching {
            http.newCall(req).execute().use { resp ->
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
        val clean = rawTitle.trim()
        if (clean.isBlank()) return emptyList()
        val stripped = clean
            .replace(Regex("[【\\[（(][^】\\]）)]*[】\\]）)]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val shortHead = stripped.split(Regex("[:：\\-—]")).firstOrNull()?.trim().orEmpty()
        return buildList {
            if (seasonNumber > 1) add("$clean 第${seasonNumber}季")
            add(clean)
            if (stripped.isNotBlank() && stripped != clean) add(stripped)
            if (shortHead.length >= 2 && shortHead != stripped && shortHead != clean) add(shortHead)
            if (stripped.length > 8) add(stripped.take(8))
        }.distinct()
    }

    private fun pickBestEpisode(
        animes: JsonArray,
        episodeNumber: Int,
        seasonNumber: Int,
    ): Triple<String, String, Long>? {
        val targetEp = episodeNumber.coerceAtLeast(1)
        // 优先匹配季数吻合或首个作品
        val orderedAnimes = animes.mapNotNull { it as? JsonObject }.sortedByDescending { anime ->
            val t = anime["animeTitle"]?.jsonPrimitive?.content.orEmpty()
            var score = 0
            if (seasonNumber > 1 && (t.contains("第${seasonNumber}季") || t.contains("Season $seasonNumber", true) || t.endsWith(" $seasonNumber"))) {
                score += 10
            }
            if (seasonNumber == 1 && !t.contains("第2季") && !t.contains("第3季")) {
                score += 2
            }
            score
        }

        for (anime in orderedAnimes) {
            val animeTitle = anime["animeTitle"]?.jsonPrimitive?.content.orEmpty()
            val eps = anime["episodes"] as? JsonArray ?: continue
            if (eps.isEmpty()) continue

            // 1. 按弹弹play 集标题中的数字精准匹配（如 "第10话 ..." / "10 ..."）
            val exact = eps.mapNotNull { it as? JsonObject }.firstOrNull { ep ->
                val epTitle = ep["episodeTitle"]?.jsonPrimitive?.content.orEmpty()
                val epId = ep["episodeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                val idTail = (epId % 10000L).toInt()
                idTail == targetEp ||
                    Regex("第\\s*0*$targetEp\\s*[话集話]").containsMatchIn(epTitle) ||
                    Regex("^0*$targetEp\\b").containsMatchIn(epTitle.trim())
            }
            val chosen = exact ?: eps.getOrNull(targetEp - 1) as? JsonObject
            if (chosen != null) {
                val epId = chosen["episodeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                val epTitle = chosen["episodeTitle"]?.jsonPrimitive?.content.orEmpty()
                if (epId > 0L) {
                    return Triple(animeTitle, epTitle, epId)
                }
            }
        }
        return null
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
