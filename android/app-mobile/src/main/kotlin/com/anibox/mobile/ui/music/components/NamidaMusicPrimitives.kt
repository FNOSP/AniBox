package com.anibox.mobile.ui.music.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaDimens
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable

/**
 * 1:1 复刻 Namida `_HorizontalList` 分区标题行（左侧语义图标 + `17sp Bold LexendDeca` + 可选右侧 `>` 箭头或副操作）。
 */
@Composable
fun NamidaSectionHeader(
    title: String,
    icon: ImageVector,
    colors: NamidaColorScheme,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.iconTinted,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontFamily = NamidaLexendFont,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                color = colors.textLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontFamily = NamidaLexendFont,
                    fontSize = 11.sp,
                    color = colors.textSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            trailing()
        } else if (onClick != null) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = colors.icon.copy(alpha = 0.72f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * 1:1 复刻 Namida `home_page.dart` 中的 `_HomePageChip`（`borderRadius: 8dp`，选中态 `primary 63%` + 94% 白色字，未选中态 `colors.card`）。
 */
@Composable
fun NamidaChip(
    text: String,
    selected: Boolean,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
) {
    val bg by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.card,
        animationSpec = tween(220),
        label = "namidaChipBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) colors.onPrimary else colors.textMedium,
        animationSpec = tween(220),
        label = "namidaChipFg",
    )
    val chipShape = RoundedCornerShape(NamidaDimens.ChipRadius)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = modifier
            .yumaClickable(pressedScale = 0.95f, onClick = onClick)
            .clip(chipShape)
            .background(bg)
            .border(
                width = 0.8.dp,
                color = if (selected) colors.primary.copy(alpha = 0.55f) else colors.glassBorder,
                shape = chipShape,
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = text,
            fontFamily = NamidaLexendFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * 1:1 复刻 Namida `NamidaBlurryContainer`（封面右上角/右下角半透明磨砂角标）。
 */
@Composable
fun NamidaBlurryBadge(
    text: String,
    colors: NamidaColorScheme,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 6.dp,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(
                if (colors.isDark) Color(0xCC18171C) else Color(0xD8F2F0F7),
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            fontFamily = NamidaLexendFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 10.sp,
            color = if (colors.isDark) Color.White.copy(alpha = 0.88f) else Color(0xFF282633),
            maxLines = 1,
        )
    }
}

/**
 * 1:1 复刻 Namida `MultiArtworkContainer`（歌单/分类自动 2×2 四宫格无缝封面拼图，不足 4 张时优雅回退单张大封面）。
 */
@Composable
fun NamidaMultiArtworkGrid(
    repository: MusicRepository,
    coverIds: List<String>,
    size: Dp,
    colors: NamidaColorScheme,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
) {
    val clean = remember(coverIds) { coverIds.filter { it.isNotBlank() }.distinct().take(4) }
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(colors.cardElevated),
    ) {
        if (clean.size >= 4) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    YumaCoverImage(
                        repository = repository,
                        coverIdOrUrl = clean[0],
                        sizePx = 180,
                        shape = RoundedCornerShape(0.dp),
                        accentFallback = colors.accent.copy(alpha = 0.35f),
                        modifier = Modifier.weight(1f).fillMaxSize(),
                    )
                    YumaCoverImage(
                        repository = repository,
                        coverIdOrUrl = clean[1],
                        sizePx = 180,
                        shape = RoundedCornerShape(0.dp),
                        accentFallback = colors.secondary.copy(alpha = 0.35f),
                        modifier = Modifier.weight(1f).fillMaxSize(),
                    )
                }
                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    YumaCoverImage(
                        repository = repository,
                        coverIdOrUrl = clean[2],
                        sizePx = 180,
                        shape = RoundedCornerShape(0.dp),
                        accentFallback = colors.primary.copy(alpha = 0.35f),
                        modifier = Modifier.weight(1f).fillMaxSize(),
                    )
                    YumaCoverImage(
                        repository = repository,
                        coverIdOrUrl = clean[3],
                        sizePx = 180,
                        shape = RoundedCornerShape(0.dp),
                        accentFallback = colors.accent.copy(alpha = 0.45f),
                        modifier = Modifier.weight(1f).fillMaxSize(),
                    )
                }
            }
        } else if (clean.isNotEmpty()) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = clean.first(),
                sizePx = 300,
                shape = shape,
                accentFallback = colors.accent.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = colors.primary.copy(alpha = 0.65f),
                    modifier = Modifier.size(size * 0.42f),
                )
            }
        }
    }
}

