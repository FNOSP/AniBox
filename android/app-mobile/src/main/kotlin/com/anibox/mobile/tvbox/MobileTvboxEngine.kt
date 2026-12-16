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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 手机端统一 TVBox 执行引擎：
 * - MACCMS / XML / T4 走纯网络 TvboxClient；
 * - CSP 插件源走 Android 原生 DexClassLoader Spider 运行时（AndroidCspSpiderRuntime）。
 */
class MobileTvboxEngine private constructor(context: Context) {
    private val httpClient = TvboxClient()
    private val cspRuntime = AndroidCspSpiderRuntime(context)

    suspend fun fetchAndParseConfig(rawUrl: String): Result<TvboxImportPreview> =
        httpClient.fetchAndParseConfig(rawUrl)

    suspend fun searchMulti(
        sources: List<TvboxVodSource>,
        keyword: String,
    ): List<TvboxSourceSearchGroup> = coroutineScope {
        val kw = keyword.trim()
        if (kw.isEmpty() || sources.isEmpty()) return@coroutineScope emptyList()

        val httpSources = sources.filter { it.kind != TvboxSourceKind.CSP }
        val cspSources = sources.filter { it.kind == TvboxSourceKind.CSP }

        val httpDeferred = async {
            if (httpSources.isEmpty()) emptyList() else httpClient.searchMulti(httpSources, kw)
        }
        val cspDeferred = async {
            if (cspSources.isEmpty()) {
                emptyList()
            } else {
                val out = mutableListOf<TvboxSourceSearchGroup>()
                for (chunk in cspSources.chunked(4)) {
                    val batch = chunk.map { src ->
                        async(Dispatchers.IO) {
                            val res = withTimeoutOrNull(14_000L) {
                                runCatching { cspRuntime.search(src, kw) }
                            }
                            when {
                                res == null -> TvboxSourceSearchGroup(source = src, error = "超时")
                                res.isSuccess -> TvboxSourceSearchGroup(
                                    source = src,
                                    items = res.getOrDefault(emptyList()),
                                )
                                else -> TvboxSourceSearchGroup(
                                    source = src,
                                    error = res.exceptionOrNull()?.message?.take(60) ?: "插件执行失败",
                                )
                            }
                        }
                    }.awaitAll()
                    out += batch
                }
                out
            }
        }
        httpDeferred.await() + cspDeferred.await()
    }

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
