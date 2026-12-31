package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal data class StreamMatchHit(
    val episodeId: Long,
    val animeId: Long,
    val animeTitle: String,
    val episodeTitle: String,
    val type: String,
    val typeDescription: String,
    val source: String,
    val score: Int = 0,
)

internal sealed interface StreamMatchResult {
    data class Matched(
        val hit: StreamMatchHit,
        val fallbackRanked: List<StreamMatchHit>,
        val elapsedMs: Long,
    ) : StreamMatchResult
    data class Candidates(val ranked: List<StreamMatchHit>, val elapsedMs: Long) : StreamMatchResult
    data object Unsupported : StreamMatchResult
    data class Failed(val reason: String, val shouldTripCircuitBreaker: Boolean) : StreamMatchResult
}

internal sealed interface StreamSearchStatus {
    data class Completed(val receivedAny: Boolean) : StreamSearchStatus
    data object Unsupported : StreamSearchStatus
    data class Failed(val reason: String) : StreamSearchStatus
}

/**
 * AniBox NAS 内置弹幕引擎（`danmu_api`）SSE 流式搜索与早停匹配客户端（独立领域/网络模块）：
 *
 * 解决痛点：
 * - NAS 内置弹幕引擎默认开启 25 个站源，传统打包接口 `/api/v2/search/episodes` 必须等待全部站源
 *   （含未配代理的海外/慢源如 bahamut、maiduidui）爬完或超时才吐出首字节，冷查常耗 20~35s；
 * - 改用与 Web 后台同源的 SSE 端点：
 *   1) 自动匹配走 `POST /api/stream/match`：B站/腾讯/优酷/爱奇艺等快源 350ms~1s 即通过 `event: match`
 *      推来已匹配好的 `episodeId`，本地按标题/季号/短剧隔离严格评分，高分命中立刻早停断流并拉弹幕
 *      （服务端 `danmu-stream-api.js` 会在后台继续跑完剩余源并落入 `searchCache`，下一集切集 1ms 命中）；
 *   2) 手动搜索走 `GET /api/stream/search`：每批快源到达即刻通过 `onBatch` 实时增量上屏；
 *   3) 对不支持 SSE 的第三方传统弹弹play兼容源，收到 404/405/非 SSE 响应后自动记忆 10 分钟并毫秒级回退 v2。
 */
internal object DanmakuStreamSearchClient {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    // 记录不支持 /api/stream/* 的第三方源，10 分钟内直接跳过探测避免浪费一次往返
    private const val UNSUPPORTED_TTL_MS = 10 * 60_000L
    private val unsupportedHosts = ConcurrentHashMap<String, Long>()

    // 高置信度精确命中阈值（收到立刻早停拉弹幕，实现 350ms~1s 首现）
    internal const val HIGH_CONFIDENCE_SCORE = 90
    internal const val MEDIUM_CONFIDENCE_SCORE = 40
    internal const val MIN_ACCEPTABLE_SCORE = 20

    // 流式匹配早停窗口：最长听流 5.8s；若先收到中等匹配则最多再等 1.8s 看有没有更精确的源
    private const val MATCH_STREAM_MAX_WAIT_MS = 5_800L
    private const val MATCH_MEDIUM_GRACE_MS = 1_800L
    private const val SEARCH_STREAM_MAX_WAIT_MS = 5_500L

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    private fun hostKey(baseUrl: String): String = baseUrl.trim().trimEnd('/').lowercase()

    fun isMarkedUnsupported(baseUrl: String): Boolean {
        val key = hostKey(baseUrl)
        val ts = unsupportedHosts[key] ?: return false
        val age = clockMs() - ts
        if (age < 0L || age >= UNSUPPORTED_TTL_MS) {
            unsupportedHosts.remove(key, ts)
            return false
        }
        return true
    }

    fun markUnsupported(baseUrl: String) {
        val key = hostKey(baseUrl)
        if (key.isNotEmpty()) {
            unsupportedHosts[key] = clockMs()
        }
    }

    fun resetForTest() {
        unsupportedHosts.clear()
        clockMs = { System.currentTimeMillis() }
    }

