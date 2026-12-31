package com.anibox.tv.data

import android.util.Log
import com.anibox.core.model.DanmakuItem
import com.anibox.core.network.DandanplayClient
import com.anibox.core.network.DandanplayMatchResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

data class TvDanmakuMatchOutcome(
    val items: List<DanmakuItem>,
    val statusText: String,
    val matchTitle: String,
)

/**
 * TV 端多源弹幕自动匹配引擎（独立领域服务，对齐手机端 DanmakuAutoMatcher 并补强单源超时隔离）：
 * 1. 剧名深度清洗（剥离集号/季号/年份/副标题）；
 * 2. 并发请求所有可用源：官方弹弹play + AniBox NAS 内置 `/danmu-api` + 用户自定义弹幕源，
 *    绝不因自建源为空/超时而放弃官方弹弹play；
 * 3. 单源独立超时保护（8.5 秒），快源先到即触发渐进回调秒现弹幕，其余源就绪后按时间轴去重合并。
 */
object TvDanmakuAutoMatcher {
    private const val TAG = "AniBoxTvDanmaku"
    private const val SOURCE_TIMEOUT_MS = 8_500L

    private data class ExtraSource(
        val name: String,
        val baseUrl: String,
        val token: String = "",
    )

    fun cleanSeriesQuery(raw: String): String {
        return raw.trim()
            .replace(Regex("\\s*[·•]\\s*.*$"), "")
            .replace(Regex("\\s*第\\s*\\d+\\s*[集话話].*$"), "")
            .replace(Regex("\\s*S\\d+E\\d+.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*[（(]\\s*(?:19|20)\\d{2}\\s*[)）]\\s*$"), "")
            .trim()
    }

    suspend fun match(
        rawTitle: String,
        episodeNumber: Int,
        seasonNumber: Int,
        officialClient: DandanplayClient,
        nasPrefs: TvNasIptvPrefs,
        danmakuPrefs: TvDanmakuPrefs,
        onPartial: ((TvDanmakuMatchOutcome) -> Unit)? = null,
    ): TvDanmakuMatchOutcome {
        val queryTitle = cleanSeriesQuery(rawTitle)
        if (queryTitle.isBlank()) {
            return TvDanmakuMatchOutcome(emptyList(), "缺少作品名", "")
        }
        val safeEp = episodeNumber.coerceAtLeast(1)
        val safeSeason = seasonNumber.coerceAtLeast(1)

        // 汇总全部额外弹幕源（NAS 内置 /danmu-api + 扫码同步/自定义的弹幕源，自动去重）
        val extras = buildList {
            val nasBase = nasPrefs.nasBaseUrl.trim().trimEnd('/')
            if (nasBase.startsWith("http://", true) || nasBase.startsWith("https://", true)) {
                add(ExtraSource(name = "NAS弹幕", baseUrl = "$nasBase/danmu-api"))
            }
            val customUrl = danmakuPrefs.customApiUrl.trim().trimEnd('/')
            if (customUrl.startsWith("http://", true) || customUrl.startsWith("https://", true)) {
                if (none { it.baseUrl.equals(customUrl, ignoreCase = true) }) {
                    add(
                        ExtraSource(
                            name = "自建源",
                            baseUrl = customUrl,
                            token = danmakuPrefs.customApiToken.trim(),
                        ),
                    )
                }
            }
        }

        val (primaryRes, extraResults) = coroutineScope {
            val primaryDeferred = async {
                if (!officialClient.isConfigured) {
                    null
                } else {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        runCatching {
                            officialClient.fetchDanmakuForEpisode(
                                seriesTitle = queryTitle,
                                episodeNumber = safeEp,
                                seasonNumber = safeSeason,
                            )
                        }.getOrNull()
                    }
                }
            }
            val extraDeferreds = extras.map { src ->
                async {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        runCatching {
                            DandanplayClient(
                                appId = "",
                                appSecret = "",
                                baseUrl = src.baseUrl,
                                token = src.token,
                                sourceName = src.name,
                            ).fetchDanmakuForEpisode(
                                seriesTitle = queryTitle,
                                episodeNumber = safeEp,
                                seasonNumber = safeSeason,
                            )
                        }.getOrNull()
                    }
                }
            }

            // 官方源通常 <1s 即返回：命中后立刻通过渐进回调呈现，不让超时慢源拖延首条弹幕出现
            val primary = primaryDeferred.await()
            if (primary != null && primary.items.isNotEmpty() && onPartial != null) {
                val title = listOf(primary.animeTitle, primary.episodeTitle)
                    .filter { it.isNotBlank() }
                    .joinToString("  ")
                onPartial(
                    TvDanmakuMatchOutcome(
                        items = primary.items,
                        statusText = "已匹配 ${primary.items.size} 条弹幕",
                        matchTitle = title,
                    ),
                )
            }
            primary to extraDeferreds.awaitAll().filterNotNull()
        }

        val mergedMap = LinkedHashMap<String, DanmakuItem>()
        primaryRes?.items.orEmpty().forEach { item ->
            val key = "${(item.timeSec * 2).toInt()}|${item.text}"
            if (!mergedMap.containsKey(key)) mergedMap[key] = item
        }
        var extraAdded = 0
        extraResults.forEach { er ->
            er.items.forEach { item ->
                val key = "${(item.timeSec * 2).toInt()}|${item.text}"
                if (!mergedMap.containsKey(key)) {
                    mergedMap[key] = item
                    extraAdded++
                }
            }
        }
        val mergedList = mergedMap.values.sortedBy { it.timeSec }
        val primaryCount = primaryRes?.items?.size ?: 0
        val statusText = when {
            mergedList.isNotEmpty() && primaryCount == 0 && extraAdded > 0 ->
                "已匹配 ${mergedList.size} 条弹幕（自建源）"
            mergedList.isNotEmpty() && extraAdded > 0 ->
                "已匹配 ${mergedList.size} 条弹幕（含自建源 +$extraAdded）"
            mergedList.isNotEmpty() ->
                "已匹配 ${mergedList.size} 条弹幕"
            else -> resolveEmptyStatus(primaryRes, extraResults)
        }
        val matchSrc = primaryRes?.takeIf { it.animeTitle.isNotBlank() }
            ?: extraResults.firstOrNull { it.animeTitle.isNotBlank() }
        val matchTitle = listOf(matchSrc?.animeTitle.orEmpty(), matchSrc?.episodeTitle.orEmpty())
            .filter { it.isNotBlank() }
            .joinToString("  ")

        Log.i(
            TAG,
            "match query=$queryTitle S${safeSeason}E$safeEp -> total=${mergedList.size} (official=$primaryCount, extra=+$extraAdded) status=$statusText",
        )
        return TvDanmakuMatchOutcome(
            items = mergedList,
            statusText = statusText,
            matchTitle = matchTitle,
        )
    }

    private fun resolveEmptyStatus(
        primary: DandanplayMatchResult?,
        extras: List<DandanplayMatchResult>,
    ): String {
        val allNotes = buildList {
            primary?.statusNote?.takeIf { it.isNotBlank() }?.let { add(it) }
            extras.forEach { r -> r.statusNote.takeIf { it.isNotBlank() }?.let { add(it) } }
        }
        return when {
            allNotes.any { it.contains("暂无弹幕") } -> "该集暂无弹幕"
            allNotes.any { it.contains("未匹配") } -> "未匹配到弹幕源"
            allNotes.isNotEmpty() -> allNotes.first()
            else -> "未匹配到弹幕源"
        }
    }
}
