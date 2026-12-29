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
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicSearchResult
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.music.playback.MusicPlaybackState
import com.anibox.mobile.ui.music.components.NamidaAlbumCard
import com.anibox.mobile.ui.music.components.NamidaChip
import com.anibox.mobile.ui.music.components.NamidaSectionHeader
import com.anibox.mobile.ui.music.components.NamidaTrackTile
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable

private val NamidaHotKeywords = listOf("周杰伦", "陈奕迅", "林俊杰", "邓紫棋", "YOASOBI", "米津玄師")

/**
 * 1:1 复刻 Namida `collection_dark_2.webp` 中间搜索栏（圆角卡片式搜索输入框 + 清除按钮）。
 */
@Composable
fun NamidaLibrarySearchBar(
    query: String,
    colors: NamidaColorScheme,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(46.dp)
            .clip(RoundedCornerShape(23.dp))
            .background(colors.cardElevated)
            .border(0.8.dp, colors.onSurface.copy(alpha = 0.08f), RoundedCornerShape(23.dp))
            .padding(horizontal = 14.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = "搜索",
            tint = colors.iconTinted,
            modifier = Modifier.size(19.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = "搜索飞牛曲库或 Web 端全网在线音源",
                    fontFamily = NamidaLexendFont,
                    fontSize = 13.sp,
                    color = colors.textSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = NamidaLexendFont,
                    fontSize = 13.5.sp,
                    color = colors.textLarge,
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
                    .size(28.dp)
                    .yumaClickable(pressedScale = 0.85f) { onQueryChange("") }
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, "清空", tint = colors.icon, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
fun NamidaHotKeywordsRow(
    colors: NamidaColorScheme,
    onSelectKeyword: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier,
    ) {
        items(NamidaHotKeywords) { kw ->
            NamidaChip(
                text = kw,
                selected = false,
                colors = colors,
                onClick = { onSelectKeyword(kw) },
            )
        }
    }
}

/**
 * 1:1 复刻 Namida `collection_dark_2.webp` 中间页的聚合搜索结果（`Local / Online` 分片 + Albums + Artists + Tracks）。
 */
fun LazyListScope.namidaLibrarySearchResultItems(
    query: String,
    searching: Boolean,
    activeScope: MusicLibrarySearchScope,
    result: MusicSearchResult,
    onlinePaired: Boolean,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    playbackState: MusicPlaybackState,
    colors: NamidaColorScheme,
    onScopeChange: (MusicLibrarySearchScope) -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenMusicOnlineSettings: () -> Unit,
    onSaveToNas: (MusicTrack) -> Unit,
    onMoreTrack: (MusicTrack) -> Unit,
    onExpandPlayer: () -> Unit,
) {
    val shownLocal = if (activeScope == MusicLibrarySearchScope.ONLINE) emptyList() else result.fnTracks
    val shownOnline = if (activeScope == MusicLibrarySearchScope.FN_NAS) emptyList() else result.onlineTracks
    val allTracks = shownLocal + shownOnline

    // 分源统计筛选胶囊（对齐 collection_dark_2.webp 中间 `Tracks 10 | Albums 1 | Artists 1`）
    item(key = "nsearch_scope") {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                NamidaChip(
                    text = "全部 ${result.fnTracks.size + result.onlineTracks.size}",
                    selected = activeScope == MusicLibrarySearchScope.ALL,
                    colors = colors,
                    onClick = { onScopeChange(MusicLibrarySearchScope.ALL) },
                )
            }
            item {
                NamidaChip(
                    text = "飞牛曲库 ${result.fnTracks.size}",
                    selected = activeScope == MusicLibrarySearchScope.FN_NAS,
                    colors = colors,
                    onClick = { onScopeChange(MusicLibrarySearchScope.FN_NAS) },
                )
            }
            item {
                NamidaChip(
                    text = "在线源 ${result.onlineTracks.size}",
                    selected = activeScope == MusicLibrarySearchScope.ONLINE,
                    colors = colors,
                    onClick = { onScopeChange(MusicLibrarySearchScope.ONLINE) },
                )
            }
        }
    }

    if (searching) {
        item(key = "nsearch_loading") {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = colors.primary, strokeWidth = 2.4.dp, modifier = Modifier.size(28.dp))
            }
        }
        return
    }

    if (activeScope != MusicLibrarySearchScope.ONLINE && result.fnAlbums.isNotEmpty()) {
        item(key = "nsearch_albums") {
            NamidaSectionHeader(
                title = "Albums (${result.fnAlbums.size})",
                icon = Icons.Rounded.Album,
                colors = colors,
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(result.fnAlbums.take(10), key = { "ns_alb_${it.guid}" }) { album ->
                    NamidaAlbumCard(
                        album = album,
                        repository = repository,
                        colors = colors,
                        onClick = { onOpenAlbum(album) },
                        modifier = Modifier.width(128.dp),
                    )
                }
            }
        }
    }

    if (activeScope != MusicLibrarySearchScope.ONLINE && result.fnArtists.isNotEmpty()) {
        item(key = "nsearch_artists") {
            NamidaSectionHeader(
                title = "Artists (${result.fnArtists.size})",
                icon = Icons.Rounded.Person,
                colors = colors,
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(result.fnArtists.take(10), key = { "ns_art_${it.guid}" }) { artist ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(78.dp)
                            .yumaClickable(pressedScale = 0.94f) { onOpenArtist(artist) },
                    ) {
                        YumaCoverImage(
                            repository = repository,
                            coverIdOrUrl = artist.coverId,
                            sizePx = 180,
                            shape = CircleShape,
                            accentFallback = colors.accent.copy(alpha = 0.35f),
                            modifier = Modifier.size(68.dp),
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = artist.name,
                            fontFamily = NamidaLexendFont,
                            fontSize = 11.5.sp,
                            color = colors.textLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }

    if (allTracks.isNotEmpty()) {
        item(key = "nsearch_tracks_hdr") {
            NamidaSectionHeader(
                title = "Tracks (${allTracks.size})",
                icon = Icons.Rounded.MusicNote,
                colors = colors,
                trailing = {
                    NamidaChip(
                        text = "全部播放",
                        selected = false,
                        leadingIcon = Icons.Rounded.PlayArrow,
                        colors = colors,
                        onClick = {
                            engine.playQueue(allTracks, 0, sourceTitle = "搜索：$query")
                            onExpandPlayer()
                        },
                    )
                },
            )
        }
        itemsIndexed(allTracks, key = { idx, t -> "ns_tr_${idx}_${t.guid}" }) { idx, track ->
            NamidaTrackTile(
                track = track,
                repository = repository,
                colors = colors,
                isActive = playbackState.currentTrack?.guid == track.guid,
                isPlaying = playbackState.isPlaying,
                onSaveToNas = { onSaveToNas(track) },
                onMoreClick = { onMoreTrack(track) },
                onClick = {
                    engine.playQueue(allTracks, idx, sourceTitle = "搜索：$query")
                    onExpandPlayer()
                },
            )
        }
    } else if (!onlinePaired && activeScope != MusicLibrarySearchScope.FN_NAS) {
        item(key = "nsearch_online_hint") {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.card)
                    .padding(20.dp),
            ) {
                Text(
                    text = "尚未连接 Web 端音乐源引擎",
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.5.sp,
                    color = colors.textLarge,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "接入后即可聚合搜索网易云、QQ 与社区无损音源",
                    fontFamily = NamidaLexendFont,
                    fontSize = 12.sp,
                    color = colors.textSmall,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(12.dp))
                NamidaChip(
                    text = "前往配置音乐源引擎",
                    selected = true,
                    colors = colors,
                    onClick = onOpenMusicOnlineSettings,
                )
            }
        }
    } else {
        item(key = "nsearch_empty") {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 44.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "未找到「$query」相关结果",
                    fontFamily = NamidaLexendFont,
                    fontSize = 14.sp,
                    color = colors.textSmall,
                )
            }
        }
    }
}
