package com.anibox.mobile.ui.music.detail

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicFolderEntry
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.LocalMusicPlaylistStore
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.components.AtmosphereBackground
import com.anibox.mobile.ui.music.components.MusicAddToPlaylistSheet
import com.anibox.mobile.ui.music.components.NamidaAlbumCard
import com.anibox.mobile.ui.music.components.NamidaMultiArtworkGrid
import com.anibox.mobile.ui.music.components.NamidaSectionHeader
import com.anibox.mobile.ui.music.components.NamidaTrackTile
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.player.namida.NamidaTrackActionDialog
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.launch

/**
 * 1:1 复刻 `namidaco/namida` 详情页（对齐 `collection_light_2.webp` 中 `Most Played / Album / Playlist` `SubpageInfoContainer`）：
 * - 顶部宽幅模糊封面 Banner + 渐隐过渡
 * - 左下浮动 `118dp` 圆角大封面（歌单/合集自动 2×2 四宫格）+ 右侧大标题与曲目统计
 * - 标志性 4 格圆角胶囊操作排（`随机 | 下一首播 | 全部播放 | 队列加入`）
 * - 下方 `NamidaTrackTile` 曲目列表
 */
@Composable
fun NamidaMusicDetailScreen(
    page: MusicDetailPage,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: NamidaColorScheme,
    onBack: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    if (page is MusicDetailPage.Folders) {
        NamidaMusicFolderScreen(
            repository = repository,
            engine = engine,
            colors = colors,
            onBack = onBack,
            onExpandPlayer = onExpandPlayer,
            modifier = modifier,
        )
        return
    }

    val scope = rememberCoroutineScope()
    val playbackState by engine.state.collectAsState()
    val localPlaylistsSnap by repository.localPlaylists.state.collectAsState()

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
                is MusicDetailPage.Artist -> "歌手曲目"
                is MusicDetailPage.Playlist -> page.playlist.description
                is MusicDetailPage.Collection -> "飞牛音乐曲库"
                MusicDetailPage.Folders -> ""
            },
        )
    }
    var coverId by remember(page) {
        mutableStateOf(
            when (page) {
                is MusicDetailPage.Album -> page.album.coverId
                is MusicDetailPage.Artist -> page.artist.coverId
                is MusicDetailPage.Playlist -> page.playlist.coverId
                else -> ""
            },
        )
    }
    var tracks by remember(page) { mutableStateOf<List<MusicTrack>>(emptyList()) }
    var artistAlbums by remember(page) { mutableStateOf<List<MusicAlbum>>(emptyList()) }
    var loading by remember(page) { mutableStateOf(true) }
    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var addToPlaylistTrack by remember { mutableStateOf<MusicTrack?>(null) }

    val activeLocalPlaylistGuid = remember(page) {
        when {
            page is MusicDetailPage.Playlist && LocalMusicPlaylistStore.isLocalPlaylistGuid(page.playlist.guid) ->
                page.playlist.guid
            page is MusicDetailPage.Collection && page.kind == CollectionKind.FAVORITES ->
                LocalMusicPlaylistStore.FAVORITES_GUID
            else -> null
        }
    }

    LaunchedEffect(page, localPlaylistsSnap) {
        loading = true
        when (page) {
            is MusicDetailPage.Album -> {
                repository.loadAlbumDetail(page.album.guid).onSuccess { (alb, list) ->
                    if (alb != null) {
                        if (alb.name.isNotBlank()) title = alb.name
                        if (alb.artist.isNotBlank()) subtitle = alb.artist
                        if (alb.coverId.isNotBlank()) coverId = alb.coverId
                    }
                    tracks = list
                }
            }
            is MusicDetailPage.Artist -> {
                repository.loadArtistDetail(page.artist.guid).onSuccess { (art, albs, list) ->
                    if (art != null) {
                        if (art.name.isNotBlank()) title = art.name
                        if (art.coverId.isNotBlank()) coverId = art.coverId
                    }
                    artistAlbums = albs
                    tracks = list
                }
            }
            is MusicDetailPage.Playlist -> {
                repository.loadPlaylistDetail(page.playlist).onSuccess { (pl, list) ->
                    if (pl != null) {
                        if (pl.name.isNotBlank()) title = pl.name
                        val c0 = pl.coverId.ifBlank { pl.coverUrl }
                        if (c0.isNotBlank()) coverId = c0
                    }
                    tracks = list
                }
            }
            is MusicDetailPage.Collection -> {
                tracks = when (page.kind) {
                    CollectionKind.FAVORITES -> repository.loadFavorites().getOrDefault(emptyList())
                    CollectionKind.HISTORY -> repository.loadHistory().getOrDefault(emptyList())
                    CollectionKind.ALL_TRACKS -> repository.loadAllTracks().getOrNull()?.first.orEmpty()
                }
                if (coverId.isBlank()) {
                    coverId = tracks.firstOrNull()?.let { it.coverId.ifBlank { it.coverUrl } }.orEmpty()
                }
            }
            MusicDetailPage.Folders -> Unit
        }
        loading = false
    }

    val collageCovers = remember(coverId, tracks) {
        buildList {
            if (coverId.isNotBlank()) add(coverId)
            tracks.forEach { t ->
                val c = if (t.source == MusicTrackSource.ONLINE_SERVER) {
                    t.coverUrl.ifBlank { t.coverId }
                } else {
                    t.coverId.ifBlank { t.coverUrl }
                }
                if (c.isNotBlank()) add(c)
            }
        }
    }
    val useCollage = page is MusicDetailPage.Playlist || page is MusicDetailPage.Collection
    val layout = LocalAniBoxLayout.current
    val bottomPad = when {
        !layout.useNavigationRail && !layout.useTabletTopCapsule -> 128.dp
        playbackState.hasActiveTrack -> 96.dp
        else -> 28.dp
    }

    AtmosphereBackground(modifier = modifier.fillMaxSize()) {
        if (layout.isLandscapeWide) {
            // 横屏平板 / 车机专属左右双栏音乐详情页（左：固定封面信息与 2×2 操作键；右：独立滚动专辑与曲目列表）
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(
                        top = if (layout.useTabletTopCapsule) 54.dp else 8.dp,
                        start = 16.dp,
                        end = 16.dp,
                    ),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(0.36f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = bottomPad),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .yumaClickable(pressedScale = 0.90f, onClick = onBack)
                                .clip(CircleShape)
                                .background(colors.cardElevated)
                                .border(0.8.dp, colors.glassBorder, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = colors.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "${tracks.size} 首曲目",
                            fontFamily = NamidaLexendFont,
                            fontSize = 13.sp,
                            color = colors.textMedium,
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    val coverSide = if (layout.heightDp < 480) 136.dp else 176.dp
                    Box(
                        modifier = Modifier
                            .size(coverSide)
                            .shadow(10.dp, RoundedCornerShape(16.dp))
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.2.dp, colors.glassBorder, RoundedCornerShape(16.dp)),
                    ) {
                        if (useCollage) {
                            NamidaMultiArtworkGrid(
                                repository = repository,
                                coverIds = collageCovers,
                                size = coverSide,
                                colors = colors,
                                cornerRadius = 16.dp,
                            )
                        } else {
                            YumaCoverImage(
                                repository = repository,
                                coverIdOrUrl = coverId,
                                sizePx = 540,
                                shape = RoundedCornerShape(16.dp),
                                accentFallback = colors.accent.copy(alpha = 0.4f),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = title,
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 19.sp,
                        color = colors.textLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotBlank()) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = subtitle,
                            fontFamily = NamidaLexendFont,
                            fontSize = 13.sp,
                            color = colors.textMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        NamidaSubpageActionPill(
                            icon = Icons.Rounded.Shuffle,
                            label = "随机",
                            colors = colors,
                            primary = true,
                            onClick = {
                                if (tracks.isNotEmpty()) {
                                    engine.playQueue(tracks.shuffled(), 0, sourceTitle = title)
                                    onExpandPlayer()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        NamidaSubpageActionPill(
                            icon = Icons.Rounded.PlayArrow,
                            label = "播放",
                            colors = colors,
                            onClick = {
                                if (tracks.isNotEmpty()) {
                                    engine.playQueue(tracks, 0, sourceTitle = title)
                                    onExpandPlayer()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        NamidaSubpageActionPill(
                            icon = Icons.Rounded.SkipNext,
                            label = "下首",
                            colors = colors,
                            onClick = {
                                tracks.firstOrNull()?.let {
                                    engine.playNextInQueue(it)
                                    AniBoxToast.show("已将首曲设为下一首播放")
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        NamidaSubpageActionPill(
                            icon = Icons.Rounded.PlaylistAdd,
                            label = "入队",
                            colors = colors,
                            onClick = {
                                tracks.take(20).forEach { engine.playLastInQueue(it) }
                                AniBoxToast.show("已追加至播放队尾")
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                LazyColumn(
                    contentPadding = PaddingValues(top = 4.dp, bottom = bottomPad),
                    modifier = Modifier
                        .weight(0.64f)
                        .fillMaxHeight(),
                ) {
                    if (loading) {
                        item(key = "ndetail_land_loading") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(color = colors.primary, strokeWidth = 2.4.dp, modifier = Modifier.size(28.dp))
                            }
                        }
                    } else {
                        if (artistAlbums.isNotEmpty()) {
                            item(key = "ndetail_land_albums") {
                                NamidaSectionHeader(
                                    title = "专辑",
                                    icon = Icons.Rounded.Album,
                                    colors = colors,
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    items(artistAlbums, key = { "nd_lalb_${it.guid}" }) { alb ->
                                        NamidaAlbumCard(
                                            album = alb,
                                            repository = repository,
                                            colors = colors,
                                            onClick = { onOpenAlbum(alb) },
                                            modifier = Modifier.width(126.dp),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                        }
                        itemsIndexed(tracks, key = { idx, t -> "nd_ltr_${idx}_${t.guid}" }) { idx, track ->
                            val isFav = track.isFavorite || localPlaylistsSnap.isFavorite(track.guid)
                            NamidaTrackTile(
                                track = track.copy(isFavorite = isFav),
                                repository = repository,
                                colors = colors,
                                isActive = playbackState.currentTrack?.guid == track.guid,
                                isPlaying = playbackState.isPlaying,
                                trackNumber = if (page is MusicDetailPage.Album) idx + 1 else null,
                                onToggleFavorite = {
                                    scope.launch {
                                        repository.toggleFavorite(track).onSuccess { fav ->
                                            engine.updateTrackFavoriteLocally(track.guid, fav)
                                            AniBoxToast.show(if (fav) "已加入「我喜欢的」" else "已从「我喜欢的」移除")
                                        }
                                    }
                                },
                                onSaveToNas = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                                    {
                                        scope.launch {
                                            AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                                            repository.saveOnlineTrackToNas(track).fold(
                                                onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                                                onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                                            )
                                        }
                                    }
                                } else null,
                                onMoreClick = { menuTrack = track },
                                onClick = {
                                    engine.playQueue(tracks, idx, sourceTitle = title)
                                    onExpandPlayer()
                                },
                            )
                        }
                    }
                }
            }
        } else {
        LazyColumn(
            contentPadding = PaddingValues(bottom = bottomPad),
            modifier = Modifier.fillMaxSize(),
        ) {
            // 1. Namida SubpageInfoContainer Banner 顶部（对齐 collection_light_2.webp 中间图）
            item(key = "ndetail_banner") {
                Box(modifier = Modifier.fillMaxWidth()) {
                    // 顶部宽幅模糊 Banner
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(196.dp),
                    ) {
                        YumaCoverImage(
                            repository = repository,
                            coverIdOrUrl = collageCovers.firstOrNull(),
                            sizePx = 480,
                            shape = RoundedCornerShape(0.dp),
                            accentFallback = colors.primary.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxSize()
                                .then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(12.dp) else Modifier),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to colors.scaffold.copy(alpha = 0.25f),
                                        0.55f to colors.scaffold.copy(alpha = 0.55f),
                                        1.0f to colors.scaffold,
                                    ),
                                ),
                        )
                    }

                    // 顶部返回按钮
                    Box(
                        modifier = Modifier
                            .statusBarsPadding()
                            .padding(start = 12.dp, top = 8.dp)
                            .size(40.dp)
                            .yumaClickable(pressedScale = 0.90f, onClick = onBack)
                            .clip(CircleShape)
                            .background(colors.scaffold.copy(alpha = 0.72f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = colors.onSurface,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    // 浮动封面 + 右侧标题信息
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 112.dp, start = 16.dp, end = 16.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(116.dp)
                                    .shadow(10.dp, RoundedCornerShape(14.dp))
                                    .clip(RoundedCornerShape(14.dp))
                                    .border(1.5.dp, colors.scaffold, RoundedCornerShape(14.dp)),
                            ) {
                                if (useCollage) {
                                    NamidaMultiArtworkGrid(
                                        repository = repository,
                                        coverIds = collageCovers,
                                        size = 116.dp,
                                        colors = colors,
                                        cornerRadius = 14.dp,
                                    )
                                } else {
                                    YumaCoverImage(
                                        repository = repository,
                                        coverIdOrUrl = coverId,
                                        sizePx = 420,
                                        shape = RoundedCornerShape(14.dp),
                                        accentFallback = colors.accent.copy(alpha = 0.4f),
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f).padding(bottom = 4.dp)) {
                                Text(
                                    text = title,
                                    fontFamily = NamidaLexendFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 21.sp,
                                    color = colors.textLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (subtitle.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = subtitle,
                                        fontFamily = NamidaLexendFont,
                                        fontSize = 13.sp,
                                        color = colors.textMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${tracks.size} 首曲目",
                                    fontFamily = NamidaLexendFont,
                                    fontSize = 12.sp,
                                    color = colors.textSmall,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // 1:1 复刻 Namida 标志性 4 格圆角胶囊操作排（随机 / 播放 / 下一首播 / 加入队尾）
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            NamidaSubpageActionPill(
                                icon = Icons.Rounded.Shuffle,
                                label = "随机",
                                colors = colors,
                                primary = true,
                                onClick = {
                                    if (tracks.isNotEmpty()) {
                                        engine.playQueue(tracks.shuffled(), 0, sourceTitle = title)
                                        onExpandPlayer()
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                            NamidaSubpageActionPill(
                                icon = Icons.Rounded.PlayArrow,
                                label = "播放",
                                colors = colors,
                                onClick = {
                                    if (tracks.isNotEmpty()) {
                                        engine.playQueue(tracks, 0, sourceTitle = title)
                                        onExpandPlayer()
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                            NamidaSubpageActionPill(
                                icon = Icons.Rounded.SkipNext,
                                label = "下首",
                                colors = colors,
                                onClick = {
                                    tracks.firstOrNull()?.let {
                                        engine.playNextInQueue(it)
                                        AniBoxToast.show("已将首曲设为下一首播放")
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                            NamidaSubpageActionPill(
                                icon = Icons.Rounded.PlaylistAdd,
                                label = "入队",
                                colors = colors,
                                onClick = {
                                    tracks.take(20).forEach { engine.playLastInQueue(it) }
                                    AniBoxToast.show("已追加至播放队尾")
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                }
            }

            if (loading) {
                item(key = "ndetail_loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = colors.primary, strokeWidth = 2.4.dp, modifier = Modifier.size(28.dp))
                    }
                }
            } else {
                // 歌手关联专辑
                if (artistAlbums.isNotEmpty()) {
                    item(key = "ndetail_artist_albums") {
                        NamidaSectionHeader(
                            title = "专辑",
                            icon = Icons.Rounded.Album,
                            colors = colors,
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(artistAlbums, key = { "nd_alb_${it.guid}" }) { alb ->
                                NamidaAlbumCard(
                                    album = alb,
                                    repository = repository,
                                    colors = colors,
                                    onClick = { onOpenAlbum(alb) },
                                    modifier = Modifier.width(132.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }

                itemsIndexed(tracks, key = { idx, t -> "nd_tr_${idx}_${t.guid}" }) { idx, track ->
                    val isFav = track.isFavorite || localPlaylistsSnap.isFavorite(track.guid)
                    NamidaTrackTile(
                        track = track.copy(isFavorite = isFav),
                        repository = repository,
                        colors = colors,
                        isActive = playbackState.currentTrack?.guid == track.guid,
                        isPlaying = playbackState.isPlaying,
                        trackNumber = if (page is MusicDetailPage.Album) idx + 1 else null,
                        onToggleFavorite = {
                            scope.launch {
                                repository.toggleFavorite(track).onSuccess { fav ->
                                    engine.updateTrackFavoriteLocally(track.guid, fav)
                                    AniBoxToast.show(if (fav) "已加入「我喜欢的」" else "已从「我喜欢的」移除")
                                }
                            }
                        },
                        onSaveToNas = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                            {
                                scope.launch {
                                    AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                                    repository.saveOnlineTrackToNas(track).fold(
                                        onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                                        onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                                    )
                                }
                            }
                        } else null,
                        onMoreClick = { menuTrack = track },
                        onClick = {
                            engine.playQueue(tracks, idx, sourceTitle = title)
                            onExpandPlayer()
                        },
                    )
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
            onRemoveFromPlaylist = if (activeLocalPlaylistGuid != null && menuTrack != null) {
                {
                    val target = menuTrack
                    if (target != null) {
                        if (activeLocalPlaylistGuid == LocalMusicPlaylistStore.FAVORITES_GUID) {
                            scope.launch {
                                repository.toggleFavorite(target)
                                engine.updateTrackFavoriteLocally(target.guid, false)
                                AniBoxToast.show("已从「我喜欢的」移出")
                            }
                        } else {
                            repository.localPlaylists.removeTrackFromPlaylist(activeLocalPlaylistGuid, target.guid)
                            AniBoxToast.show("已从「$title」移出")
                        }
                    }
                }
            } else null,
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
    }
}

@Composable
private fun NamidaSubpageActionPill(
    icon: ImageVector,
    label: String,
    colors: NamidaColorScheme,
    primary: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(40.dp)
            .yumaClickable(pressedScale = 0.94f, onClick = onClick)
            .clip(RoundedCornerShape(20.dp))
            .background(if (primary) colors.primary.copy(alpha = 0.22f) else colors.cardElevated),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (primary) colors.primary else colors.iconTinted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            fontFamily = NamidaLexendFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            color = if (primary) colors.primary else colors.textLarge,
        )
    }
}

@Composable
private fun NamidaMusicFolderScreen(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: NamidaColorScheme,
    onBack: () -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playbackState by engine.state.collectAsState()
    var pathStack by remember { mutableStateOf(listOf("/")) }
    val currentPath = pathStack.lastOrNull() ?: "/"
    var folders by remember { mutableStateOf<List<MusicFolderEntry>>(emptyList()) }
    var tracks by remember { mutableStateOf<List<MusicTrack>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    BackHandler {
        if (pathStack.size > 1) pathStack = pathStack.dropLast(1) else onBack()
    }

    LaunchedEffect(currentPath) {
        loading = true
        val raw = repository.loadFolderEntries(if (currentPath == "/") "" else currentPath).getOrDefault(emptyList())
        folders = raw.filter { it.isDir }
        tracks = raw.mapNotNull { it.track }
        loading = false
    }

    val layout = LocalAniBoxLayout.current
    val folderBottomPad = when {
        !layout.useNavigationRail && !layout.useTabletTopCapsule -> 128.dp
        playbackState.hasActiveTrack -> 96.dp
        else -> 28.dp
    }

    AtmosphereBackground(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(top = if (layout.useTabletTopCapsule) 52.dp else 0.dp),
        ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .yumaClickable {
                        if (pathStack.size > 1) pathStack = pathStack.dropLast(1) else onBack()
                    }
                    .clip(CircleShape)
                    .background(colors.card),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = colors.onSurface, modifier = Modifier.size(20.dp))
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (currentPath == "/") "音乐文件夹" else currentPath.substringAfterLast('/').ifBlank { currentPath },
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = colors.textLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = currentPath,
                    fontFamily = NamidaLexendFont,
                    fontSize = 11.5.sp,
                    color = colors.textSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.primary, strokeWidth = 2.4.dp, modifier = Modifier.size(28.dp))
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = folderBottomPad),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(folders, key = { "nfld_${it.path}" }) { folder ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .yumaClickable(pressedScale = 0.985f) { pathStack = pathStack + folder.path }
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.card.copy(alpha = 0.88f))
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.primary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Folder, null, tint = colors.primary, modifier = Modifier.size(22.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = folder.name,
                                fontFamily = NamidaLexendFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.5.sp,
                                color = colors.textLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (folder.trackCount > 0) {
                                Text(
                                    text = "${folder.trackCount} 首曲目",
                                    fontFamily = NamidaLexendFont,
                                    fontSize = 11.5.sp,
                                    color = colors.textSmall,
                                )
                            }
                        }
                        Icon(Icons.Rounded.ChevronRight, null, tint = colors.icon, modifier = Modifier.size(20.dp))
                    }
                }

                itemsIndexed(tracks, key = { idx, t -> "nfld_tr_${idx}_${t.guid}" }) { idx, track ->
                    NamidaTrackTile(
                        track = track,
                        repository = repository,
                        colors = colors,
                        isActive = playbackState.currentTrack?.guid == track.guid,
                        isPlaying = playbackState.isPlaying,
                        onClick = {
                            engine.playQueue(tracks, idx, sourceTitle = currentPath.substringAfterLast('/').ifBlank { "文件夹" })
                            onExpandPlayer()
                        },
                    )
                }
            }
        }
        }
    }
}