    /**
     * 构造与 `danmu-stream-api.js` 中 `extractTitleSeasonEpisode` 100% 对齐的标准文件名。
     */
    internal fun buildMatchFileName(queryTitle: String, seasonNumber: Int, episodeNumber: Int): String {
        val clean = queryTitle.trim()
        val s = seasonNumber.coerceAtLeast(1).toString().padStart(2, '0')
        val e = episodeNumber.coerceAtLeast(1).toString().padStart(2, '0')
        return "$clean S${s}E${e}.mkv"
    }

    /**
     * 剥离 `danmu_api` 在 `animeTitle` 末尾附加的平台/类型/年份/配音标签，还原核心作品名。
     * 例：`葬送的芙莉莲 第1季（日语版）(2023)【2D动漫】from tencent` -> `葬送的芙莉莲`
     */
    internal fun extractCoreAnimeTitle(rawAnimeTitle: String): String {
        var s = rawAnimeTitle.trim()
        // 平台标签前可能紧贴右括号无空格（如 `【日番】from bilibili`），循环剥离任意顺序的尾部元信息标签
        val tailPatterns = listOf(
            Regex("\\s*from\\s+[a-z0-9_\\-]+\\s*$", RegexOption.IGNORE_CASE),
            Regex("\\s*[【\\[][^】\\]]*[】\\]]\\s*$"),
            Regex("\\s*[（(]\\s*(?:19|20)\\d{2}\\s*[)）]\\s*$"),
            Regex(
                "\\s*[（(\\[\\s]*(?:国语|中配|日语|日配|粤语|粤配|台配|港配|普通话|原声|原版|无修|未删减|完整)(?:版|配音)?[)）\\]]*\\s*$",
            ),
        )
        repeat(6) {
            val prev = s
            for (p in tailPatterns) {
                s = s.replace(p, "").trim()
            }
            if (s == prev) return@repeat
        }
        return s.trim()
    }

