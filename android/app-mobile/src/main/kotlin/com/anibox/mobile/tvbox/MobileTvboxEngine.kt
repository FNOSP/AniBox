package com.anibox.mobile.tvbox

import android.content.Context
import com.anibox.core.network.TvboxClient
import com.anibox.core.network.TvboxImportPreview
import com.anibox.core.network.TvboxResolvedPlay
import com.anibox.core.network.TvboxRoad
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
        perSourceTimeoutMs: Long = 5_000L,
        maxConcurrency: Int = 12,
    ): Flow<TvboxSourceSearchGroup> = channelFlow {
        val kw = keyword.trim()
        if (kw.isEmpty() || sources.isEmpty()) return@channelFlow

        // HTTP 源（苹果CMS JSON/XML/T4）通常响应极快，排在最前优先发射，缩短首屏命中延迟
        val ordered = sources.sortedBy { if (it.kind == TvboxSourceKind.CSP) 1 else 0 }
        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))

        ordered.forEach { src ->
            launch(Dispatchers.IO) {
                val group = semaphore.withPermit {
                    val result = withTimeoutOrNull(perSourceTimeoutMs) {
                        runCatching {
                            if (src.kind == TvboxSourceKind.CSP) {
                                cspRuntime.search(src, kw)
                            } else {
                                httpClient.searchMulti(listOf(src), kw).firstOrNull()?.let { g ->
                                    if (g.error.isNotBlank()) throw IllegalStateException(g.error)
                                    g.items
                                }.orEmpty()
                            }
                        }
                    }
                    when {
                        result == null -> TvboxSourceSearchGroup(source = src, error = "超时")
                        result.isSuccess -> TvboxSourceSearchGroup(
                            source = src,
                            items = result.getOrDefault(emptyList()),
                        )
                        else -> TvboxSourceSearchGroup(
                            source = src,
                            error = result.exceptionOrNull()?.message?.take(60) ?: "请求失败",
                        )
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
    }
}
