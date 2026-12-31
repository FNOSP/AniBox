package com.anibox.tv.data

import android.content.Context
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSeason
import com.anibox.core.model.FnSession
import com.anibox.core.model.FnStreamInfo
import com.anibox.core.model.TmdbDetailExtras
import com.anibox.core.network.BgmDetailClient
import com.anibox.core.network.BgmWorkSummary
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.network.TmdbLogoClient
import com.anibox.tv.app.TvImageCache
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class TvDetailBundle(
    val item: FnMediaItem,
    val logoUrl: String? = null,
    val seasons: List<FnSeason> = emptyList(),
    val initialEpisodes: List<FnEpisode> = emptyList(),
    val streamInfo: FnStreamInfo? = null,
    val streamOwnerGuid: String = "",
    val tmdbExtras: TmdbDetailExtras? = null,
    val bgmSummary: BgmWorkSummary? = null,
    val multiRatings: List<MultiRatingItem> = emptyList(),
)

/**
 * TV 作品详情页渐进式流式加载仓库（对照手机端 DetailContentLoader）：
 * - 0ms 瞬时输出 seedItem / 内存缓存 / 本地透明 Logo，彻底消除全屏黑屏转圈；
 * - 飞牛局域网核心数据（条目详情、选季与分集、媒体流规格）与外部富化（TMDB、Bangumi、MDBList）
 *   各自在独立子协程中并行起飞、独立带超时护栏、互不阻塞。
 */
