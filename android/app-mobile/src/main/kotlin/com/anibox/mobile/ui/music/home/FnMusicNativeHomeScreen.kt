package com.anibox.mobile.ui.music.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapHoriz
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicSearchResult
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.FnHomeAlbumCard
import com.anibox.mobile.ui.music.components.FnHomeCompactTrackRow
import com.anibox.mobile.ui.music.components.FnHomeFeatureCardsRow
import com.anibox.mobile.ui.music.components.FnHomePlaylistCard
import com.anibox.mobile.ui.music.components.FnHomePagedTracksRow
import com.anibox.mobile.ui.music.components.FnHomeSectionHeader
import com.anibox.mobile.ui.music.components.FnHomeSoftGradientBackdrop
import com.anibox.mobile.ui.music.components.FnMusicHomePalette
import com.anibox.mobile.ui.music.components.MusicAddToPlaylistSheet
import com.anibox.mobile.ui.music.components.NamidaChip
import com.anibox.mobile.ui.music.components.resolveTrackCoverForUi
import com.anibox.mobile.ui.music.player.namida.NamidaTrackActionDialog
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 1:1 复刻飞牛音乐（`FN_Music_1.1.3`）官方纯本地主页（当 Web 端未开启在线音乐模式时自动启用）：
 * - 顶栏：左侧保留全局悬浮汉堡位，标题「飞牛音乐」1:1 对齐书城/曲库基线，右侧为飞牛同款圆形玻璃搜索按钮 + 播放器风格切换；
 * - 区块 1：顶部横向滚动特色竖卡（漫游 / 收藏 / 最近播放 / 随机播放 / 全部歌曲）；
 * - 区块 2：「最近添加专辑 >」（横滑无框方形专辑卡片，缺省封面为飞牛空心唱片圆环）；
 * - 区块 3：「最近添加歌曲 >」（横滑多列 3 行分页歌曲轨）；
 * - 区块 4：「最近播放 >」（横滑多列 3 行分页歌曲轨）；
 * - 区块 5：「我的歌单 >」（置顶「我喜欢的」+ 本地自建 + 飞牛歌单横滑方卡）。
 */
