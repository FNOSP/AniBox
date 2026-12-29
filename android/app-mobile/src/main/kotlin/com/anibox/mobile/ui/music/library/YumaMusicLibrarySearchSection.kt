package com.anibox.mobile.ui.music.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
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
import com.anibox.mobile.music.playback.MusicPlaybackState
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.YumaSectionHeader
import com.anibox.mobile.ui.music.components.YumaTrackRow
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaMusicColorScheme
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.YumaSegmentPosition
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.music.theme.yumaGlassCard

enum class MusicLibrarySearchScope(val label: String) {
    ALL("全部"),
    FN_NAS("飞牛曲库"),
    ONLINE("在线源"),
}

val MUSIC_HOT_KEYWORDS = listOf("周杰伦", "陈奕迅", "邓丽君", "林俊杰", "YOASOBI", "纯音乐", "粤语经典", "动漫原声")

/**
 * 媒体库内嵌玻璃药丸搜索栏（支持实时聚合检索飞牛本地曲库 + Web 端音乐源引擎）。
 */
@Composable
fun YumaMusicLibrarySearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    colors: YumaMusicColorScheme,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = YumaDimens.ScreenHorizontalPadding)
            .height(48.dp)
            .yumaGlassCard(
                colors = colors,
                shape = RoundedCornerShape(24.dp),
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
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = YumaPoppinsFont,
                    fontSize = 14.sp,
                    color = colors.textPrimary,
                ),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .yumaClickable { onQueryChange("") }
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
}

@Composable
fun YumaMusicHotKeywordsRow(
    colors: YumaMusicColorScheme,
    onSelectKeyword: (String) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(MUSIC_HOT_KEYWORDS, key = { "kw_$it" }) { kw ->
            Box(
                modifier = Modifier
                    .height(34.dp)
                    .yumaClickable { onSelectKeyword(kw) }
                    .yumaGlassCard(colors = colors, shape = RoundedCornerShape(17.dp))
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = kw,
                    fontFamily = YumaPoppinsFont,
                    fontSize = 12.sp,
                    color = colors.textPrimary,
                )
            }
        }
    }
}

/**
 * 媒体库内嵌搜索结果列表（高内聚拆分模块，供 `YumaMusicLibraryScreen` 挂载）。
 */
fun LazyListScope.yumaMusicSearchResultItems(
    query: String,
    activeScope: MusicLibrarySearchScope,
    onSelectScope: (MusicLibrarySearchScope) -> Unit,
    searching: Boolean,
    result: MusicSearchResult,
    playbackState: MusicPlaybackState,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: YumaMusicColorScheme,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onOpenMusicOnlineSettings: () -> Unit,
    onSaveOnlineTrack: (MusicTrack) -> Unit,
    onExpandPlayer: () -> Unit,
) {
    // 范围切换芯片条
    item(key = "lib_search_scope_chips") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = YumaDimens.ScreenHorizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MusicLibrarySearchScope.entries.forEach { tab ->
                val selected = tab == activeScope
                val shape = RoundedCornerShape(if (selected) 12.dp else 18.dp)
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .yumaClickable { onSelectScope(tab) }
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
                        fontSize = 12.5.sp,
                        color = if (selected) colors.chipSelectedContent else colors.chipUnselectedContent,
                    )
                }
            }
        }
    }

    if (searching) {
        item(key = "lib_searching_spin") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    color = colors.primary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
        return
    }

    val showFn = activeScope == MusicLibrarySearchScope.ALL || activeScope == MusicLibrarySearchScope.FN_NAS
    val showOnline = activeScope == MusicLibrarySearchScope.ALL || activeScope == MusicLibrarySearchScope.ONLINE
    val topTrack: MusicTrack? = when {
        showFn && result.fnTracks.isNotEmpty() -> result.fnTracks.first()
        showOnline && result.onlineTracks.isNotEmpty() -> result.onlineTracks.first()
        else -> null
    }

    if (topTrack != null) {
        item(key = "lib_top_result") {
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
                    modifier = Modifier.size(66.dp),
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = topTrack.displayTitle,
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
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(colors.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "播放",
                        tint = colors.onPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }

    if (showFn && result.fnTracks.isNotEmpty()) {
        item(key = "lib_fn_tracks_hdr") {
            YumaSectionHeader(
                title = "NAS Library",
                label = "飞牛音乐曲库 (${result.fnTracks.size})",
                colors = colors,
            )
        }
        itemsIndexed(result.fnTracks, key = { i, t -> "ls_fn_${i}_${t.guid}" }) { idx, track ->
            YumaTrackRow(
                track = track,
                repository = repository,
                colors = colors,
                isActive = playbackState.currentTrack?.guid == track.guid,
                isPlaying = playbackState.isPlaying,
                onClick = {
                    engine.playQueue(result.fnTracks, idx, sourceTitle = "飞牛搜索 $query")
                    onExpandPlayer()
                },
            )
        }
    }

    if (showOnline) {
        item(key = "lib_online_tracks_hdr") {
            YumaSectionHeader(
                title = "Online Results",
                label = "服务端音乐源引擎 (${result.onlineTracks.size})",
                colors = colors,
            )
        }
        if (result.onlineTracks.isNotEmpty()) {
            itemsIndexed(result.onlineTracks, key = { i, t -> "ls_onl_${i}_${t.guid}" }) { idx, track ->
                YumaTrackRow(
                    track = track,
                    repository = repository,
                    colors = colors,
                    isActive = playbackState.currentTrack?.guid == track.guid,
                    isPlaying = playbackState.isPlaying,
                    onSaveToNas = { onSaveOnlineTrack(track) },
                    onClick = {
                        engine.playQueue(result.onlineTracks, idx, sourceTitle = "在线搜索 $query")
                        onExpandPlayer()
                    },
                )
            }
        } else if (!result.onlineError.isNullOrBlank()) {
            item(key = "lib_online_err_card") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = YumaDimens.ScreenHorizontalPadding)
                        .yumaClickable(onClick = onOpenMusicOnlineSettings)
                        .yumaGlassCard(colors = colors, shape = RoundedCornerShape(18.dp))
                        .padding(14.dp),
                ) {
                    Text(
                        text = "在线音乐源未就绪：${result.onlineError}（点击接入 Web 端音乐源引擎）",
                        fontFamily = YumaPoppinsFont,
                        fontSize = 12.5.sp,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }

    if (showFn && result.fnAlbums.isNotEmpty()) {
        item(key = "lib_s_albums") {
            YumaSectionHeader(title = "Albums", colors = colors)
            LazyRow(
                contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(result.fnAlbums, key = { "lsa_${it.guid}" }) { album ->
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
        item(key = "lib_s_artists") {
            YumaSectionHeader(title = "Artists", colors = colors)
            LazyRow(
                contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(result.fnArtists, key = { "lsar_${it.guid}" }) { artist ->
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
        item(key = "lib_s_playlists") {
            YumaSectionHeader(title = "Playlists", colors = colors)
            LazyRow(
                contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(result.fnPlaylists, key = { "lspl_${it.guid}" }) { pl ->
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
        item(key = "lib_search_empty") {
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
