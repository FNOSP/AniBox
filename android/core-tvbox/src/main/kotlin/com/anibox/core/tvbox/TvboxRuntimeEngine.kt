package com.anibox.core.tvbox

import android.content.Context
import android.util.Log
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
 * 手机端统一 TVBox 执行引擎（分池流式高并发架构）：
 * - MACCMS / XML / T4 走纯网络 TvboxClient（协程可取消异步请求，单源 5.5s 快速超时）；
 * - CSP 插件源走 Android 原生 DexClassLoader Spider 运行时（AndroidCspSpiderRuntime）；
 * - HTTP 源与 CSP 源独立信号量分池并发，HTTP 快源优先发射，0.5~1.5s 出首结果即刻推送给 UI，
 *   不再被 CSP 下载 JAR 或慢源/死源阻塞。
 */
class TvboxRuntimeEngine private constructor(context: Context) {
    private val httpClient = TvboxClient()
    private val cspRuntime = AndroidCspSpiderRuntime(context)
    private val animekoSelectorRuntime = AnimekoSelectorRuntime(context)
    private val animekoJsonApiRuntime = AnimekoJsonApiRuntime()

    suspend fun fetchAndParseConfig(rawUrl: String): Result<TvboxImportPreview> =
        httpClient.fetchAndParseConfig(rawUrl)

    /**
     * 流式并发搜索：HTTP 源优先发射（独立信号量，通常 0.4~1.5s 出首结果），CSP 源独立并发紧随其后；
     * 每完成一个源立刻 send，调用方收到首个命中即可展开选集，取消收集即自动中止剩余慢源。
     */
    fun searchStream(
        sources: List<TvboxVodSource>,
        keyword: String,
        perSourceTimeoutMs: Long = 5_500L,
        cspTimeoutMs: Long = 9_000L,
        maxHttpConcurrency: Int = 8,
        maxCspConcurrency: Int = 6,
    ): Flow<TvboxSourceSearchGroup> = channelFlow {
        val rawKw = keyword.trim()
        if (rawKw.isEmpty() || sources.isEmpty()) return@channelFlow
        val queryCandidates = SearchKeywordChain.build(rawKw)
        if (queryCandidates.isEmpty()) return@channelFlow

        val httpSemaphore = Semaphore(maxHttpConcurrency.coerceAtLeast(1))
        val cspSemaphore = Semaphore(maxCspConcurrency.coerceAtLeast(1))

        // HTTP 快源优先发射（保留用户组内相对顺序），避免排在前面的 CSP 下载/慢源挡住首结果
        val (httpSources, cspSources) = sources.partition { it.kind != TvboxSourceKind.CSP }
        val ordered = httpSources + cspSources

        ordered.forEach { src ->
            launch(Dispatchers.IO) {
                val isCsp = src.kind == TvboxSourceKind.CSP
                val sem = if (isCsp) cspSemaphore else httpSemaphore
                val timeoutMs = if (isCsp) cspTimeoutMs else perSourceTimeoutMs
                val group = sem.withPermit {
                    val result = withTimeoutOrNull(timeoutMs) {
                        runCatching {
                            suspend fun runOnce(q: String): List<TvboxSearchItem> {
                                return when (src.kind) {
                                    TvboxSourceKind.CSP -> cspRuntime.search(src, q)
                                    TvboxSourceKind.ANI_SELECTOR -> animekoSelectorRuntime.search(src, q)
                                    TvboxSourceKind.ANI_JSON_API -> animekoJsonApiRuntime.search(src, q)
                                    else -> httpClient.searchSingleSource(src, q)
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
                        result == null -> {
                            Log.w(TAG, "search timeout: [${src.kind}] ${src.name} (${timeoutMs}ms)")
                            TvboxSourceSearchGroup(source = src, error = "超时")
                        }
                        result.isSuccess -> TvboxSourceSearchGroup(
                            source = src,
                            items = result.getOrDefault(emptyList()),
                        )
                        else -> {
                            val err = result.exceptionOrNull()
                            val verdict = PageEvaluator.classifyThrowable(err)
                            val label = verdict.shortErrorLabel.ifBlank { "请求失败" }
                            Log.w(TAG, "search failed: [${src.kind}] ${src.name} -> $label (${err?.message})")
                            TvboxSourceSearchGroup(
                                source = src,
                                error = label,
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
        return when (source.kind) {
            TvboxSourceKind.CSP -> cspRuntime.fetchRoads(source, vodId)
            TvboxSourceKind.ANI_SELECTOR -> animekoSelectorRuntime.fetchRoads(source, vodId)
            TvboxSourceKind.ANI_JSON_API -> animekoJsonApiRuntime.fetchRoads(source, vodId)
            else -> httpClient.fetchRoads(source, vodId)
        }
    }

    suspend fun resolvePlayUrl(
        source: TvboxVodSource,
        episodeUrl: String,
    ): Result<TvboxResolvedPlay> {
        return when (source.kind) {
            TvboxSourceKind.CSP -> cspRuntime.resolvePlayUrl(source, episodeUrl)
            TvboxSourceKind.ANI_SELECTOR -> animekoSelectorRuntime.resolvePlayUrl(source, episodeUrl)
            TvboxSourceKind.ANI_JSON_API -> animekoJsonApiRuntime.resolvePlayUrl(source, episodeUrl)
            else -> httpClient.resolvePlayUrl(source, episodeUrl)
        }
    }

    companion object {
        private const val TAG = "AniBoxTvbox"

        @Volatile
        private var instance: TvboxRuntimeEngine? = null

        fun get(context: Context): TvboxRuntimeEngine {
            return instance ?: synchronized(this) {
                instance ?: TvboxRuntimeEngine(context.applicationContext).also { instance = it }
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
            return if (hits >= minHits && ratio >= 0.50f) (ratio * 70).toInt() else 0
        }
    }
}
