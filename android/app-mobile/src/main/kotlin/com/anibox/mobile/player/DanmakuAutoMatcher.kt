package com.anibox.mobile.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.anibox.core.model.DanmakuItem
import com.anibox.core.network.DandanplayClient
import com.anibox.core.network.DandanplayMatchResult
import com.anibox.mobile.offline.OfflineCacheManager
import com.anibox.mobile.ui.player.DanmakuMatchMemoryStore
import com.anibox.mobile.ui.profile.DanmakuSourceSettings
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

data class DanmakuAutoMatchRequest(
    val activeKey: String,
    val directUrl: String,
    val directTitle: String,
    val directDanmakuUrl: String?,
    val queryTitle: String,
    val seriesTitle: String,
    val episodeTag: String,
    val seasonNum: Int,
    val episodeNum: Int,
)

data class DanmakuAutoMatchOutcome(
    val items: List<DanmakuItem>,
    val statusText: String,
    val matchTitle: String,
    val lockManualKey: Boolean = false,
)

/**
 * 播放器弹幕自动匹配引擎（从 PlayerScreen 剥离的独立领域服务）：
 * 匹配优先级：
 * 1. 本地离线缓存打包弹幕；
 * 2. 持久化手动匹配记忆；
 * 3. 红果短剧原生弹幕多源并发直拉（零误匹配，任一快源先到即返回）；
 * 4. 官方弹弹play + NAS/自建源全量并发匹配：
 *    - 单源 7.5 秒硬超时隔离（联动 OkHttp 协程取消，超时立刻断开慢源 socket）；
 *    - 任意快源最先返回非空弹幕后立刻通过 `onPartial` 秒现上屏，不再干等最慢源；
 *    - 其余源收敛后仅在真的新增弹幕时平滑合并更新，零新增时不打断已渲染弹幕。
 */
object DanmakuAutoMatcher {
    private const val TAG = "AniBoxDanmaku"
    // 官方主源需经 search + comment(100KB+) 两跳，首建连给足 15s 避免公网抖动误杀；
    // NAS 内置 /danmu-api 现已走 SSE 流式早停（350ms~1s 命中，无命中 5.8s 自动止损），
    // 外层给 14s 兜底 2.5 小时大片（~3万条/2.5MB）冷爬评论下载，快源仍通过 onPartial 秒现
    private const val PRIMARY_SOURCE_TIMEOUT_MS = 15_000L
    private const val CUSTOM_SOURCE_TIMEOUT_MS = 14_000L
    private const val DIRECT_URL_TIMEOUT_MS = 9_000L

    private data class SourceResult(
        val isPrimary: Boolean,
        val sourceName: String,
        val result: DandanplayMatchResult?,
    )

