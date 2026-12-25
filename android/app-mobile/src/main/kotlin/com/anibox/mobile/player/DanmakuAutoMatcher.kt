package com.anibox.mobile.player

import android.content.Context
import android.util.Log
import com.anibox.core.model.DanmakuItem
import com.anibox.core.network.DandanplayClient
import com.anibox.mobile.offline.OfflineCacheManager
import com.anibox.mobile.ui.player.DanmakuMatchMemoryStore
import com.anibox.mobile.ui.profile.DanmakuSourceSettings
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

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
 * 3. 红果短剧原生弹幕直拉（零误匹配）；
 * 4. 弹弹play + NAS/自建源并发拉取与时间轴去重合并。
 */
object DanmakuAutoMatcher {
    private const val TAG = "AniBoxDanmaku"

    suspend fun match(
        context: Context,
        request: DanmakuAutoMatchRequest,
        dandanplayClient: DandanplayClient,
        matchMemoryStore: DanmakuMatchMemoryStore,
        nasServiceStore: NasServiceStore,
        danmakuSourceSettings: DanmakuSourceSettings,
        onStageStatus: (status: String, matchTitle: String) -> Unit,
    ): DanmakuAutoMatchOutcome? {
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
            val restored = runCatching {
                targetClient.fetchCommentsByEpisodeId(
                    episodeId = savedMatch.episodeId,
                    animeTitle = savedMatch.animeTitle,
                    episodeTitle = savedMatch.episodeTitle,
                )
            }.getOrNull()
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
                    if (none { it.baseUrl.trimEnd('/') == src.baseUrl.trimEnd('/') }) {
                        add(src)
                    }
                }
        }

        // 3. 红果短剧原生弹幕直拉
        val directDmUrl = request.directDanmakuUrl
        if (!directDmUrl.isNullOrBlank()) {
            onStageStatus("正在拉取红果弹幕...", "")
            val epLabel = request.episodeTag.ifBlank { "第 ${request.episodeNum} 集" }
            val displayMatchTitle = listOf(request.seriesTitle, epLabel)
                .filter { it.isNotBlank() }
                .joinToString("  ")
            if (enabledCustom.isNotEmpty()) {
                var emptyConfirmed = false
                for (src in enabledCustom) {
                    val res = runCatching {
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
                        )
                    }.getOrNull()
                    if (res != null && res.items.isNotEmpty()) {
                        Log.i(TAG, "direct hongguo url=${directDmUrl.take(96)} -> total=${res.items.size} via=${src.name}")
                        return DanmakuAutoMatchOutcome(
                            items = res.items,
                            statusText = "已加载 ${res.items.size} 条弹幕（红果）",
                            matchTitle = displayMatchTitle,
                        )
                    }
                    if (res != null && res.statusNote == "该集暂无弹幕") {
                        emptyConfirmed = true
                    }
                }
                if (emptyConfirmed) {
                    Log.i(TAG, "direct hongguo url=${directDmUrl.take(96)} -> empty")
                    return DanmakuAutoMatchOutcome(
                        items = emptyList(),
                        statusText = "该集暂无弹幕",
                        matchTitle = displayMatchTitle,
                    )
                }
            }
        }

        // 4. 剧名 + 集号多源并发匹配与去重合并
        if (request.queryTitle.isBlank()) return null
        onStageStatus("正在匹配弹幕...", "")

        val (primaryRes, customResults) = coroutineScope {
            val primaryDeferred = async {
                runCatching {
                    dandanplayClient.fetchDanmakuForEpisode(
                        seriesTitle = request.queryTitle,
                        episodeNumber = request.episodeNum,
                        seasonNumber = request.seasonNum,
                    )
                }.getOrNull()
            }
            val customDeferreds = enabledCustom.map { src ->
                async {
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
                        )
                    }.getOrNull()
                }
            }
            primaryDeferred.await() to customDeferreds.awaitAll().filterNotNull()
        }

        val mergedMap = LinkedHashMap<String, DanmakuItem>()
        primaryRes?.items.orEmpty().forEach { item ->
            val key = "${(item.timeSec * 2).toInt()}|${item.text}"
            mergedMap.putIfAbsent(key, item)
        }
        var customCount = 0
        customResults.forEach { cr ->
            cr.items.forEach { item ->
                val key = "${(item.timeSec * 2).toInt()}|${item.text}"
                if (mergedMap.putIfAbsent(key, item) == null) {
                    customCount++
                }
            }
        }
        val mergedList = mergedMap.values.sortedBy { it.timeSec }
        val primaryCount = primaryRes?.items?.size ?: 0
        val statusText = when {
            mergedList.isNotEmpty() && primaryCount == 0 && customCount > 0 ->
                "已加载 ${mergedList.size} 条弹幕（自建源）"
            mergedList.isNotEmpty() && customCount > 0 ->
                "已加载 ${mergedList.size} 条弹幕（含自建源 +$customCount）"
            mergedList.isNotEmpty() ->
                "已加载 ${mergedList.size} 条弹幕"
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
        Log.i(TAG, "match query=${request.queryTitle} S${request.seasonNum}E${request.episodeNum} -> total=${mergedList.size} custom=+$customCount")

        return DanmakuAutoMatchOutcome(
            items = mergedList,
            statusText = statusText,
            matchTitle = matchTitle,
        )
    }
}
