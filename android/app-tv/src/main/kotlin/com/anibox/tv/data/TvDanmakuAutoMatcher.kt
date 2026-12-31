package com.anibox.tv.data

import android.os.SystemClock
import android.util.Log
import com.anibox.core.model.DanmakuItem
import com.anibox.core.network.DandanplayClient
import com.anibox.core.network.DandanplayMatchResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

data class TvDanmakuMatchOutcome(
    val items: List<DanmakuItem>,
    val statusText: String,
    val matchTitle: String,
)

/**
 * TV 端多源弹幕自动匹配引擎（独立领域服务，与手机端统一“任一快源秒现 + 可取消硬超时 + 零新增不抖动”架构）：
 * 1. 剧名深度清洗（剥离集号/季号/年份/副标题）；
 * 2. 并发请求全部可用源：官方弹弹play + AniBox NAS 内置 `/danmu-api` + 用户自定义弹幕源；
 * 3. 单源 7.5 秒硬超时隔离（联动 OkHttp `call.cancel()` 毫秒级释放慢源连接），
 *    任意快源先到即触发 `onPartial` 秒现弹幕，其余源收敛后仅在真的新增弹幕时平滑合并。
 */
object TvDanmakuAutoMatcher {
    private const val TAG = "AniBoxTvDanmaku"
    // NAS 内置 /danmu-api 现已走 SSE 流式早停（350ms~1s 命中，无命中 5.8s 自动止损），
    // 外层给 14s 兜底长电影海量弹幕冷爬下载，快源仍通过 onPartial 秒现
    private const val PRIMARY_SOURCE_TIMEOUT_MS = 15_000L
    private const val EXTRA_SOURCE_TIMEOUT_MS = 14_000L

    private data class ExtraSource(
        val name: String,
        val baseUrl: String,
        val token: String = "",
    )

    private data class SourceResult(
        val isPrimary: Boolean,
        val sourceName: String,
        val result: DandanplayMatchResult?,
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
        bypassCircuitBreaker: Boolean = false,
    ): TvDanmakuMatchOutcome {
        val startedAtMs = SystemClock.elapsedRealtime()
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

        val partialDelivered = AtomicBoolean(false)
        var partialItemsRef: List<DanmakuItem>? = null
        var partialFirstPrimary = false

        val allResults = coroutineScope {
            val totalSources = 1 + extras.size
            val fastChannel = Channel<SourceResult>(totalSources)

            val primaryDeferred = async {
                val res = if (!officialClient.isConfigured) {
                    null
                } else {
                    withTimeoutOrNull(PRIMARY_SOURCE_TIMEOUT_MS) {
                        runCatching {
                            officialClient.fetchDanmakuForEpisode(
                                seriesTitle = queryTitle,
                                episodeNumber = safeEp,
                                seasonNumber = safeSeason,
                                bypassCircuitBreaker = bypassCircuitBreaker,
                            )
                        }.getOrNull()
                    }
                }
                val sr = SourceResult(isPrimary = true, sourceName = "弹弹play", result = res)
                fastChannel.trySend(sr)
                sr
            }
            val extraDeferreds = extras.map { src ->
                async {
                    val res = withTimeoutOrNull(EXTRA_SOURCE_TIMEOUT_MS) {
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
                                bypassCircuitBreaker = bypassCircuitBreaker,
                            )
                        }.getOrNull()
                    }
                    val sr = SourceResult(isPrimary = false, sourceName = src.name, result = res)
                    fastChannel.trySend(sr)
                    sr
                }
            }

            // 任一快源先返回即刻上屏，避免等待超时慢源或偶发波动的官方源
            val fastListener = launch {
                repeat(totalSources) {
                    val sr = fastChannel.receive()
                    val r = sr.result
                    if (r != null && r.items.isNotEmpty() && partialDelivered.compareAndSet(false, true)) {
                        partialItemsRef = r.items
                        partialFirstPrimary = sr.isPrimary
                        val title = listOf(r.animeTitle, r.episodeTitle)
                            .filter { it.isNotBlank() }
                            .joinToString("  ")
                        val status = if (sr.isPrimary) {
                            "已匹配 ${r.items.size} 条弹幕"
                        } else {
                            "已匹配 ${r.items.size} 条弹幕（自建源）"
                        }
                        Log.i(
                            TAG,
                            "fast-hit query=$queryTitle S${safeSeason}E$safeEp via=${sr.sourceName} count=${r.items.size} in ${SystemClock.elapsedRealtime() - startedAtMs}ms",
                        )
                        onPartial?.invoke(
                            TvDanmakuMatchOutcome(
                                items = r.items,
                                statusText = status,
                                matchTitle = title,
                            ),
                        )
                    }
                }
            }

            val primary = primaryDeferred.await()
            val extraList = extraDeferreds.awaitAll()
            fastListener.join()
            fastChannel.close()
            listOf(primary) + extraList
        }

        val primaryRes = allResults.firstOrNull { it.isPrimary }?.result
        val extraResults = allResults.filter { !it.isPrimary }.mapNotNull { it.result }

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
        val primaryCount = primaryRes?.items?.size ?: 0
        val finalItems = when {
            partialFirstPrimary && extraAdded == 0 && partialItemsRef != null -> partialItemsRef!!
            !partialFirstPrimary && primaryCount == 0 && extraResults.count { it.items.isNotEmpty() } == 1 && partialItemsRef != null ->
                partialItemsRef!!
            else -> mergedMap.values.sortedBy { it.timeSec }
        }
        val statusText = when {
            finalItems.isNotEmpty() && primaryCount == 0 && extraAdded > 0 ->
                "已匹配 ${finalItems.size} 条弹幕（自建源）"
            finalItems.isNotEmpty() && extraAdded > 0 ->
                "已匹配 ${finalItems.size} 条弹幕（含自建源 +$extraAdded）"
            finalItems.isNotEmpty() ->
                "已匹配 ${finalItems.size} 条弹幕"
            else -> resolveEmptyStatus(primaryRes, extraResults)
        }
        val matchSrc = primaryRes?.takeIf { it.animeTitle.isNotBlank() }
            ?: extraResults.firstOrNull { it.animeTitle.isNotBlank() }
        val matchTitle = listOf(matchSrc?.animeTitle.orEmpty(), matchSrc?.episodeTitle.orEmpty())
            .filter { it.isNotBlank() }
            .joinToString("  ")

        Log.i(
            TAG,
            "match query=$queryTitle S${safeSeason}E$safeEp -> total=${finalItems.size} (official=$primaryCount, extra=+$extraAdded) in ${SystemClock.elapsedRealtime() - startedAtMs}ms status=$statusText",
        )
        return TvDanmakuMatchOutcome(
            items = finalItems,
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
