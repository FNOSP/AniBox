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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SwapHoriz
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
import androidx.compose.ui.platform.LocalContext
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
import com.anibox.mobile.music.data.LocalMusicPlaylistEntry
import com.anibox.mobile.music.data.LocalMusicPlaylistStore
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.MusicAddToPlaylistSheet
import com.anibox.mobile.ui.music.components.MusicCreatePlaylistDialog
import com.anibox.mobile.ui.music.components.MusicImportPlaylistDialog
import com.anibox.mobile.ui.music.components.MusicOnlineDisclaimerDialog
import com.anibox.mobile.ui.music.components.NamidaAlbumCard
import com.anibox.mobile.ui.music.components.NamidaChip
import com.anibox.mobile.ui.music.components.NamidaMultiArtworkGrid
import com.anibox.mobile.ui.music.components.NamidaOnlineSourceBanner
import com.anibox.mobile.ui.music.components.NamidaTrackTile
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.resolveTrackCoverForUi
import com.anibox.mobile.ui.music.player.namida.NamidaTrackActionDialog
import com.anibox.mobile.ui.music.theme.MusicHomeMode
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaDimens
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.profile.NasServiceStore
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class NamidaLibraryTab(val label: String, val icon: ImageVector) {
    PLAYLISTS("歌单", Icons.Rounded.QueueMusic),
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
    requestedTabIndex: Int = -1,
    requestedTabNonce: Int = 0,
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session by repository.sessionStore.session.collectAsState()
    val playbackState by engine.state.collectAsState()
    val localPlaylistsSnap by repository.localPlaylists.state.collectAsState()
    val musicUiSettings by MusicUiPreferences.settings.collectAsState()
    val nasRev by NasServiceStore.configRevision.collectAsState()

    var snapshot by remember { mutableStateOf(MusicHomeSnapshot()) }
    val libListState = rememberLazyListState()
    var activeTab by remember { mutableStateOf(NamidaLibraryTab.PLAYLISTS) }
    LaunchedEffect(requestedTabNonce, requestedTabIndex) {
        if (requestedTabNonce > 0 && requestedTabIndex in NamidaLibraryTab.entries.indices) {
            activeTab = NamidaLibraryTab.entries[requestedTabIndex]
        }
    }
    var searchQuery by remember { mutableStateOf("") }
    var submittedNonce by remember { mutableIntStateOf(0) }
    var activeScope by remember { mutableStateOf(MusicLibrarySearchScope.ALL) }
    var searching by remember { mutableStateOf(false) }
    var searchResult by remember { mutableStateOf(MusicSearchResult()) }
    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var addToPlaylistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var editingPlaylist by remember { mutableStateOf<LocalMusicPlaylistEntry?>(null) }
    var showImportPlaylist by remember { mutableStateOf(false) }
    var showOnlineTermsDialog by remember { mutableStateOf(false) }

    LaunchedEffect(
        session?.musicToken,
        session?.server,
        refreshSignal,
        nasRev,
        musicUiSettings.onlineModeTermsAccepted,
        musicUiSettings.homeMode,
    ) {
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
    val mergedFavoriteTracks = remember(localPlaylistsSnap, snapshot.favoriteTracks) {
        (localPlaylistsSnap.favorites.tracks + snapshot.favoriteTracks).distinctBy { it.guid }
    }
    val favTotalCount = remember(mergedFavoriteTracks, snapshot.totalFavorites) {
        maxOf(mergedFavoriteTracks.size, snapshot.totalFavorites)
    }
    val userLocalPlaylists = localPlaylistsSnap.userPlaylists
    val externalPlaylists = remember(snapshot) { snapshot.onlinePlaylists + snapshot.playlists }
    val allTracksPreview = remember(snapshot) {
        (snapshot.allTracksPreview + snapshot.recentTracks).filter { it.hasResolvedTitle }.distinctBy { it.guid }
    }

    val layout = LocalAniBoxLayout.current
    val effWidthDp = (layout.widthDp - if (layout.useNavigationRail) 76 else 0).coerceAtLeast(320)
    val albumCols = when {
        effWidthDp >= 1060 -> 5
        effWidthDp >= 820 -> 4
        effWidthDp >= 580 -> 3
        else -> 2
    }
    val artistCols = when {
        effWidthDp >= 1060 -> 6
        effWidthDp >= 820 -> 5
        effWidthDp >= 580 -> 4
        else -> 3
    }
    val headerStartPad = if (layout.useNavigationRail) layout.horizontalPadding else 62.dp
    val headerTopPad = if (layout.useTabletTopCapsule) 58.dp else 8.dp
    val bottomContentPad = when {
        !layout.useNavigationRail && !layout.useTabletTopCapsule -> 128.dp
        playbackState.hasActiveTrack -> 96.dp
        else -> 28.dp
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
            // 1. 顶部固定栏：竖屏与汉堡键对齐；横屏平板与车机自动避让左侧 SideNavRail 与顶部 TabletTopCapsule
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .displayCutoutPadding()
                        .padding(start = headerStartPad, end = layout.horizontalPadding, top = headerTopPad),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp),
                    ) {
                        Text(
                            text = "曲库",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.textLarge,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        // 右上角合并「在线音乐源 + 账号副标题 + 源设置入口」为一体的精致浅蓝玻璃胶囊
                        val statusShape = RoundedCornerShape(12.dp)
                        val onlineSub = when {
                            snapshot.onlineNeteaseNickname.isNotBlank() -> "网易云 ${snapshot.onlineNeteaseNickname}"
                            snapshot.onlineSourceReady && snapshot.onlineSourceLabel.isNotBlank() -> snapshot.onlineSourceLabel
                            else -> ""
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .yumaClickable(pressedScale = 0.94f, onClick = onOpenMusicOnlineSettings)
                                .clip(statusShape)
                                .background(colors.cardElevated)
                                .border(0.8.dp, colors.glassBorder, statusShape)
                                .padding(horizontal = 10.dp, vertical = if (onlineSub.isNotBlank()) 4.dp else 6.dp),
                        ) {
                            Icon(
                                imageVector = if (snapshot.onlineSourceReady) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                                contentDescription = null,
                                tint = if (snapshot.onlineSourceReady) Color(0xFF2B9A66) else colors.icon,
                                modifier = Modifier.size(16.dp),
                            )
                            Column {
                                Text(
                                    text = if (snapshot.onlineSourceReady) "在线音乐源" else "接入音乐源",
                                    fontFamily = NamidaLexendFont,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.5.sp,
                                    lineHeight = 13.5.sp,
                                    color = colors.textLarge,
                                    maxLines = 1,
                                )
                                if (onlineSub.isNotBlank()) {
                                    Text(
                                        text = onlineSub,
                                        fontFamily = NamidaLexendFont,
                                        fontSize = 9.5.sp,
                                        lineHeight = 11.5.sp,
                                        color = colors.textSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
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
                        contentPadding = PaddingValues(bottom = bottomContentPad),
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
                            contentPadding = PaddingValues(top = 4.dp, bottom = bottomContentPad),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            when (tab) {
                                NamidaLibraryTab.PLAYLISTS -> {
                                    // 仅保留「最近播放 | 全部曲目」两格轻盈玻璃快捷卡（已去掉冗余的「我喜欢」与「文件夹」两格，且在线音乐源已合并至右上角）
                                    item(key = "nlib_default_cards") {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 2.dp),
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
                                    }

                                    // 歌单管理头（左：歌单占 2 份 + 主页模式切换占 1 份；右：「导入」+ 最右侧「新建」）
                                    item(key = "nlib_pl_count") {
                                        val totalPlaylistCount = 1 + userLocalPlaylists.size + externalPlaylists.size
                                        val showingOnlineHome = musicUiSettings.onlineModeTermsAccepted &&
                                            musicUiSettings.homeMode == MusicHomeMode.ONLINE
                                        val chipShape = RoundedCornerShape(10.dp)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 2.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                modifier = Modifier
                                                    .weight(1f),
                                            ) {
                                                // 歌单统计（占 2 份）
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                    modifier = Modifier
                                                        .weight(2f)
                                                        .height(34.dp)
                                                        .clip(chipShape)
                                                        .background(colors.card)
                                                        .border(0.8.dp, colors.glassBorder, chipShape)
                                                        .padding(horizontal = 10.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.LibraryMusic,
                                                        contentDescription = null,
                                                        tint = colors.iconTinted,
                                                        modifier = Modifier.size(15.dp),
                                                    )
                                                    Text(
                                                        text = "歌单（$totalPlaylistCount）",
                                                        fontFamily = NamidaLexendFont,
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = 12.sp,
                                                        color = colors.textLarge,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                // 原版 / 在线源主页切换按钮（占 1 份，紧贴歌单右侧）
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.Center,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(34.dp)
                                                        .yumaClickable(pressedScale = 0.94f) {
                                                            if (showingOnlineHome) {
                                                                MusicUiPreferences.setHomeMode(context, MusicHomeMode.FN_NATIVE)
                                                                AniBoxToast.show("已切换至原版音乐界面")
                                                            } else if (!musicUiSettings.onlineModeTermsAccepted) {
                                                                showOnlineTermsDialog = true
                                                            } else {
                                                                val nasStore = NasServiceStore(context)
                                                                val cfg = nasStore.load()
                                                                if (!cfg.useMusicOnline) {
                                                                    nasStore.save(cfg.copy(useMusicOnline = true))
                                                                }
                                                                MusicUiPreferences.setHomeMode(context, MusicHomeMode.ONLINE)
                                                                AniBoxToast.show("已切换至在线源界面")
                                                            }
                                                        }
                                                        .clip(chipShape)
                                                        .background(colors.card)
                                                        .border(0.8.dp, colors.glassBorder, chipShape)
                                                        .padding(horizontal = 4.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.SwapHoriz,
                                                        contentDescription = "切换原版与在线源主页",
                                                        tint = colors.primary,
                                                        modifier = Modifier.size(13.dp),
                                                    )
                                                    Spacer(modifier = Modifier.width(2.dp))
                                                    Text(
                                                        text = if (showingOnlineHome) "在线" else "原版",
                                                        fontFamily = NamidaLexendFont,
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = 11.5.sp,
                                                        color = colors.textLarge,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                    )
                                                }
                                            }
                                            NamidaChip(
                                                text = "导入",
                                                leadingIcon = Icons.Rounded.FileDownload,
                                                selected = false,
                                                colors = colors,
                                                onClick = { showImportPlaylist = true },
                                            )
                                            NamidaChip(
                                                text = "新建",
                                                leadingIcon = Icons.Rounded.Add,
                                                selected = true,
                                                colors = colors,
                                                onClick = { showCreatePlaylist = true },
                                            )
                                        }
                                    }

                                    // 作为歌单列表第一位默认置顶的「我喜欢的」歌单（位于歌单栏下方，融合本地与飞牛红心）
                                    item(key = "nlib_default_favorites_pl") {
                                        val favCovers = remember(mergedFavoriteTracks) {
                                            mergedFavoriteTracks.mapNotNull { resolveTrackCoverForUi(it) }.take(4)
                                        }
                                        val cardShape = RoundedCornerShape(14.dp)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp)
                                                .yumaClickable(pressedScale = 0.985f, onClick = onOpenFavorites)
                                                .clip(cardShape)
                                                .background(colors.cardElevated)
                                                .border(0.9.dp, colors.glassBorder, cardShape)
                                                .padding(horizontal = 10.dp, vertical = 10.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(NamidaDimens.PlaylistThumbSize)
                                                    .clip(RoundedCornerShape(12.dp)),
                                            ) {
                                                if (favCovers.isNotEmpty()) {
                                                    NamidaMultiArtworkGrid(
                                                        repository = repository,
                                                        coverIds = favCovers,
                                                        size = NamidaDimens.PlaylistThumbSize,
                                                        colors = colors,
                                                        cornerRadius = 12.dp,
                                                    )
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .background(Color(0x55E5486D)),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Favorite,
                                                            contentDescription = null,
                                                            tint = Color.White,
                                                            modifier = Modifier.size(26.dp),
                                                        )
                                                    }
                                                } else {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .background(
                                                                Brush.linearGradient(
                                                                    listOf(Color(0xFFFF6B8B), Color(0xFFE5486D)),
                                                                ),
                                                            ),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Favorite,
                                                            contentDescription = null,
                                                            tint = Color.White,
                                                            modifier = Modifier.size(26.dp),
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text(
                                                        text = "我喜欢的",
                                                        fontFamily = NamidaLexendFont,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 15.sp,
                                                        color = colors.textLarge,
                                                    )
                                                    Text(
                                                        text = "置顶",
                                                        fontFamily = NamidaLexendFont,
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = 10.sp,
                                                        color = colors.primary,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(5.dp))
                                                            .background(colors.primary.copy(alpha = 0.12f))
                                                            .padding(horizontal = 5.dp, vertical = 1.dp),
                                                    )
                                                }
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    text = if (favTotalCount > 0) "$favTotalCount 首曲目" else "点亮任意歌曲红心即自动收入",
                                                    fontFamily = NamidaLexendFont,
                                                    fontSize = 12.sp,
                                                    color = colors.textSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            if (mergedFavoriteTracks.isNotEmpty()) {
                                                NamidaChip(
                                                    text = "播放",
                                                    selected = true,
                                                    leadingIcon = Icons.Rounded.PlayArrow,
                                                    colors = colors,
                                                    onClick = {
                                                        engine.playQueue(mergedFavoriteTracks, 0, sourceTitle = "我喜欢的")
                                                        onExpandPlayer()
                                                    },
                                                )
                                            }
                                        }
                                    }

                                    if (userLocalPlaylists.isNotEmpty()) {
                                        items(userLocalPlaylists, key = { "nlib_local_${it.guid}" }) { entry ->
                                            NamidaLocalPlaylistRow(
                                                entry = entry,
                                                repository = repository,
                                                colors = colors,
                                                onClick = { onOpenPlaylist(entry.toMusicPlaylist()) },
                                                onRename = { editingPlaylist = entry },
                                                onDelete = {
                                                    repository.localPlaylists.deletePlaylist(entry.guid)
                                                    AniBoxToast.show("已删除歌单「${entry.name}」")
                                                },
                                            )
                                        }
                                    }

                                    if (externalPlaylists.isNotEmpty()) {
                                        if (layout.isLandscapeWide) {
                                            val plPairs = externalPlaylists.chunked(2)
                                            items(plPairs, key = { pair -> "nlib_pl_pair_${pair.first().guid}" }) { pair ->
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 4.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    pair.forEach { pl ->
                                                        Box(modifier = Modifier.weight(1f)) {
                                                            NamidaPlaylistTileRow(
                                                                playlist = pl,
                                                                repository = repository,
                                                                colors = colors,
                                                                onClick = { onOpenPlaylist(pl) },
                                                            )
                                                        }
                                                    }
                                                    if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                                                }
                                            }
                                        } else {
                                            items(externalPlaylists, key = { "nlib_pl_${it.guid}" }) { pl ->
                                                NamidaPlaylistTileRow(
                                                    playlist = pl,
                                                    repository = repository,
                                                    colors = colors,
                                                    onClick = { onOpenPlaylist(pl) },
                                                )
                                            }
                                        }
                                    }
                                }

                                NamidaLibraryTab.ALBUMS -> {
                                    val albumRows = snapshot.recentAlbums.chunked(albumCols)
                                    items(albumRows, key = { row -> "nlib_alb_${albumCols}_${row.first().guid}" }) { row ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            row.forEach { album ->
                                                NamidaAlbumCard(
                                                    album = album,
                                                    repository = repository,
                                                    colors = colors,
                                                    onClick = { onOpenAlbum(album) },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                            repeat(albumCols - row.size) { Spacer(modifier = Modifier.weight(1f)) }
                                        }
                                    }
                                }

                                NamidaLibraryTab.ARTISTS -> {
                                    val artistRows = snapshot.artists.chunked(artistCols)
                                    items(artistRows, key = { row -> "nlib_art_${artistCols}_${row.first().guid}" }) { row ->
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
                                            repeat(artistCols - row.size) { Spacer(modifier = Modifier.weight(1f)) }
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

        MusicAddToPlaylistSheet(
            track = addToPlaylistTrack,
            repository = repository,
            colors = colors,
            onDismiss = { addToPlaylistTrack = null },
            onFavoriteToggled = { fav ->
                addToPlaylistTrack?.let { engine.updateTrackFavoriteLocally(it.guid, fav) }
            },
        )

        MusicCreatePlaylistDialog(
            visible = showCreatePlaylist,
            colors = colors,
            onDismiss = { showCreatePlaylist = false },
            onConfirm = { name, desc ->
                val created = repository.localPlaylists.createPlaylist(name = name, description = desc)
                showCreatePlaylist = false
                AniBoxToast.show("已创建歌单「${created.name}」")
            },
        )

        MusicCreatePlaylistDialog(
            visible = editingPlaylist != null,
            colors = colors,
            initialTitle = editingPlaylist?.name.orEmpty(),
            initialDescription = editingPlaylist?.description.orEmpty(),
            dialogTitle = "编辑歌单",
            confirmLabel = "保存",
            onDismiss = { editingPlaylist = null },
            onConfirm = { name, desc ->
                editingPlaylist?.let { target ->
                    repository.localPlaylists.renamePlaylist(target.guid, name, desc)
                    AniBoxToast.show("已更新歌单「$name」")
                }
                editingPlaylist = null
            },
        )

        MusicImportPlaylistDialog(
            visible = showImportPlaylist,
            repository = repository,
            colors = colors,
            onDismiss = { showImportPlaylist = false },
            onImported = { created ->
                onOpenPlaylist(created.toMusicPlaylist())
            },
        )

        if (showOnlineTermsDialog) {
            MusicOnlineDisclaimerDialog(
                actionLabel = "确认并开启在线模式",
                onConfirm = {
                    showOnlineTermsDialog = false
                    val nasStore = NasServiceStore(context)
                    val cfg = nasStore.load()
                    if (!cfg.useMusicOnline) {
                        nasStore.save(cfg.copy(useMusicOnline = true))
                    }
                    MusicUiPreferences.acceptOnlineModeTermsAndEnableOnline(context)
                    AniBoxToast.show("已同意条款并切换至在线源界面")
                },
                onDismiss = { showOnlineTermsDialog = false },
            )
        }
    }
}

@Composable
private fun NamidaLocalPlaylistRow(
    entry: LocalMusicPlaylistEntry,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val covers = remember(entry) {
        buildList {
            if (entry.coverUrl.isNotBlank()) add(entry.coverUrl)
            entry.tracks.forEach { t -> resolveTrackCoverForUi(t)?.let { add(it) } }
        }.take(4)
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
                text = entry.name,
                fontFamily = NamidaLexendFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.5.sp,
                color = colors.textLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            val tag = if (entry.isCustomImported) "导入歌单" else "自建歌单"
            Text(
                text = "${entry.tracks.size} 首曲目  $tag",
                fontFamily = NamidaLexendFont,
                fontSize = 12.sp,
                color = colors.textSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .size(34.dp)
                .yumaClickable(pressedScale = 0.88f, onClick = onRename)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Edit, "编辑歌单", tint = colors.icon.copy(alpha = 0.72f), modifier = Modifier.size(17.dp))
        }
        Box(
            modifier = Modifier
                .size(34.dp)
                .yumaClickable(pressedScale = 0.88f, onClick = onDelete)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.DeleteOutline, "删除歌单", tint = Color(0xFFE5484D).copy(alpha = 0.78f), modifier = Modifier.size(18.dp))
        }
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
