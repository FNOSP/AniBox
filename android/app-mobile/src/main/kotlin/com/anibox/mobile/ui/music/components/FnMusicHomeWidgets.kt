package com.anibox.mobile.ui.music.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.AccessTimeFilled
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.music.data.LocalMusicPlaylistStore
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.yumaClickable

/**
 * 飞牛音乐官方品牌高亮色与主页深浅画布色板（取自 `FN_Music_1.1.3` 真机实测与 APK 拆包资源）。
 */
object FnMusicHomePalette {
    val BrandRed = Color(0xFFF62C55)
    val DarkPageBg = Color(0xFF1E1E20)
    val DarkPlaceholderCard = Color(0xFF2B2B2E)
    val LightPlaceholderCard = Color(0xFFE7ECF3)
    val DarkPlaceholderIcon = Color(0xFF7D7E84)
    val LightPlaceholderIcon = Color(0xFF9AA4B2)
}

/**
 * 复刻飞牛音乐 `shaders/music_home_soft_gradient.frag` 顶部三点柔光渐变氛围层：
 * - 暗色模式下使用飞牛原版深炭底 `#1E1E20` + 顶部极克制的暖红/柔紫/微蓝三团柔光；
 * - 浅色模式下保持透明并叠一层微弱柔光，自然透出全站浅蓝玻璃背景。
 */
@Composable
fun FnHomeSoftGradientBackdrop(
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (isDark) FnMusicHomePalette.DarkPageBg else Color.Transparent)
            .drawBehind {
                val shortest = minOf(size.width, size.height)
                if (shortest <= 0f) return@drawBehind
                val blobA = if (isDark) Color(0x1CF62C55) else Color(0x105B8DEF)
                val blobB = if (isDark) Color(0x143B6AF5) else Color(0x0E7C9CF5)
                val blobC = if (isDark) Color(0x12FF7B3D) else Color(0x0B60A5FA)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(blobA, Color.Transparent),
                        center = Offset(size.width * 0.18f, size.height * 0.08f),
                        radius = shortest * 0.72f,
                    ),
                    radius = shortest * 0.72f,
                    center = Offset(size.width * 0.18f, size.height * 0.08f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(blobB, Color.Transparent),
                        center = Offset(size.width * 0.85f, size.height * 0.12f),
                        radius = shortest * 0.68f,
                    ),
                    radius = shortest * 0.68f,
                    center = Offset(size.width * 0.85f, size.height * 0.12f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(blobC, Color.Transparent),
                        center = Offset(size.width * 0.50f, size.height * 0.24f),
                        radius = shortest * 0.60f,
                    ),
                    radius = shortest * 0.60f,
                    center = Offset(size.width * 0.50f, size.height * 0.24f),
                )
            },
    )
}

/**
 * 1:1 复刻飞牛音乐主页顶部横向滚动特色竖卡行（实测原图尺寸 `133dp x 162dp`，圆角 `18dp`，间距 `12dp`）：
 * 1. 「漫游」：真实曲库专辑封面 3x3 微斜拼贴墙 + 左下电波图标与标题
 * 2. 「收藏」：复刻 `home_music_favorite_bg.webp` 炽热橙红-暖黄流光 + 居中磨砂白心
 * 3. 「最近播放」：复刻 `home_music_recent_bg.webp` 森林翡翠流光 + 居中磨砂白时钟
 * 4. 「随机播放」：复刻 `home_music_shuffle_bg.png` + `home_music_shuffle.png` 半露黑胶封面
 * 5. 「全部歌曲」：复刻 `home_music_download_bg.webp` 质感银灰流光 + 居中磨砂白音符圆盘
 */
