package com.anibox.mobile.ui.music.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.YumaAmbientPixelSnow
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.YumaSectionHeader
import com.anibox.mobile.ui.music.components.YumaTrackRow
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaHeroTokens
import com.anibox.mobile.ui.music.theme.YumaMusicColorScheme
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.YumaSegmentPosition
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.music.theme.yumaGlassCard
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.launch

/**
 * YumaPlayer 首页 1:1 视觉还原（对应 `main_screen.png` + `HeroMediaCard.kt` + `HomeScreenContent.kt`）：
 * - 全幅沉浸式顶部 Hero 轮播（顶部柔和暗遮罩 + 底部丝滑渐变 + 左下角 On repeat/私人漫游标签 + 粗体歌名 + 36dp 白色 Play 药丸）
 * - 居中玻璃 Recap / 飞牛音乐连接状态卡片（22dp 圆角、`0.7dp` 描边）
 * - `Keep listening` 大封面圆角卡片横滑区
 * - 最近添加专辑 / 推荐歌单 / 服务端在线热歌 / 快捷曲目
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun YumaMusicHomeScreen(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: YumaMusicColorScheme,
    scrollToTopSignal: Int = 0,
    refreshSignal: Int = 0,
    onOpenLogin: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onOpenAllTracks: () -> Unit,
    onOpenNasSettings: () -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val musicSession by repository.sessionStore.session.collectAsState()
    val playbackState by engine.state.collectAsState()
    val nasRev by NasServiceStore.configRevision.collectAsState()

    var snapshot by remember { mutableStateOf(MusicHomeSnapshot()) }
    var loading by remember { mutableStateOf(true) }
    var localRefresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) listState.animateScrollToItem(0)
    }

    LaunchedEffect(musicSession?.musicToken, musicSession?.server, refreshSignal, localRefresh, nasRev) {
        loading = true
        snapshot = repository.loadHomeSnapshot()
        loading = false
    }

    // 组合 Hero 轮播曲目（严格过滤掉无有效标题的脏记录，优先私人漫游 → 最近播放 → 飞牛精选 → 服务端在线热歌）
    val heroTracks = remember(snapshot) {
        buildList {
            snapshot.roamTrack?.takeIf { it.hasResolvedTitle }?.let { add("私人漫游" to it) }
            snapshot.recentTracks.filter { it.hasResolvedTitle }.take(4).forEach { t ->
                if (none { it.second.guid == t.guid }) add("继续聆听" to t)
            }
            snapshot.allTracksPreview.filter { it.hasResolvedTitle }.take(4).forEach { t ->
                if (none { it.second.guid == t.guid }) add("曲库精选" to t)
            }
            snapshot.onlineHotTracks.filter { it.hasResolvedTitle }.take(4).forEach { t ->
                if (none { it.second.guid == t.guid }) add("在线热歌" to t)
            }
        }.take(6)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        // YumaPlayer 默认像素微雪氛围层
        YumaAmbientPixelSnow(isDark = colors.isDark)

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 128.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            // 1. 全幅沉浸 Hero 轮播（对齐 main_screen.png）
            item(key = "yuma_hero") {
                if (heroTracks.isNotEmpty()) {
                    val pagerState = rememberPagerState(pageCount = { heroTracks.size })
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(456.dp),
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                        ) { page ->
                            val (label, track) = heroTracks[page]
                            val isThisPlaying = playbackState.currentTrack?.guid == track.guid && playbackState.isPlaying
                            YumaHeroSlideCard(
                                label = label,
                                track = track,
                                repository = repository,
                                isThisPlaying = isThisPlaying,
                                onPlayClick = {
                                    if (playbackState.currentTrack?.guid == track.guid) {
                                        engine.togglePlayPause()
                                    } else {
                                        val list = heroTracks.map { it.second }
                                        engine.playQueue(list, page, sourceTitle = label, roamMode = label == "私人漫游")
                                    }
                                    onExpandPlayer()
                                },
                                onCardClick = {
                                    if (playbackState.currentTrack?.guid == track.guid) {
                                        onExpandPlayer()
                                    } else {
                                        val list = heroTracks.map { it.second }
                                        engine.playQueue(list, page, sourceTitle = label, roamMode = label == "私人漫游")
                                        onExpandPlayer()
                                    }
                                },
                            )
                        }

                        // 底部页码圆点（居中轻提示）
                        if (heroTracks.size > 1) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 18.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                repeat(heroTracks.size) { i ->
                                    val active = pagerState.currentPage == i
                                    Box(
                                        modifier = Modifier
                                            .height(5.dp)
                                            .width(if (active) 18.dp else 5.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = if (active) 0.92f else 0.36f)),
                                    )
                                }
                            }
                        }

                        // 右上角账号/刷新胶囊（左侧留空给全局左上角汉堡栏，互不遮挡）
                        YumaHomeTopRightActions(
                            loggedIn = musicSession?.isValid == true,
                            username = musicSession?.username.orEmpty(),
                            onAccountClick = onOpenLogin,
                            onRefreshClick = { localRefresh++ },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .statusBarsPadding()
                                .padding(top = 10.dp, end = 16.dp),
                        )
                    }
                } else {
                    // 空状态 Hero（未登录且无在线热歌时）
                    YumaEmptyHeroBanner(
                        colors = colors,
                        loading = loading,
                        loggedIn = musicSession?.isValid == true,
                        onOpenLogin = onOpenLogin,
                        onRefresh = { localRefresh++ },
                    )
                }
            }

            // 2. Yuma Recap / 飞牛音乐与 Web 端音乐源引擎状态玻璃卡
            item(key = "yuma_status_banner") {
                Spacer(modifier = Modifier.height(10.dp))
                YumaStatusGlassCard(
                    colors = colors,
                    loggedIn = musicSession?.isValid == true,
                    serverName = musicSession?.serverName?.ifBlank { musicSession?.username.orEmpty() }.orEmpty(),
                    totalTracks = snapshot.totalTracks,
                    totalAlbums = snapshot.totalAlbums,
                    onlineReady = snapshot.onlineSourceReady,
                    onlineLabel = snapshot.onlineSourceLabel,
                    onRoamClick = {
                        if (musicSession?.isValid == true) {
                            engine.startRoam(snapshot.roamTrack)
                            onExpandPlayer()
                        } else {
                            onOpenLogin()
                        }
                    },
                    onActionClick = onOpenNasSettings,
                )
            }

            // 3. Keep listening 横向大封面流（优先已完整补全元数据的曲目）
            val keepListeningTracks = if (snapshot.recentTracks.isNotEmpty()) snapshot.recentTracks else snapshot.allTracksPreview
            if (keepListeningTracks.isNotEmpty()) {
                item(key = "sec_keep_listening") {
                    Spacer(modifier = Modifier.height(12.dp))
                    YumaSectionHeader(
                        title = "Keep listening",
                        label = if (snapshot.recentTracks.isNotEmpty()) "最近聆听" else "曲库推荐",
                        colors = colors,
                        onClick = onOpenAllTracks,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        itemsIndexed(keepListeningTracks.take(12), key = { _, t -> "kl_${t.guid}" }) { idx, track ->
                            YumaSquareTrackCard(
                                track = track,
                                repository = repository,
                                colors = colors,
                                onClick = {
                                    engine.playQueue(keepListeningTracks, idx, sourceTitle = "继续聆听")
                                    onExpandPlayer()
                                },
                            )
                        }
                    }
                }
            }

            // 4. 最近添加专辑
            if (snapshot.recentAlbums.isNotEmpty()) {
                item(key = "sec_albums") {
                    Spacer(modifier = Modifier.height(14.dp))
                    YumaSectionHeader(
                        title = "Albums",
                        label = "飞牛曲库专辑",
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(snapshot.recentAlbums.take(14), key = { "alb_${it.guid}" }) { album ->
                            YumaAlbumCard(
                                album = album,
                                repository = repository,
                                colors = colors,
                                onClick = { onOpenAlbum(album) },
                            )
                        }
                    }
                }
            }

            // 5. 歌单精选（融合飞牛歌单 + Web 端音乐源引擎导入歌单）
            val combinedPlaylists = snapshot.playlists + snapshot.onlinePlaylists
            if (combinedPlaylists.isNotEmpty()) {
                item(key = "sec_playlists") {
                    Spacer(modifier = Modifier.height(14.dp))
                    YumaSectionHeader(
                        title = "Playlists",
                        label = "歌单精选",
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(combinedPlaylists, key = { "pl_${it.guid}" }) { pl ->
                            YumaPlaylistCard(
                                playlist = pl,
                                repository = repository,
                                colors = colors,
                                onClick = { onOpenPlaylist(pl) },
                            )
                        }
                    }
                }
            }

            // 6. 服务端在线源热门曲目（由 Web 端音乐源引擎提供，支持一键存至 NAS）
            if (snapshot.onlineHotTracks.isNotEmpty()) {
                item(key = "sec_online_hot_hdr") {
                    Spacer(modifier = Modifier.height(14.dp))
                    YumaSectionHeader(
                        title = "Online Picks",
                        label = if (snapshot.onlineNeteaseNickname.isNotBlank()) {
                            "网易云日推 (${snapshot.onlineNeteaseNickname})"
                        } else {
                            "服务端音乐源引擎精选"
                        },
                        colors = colors,
                    )
                }
                itemsIndexed(
                    snapshot.onlineHotTracks.take(8),
                    key = { _, t -> "onl_${t.guid}" },
                ) { idx, track ->
                    YumaTrackRow(
                        track = track,
                        repository = repository,
                        colors = colors,
                        isActive = playbackState.currentTrack?.guid == track.guid,
                        isPlaying = playbackState.isPlaying,
                        onSaveToNas = {
                            scope.launch {
                                AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                                repository.saveOnlineTrackToNas(track).fold(
                                    onSuccess = { savedName -> AniBoxToast.show("已存至 NAS 曲库：$savedName") },
                                    onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                                )
                            }
                        },
                        onClick = {
                            engine.playQueue(snapshot.onlineHotTracks, idx, sourceTitle = "在线热歌")
                            onExpandPlayer()
                        },
                    )
                }
            }

            // 7. 歌手圆头像行
            if (snapshot.artists.isNotEmpty()) {
                item(key = "sec_artists") {
                    Spacer(modifier = Modifier.height(14.dp))
                    YumaSectionHeader(
                        title = "Artists",
                        label = "常听歌手",
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(snapshot.artists.take(12), key = { "art_${it.guid}" }) { artist ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(86.dp)
                                    .yumaClickable { onOpenArtist(artist) },
                            ) {
                                YumaCoverImage(
                                    repository = repository,
                                    coverIdOrUrl = artist.coverId.ifBlank { artist.coverUrl },
                                    sizePx = 220,
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .size(78.dp)
                                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = artist.name,
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // 8. 飞牛曲库精选单曲
            if (snapshot.allTracksPreview.isNotEmpty()) {
                item(key = "sec_quick_picks_hdr") {
                    Spacer(modifier = Modifier.height(14.dp))
                    YumaSectionHeader(
                        title = "Quick picks",
                        label = "全部歌曲精选",
                        colors = colors,
                        onClick = onOpenAllTracks,
                    )
                }
                itemsIndexed(
                    snapshot.allTracksPreview.take(10),
                    key = { _, t -> "qp_${t.guid}" },
                ) { idx, track ->
                    YumaTrackRow(
                        track = track,
                        repository = repository,
                        colors = colors,
                        isActive = playbackState.currentTrack?.guid == track.guid,
                        isPlaying = playbackState.isPlaying,
                        onClick = {
                            engine.playQueue(snapshot.allTracksPreview, idx, sourceTitle = "全部歌曲")
                            onExpandPlayer()
                        },
                        onToggleFavorite = {
                            scope.launch {
                                repository.toggleFavorite(track).onSuccess { fav ->
                                    engine.updateTrackFavoriteLocally(track.guid, fav)
                                    snapshot = snapshot.copy(
                                        allTracksPreview = snapshot.allTracksPreview.map {
                                            if (it.guid == track.guid) it.copy(isFavorite = fav) else it
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun YumaHeroSlideCard(
    label: String,
    track: MusicTrack,
    repository: MusicRepository,
    isThisPlaying: Boolean,
    onPlayClick: () -> Unit,
    onCardClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .yumaClickable(pressedScale = 0.99f, onClick = onCardClick),
    ) {
        YumaCoverImage(
            repository = repository,
            coverIdOrUrl = track.coverId.ifBlank { track.coverUrl },
            sizePx = 900,
            shape = RoundedCornerShape(0.dp),
            contentScale = ContentScale.Crop,
            accentFallback = Color(0xFF3A1A22),
            modifier = Modifier.fillMaxSize(),
        )

        // 精确对齐 YumaPlayer `HeroMediaCard.kt` 的 HeroScrims 遮罩
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val topEnd = YumaHeroTokens.ScrimTopEnd
                    val botStart = YumaHeroTokens.ScrimBottomStart
                    val botEnd = YumaHeroTokens.ScrimBottomEnd
                    val scrim = Brush.verticalGradient(
                        0f to YumaHeroTokens.scrimBlack(YumaHeroTokens.ScrimTopStartAlpha),
                        YumaHeroTokens.ScrimTopMidRatio * topEnd to YumaHeroTokens.scrimBlack(YumaHeroTokens.ScrimTopMidAlpha),
                        topEnd to YumaHeroTokens.scrimBlack(0f),
                        botStart to YumaHeroTokens.scrimBlack(0f),
                        botStart + YumaHeroTokens.ScrimBottomMidRatio * (botEnd - botStart) to YumaHeroTokens.scrimBlack(YumaHeroTokens.ScrimBottomMidAlpha),
                        botEnd to YumaHeroTokens.scrimBlack(YumaHeroTokens.ScrimBottomEndAlpha),
                        1f to Color(0xFF0A0A0D),
                        startY = 0f,
                        endY = size.height,
                    )
                    onDrawBehind { drawRect(scrim) }
                },
        )

        // 左下角文字与 36dp 白色 Play 药丸（对齐 main_screen.png + HeroMediaCard.kt）
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 52.dp),
        ) {
            Text(
                text = if (isThisPlaying) "Now playing" else label,
                fontFamily = YumaPoppinsFont,
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                color = YumaHeroTokens.ArtOverlayTextSecondary,
                maxLines = 1,
            )
            Text(
                text = track.displayTitle,
                fontFamily = YumaPoppinsFont,
                fontWeight = FontWeight.Bold,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                color = YumaHeroTokens.ArtOverlayTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            Text(
                text = track.displayArtist,
                fontFamily = YumaPoppinsFont,
                fontSize = 14.sp,
                color = YumaHeroTokens.ArtOverlayTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .height(36.dp)
                    .yumaClickable(pressedScale = 0.94f, onClick = onPlayClick)
                    .clip(RoundedCornerShape(18.dp))
                    .background(YumaHeroTokens.ArtOverlayButtonSurface)
                    .padding(horizontal = 16.dp),
            ) {
                Icon(
                    imageVector = if (isThisPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = YumaHeroTokens.ArtOverlayButtonContent,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isThisPlaying) "Pause" else "Play",
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = YumaHeroTokens.ArtOverlayButtonContent,
                )
            }
        }
    }
}

@Composable
private fun YumaHomeTopRightActions(
    loggedIn: Boolean,
    username: String,
    onAccountClick: () -> Unit,
    onRefreshClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .yumaClickable(onClick = onRefreshClick)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.36f))
                .border(0.7.dp, Color.White.copy(alpha = 0.18f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "刷新",
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .height(38.dp)
                .yumaClickable(onClick = onAccountClick)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.42f))
                .border(0.7.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                .padding(horizontal = 12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = if (loggedIn) username.ifBlank { "已登录" } else "登录飞牛音乐",
                fontFamily = YumaPoppinsFont,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun YumaEmptyHeroBanner(
    colors: YumaMusicColorScheme,
    loading: Boolean,
    loggedIn: Boolean,
    onOpenLogin: () -> Unit,
    onRefresh: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(300.dp)
            .background(
                Brush.verticalGradient(
                    listOf(
                        colors.primary.copy(alpha = 0.24f),
                        colors.background,
                    ),
                ),
            )
            .statusBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        YumaHomeTopRightActions(
            loggedIn = loggedIn,
            username = "",
            onAccountClick = onOpenLogin,
            onRefreshClick = onRefresh,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 10.dp),
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "Yuma Music",
                fontFamily = YumaDotMatrixFont,
                fontWeight = FontWeight.Bold,
                fontSize = 28.sp,
                color = colors.textPrimary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = when {
                    loading -> "正在同步飞牛音乐曲库与在线源..."
                    loggedIn -> "当前曲库暂无曲目，可点击刷新或在搜索页试听在线源"
                    else -> "登录飞牛音乐或配对 AniBox NAS 服务端开启无损音乐体验"
                },
                fontFamily = YumaPoppinsFont,
                fontSize = 13.sp,
                color = colors.textSecondary,
            )
            Spacer(modifier = Modifier.height(14.dp))
            if (loading) {
                CircularProgressIndicator(
                    color = colors.primary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(22.dp),
                )
            } else {
                Box(
                    modifier = Modifier
                        .height(38.dp)
                        .yumaClickable(onClick = if (loggedIn) onRefresh else onOpenLogin)
                        .clip(RoundedCornerShape(19.dp))
                        .background(colors.primary)
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (loggedIn) "刷新曲库" else "连接飞牛音乐",
                        fontFamily = YumaPoppinsFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = colors.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun YumaStatusGlassCard(
    colors: YumaMusicColorScheme,
    loggedIn: Boolean,
    serverName: String,
    totalTracks: Int,
    totalAlbums: Int,
    onlineReady: Boolean,
    onlineLabel: String,
    onRoamClick: () -> Unit,
    onActionClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = YumaDimens.ScreenHorizontalPadding)
            .yumaClickable(onClick = onActionClick)
            .yumaGlassCard(
                colors = colors,
                shape = RoundedCornerShape(YumaDimens.SegmentedCornerLarge),
                position = YumaSegmentPosition.Single,
            )
            .padding(horizontal = 14.dp, vertical = 14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(colors.primary.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (loggedIn || onlineReady) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (loggedIn) {
                    "飞牛音乐 ${serverName.ifBlank { "已连接" }}"
                } else {
                    "未连接飞牛音乐曲库"
                },
                fontFamily = YumaPoppinsFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (loggedIn) {
                    val onlinePart = if (onlineReady) {
                        "音乐源已连 (${onlineLabel.ifBlank { "就绪" }})"
                    } else {
                        "点击接入 Web 端音乐源"
                    }
                    "$totalTracks 首  $totalAlbums 专辑  $onlinePart"
                } else {
                    onlineLabel.ifBlank { "点击接入 Web 端音乐源引擎或登录飞牛音乐" }
                },
                fontFamily = YumaPoppinsFont,
                fontSize = 12.sp,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (loggedIn) {
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .yumaClickable(pressedScale = 0.90f, onClick = onRoamClick)
                    .clip(CircleShape)
                    .background(colors.primary.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Radio,
                    contentDescription = "私人漫游",
                    tint = colors.primary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
private fun YumaSquareTrackCard(
    track: MusicTrack,
    repository: MusicRepository,
    colors: YumaMusicColorScheme,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(156.dp)
            .yumaClickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .border(
                    width = YumaDimens.CoverBorderThickness,
                    color = Color.White.copy(alpha = YumaDimens.CoverBorderAlpha),
                    shape = RoundedCornerShape(18.dp),
                ),
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = track.coverId.ifBlank { track.coverUrl },
                sizePx = 420,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = track.displayTitle,
            fontFamily = YumaPoppinsFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = track.displayArtist,
            fontFamily = YumaPoppinsFont,
            fontSize = 11.sp,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun YumaAlbumCard(
    album: MusicAlbum,
    repository: MusicRepository,
    colors: YumaMusicColorScheme,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(146.dp)
            .yumaClickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .border(
                    width = YumaDimens.CoverBorderThickness,
                    color = Color.White.copy(alpha = YumaDimens.CoverBorderAlpha),
                    shape = RoundedCornerShape(16.dp),
                ),
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = album.coverId.ifBlank { album.coverUrl },
                sizePx = 400,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = album.name,
            fontFamily = YumaPoppinsFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = album.artist.ifBlank { "${album.trackCount} 首" },
            fontFamily = YumaPoppinsFont,
            fontSize = 11.sp,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun YumaPlaylistCard(
    playlist: MusicPlaylist,
    repository: MusicRepository,
    colors: YumaMusicColorScheme,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(146.dp)
            .yumaClickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .border(
                    width = YumaDimens.CoverBorderThickness,
                    color = Color.White.copy(alpha = YumaDimens.CoverBorderAlpha),
                    shape = RoundedCornerShape(16.dp),
                ),
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = playlist.coverId.ifBlank { playlist.coverUrl },
                sizePx = 400,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.52f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = playlist.name,
            fontFamily = YumaPoppinsFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = if (playlist.trackCount > 0) "${playlist.trackCount} 首歌曲" else "歌单",
            fontFamily = YumaPoppinsFont,
            fontSize = 11.sp,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