/**
 * 1:1 复刻 Namida `track_tile.dart` + `collection_light_2.webp` / `collection_dark_2.webp`：
 * - `52dp` 圆角缩略图 + 三行元信息（歌名 / 歌手 / 专辑或年份）
 * - 右侧纵向组合：`时长` + `爱心图标` + `⋮` 更多菜单（在线源额外提供存盘至 NAS 按钮）
 * - 当前播放项使用 Namida 标志性主色渐变高亮背景 + 白色文字与动态频谱指示
 */
@Composable
fun NamidaTrackTile(
    track: MusicTrack,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trackNumber: Int? = null,
    trailingBadge: String? = null,
    onToggleFavorite: (() -> Unit)? = null,
    onSaveToNas: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
) {
    val tileShape = RoundedCornerShape(12.dp)
    val bgBrush = if (isActive) {
        Brush.horizontalGradient(
            listOf(
                colors.primary.copy(alpha = if (colors.isDark) 0.56f else 0.78f),
                colors.accent.copy(alpha = if (colors.isDark) 0.34f else 0.52f),
            ),
        )
    } else {
        Brush.horizontalGradient(listOf(colors.card.copy(alpha = 0.88f), colors.card.copy(alpha = 0.88f)))
    }
    val titleColor = if (isActive) Color.White else colors.textLarge
    val subColor = if (isActive) Color.White.copy(alpha = 0.82f) else colors.textSmall

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.5.dp)
            .yumaClickable(pressedScale = 0.985f, onClick = onClick)
            .clip(tileShape)
            .background(bgBrush, tileShape)
            .border(0.8.dp, if (isActive) colors.primary.copy(alpha = 0.45f) else colors.glassBorder, tileShape)
            .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
    ) {
        Box(
            modifier = Modifier.size(NamidaDimens.TrackThumbSize),
            contentAlignment = Alignment.Center,
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                    track.coverUrl.ifBlank { track.coverId }
                } else {
                    track.coverId.ifBlank { track.coverUrl }
                },
                sizePx = 200,
                shape = RoundedCornerShape(9.dp),
                accentFallback = colors.accent.copy(alpha = 0.35f),
                modifier = Modifier.fillMaxSize(),
            )
            if (isActive) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color.Black.copy(alpha = 0.42f)),
                    contentAlignment = Alignment.Center,
                ) {
                    YumaPlayingWaveIndicator(isPlaying = isPlaying, color = Color.White)
                }
            } else if (trackNumber != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .clip(RoundedCornerShape(topStart = 5.dp, bottomEnd = 9.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = trackNumber.toString(),
                        fontFamily = NamidaLexendFont,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = track.displayTitle,
                    fontFamily = NamidaLexendFont,
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                    fontSize = 14.5.sp,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (track.source == MusicTrackSource.ONLINE_SERVER) {
                    val platformLabel = when (track.onlineSourcePlatform.trim().lowercase()) {
                        "netease", "wy" -> "网易云"
                        "tencent", "qq", "tx" -> "QQ音乐"
                        "kugou", "kg" -> "酷狗"
                        "kuwo", "kw" -> "酷我"
                        "migu", "mg" -> "咪咕"
                        else -> "在线"
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(
                                if (isActive) Color.White.copy(alpha = 0.22f) else colors.primary.copy(alpha = 0.14f),
                            )
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = platformLabel,
                            fontFamily = NamidaLexendFont,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isActive) Color.White else colors.primary,
                        )
                    }
                } else if (track.isLossless) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(
                                if (isActive) Color.White.copy(alpha = 0.20f) else colors.onSurface.copy(alpha = 0.08f),
                            )
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "无损",
                            fontFamily = NamidaLexendFont,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = subColor,
                        )
                    }
                }
            }
            if (track.displayArtist.isNotBlank()) {
                Text(
                    text = track.displayArtist,
                    fontFamily = NamidaLexendFont,
                    fontSize = 12.sp,
                    color = subColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val thirdLine = buildString {
                if (track.album.isNotBlank()) append(track.album)
                if (track.year.isNotBlank()) {
                    if (isNotEmpty()) append("  ")
                    append(track.year)
                }
            }
            if (thirdLine.isNotBlank()) {
                Text(
                    text = thirdLine,
                    fontFamily = NamidaLexendFont,
                    fontSize = 11.sp,
                    color = subColor.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.width(6.dp))

        // 右侧纵向：时长 + 爱心（1:1 复刻 collection_light_2.webp & track_tile.dart）
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (track.durationMs > 0L) {
                Text(
                    text = formatMusicDuration(track.durationMs),
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    color = subColor,
                )
            }
            if (onSaveToNas != null && track.source == MusicTrackSource.ONLINE_SERVER) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onSaveToNas,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = "存至 NAS 曲库",
                        tint = if (isActive) Color.White else colors.primary,
                        modifier = Modifier.size(17.dp),
                    )
                }
            } else if (onToggleFavorite != null) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onToggleFavorite,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "收藏",
                        tint = when {
                            isActive -> Color.White
                            track.isFavorite -> colors.primary
                            else -> colors.icon.copy(alpha = 0.50f)
                        },
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }

        if (!trailingBadge.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (isActive) Color.White.copy(alpha = 0.22f) else colors.scaffold)
                    .padding(horizontal = 7.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = trailingBadge,
                    fontFamily = NamidaLexendFont,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = titleColor,
                )
            }
        }

        if (onMoreClick != null) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .yumaClickable(pressedScale = 0.85f, onClick = onMoreClick)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多操作",
                    tint = if (isActive) Color.White.copy(alpha = 0.85f) else colors.icon.copy(alpha = 0.65f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * 1:1 复刻 Namida `album_card.dart`（`12dp` 圆角投影卡片、封面右上角磨砂角标、右下角 `8dp` 圆角快捷播放按钮、下方左对齐标题/歌手/曲目数）。
 */
@Composable
fun NamidaAlbumCard(
    album: MusicAlbum,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
    onQuickPlay: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(NamidaDimens.AlbumCardRadius)
    Column(
        modifier = modifier
            .shadow(
                elevation = if (colors.isDark) 4.dp else 6.dp,
                shape = cardShape,
                ambientColor = colors.shadow.copy(alpha = 0.16f),
                spotColor = colors.shadow.copy(alpha = 0.16f),
            )
            .yumaClickable(pressedScale = 0.96f, onClick = onClick)
            .clip(cardShape)
            .background(colors.card, cardShape)
            .border(0.8.dp, colors.glassBorder, cardShape),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = album.coverId,
                sizePx = 360,
                shape = RoundedCornerShape(topStart = NamidaDimens.AlbumCardRadius, topEnd = NamidaDimens.AlbumCardRadius),
                accentFallback = colors.accent.copy(alpha = 0.35f),
                modifier = Modifier.fillMaxSize(),
            )
            if (album.year.isNotBlank()) {
                NamidaBlurryBadge(
                    text = album.year,
                    colors = colors,
                    cornerRadius = 6.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
            }
            if (onQuickPlay != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(7.dp)
                        .size(30.dp)
                        .yumaClickable(pressedScale = 0.88f, onClick = onQuickPlay)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.cardElevated.copy(alpha = 0.92f))
                        .border(0.6.dp, colors.onSurface.copy(alpha = 0.10f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "快速播放",
                        tint = colors.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        // 严格固定底部文字区高度（66dp），杜绝无歌手名时专辑卡片高度参差不齐
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(66.dp)
                .padding(horizontal = 9.dp, vertical = 8.dp),
        ) {
            Text(
                text = album.name,
                fontFamily = NamidaLexendFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.5.sp,
                color = colors.textLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = album.artist.ifBlank { "未知艺术家" },
                fontFamily = NamidaLexendFont,
                fontSize = 11.5.sp,
                color = colors.textSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (album.trackCount > 0) "${album.trackCount} 首曲目" else "",
                fontFamily = NamidaLexendFont,
                fontSize = 11.sp,
                color = colors.textSmall.copy(alpha = 0.82f),
                maxLines = 1,
            )
        }
    }
}