@Composable
fun FnMusicNativeHomeScreen(
    snapshot: MusicHomeSnapshot,
    loading: Boolean,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: NamidaColorScheme,
    scrollToTopSignal: Int = 0,
    onSwitchToOnlineHome: (() -> Unit)? = null,
    onRefresh: () -> Unit,
    onOpenLogin: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onOpenAllTracks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenLibraryAlbums: () -> Unit,
    onOpenLibraryPlaylists: () -> Unit,
    onOpenNasSettings: () -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val musicSession by repository.sessionStore.session.collectAsState()
    val playbackState by engine.state.collectAsState()
    val localPlaylistsSnap by repository.localPlaylists.state.collectAsState()
    val uiSettings by MusicUiPreferences.settings.collectAsState()

    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var addToPlaylistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var showLocalSearch by remember { mutableStateOf(false) }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) listState.animateScrollToItem(0)
    }

    val roamCovers = remember(snapshot.recentAlbums, snapshot.allTracksPreview, snapshot.recentTracks) {
        buildList<String> {
            snapshot.recentAlbums.forEach { a ->
                val c = a.coverId.ifBlank { a.coverUrl }
                if (c.isNotBlank()) add(c)
            }
            (snapshot.allTracksPreview + snapshot.recentTracks).forEach { t ->
                val c = resolveTrackCoverForUi(t)
                if (!c.isNullOrBlank()) add(c)
            }
        }.distinct().take(9)
    }

    val recentlyAddedTracks = remember(snapshot.allTracksPreview) {
        snapshot.allTracksPreview.filter { it.hasResolvedTitle }
    }
    val recentlyPlayedTracks = remember(snapshot.recentTracks) {
        snapshot.recentTracks.filter { it.hasResolvedTitle }
    }
    val mergedPlaylists = remember(localPlaylistsSnap, snapshot.playlists, snapshot.totalFavorites, snapshot.favoriteTracks) {
        val favCount = maxOf(
            (localPlaylistsSnap.favorites.tracks + snapshot.favoriteTracks).distinctBy { it.guid }.size,
            snapshot.totalFavorites,
        )
        buildList {
            add(localPlaylistsSnap.favorites.toMusicPlaylist().copy(trackCount = favCount))
            addAll(localPlaylistsSnap.userPlaylists.map { it.toMusicPlaylist() })
            addAll(snapshot.playlists)
        }
    }

    val isDark = colors.isDark
    val searchBtnBg = if (isDark) Color(0xFF2C2C30) else colors.cardElevated

    Box(modifier = modifier.fillMaxSize()) {
        FnHomeSoftGradientBackdrop(isDark = isDark)

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 128.dp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // 1. 顶栏：与汉堡键 0px 对齐，标题「飞牛音乐」，右侧一键切在线源 + 播放器风格切换 + 飞牛同款圆形玻璃搜索键
            item(key = "fn_home_header") {
                val playerShortLabel = if (uiSettings.playerStyle == com.anibox.mobile.ui.music.theme.MusicPlayerStyle.NAMIDA) "Namida" else "Yuma"
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .displayCutoutPadding()
                        .padding(start = 62.dp, end = 14.dp, top = 8.dp, bottom = 10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp),
                    ) {
                        Text(
                            text = "飞牛音乐",
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.textLarge,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )

                        val styleShape = RoundedCornerShape(12.dp)
                        if (onSwitchToOnlineHome != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier
                                    .yumaClickable(pressedScale = 0.92f, onClick = onSwitchToOnlineHome)
                                    .clip(styleShape)
                                    .background(searchBtnBg)
                                    .border(0.8.dp, colors.glassBorder, styleShape)
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = "切换在线源界面",
                                    tint = FnMusicHomePalette.BrandRed,
                                    modifier = Modifier.size(13.5.dp),
                                )
                                Text(
                                    text = "在线源",
                                    fontFamily = NamidaLexendFont,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.5.sp,
                                    color = colors.textLarge,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier
                                .yumaClickable(pressedScale = 0.92f) {
                                    val next = MusicUiPreferences.togglePlayerStyle(context)
                                    AniBoxToast.show("已切换播放器风格：${next.displayName}")
                                }
                                .clip(styleShape)
                                .background(searchBtnBg)
                                .border(0.8.dp, colors.glassBorder, styleShape)
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = "切换播放器风格",
                                tint = FnMusicHomePalette.BrandRed,
                                modifier = Modifier.size(13.5.dp),
                            )
                            Text(
                                text = playerShortLabel,
                                fontFamily = NamidaLexendFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.5.sp,
                                color = colors.textLarge,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }

                        // 飞牛原版右上角圆形搜索按钮
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .yumaClickable(pressedScale = 0.90f) { showLocalSearch = true }
                                .clip(CircleShape)
                                .background(searchBtnBg)
                                .border(0.8.dp, colors.glassBorder, CircleShape),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "搜索本地音乐",
                                tint = colors.textLarge,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }

            // 2. 顶部横滑特色竖卡行（漫游 / 收藏 / 最近播放 / 随机播放 / 全部歌曲）
            item(key = "fn_home_feature_row") {
                FnHomeFeatureCardsRow(
                    repository = repository,
                    roamCovers = roamCovers,
                    onStartRoam = {
                        if (musicSession?.isValid != true) {
                            onOpenLogin()
                            return@FnHomeFeatureCardsRow
                        }
                        val seed = snapshot.roamTrack?.takeIf { it.hasResolvedTitle }
                            ?: recentlyAddedTracks.shuffled().firstOrNull()
                        if (seed != null) {
                            val queue = (listOf(seed) + recentlyAddedTracks.shuffled()).distinctBy { it.guid }.take(30)
                            engine.playQueue(queue, 0)
                            onExpandPlayer()
                        } else {
                            scope.launch {
                                val next = repository.nextRoamTrack("")
                                if (next != null) {
                                    engine.playQueue(listOf(next), 0)
                                    onExpandPlayer()
                                } else {
                                    AniBoxToast.show("暂无可漫游的曲目")
                                }
                            }
                        }
                    },
                    onOpenFavorites = onOpenFavorites,
                    onOpenRecent = onOpenHistory,
                    onShuffleAll = {
                        val pool = (recentlyAddedTracks + recentlyPlayedTracks).distinctBy { it.guid }
                        if (pool.isNotEmpty()) {
                            engine.playQueue(pool.shuffled(), 0, sourceTitle = "随机播放")
                            onExpandPlayer()
                        } else if (musicSession?.isValid != true) {
                            onOpenLogin()
                        } else {
                            AniBoxToast.show("曲库暂无可播放歌曲")
                        }
                    },
                    onOpenAllTracks = onOpenAllTracks,
                    modifier = Modifier.padding(top = 2.dp, bottom = 14.dp),
                )
            }

            // 未登录飞牛时的简洁引导卡
            if (!loading && musicSession?.isValid != true) {
                item(key = "fn_home_login_prompt") {
                    val cardShape = RoundedCornerShape(18.dp)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .clip(cardShape)
                            .background(if (isDark) Color(0xFF28282C) else colors.cardElevated)
                            .border(0.8.dp, colors.glassBorder, cardShape)
                            .padding(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LibraryMusic,
                            contentDescription = null,
                            tint = FnMusicHomePalette.BrandRed,
                            modifier = Modifier.size(38.dp),
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "连接飞牛音乐曲库",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.textLarge,
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            NamidaChip(
                                text = "登录飞牛音乐",
                                selected = true,
                                colors = colors,
                                onClick = onOpenLogin,
                            )
                            NamidaChip(
                                text = "开启在线源",
                                selected = false,
                                colors = colors,
                                onClick = onOpenNasSettings,
                            )
                        }
                    }
                }
            }

            if (loading && snapshot.recentAlbums.isEmpty() && recentlyAddedTracks.isEmpty()) {
                item(key = "fn_home_loading") {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                    ) {
                        CircularProgressIndicator(
                            color = FnMusicHomePalette.BrandRed,
                            strokeWidth = 2.4.dp,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            }

            // 3. 最近添加专辑 >
            if (snapshot.recentAlbums.isNotEmpty()) {
                item(key = "fn_home_recent_albums_hdr") {
                    FnHomeSectionHeader(
                        title = "最近添加专辑",
                        colors = colors,
                        onClick = onOpenLibraryAlbums,
                    )
                }
                item(key = "fn_home_recent_albums_row") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp),
                    ) {
                        items(snapshot.recentAlbums.take(16), key = { it.guid }) { album ->
                            FnHomeAlbumCard(
                                album = album,
                                repository = repository,
                                isDark = isDark,
                                colors = colors,
                                onClick = { onOpenAlbum(album) },
                            )
                        }
                    }
                }
            }

            // 4. 最近添加歌曲 >（3 行/列 横滑分页曲目列表）
            if (recentlyAddedTracks.isNotEmpty()) {
                item(key = "fn_home_recent_tracks_hdr") {
                    FnHomeSectionHeader(
                        title = "最近添加歌曲",
                        colors = colors,
                        onClick = onOpenAllTracks,
                    )
                }
                item(key = "fn_home_recent_tracks_paged") {
                    FnHomePagedTracksRow(
                        tracks = recentlyAddedTracks,
                        activeTrackGuid = playbackState.currentTrack?.guid,
                        repository = repository,
                        isDark = isDark,
                        colors = colors,
                        onPlayTrack = { track ->
                            val idx = recentlyAddedTracks.indexOfFirst { it.guid == track.guid }.coerceAtLeast(0)
                            engine.playQueue(recentlyAddedTracks, idx)
                        },
                        onOpenMenu = { menuTrack = it },
                        modifier = Modifier.padding(bottom = 14.dp),
                    )
                }
            }

            // 5. 最近播放 >（3 行/列 横滑分页曲目列表）
            if (recentlyPlayedTracks.isNotEmpty()) {
                item(key = "fn_home_recent_played_hdr") {
                    FnHomeSectionHeader(
                        title = "最近播放",
                        colors = colors,
                        onClick = onOpenHistory,
                    )
                }
                item(key = "fn_home_recent_played_paged") {
                    FnHomePagedTracksRow(
                        tracks = recentlyPlayedTracks,
                        activeTrackGuid = playbackState.currentTrack?.guid,
                        repository = repository,
                        isDark = isDark,
                        colors = colors,
                        onPlayTrack = { track ->
                            val idx = recentlyPlayedTracks.indexOfFirst { it.guid == track.guid }.coerceAtLeast(0)
                            engine.playQueue(recentlyPlayedTracks, idx)
                        },
                        onOpenMenu = { menuTrack = it },
                        modifier = Modifier.padding(bottom = 14.dp),
                    )
                }
            }

            // 6. 我的歌单 >
            if (mergedPlaylists.isNotEmpty() && musicSession?.isValid == true) {
                item(key = "fn_home_playlists_hdr") {
                    FnHomeSectionHeader(
                        title = "我的歌单",
                        colors = colors,
                        onClick = onOpenLibraryPlaylists,
                    )
                }
                item(key = "fn_home_playlists_row") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                    ) {
                        items(mergedPlaylists.take(12), key = { it.guid }) { pl ->
                            FnHomePlaylistCard(
                                playlist = pl,
                                repository = repository,
                                isDark = isDark,
                                colors = colors,
                                onClick = { onOpenPlaylist(pl) },
                            )
                        }
                    }
                }
            }

            // 已登录但库为空时的兜底提示
            if (!loading && musicSession?.isValid == true && snapshot.recentAlbums.isEmpty() && recentlyAddedTracks.isEmpty()) {
                item(key = "fn_home_empty_library") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                    ) {
                        Text(
                            text = "暂无最近添加曲目",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textLarge,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        NamidaChip(
                            text = "重新加载",
                            selected = true,
                            colors = colors,
                            onClick = onRefresh,
                        )
                    }
                }
            }
        }
    }

    // 飞牛本地曲库快捷搜索弹窗
    if (showLocalSearch) {
        FnLocalMusicSearchDialog(
            repository = repository,
            engine = engine,
            isDark = isDark,
            colors = colors,
            activeTrackGuid = playbackState.currentTrack?.guid,
            onDismiss = { showLocalSearch = false },
            onOpenAlbum = { album ->
                showLocalSearch = false
                onOpenAlbum(album)
            },
            onOpenArtist = { artist ->
                showLocalSearch = false
                onOpenArtist(artist)
            },
            onOpenMenu = { t -> menuTrack = t },
        )
    }

    NamidaTrackActionDialog(
        track = menuTrack,
        colors = colors,
        repository = repository,
        onDismiss = { menuTrack = null },
        onAddToPlaylist = menuTrack?.let { t -> { addToPlaylistTrack = t } },
        onPlayNext = {
            menuTrack?.let {
                engine.playNextInQueue(it)
                AniBoxToast.show("已设为下一首播放")
            }
        },
        onPlayLast = {
            menuTrack?.let {
                engine.playLastInQueue(it)
                AniBoxToast.show("已添加到队尾")
            }
        },
        onSaveToNas = null,
    )

    MusicAddToPlaylistSheet(
        track = addToPlaylistTrack,
        repository = repository,
        colors = colors,
        onDismiss = { addToPlaylistTrack = null },
        onFavoriteToggled = { fav ->
            addToPlaylistTrack?.let { engine.updateTrackFavoriteLocally(it.guid, fav) }
        },
    )
}