    suspend fun match(
        context: Context,
        request: DanmakuAutoMatchRequest,
        dandanplayClient: DandanplayClient,
        matchMemoryStore: DanmakuMatchMemoryStore,
        nasServiceStore: NasServiceStore,
        danmakuSourceSettings: DanmakuSourceSettings,
        onStageStatus: (status: String, matchTitle: String) -> Unit,
        onPartial: ((DanmakuAutoMatchOutcome) -> Unit)? = null,
        bypassCircuitBreaker: Boolean = false,
    ): DanmakuAutoMatchOutcome? {
        val startedAtMs = SystemClock.elapsedRealtime()

        // 1. 离线缓存本地弹幕
        if (request.directUrl.startsWith("file://") || request.directUrl.startsWith("/")) {
            val offlineDmPath = OfflineCacheManager.findOfflineDanmakuPath(context, request.directUrl)
            if (!offlineDmPath.isNullOrBlank()) {
                val localItems = OfflineCacheManager.loadOfflineDanmaku(offlineDmPath)
                if (localItems.isNotEmpty()) {
                    return DanmakuAutoMatchOutcome(
                        items = localItems,
                        statusText = "离线弹幕 (${localItems.size} 条)",
                        matchTitle = request.directTitle,
                    )
                }
            }
        }

        // 2. 已记忆的手动匹配
        val savedMatch = matchMemoryStore.load(request.activeKey)
        if (savedMatch != null && savedMatch.episodeId > 0L) {
            val savedTitle = listOf(savedMatch.animeTitle, savedMatch.episodeTitle)
                .filter { it.isNotBlank() }
                .joinToString("  ")
            onStageStatus("正在恢复已记忆弹幕...", savedTitle)
            val targetClient = if (savedMatch.sourceBaseUrl.isNotBlank()) {
                DandanplayClient(
                    appId = "",
                    appSecret = "",
                    baseUrl = savedMatch.sourceBaseUrl,
                    token = savedMatch.sourceToken,
                    sourceName = savedMatch.sourceName,
                )
            } else {
                dandanplayClient
            }
            val restored = withTimeoutOrNull(PRIMARY_SOURCE_TIMEOUT_MS) {
                runCatching {
                    targetClient.fetchCommentsByEpisodeId(
                        episodeId = savedMatch.episodeId,
                        animeTitle = savedMatch.animeTitle,
                        episodeTitle = savedMatch.episodeTitle,
                    )
                }.getOrNull()
            }
            if (restored != null && restored.items.isNotEmpty()) {
                return DanmakuAutoMatchOutcome(
                    items = restored.items.toList(),
                    statusText = "${restored.statusNote}（已记忆）",
                    matchTitle = listOf(restored.animeTitle, restored.episodeTitle)
                        .filter { it.isNotBlank() }
                        .joinToString("  "),
                    lockManualKey = true,
                )
            }
        }

        val enabledCustom = buildList {
            nasServiceStore.effectiveDanmakuSource()?.let { add(it) }
            danmakuSourceSettings.customSources
                .filter { it.enabled && it.baseUrl.isNotBlank() }
                .forEach { src ->
                    if (none { it.baseUrl.trimEnd('/').equals(src.baseUrl.trimEnd('/'), ignoreCase = true) }) {
                        add(src)
                    }
                }
        }

        // 3. 红果短剧原生弹幕多源并发直拉（谁先命中即刻返回，不串行干等故障源）
        val directDmUrl = request.directDanmakuUrl
        if (!directDmUrl.isNullOrBlank()) {
            onStageStatus("正在拉取红果弹幕...", "")
            val epLabel = request.episodeTag.ifBlank { "第 ${request.episodeNum} 集" }
            val displayMatchTitle = listOf(request.seriesTitle, epLabel)
                .filter { it.isNotBlank() }
                .joinToString("  ")
            if (enabledCustom.isNotEmpty()) {
                val directOutcome = coroutineScope {
                    val ch = Channel<Pair<String, DandanplayMatchResult?>>(enabledCustom.size)
                    val jobs = enabledCustom.map { src ->
                        launch {
                            val res = withTimeoutOrNull(DIRECT_URL_TIMEOUT_MS) {
                                runCatching {
                                    DandanplayClient(
                                        appId = "",
                                        appSecret = "",
                                        baseUrl = src.baseUrl,
                                        token = src.token,
                                        sourceName = src.name,
                                    ).fetchCommentsByUrl(
                                        videoUrl = directDmUrl,
                                        animeTitle = request.seriesTitle,
                                        episodeTitle = epLabel,
                                        readTimeoutSec = 12L,
                                        bypassCircuitBreaker = bypassCircuitBreaker,
                                    )
                                }.getOrNull()
                            }
                            ch.send(src.name to res)
                        }
                    }
                    var emptyConfirmed = false
                    var hit: DanmakuAutoMatchOutcome? = null
                    repeat(enabledCustom.size) {
                        val (srcName, res) = ch.receive()
                        if (res != null && res.items.isNotEmpty()) {
                            Log.i(
                                TAG,
                                "direct hongguo url=${directDmUrl.take(96)} -> total=${res.items.size} via=$srcName in ${SystemClock.elapsedRealtime() - startedAtMs}ms",
                            )
                            hit = DanmakuAutoMatchOutcome(
                                items = res.items,
                                statusText = "已加载 ${res.items.size} 条弹幕（红果）",
                                matchTitle = displayMatchTitle,
                            )
                            jobs.forEach { it.cancel() }
                            return@coroutineScope hit
                        }
                        if (res != null && res.statusNote == "该集暂无弹幕") {
                            emptyConfirmed = true
                        }
                    }
                    if (emptyConfirmed) {
                        Log.i(TAG, "direct hongguo url=${directDmUrl.take(96)} -> empty")
                        DanmakuAutoMatchOutcome(
                            items = emptyList(),
                            statusText = "该集暂无弹幕",
                            matchTitle = displayMatchTitle,
                        )
                    } else {
                        null
                    }
                }
                if (directOutcome != null) return directOutcome
            }
        }

        // 4. 剧名 + 集号多源并发匹配：任一快源先到即秒现 + 单源 7.5s 硬超时 + 剩余源后台无感合并
        if (request.queryTitle.isBlank()) return null
        onStageStatus("正在匹配弹幕...", "")

        val partialDelivered = AtomicBoolean(false)
        var partialItemsRef: List<DanmakuItem>? = null
        var partialFirstPrimary = false

        val allResults = coroutineScope {
            val totalSources = 1 + enabledCustom.size
            val fastChannel = Channel<SourceResult>(totalSources)

            val primaryJob = async {
                val res = if (!dandanplayClient.isConfigured) {
                    DandanplayMatchResult(statusNote = "弹幕凭据未配置")
                } else {
                    withTimeoutOrNull(PRIMARY_SOURCE_TIMEOUT_MS) {
                        runCatching {
                            dandanplayClient.fetchDanmakuForEpisode(
                                seriesTitle = request.queryTitle,
                                episodeNumber = request.episodeNum,
                                seasonNumber = request.seasonNum,
                                bypassCircuitBreaker = bypassCircuitBreaker,
                            )
                        }.getOrNull()
                    }
                }
                val sr = SourceResult(isPrimary = true, sourceName = "弹弹play", result = res)
                fastChannel.trySend(sr)
                sr
            }

            val customJobs = enabledCustom.map { src ->
                async {
                    val res = withTimeoutOrNull(CUSTOM_SOURCE_TIMEOUT_MS) {
                        runCatching {
                            DandanplayClient(
                                appId = "",
                                appSecret = "",
                                baseUrl = src.baseUrl,
                                token = src.token,
                                sourceName = src.name,
                            ).fetchDanmakuForEpisode(
                                seriesTitle = request.queryTitle,
                                episodeNumber = request.episodeNum,
                                seasonNumber = request.seasonNum,
                                bypassCircuitBreaker = bypassCircuitBreaker,
                            )
                        }.getOrNull()
                    }
                    val sr = SourceResult(isPrimary = false, sourceName = src.name, result = res)
                    fastChannel.trySend(sr)
                    sr
                }
            }

            // 监听任意最先返回非空弹幕的快源：毫秒级通过 onPartial 上屏，不让慢源拖住首条弹幕
            val fastListener = launch {
                repeat(totalSources) {
                    val sr = fastChannel.receive()
                    val r = sr.result
                    if (r != null && r.items.isNotEmpty() && partialDelivered.compareAndSet(false, true)) {
                        partialItemsRef = r.items
                        partialFirstPrimary = sr.isPrimary
                        val partialTitle = listOf(r.animeTitle, r.episodeTitle)
                            .filter { it.isNotBlank() }
                            .joinToString("  ")
                        val partialStatus = if (sr.isPrimary) {
                            "已加载 ${r.items.size} 条弹幕"
                        } else {
                            "已加载 ${r.items.size} 条弹幕（自建源）"
                        }
                        Log.i(
                            TAG,
                            "fast-hit query=${request.queryTitle} S${request.seasonNum}E${request.episodeNum} via=${sr.sourceName} count=${r.items.size} in ${SystemClock.elapsedRealtime() - startedAtMs}ms",
                        )
                        onPartial?.invoke(
                            DanmakuAutoMatchOutcome(
                                items = r.items,
                                statusText = partialStatus,
                                matchTitle = partialTitle,
                            ),
                        )
                    }
                }
            }

            val primaryRes = primaryJob.await()
            val customResList = customJobs.awaitAll()
            fastListener.join()
            fastChannel.close()
            listOf(primaryRes) + customResList
        }

        val primaryRes = allResults.firstOrNull { it.isPrimary }?.result
        val customResults = allResults.filter { !it.isPrimary }.mapNotNull { it.result }

        val mergedMap = LinkedHashMap<String, DanmakuItem>()
        primaryRes?.items.orEmpty().forEach { item ->
            val key = "${(item.timeSec * 2).toInt()}|${item.text}"
            mergedMap.putIfAbsent(key, item)
        }
        var customAdded = 0
        customResults.forEach { cr ->
            cr.items.forEach { item ->
                val key = "${(item.timeSec * 2).toInt()}|${item.text}"
                if (mergedMap.putIfAbsent(key, item) == null) {
                    customAdded++
                }
            }
        }
        val primaryCount = primaryRes?.items?.size ?: 0
        // 若快源已秒现且后续慢源没有贡献任何新增弹幕，复用原列表引用，避免 DanmakuView 二次 relayout 抖动
        val finalItems = when {
            partialFirstPrimary && customAdded == 0 && partialItemsRef != null -> partialItemsRef!!
            !partialFirstPrimary && primaryCount == 0 && customResults.count { it.items.isNotEmpty() } == 1 && partialItemsRef != null ->
                partialItemsRef!!
            else -> mergedMap.values.sortedBy { it.timeSec }
        }
        val statusText = when {
            finalItems.isNotEmpty() && primaryCount == 0 && customAdded > 0 ->
                "已加载 ${finalItems.size} 条弹幕（自建源）"
            finalItems.isNotEmpty() && customAdded > 0 ->
                "已加载 ${finalItems.size} 条弹幕（含自建源 +$customAdded）"
            finalItems.isNotEmpty() ->
                "已加载 ${finalItems.size} 条弹幕"
            !directDmUrl.isNullOrBlank() && enabledCustom.isEmpty() ->
                "需开启 NAS 弹幕源"
            else -> {
                val customNote = customResults.firstOrNull { it.statusNote.isNotBlank() }?.statusNote.orEmpty()
                val primaryNote = primaryRes?.statusNote.orEmpty()
                when {
                    customNote.isNotBlank() && (primaryNote.isBlank() || primaryNote == "弹幕凭据未配置") -> customNote
                    primaryNote.isNotBlank() -> primaryNote
                    else -> "未匹配到弹幕"
                }
            }
        }
        val matchSrc = primaryRes?.takeIf { it.animeTitle.isNotBlank() }
            ?: customResults.firstOrNull { it.animeTitle.isNotBlank() }
        val matchTitle = listOf(matchSrc?.animeTitle.orEmpty(), matchSrc?.episodeTitle.orEmpty())
            .filter { it.isNotBlank() }
            .joinToString("  ")
        Log.i(
            TAG,
            "match query=${request.queryTitle} S${request.seasonNum}E${request.episodeNum} -> total=${finalItems.size} (official=$primaryCount, custom=+$customAdded) in ${SystemClock.elapsedRealtime() - startedAtMs}ms",
        )

        return DanmakuAutoMatchOutcome(
            items = finalItems,
            statusText = statusText,
            matchTitle = matchTitle,
        )
    }
}
