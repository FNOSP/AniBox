package com.anibox.mobile.tvbox

import android.content.Context
import com.anibox.core.network.TvboxClient
import com.anibox.core.network.TvboxImportPreview
import com.anibox.core.network.TvboxResolvedPlay
import com.anibox.core.network.TvboxRoad
import com.anibox.core.network.TvboxSearchItem
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxSourceSearchGroup
import com.anibox.core.network.TvboxVodSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 手机端统一 TVBox 执行引擎（流式高并发架构）：
 * - MACCMS / XML / T4 走纯网络 TvboxClient；
 * - CSP 插件源走 Android 原生 DexClassLoader Spider 运行时（AndroidCspSpiderRuntime）；
 * - searchStream 采用 12 路信号量高并发 + 单源 5 秒快速超时，哪个源先返回立刻推送给 UI，
 *   不再等待慢源/死源全部结束才展示。
 */
class MobileTvboxEngine private constructor(context: Context) {
    private val httpClient = TvboxClient()
    private val cspRuntime = AndroidCspSpiderRuntime(context)

    suspend fun fetchAndParseConfig(rawUrl: String): Result<TvboxImportPreview> =
        httpClient.fetchAndParseConfig(rawUrl)

    /**
     * 流式并发搜索：HTTP 源优先触发（通常 0.5~1.5s 出首结果），CSP 源紧随其后；
     * 每完成一个源立刻 emit，调用方收到首个命中即可展开选集，取消收集即自动中止剩余慢源。
     */
    fun searchStream(
        sources: List<TvboxVodSource>,
        keyword: String,
        perSourceTimeoutMs: Long = 8_500L,
        maxConcurrency: Int = 12,
    ): Flow<TvboxSourceSearchGroup> = channelFlow {
        val rawKw = keyword.trim()
        if (rawKw.isEmpty() || sources.isEmpty()) return@channelFlow
        val queryCandidates = SearchKeywordChain.build(rawKw)
        if (queryCandidates.isEmpty()) return@channelFlow

        // 严格尊重用户在「在线源」里自定义的先后排序顺序发射并发请求
        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))

        sources.forEach { src ->
            launch(Dispatchers.IO) {
                val group = semaphore.withPermit {
                    val result = withTimeoutOrNull(perSourceTimeoutMs) {
                        runCatching {
                            suspend fun runOnce(q: String): List<TvboxSearchItem> {
                                return if (src.kind == TvboxSourceKind.CSP) {
                                    cspRuntime.search(src, q)
                                } else {
                                    httpClient.searchMulti(listOf(src), q).firstOrNull()?.let { g ->
                                        if (g.error.isNotBlank()) throw IllegalStateException(g.error)
                                        g.items
                                    }.orEmpty()
                                }
                            }
                            var hits: List<TvboxSearchItem> = emptyList()
                            for (candidate in queryCandidates) {
                                hits = filterRelevantItems(candidate, runOnce(candidate))
                                if (hits.isNotEmpty()) break
                            }
                            hits
                        }
                    }
                    when {
                        result == null -> TvboxSourceSearchGroup(source = src, error = "超时")
                        result.isSuccess -> TvboxSourceSearchGroup(
                            source = src,
                            items = result.getOrDefault(emptyList()),
                        )
                        else -> {
                            val verdict = PageEvaluator.classifyThrowable(result.exceptionOrNull())
                            TvboxSourceSearchGroup(
                                source = src,
                                error = verdict.shortErrorLabel.ifBlank { "请求失败" },
                            )
                        }
                    }
                }
                send(group)
            }
        }
    }

    suspend fun searchMulti(
        sources: List<TvboxVodSource>,
        keyword: String,
    ): List<TvboxSourceSearchGroup> = searchStream(sources, keyword).toList()

    suspend fun fetchRoads(source: TvboxVodSource, vodId: String): Result<List<TvboxRoad>> {
        return if (source.kind == TvboxSourceKind.CSP) {
            cspRuntime.fetchRoads(source, vodId)
        } else {
            httpClient.fetchRoads(source, vodId)
        }
    }

    suspend fun resolvePlayUrl(
        source: TvboxVodSource,
        episodeUrl: String,
    ): Result<TvboxResolvedPlay> {
        return if (source.kind == TvboxSourceKind.CSP) {
            cspRuntime.resolvePlayUrl(source, episodeUrl)
        } else {
            httpClient.resolvePlayUrl(source, episodeUrl)
        }
    }

    companion object {
        @Volatile
        private var instance: MobileTvboxEngine? = null

        fun get(context: Context): MobileTvboxEngine {
            return instance ?: synchronized(this) {
                instance ?: MobileTvboxEngine(context.applicationContext).also { instance = it }
            }
        }

        /**
         * 标题相关性过滤（防止部分宽松采集站如建安资源忽略关键词返回首页无关影片霸屏）：
         * - 归一化去标点空白后计算匹配分；
         * - 仅保留完全匹配 / 包含匹配 / 有效字符重合度 >= 60% 的条目；
         * - 每个源按匹配分降序最多保留 3 条。
         */
        private fun filterRelevantItems(
            query: String,
            items: List<TvboxSearchItem>,
        ): List<TvboxSearchItem> {
            val nq = normalizeTitle(query)
            if (nq.isEmpty()) return items.take(3)
            return items
                .mapNotNull { item ->
                    val score = matchScore(nq, normalizeTitle(item.title))
                    if (score > 0) item to score else null
                }
                .sortedByDescending { it.second }
                .take(3)
                .map { it.first }
        }

        private fun normalizeTitle(raw: String): String =
            SearchKeywordChain.normalizeForMatch(raw)

        private fun matchScore(nq: String, nt: String): Int {
            if (nt.isEmpty()) return 0
            if (nt == nq) return 100
            if (nq.length >= 2 && nt.contains(nq)) return 88
            if (nt.length >= 2 && nq.contains(nt)) return 80
            // 字符集合重合率（针对剧名带季数/副标题变体）
            val qChars = nq.toSet()
            val tChars = nt.toSet()
            val hits = qChars.count { it in tChars }
            val ratio = hits.toFloat() / qChars.size.coerceAtLeast(1)
            val minHits = if (qChars.size <= 2) qChars.size else 2
            return if (hits >= minHits && ratio >= 0.60f) (ratio * 70).toInt() else 0
        }
    }
}
