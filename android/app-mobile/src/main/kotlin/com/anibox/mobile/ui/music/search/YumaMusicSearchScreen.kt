package com.anibox.mobile.ui.music.search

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicSearchResult
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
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
import kotlinx.coroutines.delay

private enum class SearchScopeTab(val label: String) {
    ALL("全部"),
    FN_NAS("飞牛曲库"),
    ONLINE("在线源"),
}

private val HOT_KEYWORDS = listOf("周杰伦", "邓丽君", "陈奕迅", "林俊杰", "YOASOBI", "纯音乐", "粤语经典", "动漫原声")

/**
 * YumaPlayer 搜索页（聚合检索飞牛音乐 NAS 曲库 + AniBox 服务端在线音乐源）：
 * - 顶部避让左上角全局汉堡栏，展示大号点阵标题与玻璃药丸搜索输入框；
 * - 支持「全部 / 飞牛曲库 / 在线源」分片切换，包含 Top Result 高亮卡与全分类结果。
 */
@Composable
fun YumaMusicSearchScreen(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: YumaMusicColorScheme,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onOpenNasSettings: () -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playbackState by engine.state.collectAsState()
    var query by remember { mutableStateOf("") }
    var submittedNonce by remember { mutableIntStateOf(0) }
    var activeScope by remember { mutableStateOf(SearchScopeTab.ALL) }
    var searching by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf(MusicSearchResult()) }

    LaunchedEffect(query, submittedNonce) {
        val q = query.trim()
        if (q.isEmpty()) {
            result = MusicSearchResult()
            searching = false
            return@LaunchedEffect
        }
        delay(320L)
        searching = true
        result = repository.search(q)
        searching = false
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        YumaAmbientPixelSnow(isDark = colors.isDark)

        LazyColumn(
            contentPadding = PaddingValues(bottom = 128.dp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // 顶栏（左侧 56dp 避让左上角透明悬浮汉堡按钮，40dp 高度保证与下方搜索栏留足呼吸间距）
            item(key = "search_header") {
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, start = 56.dp, end = 16.dp, bottom = 14.dp)
                        .height(40.dp),
                ) {
                    Text(
                        text = "Search",
                        fontFamily = YumaDotMatrixFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 26.sp,
                        color = colors.textPrimary,
                    )
                }

                // Yuma 玻璃药丸搜索栏
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = YumaDimens.ScreenHorizontalPadding)
                        .height(50.dp)
                        .yumaGlassCard(
                            colors = colors,
                            shape = RoundedCornerShape(25.dp),
                            position = YumaSegmentPosition.Single,
                        )
                        .padding(horizontal = 16.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = "搜索飞牛曲库或服务端在线音乐...",
                                fontFamily = YumaPoppinsFont,
                                fontSize = 14.sp,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontFamily = YumaPoppinsFont,
                                fontSize = 14.sp,
                                color = colors.textPrimary,
                            ),
                            cursorBrush = SolidColor(colors.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { submittedNonce++ }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .yumaClickable { query = "" }
                                .clip(CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清空",
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                // 范围切换芯片条
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = YumaDimens.ScreenHorizontalPadding, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SearchScopeTab.entries.forEach { tab ->
                        val selected = tab == activeScope
                        val shape = RoundedCornerShape(if (selected) 12.dp else 18.dp)
                        Box(
                            modifier = Modifier
                                .height(36.dp)
                                .yumaClickable { activeScope = tab }
                                .clip(shape)
                                .background(
                                    if (selected) colors.chipSelectedBackground else colors.chipUnselectedBackground,
                                )
                                .border(
                                    width = if (selected) 0.dp else 0.7.dp,
                                    color = if (selected) Color.Transparent else colors.glassBorder,
                                    shape = shape,
                                )
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tab.label,
                                fontFamily = YumaPoppinsFont,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp,
                                color = if (selected) colors.chipSelectedContent else colors.chipUnselectedContent,
                            )
                        }
                    }
                }
            }

            if (query.isBlank()) {
                // 热门搜索建议卡片
                item(key = "hot_chips") {
                    YumaSectionHeader(
                        title = "Discover",
                        label = "快捷热搜",
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(HOT_KEYWORDS) { kw ->
                            Box(
                                modifier = Modifier
                                    .height(38.dp)
                                    .yumaClickable {
                                        query = kw
                                        submittedNonce++
                                    }
                                    .yumaGlassCard(colors = colors, shape = RoundedCornerShape(19.dp))
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = kw,
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 13.sp,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                    }
                }
            } else if (searching) {
                item(key = "searching_spin") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = colors.primary, strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
                    }
                }
            } else {
                val showFn = activeScope == SearchScopeTab.ALL || activeScope == SearchScopeTab.FN_NAS
                val showOnline = activeScope == SearchScopeTab.ALL || activeScope == SearchScopeTab.ONLINE
                val topTrack: MusicTrack? = when {
                    showFn && result.fnTracks.isNotEmpty() -> result.fnTracks.first()
                    showOnline && result.onlineTracks.isNotEmpty() -> result.onlineTracks.first()
                    else -> null
                }

                // Top Result 高亮卡（对齐 YumaPlayer OnlineSearchTopResultCard）
                if (topTrack != null) {
                    item(key = "top_result") {
                        YumaSectionHeader(title = "Top result", colors = colors)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = YumaDimens.ScreenHorizontalPadding)
                                .yumaClickable {
                                    engine.playSingle(topTrack, sourceTitle = "搜索结果")
                                    onExpandPlayer()
                                }
                                .yumaGlassCard(
                                    colors = colors,
                                    shape = RoundedCornerShape(YumaDimens.SegmentedCornerLarge),
                                )
                                .padding(14.dp),
                        ) {
                            YumaCoverImage(
                                repository = repository,
                                coverIdOrUrl = topTrack.coverId.ifBlank { topTrack.coverUrl },
                                sizePx = 300,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.size(68.dp),
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = topTrack.title,
                                    fontFamily = YumaPoppinsFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${topTrack.displayArtist}  ${topTrack.displayAlbum}",
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 12.sp,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(colors.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "播放",
                                    tint = colors.onPrimary,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                    }
                }

                // 飞牛曲库曲目
                if (showFn && result.fnTracks.isNotEmpty()) {
                    item(key = "fn_tracks_hdr") {
                        YumaSectionHeader(
                            title = "NAS Library",
                            label = "飞牛音乐曲库 (${result.fnTracks.size})",
                            colors = colors,
                        )
                    }
                    itemsIndexed(result.fnTracks, key = { _, t -> "s_fn_${t.guid}" }) { idx, track ->
                        YumaTrackRow(
                            track = track,
                            repository = repository,
                            colors = colors,
                            isActive = playbackState.currentTrack?.guid == track.guid,
                            isPlaying = playbackState.isPlaying,
                            onClick = {
                                engine.playQueue(result.fnTracks, idx, sourceTitle = "飞牛搜索 · $query")
                                onExpandPlayer()
                            },
                        )
                    }
                }

                // 服务端在线源曲目
                if (showOnline) {
                    item(key = "online_tracks_hdr") {
                        YumaSectionHeader(
                            title = "Online Results",
                            label = "服务端在线音乐源 (${result.onlineTracks.size})",
                            colors = colors,
                        )
                    }
                    if (result.onlineTracks.isNotEmpty()) {
                        itemsIndexed(result.onlineTracks, key = { _, t -> "s_onl_${t.guid}" }) { idx, track ->
                            YumaTrackRow(
                                track = track,
                                repository = repository,
                                colors = colors,
                                isActive = playbackState.currentTrack?.guid == track.guid,
                                isPlaying = playbackState.isPlaying,
                                onClick = {
                                    engine.playQueue(result.onlineTracks, idx, sourceTitle = "在线搜索 · $query")
                                    onExpandPlayer()
                                },
                            )
                        }
                    } else if (!result.onlineError.isNullOrBlank()) {
                        item(key = "online_err_card") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = YumaDimens.ScreenHorizontalPadding)
                                    .yumaClickable(onClick = onOpenNasSettings)
                                    .yumaGlassCard(colors = colors, shape = RoundedCornerShape(18.dp))
                                    .padding(14.dp),
                            ) {
                                Text(
                                    text = "在线源未就绪：${result.onlineError}（点击配置 NAS 服务）",
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 12.sp,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }
                }

                // 飞牛专辑与歌手
                if (showFn && result.fnAlbums.isNotEmpty()) {
                    item(key = "s_albums") {
                        YumaSectionHeader(title = "Albums", colors = colors)
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(result.fnAlbums, key = { "sa_${it.guid}" }) { album ->
                                Column(
                                    modifier = Modifier
                                        .width(126.dp)
                                        .yumaClickable { onOpenAlbum(album) },
                                ) {
                                    YumaCoverImage(
                                        repository = repository,
                                        coverIdOrUrl = album.coverId.ifBlank { album.coverUrl },
                                        sizePx = 300,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.size(126.dp),
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = album.name,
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

                if (showFn && result.fnArtists.isNotEmpty()) {
                    item(key = "s_artists") {
                        YumaSectionHeader(title = "Artists", colors = colors)
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(result.fnArtists, key = { "sar_${it.guid}" }) { artist ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .width(80.dp)
                                        .yumaClickable { onOpenArtist(artist) },
                                ) {
                                    YumaCoverImage(
                                        repository = repository,
                                        coverIdOrUrl = artist.coverId.ifBlank { artist.coverUrl },
                                        sizePx = 220,
                                        shape = CircleShape,
                                        modifier = Modifier.size(72.dp),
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

                if (showFn && result.fnPlaylists.isNotEmpty()) {
                    item(key = "s_playlists") {
                        YumaSectionHeader(title = "Playlists", colors = colors)
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(result.fnPlaylists, key = { "spl_${it.guid}" }) { pl ->
                                Column(
                                    modifier = Modifier
                                        .width(126.dp)
                                        .yumaClickable { onOpenPlaylist(pl) },
                                ) {
                                    YumaCoverImage(
                                        repository = repository,
                                        coverIdOrUrl = pl.coverId.ifBlank { pl.coverUrl },
                                        sizePx = 300,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.size(126.dp),
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = pl.name,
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

                val isEmptyAll = (!showFn || (result.fnTracks.isEmpty() && result.fnAlbums.isEmpty() && result.fnArtists.isEmpty())) &&
                    (!showOnline || result.onlineTracks.isEmpty())
                if (isEmptyAll) {
                    item(key = "search_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 56.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "未找到与「$query」相关的歌曲",
                                fontFamily = YumaPoppinsFont,
                                fontSize = 14.sp,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}