@Composable
fun FnHomeFeatureCardsRow(
    repository: MusicRepository,
    roamCovers: List<String>,
    onStartRoam: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenRecent: () -> Unit,
    onShuffleAll: () -> Unit,
    onOpenAllTracks: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardWidth = 133.dp
    val cardHeight = 162.dp
    val cardShape = RoundedCornerShape(18.dp)

    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        item(key = "fn_feature_roam") {
            FnRoamFeatureCard(
                repository = repository,
                covers = roamCovers,
                width = cardWidth,
                height = cardHeight,
                shape = cardShape,
                onClick = onStartRoam,
            )
        }
        item(key = "fn_feature_favorite") {
            FnFluidFeatureCard(
                label = "收藏",
                icon = Icons.Rounded.Favorite,
                baseColor = Color(0xFFFF561B),
                glowTopRight = Color(0xFFFFD036),
                glowBottomLeft = Color(0xFFFF2F56),
                width = cardWidth,
                height = cardHeight,
                shape = cardShape,
                onClick = onOpenFavorites,
            )
        }
        item(key = "fn_feature_recent") {
            FnFluidFeatureCard(
                label = "最近播放",
                icon = Icons.Rounded.AccessTimeFilled,
                baseColor = Color(0xFF1A4F33),
                glowTopRight = Color(0xFF28CF70),
                glowBottomLeft = Color(0xFF113322),
                width = cardWidth,
                height = cardHeight,
                shape = cardShape,
                onClick = onOpenRecent,
            )
        }
        item(key = "fn_feature_shuffle") {
            FnShuffleFeatureCard(
                width = cardWidth,
                height = cardHeight,
                shape = cardShape,
                onClick = onShuffleAll,
            )
        }
        item(key = "fn_feature_all_tracks") {
            FnFluidFeatureCard(
                label = "全部歌曲",
                icon = Icons.Rounded.MusicNote,
                baseColor = Color(0xFF83878E),
                glowTopRight = Color(0xFFC8CCD2),
                glowBottomLeft = Color(0xFF64686F),
                width = cardWidth,
                height = cardHeight,
                shape = cardShape,
                onClick = onOpenAllTracks,
            )
        }
    }
}

@Composable
private fun FnRoamFeatureCard(
    repository: MusicRepository,
    covers: List<String>,
    width: Dp,
    height: Dp,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    val cleanCovers = remember(covers) {
        covers.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(9)
    }
    val drift = rememberInfiniteTransition(label = "fn_roam_mosaic_drift")
    val driftOffset by drift.animateFloat(
        initialValue = -6f,
        targetValue = 6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "fn_roam_drift_y",
    )

    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .yumaClickable(pressedScale = 0.95f, onClick = onClick)
            .clip(shape)
            .background(Color(0xFF16181E)),
    ) {
        if (cleanCovers.size >= 2) {
            val tiles = remember(cleanCovers) {
                List(9) { idx -> cleanCovers[idx % cleanCovers.size] }
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        rotationZ = -9.5f
                        scaleX = 1.38f
                        scaleY = 1.38f
                        translationY = driftOffset
                    },
            ) {
                for (row in 0 until 3) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        for (col in 0 until 3) {
                            YumaCoverImage(
                                repository = repository,
                                coverIdOrUrl = tiles[row * 3 + col],
                                sizePx = 180,
                                shape = RoundedCornerShape(3.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize(),
                            )
                        }
                    }
                }
            }
        } else {
            // 复刻 home_music_roam_fallback.png 橙红 + 冰蓝流体光影背景
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        drawRect(Color(0xFFD93B16))
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color(0xFFFF8F3F), Color.Transparent),
                                center = Offset(size.width * 0.25f, size.height * 0.20f),
                                radius = size.maxDimension * 0.72f,
                            ),
                            radius = size.maxDimension * 0.72f,
                            center = Offset(size.width * 0.25f, size.height * 0.20f),
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color(0xFFC7DFEE), Color.Transparent),
                                center = Offset(size.width * 0.14f, size.height * 0.88f),
                                radius = size.maxDimension * 0.56f,
                            ),
                            radius = size.maxDimension * 0.56f,
                            center = Offset(size.width * 0.14f, size.height * 0.88f),
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color(0xCC121418), Color.Transparent),
                                center = Offset(size.width * 0.42f, size.height * 0.74f),
                                radius = size.maxDimension * 0.34f,
                            ),
                            radius = size.maxDimension * 0.34f,
                            center = Offset(size.width * 0.42f, size.height * 0.74f),
                        )
                    },
            )
        }

        // 底部柔和暗色渐变遮罩（对齐官方 shade + bottomBlur）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.08f),
                        0.52f to Color.Black.copy(alpha = 0.18f),
                        1.0f to Color.Black.copy(alpha = 0.72f),
                    ),
                ),
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 13.dp, vertical = 13.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Sensors,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(19.dp),
            )
            Text(
                text = "漫游",
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun FnFluidFeatureCard(
    label: String,
    icon: ImageVector,
    baseColor: Color,
    glowTopRight: Color,
    glowBottomLeft: Color,
    width: Dp,
    height: Dp,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .yumaClickable(pressedScale = 0.95f, onClick = onClick)
            .clip(shape)
            .drawBehind {
                drawRect(baseColor)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowTopRight, Color.Transparent),
                        center = Offset(size.width * 0.88f, size.height * 0.14f),
                        radius = size.maxDimension * 0.85f,
                    ),
                    radius = size.maxDimension * 0.85f,
                    center = Offset(size.width * 0.88f, size.height * 0.14f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowBottomLeft, Color.Transparent),
                        center = Offset(size.width * 0.18f, size.height * 0.88f),
                        radius = size.maxDimension * 0.78f,
                    ),
                    radius = size.maxDimension * 0.78f,
                    center = Offset(size.width * 0.18f, size.height * 0.88f),
                )
                drawRect(
                    brush = Brush.verticalGradient(
                        0.55f to Color.Transparent,
                        1.0f to Color.Black.copy(alpha = 0.16f),
                    ),
                )
            },
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.64f),
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = 14.dp)
                .size(52.dp),
        )
        Text(
            text = label,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 13.dp, vertical = 13.dp),
        )
    }
}