    internal fun normalizeCompare(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[【\\[（(][^】\\]）)]*[】\\]）)]"), "")
            .replace(Regex("[\\s·•:：\\-—_.,，。!！?？'\"《》]"), "")
            .trim()
    }

    internal fun extractExplicitSeason(rawTitle: String): Int? {
        val s = rawTitle.trim()
        val cnMap = mapOf(
            '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
            '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        Regex("第\\s*(\\d{1,2})\\s*[季期部]").find(s)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        Regex("第\\s*([一二三四五六七八九])\\s*[季期部]").find(s)?.groupValues?.getOrNull(1)?.firstOrNull()
            ?.let { cnMap[it] }?.let { return it }
        Regex("(?:Season|S)\\s*0?(\\d{1,2})(?:\\b|[^0-9])", RegexOption.IGNORE_CASE).find(s)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return null
    }

    /**
     * 对流式推送来的候选条目进行精准相关性评分：
     * - 精确同名 / 仅附加当前季号标记：>= 95 分（触发高置信度 350ms 早停）；
     * - 含额外副标题（如“鬼灭之刃 柱训练篇”之于“鬼灭之刃”）：仅中等分（等待主正篇或短窗择优）；
     * - 同名短剧（hongguo）除非用户本来就在搜短剧，否则重罚 -80，绝不抢占正剧早停名额；
     * - 跨季（找 S1 却命中 S2 / 找 S2 却命中 S1）重罚 -60，避免串季错配；
     * - 预告/花絮/PV/概念海报重罚 -90。
     */
    internal fun scoreStreamMatch(
        hit: StreamMatchHit,
        queryTitle: String,
        seasonNumber: Int,
        episodeNumber: Int,
    ): Int {
        val normQuery = normalizeCompare(queryTitle)
        if (normQuery.isEmpty()) return 0

        val coreRaw = extractCoreAnimeTitle(hit.animeTitle)
        val coreNoSeason = coreRaw
            .replace(Regex("\\s*第\\s*(?:\\d{1,2}|[一二三四五六七八九])\\s*[季期部]"), "")
            .replace(Regex("\\s*(?:Season|S)\\s*0?\\d{1,2}\\b", RegexOption.IGNORE_CASE), "")
            .trim()
        val normCore = normalizeCompare(coreRaw)
        val normCoreNoSeason = normalizeCompare(coreNoSeason)

        var score = when {
            normCore == normQuery -> 100
            normCoreNoSeason == normQuery -> 95
            normCore.startsWith(normQuery) || normCoreNoSeason.startsWith(normQuery) -> {
                val extraLen = (normCoreNoSeason.length - normQuery.length).coerceAtLeast(0)
                if (extraLen <= 1) 90 else 48
            }
            normQuery.startsWith(normCoreNoSeason) && normCoreNoSeason.length >= 4 -> 55
            normCore.contains(normQuery) || normQuery.contains(normCoreNoSeason) -> 30
            else -> 0
        }

        val targetSeason = seasonNumber.coerceAtLeast(1)
        val hitSeason = extractExplicitSeason(coreRaw)
        if (targetSeason > 1) {
            score += when (hitSeason) {
                targetSeason -> 25
                null -> -20
                else -> -60
            }
        } else {
            if (hitSeason != null && hitSeason > 1) {
                score -= 60
            } else if (hitSeason == 1) {
                score += 5
            }
        }

        // 严格隔离红果短剧误配正剧动画/电视剧
        val queryWantsShortDrama = queryTitle.contains("短剧")
        val isShortDrama = hit.source.equals("hongguo", ignoreCase = true) ||
            hit.type.contains("短剧") ||
            hit.typeDescription.contains("短剧")
        if (isShortDrama && !queryWantsShortDrama) {
            score -= 80
        }

        // 屏蔽预告/花絮/概念海报/MV
        if (Regex("预告|花絮|特辑|彩蛋|概念海报|先导|片头曲|片尾曲|\\bPV\\b|\\bMV\\b", RegexOption.IGNORE_CASE)
                .containsMatchIn("${hit.animeTitle} ${hit.episodeTitle}")
        ) {
            score -= 90
        }

        // 优先原声版本，国语/中配轻度减权避免挤掉主条
        if (!queryTitle.contains("国语") && !queryTitle.contains("中配") && !queryTitle.contains("普通话")) {
            if (Regex("国语|中配|普通话").containsMatchIn(hit.animeTitle)) {
                score -= 8
            }
        }

        // 集号明确命中加分
        val ep = episodeNumber.coerceAtLeast(1)
        if (Regex("第\\s*0*$ep\\s*[话集話期]|\\b(?:EP|E)\\s*0*$ep\\b", RegexOption.IGNORE_CASE)
                .containsMatchIn(hit.episodeTitle)
        ) {
            score += 10
        }

        return score
    }

    /**
     * 解析 `event: match` 的 JSON 载荷为候选列表。
     */
    internal fun parseMatchEventPayload(
        dataJson: String,
        queryTitle: String,
        seasonNumber: Int,
        episodeNumber: Int,
    ): List<StreamMatchHit> {
        val root = runCatching { json.parseToJsonElement(dataJson).jsonObject }.getOrNull() ?: return emptyList()
        val arr = root["matches"] as? JsonArray ?: return emptyList()
        val batchSource = root["source"]?.jsonPrimitive?.content.orEmpty()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val epId = obj["episodeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            if (epId <= 0L) return@mapNotNull null
            val rawHit = StreamMatchHit(
                episodeId = epId,
                animeId = obj["animeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
                animeTitle = obj["animeTitle"]?.jsonPrimitive?.content.orEmpty(),
                episodeTitle = obj["episodeTitle"]?.jsonPrimitive?.content.orEmpty(),
                type = obj["type"]?.jsonPrimitive?.content.orEmpty(),
                typeDescription = obj["typeDescription"]?.jsonPrimitive?.content.orEmpty(),
                source = obj["source"]?.jsonPrimitive?.content.orEmpty().ifBlank { batchSource },
            )
            rawHit.copy(score = scoreStreamMatch(rawHit, queryTitle, seasonNumber, episodeNumber))
        }.sortedByDescending { it.score }
    }

    /**
     * 解析 `event: batch`（`/api/stream/search`）的 JSON 载荷为手动搜索候选列表。
     */
    internal fun parseSearchBatchPayload(
        dataJson: String,
        sourceBaseUrl: String,
        sourceToken: String,
        sourceName: String,
    ): List<DandanplayAnimeCandidate> {
        val root = runCatching { json.parseToJsonElement(dataJson).jsonObject }.getOrNull() ?: return emptyList()
        val arr = root["animes"] as? JsonArray ?: return emptyList()
        val batchLabel = root["label"]?.jsonPrimitive?.content.orEmpty()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val animeId = obj["animeId"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
            val title = obj["animeTitle"]?.jsonPrimitive?.content.orEmpty().trim()
            if (animeId <= 0L || title.isEmpty()) return@mapNotNull null
            val typeDesc = obj["typeDescription"]?.jsonPrimitive?.content.orEmpty()
                .ifBlank { obj["type"]?.jsonPrimitive?.content.orEmpty() }
            val epCount = obj["episodeCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            val displaySource = listOf(sourceName.ifBlank { "NAS弹幕" }, batchLabel)
                .filter { it.isNotBlank() && it != "缓存命中" }
                .distinct()
                .joinToString(" / ")
            DandanplayAnimeCandidate(
                animeId = animeId,
                animeTitle = title,
                typeDescription = typeDesc,
                episodes = emptyList(),
                episodeCount = epCount,
                sourceBaseUrl = sourceBaseUrl,
                sourceToken = sourceToken,
                sourceName = displaySource.ifBlank { sourceName.ifBlank { "NAS弹幕" } },
            )
        }
    }

    /**
     * 流式自动匹配单集（`POST /api/stream/match`）：
     * - 收到高置信度匹配（`score >= HIGH_CONFIDENCE_SCORE`）立刻返回，呼叫方随即拉弹幕实现 350ms~1s 首现；
     * - 收到中等匹配则最多再观察 `MATCH_MEDIUM_GRACE_MS` 看是否出现更高分精确源，然后按得分降序返回候选集；
     * - 监听外层协程取消并立即 `call.cancel()` 关闭流。
     */
    suspend fun streamMatchEpisode(
        httpClient: OkHttpClient,
        effectiveBaseUrl: String,
        normalizedBaseUrl: String,
        cleanToken: String,
        queryTitle: String,
        seasonNumber: Int,
        episodeNumber: Int,
    ): StreamMatchResult = withContext(Dispatchers.IO) {
        if (isMarkedUnsupported(normalizedBaseUrl)) {
            return@withContext StreamMatchResult.Unsupported
        }
        val startedAt = clockMs()
        val fileName = buildMatchFileName(queryTitle, seasonNumber, episodeNumber)
        val escaped = fileName.replace("\\", "\\\\").replace("\"", "\\\"")
        val body = """{"fileName":"$escaped"}""".toRequestBody(jsonMediaType)
        val rb = Request.Builder()
            .url("$effectiveBaseUrl/api/stream/match")
            .post(body)
            .header("Accept", "text/event-stream")
            .header("User-Agent", "AniBox-Android/1.0")
        if (cleanToken.isNotBlank()) {
            rb.header("Authorization", "Bearer $cleanToken")
        }

        val streamClient = httpClient.newBuilder()
            .connectTimeout(3L, TimeUnit.SECONDS)
            .readTimeout(MATCH_STREAM_MAX_WAIT_MS + 1_500L, TimeUnit.MILLISECONDS)
            .callTimeout(MATCH_STREAM_MAX_WAIT_MS + 2_000L, TimeUnit.MILLISECONDS)
            .build()

        val call = streamClient.newCall(rb.build())
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        val collected = LinkedHashMap<Long, StreamMatchHit>()
        var mediumFirstSeenAt = 0L

        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { resp ->
                val code = resp.code
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (code == 404 || code == 405 || code == 501) {
                    markUnsupported(normalizedBaseUrl)
                    return@withContext StreamMatchResult.Unsupported
                }
                if (code >= 500) {
                    return@withContext StreamMatchResult.Failed("HTTP $code", shouldTripCircuitBreaker = true)
                }
                if (!resp.isSuccessful || !contentType.contains("text/event-stream")) {
                    if (code in 200..299 || code == 400) {
                        markUnsupported(normalizedBaseUrl)
                    }
                    return@withContext StreamMatchResult.Unsupported
                }

                DanmakuSourceHealthGuard.markHealthy(normalizedBaseUrl)
                val source = resp.body?.source() ?: return@withContext StreamMatchResult.Unsupported

                var currentEvent = ""
                val dataLines = StringBuilder()

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val now = clockMs()
                    val elapsed = now - startedAt
                    if (elapsed >= MATCH_STREAM_MAX_WAIT_MS) break
                    if (mediumFirstSeenAt > 0L && now - mediumFirstSeenAt >= MATCH_MEDIUM_GRACE_MS) break

                    val line = try {
                        source.readUtf8Line()
                    } catch (_: IOException) {
                        break
                    } ?: break

                    if (line.isEmpty()) {
                        if (dataLines.isNotEmpty()) {
                            val payload = dataLines.toString()
                            dataLines.setLength(0)
                            val ev = currentEvent.ifBlank { "message" }
                            currentEvent = ""
                            if (ev == "match") {
                                val hits = parseMatchEventPayload(payload, queryTitle, seasonNumber, episodeNumber)
                                var highHit: StreamMatchHit? = null
                                for (h in hits) {
                                    if (h.score < MIN_ACCEPTABLE_SCORE) continue
                                    val prev = collected[h.episodeId]
                                    if (prev == null || h.score > prev.score) {
                                        collected[h.episodeId] = h
                                    }
                                    if (h.score >= HIGH_CONFIDENCE_SCORE && highHit == null) {
                                        highHit = h
                                    } else if (h.score >= MEDIUM_CONFIDENCE_SCORE && mediumFirstSeenAt == 0L) {
                                        mediumFirstSeenAt = clockMs()
                                    }
                                }
                                if (highHit != null) {
                                    call.cancel()
                                    val fallbacks = collected.values
                                        .filter { it.episodeId != highHit.episodeId }
                                        .sortedByDescending { it.score }
                                    return@withContext StreamMatchResult.Matched(
                                        hit = highHit,
                                        fallbackRanked = fallbacks,
                                        elapsedMs = (clockMs() - startedAt).coerceAtLeast(1L),
                                    )
                                }
                            } else if (ev == "done") {
                                break
                            }
                        } else {
                            currentEvent = ""
                        }
                    } else if (line.startsWith(":")) {
                        continue
                    } else if (line.startsWith("event:")) {
                        currentEvent = line.substring(6).trim()
                    } else if (line.startsWith("data:")) {
                        if (dataLines.isNotEmpty()) dataLines.append('\n')
                        dataLines.append(line.substring(5).trim())
                    }
                }
            }
        } catch (e: IOException) {
            if (collected.isEmpty()) {
                val hardFailure = isHardConnectionFailure(e)
                return@withContext StreamMatchResult.Failed(
                    reason = e.javaClass.simpleName.ifBlank { "网络错误" },
                    shouldTripCircuitBreaker = hardFailure,
                )
            }
        } finally {
            cancelHandle?.dispose()
            call.cancel()
        }

        val ranked = collected.values.sortedByDescending { it.score }
        return@withContext StreamMatchResult.Candidates(
            ranked = ranked,
            elapsedMs = (clockMs() - startedAt).coerceAtLeast(1L),
        )
    }

    /**
     * 流式手动搜索作品（`GET /api/stream/search`），每收到一批快源结果立刻回调 `onBatch` 供 UI 秒现。
     */
    suspend fun streamSearchAnimes(
        httpClient: OkHttpClient,
        effectiveBaseUrl: String,
        normalizedBaseUrl: String,
        cleanToken: String,
        sourceName: String,
        keyword: String,
        onBatch: (List<DandanplayAnimeCandidate>) -> Unit,
    ): StreamSearchStatus = withContext(Dispatchers.IO) {
        if (isMarkedUnsupported(normalizedBaseUrl)) {
            return@withContext StreamSearchStatus.Unsupported
        }
        val startedAt = clockMs()
        val encoded = URLEncoder.encode(keyword.trim(), "UTF-8")
        val rb = Request.Builder()
            .url("$effectiveBaseUrl/api/stream/search?keyword=$encoded")
            .get()
            .header("Accept", "text/event-stream")
            .header("User-Agent", "AniBox-Android/1.0")
        if (cleanToken.isNotBlank()) {
            rb.header("Authorization", "Bearer $cleanToken")
        }

        val streamClient = httpClient.newBuilder()
            .connectTimeout(3L, TimeUnit.SECONDS)
            .readTimeout(SEARCH_STREAM_MAX_WAIT_MS + 1_500L, TimeUnit.MILLISECONDS)
            .callTimeout(SEARCH_STREAM_MAX_WAIT_MS + 2_000L, TimeUnit.MILLISECONDS)
            .build()

        val call = streamClient.newCall(rb.build())
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        val seenAnimeIds = HashSet<Long>()
        var receivedAny = false

        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { resp ->
                val code = resp.code
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (code == 404 || code == 405 || code == 501) {
                    markUnsupported(normalizedBaseUrl)
                    return@withContext StreamSearchStatus.Unsupported
                }
                if (code >= 500) {
                    return@withContext StreamSearchStatus.Failed("HTTP $code")
                }
                if (!resp.isSuccessful || !contentType.contains("text/event-stream")) {
                    if (code in 200..299 || code == 400) {
                        markUnsupported(normalizedBaseUrl)
                    }
                    return@withContext StreamSearchStatus.Unsupported
                }

                DanmakuSourceHealthGuard.markHealthy(normalizedBaseUrl)
                val source = resp.body?.source() ?: return@withContext StreamSearchStatus.Unsupported
                var currentEvent = ""
                val dataLines = StringBuilder()

                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (clockMs() - startedAt >= SEARCH_STREAM_MAX_WAIT_MS) break

                    val line = try {
                        source.readUtf8Line()
                    } catch (_: IOException) {
                        break
                    } ?: break

                    if (line.isEmpty()) {
                        if (dataLines.isNotEmpty()) {
                            val payload = dataLines.toString()
                            dataLines.setLength(0)
                            val ev = currentEvent.ifBlank { "message" }
                            currentEvent = ""
                            if (ev == "batch") {
                                val batch = parseSearchBatchPayload(
                                    dataJson = payload,
                                    sourceBaseUrl = normalizedBaseUrl,
                                    sourceToken = cleanToken,
                                    sourceName = sourceName,
                                ).filter { seenAnimeIds.add(it.animeId) }
                                if (batch.isNotEmpty()) {
                                    receivedAny = true
                                    onBatch(batch)
                                }
                            } else if (ev == "done") {
                                break
                            }
                        } else {
                            currentEvent = ""
                        }
                    } else if (line.startsWith(":")) {
                        continue
                    } else if (line.startsWith("event:")) {
                        currentEvent = line.substring(6).trim()
                    } else if (line.startsWith("data:")) {
                        if (dataLines.isNotEmpty()) dataLines.append('\n')
                        dataLines.append(line.substring(5).trim())
                    }
                }
            }
            StreamSearchStatus.Completed(receivedAny = receivedAny)
        } catch (e: IOException) {
            if (receivedAny) {
                StreamSearchStatus.Completed(receivedAny = true)
            } else {
                StreamSearchStatus.Failed(e.javaClass.simpleName.ifBlank { "网络错误" })
            }
        } finally {
            cancelHandle?.dispose()
            call.cancel()
        }
    }

    internal fun isHardConnectionFailure(e: IOException): Boolean {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is ConnectException || cur is UnknownHostException || cur is NoRouteToHostException) {
                return true
            }
            cur = cur.cause
        }
        return false
    }
}
