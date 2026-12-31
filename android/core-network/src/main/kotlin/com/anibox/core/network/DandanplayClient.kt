package com.anibox.core.network

import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.DanmakuMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class DandanplayEpisodeCandidate(
    val episodeId: Long,
    val episodeTitle: String,
)

data class DandanplayAnimeCandidate(
    val animeId: Long,
    val animeTitle: String,
    val typeDescription: String,
    val episodes: List<DandanplayEpisodeCandidate>,
    val episodeCount: Int = episodes.size,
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

    private sealed interface SignedGetResult {
        data class Success(val root: JsonObject) : SignedGetResult
        data class EmptyOrClientError(val code: Int) : SignedGetResult
        data class TransportOrServerError(val reason: String) : SignedGetResult
    }

    suspend fun fetchDanmakuForEpisode(
        seriesTitle: String,
        episodeNumber: Int,
        seasonNumber: Int = 1,
        bypassCircuitBreaker: Boolean = false,
    ): DandanplayMatchResult = withContext(Dispatchers.IO) {
        if (!isConfigured) {
            return@withContext DandanplayMatchResult(statusNote = "弹幕凭据未配置")
        }
        if (!bypassCircuitBreaker && !isOfficialDandanplay && DanmakuSourceHealthGuard.isInCooldown(normalizedBaseUrl)) {
            val reason = DanmakuSourceHealthGuard.lastFailureReason(normalizedBaseUrl).orEmpty()
            return@withContext DandanplayMatchResult(
                statusNote = if (reason.isNotBlank()) "自建源暂不可用（$reason）" else "自建源暂不可用",
            )
        }
        val queries = buildSearchQueries(seriesTitle, seasonNumber).take(MAX_AUTO_SEARCH_QUERIES)
        if (queries.isEmpty()) {
            return@withContext DandanplayMatchResult(statusNote = "缺少作品名")
        }

        val triedEpisodeIds = HashSet<Long>()
        var fallbackMatch: Triple<String, String, Long>? = null
        var fetchAttempts = 0

        // 非官方自建 / AniBox NAS 内置弹幕引擎：优先走 SSE 流式匹配（POST /api/stream/match），
        // 350ms~1s 内由 B站/腾讯/优酷/爱奇艺等快源秒级返回精确 episodeId，不再死等 25 源打包接口卡 35s；
        // 对不支持 SSE 的第三方源毫秒级缓存并自动回退传统 /api/v2/search/episodes。
        if (!isOfficialDandanplay) {
            val primaryQuery = queries.first()
            val hasWarmSearchCache = !bypassCircuitBreaker &&
                DanmakuMemoryCache.getSearchAnimes(normalizedBaseUrl, primaryQuery) != null
            if (!hasWarmSearchCache) {
                val streamOutcome = DanmakuStreamSearchClient.streamMatchEpisode(
                    httpClient = http,
                    effectiveBaseUrl = effectiveBaseUrl(),
                    normalizedBaseUrl = normalizedBaseUrl,
                    cleanToken = token.trim().trim('/'),
                    queryTitle = primaryQuery,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                )
                when (streamOutcome) {
                    is StreamMatchResult.Matched -> {
                        val candidates = listOf(streamOutcome.hit) + streamOutcome.fallbackRanked
                        val hitResult = tryFetchCommentsFromStreamHits(
                            hits = candidates,
                            triedEpisodeIds = triedEpisodeIds,
                            bypassCircuitBreaker = bypassCircuitBreaker,
                        )
                        if (hitResult != null) return@withContext hitResult
                        return@withContext DandanplayMatchResult(
                            animeTitle = streamOutcome.hit.animeTitle,
                            episodeTitle = streamOutcome.hit.episodeTitle,
                            episodeId = streamOutcome.hit.episodeId,
                            items = emptyList(),
                            statusNote = "该集暂无弹幕",
                        )
                    }
                    is StreamMatchResult.Candidates -> {
                        if (streamOutcome.ranked.isNotEmpty()) {
                            val hitResult = tryFetchCommentsFromStreamHits(
                                hits = streamOutcome.ranked,
                                triedEpisodeIds = triedEpisodeIds,
                                bypassCircuitBreaker = bypassCircuitBreaker,
                            )
                            if (hitResult != null) return@withContext hitResult
                            val best = streamOutcome.ranked.first()
                            return@withContext DandanplayMatchResult(
                                animeTitle = best.animeTitle,
                                episodeTitle = best.episodeTitle,
                                episodeId = best.episodeId,
                                items = emptyList(),
                                statusNote = "该集暂无弹幕",
                            )
                        }
                        // SSE 完整支持但冷查未命中候选：直接结束，不再回头再撞一次必慢 30s+ 的同步打包接口
                        return@withContext DandanplayMatchResult(statusNote = "未匹配到弹幕源")
                    }
                    is StreamMatchResult.Failed -> {
                        if (streamOutcome.shouldTripCircuitBreaker) {
                            DanmakuSourceHealthGuard.markUnhealthy(normalizedBaseUrl, streamOutcome.reason)
                        }
                        return@withContext DandanplayMatchResult(
                            statusNote = "弹幕源响应超时或异常（${streamOutcome.reason}）",
                        )
                    }
                    StreamMatchResult.Unsupported -> {
                        // 传统第三方源不支持 SSE，无缝回退下方 /api/v2/search/episodes
                    }
                }
            }
        }

        for (q in queries) {
            val cachedAnimes = if (!bypassCircuitBreaker) {
                DanmakuMemoryCache.getSearchAnimes(normalizedBaseUrl, q)
            } else {
                null
            }
            val animes = if (cachedAnimes != null) {
                cachedAnimes
            } else {
                val encoded = URLEncoder.encode(q, "UTF-8")
                val searchRes = signedGetResult(
                    path = "/api/v2/search/episodes",
                    query = "anime=$encoded",
                    readTimeoutSec = SEARCH_READ_TIMEOUT_SEC,
                )
                val root = when (searchRes) {
                    is SignedGetResult.Success -> searchRes.root
                    is SignedGetResult.EmptyOrClientError -> continue
                    is SignedGetResult.TransportOrServerError -> {
                        // 服务端 5xx（如 502）或连接/读取超时时立刻短路放弃剩余变体词，避免串行撞墙拖垮几十秒
                        return@withContext DandanplayMatchResult(
                            statusNote = "弹幕源响应超时或异常（${searchRes.reason}）",
                        )
                    }
                }
                val fetched = root["animes"] as? JsonArray ?: continue
                if (fetched.isNotEmpty()) {
                    DanmakuMemoryCache.putSearchAnimes(normalizedBaseUrl, q, fetched)
                }
                fetched
            }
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

                if (!bypassCircuitBreaker) {
                    val cachedItems = DanmakuMemoryCache.getEpisodeComments(normalizedBaseUrl, epId)
                    if (!cachedItems.isNullOrEmpty()) {
                        return@withContext DandanplayMatchResult(
                            animeTitle = animeTitle,
                            episodeTitle = epTitle,
                            episodeId = epId,
                            items = cachedItems,
                            statusNote = "已匹配 ${cachedItems.size} 条弹幕",
                        )
                    }
                }

                fetchAttempts++
                val commentRes = signedGetResult(
                    path = "/api/v2/comment/$epId",
                    query = "withRelated=true",
                    readTimeoutSec = COMMENT_READ_TIMEOUT_SEC,
                )
                val commentRoot = when (commentRes) {
                    is SignedGetResult.Success -> commentRes.root
                    is SignedGetResult.EmptyOrClientError -> null
                    is SignedGetResult.TransportOrServerError -> {
                        return@withContext DandanplayMatchResult(
                            animeTitle = animeTitle,
                            episodeTitle = epTitle,
                            episodeId = epId,
                            statusNote = "弹幕拉取超时（${commentRes.reason}）",
                        )
                    }
                }
                val comments = commentRoot?.get("comments") as? JsonArray
                if (comments != null && comments.isNotEmpty()) {
                    val items = parseComments(comments)
                    if (items.isNotEmpty()) {
                        DanmakuMemoryCache.putEpisodeComments(normalizedBaseUrl, epId, items)
                        return@withContext DandanplayMatchResult(
                            animeTitle = animeTitle,
                            episodeTitle = epTitle,
                            episodeId = epId,
                            items = items,
                            statusNote = "已匹配 ${items.size} 条弹幕",
                        )
                    }
                }
                if (fetchAttempts >= MAX_COMMENT_ATTEMPTS) break
            }
            if (fetchAttempts >= MAX_COMMENT_ATTEMPTS) break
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
        val root = signedGet("/api/v2/search/episodes", "anime=$encoded", readTimeoutSec = SEARCH_READ_TIMEOUT_SEC)
            ?: return@withContext emptyList()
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
                    episodeCount = eps.size,
                    sourceBaseUrl = normalizedBaseUrl,
                    sourceToken = token,
                    sourceName = sourceName,
                )
            } else {
                null
            }
        }
    }

    /**
     * 渐进流式手动搜索作品：
     * - 非官方源（AniBox NAS 内置弹幕引擎）优先走 `GET /api/stream/search`，快源 350ms 逐批回调 `onBatch` 秒现；
     * - 官方源或不支持 SSE 的第三方源自动回退 `searchAnimes()` 并回调一次 `onBatch`。
     */
    suspend fun streamSearchAnimes(
        keyword: String,
        onBatch: (List<DandanplayAnimeCandidate>) -> Unit,
    ): List<DandanplayAnimeCandidate> = withContext(Dispatchers.IO) {
        val q = keyword.trim()
        if (!isConfigured || q.isEmpty()) return@withContext emptyList()
        if (!isOfficialDandanplay) {
            val collected = mutableListOf<DandanplayAnimeCandidate>()
            val status = DanmakuStreamSearchClient.streamSearchAnimes(
                httpClient = http,
                effectiveBaseUrl = effectiveBaseUrl(),
                normalizedBaseUrl = normalizedBaseUrl,
                cleanToken = token.trim().trim('/'),
                sourceName = sourceName,
                keyword = q,
                onBatch = { batch ->
                    collected += batch
                    onBatch(batch)
                },
            )
            when (status) {
                is StreamSearchStatus.Completed -> return@withContext collected
                is StreamSearchStatus.Failed -> return@withContext collected
                StreamSearchStatus.Unsupported -> Unit
            }
        }
        val fallback = searchAnimes(q)
        if (fallback.isNotEmpty()) {
            onBatch(fallback)
        }
        fallback
    }

    /** 按 `animeId` 拉取分集列表（配合流式手动搜索点击作品时 20ms 按需展开） */
    suspend fun fetchBangumiEpisodes(animeId: Long): List<DandanplayEpisodeCandidate> = withContext(Dispatchers.IO) {
        if (!isConfigured || animeId <= 0L) return@withContext emptyList()
        val root = signedGet("/api/v2/bangumi/$animeId", "", readTimeoutSec = SEARCH_READ_TIMEOUT_SEC)
            ?: return@withContext emptyList()
        val bangumiObj = root["bangumi"] as? JsonObject ?: return@withContext emptyList()
        val eps = bangumiObj["episodes"] as? JsonArray ?: return@withContext emptyList()
        eps.mapNotNull { epEl ->
            val epObj = epEl as? JsonObject ?: return@mapNotNull null
            val epId = epObj["episodeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            val epTitle = epObj["episodeTitle"]?.jsonPrimitive?.content.orEmpty()
            if (epId > 0L) DandanplayEpisodeCandidate(epId, epTitle) else null
        }
    }

    private suspend fun tryFetchCommentsFromStreamHits(
        hits: List<StreamMatchHit>,
        triedEpisodeIds: MutableSet<Long>,
        bypassCircuitBreaker: Boolean,
    ): DandanplayMatchResult? {
        var attempts = 0
        for (hit in hits) {
            if (hit.episodeId <= 0L || !triedEpisodeIds.add(hit.episodeId)) continue
            if (!bypassCircuitBreaker) {
                val cachedItems = DanmakuMemoryCache.getEpisodeComments(normalizedBaseUrl, hit.episodeId)
                if (!cachedItems.isNullOrEmpty()) {
                    return DandanplayMatchResult(
                        animeTitle = hit.animeTitle,
                        episodeTitle = hit.episodeTitle,
                        episodeId = hit.episodeId,
                        items = cachedItems,
                        statusNote = "已匹配 ${cachedItems.size} 条弹幕",
                        sourceBaseUrl = normalizedBaseUrl,
                        sourceToken = token,
                        sourceName = sourceName,
                    )
                }
            }
            attempts++
            val commentRes = signedGetResult(
                path = "/api/v2/comment/${hit.episodeId}",
                query = "withRelated=true",
                readTimeoutSec = STREAM_COMMENT_READ_TIMEOUT_SEC,
            )
            val commentRoot = when (commentRes) {
                is SignedGetResult.Success -> commentRes.root
                is SignedGetResult.EmptyOrClientError -> null
                is SignedGetResult.TransportOrServerError -> return DandanplayMatchResult(
                    animeTitle = hit.animeTitle,
                    episodeTitle = hit.episodeTitle,
                    episodeId = hit.episodeId,
                    statusNote = "弹幕拉取超时（${commentRes.reason}）",
                    sourceBaseUrl = normalizedBaseUrl,
                    sourceToken = token,
                    sourceName = sourceName,
                )
            }
            val comments = commentRoot?.get("comments") as? JsonArray
            if (comments != null && comments.isNotEmpty()) {
                val items = parseComments(comments)
                if (items.isNotEmpty()) {
                    DanmakuMemoryCache.putEpisodeComments(normalizedBaseUrl, hit.episodeId, items)
                    return DandanplayMatchResult(
                        animeTitle = hit.animeTitle,
                        episodeTitle = hit.episodeTitle,
                        episodeId = hit.episodeId,
                        items = items,
                        statusNote = "已匹配 ${items.size} 条弹幕",
                        sourceBaseUrl = normalizedBaseUrl,
                        sourceToken = token,
                        sourceName = sourceName,
                    )
                }
            }
            if (attempts >= MAX_STREAM_COMMENT_ATTEMPTS) break
        }
        return null
    }

    private fun effectiveBaseUrl(): String {
        val cleanToken = token.trim().trim('/')
        return if (
            !isOfficialDandanplay &&
            cleanToken.isNotBlank() &&
            !normalizedBaseUrl.endsWith("/$cleanToken")
        ) {
            "$normalizedBaseUrl/$cleanToken"
        } else {
            normalizedBaseUrl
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
            readTimeoutSec = COMMENT_READ_TIMEOUT_SEC,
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
        readTimeoutSec: Long = 15L,
        bypassCircuitBreaker: Boolean = false,
    ): DandanplayMatchResult = withContext(Dispatchers.IO) {
        val cleanUrl = videoUrl.trim()
        if (!isConfigured || isOfficialDandanplay || cleanUrl.isEmpty()) {
            return@withContext DandanplayMatchResult(
                animeTitle = animeTitle,
                episodeTitle = episodeTitle,
                statusNote = "当前源不支持链接直拉",
            )
        }
        if (!bypassCircuitBreaker && DanmakuSourceHealthGuard.isInCooldown(normalizedBaseUrl)) {
            return@withContext DandanplayMatchResult(
                animeTitle = animeTitle,
                episodeTitle = episodeTitle,
                statusNote = "自建源暂不可用",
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

    private suspend fun signedGet(path: String, query: String, readTimeoutSec: Long? = null): JsonObject? {
        return when (val res = signedGetResult(path, query, readTimeoutSec)) {
            is SignedGetResult.Success -> res.root
            else -> null
        }
    }

    /**
     * 协程可取消的异步 HTTP GET：
     * - 通过 `call.enqueue` + `invokeOnCancellation { call.cancel() }` 保证外层 `withTimeoutOrNull`
     *   或切集取消时毫秒级中断底层 socket，绝不遗留僵尸阻塞线程；
     * - 区分 HTTP 5xx / 网络异常与普通空结果，驱动自建源短时熔断与查询短路。
     */
    private suspend fun signedGetResult(
        path: String,
        query: String,
        readTimeoutSec: Long? = null,
    ): SignedGetResult {
        val cleanToken = token.trim().trim('/')
        val effectiveBase = effectiveBaseUrl()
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
            http.newBuilder()
                .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
                .callTimeout(readTimeoutSec + 4L, TimeUnit.SECONDS)
                .build()
        } else {
            http
        }
        return suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isActive) return
                    val reason = e.javaClass.simpleName.ifBlank { "网络错误" }
                    if (!isOfficialDandanplay && !call.isCanceled() && DanmakuStreamSearchClient.isHardConnectionFailure(e)) {
                        DanmakuSourceHealthGuard.markUnhealthy(normalizedBaseUrl, reason)
                    }
                    cont.resume(SignedGetResult.TransportOrServerError(reason))
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = try {
                        response.use { resp ->
                            val code = resp.code
                            if (code >= 500) {
                                if (!isOfficialDandanplay) {
                                    DanmakuSourceHealthGuard.markUnhealthy(normalizedBaseUrl, "HTTP $code")
                                }
                                SignedGetResult.TransportOrServerError("HTTP $code")
                            } else if (!resp.isSuccessful) {
                                if (!isOfficialDandanplay) {
                                    DanmakuSourceHealthGuard.markHealthy(normalizedBaseUrl)
                                }
                                SignedGetResult.EmptyOrClientError(code)
                            } else {
                                if (!isOfficialDandanplay) {
                                    DanmakuSourceHealthGuard.markHealthy(normalizedBaseUrl)
                                }
                                val body = resp.body?.string().orEmpty()
                                val parsed = if (body.isBlank()) {
                                    null
                                } else {
                                    runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                                }
                                if (parsed != null) {
                                    SignedGetResult.Success(parsed)
                                } else {
                                    SignedGetResult.EmptyOrClientError(code)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        val reason = e.javaClass.simpleName.ifBlank { "读取异常" }
                        if (!isOfficialDandanplay && !call.isCanceled()) {
                            DanmakuSourceHealthGuard.markUnhealthy(normalizedBaseUrl, reason)
                        }
                        SignedGetResult.TransportOrServerError(reason)
                    }
                    if (cont.isActive) {
                        cont.resume(outcome)
                    }
                }
            })
        }
    }

    private fun buildHttpClient(): OkHttpClient {
        return SharedHttpClient.newInsecureBuilder()
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(COMMENT_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(COMMENT_READ_TIMEOUT_SEC + 4L, TimeUnit.SECONDS)
            .build()
    }

    private fun sign(path: String, timestampSec: Long): String {
        val raw = "$appId$timestampSec$path$appSecret"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return CompatBase64.encode(digest)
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
        val shortHead = stripped.split(Regex("[:：\\-—，,~～]")).firstOrNull()?.trim().orEmpty()
        // 长日轻番名容错：去除开头虚词或截取前段核心词，提升官方/自建库检索命中率
        val trimmedPrefix = stripped.replaceFirst(Regex("^(?:关于|和|与|我在|我|一)"), "").trim()
        return buildList {
            if (seasonNumber > 1) add("$base 第${seasonNumber}季")
            add(base)
            if (stripped.isNotBlank() && stripped != base) add(stripped)
            if (shortHead.length >= 2 && shortHead != stripped && shortHead != base) add(shortHead)
            if (trimmedPrefix.length >= 4 && trimmedPrefix != stripped) add(trimmedPrefix)
            if (stripped.length >= 12) add(stripped.take(8))
        }.distinct()
    }

    private fun normalizeTitleForCompare(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[【\\[（(][^】\\]）)]*[】\\]）)]"), "")
            .replace(Regex("[\\s·•:：\\-—_.,，。!！?？'\"《》]"), "")
            .trim()
    }

    private suspend fun pickRankedEpisodes(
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
        var bangumiFallbacks = 0
        for ((anime, _) in scoredAnimes.take(5)) {
            val animeTitle = anime["animeTitle"]?.jsonPrimitive?.content.orEmpty()
            val animeId = anime["animeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            var eps = anime["episodes"] as? JsonArray
            // 自建源或部分条目在 search/episodes 中仅返回基础信息、无分集列表时，最多兜底补查 2 部，避免 6 次串行请求放大
            if ((eps == null || eps.isEmpty()) && animeId > 0L && bangumiFallbacks < MAX_BANGUMI_FALLBACKS) {
                bangumiFallbacks++
                val bangumiRes = signedGetResult(
                    path = "/api/v2/bangumi/$animeId",
                    query = "",
                    readTimeoutSec = SEARCH_READ_TIMEOUT_SEC,
                )
                val bangumiRoot = when (bangumiRes) {
                    is SignedGetResult.Success -> bangumiRes.root
                    is SignedGetResult.TransportOrServerError -> break
                    else -> null
                }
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

    private companion object {
        const val CONNECT_TIMEOUT_SEC = 5L
        const val SEARCH_READ_TIMEOUT_SEC = 8L
        const val COMMENT_READ_TIMEOUT_SEC = 12L
        // 流式匹配已在 350ms~1s 拿到 episodeId；放宽单集弹幕下载读超时至 12s，避免 2.5 小时大片（2~3MB/3万条）冷爬 7s 功亏一篑
        const val STREAM_COMMENT_READ_TIMEOUT_SEC = 12L
        const val MAX_AUTO_SEARCH_QUERIES = 3
        const val MAX_BANGUMI_FALLBACKS = 2
        const val MAX_COMMENT_ATTEMPTS = 3
        const val MAX_STREAM_COMMENT_ATTEMPTS = 2
    }
}
