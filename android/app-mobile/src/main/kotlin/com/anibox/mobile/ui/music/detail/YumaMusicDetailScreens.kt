package com.anibox.mobile.ui.music.detail

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicFolderEntry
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
import com.anibox.mobile.ui.music.theme.YumaMusicColorScheme
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.YumaSegmentPosition
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.music.theme.yumaGlassCard
import com.anibox.mobile.ui.music.theme.yumaSegmentPosition
import com.anibox.mobile.ui.music.theme.yumaSegmentShape
import kotlinx.coroutines.launch

sealed interface MusicDetailPage {
    data class Album(val album: MusicAlbum) : MusicDetailPage
    data class Artist(val artist: MusicArtist) : MusicDetailPage
    data class Playlist(val playlist: MusicPlaylist) : MusicDetailPage
    data class Collection(val kind: CollectionKind, val title: String) : MusicDetailPage
    data object Folders : MusicDetailPage
}

enum class CollectionKind { FAVORITES, HISTORY, ALL_TRACKS }

/**
 * YumaPlayer 音乐二级详情页宿主（专辑 / 歌手 / 歌单 / 快捷合集 / 文件夹），
 * 还原 `artist_screen.png` 与 `AlbumHeroHeader.kt` 的全幅沉浸封面头 + 统计药丸 + 居中播放胶囊排。
 */
@Composable
fun YumaMusicDetailScreen(
    page: MusicDetailPage,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: YumaMusicColorScheme,
    onBack: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    when (page) {
        is MusicDetailPage.Folders -> YumaMusicFolderScreen(
            repository = repository,
            engine = engine,
            colors = colors,
            onBack = onBack,
            onExpandPlayer = onExpandPlayer,
            modifier = modifier,
        )
        else -> YumaMusicHeroDetailBody(
            page = page,
            repository = repository,
            engine = engine,
            colors = colors,
            onBack = onBack,
            onOpenAlbum = onOpenAlbum,
            onExpandPlayer = onExpandPlayer,
            modifier = modifier,
        )
    }
}

