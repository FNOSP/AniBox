package com.anibox.mobile.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSeason
import com.anibox.core.model.FnSession
import com.anibox.core.model.FnStreamInfo
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.TmdbCastMember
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
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.LogoUrlCache
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.tvbox.OnlinePlayContext
import com.anibox.mobile.ui.profile.RatingDisplayPrefStore
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 手机端详情页（对齐桌面端 PolarisDetail 信息架构）：
 * 顶部横幅与透明 Logo -> 播放主按钮 + 收藏/评分玻璃图标钮 -> 简介 ->
 * 选季下拉 + 横滑选集（DetailEpisodeRail）-> 下划线二级 Tab（DetailTabsSection）。
 */
@Composable
fun DetailScreen(
    itemGuid: String,
    session: FnSession,
    repository: FnMediaRepository,
    seedItem: FnMediaItem? = null,
    refreshSignal: Int = 0,
    onBack: () -> Unit,
    onPlayGuid: (String, List<FnEpisode>, String?) -> Unit,
    onPlayDirect: (PlaybackRequest, OnlinePlayContext) -> Unit = { _, _ -> },
    onOpenPerson: (TmdbCastMember) -> Unit = {},
) {
    BackHandler(onBack = onBack)

    val palette = AniBoxColors.palette
    val context = LocalContext.current
    val ratingPref by RatingDisplayPrefStore.observe(context).collectAsState()
    val artworkPrefStore = remember(context) { DetailArtworkPrefStore(context) }
    val tmdbLogoClient = remember { TmdbLogoClient(BuildConfig.FNTV_TMDB_SECRET) }
    val bgmClient = remember { BgmDetailClient(BuildConfig.FNTV_BGM_SECRET) }
    val mdblistClient = remember { MdblistRatingsClient(BuildConfig.FNTV_BGM_SECRET) }
    val traktCommentsClient = remember { TraktCommentsClient(BuildConfig.FNTV_BGM_SECRET) }
    val communityClient = remember { CommunityClient() }
    val isDiscoverOnly = seedItem != null || itemGuid.startsWith("discover-")

    var detail by remember(itemGuid) { mutableStateOf<FnMediaItem?>(seedItem) }
    var onlineQuickPlay by remember(itemGuid) { mutableStateOf(OnlineQuickPlayState()) }
    var artworkPicks by remember(itemGuid) { mutableStateOf(artworkPrefStore.load(itemGuid)) }
    var lightboxState by remember(itemGuid) { mutableStateOf<ArtworkLightboxState?>(null) }
    var logoUrl by remember(itemGuid) {
        mutableStateOf(
            seedItem?.logoPath?.takeIf { it.isNotBlank() }
                ?: LogoUrlCache.get(
                    context = context,
                    guid = itemGuid,
                    title = seedItem?.title,
                    isMovie = seedItem?.type == "Movie",
                    year = seedItem?.releaseYear.orEmpty(),
                ),
        )
    }
    var seasons by remember(itemGuid) { mutableStateOf<List<FnSeason>>(emptyList()) }
    var selectedSeason by remember(itemGuid) { mutableStateOf<FnSeason?>(null) }
    var episodes by remember(itemGuid) { mutableStateOf<List<FnEpisode>>(emptyList()) }
    var streamInfo by remember(itemGuid) { mutableStateOf<FnStreamInfo?>(null) }
    var selectedMediaGuid by remember(itemGuid) { mutableStateOf<String?>(null) }
    var tmdbExtras by remember(itemGuid) { mutableStateOf<TmdbDetailExtras?>(null) }
    var bgmSummary by remember(itemGuid) { mutableStateOf<BgmWorkSummary?>(null) }
    var multiRatings by remember(itemGuid) { mutableStateOf<List<MultiRatingItem>>(emptyList()) }
    var traktComments by remember(itemGuid) { mutableStateOf<List<TraktCommentItem>>(emptyList()) }
    var communitySummary by remember(itemGuid) { mutableStateOf(CommunityWorkSummary()) }
    var communityReloadTick by remember(itemGuid) { mutableIntStateOf(0) }
    var episodesReloadTick by remember(itemGuid) { mutableIntStateOf(0) }
    var episodeActionRequest by remember { mutableStateOf<EpisodeActionRequest?>(null) }
    var writeReviewOpen by remember(itemGuid) { mutableStateOf(false) }

    var loadingDetail by remember(itemGuid) { mutableStateOf(true) }
    var loadingEpisodes by remember(itemGuid) { mutableStateOf(false) }
    var loadingStream by remember(itemGuid) { mutableStateOf(false) }
    var loadingExtras by remember(itemGuid) { mutableStateOf(false) }
    var loadingBgm by remember(itemGuid) { mutableStateOf(false) }
    var overviewExpanded by remember(itemGuid) { mutableStateOf(false) }
    var bookmarked by remember(itemGuid) { mutableStateOf(false) }
    var starred by remember(itemGuid) { mutableStateOf(false) }
    var errorMsg by remember(itemGuid) { mutableStateOf<String?>(null) }

    LaunchedEffect(itemGuid) {
        loadingDetail = seedItem == null
        errorMsg = null
        runCatching {
            val item = seedItem ?: repository.fetchItemDetail(session, itemGuid)
            detail = item
            val resolvedLogo = item?.logoPath?.takeIf { it.isNotBlank() }
                ?: LogoUrlCache.get(
                    context = context,
                    guid = itemGuid,
                    title = item?.title,
                    isMovie = item?.type == "Movie",
                    year = item?.releaseYear.orEmpty(),
                )
            if (!resolvedLogo.isNullOrBlank()) {
                logoUrl = resolvedLogo
                LogoUrlCache.put(
                    context = context,
                    logoUrl = resolvedLogo,
                    guid = itemGuid,
                    title = item?.title,
                    isMovie = item?.type == "Movie",
                    year = item?.releaseYear.orEmpty(),
                )
            }
            val isPersonalOrLive = item?.type in setOf("Video", "LiveChannel", "Directory", "Folder")
            if (!isDiscoverOnly && item != null && item.type == "Video" && item.parentGuid.isNotBlank()) {
                // 个人类型视频：提前加载当前整个文件夹内的全部视频，进入播放器即可选集与自动连播
                val folderVideos = runCatching { repository.fetchFolderVideos(session, item.parentGuid) }
                    .getOrDefault(emptyList())
                if (folderVideos.isNotEmpty()) {
                    episodes = folderVideos
                }
            } else if (!isDiscoverOnly && item != null && item.type != "Movie" && !isPersonalOrLive) {
                val seasonList = runCatching { repository.fetchSeasons(session, item.guid) }
                    .getOrDefault(emptyList())
                seasons = seasonList
                selectedSeason = seasonList.firstOrNull()
            }
            if (item != null && !isPersonalOrLive && tmdbLogoClient.isConfigured) {
                loadingExtras = true
                val extras = tmdbLogoClient.fetchDetailExtras(
                    title = item.title,
                    isMovie = item.type == "Movie",
                    year = item.releaseYear,
                )
                tmdbExtras = extras
                if (!extras?.logoUrl.isNullOrBlank()) {
                    if (logoUrl.isNullOrBlank()) {
                        logoUrl = extras?.logoUrl
                    }
                    LogoUrlCache.put(
                        context = context,
                        logoUrl = extras?.logoUrl,
                        guid = itemGuid,
                        title = item.title,
                        isMovie = item.type == "Movie",
                        year = item.releaseYear,
                    )
                }
                loadingExtras = false
            }
            if (item != null && item.type != "Movie" && !isPersonalOrLive) {
                loadingBgm = true
                val bgmHint = itemGuid.removePrefix("discover-bgm-").toIntOrNull() ?: 0
                bgmSummary = bgmClient.fetchWorkSummary(title = item.title, bgmIdHint = bgmHint)
                loadingBgm = false
            }
        }.onFailure { err ->
            errorMsg = err.message ?: "详情加载失败"
        }
        loadingDetail = false
    }

    // 拉取 MDBList 多平台聚合评分（TMDB / IMDb / 烂番茄 / Letterboxd / Trakt）
    LaunchedEffect(itemGuid, tmdbExtras?.tmdbId, detail?.type) {
        val tid = tmdbExtras?.tmdbId
            ?: itemGuid.removePrefix("discover-").toIntOrNull()
            ?: 0
        if (tid > 0 && mdblistClient.isConfigured) {
            val isMovie = detail?.type == "Movie"
            multiRatings = mdblistClient.fetchRatings(tmdbId = tid, isMovie = isMovie)
        } else {
            multiRatings = emptyList()
        }
    }

    // 拉取 Trakt 热门公开影评（免登录，走自建镜像边缘缓存）
    LaunchedEffect(itemGuid, tmdbExtras?.tmdbId, detail?.type) {
        val tid = tmdbExtras?.tmdbId
            ?: itemGuid.removePrefix("discover-").toIntOrNull()
            ?: 0
        if (tid > 0 && traktCommentsClient.isConfigured) {
            val isMovie = detail?.type == "Movie"
            traktComments = traktCommentsClient.fetchComments(tmdbId = tid, isMovie = isMovie)
        } else {
            traktComments = emptyList()
        }
    }

    // 拉取 AniBox 社区站内评分与讨论列表
    LaunchedEffect(itemGuid, tmdbExtras?.tmdbId, detail?.type, communityReloadTick) {
        val tid = tmdbExtras?.tmdbId
            ?: itemGuid.removePrefix("discover-").toIntOrNull()
            ?: 0
        if (tid > 0) {
            val mt = if (detail?.type == "Movie") "movie" else "tv"
            communitySummary = communityClient.fetchWorkSummary(mt, tid)
        }
    }

    LaunchedEffect(selectedSeason?.guid, tmdbExtras?.tmdbId, episodesReloadTick) {
        val season = selectedSeason ?: return@LaunchedEffect
        loadingEpisodes = true
        val rawEps = runCatching { repository.fetchEpisodes(session, season.guid) }
            .getOrDefault(emptyList())
        episodes = rawEps
        loadingEpisodes = false

        // 对齐桌面端 tmdb_season_stills：用 TMDB 补齐缺失的单集中文标题、简介与高清剧照
        val tmdbId = tmdbExtras?.tmdbId ?: 0
        if (tmdbId > 0 && rawEps.isNotEmpty() && tmdbLogoClient.isConfigured) {
            val tmdbEpMap = tmdbLogoClient.fetchSeasonEpisodes(tmdbId, season.seasonNumber)
            if (tmdbEpMap.isNotEmpty()) {
                episodes = rawEps.map { ep ->
                    val meta = tmdbEpMap[ep.episodeNumber] ?: return@map ep
                    val curCompact = ep.title.replace(" ", "")
                    val hasRealTitle = ep.title.isNotBlank() &&
                        curCompact != "第${ep.episodeNumber}集" &&
                        !curCompact.equals("Episode${ep.episodeNumber}", ignoreCase = true)
                    ep.copy(
                        title = if (hasRealTitle) ep.title else meta.name.ifBlank { ep.title },
                        overview = ep.overview.ifBlank { meta.overview },
                        stillPath = ep.stillPath ?: meta.stillUrl,
                    )
                }
            }
        }
    }

    // 播放器退出或进度上报后静默刷新详情与选集进度（不清空列表、不转圈闪烁、保留已补齐的 TMDB 剧照与标题）
    LaunchedEffect(refreshSignal) {
        if (refreshSignal <= 0 || isDiscoverOnly) return@LaunchedEffect
        runCatching {
            val latestItem = repository.fetchItemDetail(session, itemGuid)
            if (latestItem != null) {
                detail = latestItem
            }
            val curType = latestItem?.type ?: detail?.type
            if (curType == "Video" && !latestItem?.parentGuid.isNullOrBlank()) {
                val latestFolder = repository.fetchFolderVideos(session, latestItem!!.parentGuid)
                if (latestFolder.isNotEmpty()) {
                    episodes = latestFolder
                }
            } else {
                val season = selectedSeason
                if (season != null) {
                    val latestEps = repository.fetchEpisodes(session, season.guid)
                    if (latestEps.isNotEmpty()) {
                        val existingByGuid = episodes.associateBy { it.guid }
                        episodes = latestEps.map { fresh ->
                            val prev = existingByGuid[fresh.guid]
                            if (prev != null) {
                                fresh.copy(
                                    title = prev.title.ifBlank { fresh.title },
                                    overview = prev.overview.ifBlank { fresh.overview },
                                    stillPath = prev.stillPath ?: fresh.stillPath,
                                )
                            } else {
                                fresh
                            }
                        }
                    }
                }
            }
        }
    }

    val effectiveEpisodes = episodes.map { ep ->
        val progOv = com.anibox.mobile.ui.components.MediaActionStateBus.progressOverrides[ep.guid]
        val watchedOv = com.anibox.mobile.ui.components.MediaActionStateBus.watchedOverrides[ep.guid]
        if (progOv == null && watchedOv == null) {
            ep
        } else {
            ep.copy(
                watchedSec = progOv?.watchedSec ?: ep.watchedSec,
                durationSec = progOv?.durationSec ?: ep.durationSec,
                watched = watchedOv ?: ep.watched,
            )
        }
    }

    val defaultPlayGuid = remember(detail, effectiveEpisodes) {
        if (detail?.type == "Video") {
            detail?.guid ?: itemGuid
        } else {
            val resumeEp = effectiveEpisodes.lastOrNull { it.watchedSec > 5.0 && !it.watched }
                ?: effectiveEpisodes.firstOrNull { !it.watched }
                ?: effectiveEpisodes.firstOrNull()
            resumeEp?.guid ?: detail?.guid ?: itemGuid
        }
    }

    // 读取当前默认待播条目（单集、电影或个人视频）的真实飞牛媒体轨道规格
    LaunchedEffect(defaultPlayGuid, detail?.type) {
        val currentType = detail?.type ?: return@LaunchedEffect
        if (currentType == "LiveChannel") return@LaunchedEffect
        if (currentType !in setOf("Movie", "Video") && episodes.isEmpty()) return@LaunchedEffect
        loadingStream = true
        val fetchedStream = runCatching { repository.fetchStreamInfo(session, defaultPlayGuid) }.getOrNull()
        streamInfo = fetchedStream
        selectedMediaGuid = fetchedStream?.mediaVersions?.firstOrNull()?.mediaGuid
        loadingStream = false
    }

    val detailProgressOv = com.anibox.mobile.ui.components.MediaActionStateBus.progressOverrides[detail?.guid ?: itemGuid]
    val detailWatchedOv = com.anibox.mobile.ui.components.MediaActionStateBus.watchedOverrides[detail?.guid ?: itemGuid]
    val playBtnLabel = remember(detail, effectiveEpisodes, detailProgressOv, detailWatchedOv) {
        val effectiveDetailSec = detailProgressOv?.watchedSec ?: (detail?.watchedSec ?: 0.0)
        val effectiveDetailWatched = detailWatchedOv ?: (detail?.watched == true)
        if (detail?.type == "Video" || (detail?.type == "Movie" && effectiveEpisodes.isEmpty())) {
            if (effectiveDetailSec > 5.0 && !effectiveDetailWatched) {
                val totalSec = effectiveDetailSec.toInt()
                val h = totalSec / 3600
                val m = (totalSec % 3600) / 60
                val s = totalSec % 60
                val timeStr = if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
                "继续播放 $timeStr"
            } else {
                "立即播放"
            }
        } else {
            val resumeEp = effectiveEpisodes.lastOrNull { it.watchedSec > 5.0 && !it.watched }
            when {
                resumeEp != null -> "继续播放 第 ${resumeEp.episodeNumber} 集"
                effectiveEpisodes.isNotEmpty() -> "播放 第 ${effectiveEpisodes.first().episodeNumber} 集"
                else -> "立即播放"
            }
        }
    }

    val effectiveBackdrop = artworkPicks.backdrop ?: detail?.backdropPath ?: detail?.posterPath
    val effectivePoster = artworkPicks.poster ?: detail?.posterPath ?: detail?.backdropPath
    val effectiveLogo = artworkPicks.logo ?: logoUrl

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (palette.isDark) Color(0xFF141C2B) else Color(0xFFE7EFFC)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (lightboxState != null) Modifier.blur(18.dp) else Modifier),
        ) {
            FnPosterImage(
            repository = repository,
            session = session,
            path = effectivePoster,
            width = 96,
            blurRadiusPx = 10,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .alpha(if (palette.isDark) 0.64f else 0.52f),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (palette.isDark) {
                        Brush.verticalGradient(
                            0f to Color(0x66162033),
                            0.5f to Color(0x9A131B2B),
                            1f to Color(0xC40F1624),
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color(0x6AEBF2FC),
                            0.5f to Color(0x9EEEF3FA),
                            1f to Color(0xC2E8EEF9),
                        )
                    }
                ),
        )

        if (loadingDetail && detail == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = palette.primary, strokeWidth = 2.5.dp)
            }
        } else if (errorMsg != null && detail == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = errorMsg.orEmpty(), fontSize = 14.sp, color = palette.text1)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                // 1. 顶部横幅剧照 + 左下透明 Logo + 核心元数据（平板下将播放/收藏/评分操作栏直接融入 Hero 右下角）
                item {
                    val layout = LocalAniBoxLayout.current
                    val tabletHeroHeight = (layout.heightDp * 0.68f).coerceIn(300f, 420f).dp
                    val hasLocalPlayableHero = !isDiscoverOnly &&
                        (detail?.type != "TV" || episodes.isNotEmpty() || loadingEpisodes)
                    val useOnlinePrimaryHero = !hasLocalPlayableHero && onlineQuickPlay.label.isNotBlank()
                    val primaryEnabledHero = hasLocalPlayableHero || (!onlineQuickPlay.searching && onlineQuickPlay.playAction != null)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (layout.isTablet) Modifier.height(tabletHeroHeight) else Modifier.aspectRatio(16f / 10f),
                            ),
                    ) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = effectiveBackdrop,
                            width = 1280,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.Black.copy(alpha = 0.25f),
                                        0.45f to Color.Transparent,
                                        0.74f to Color.Black.copy(alpha = 0.52f),
                                        1f to Color.Black.copy(alpha = 0.84f),
                                    )
                                ),
                        )
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .padding(
                                    horizontal = if (layout.isTablet) 28.dp else AniBoxSpace.lg,
                                    vertical = if (layout.isTablet) 18.dp else 14.dp,
                                ),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (!effectiveLogo.isNullOrBlank()) {
                                    FnPosterImage(
                                        repository = repository,
                                        session = session,
                                        path = effectiveLogo,
                                        width = 800,
                                        contentScale = ContentScale.Fit,
                                        alignment = Alignment.CenterStart,
                                        fallbackColorA = Color.Transparent,
                                        fallbackColorB = Color.Transparent,
                                        modifier = Modifier
                                            .fillMaxWidth(if (layout.isTablet) 0.76f else 0.78f)
                                            .height(if (layout.isTablet) 92.dp else 76.dp),
                                    )
                                } else {
                                    Text(
                                        text = detail?.title.orEmpty(),
                                        fontSize = if (layout.isTablet) 26.sp else 22.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                val hasVisibleMultiRatings = ratingPref.enabledSources.isNotEmpty() &&
                                    multiRatings.any { it.source in ratingPref.enabledSources }
                                val metaLine = remember(detail, streamInfo, hasVisibleMultiRatings) {
                                    buildList {
                                        detail?.releaseYear?.takeIf { it.isNotBlank() }?.let { add(it) }
                                        if (!hasVisibleMultiRatings) {
                                            detail?.voteAverage?.takeIf { it > 0.0 }?.let { add(String.format("%.1f 分", it)) }
                                        }
                                        when (detail?.type) {
                                            "TV" -> add("剧集")
                                            "Movie" -> add("电影")
                                        }
                                        val specTag = streamInfo?.videoTracks?.firstOrNull()?.title?.split("  ")?.firstOrNull()
                                            ?: detail?.resolution
                                        specTag?.takeIf { it.isNotBlank() }?.let { add(it) }
                                    }.joinToString(" / ")
                                }
                                if (metaLine.isNotBlank()) {
                                    Text(
                                        text = metaLine,
                                        fontSize = 12.5.sp,
                                        color = Color.White.copy(alpha = 0.88f),
                                    )
                                }
                                if (hasVisibleMultiRatings) {
                                    MultiRatingsRow(
                                        ratings = multiRatings,
                                        fallbackTmdb = tmdbExtras?.voteAverage?.takeIf { it > 0.0 }
                                            ?: detail?.voteAverage?.takeIf { it > 0.0 },
                                        enabledSources = ratingPref.enabledSources,
                                    )
                                }
                            }

                            // 平板端：播放 / 收藏 / 评分操作栏直接悬浮在 Hero 右下角，替代下方整行长黑条
                            if (layout.isTablet) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .height(44.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(if (primaryEnabledHero) Color.White else Color.White.copy(alpha = 0.24f))
                                            .clickable(enabled = primaryEnabledHero) {
                                                if (hasLocalPlayableHero) {
                                                    onPlayGuid(defaultPlayGuid, episodes, selectedMediaGuid)
                                                } else {
                                                    onlineQuickPlay.playAction?.invoke()
                                                }
                                            }
                                            .padding(horizontal = 22.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (hasLocalPlayableHero || (useOnlinePrimaryHero && !onlineQuickPlay.searching)) {
                                            Icon(
                                                Icons.Rounded.PlayArrow,
                                                null,
                                                tint = if (primaryEnabledHero) Color(0xFF141821) else Color.White.copy(alpha = 0.72f),
                                                modifier = Modifier.size(21.dp),
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        }
                                        Text(
                                            text = when {
                                                hasLocalPlayableHero -> playBtnLabel
                                                useOnlinePrimaryHero -> onlineQuickPlay.label
                                                else -> "暂未入库"
                                            },
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (primaryEnabledHero) Color(0xFF141821) else Color.White.copy(alpha = 0.72f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.18f))
                                            .clickable { bookmarked = !bookmarked },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = if (bookmarked) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                                            contentDescription = "收藏",
                                            tint = if (bookmarked) Color(0xFFF5C518) else Color.White,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.18f))
                                            .clickable { starred = !starred },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = if (starred) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                                            contentDescription = "评分",
                                            tint = if (starred) Color(0xFFF5C518) else Color.White,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 2. 手机端播放主按钮 + 收藏 / 评分；平板端已移至上方 Hero，此处直接展示版本选择与简介
                item {
                    val layout = LocalAniBoxLayout.current
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (layout.isTablet) 28.dp else AniBoxSpace.lg),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (!layout.isTablet) {
                        val playBg = if (palette.isDark) Color.White else Color(0xFF161A23)
                        val playFg = if (palette.isDark) Color(0xFF141821) else Color.White
                        val actionBtnBg = if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.06f)
                        val hasLocalPlayable = !isDiscoverOnly &&
                            (detail?.type != "TV" || episodes.isNotEmpty() || loadingEpisodes)
                        val useOnlinePrimary = !hasLocalPlayable && onlineQuickPlay.label.isNotBlank()
                        val primaryEnabled = hasLocalPlayable || (!onlineQuickPlay.searching && onlineQuickPlay.playAction != null)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(AniBoxRadius.md))
                                    .background(if (primaryEnabled) playBg else actionBtnBg)
                                    .clickable(enabled = primaryEnabled) {
                                        if (hasLocalPlayable) {
                                            onPlayGuid(defaultPlayGuid, episodes, selectedMediaGuid)
                                        } else {
                                            onlineQuickPlay.playAction?.invoke()
                                        }
                                    },
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (hasLocalPlayable || (useOnlinePrimary && !onlineQuickPlay.searching)) {
                                    Icon(
                                        Icons.Rounded.PlayArrow,
                                        null,
                                        tint = if (primaryEnabled) playFg else palette.text2,
                                        modifier = Modifier.size(21.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Text(
                                    text = when {
                                        hasLocalPlayable -> playBtnLabel
                                        useOnlinePrimary -> onlineQuickPlay.label
                                        else -> "暂未入库"
                                    },
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (primaryEnabled) playFg else palette.text2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(AniBoxRadius.md))
                                    .background(actionBtnBg)
                                    .clickable { bookmarked = !bookmarked },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (bookmarked) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                                    contentDescription = "收藏",
                                    tint = if (bookmarked) palette.primary else palette.text0,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(AniBoxRadius.md))
                                    .background(actionBtnBg)
                                    .clickable { starred = !starred },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (starred) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                                    contentDescription = "评分",
                                    tint = if (starred) Color(0xFFE5A033) else palette.text0,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        }

                        // 多版本切换（4K DV / 1080P / STRM 等存在 2 个及以上版本时展示）
                        DetailVersionPicker(
                            versions = streamInfo?.mediaVersions.orEmpty(),
                            selectedMediaGuid = selectedMediaGuid,
                            onSelectVersion = { ver -> selectedMediaGuid = ver.mediaGuid },
                        )

                        val overview = detail?.overview?.trim().orEmpty()
                        if (overview.isNotBlank()) {
                            Text(
                                text = overview,
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                color = palette.text1,
                                maxLines = if (overviewExpanded) Int.MAX_VALUE else 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { overviewExpanded = !overviewExpanded },
                            )
                        }
                    }
                }

                // 3. 选季下拉触发器 + 横滑选集卡片流（占高克制，不霸屏）
                if (seasons.isNotEmpty() || episodes.isNotEmpty()) {
                    item {
                        var showBatchCacheSheet by remember { mutableStateOf(false) }
                        DetailEpisodeRail(
                            seasons = seasons,
                            selectedSeason = selectedSeason,
                            episodes = episodes,
                            loadingEpisodes = loadingEpisodes,
                            repository = repository,
                            session = session,
                            onSelectSeason = { selectedSeason = it },
                            onPlayEpisode = { ep ->
                                val verGuid = if (ep.guid == defaultPlayGuid) selectedMediaGuid else null
                                onPlayGuid(ep.guid, episodes, verGuid)
                            },
                            onEpisodeMoreClick = if (!isDiscoverOnly) { ep ->
                                episodeActionRequest = EpisodeActionRequest(
                                    episode = ep,
                                    seriesTitle = detail?.title.orEmpty(),
                                    seriesTrimId = if (ep.trimId.isNotBlank() || detail?.type == "TV") "1" else "",
                                )
                            } else null,
                            onBatchCacheClick = if (!isDiscoverOnly && episodes.isNotEmpty()) {
                                { showBatchCacheSheet = true }
                            } else null,
                        )
                        if (showBatchCacheSheet) {
                            com.anibox.mobile.ui.offline.OfflineBatchCacheSheet(
                                seriesTitle = detail?.title.orEmpty(),
                                posterPath = detail?.posterPath ?: detail?.backdropPath,
                                episodes = episodes,
                                session = session,
                                repository = repository,
                                onDismiss = { showBatchCacheSheet = false },
                            )
                        }
                    }
                }

                // 3.5 TVBox 在线源搜源与选集播放面板（仅对库内无资源的条目展示；库内已有影片完全不展示也不搜源）
                val hasLocalMedia = !isDiscoverOnly && (
                    detail?.type != "TV" || loadingDetail || loadingEpisodes || seasons.isNotEmpty() || episodes.isNotEmpty()
                )
                if (!loadingDetail && !hasLocalMedia) {
                    item(key = "online_sources") {
                        DetailOnlineSourcesSection(
                            workTitle = detail?.title.orEmpty(),
                            autoSearch = true,
                            onPlayDirect = onPlayDirect,
                            onQuickPlayStateChange = { onlineQuickPlay = it },
                        )
                    }
                }

                // 4. 下方极简下划线二级 Tab（媒体规格 / 剧照 / 演职员 / 评价讨论 / 推荐）
                item {
                    DetailTabsSection(
                        streamInfo = streamInfo,
                        selectedMediaGuid = selectedMediaGuid,
                        loadingStream = loadingStream,
                        tmdbExtras = tmdbExtras,
                        artworkPicks = artworkPicks,
                        bgmSummary = bgmSummary,
                        traktComments = traktComments,
                        communitySummary = communitySummary,
                        loadingExtras = loadingExtras,
                        loadingBgm = loadingBgm,
                        repository = repository,
                        session = session,
                        onOpenLightbox = { lightboxState = it },
                        onOpenWriteReview = { writeReviewOpen = true },
                        onOpenPerson = onOpenPerson,
                    )
                }
            }
        }

        // 左上角无背景极简返回箭头（保留 40dp 舒适触控热区，无圆圈无底色）
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(start = 8.dp, top = 4.dp)
                .size(40.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onBack,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
        }

        // 微磨砂全屏艺术图居中查看器（盖住底部详情与返回按钮）
        lightboxState?.let { lb ->
            val currentPicked = when (lb.roleKey) {
                "backdrop" -> artworkPicks.backdrop
                "poster" -> artworkPicks.poster
                "logo" -> artworkPicks.logo
                else -> null
            }
            val orderedUrls = if (!currentPicked.isNullOrBlank()) {
                listOf(currentPicked) + lb.urls.filter { it != currentPicked }
            } else {
                lb.urls
            }
            ArtworkLightboxOverlay(
                urls = orderedUrls,
                initialIndex = lb.initialIndex,
                roleLabel = lb.roleLabel,
                pickedUrl = currentPicked,
                session = session,
                repository = repository,
                onSelectAsDefault = { selectedUrl ->
                    artworkPicks = artworkPrefStore.saveRole(itemGuid, lb.roleKey, selectedUrl)
                },
                onResetDefault = {
                    artworkPicks = artworkPrefStore.saveRole(itemGuid, lb.roleKey, null)
                },
                onDismiss = { lightboxState = null },
            )
        }
    }

    if (writeReviewOpen) {
        val tid = tmdbExtras?.tmdbId
            ?: itemGuid.removePrefix("discover-").toIntOrNull()
            ?: 0
        DetailReviewModal(
            communityClient = communityClient,
            tmdbId = tid,
            mediaType = if (detail?.type == "Movie") "movie" else "tv",
            workTitle = detail?.title.orEmpty(),
            onPublished = { communityReloadTick++ },
            onDismiss = { writeReviewOpen = false },
        )
    }

    EpisodeActionHost(
        request = episodeActionRequest,
        repository = repository,
        session = session,
        onDismiss = { episodeActionRequest = null },
        onMutated = { episodesReloadTick++ },
    )
}
