package com.anibox.mobile.data

import android.content.Context
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSeason
import com.anibox.core.model.FnSession
import com.anibox.core.model.TmdbDetailExtras
import com.anibox.core.network.BgmDetailClient
import com.anibox.core.network.BgmWorkSummary
import com.anibox.core.network.CommunityClient
import com.anibox.core.network.CommunityWorkSummary
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.network.TmdbLogoClient
import com.anibox.core.network.TraktCommentItem
import com.anibox.core.network.TraktCommentsClient
import com.anibox.mobile.ui.components.LogoUrlCache
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

data class DetailSupplementalData(
    val multiRatings: List<MultiRatingItem> = emptyList(),
    val traktComments: List<TraktCommentItem> = emptyList(),
    val communitySummary: CommunityWorkSummary = CommunityWorkSummary(),
)

/**
 * 作品详情页并发数据加载器：
 * - 将原 `DetailScreen` 中的多段串行瀑布请求改为 `supervisorScope` 并发调度（季/文件夹列表、TMDB 富化、Bangumi 评分同步起飞）；
 * - 统一复用 `MobileAppContainer` 中的共享网络客户端，杜绝每次打开详情页新建 5 套 OkHttpClient。
 */
class DetailContentLoader(
    private val appContext: Context,
    private val mediaRepository: FnMediaRepository,
    val tmdbLogoClient: TmdbLogoClient,
    val bgmDetailClient: BgmDetailClient,
    val mdblistClient: MdblistRatingsClient,
    val traktCommentsClient: TraktCommentsClient,
    val communityClient: CommunityClient,
) {
    suspend fun loadInitial(
        itemGuid: String,
        session: FnSession,
        seedItem: FnMediaItem?,
        isDiscoverOnly: Boolean,
        onDetailReady: (item: FnMediaItem?, resolvedLogo: String?) -> Unit,
        onFolderEpisodesReady: (List<FnEpisode>) -> Unit,
        onSeasonsReady: (List<FnSeason>) -> Unit,
        onExtrasLoading: (Boolean) -> Unit,
        onExtrasReady: (TmdbDetailExtras?, String?) -> Unit,
        onBgmLoading: (Boolean) -> Unit,
        onBgmReady: (BgmWorkSummary?) -> Unit,
    ) {
        val item = seedItem ?: mediaRepository.fetchItemDetail(session, itemGuid)
        val resolvedLogo = item?.logoPath?.takeIf { it.isNotBlank() }
            ?: LogoUrlCache.get(
                context = appContext,
                guid = itemGuid,
                title = item?.title,
                isMovie = item?.type == "Movie",
                year = item?.releaseYear.orEmpty(),
            )
        if (!resolvedLogo.isNullOrBlank()) {
            LogoUrlCache.put(
                context = appContext,
                logoUrl = resolvedLogo,
                guid = itemGuid,
                title = item?.title,
                isMovie = item?.type == "Movie",
                year = item?.releaseYear.orEmpty(),
            )
        }
        onDetailReady(item, resolvedLogo)
        if (item == null) return

        val isPersonalOrLive = item.type in setOf("Video", "LiveChannel", "Directory", "Folder")

        // 并发拉取：季/文件夹视频、TMDB 详情拓展、Bangumi 评分互不阻塞！
        supervisorScope {
            if (!isDiscoverOnly && item.type == "Video" && item.parentGuid.isNotBlank()) {
                launch {
                    val folderVideos = runCatching { mediaRepository.fetchFolderVideos(session, item.parentGuid) }
                        .getOrDefault(emptyList())
                    if (folderVideos.isNotEmpty()) {
                        onFolderEpisodesReady(folderVideos)
                    }
                }
            } else if (!isDiscoverOnly && item.type != "Movie" && !isPersonalOrLive) {
                launch {
                    val seasonList = runCatching { mediaRepository.fetchSeasons(session, item.guid) }
                        .getOrDefault(emptyList())
                    onSeasonsReady(seasonList)
                }
            }

            if (!isPersonalOrLive && tmdbLogoClient.isConfigured) {
                launch {
                    onExtrasLoading(true)
                    val extras = runCatching {
                        tmdbLogoClient.fetchDetailExtras(
                            title = item.title,
                            isMovie = item.type == "Movie",
                            year = item.releaseYear,
                        )
                    }.getOrNull()
                    if (!extras?.logoUrl.isNullOrBlank()) {
                        LogoUrlCache.put(
                            context = appContext,
                            logoUrl = extras?.logoUrl,
                            guid = itemGuid,
                            title = item.title,
                            isMovie = item.type == "Movie",
                            year = item.releaseYear,
                        )
                    }
                    onExtrasReady(extras, extras?.logoUrl)
                    onExtrasLoading(false)
                }
            }

            if (item.type != "Movie" && !isPersonalOrLive) {
                launch {
                    onBgmLoading(true)
                    val bgmHint = itemGuid.removePrefix("discover-bgm-").toIntOrNull() ?: 0
                    val summary = runCatching {
                        bgmDetailClient.fetchWorkSummary(title = item.title, bgmIdHint = bgmHint)
                    }.getOrNull()
                    onBgmReady(summary)
                    onBgmLoading(false)
                }
            }
        }
    }

    /** 并发拉取 MDBList 评分、Trakt 影评与站内社区摘要，一次合并回写。 */
    suspend fun loadSupplemental(
        tmdbId: Int,
        isMovie: Boolean,
    ): DetailSupplementalData = supervisorScope {
        if (tmdbId <= 0) return@supervisorScope DetailSupplementalData()
        val ratingsDef = async {
            if (mdblistClient.isConfigured) {
                runCatching { mdblistClient.fetchRatings(tmdbId = tmdbId, isMovie = isMovie) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
        }
        val commentsDef = async {
            if (traktCommentsClient.isConfigured) {
                runCatching { traktCommentsClient.fetchComments(tmdbId = tmdbId, isMovie = isMovie) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
        }
        val communityDef = async {
            val mt = if (isMovie) "movie" else "tv"
            runCatching { communityClient.fetchWorkSummary(mt, tmdbId) }.getOrDefault(CommunityWorkSummary())
        }
        DetailSupplementalData(
            multiRatings = ratingsDef.await(),
            traktComments = commentsDef.await(),
            communitySummary = communityDef.await(),
        )
    }

    suspend fun loadCommunitySummary(tmdbId: Int, isMovie: Boolean): CommunityWorkSummary {
        if (tmdbId <= 0) return CommunityWorkSummary()
        val mt = if (isMovie) "movie" else "tv"
        return runCatching { communityClient.fetchWorkSummary(mt, tmdbId) }.getOrDefault(CommunityWorkSummary())
    }
}