/**
 * 复刻飞牛 `home_music_shuffle_bg.png` + `home_music_shuffle.png`（暖藕粉底 + 半露黑胶渐变方盘插画）。
 */
@Composable
private fun FnShuffleFeatureCard(
    width: Dp,
    height: Dp,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .yumaClickable(pressedScale = 0.95f, onClick = onClick)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFFCBBDB6), Color(0xFFB5A49B)),
                ),
            ),
    ) {
        Canvas(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = 16.dp)
                .size(72.dp),
        ) {
            val discRadius = size.minDimension * 0.34f
            val discCenter = Offset(size.width * 0.70f, size.height * 0.52f)
            drawCircle(
                color = Color(0xFF1D1D20),
                radius = discRadius,
                center = discCenter,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.24f),
                radius = discRadius * 0.68f,
                center = discCenter,
                style = Stroke(width = 1.dp.toPx()),
            )
            drawCircle(
                color = Color(0xFFD9D5D2),
                radius = discRadius * 0.22f,
                center = discCenter,
            )

            val sleeveSize = size.minDimension * 0.70f
            val sleeveTopLeft = Offset(size.width * 0.08f, size.height * 0.16f)
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFFFF7A2F), Color(0xFFFF2F56), Color(0xFF8C62F6)),
                    start = sleeveTopLeft,
                    end = Offset(sleeveTopLeft.x + sleeveSize, sleeveTopLeft.y + sleeveSize),
                ),
                topLeft = sleeveTopLeft,
                size = Size(sleeveSize, sleeveSize),
                cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.55f to Color.Transparent,
                        1.0f to Color.Black.copy(alpha = 0.26f),
                    ),
                ),
        )
        Text(
            text = "随机播放",
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 13.dp, vertical = 13.dp),
        )
    }
}

/**
 * 1:1 复刻飞牛音乐分区标题行（`20sp Bold` 大字紧贴右侧小箭头 `>`）。
 */
