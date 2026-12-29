package com.anibox.mobile.ui.music.library

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicSearchResult
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.YumaAmbientPixelSnow
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.YumaSectionHeader
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaMusicColorScheme
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.YumaSegmentPosition
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.music.theme.yumaGlassCard
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * YumaPlayer 媒体库页面（已整合聚合搜索功能，对应飞牛本地曲库 + AniBox Web 端音乐源引擎）：
 * - 顶栏下方直接内嵌玻璃药丸搜索栏，输入关键词即可原地切换为本地与在线源双引擎聚合搜索；
 * - 未搜索时展示快捷热搜胶囊、2×2 玻璃快捷大卡、Web 端同步导入歌单、飞牛歌单、专辑与歌手。
 */
@Composable
fun YumaMusicLibraryScreen(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: YumaMusicColorScheme,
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
    var searchQuery by remember { mutableStateOf("") }
    var submittedNonce by remember { mutableIntStateOf(0) }
    var activeScope by remember { mutableStateOf(MusicLibrarySearchScope.ALL) }
    var searching by remember { mutableStateOf(false) }
    var searchResult by remember { mutableStateOf(MusicSearchResult()) }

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

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        YumaAmbientPixelSnow(isDark = colors.isDark)

        LazyColumn(
            contentPadding = PaddingValues(bottom = 128.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // 顶栏（左侧 56dp 避让左上角透明悬浮汉堡按钮）+ 内嵌搜索框
            item(key = "lib_header_and_search") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp, start = 56.dp, end = 16.dp),
                    ) {
                        Text(
                            text = "Library",
                            fontFamily = YumaDotMatrixFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 26.sp,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        // 音乐源引擎快捷状态徽章
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .yumaClickable(onClick = onOpenMusicOnlineSettings)
                                .yumaGlassCard(colors = colors, shape = RoundedCornerShape(17.dp))
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudDone,
                                    contentDescription = "音乐源引擎",
                                    tint = if (snapshot.onlineSourceReady) Color(0xFF30D158) else colors.textSecondary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = if (snapshot.onlineSourceReady) "音乐源已连" else "接入音乐源",
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        if (session?.isValid == true) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .yumaClickable { repository.logout() }
                                    .yumaGlassCard(colors = colors, shape = CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Logout,
                                    contentDescription = "退出飞牛音乐",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .height(34.dp)
                                    .yumaClickable(onClick = onOpenLogin)
                                    .clip(RoundedCornerShape(17.dp))
                                    .background(colors.primary)
                                    .padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Rounded.Person, null, tint = colors.onPrimary, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = "登录",
                                        fontFamily = YumaPoppinsFont,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp,
                                        color = colors.onPrimary,
                                    )
                                }
                            }
                        }
                    }

                    YumaMusicLibrarySearchBar(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        onSubmit = { submittedNonce++ },
                        colors = colors,
                    )
                }
            }

            if (isSearching) {
                yumaMusicSearchResultItems(
                    query = searchQuery.trim(),
                    activeScope = activeScope,
                    onSelectScope = { activeScope = it },
                    searching = searching,
                    result = searchResult,
                    playbackState = playbackState,
                    repository = repository,
                    engine = engine,
                    colors = colors,
                    onOpenAlbum = onOpenAlbum,
                    onOpenArtist = onOpenArtist,
                    onOpenPlaylist = onOpenPlaylist,
                    onOpenMusicOnlineSettings = onOpenMusicOnlineSettings,
                    onSaveOnlineTrack = { track ->
                        scope.launch {
                            AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                            repository.saveOnlineTrackToNas(track).fold(
                                onSuccess = { savedName -> AniBoxToast.show("已存至 NAS 曲库：$savedName") },
                                onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                            )
                        }
                    },
                    onExpandPlayer = onExpandPlayer,
                )
            } else {
                // 快捷热搜芯片条（点一下原地开搜，覆盖飞牛曲库 + Web 端音乐源）
                item(key = "lib_hot_keywords") {
                    YumaMusicHotKeywordsRow(
                        colors = colors,
                        onSelectKeyword = { kw ->
                            searchQuery = kw
                            submittedNonce++
                        },
                    )
                }

                // 2×2 Yuma ShortcutCard 矩阵
                item(key = "lib_shortcuts") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = YumaDimens.ScreenHorizontalPadding),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            YumaShortcutCard(
                                title = "我喜欢",
                                count = snapshot.totalFavorites,
                                icon = Icons.Rounded.Favorite,
                                iconColor = Color(0xFFFF6B8A),
                                colors = colors,
                                onClick = onOpenFavorites,
                                modifier = Modifier.weight(1f),
                            )
                            YumaShortcutCard(
                                title = "最近播放",
                                count = snapshot.recentTracks.size,
                                icon = Icons.Rounded.History,
                                iconColor = Color(0xFF7CC6FE),
                                colors = colors,
                                onClick = onOpenHistory,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            YumaShortcutCard(
                                title = "全部歌曲",
                                count = snapshot.totalTracks,
                                icon = Icons.Rounded.LibraryMusic,
                                iconColor = Color(0xFF9EE493),
                                colors = colors,
                                onClick = onOpenAllTracks,
                                modifier = Modifier.weight(1f),
                            )
                            YumaShortcutCard(
                                title = "文件夹",
                                count = snapshot.totalAlbums,
                                icon = Icons.Rounded.Folder,
                                iconColor = Color(0xFFF6C270),
                                colors = colors,
                                onClick = onOpenFolders,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // 来自 Web 端音乐源引擎导入的外部歌单（网易云/QQ/汽水/酷狗/酷我）
                if (snapshot.onlinePlaylists.isNotEmpty()) {
                    item(key = "lib_online_playlists") {
                        YumaSectionHeader(
                            title = "Cloud Playlists",
                            label = "服务端音乐源已导入歌单 (${snapshot.onlinePlaylists.size})",
                            colors = colors,
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(snapshot.onlinePlaylists, key = { "lopl_${it.guid}" }) { pl ->
                                LibraryPlaylistCard(
                                    playlist = pl,
                                    repository = repository,
                                    colors = colors,
                                    onClick = { onOpenPlaylist(pl) },
                                )
                            }
                        }
                    }
                }

                // 飞牛歌单横滑
                if (snapshot.playlists.isNotEmpty()) {
                    item(key = "lib_playlists") {
                        YumaSectionHeader(
                            title = "Playlists",
                            label = "${snapshot.playlists.size} 个歌单",
                            colors = colors,
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(snapshot.playlists, key = { "lpl_${it.guid}" }) { pl ->
                                LibraryPlaylistCard(
                                    playlist = pl,
                                    repository = repository,
                                    colors = colors,
                                    onClick = { onOpenPlaylist(pl) },
                                )
                            }
                        }
                    }
                }

                // 专辑横滑
                if (snapshot.recentAlbums.isNotEmpty()) {
                    item(key = "lib_albums") {
                        YumaSectionHeader(
                            title = "Albums",
                            label = "${snapshot.totalAlbums} 张专辑",
                            colors = colors,
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(snapshot.recentAlbums, key = { "lalb_${it.guid}" }) { album ->
                                Column(
                                    modifier = Modifier
                                        .width(140.dp)
                                        .yumaClickable { onOpenAlbum(album) },
                                ) {
                                    YumaCoverImage(
                                        repository = repository,
                                        coverIdOrUrl = album.coverId.ifBlank { album.coverUrl },
                                        sizePx = 360,
                                        shape = RoundedCornerShape(16.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp)),
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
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
                        }
                    }
                }

                // 歌手圆头像行
                if (snapshot.artists.isNotEmpty()) {
                    item(key = "lib_artists") {
                        YumaSectionHeader(
                            title = "Artists",
                            label = "${snapshot.totalArtists} 位歌手",
                            colors = colors,
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            items(snapshot.artists, key = { "lart_${it.guid}" }) { artist ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .width(82.dp)
                                        .yumaClickable { onOpenArtist(artist) },
                                ) {
                                    YumaCoverImage(
                                        repository = repository,
                                        coverIdOrUrl = artist.coverId.ifBlank { artist.coverUrl },
                                        sizePx = 220,
                                        shape = CircleShape,
                                        modifier = Modifier
                                            .size(74.dp)
                                            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = artist.name,
                                        fontFamily = YumaPoppinsFont,
                                        fontSize = 12.sp,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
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

@Composable
private fun LibraryPlaylistCard(
    playlist: MusicPlaylist,
    repository: MusicRepository,
    colors: YumaMusicColorScheme,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(140.dp)
            .yumaClickable(onClick = onClick),
    ) {
        YumaCoverImage(
            repository = repository,
            coverIdOrUrl = playlist.coverId.ifBlank { playlist.coverUrl },
            sizePx = 360,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp)),
        )
        Spacer(modifier = Modifier.height(6.dp))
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
            text = if (playlist.isOnlineImported && playlist.platform.isNotBlank()) {
                "${playlist.platform.uppercase()} ${playlist.trackCount} 首"
            } else {
                "${playlist.trackCount} 首"
            },
            fontFamily = YumaPoppinsFont,
            fontSize = 11.sp,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun YumaShortcutCard(
    title: String,
    count: Int,
    icon: ImageVector,
    iconColor: Color,
    colors: YumaMusicColorScheme,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tileShape = RoundedCornerShape(YumaDimens.SegmentedCornerLarge)
    val iconShape = RoundedCornerShape(YumaDimens.RadiusM)
    val animCount = remember { Animatable(0f) }
    LaunchedEffect(count) {
        animCount.animateTo(count.toFloat(), tween(400, easing = FastOutSlowInEasing))
    }

    Box(
        modifier = modifier
            .heightIn(min = 108.dp)
            .yumaClickable(pressedScale = YumaDimens.PressScale, onClick = onClick)
            .yumaGlassCard(
                colors = colors,
                shape = tileShape,
                position = YumaSegmentPosition.Single,
            ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconColor.copy(alpha = if (colors.isDark) 0.22f else 0.15f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 14.dp, y = 14.dp)
                .size(72.dp)
                .graphicsLayer { rotationZ = -12f },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(iconShape)
                        .background(iconColor.copy(alpha = if (colors.isDark) 0.16f else 0.11f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = title,
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = animCount.value.roundToInt().toString(),
                fontFamily = YumaDotMatrixFont,
                fontWeight = FontWeight.Bold,
                fontSize = 30.sp,
                lineHeight = 32.sp,
                color = iconColor,
                maxLines = 1,
            )
        }
    }
}