class TvDetailRepository(
    private val appContext: Context,
    private val mediaRepository: FnMediaRepository,
    private val tmdbLogoClient: TmdbLogoClient,
    private val bgmDetailClient: BgmDetailClient,
    private val mdblistClient: MdblistRatingsClient,
) {
    private data class CacheEntry(
        val bundle: TvDetailBundle,
        val savedAtMs: Long,
    )

    private val detailCache = ConcurrentHashMap<String, CacheEntry>()

    private fun cacheKey(session: FnSession?, itemGuid: String): String =
        "${session?.accountCacheKey ?: "guest"}|$itemGuid"

    fun peek(session: FnSession?, itemGuid: String): TvDetailBundle? {
        val entry = detailCache[cacheKey(session, itemGuid)] ?: return null
        if (System.currentTimeMillis() - entry.savedAtMs > CACHE_TTL_MS) {
            detailCache.remove(cacheKey(session, itemGuid))
            return null
        }
        return entry.bundle
    }

    fun resolveCachedLogo(item: FnMediaItem): String? {
        val isMovie = item.type.equals("Movie", ignoreCase = true)
        return item.logoPath?.takeIf { it.isNotBlank() }
            ?: TvImageCache.getCachedLogo(appContext, item.guid, item.title, isMovie, item.releaseYear)
    }

    private fun saveCache(session: FnSession?, itemGuid: String, bundle: TvDetailBundle) {
        if (detailCache.size >= MAX_CACHE_ENTRIES) {
            val oldest = detailCache.entries.minByOrNull { it.value.savedAtMs }?.key
            if (oldest != null) detailCache.remove(oldest)
        }
        detailCache[cacheKey(session, itemGuid)] = CacheEntry(
            bundle = bundle,
            savedAtMs = System.currentTimeMillis(),
        )
    }

    /**
     * 渐进式流式加载作品详情：
     * - 种子条目与本地缓存立即可用，不阻塞首帧；
     * - 飞牛核心数据与外网富化各自分支并行完成，任一外网超时或失败不影响页面正常展示与播放。
     */
    suspend fun loadProgressive(
        session: FnSession?,
        itemGuid: String,
        seedItem: FnMediaItem?,
        discoverOnly: Boolean,
        onBaseReady: (item: FnMediaItem, logoUrl: String?) -> Unit,
        onItemUpdated: (FnMediaItem) -> Unit,
        onEpisodesLoading: (Boolean) -> Unit,
        onSeasonsAndEpisodesReady: (seasons: List<FnSeason>, episodes: List<FnEpisode>) -> Unit,
        onStreamInfoReady: (info: FnStreamInfo?, ownerGuid: String) -> Unit,
        onTmdbExtrasReady: (extras: TmdbDetailExtras?, logoUrl: String?) -> Unit,
        onBgmSummaryReady: (BgmWorkSummary?) -> Unit,
        onMultiRatingsReady: (List<MultiRatingItem>) -> Unit,
    ) {
        val cached = peek(session, itemGuid)
        val initialSeed = cached?.item ?: seedItem

        var latestItem: FnMediaItem? = initialSeed
        var latestLogo: String? = cached?.logoUrl ?: initialSeed?.let(::resolveCachedLogo)
        var latestSeasons: List<FnSeason> = cached?.seasons.orEmpty()
        var latestEpisodes: List<FnEpisode> = cached?.initialEpisodes.orEmpty()
        var latestStream: FnStreamInfo? = cached?.streamInfo
        var latestStreamOwnerGuid: String = cached?.streamOwnerGuid.orEmpty()
        var latestTmdb: TmdbDetailExtras? = cached?.tmdbExtras
        var latestBgm: BgmWorkSummary? = cached?.bgmSummary
        var latestRatings: List<MultiRatingItem> = cached?.multiRatings.orEmpty()

        // 阶段 0：只要已有缓存或种子条目，0ms 立刻点亮首屏
        if (initialSeed != null) {
            onBaseReady(initialSeed, latestLogo)
        }

        // 若无种子条目（极端直链场景），仅等待飞牛局域网单次 fetchItemDetail，绝不等外部接口
        val effectiveBase = initialSeed ?: run {
            if (!discoverOnly && session != null) {
                val fetched = withTimeoutOrNull(FN_LOCAL_TIMEOUT_MS) {
                    runCatching { mediaRepository.fetchItemDetail(session, itemGuid) }.getOrNull()
                }
                if (fetched != null) {
                    latestItem = fetched
                    latestLogo = resolveCachedLogo(fetched)
                    onBaseReady(fetched, latestLogo)
                }
                fetched
            } else {
                null
            }
        } ?: return

        val isMovie = effectiveBase.type.equals("Movie", ignoreCase = true)
        val isEpisode = effectiveBase.type.equals("Episode", ignoreCase = true)
        val isPersonalOrLive = effectiveBase.type in setOf("Video", "LiveChannel", "Directory", "Folder")
        val ratingsDispatched = AtomicBoolean(false)

        supervisorScope {
            // 1A. 飞牛完整条目刷新（同步最新简介、收藏、已看、分辨率、tmdbId，不覆盖已有 logoPath）
            if (!discoverOnly && session != null && initialSeed != null) {
                launch {
                    val fresh = withTimeoutOrNull(FN_LOCAL_TIMEOUT_MS) {
                        runCatching { mediaRepository.fetchItemDetail(session, itemGuid) }.getOrNull()
                    } ?: return@launch
                    val merged = fresh.copy(
                        posterPath = fresh.posterPath ?: effectiveBase.posterPath,
                        backdropPath = fresh.backdropPath ?: effectiveBase.backdropPath,
                        logoPath = fresh.logoPath?.takeIf { it.isNotBlank() } ?: effectiveBase.logoPath,
                        overview = fresh.overview.ifBlank { effectiveBase.overview },
                        voteAverage = if (fresh.voteAverage > 0.0) fresh.voteAverage else effectiveBase.voteAverage,
                        tmdbId = if (fresh.tmdbId > 0) fresh.tmdbId else effectiveBase.tmdbId,
                    )
                    latestItem = merged
                    onItemUpdated(merged)
                    if (merged.tmdbId > 0 && mdblistClient.isConfigured && ratingsDispatched.compareAndSet(false, true)) {
                        launch {
                            val r = withTimeoutOrNull(EXTERNAL_SHORT_TIMEOUT_MS) {
                                runCatching { mdblistClient.fetchRatings(merged.tmdbId, isMovie) }.getOrDefault(emptyList())
                            }.orEmpty()
                            if (r.isNotEmpty()) {
                                latestRatings = r
                                onMultiRatingsReady(r)
                            }
                        }
                    }
                }
            }

            // 1B. 飞牛选季、分集列表与首集流信息（仅局域网，极速返回）
            if (!discoverOnly && session != null && !isMovie) {
                launch {
                    if (latestEpisodes.isEmpty()) onEpisodesLoading(true)
                    try {
                        when {
                            effectiveBase.type == "Video" && effectiveBase.parentGuid.isNotBlank() -> {
                                val folderEps = withTimeoutOrNull(FN_LOCAL_TIMEOUT_MS) {
                                    runCatching { mediaRepository.fetchFolderVideos(session, effectiveBase.parentGuid) }
                                        .getOrDefault(emptyList())
                                }.orEmpty()
                                latestEpisodes = folderEps
                                onSeasonsAndEpisodesReady(emptyList(), folderEps)
                            }
                            isEpisode && effectiveBase.parentGuid.isNotBlank() -> {
                                val eps = withTimeoutOrNull(FN_LOCAL_TIMEOUT_MS) {
                                    runCatching { mediaRepository.fetchEpisodes(session, effectiveBase.parentGuid) }
                                        .getOrDefault(emptyList())
                                }.orEmpty()
                                latestEpisodes = eps
                                onSeasonsAndEpisodesReady(emptyList(), eps)
                            }
                            !isPersonalOrLive -> {
                                val seasons = withTimeoutOrNull(FN_LOCAL_TIMEOUT_MS) {
                                    runCatching { mediaRepository.fetchSeasons(session, effectiveBase.guid) }
                                        .getOrDefault(emptyList())
                                }.orEmpty()
                                val firstSeason = seasons.firstOrNull()
                                val firstEps = if (firstSeason != null) {
                                    withTimeoutOrNull(FN_LOCAL_TIMEOUT_MS) {
                                        runCatching { mediaRepository.fetchEpisodes(session, firstSeason.guid) }
                                            .getOrDefault(emptyList())
                                    }.orEmpty()
                                } else {
                                    emptyList()
                                }
                                latestSeasons = seasons
                                latestEpisodes = firstEps
                                onSeasonsAndEpisodesReady(seasons, firstEps)
                            }
                        }
                    } finally {
                        onEpisodesLoading(false)
                    }

                    // 拿到首集后后台静默补全分辨率与多版本卡，绝不阻塞剧集展示（并精确记录该流所属的集 guid）
                    val streamTarget = latestEpisodes.firstOrNull()?.guid
                    if (!streamTarget.isNullOrBlank() && latestStream == null) {
                        val stream = withTimeoutOrNull(FN_LOCAL_TIMEOUT_MS) {
                            runCatching { mediaRepository.fetchStreamInfo(session, streamTarget) }.getOrNull()
                        }
                        if (stream != null) {
                            latestStream = stream
                            latestStreamOwnerGuid = streamTarget
                            onStreamInfoReady(stream, streamTarget)
                        }
                    }
                }
            }

            // 1C. 电影 / 单视频直接并发拉流信息（分辨率与多版本卡）
            if (!discoverOnly && session != null && (isMovie || effectiveBase.type == "Video")) {
                launch {
                    val stream = withTimeoutOrNull(FN_LOCAL_TIMEOUT_MS) {
                        runCatching { mediaRepository.fetchStreamInfo(session, effectiveBase.guid) }.getOrNull()
                    }
                    if (stream != null) {
                        latestStream = stream
                        latestStreamOwnerGuid = effectiveBase.guid
                        onStreamInfoReady(stream, effectiveBase.guid)
                    }
                }
            }

            // 2A. 种子已有 tmdbId 时立即并发拉 MDBList 多平台评分（不等 TMDB）
            if (effectiveBase.tmdbId > 0 && mdblistClient.isConfigured && latestRatings.isEmpty() &&
                ratingsDispatched.compareAndSet(false, true)
            ) {
                launch {
                    val r = withTimeoutOrNull(EXTERNAL_SHORT_TIMEOUT_MS) {
                        runCatching { mdblistClient.fetchRatings(effectiveBase.tmdbId, isMovie) }.getOrDefault(emptyList())
                    }.orEmpty()
                    if (r.isNotEmpty()) {
                        latestRatings = r
                        onMultiRatingsReady(r)
                    }
                }
            }

            // 2B. 外网 TMDB 详情富化（透明 Logo、中文题材、演职员；独立 8s 超时护栏，绝不卡主界面）
            if (!isPersonalOrLive && tmdbLogoClient.isConfigured && latestTmdb == null) {
                launch {
                    val extras = withTimeoutOrNull(EXTERNAL_TIMEOUT_MS) {
                        runCatching {
                            tmdbLogoClient.fetchDetailExtras(
                                title = effectiveBase.title,
                                isMovie = isMovie,
                                year = effectiveBase.releaseYear,
                            )
                        }.getOrNull()
                    }
                    if (extras != null) {
                        latestTmdb = extras
                        val extraLogo = extras.logoUrl?.takeIf { it.isNotBlank() }
                        if (!extraLogo.isNullOrBlank()) {
                            latestLogo = extraLogo
                            TvImageCache.putCachedLogo(
                                appContext,
                                extraLogo,
                                effectiveBase.guid,
                                effectiveBase.title,
                                isMovie,
                                effectiveBase.releaseYear,
                            )
                        }
                        onTmdbExtrasReady(extras, extraLogo)
                        val tid = extras.tmdbId
                        if (tid > 0 && mdblistClient.isConfigured && ratingsDispatched.compareAndSet(false, true)) {
                            val r = withTimeoutOrNull(EXTERNAL_SHORT_TIMEOUT_MS) {
                                runCatching { mdblistClient.fetchRatings(tid, isMovie) }.getOrDefault(emptyList())
                            }.orEmpty()
                            if (r.isNotEmpty()) {
                                latestRatings = r
                                onMultiRatingsReady(r)
                            }
                        }
                    }
                }
            }

            // 2C. 外网 Bangumi 评分富化（独立 8s 超时护栏，慢或不通直接静默跳过）
            if (!isMovie && !isPersonalOrLive && latestBgm == null) {
                launch {
                    val hint = itemGuid.removePrefix("discover-bgm-").toIntOrNull() ?: 0
                    val summary = withTimeoutOrNull(EXTERNAL_TIMEOUT_MS) {
                        runCatching { bgmDetailClient.fetchWorkSummary(effectiveBase.title, bgmIdHint = hint) }.getOrNull()
                    }
                    if (summary != null) {
                        latestBgm = summary
                        onBgmSummaryReady(summary)
                    }
                }
            }
        }

        // 写回内存快缓存，二次进入 0ms 满血秒开
        latestItem?.let { finalItem ->
            saveCache(
                session = session,
                itemGuid = itemGuid,
                bundle = TvDetailBundle(
                    item = finalItem,
                    logoUrl = latestLogo,
                    seasons = latestSeasons,
                    initialEpisodes = latestEpisodes,
                    streamInfo = latestStream,
                    streamOwnerGuid = latestStreamOwnerGuid,
                    tmdbExtras = latestTmdb,
                    bgmSummary = latestBgm,
                    multiRatings = latestRatings,
                ),
            )
        }
    }

    suspend fun loadEpisodes(session: FnSession, seasonGuid: String): List<FnEpisode> =
        withTimeoutOrNull(FN_LOCAL_TIMEOUT_MS) {
            runCatching { mediaRepository.fetchEpisodes(session, seasonGuid) }.getOrDefault(emptyList())
        }.orEmpty()

    companion object {
        private const val CACHE_TTL_MS = 5L * 60L * 1000L
        private const val MAX_CACHE_ENTRIES = 30
        private const val FN_LOCAL_TIMEOUT_MS = 8_000L
        private const val EXTERNAL_TIMEOUT_MS = 8_000L
        private const val EXTERNAL_SHORT_TIMEOUT_MS = 6_000L
    }
}