@Composable
private fun FnLocalMusicSearchDialog(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    isDark: Boolean,
    colors: NamidaColorScheme,
    activeTrackGuid: String?,
    onDismiss: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenMenu: (MusicTrack) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf(MusicSearchResult()) }
    var searchNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(query, searchNonce) {
        val q = query.trim()
        if (q.isEmpty()) {
            result = MusicSearchResult()
            searching = false
            return@LaunchedEffect
        }
        delay(260L)
        searching = true
        result = repository.search(q)
        searching = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (isDark) FnMusicHomePalette.DarkPageBg else colors.surface),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(21.dp))
                            .background(if (isDark) Color(0xFF2B2B30) else colors.cardElevated)
                            .border(0.8.dp, colors.glassBorder, RoundedCornerShape(21.dp))
                            .padding(horizontal = 14.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = colors.textSmall,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (query.isEmpty()) {
                                Text(
                                    text = "搜索飞牛本地歌曲、专辑或歌手",
                                    fontSize = 14.sp,
                                    color = colors.textSmall,
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontSize = 14.sp,
                                    color = colors.textLarge,
                                ),
                                cursorBrush = SolidColor(FnMusicHomePalette.BrandRed),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (query.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清空",
                                tint = colors.textSmall,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { query = "" },
                            )
                        }
                    }

                    Text(
                        text = "取消",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.textLarge,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                when {
                    searching -> {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 48.dp),
                        ) {
                            CircularProgressIndicator(
                                color = FnMusicHomePalette.BrandRed,
                                strokeWidth = 2.4.dp,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                    query.trim().isEmpty() -> {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 72.dp),
                        ) {
                            Text(
                                text = "输入歌名、歌手或专辑名检索本地曲库",
                                fontSize = 13.5.sp,
                                color = colors.textSmall,
                            )
                        }
                    }
                    result.fnTracks.isEmpty() && result.fnAlbums.isEmpty() && result.fnArtists.isEmpty() -> {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 72.dp),
                        ) {
                            Text(
                                text = "本地曲库未找到匹配内容",
                                fontSize = 13.5.sp,
                                color = colors.textSmall,
                            )
                        }
                    }
                    else -> {
                        LazyColumn(
                            contentPadding = PaddingValues(bottom = 32.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            if (result.fnAlbums.isNotEmpty()) {
                                item(key = "fn_search_albums_hdr") {
                                    Text(
                                        text = "专辑",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.textSmall,
                                        modifier = Modifier.padding(vertical = 6.dp),
                                    )
                                }
                                item(key = "fn_search_albums_row") {
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.padding(bottom = 10.dp),
                                    ) {
                                        items(result.fnAlbums.take(10), key = { it.guid }) { album ->
                                            FnHomeAlbumCard(
                                                album = album,
                                                repository = repository,
                                                isDark = isDark,
                                                colors = colors,
                                                cardWidth = 112.dp,
                                                onClick = { onOpenAlbum(album) },
                                            )
                                        }
                                    }
                                }
                            }
                            if (result.fnTracks.isNotEmpty()) {
                                item(key = "fn_search_tracks_hdr") {
                                    Text(
                                        text = "歌曲",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.textSmall,
                                        modifier = Modifier.padding(vertical = 6.dp),
                                    )
                                }
                                items(result.fnTracks, key = { it.guid }) { track ->
                                    FnHomeCompactTrackRow(
                                        track = track,
                                        isActive = track.guid == activeTrackGuid,
                                        repository = repository,
                                        isDark = isDark,
                                        colors = colors,
                                        onClick = {
                                            val idx = result.fnTracks.indexOfFirst { it.guid == track.guid }.coerceAtLeast(0)
                                            engine.playQueue(result.fnTracks, idx)
                                            onDismiss()
                                        },
                                        onMoreClick = { onOpenMenu(track) },
                                    )
                                }
                            }
                            if (result.fnArtists.isNotEmpty()) {
                                item(key = "fn_search_artists_hdr") {
                                    Text(
                                        text = "歌手",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.textSmall,
                                        modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
                                    )
                                }
                                items(result.fnArtists.take(10), key = { it.guid }) { artist ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { onOpenArtist(artist) }
                                            .padding(vertical = 10.dp, horizontal = 4.dp),
                                    ) {
                                        Text(
                                            text = artist.name,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.textLarge,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (artist.trackCount > 0) {
                                            Text(
                                                text = "${artist.trackCount} 首",
                                                fontSize = 12.5.sp,
                                                color = colors.textSmall,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
