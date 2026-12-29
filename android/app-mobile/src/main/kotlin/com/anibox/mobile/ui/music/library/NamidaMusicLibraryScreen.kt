package com.anibox.mobile.ui.music.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Shuffle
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicSearchResult
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.NamidaAlbumCard
import com.anibox.mobile.ui.music.components.NamidaChip
import com.anibox.mobile.ui.music.components.NamidaMultiArtworkGrid
import com.anibox.mobile.ui.music.components.NamidaOnlineShowcaseSection
import com.anibox.mobile.ui.music.components.NamidaTrackTile
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.player.namida.NamidaTrackActionDialog
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaDimens
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class NamidaLibraryTab(val label: String, val icon: ImageVector) {
    PLAYLISTS("歌单", Icons.Rounded.QueueMusic),
    TRACKS("曲目", Icons.Rounded.MusicNote),
    ALBUMS("专辑", Icons.Rounded.Album),
    ARTISTS("歌手", Icons.Rounded.Person),
}

/**
 * 1:1 复刻 `namidaco/namida` 媒体库（曲库）界面（对齐 `collection_light_1.webp` 右 + `collection_light_2.webp` 左 + `collection_dark_2.webp` 中）：
 * - 顶部内嵌 Namida 圆角搜索栏与热搜词胶囊（完整保留聚合搜索整合在媒体库内）
 * - 分区切换胶囊：`歌单 | 曲目 | 专辑 | 歌手` + 快捷直达 `文件夹`
 * - **歌单分区**：1:1 复刻 Namida 2×2 彩色图标快捷统计卡（`最近播放 History` / `全部曲目 Tracks` / `我喜欢 Favourites` / `文件夹 Folders`）+ 歌单四宫格拼图列表（整合飞牛歌单 + Web 端音乐源导入歌单）
 * - **曲目分区**：1:1 复刻 Namida `🔀 | ▶ | N 首曲目` 顶部操作条 + `NamidaTrackTile` 三行轨道列表
 * - **专辑 / 歌手分区**：双列 `NamidaAlbumCard` 网格 + 三列圆形歌手网格
 */