@Composable
fun FnHomeSectionHeader(
    title: String,
    colors: NamidaColorScheme,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text = title,
            fontSize = 19.5.sp,
            fontWeight = FontWeight.Bold,
            color = colors.textLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onClick != null) {
            Spacer(modifier = Modifier.width(3.dp))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "查看全部",
                tint = colors.textLarge.copy(alpha = 0.78f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * 1:1 复刻飞牛音乐「最近添加专辑」方卡（无外框裸排文字 + 缺失封面时绘制飞牛极简空心唱片圆环）。
 */
@Composable
fun FnHomeAlbumCard(
    album: MusicAlbum,
    repository: MusicRepository,
    isDark: Boolean,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cardWidth: Dp = 142.dp,
) {
    val coverRef = album.coverId.ifBlank { album.coverUrl }
    val shape = RoundedCornerShape(14.dp)
    val subtitle = remember(album.artist, album.trackCount) {
        val artist = album.artist.trim()
        val countPart = if (album.trackCount > 0) "${album.trackCount} 首" else ""
        listOf(artist, countPart).filter { it.isNotBlank() }.joinToString("  ").ifBlank { "专辑" }
    }

    Column(
        modifier = modifier
            .width(cardWidth)
            .yumaClickable(pressedScale = 0.96f, onClick = onClick),
    ) {
        if (coverRef.isNotBlank()) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = coverRef,
                sizePx = 360,
                shape = shape,
                modifier = Modifier.size(cardWidth),
            )
        } else {
            FnAlbumEmptyDiscPlaceholder(
                isDark = isDark,
                shape = shape,
                modifier = Modifier.size(cardWidth),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = album.name.ifBlank { "未知专辑" },
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            fontSize = 12.sp,
            color = colors.textSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 1:1 复刻飞牛音乐「我的歌单」横滑方卡（裸排文字，置顶「我喜欢的」呈现红心渐变封面）。
 */
@Composable
fun FnHomePlaylistCard(
    playlist: MusicPlaylist,
    repository: MusicRepository,
    isDark: Boolean,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cardWidth: Dp = 142.dp,
) {
    val shape = RoundedCornerShape(14.dp)
    val isFav = playlist.guid == LocalMusicPlaylistStore.FAVORITES_GUID
    val coverRef = playlist.coverId.ifBlank { playlist.coverUrl }

    Column(
        modifier = modifier
            .width(cardWidth)
            .yumaClickable(pressedScale = 0.96f, onClick = onClick),
    ) {
        when {
            isFav -> {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(cardWidth)
                        .clip(shape)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFFFF6B35), Color(0xFFF62C55)),
                            ),
                        ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(46.dp),
                    )
                }
            }
            coverRef.isNotBlank() -> {
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = coverRef,
                    sizePx = 360,
                    shape = shape,
                    modifier = Modifier.size(cardWidth),
                )
            }
            playlist.preloadedTracks.isNotEmpty() -> {
                val trackCovers = playlist.preloadedTracks.mapNotNull { t ->
                    resolveTrackCoverForUi(t)?.takeIf { it.isNotBlank() }
                }
                if (trackCovers.isNotEmpty()) {
                    NamidaMultiArtworkGrid(
                        repository = repository,
                        coverIds = trackCovers,
                        size = cardWidth,
                        colors = colors,
                        cornerRadius = 14.dp,
                    )
                } else {
                    FnPlaylistEmptyPlaceholder(isDark = isDark, shape = shape, modifier = Modifier.size(cardWidth))
                }
            }
            else -> {
                FnPlaylistEmptyPlaceholder(isDark = isDark, shape = shape, modifier = Modifier.size(cardWidth))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = playlist.name.ifBlank { "未命名歌单" },
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = if (playlist.trackCount > 0) "${playlist.trackCount} 首" else "歌单",
            fontSize = 12.sp,
            color = colors.textSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FnAlbumEmptyDiscPlaceholder(
    isDark: Boolean,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
) {
    val bg = if (isDark) FnMusicHomePalette.DarkPlaceholderCard else FnMusicHomePalette.LightPlaceholderCard
    val ring = if (isDark) FnMusicHomePalette.DarkPlaceholderIcon else FnMusicHomePalette.LightPlaceholderIcon
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(shape)
            .background(bg),
    ) {
        Canvas(modifier = Modifier.size(54.dp)) {
            val stroke = 3.2.dp.toPx()
            val outerR = size.minDimension * 0.44f
            drawCircle(
                color = ring,
                radius = outerR,
                style = Stroke(width = stroke),
            )
            val innerArc = outerR * 0.56f
            drawArc(
                color = ring,
                startAngle = -55f,
                sweepAngle = 52f,
                useCenter = false,
                topLeft = Offset(center.x - innerArc, center.y - innerArc),
                size = Size(innerArc * 2f, innerArc * 2f),
                style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
            )
            drawArc(
                color = ring,
                startAngle = 125f,
                sweepAngle = 52f,
                useCenter = false,
                topLeft = Offset(center.x - innerArc, center.y - innerArc),
                size = Size(innerArc * 2f, innerArc * 2f),
                style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
private fun FnPlaylistEmptyPlaceholder(
    isDark: Boolean,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
) {
    val bg = if (isDark) FnMusicHomePalette.DarkPlaceholderCard else FnMusicHomePalette.LightPlaceholderCard
    val tint = if (isDark) FnMusicHomePalette.DarkPlaceholderIcon else FnMusicHomePalette.LightPlaceholderIcon
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(shape)
            .background(bg),
    ) {
        Icon(
            imageVector = Icons.Rounded.QueueMusic,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(40.dp),
        )
    }
}

/**
 * 1:1 复刻飞牛音乐 `music_home_paged_track_list_` 横滑多列 3 行分页歌曲列表：
 * - 每列排布 3 首曲目，每行固定 `60dp` 高；
 * - 单列占屏宽 `84%`（上限 `320dp`），自然露出右侧下一列暗示横滑；
 * - 左 `48dp` 圆角 `8dp` 封面（缺省展示飞牛中性灰底极简音符）+ 中间双行歌名/歌手 + 右侧 `⋯` 菜单。
 */
@Composable
fun FnHomePagedTracksRow(
    tracks: List<MusicTrack>,
    activeTrackGuid: String?,
    repository: MusicRepository,
    isDark: Boolean,
    colors: NamidaColorScheme,
    onPlayTrack: (MusicTrack) -> Unit,
    onOpenMenu: (MusicTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    val columns = remember(tracks) { tracks.take(15).chunked(3) }
    if (columns.isEmpty()) return

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columnWidth = (maxWidth * 0.84f).coerceIn(260.dp, 326.dp)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(columns, key = { col -> col.firstOrNull()?.guid ?: col.hashCode() }) { colTracks ->
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.width(columnWidth),
                ) {
                    colTracks.forEach { track ->
                        FnHomeCompactTrackRow(
                            track = track,
                            isActive = track.guid == activeTrackGuid,
                            repository = repository,
                            isDark = isDark,
                            colors = colors,
                            onClick = { onPlayTrack(track) },
                            onMoreClick = { onOpenMenu(track) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun FnHomeCompactTrackRow(
    track: MusicTrack,
    isActive: Boolean,
    repository: MusicRepository,
    isDark: Boolean,
    colors: NamidaColorScheme,
    onClick: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverRef = resolveTrackCoverForUi(track)
    val thumbShape = RoundedCornerShape(9.dp)
    val placeholderBg = if (isDark) FnMusicHomePalette.DarkPlaceholderCard else FnMusicHomePalette.LightPlaceholderCard
    val placeholderIcon = if (isDark) FnMusicHomePalette.DarkPlaceholderIcon else FnMusicHomePalette.LightPlaceholderIcon

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(thumbShape)
                .background(placeholderBg),
        ) {
            if (!coverRef.isNullOrBlank()) {
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = coverRef,
                    sizePx = 160,
                    shape = thumbShape,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = placeholderIcon,
                    modifier = Modifier.size(22.dp),
                )
            }
            if (isActive) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.42f)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = FnMusicHomePalette.BrandRed,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.displayTitle,
                fontSize = 15.sp,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isActive) FnMusicHomePalette.BrandRed else colors.textLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = track.displayArtist,
                fontSize = 12.5.sp,
                color = colors.textSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onMoreClick),
        ) {
            Icon(
                imageVector = Icons.Rounded.MoreHoriz,
                contentDescription = "更多操作",
                tint = colors.textSmall,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
