package com.anibox.tv.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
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
import com.anibox.core.network.BgmWorkSummary
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.tvbox.OnlinePlayContext
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.applyOverridesToEpisodes
import com.anibox.tv.data.resolveDetailResumeEpisode
import com.anibox.tv.data.resolvePreferredMediaGuidForTarget
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Apple TV 电影级详情页（0ms 种子秒开 + 飞牛局域网/外网元数据渐进流式富化）：
 * - 全屏沉浸横幅背景 + 透明片名 Logo + 多源评分 + 规格徽章 + 剧情简介；
 * - 立即播放 / 从头播放 / 收藏 / 已看胶囊操作；
 * - 下方无缝衔接选季与 16:9 分集横排、多版本规格卡、演职员横排。
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun TvDetailScreen(
    itemGuid: String,
    seedItem: FnMediaItem?,
    discoverOnly: Boolean,
    session: FnSession?,
    onBack: () -> Unit,
    onPlay: (
        targetGuid: String,
        displayTitle: String,
        seriesTitle: String,
        episodes: List<FnEpisode>,
        preferredMediaGuid: String?,
        fromStart: Boolean,
        logoUrl: String?,
        fallbackBackdrop: String?,
    ) -> Unit,
    onPlayOnline: (
        request: PlaybackRequest,
        context: OnlinePlayContext,
        logoUrl: String?,
        fallbackBackdrop: String?,
    ) -> Unit = { _, _, _, _ -> },
    onOpenPerson: (TmdbCastMember) -> Unit = {},
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val playFocus = remember { FocusRequester() }

    val cachedBundle = remember(itemGuid, session?.accountCacheKey) {
        container.detailRepository.peek(session, itemGuid)
    }

    var currentItem by remember(itemGuid) { mutableStateOf(cachedBundle?.item ?: seedItem) }
    var logoUrl by remember(itemGuid) {
        mutableStateOf(
            cachedBundle?.logoUrl
                ?: seedItem?.let { container.detailRepository.resolveCachedLogo(it) },
        )
    }
    var seasons by remember(itemGuid) { mutableStateOf(cachedBundle?.seasons.orEmpty()) }
    var selectedSeasonGuid by remember(itemGuid) {
        mutableStateOf(cachedBundle?.seasons?.firstOrNull()?.guid.orEmpty())
    }
    var episodes by remember(itemGuid) { mutableStateOf(cachedBundle?.initialEpisodes.orEmpty()) }
    var episodesLoading by remember(itemGuid) { mutableStateOf(false) }
    var streamInfo by remember(itemGuid) { mutableStateOf<FnStreamInfo?>(cachedBundle?.streamInfo) }
    var streamOwnerGuid by remember(itemGuid) { mutableStateOf(cachedBundle?.streamOwnerGuid.orEmpty()) }
    var selectedMediaGuid by remember(itemGuid) {
        mutableStateOf(cachedBundle?.streamInfo?.mediaVersions?.firstOrNull()?.mediaGuid)
    }
    var tmdbExtras by remember(itemGuid) { mutableStateOf<TmdbDetailExtras?>(cachedBundle?.tmdbExtras) }
    var bgmSummary by remember(itemGuid) { mutableStateOf<BgmWorkSummary?>(cachedBundle?.bgmSummary) }
    var multiRatings by remember(itemGuid) { mutableStateOf(cachedBundle?.multiRatings.orEmpty()) }

    var loadingBase by remember(itemGuid) { mutableStateOf(currentItem == null) }
    var isFavorite by remember(itemGuid) { mutableStateOf((cachedBundle?.item ?: seedItem)?.isFavorite == true) }
    var isWatched by remember(itemGuid) { mutableStateOf((cachedBundle?.item ?: seedItem)?.watched == true) }
    val onlineState by container.onlineSourceStore.state.collectAsState()
    val progressOverrides by container.playbackSyncBus.progressOverrides.collectAsState()
    val playbackSyncTick by container.playbackSyncBus.syncTick.collectAsState()
    var onlineQuickPlay by remember(itemGuid) { mutableStateOf(TvOnlineQuickPlayState()) }

    BackHandler(onBack = onBack)

    LaunchedEffect(itemGuid, session?.accountCacheKey, playbackSyncTick) {
        if (currentItem == null) loadingBase = true
        container.detailRepository.loadProgressive(
            session = session,
            itemGuid = itemGuid,
            seedItem = seedItem,
            discoverOnly = discoverOnly,
            onBaseReady = { base, cachedLogo ->
                currentItem = base
                if (!cachedLogo.isNullOrBlank()) logoUrl = cachedLogo
                isFavorite = base.isFavorite
                isWatched = base.watched
                loadingBase = false
            },
            onItemUpdated = { updated ->
                currentItem = updated
                isFavorite = updated.isFavorite
                isWatched = updated.watched
                if (!updated.logoPath.isNullOrBlank() && logoUrl.isNullOrBlank()) {
                    logoUrl = updated.logoPath
                }
            },
            onEpisodesLoading = { loading ->
                episodesLoading = loading
            },
            onSeasonsAndEpisodesReady = { loadedSeasons, loadedEpisodes ->
                seasons = loadedSeasons
                val keepSeason = selectedSeasonGuid.takeIf { sel ->
                    sel.isNotBlank() && loadedSeasons.any { it.guid == sel }
                }
                if (keepSeason == null) {
                    selectedSeasonGuid = loadedSeasons.firstOrNull()?.guid.orEmpty()
                    episodes = loadedEpisodes
                } else if (keepSeason == loadedSeasons.firstOrNull()?.guid) {
                    episodes = loadedEpisodes
                } else if (session != null) {
                    // 用户此前切到了非首季（如第 2 季），同步刷新时继续拉当前所选季的分集，避免跳回第 1 季
                    scope.launch {
                        episodes = container.detailRepository.loadEpisodes(session, keepSeason)
                    }
                }
            },
            onStreamInfoReady = { info, ownerGuid ->
                streamInfo = info
                if (ownerGuid.isNotBlank()) streamOwnerGuid = ownerGuid
                if (selectedMediaGuid == null) {
                    selectedMediaGuid = info?.mediaVersions?.firstOrNull()?.mediaGuid
                }
            },
            onTmdbExtrasReady = { extras, extraLogo ->
                tmdbExtras = extras
                if (!extraLogo.isNullOrBlank()) {
                    logoUrl = extraLogo
                }
            },
            onBgmSummaryReady = { summary ->
                bgmSummary = summary
            },
            onMultiRatingsReady = { ratings ->
                multiRatings = ratings
            },
        )
        loadingBase = false
    }

    LaunchedEffect(currentItem != null) {
        if (currentItem != null) {
            runCatching { playFocus.requestFocus() }
        }
    }

    if (loadingBase && currentItem == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.canvas)
                .onPreviewKeyEvent { ev ->
                    if (ev.key == Key.Back || ev.key == Key.Escape) {
                        if (ev.type == KeyEventType.KeyUp) onBack()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
        }
        return
    }

    val item = currentItem ?: run {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.canvas),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Text("无法加载作品详情", color = palette.textSecondary, fontSize = 19.sp)
                TvActionPill(onClick = onBack, primary = true) { _, fg ->
                    Text("返回", color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        return
    }

    val isMovie = item.type.equals("Movie", ignoreCase = true)
    val effectiveEpisodes = remember(episodes, progressOverrides) {
        applyOverridesToEpisodes(episodes, progressOverrides)
    }
    val resumeEpisode = remember(effectiveEpisodes, progressOverrides) {
        resolveDetailResumeEpisode(effectiveEpisodes, progressOverrides)
    }
    val effectiveItemWatchedSec = remember(item.guid, item.watchedSec, progressOverrides) {
        progressOverrides[item.guid]?.positionSec ?: item.watchedSec
    }
    val effectiveVersionCount = streamInfo?.mediaVersions?.size ?: 0
    // 优先使用 TMDB 中文题材名，并过滤飞牛原始数字题材 ID（避免出现“3 / 30 / 4”等无意义数字标签）
    val displayGenres = remember(tmdbExtras?.genres, item.genres) {
        val fromTmdb = tmdbExtras?.genres.orEmpty().filter { it.isNotBlank() }
        if (fromTmdb.isNotEmpty()) {
            fromTmdb.take(3)
        } else {
            item.genres.filter { g -> g.isNotBlank() && !g.all(Char::isDigit) }.take(3)
        }
    }

    fun triggerPlay(fromStart: Boolean) {
        if (discoverOnly || session == null) {
            val action = onlineQuickPlay.playAction
            if (action != null) {
                action()
            } else if (onlineQuickPlay.searching) {
                TvToastBus.show("正在搜索在线源，请稍候")
            } else if (onlineState.panelEnabled && onlineState.enabledCount > 0) {
                TvToastBus.show("暂未搜索到可用在线源，可在下方点击重新搜索")
            } else {
                TvToastBus.show("该作品暂未入库，可在「我的 → 在线源」开启在线播放")
            }
            return
        }
        val target = resumeEpisode?.guid ?: item.guid
        val epLabel = resumeEpisode?.let {
            if (it.episodeNumber > 0) "${item.title} 第 ${it.episodeNumber} 集" else "${item.title} ${it.title}"
        } ?: item.title
        val resolvedPreferredMediaGuid = resolvePreferredMediaGuidForTarget(
            targetGuid = target,
            streamOwnerGuid = streamOwnerGuid,
            selectedMediaGuid = selectedMediaGuid,
            availableVersionCount = effectiveVersionCount,
        )
        onPlay(
            target,
            epLabel,
            item.title,
            effectiveEpisodes,
            resolvedPreferredMediaGuid,
            fromStart,
            logoUrl,
            item.backdropPath ?: item.posterPath,
        )
    }

    val listState = rememberLazyListState()
    val detailBringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 96.dp, bottomMargin = 124.dp)

    fun scrollHeroToTopIfNeeded() {
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            scope.launch { listState.animateScrollToItem(0, 0) }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .onPreviewKeyEvent { ev ->
                if (ev.key == Key.Back || ev.key == Key.Escape) {
                    if (ev.type == KeyEventType.KeyUp) onBack()
                    true
                } else {
                    false
                }
            },
    ) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides detailBringSpec) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .tvDpadEdgeScroll(listState),
            contentPadding = PaddingValues(bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // 顶部电影级沉浸 Hero（430dp 在 540dp 客厅屏一进页即能预览下方剧集抬头，按上键回顶全显无遮挡）
            item(key = "detail_hero") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(430.dp),
                ) {
                    TvPosterImage(
                        repository = container.mediaRepository,
                        session = session,
                        path = item.backdropPath ?: item.posterPath,
                        width = 1600,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    // 左侧电影暗角
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.horizontalGradient(
                                    0.00f to palette.canvas.copy(alpha = 0.92f),
                                    0.42f to palette.canvas.copy(alpha = 0.62f),
                                    0.72f to palette.canvas.copy(alpha = 0.16f),
                                    1.00f to Color.Transparent,
                                ),
                            ),
                    )
                    // 底部十段羽化
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(220.dp)
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.45f to palette.canvas.copy(alpha = 0.48f),
                                    0.85f to palette.canvas.copy(alpha = 0.92f),
                                    1f to palette.canvas,
                                ),
                            ),
                    )

                    // 左上角返回钮（获焦自动平滑回顶）
                    TvActionPill(
                        onClick = onBack,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                        onFocusChange = { if (it) scrollHeroToTopIfNeeded() },
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = TvMetrics.OverscanHorizontal, top = 26.dp),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = fg, modifier = Modifier.size(22.dp))
                        Text("返回", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    }

                    // 左下详情主体
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth(0.68f)
                            .padding(start = TvMetrics.OverscanHorizontal, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (!logoUrl.isNullOrBlank()) {
                            TvPosterImage(
                                repository = container.mediaRepository,
                                session = session,
                                path = logoUrl,
                                width = 960,
                                contentScale = ContentScale.Fit,
                                alignment = Alignment.CenterStart,
                                transparentFallback = true,
                                modifier = Modifier
                                    .fillMaxWidth(0.76f)
                                    .height(94.dp),
                            )
                        } else {
                            Text(
                                text = item.title,
                                color = palette.textPrimary,
                                fontSize = 40.sp,
                                lineHeight = 46.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        // 元数据与规格徽章行（无中点）
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (item.voteAverage > 0.0) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    TvAnimatedIcon(Icons.Rounded.Star, null, tint = palette.gold, modifier = Modifier.size(20.dp))
                                    Text(
                                        text = String.format(Locale.US, "%.1f", item.voteAverage),
                                        color = palette.gold,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            bgmSummary?.takeIf { it.score > 0.0 }?.let { bgm ->
                                DetailBadge("Bangumi ${String.format(Locale.US, "%.1f", bgm.score)}")
                            }
                            multiRatings.take(2).forEach { r ->
                                val scoreText = if (r.score != null && r.source.lowercase() in setOf("tomatoes", "rotten_tomatoes", "metacritic", "popcorn")) {
                                    "${r.score}%"
                                } else {
                                    String.format(Locale.US, "%.1f", r.value)
                                }
                                DetailBadge("${r.source.uppercase()} $scoreText")
                            }
                            if (item.releaseYear.isNotBlank()) DetailBadge(item.releaseYear)
                            val specRes = streamInfo?.resolutionPx?.takeIf { it.isNotBlank() } ?: item.resolution
                            if (specRes.isNotBlank()) DetailBadge(specRes)
                            displayGenres.forEach { g -> DetailBadge(g) }
                        }

                        val synopsis = item.overview.ifBlank { tmdbExtras?.status.orEmpty() }
                        if (synopsis.isNotBlank()) {
                            Text(
                                text = synopsis,
                                color = palette.textSecondary.copy(alpha = 0.94f),
                                fontSize = 17.sp,
                                lineHeight = 25.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        FlowRow(
                            modifier = Modifier
                                .onFocusChanged { if (it.hasFocus) scrollHeroToTopIfNeeded() }
                                .focusRestorer()
                                .focusGroup(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            val playText = when {
                                (discoverOnly || session == null) && onlineQuickPlay.available && onlineQuickPlay.label.isNotBlank() ->
                                    onlineQuickPlay.label
                                discoverOnly || session == null -> "暂未入库"
                                resumeEpisode != null && resumeEpisode.watchedSec > 1.0 && !resumeEpisode.watched ->
                                    "继续播放 第 ${resumeEpisode.episodeNumber} 集"
                                resumeEpisode != null && resumeEpisode.episodeNumber > 0 ->
                                    "播放 第 ${resumeEpisode.episodeNumber} 集"
                                effectiveItemWatchedSec > 1.0 -> "继续播放"
                                else -> "立即播放"
                            }
                            TvActionPill(
                                onClick = { triggerPlay(fromStart = false) },
                                primary = true,
                                horizontalPadding = 30.dp,
                                verticalPadding = 14.dp,
                                modifier = Modifier.focusRequester(playFocus),
                            ) { _, fg ->
                                if ((discoverOnly || session == null) && onlineQuickPlay.searching) {
                                    CircularProgressIndicator(color = fg, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                                } else {
                                    TvAnimatedIcon(Icons.Rounded.PlayArrow, null, tint = fg, modifier = Modifier.size(24.dp))
                                }
                                Text(playText, color = fg, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            }

                            if (!discoverOnly && session != null) {
                                TvActionPill(
                                    onClick = { triggerPlay(fromStart = true) },
                                    horizontalPadding = 22.dp,
                                    verticalPadding = 14.dp,
                                ) { _, fg ->
                                    TvAnimatedIcon(Icons.Rounded.Replay, null, tint = fg, modifier = Modifier.size(21.dp))
                                    Text("从头播放", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                                }

                                TvActionPill(
                                    onClick = {
                                        val next = !isFavorite
                                        isFavorite = next
                                        scope.launch {
                                            container.mediaRepository.setItemFavorite(session, item.guid, next)
                                            TvToastBus.show(if (next) "已加入收藏" else "已取消收藏")
                                        }
                                    },
                                    selected = isFavorite,
                                    horizontalPadding = 20.dp,
                                    verticalPadding = 14.dp,
                                ) { _, fg ->
                                    TvAnimatedIcon(
                                        if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                        null,
                                        tint = if (isFavorite) palette.danger else fg,
                                        triggerKey = isFavorite,
                                        modifier = Modifier.size(21.dp),
                                    )
                                    Text(if (isFavorite) "已收藏" else "收藏", color = fg, fontSize = 17.sp)
                                }

                                TvActionPill(
                                    onClick = {
                                        val next = !isWatched
                                        isWatched = next
                                        scope.launch {
                                            container.mediaRepository.setItemWatched(session, item.guid, next)
                                            TvToastBus.show(if (next) "已标记看过" else "已标记未看")
                                        }
                                    },
                                    selected = isWatched,
                                    horizontalPadding = 20.dp,
                                    verticalPadding = 14.dp,
                                ) { _, fg ->
                                    TvAnimatedIcon(
                                        Icons.Rounded.CheckCircle,
                                        null,
                                        tint = if (isWatched) palette.success else fg,
                                        modifier = Modifier.size(21.dp),
                                    )
                                    Text(if (isWatched) "已看过" else "标记已看", color = fg, fontSize = 17.sp)
                                }
                            }
                        }
                    }
                }
            }

            // 未入库 / 发现页影片自动展示 TV 端在线源搜源与选集直链播放面板
            if (discoverOnly || session == null) {
                item(key = "detail_online_sources") {
                    TvDetailOnlineSourcesSection(
                        workTitle = item.title,
                        autoSearch = true,
                        onPlayDirect = { req, ctx ->
                            onPlayOnline(
                                req,
                                ctx,
                                logoUrl,
                                item.backdropPath ?: item.posterPath,
                            )
                        },
                        onQuickPlayStateChange = { onlineQuickPlay = it },
                    )
                }
            }

            // 选季与分集横排（加载中仅局部提示，绝不阻塞整页显示）
            if (seasons.isNotEmpty() || effectiveEpisodes.isNotEmpty()) {
                item(key = "detail_episodes") {
                    TvDetailEpisodeRail(
                        seasons = seasons,
                        selectedSeasonGuid = selectedSeasonGuid,
                        episodes = effectiveEpisodes,
                        fallbackBackdrop = item.backdropPath ?: item.posterPath,
                        repository = container.mediaRepository,
                        session = session,
                        onSelectSeason = { season ->
                            selectedSeasonGuid = season.guid
                            if (session != null) {
                                scope.launch {
                                    episodesLoading = true
                                    episodes = container.detailRepository.loadEpisodes(session, season.guid)
                                    episodesLoading = false
                                }
                            }
                        },
                        onPlayEpisode = { ep ->
                            if (session == null) return@TvDetailEpisodeRail
                            val label = if (ep.episodeNumber > 0) {
                                "${item.title} 第 ${ep.episodeNumber} 集"
                            } else {
                                "${item.title} ${ep.title}"
                            }
                            val resolvedPreferredMediaGuid = resolvePreferredMediaGuidForTarget(
                                targetGuid = ep.guid,
                                streamOwnerGuid = streamOwnerGuid,
                                selectedMediaGuid = selectedMediaGuid,
                                availableVersionCount = effectiveVersionCount,
                            )
                            onPlay(
                                ep.guid,
                                label,
                                item.title,
                                effectiveEpisodes,
                                resolvedPreferredMediaGuid,
                                false,
                                logoUrl,
                                item.backdropPath ?: item.posterPath,
                            )
                        },
                    )
                }
            } else if (!discoverOnly && session != null && !isMovie && episodesLoading) {
                item(key = "detail_episodes_loading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            color = palette.textSecondary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "正在加载剧集列表",
                            color = palette.textSecondary,
                            fontSize = 17.sp,
                        )
                    }
                }
            }

            // 多版本选择
            val versions = streamInfo?.mediaVersions.orEmpty()
            if (versions.size > 1) {
                item(key = "detail_versions") {
                    TvDetailVersionsRail(
                        versions = versions,
                        selectedMediaGuid = selectedMediaGuid,
                        onSelectVersion = { ver ->
                            selectedMediaGuid = ver.mediaGuid
                            TvToastBus.show("已选择版本：${ver.label}")
                        },
                    )
                }
            }

            // 演职员横排（点击直达演职人员详情页查看已入库与未入库作品）
            val cast = tmdbExtras?.cast.orEmpty()
            if (cast.isNotEmpty()) {
                item(key = "detail_cast") {
                    TvDetailCastRail(
                        cast = cast,
                        repository = container.mediaRepository,
                        session = session,
                        onOpenPerson = onOpenPerson,
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun DetailBadge(text: String) {
    val palette = TvThemeTokens.palette
    val shape = RoundedCornerShape(8.dp)
    Text(
        text = text,
        color = palette.textPrimary.copy(alpha = 0.90f),
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(shape)
            .background(Color.White.copy(alpha = 0.12f))
            .border(0.8.dp, palette.glassBorder, shape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