@Composable
fun NamidaMusicLibraryScreen(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: NamidaColorScheme,
    refreshSignal: Int = 0,
    onOpenLogin: () -> Unit,
    onOpenMusicOnlineSettings: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenAllTracks: () -> Unit,
    onOpenFolders: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val session by repository.sessionStore.session.collectAsState()
    val playbackState by engine.state.collectAsState()
    val nasRev by NasServiceStore.configRevision.collectAsState()

    var snapshot by remember { mutableStateOf(MusicHomeSnapshot()) }
    val libListState = rememberLazyListState()
    var activeTab by remember { mutableStateOf(NamidaLibraryTab.PLAYLISTS) }
    var searchQuery by remember { mutableStateOf("") }
    var submittedNonce by remember { mutableIntStateOf(0) }
    var activeScope by remember { mutableStateOf(MusicLibrarySearchScope.ALL) }
    var searching by remember { mutableStateOf(false) }
    var searchResult by remember { mutableStateOf(MusicSearchResult()) }
    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }

    LaunchedEffect(session?.musicToken, session?.server, refreshSignal, nasRev) {
        snapshot = repository.loadHomeSnapshot()
    }

    LaunchedEffect(searchQuery, submittedNonce, nasRev) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            searchResult = MusicSearchResult()
            searching = false
            return@LaunchedEffect
        }
        delay(300L)
        searching = true
        searchResult = repository.search(q)
        searching = false
    }

    val isSearching = searchQuery.trim().isNotEmpty()
    val combinedPlaylists = remember(snapshot) { snapshot.onlinePlaylists + snapshot.playlists }
    val allTracksPreview = remember(snapshot) {
        (snapshot.allTracksPreview + snapshot.recentTracks).filter { it.hasResolvedTitle }.distinctBy { it.guid }
    }

    // 透明底直接透出 AppShell 的浅蓝色氛围玻璃底，并把顶栏与分类标签固定在上方，主体区域使用方向感知 AnimatedContent 丝滑切页
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // 1. 顶部固定栏（严格对齐小说「书城」与左上角汉堡按钮：top=8dp、start=62dp、end=20dp、height=42dp、22sp Bold 系统无衬线）
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 62.dp, end = 20.dp, top = 8.dp)
                        .height(42.dp),
                ) {
                    Text(
                        text = "曲库",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.textLarge,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    val statusShape = RoundedCornerShape(12.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .yumaClickable(pressedScale = 0.94f, onClick = onOpenMusicOnlineSettings)
                            .clip(statusShape)
                            .background(colors.cardElevated)
                            .border(0.8.dp, colors.glassBorder, statusShape)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = if (snapshot.onlineSourceReady) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                            contentDescription = null,
                            tint = if (snapshot.onlineSourceReady) Color(0xFF2B9A66) else colors.icon,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = if (snapshot.onlineSourceReady) "音乐源已连" else "接入音乐源",
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.5.sp,
                            color = colors.textLarge,
                        )
                    }
                }

                NamidaLibrarySearchBar(
                    query = searchQuery,
                    colors = colors,
                    onQueryChange = { searchQuery = it },
                    onSubmit = { submittedNonce++ },
                )

                AnimatedVisibility(
                    visible = !isSearching,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(140)),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        NamidaHotKeywordsRow(
                            colors = colors,
                            onSelectKeyword = { kw ->
                                searchQuery = kw
                                submittedNonce++
                            },
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(NamidaLibraryTab.entries) { tab ->
                                NamidaChip(
                                    text = tab.label,
                                    leadingIcon = tab.icon,
                                    selected = activeTab == tab,
                                    colors = colors,
                                    onClick = { activeTab = tab },
                                )
                            }
                            item {
                                NamidaChip(
                                    text = "文件夹",
                                    leadingIcon = Icons.Rounded.Folder,
                                    selected = false,
                                    colors = colors,
                                    onClick = onOpenFolders,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // 2. 主内容区：搜索态 ↔ 曲库标签页均采用丝滑过渡动画
            AnimatedContent(
                targetState = isSearching,
                transitionSpec = {
                    (fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 18 }) togetherWith
                        (fadeOut(tween(170)) + slideOutVertically(tween(180)) { -it / 18 })
                },
                label = "nlibSearchModeSwitch",
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { searchingMode ->
                if (searchingMode) {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 128.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        namidaLibrarySearchResultItems(
                            query = searchQuery.trim(),
                            searching = searching,
                            activeScope = activeScope,
                            result = searchResult,
                            onlinePaired = repository.onlineClient.isPaired(),
                            repository = repository,
                            engine = engine,
                            playbackState = playbackState,
                            colors = colors,
                            onScopeChange = { activeScope = it },
                            onOpenAlbum = onOpenAlbum,
                            onOpenArtist = onOpenArtist,
                            onOpenMusicOnlineSettings = onOpenMusicOnlineSettings,
                            onSaveToNas = { track ->
                                scope.launch {
                                    AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                                    repository.saveOnlineTrackToNas(track).fold(
                                        onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                                        onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                                    )
                                }
                            },
                            onMoreTrack = { menuTrack = it },
                            onExpandPlayer = onExpandPlayer,
                        )
                    }
                } else {
                    // 方向感知分类标签切换动画（歌单 ↔ 曲目 ↔ 专辑 ↔ 歌手）
                    AnimatedContent(
                        targetState = activeTab,
                        transitionSpec = {
                            val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                            (fadeIn(tween(230)) + slideInHorizontally(tween(250)) { dir * it / 6 }) togetherWith
                                (fadeOut(tween(170)) + slideOutHorizontally(tween(190)) { -dir * it / 8 })
                        },
                        label = "nlibTabContentSwitch",
                        modifier = Modifier.fillMaxSize(),
                    ) { tab ->
                        LazyColumn(
                            state = if (tab == NamidaLibraryTab.PLAYLISTS) libListState else rememberLazyListState(),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 128.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            when (tab) {
                                NamidaLibraryTab.PLAYLISTS -> {
                                    item(key = "nlib_default_cards") {
                                        Column(
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 2.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                NamidaDefaultPlaylistCard(
                                                    icon = Icons.Rounded.History,
                                                    title = "最近播放",
                                                    countText = snapshot.recentTracks.size.toString(),
                                                    tint = Color(0xFF5C7CFA),
                                                    colors = colors,
                                                    onClick = onOpenHistory,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                NamidaDefaultPlaylistCard(
                                                    icon = Icons.Rounded.EmojiEvents,
                                                    title = "全部曲目",
                                                    countText = snapshot.totalTracks.takeIf { it > 0 }?.toString()
                                                        ?: allTracksPreview.size.toString(),
                                                    tint = Color(0xFF2B9A66),
                                                    colors = colors,
                                                    onClick = onOpenAllTracks,
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                NamidaDefaultPlaylistCard(
                                                    icon = Icons.Rounded.Favorite,
                                                    title = "我喜欢",
                                                    countText = "",
                                                    tint = Color(0xFFE5486D),
                                                    colors = colors,
                                                    onClick = onOpenFavorites,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                NamidaDefaultPlaylistCard(
                                                    icon = Icons.Rounded.Folder,
                                                    title = "文件夹",
                                                    countText = "",
                                                    tint = Color(0xFF3E63DD),
                                                    colors = colors,
                                                    onClick = onOpenFolders,
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }

                                    // 在线音乐源聚合榜单展示区块（由首页迁入媒体库统一收口）
                                    if (snapshot.onlineSourceReady || snapshot.onlineHotTracks.isNotEmpty()) {
                                        item(key = "nlib_online_showcase") {
                                            NamidaOnlineShowcaseSection(
                                                snapshot = snapshot,
                                                activeTrackGuid = playbackState.currentTrack?.guid,
                                                repository = repository,
                                                colors = colors,
                                                onPlayQueue = { tracks, startIndex, sourceTitle ->
                                                    engine.playQueue(tracks, startIndex, sourceTitle = sourceTitle)
                                                    onExpandPlayer()
                                                },
                                                onSaveToNas = { track ->
                                                    scope.launch {
                                                        AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                                                        repository.saveOnlineTrackToNas(track).fold(
                                                            onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                                                            onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                                                        )
                                                    }
                                                },
                                                onOpenSourceSettings = onOpenMusicOnlineSettings,
                                            )
                                        }
                                    }

                                    item(key = "nlib_pl_count") {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 2.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(colors.card)
                                                    .border(0.8.dp, colors.glassBorder, RoundedCornerShape(10.dp))
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                            ) {
                                                Icon(Icons.Rounded.LibraryMusic, null, tint = colors.iconTinted, modifier = Modifier.size(15.dp))
                                                Text(
                                                    text = "${combinedPlaylists.size} 个歌单",
                                                    fontFamily = NamidaLexendFont,
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 12.sp,
                                                    color = colors.textLarge,
                                                )
                                            }
                                            Spacer(modifier = Modifier.weight(1f))
                                            if (session?.isValid != true) {
                                                NamidaChip(
                                                    text = "登录飞牛",
                                                    selected = true,
                                                    colors = colors,
                                                    onClick = onOpenLogin,
                                                )
                                            }
                                        }
                                    }

                                    if (combinedPlaylists.isNotEmpty()) {
                                        items(combinedPlaylists, key = { "nlib_pl_${it.guid}" }) { pl ->
                                            NamidaPlaylistTileRow(
                                                playlist = pl,
                                                repository = repository,
                                                colors = colors,
                                                onClick = { onOpenPlaylist(pl) },
                                            )
                                        }
                                    } else {
                                        item(key = "nlib_pl_empty") {
                                            Box(
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = "暂无歌单，可在飞牛音乐创建或通过 Web 端导入网易云/QQ歌单",
                                                    fontFamily = NamidaLexendFont,
                                                    fontSize = 12.5.sp,
                                                    color = colors.textSmall,
                                                    textAlign = TextAlign.Center,
                                                    modifier = Modifier.padding(horizontal = 24.dp),
                                                )
                                            }
                                        }
                                    }
                                }

                                NamidaLibraryTab.TRACKS -> {
                                    item(key = "nlib_tracks_bar") {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 2.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .yumaClickable(pressedScale = 0.90f) {
                                                        if (allTracksPreview.isNotEmpty()) {
                                                            engine.playQueue(allTracksPreview.shuffled(), 0, sourceTitle = "全部曲目")
                                                            onExpandPlayer()
                                                        }
                                                    }
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(colors.card)
                                                    .border(0.8.dp, colors.glassBorder, RoundedCornerShape(10.dp)),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(Icons.Rounded.Shuffle, "随机播放", tint = colors.iconTinted, modifier = Modifier.size(18.dp))
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .yumaClickable(pressedScale = 0.90f) {
                                                        if (allTracksPreview.isNotEmpty()) {
                                                            engine.playQueue(allTracksPreview, 0, sourceTitle = "全部曲目")
                                                            onExpandPlayer()
                                                        }
                                                    }
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(colors.card)
                                                    .border(0.8.dp, colors.glassBorder, RoundedCornerShape(10.dp)),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(Icons.Rounded.PlayArrow, "顺序播放", tint = colors.iconTinted, modifier = Modifier.size(20.dp))
                                            }
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                modifier = Modifier
                                                    .yumaClickable(onClick = onOpenAllTracks)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(colors.card)
                                                    .border(0.8.dp, colors.glassBorder, RoundedCornerShape(10.dp))
                                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                            ) {
                                                Icon(Icons.Rounded.MusicNote, null, tint = colors.primary, modifier = Modifier.size(15.dp))
                                                Text(
                                                    text = "${snapshot.totalTracks.takeIf { it > 0 } ?: allTracksPreview.size} 首曲目",
                                                    fontFamily = NamidaLexendFont,
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 12.sp,
                                                    color = colors.textLarge,
                                                )
                                            }
                                        }
                                    }

                                    itemsIndexed(allTracksPreview, key = { idx, t -> "nlib_tr_${idx}_${t.guid}" }) { idx, track ->
                                        NamidaTrackTile(
                                            track = track,
                                            repository = repository,
                                            colors = colors,
                                            isActive = playbackState.currentTrack?.guid == track.guid,
                                            isPlaying = playbackState.isPlaying,
                                            onToggleFavorite = if (track.source == MusicTrackSource.FN_NAS) {
                                                {
                                                    scope.launch {
                                                        repository.toggleFavorite(track).onSuccess { fav ->
                                                            engine.updateTrackFavoriteLocally(track.guid, fav)
                                                            AniBoxToast.show(if (fav) "已添加到我喜欢" else "已取消喜欢")
                                                        }
                                                    }
                                                }
                                            } else null,
                                            onMoreClick = { menuTrack = track },
                                            onClick = {
                                                engine.playQueue(allTracksPreview, idx, sourceTitle = "全部曲目")
                                                onExpandPlayer()
                                            },
                                        )
                                    }
                                }

                                NamidaLibraryTab.ALBUMS -> {
                                    val albumPairs = snapshot.recentAlbums.chunked(2)
                                    items(albumPairs, key = { pair -> "nlib_alb_${pair.first().guid}" }) { pair ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            pair.forEach { album ->
                                                NamidaAlbumCard(
                                                    album = album,
                                                    repository = repository,
                                                    colors = colors,
                                                    onClick = { onOpenAlbum(album) },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                            if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }

                                NamidaLibraryTab.ARTISTS -> {
                                    val artistRows = snapshot.artists.chunked(3)
                                    items(artistRows, key = { row -> "nlib_art_${row.first().guid}" }) { row ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            row.forEach { artist ->
                                                Column(
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .yumaClickable(pressedScale = 0.94f) { onOpenArtist(artist) }
                                                        .clip(RoundedCornerShape(14.dp))
                                                        .background(colors.card)
                                                        .border(0.8.dp, colors.glassBorder, RoundedCornerShape(14.dp))
                                                        .padding(vertical = 12.dp, horizontal = 6.dp),
                                                ) {
                                                    YumaCoverImage(
                                                        repository = repository,
                                                        coverIdOrUrl = artist.coverId,
                                                        sizePx = 220,
                                                        shape = CircleShape,
                                                        accentFallback = colors.accent.copy(alpha = 0.35f),
                                                        modifier = Modifier.size(68.dp),
                                                    )
                                                    Spacer(modifier = Modifier.height(7.dp))
                                                    Text(
                                                        text = artist.name,
                                                        fontFamily = NamidaLexendFont,
                                                        fontWeight = FontWeight.Medium,
                                                        fontSize = 12.sp,
                                                        color = colors.textLarge,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                            }
                                            repeat(3 - row.size) { Spacer(modifier = Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        NamidaTrackActionDialog(
            track = menuTrack,
            colors = colors,
            repository = repository,
            onDismiss = { menuTrack = null },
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
            onSaveToNas = menuTrack?.takeIf { it.source == MusicTrackSource.ONLINE_SERVER }?.let { t ->
                {
                    scope.launch {
                        AniBoxToast.show("正在转存至 NAS：${t.displayTitle}")
                        repository.saveOnlineTrackToNas(t).fold(
                            onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                            onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                        )
                    }
                }
            },
        )
    }
}

/**
 * 1:1 复刻 Namida `custom_widgets.dart` 中的 `DefaultPlaylistCard`（`History / Most Played / Favourites / Queues` 2×2 卡片）。
 */
@Composable
private fun NamidaDefaultPlaylistCard(
    icon: ImageVector,
    title: String,
    countText: String,
    tint: Color,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = tint.copy(alpha = 0.08f).compositeOver(colors.card)
    val cardShape = RoundedCornerShape(12.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .yumaClickable(pressedScale = 0.96f, onClick = onClick)
            .clip(cardShape)
            .background(bg)
            .border(0.8.dp, colors.glassBorder, cardShape)
            .padding(horizontal = 12.dp, vertical = 13.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = tint.copy(alpha = 0.85f),
            modifier = Modifier.size(21.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = title,
            fontFamily = NamidaLexendFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.5.sp,
            color = colors.textLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (countText.isNotBlank()) {
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = countText,
                fontFamily = NamidaLexendFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.5.sp,
                color = colors.textMedium,
            )
        }
    }
}

/**
 * 1:1 复刻 Namida `playlist_tile.dart`（四宫格封面 + 歌名 + 曲数/来源描述 + 右侧标签）。
 */
@Composable
private fun NamidaPlaylistTileRow(
    playlist: MusicPlaylist,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
) {
    val covers = remember(playlist) {
        buildList {
            val c0 = playlist.coverUrl.ifBlank { playlist.coverId }
            if (c0.isNotBlank()) add(c0)
            playlist.preloadedTracks.forEach { t ->
                val c = if (t.source == MusicTrackSource.ONLINE_SERVER) {
                    t.coverUrl.ifBlank { t.coverId }
                } else {
                    t.coverId.ifBlank { t.coverUrl }
                }
                if (c.isNotBlank()) add(c)
            }
        }
    }
    val rowShape = RoundedCornerShape(12.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .yumaClickable(pressedScale = 0.985f, onClick = onClick)
            .clip(rowShape)
            .background(colors.card)
            .border(0.8.dp, colors.glassBorder, rowShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        NamidaMultiArtworkGrid(
            repository = repository,
            coverIds = covers,
            size = NamidaDimens.PlaylistThumbSize,
            colors = colors,
            cornerRadius = 10.dp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playlist.name,
                fontFamily = NamidaLexendFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.5.sp,
                color = colors.textLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            val sub = buildString {
                append("${playlist.trackCount} 首曲目")
                if (playlist.isOnlineImported) {
                    append("  Web 音乐源导入")
                } else if (playlist.description.isNotBlank()) {
                    append("  ${playlist.description}")
                }
            }
            Text(
                text = sub,
                fontFamily = NamidaLexendFont,
                fontSize = 12.sp,
                color = colors.textSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (playlist.isOnlineImported) {
            Icon(
                imageVector = Icons.Rounded.CloudDone,
                contentDescription = "在线导入歌单",
                tint = colors.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