@Composable
private fun YumaMusicHeroDetailBody(
    page: MusicDetailPage,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: YumaMusicColorScheme,
    onBack: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val playbackState by engine.state.collectAsState()

    var title by remember(page) {
        mutableStateOf(
            when (page) {
                is MusicDetailPage.Album -> page.album.name
                is MusicDetailPage.Artist -> page.artist.name
                is MusicDetailPage.Playlist -> page.playlist.name
                is MusicDetailPage.Collection -> page.title
                MusicDetailPage.Folders -> "文件夹"
            },
        )
    }
    var subtitle by remember(page) {
        mutableStateOf(
            when (page) {
                is MusicDetailPage.Album -> page.album.artist
                is MusicDetailPage.Artist -> ""
                is MusicDetailPage.Playlist -> page.playlist.description
                is MusicDetailPage.Collection -> "飞牛音乐曲库"
                MusicDetailPage.Folders -> ""
            },
        )
    }
    var heroCover by remember(page) {
        mutableStateOf(
            when (page) {
                is MusicDetailPage.Album -> page.album.coverId.ifBlank { page.album.coverUrl }
                is MusicDetailPage.Artist -> page.artist.coverId.ifBlank { page.artist.coverUrl }
                is MusicDetailPage.Playlist -> page.playlist.coverId.ifBlank { page.playlist.coverUrl }
                else -> ""
            },
        )
    }
    var tracks by remember(page) { mutableStateOf<List<MusicTrack>>(emptyList()) }
    var artistAlbums by remember(page) { mutableStateOf<List<MusicAlbum>>(emptyList()) }
    var loading by remember(page) { mutableStateOf(true) }
    var errorMsg by remember(page) { mutableStateOf<String?>(null) }

    LaunchedEffect(page) {
        loading = true
        errorMsg = null
        when (page) {
            is MusicDetailPage.Album -> {
                repository.loadAlbumDetail(page.album.guid)
                    .onSuccess { (alb, list) ->
                        if (alb != null) {
                            title = alb.name
                            subtitle = listOf(alb.artist, alb.year).filter { it.isNotBlank() }.joinToString("  ")
                            heroCover = alb.coverId.ifBlank { alb.coverUrl }.ifBlank { heroCover }
                        }
                        tracks = list
                    }
                    .onFailure { errorMsg = it.message }
            }
            is MusicDetailPage.Artist -> {
                repository.loadArtistDetail(page.artist.guid)
                    .onSuccess { (art, albs, list) ->
                        if (art != null) {
                            title = art.name
                            heroCover = art.coverId.ifBlank { art.coverUrl }.ifBlank { heroCover }
                        }
                        artistAlbums = albs
                        tracks = list
                        if (heroCover.isBlank()) {
                            heroCover = list.firstOrNull()?.let { it.coverId.ifBlank { it.coverUrl } }.orEmpty()
                        }
                    }
                    .onFailure { errorMsg = it.message }
            }
            is MusicDetailPage.Playlist -> {
                repository.loadPlaylistDetail(page.playlist)
                    .onSuccess { (pl, list) ->
                        if (pl != null) {
                            title = pl.name
                            subtitle = pl.description
                            heroCover = pl.coverId.ifBlank { pl.coverUrl }.ifBlank { heroCover }
                        }
                        tracks = list
                        if (heroCover.isBlank()) {
                            heroCover = list.firstOrNull()?.let { it.coverId.ifBlank { it.coverUrl } }.orEmpty()
                        }
                    }
                    .onFailure { errorMsg = it.message }
            }
            is MusicDetailPage.Collection -> {
                val res = when (page.kind) {
                    CollectionKind.FAVORITES -> repository.loadFavorites()
                    CollectionKind.HISTORY -> repository.loadHistory()
                    CollectionKind.ALL_TRACKS -> repository.loadAllTracks(1, 150).map { it.first }
                }
                res.onSuccess { list ->
                    tracks = list
                    heroCover = list.firstOrNull()?.let { it.coverId.ifBlank { it.coverUrl } }.orEmpty()
                }.onFailure { errorMsg = it.message }
            }
            MusicDetailPage.Folders -> Unit
        }
        loading = false
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        YumaAmbientPixelSnow(isDark = colors.isDark)

        LazyColumn(
            contentPadding = PaddingValues(bottom = 128.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            // 全幅沉浸封面头（精确对齐 artist_screen.png + AlbumHeroHeader.kt）
            item(key = "detail_hero") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(370.dp),
                ) {
                    if (heroCover.isNotBlank()) {
                        YumaCoverImage(
                            repository = repository,
                            coverIdOrUrl = heroCover,
                            sizePx = 800,
                            shape = RoundedCornerShape(0.dp),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(colors.primary.copy(alpha = 0.35f), colors.background),
                                    ),
                                ),
                        )
                    }

                    // 上下沉浸渐变遮罩
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Black.copy(alpha = 0.45f),
                                    0.42f to Color.Black.copy(alpha = 0.16f),
                                    0.78f to colors.background.copy(alpha = 0.86f),
                                    1f to colors.background,
                                ),
                            ),
                    )

                    // 顶部返回圆按钮（对齐 artist_screen.png 左上角圆形返回键）
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .statusBarsPadding()
                            .padding(top = 12.dp, start = 16.dp)
                            .size(40.dp)
                            .yumaClickable(pressedScale = 0.90f, onClick = onBack)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.42f))
                            .border(0.7.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = "返回",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    // 底部居中标题 + 统计药丸 + Play/Shuffle 操作排
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = title,
                            fontFamily = YumaDotMatrixFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 26.sp,
                            lineHeight = 32.sp,
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (subtitle.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = subtitle,
                                fontFamily = YumaPoppinsFont,
                                fontSize = 13.sp,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))

                        // 统计药丸行（对齐 artist_screen.png 中间微圆角深色统计胶囊）
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatPill(
                                icon = Icons.Rounded.MusicNote,
                                text = "${tracks.size} 首",
                                colors = colors,
                            )
                            if (artistAlbums.isNotEmpty()) {
                                StatPill(
                                    icon = Icons.Rounded.Album,
                                    text = "${artistAlbums.size} 专辑",
                                    colors = colors,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // 居中操作排：随机圆键 + 大胶囊 Play 键（对齐 artist_screen.png）
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .yumaClickable(enabled = tracks.isNotEmpty(), pressedScale = 0.90f) {
                                        val shuffled = tracks.shuffled()
                                        engine.playQueue(shuffled, 0, sourceTitle = title)
                                        onExpandPlayer()
                                    }
                                    .yumaGlassCard(colors = colors, shape = CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Shuffle,
                                    contentDescription = "随机播放",
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(21.dp),
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .width(176.dp)
                                    .height(48.dp)
                                    .yumaClickable(enabled = tracks.isNotEmpty(), pressedScale = 0.95f) {
                                        engine.playQueue(tracks, 0, sourceTitle = title)
                                        onExpandPlayer()
                                    }
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(colors.primary),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = colors.onPrimary,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Play",
                                    fontFamily = YumaPoppinsFont,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                    color = colors.onPrimary,
                                )
                            }
                        }
                    }
                }
            }

            if (loading) {
                item(key = "detail_loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = colors.primary, strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
                    }
                }
            } else if (!errorMsg.isNullOrBlank()) {
                item(key = "detail_err") {
                    Text(
                        text = errorMsg!!,
                        fontFamily = YumaPoppinsFont,
                        fontSize = 13.sp,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                // 歌手页附带专辑横滑
                if (artistAlbums.isNotEmpty()) {
                    item(key = "artist_albums") {
                        YumaSectionHeader(title = "Albums", colors = colors)
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(artistAlbums, key = { "aa_${it.guid}" }) { alb ->
                                Column(
                                    modifier = Modifier
                                        .width(136.dp)
                                        .yumaClickable { onOpenAlbum(alb) },
                                ) {
                                    YumaCoverImage(
                                        repository = repository,
                                        coverIdOrUrl = alb.coverId.ifBlank { alb.coverUrl },
                                        sizePx = 320,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = alb.name,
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

                item(key = "detail_tracks_hdr") {
                    YumaSectionHeader(
                        title = if (page is MusicDetailPage.Artist) "Top songs" else "Tracks",
                        colors = colors,
                    )
                }

                itemsIndexed(tracks, key = { i, t -> "dt_${i}_${t.guid}" }) { idx, track ->
                    YumaTrackRow(
                        track = track,
                        repository = repository,
                        colors = colors,
                        isActive = playbackState.currentTrack?.guid == track.guid,
                        isPlaying = playbackState.isPlaying,
                        trackIndex = if (page is MusicDetailPage.Album) (track.trackNo.takeIf { it > 0 } ?: (idx + 1)) else null,
                        onClick = {
                            engine.playQueue(tracks, idx, sourceTitle = title)
                            onExpandPlayer()
                        },
                        onToggleFavorite = {
                            scope.launch {
                                repository.toggleFavorite(track).onSuccess { fav ->
                                    engine.updateTrackFavoriteLocally(track.guid, fav)
                                    tracks = tracks.map { if (it.guid == track.guid) it.copy(isFavorite = fav) else it }
                                }
                            }
                        },
                        onSaveToNas = {
                            scope.launch {
                                AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                                repository.saveOnlineTrackToNas(track).fold(
                                    onSuccess = { savedName -> AniBoxToast.show("已存至 NAS 曲库：$savedName") },
                                    onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    colors: YumaMusicColorScheme,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .height(28.dp)
            .yumaGlassCard(colors = colors, shape = CircleShape)
            .padding(horizontal = 10.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(13.dp))
        Text(
            text = text,
            fontFamily = YumaPoppinsFont,
            fontSize = 12.sp,
            color = colors.textPrimary,
        )
    }
}

@Composable
private fun YumaMusicFolderScreen(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: YumaMusicColorScheme,
    onBack: () -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playbackState by engine.state.collectAsState()
    var pathStack by remember { mutableStateOf(listOf("")) }
    val currentPath = pathStack.last()
    var entries by remember { mutableStateOf<List<MusicFolderEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = pathStack.size > 1) {
        pathStack = pathStack.dropLast(1)
    }

    LaunchedEffect(currentPath) {
        loading = true
        errorMsg = null
        repository.loadFolderEntries(currentPath)
            .onSuccess { entries = it }
            .onFailure { errorMsg = it.message }
        loading = false
    }

    val playableTracks = remember(entries) { entries.mapNotNull { it.track } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        YumaAmbientPixelSnow(isDark = colors.isDark)

        LazyColumn(
            contentPadding = PaddingValues(bottom = 128.dp),
            verticalArrangement = Arrangement.spacedBy(YumaDimens.SegmentGap),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            item(key = "folder_topbar") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .yumaClickable {
                                if (pathStack.size > 1) pathStack = pathStack.dropLast(1) else onBack()
                            }
                            .yumaGlassCard(colors = colors, shape = CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.ChevronLeft, "返回", tint = colors.textPrimary, modifier = Modifier.size(22.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (currentPath.isBlank()) "Folders" else currentPath.substringAfterLast('/'),
                            fontFamily = YumaDotMatrixFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (currentPath.isNotBlank()) {
                            Text(
                                text = currentPath,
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

            if (loading) {
                item(key = "f_load") {
                    Box(modifier = Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colors.primary, strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
                    }
                }
            } else if (!errorMsg.isNullOrBlank()) {
                item(key = "f_err") {
                    Text(
                        text = errorMsg!!,
                        fontFamily = YumaPoppinsFont,
                        fontSize = 13.sp,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                val dirs = entries.filter { it.isDir }
                itemsIndexed(dirs, key = { i, d -> "dir_${i}_${d.path}" }) { idx, dir ->
                    val pos = yumaSegmentPosition(idx, dirs.size)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = YumaDimens.ScreenHorizontalPadding)
                            .yumaClickable { pathStack = pathStack + dir.path }
                            .yumaGlassCard(colors = colors, shape = yumaSegmentShape(pos), position = pos)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFF6C270).copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Folder, null, tint = Color(0xFFF6C270), modifier = Modifier.size(22.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = dir.name,
                                fontFamily = YumaPoppinsFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (dir.trackCount > 0) {
                                Text(
                                    text = "${dir.trackCount} 首歌曲",
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 12.sp,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                        Icon(Icons.Rounded.ChevronRight, null, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
                    }
                }

                if (playableTracks.isNotEmpty()) {
                    item(key = "f_tracks_sp") { Spacer(modifier = Modifier.height(8.dp)) }
                    itemsIndexed(playableTracks, key = { i, t -> "ft_${i}_${t.guid}" }) { idx, track ->
                        YumaTrackRow(
                            track = track,
                            repository = repository,
                            colors = colors,
                            isActive = playbackState.currentTrack?.guid == track.guid,
                            isPlaying = playbackState.isPlaying,
                            onClick = {
                                engine.playQueue(playableTracks, idx, sourceTitle = currentPath.substringAfterLast('/').ifBlank { "文件夹" })
                                onExpandPlayer()
                            },
                        )
                    }
                }
            }
        }
    }
}
