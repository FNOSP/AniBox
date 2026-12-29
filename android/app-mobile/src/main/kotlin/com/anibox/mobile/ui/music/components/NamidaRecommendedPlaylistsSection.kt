package com.anibox.mobile.ui.music.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicPlaylist
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable

/**
 * 参照网易云音乐设计的首页「歌单推荐」横滑大封面区块：
 * - 分区头含「歌单推荐」与「换一批」快捷切换按钮；
 * - 固定等宽等高玻璃方卡（`128dp × 184dp`），封面右上角展示半透明玻璃播放量角标，右下角提供一键快播；
 * - 底部固定双行标题高度，整排卡片严格齐平。
 */
@Composable
fun NamidaRecommendedPlaylistsSection(
    playlists: List<MusicPlaylist>,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onQuickPlayPlaylist: (MusicPlaylist) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (playlists.isEmpty()) return
    val pageSize = 8
    val totalPages = ((playlists.size + pageSize - 1) / pageSize).coerceAtLeast(1)
    var pageIdx by remember(playlists) { mutableIntStateOf(0) }
    val shown = remember(playlists, pageIdx) {
        val start = (pageIdx % totalPages) * pageSize
        val slice = playlists.drop(start).take(pageSize)
        if (slice.size < 4 && playlists.size >= 4) playlists.take(pageSize) else slice
    }

    Column(modifier = modifier.fillMaxWidth()) {
        NamidaSectionHeader(
            title = "歌单推荐",
            icon = Icons.Rounded.QueueMusic,
            colors = colors,
            trailing = if (totalPages > 1) {
                {
                    NamidaChip(
                        text = "换一批",
                        leadingIcon = Icons.Rounded.Refresh,
                        selected = false,
                        colors = colors,
                        onClick = { pageIdx = (pageIdx + 1) % totalPages },
                    )
                }
            } else null,
        )

        AnimatedContent(
            targetState = pageIdx to shown,
            transitionSpec = {
                (fadeIn(tween(220)) + slideInHorizontally(tween(240)) { it / 10 }) togetherWith
                    (fadeOut(tween(160)) + slideOutHorizontally(tween(180)) { -it / 10 })
            },
            label = "recPlaylistPageSwitch",
        ) { (curPage, list) ->
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(list, key = { "recpl_${curPage}_${it.guid}" }) { pl ->
                    NeteaseStylePlaylistCard(
                        playlist = pl,
                        repository = repository,
                        colors = colors,
                        onClick = { onOpenPlaylist(pl) },
                        onQuickPlay = { onQuickPlayPlaylist(pl) },
                    )
                }
            }
        }
    }
}

@Composable
private fun NeteaseStylePlaylistCard(
    playlist: MusicPlaylist,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
    onQuickPlay: () -> Unit,
) {
    val cardShape = RoundedCornerShape(13.dp)
    Column(
        modifier = Modifier
            .width(128.dp)
            .yumaClickable(pressedScale = 0.96f, onClick = onClick)
            .clip(cardShape)
            .background(colors.cardElevated)
            .border(0.8.dp, colors.glassBorder, cardShape),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = playlist.coverUrl.ifBlank { playlist.coverId },
                sizePx = 360,
                shape = RoundedCornerShape(topStart = 13.dp, topEnd = 13.dp),
                bleedCropScale = 1.02f,
                accentFallback = colors.accent.copy(alpha = 0.35f),
                modifier = Modifier.fillMaxSize(),
            )
            if (playlist.description.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.44f))
                        .padding(horizontal = 6.dp, vertical = 2.5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(11.dp),
                    )
                    Text(
                        text = playlist.description,
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 10.sp,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(7.dp)
                    .size(28.dp)
                    .yumaClickable(pressedScale = 0.86f, onClick = onQuickPlay)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.88f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放歌单",
                    tint = colors.primary,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        // 严格固定底部两行文字区高度，保证整排歌单推荐卡片完全等高齐平
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 8.dp, vertical = 7.dp),
            contentAlignment = Alignment.TopStart,
        ) {
            Text(
                text = playlist.name,
                fontFamily = NamidaLexendFont,
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                lineHeight = 16.5.sp,
                color = colors.textLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
