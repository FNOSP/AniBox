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
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope

data class TvDetailBundle(
    val item: FnMediaItem,
    val logoUrl: String? = null,
    val seasons: List<FnSeason> = emptyList(),
    val initialEpisodes: List<FnEpisode> = emptyList(),
    val streamInfo: FnStreamInfo? = null,
    val tmdbExtras: TmdbDetailExtras? = null,
    val bgmSummary: BgmWorkSummary? = null,
    val multiRatings: List<MultiRatingItem> = emptyList(),
)

/**
 * TV 作品详情页并发聚合仓库：一次并行拉取飞牛条目、季/分集、媒体流技术规格、TMDB 透明 Logo/演职员、Bangumi 与多平台评分。
 */
class TvDetailRepository(
    private val appContext: Context,
    private val mediaRepository: FnMediaRepository,
    private val tmdbLogoClient: TmdbLogoClient,
    private val bgmDetailClient: BgmDetailClient,
    private val mdblistClient: MdblistRatingsClient,
) {
    suspend fun loadDetail(
        session: FnSession?,
        itemGuid: String,
        seedItem: FnMediaItem?,
        discoverOnly: Boolean,
    ): TvDetailBundle? {
        val baseItem = if (!discoverOnly && session != null) {
            runCatching { mediaRepository.fetchItemDetail(session, itemGuid) }.getOrNull() ?: seedItem
        } else {
            seedItem
        } ?: return null

        val isMovie = baseItem.type == "Movie"
        val isPersonalOrLive = baseItem.type in setOf("Video", "LiveChannel", "Directory", "Folder")
        val cachedLogo = baseItem.logoPath?.takeIf { it.isNotBlank() }
            ?: TvImageCache.getCachedLogo(appContext, baseItem.guid, baseItem.title, isMovie, baseItem.releaseYear)

        return supervisorScope {
            val seasonsDeferred = async {
                if (!discoverOnly && session != null && !isMovie && !isPersonalOrLive) {
                    runCatching { mediaRepository.fetchSeasons(session, baseItem.guid) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
            }
            val folderEpsDeferred = async {
                if (!discoverOnly && session != null && baseItem.type == "Video" && baseItem.parentGuid.isNotBlank()) {
                    runCatching { mediaRepository.fetchFolderVideos(session, baseItem.parentGuid) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
            }
            val streamDeferred = async {
                if (!discoverOnly && session != null && (isMovie || baseItem.type == "Video")) {
                    runCatching { mediaRepository.fetchStreamInfo(session, baseItem.guid) }.getOrNull()
                } else {
                    null
                }
            }
            val tmdbDeferred = async {
                if (!isPersonalOrLive && tmdbLogoClient.isConfigured) {
                    runCatching {
                        tmdbLogoClient.fetchDetailExtras(
                            title = baseItem.title,
                            isMovie = isMovie,
                            year = baseItem.releaseYear,
                        )
                    }.getOrNull()
                } else {
                    null
                }
            }
            val bgmDeferred = async {
                if (!isMovie && !isPersonalOrLive) {
                    val hint = itemGuid.removePrefix("discover-bgm-").toIntOrNull() ?: 0
                    runCatching { bgmDetailClient.fetchWorkSummary(baseItem.title, bgmIdHint = hint) }.getOrNull()
                } else {
                    null
                }
            }

            val seasons = seasonsDeferred.await()
            val folderEps = folderEpsDeferred.await()
            val firstSeasonEpisodes = if (folderEps.isNotEmpty()) {
                folderEps
            } else if (seasons.isNotEmpty() && session != null && !discoverOnly) {
                runCatching { mediaRepository.fetchEpisodes(session, seasons.first().guid) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }

            val extras = tmdbDeferred.await()
            val finalLogo = extras?.logoUrl?.takeIf { it.isNotBlank() } ?: cachedLogo
            if (!finalLogo.isNullOrBlank()) {
                TvImageCache.putCachedLogo(appContext, finalLogo, baseItem.guid, baseItem.title, isMovie, baseItem.releaseYear)
            }
            val tid = extras?.tmdbId?.takeIf { it > 0 } ?: baseItem.tmdbId
            val ratings = if (tid > 0 && mdblistClient.isConfigured) {
                runCatching { mdblistClient.fetchRatings(tid, isMovie) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val resolvedStream = streamDeferred.await() ?: run {
                val firstEpGuid = firstSeasonEpisodes.firstOrNull()?.guid
                if (!discoverOnly && session != null && !firstEpGuid.isNullOrBlank()) {
                    runCatching { mediaRepository.fetchStreamInfo(session, firstEpGuid) }.getOrNull()
                } else {
                    null
                }
            }

            TvDetailBundle(
                item = baseItem,
                logoUrl = finalLogo,
                seasons = seasons,
                initialEpisodes = firstSeasonEpisodes,
                streamInfo = resolvedStream,
                tmdbExtras = extras,
                bgmSummary = bgmDeferred.await(),
                multiRatings = ratings,
            )
        }
    }

    suspend fun loadEpisodes(session: FnSession, seasonGuid: String): List<FnEpisode> =
        runCatching { mediaRepository.fetchEpisodes(session, seasonGuid) }.getOrDefault(emptyList())
}
