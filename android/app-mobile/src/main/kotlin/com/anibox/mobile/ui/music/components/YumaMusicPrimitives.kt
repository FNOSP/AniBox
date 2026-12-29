package com.anibox.mobile.ui.music.components

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicCoverCache
import com.anibox.mobile.music.data.MusicCoverPalette
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaMusicColorScheme
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.YumaSegmentPosition
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.music.theme.yumaGlassCard
import com.anibox.mobile.ui.music.theme.yumaSegmentShape
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * 对应 YumaPlayer 默认 `PIXEL_SNOW` 极简像素雪微粒子背景（见 `main_screen.png`）。
 */
@Composable
fun YumaAmbientPixelSnow(
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val particles = remember {
        val rng = Random(2026)
        List(32) {
            FloatArray(5).apply {
                this[0] = rng.nextFloat() // x
                this[1] = rng.nextFloat() // y
                this[2] = 2.2f + rng.nextFloat() * 2.6f // size dp
                this[3] = 0.012f + rng.nextFloat() * 0.022f // fall speed
                this[4] = 0.14f + rng.nextFloat() * 0.24f // alpha
            }
        }
    }
    var frameTick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                for (p in particles) {
                    p[1] = (p[1] + p[3] * dt) % 1f
                }
                frameTick++
            }
        }
    }
    val dotColor = if (isDark) Color.White else Color(0xFF2B2E3A)
    Canvas(modifier = modifier.fillMaxSize()) {
        @Suppress("UNUSED_EXPRESSION")
        frameTick
        for (p in particles) {
            val sz = p[2].dp.toPx()
            drawRect(
                color = dotColor.copy(alpha = p[4]),
                topLeft = Offset(p[0] * size.width, p[1] * size.height),
                size = Size(sz, sz),
            )
        }
    }
}

/**
 * 飞牛音乐/在线源封面组件（自动携带飞牛 `music-token` Cookie + LRU 缓存 + 调色板回调）。
 */
@Composable
fun YumaCoverImage(
    repository: MusicRepository,
    coverIdOrUrl: String?,
    modifier: Modifier = Modifier,
    sizePx: Int = 500,
    shape: Shape = RoundedCornerShape(YumaDimens.RadiusM),
    contentScale: ContentScale = ContentScale.Crop,
    bleedCropScale: Float = 1.0f,
    accentFallback: Color = Color(0xFF24242C),
    onPaletteExtracted: ((MusicCoverPalette) -> Unit)? = null,
) {
    val clean = coverIdOrUrl?.trim().orEmpty()
    val serverKey = repository.currentSession()?.normalizedServer.orEmpty()
    val cacheKey = if (clean.isNotEmpty()) "$serverKey|$clean|$sizePx" else ""
    var bitmap by remember(cacheKey) {
        mutableStateOf<Bitmap?>(if (cacheKey.isNotEmpty()) MusicCoverCache.getBitmap(cacheKey) else null)
    }

    LaunchedEffect(cacheKey) {
        if (clean.isEmpty()) {
            bitmap = null
            return@LaunchedEffect
        }
        val (bmp, pal) = repository.loadCoverBitmap(clean, sizePx = sizePx)
        bitmap = bmp
        if (bmp != null) onPaletteExtracted?.invoke(pal)
    }

    // 图片加载成功后绝不在底图画亮色背景，避免 Skia 圆角抗锯齿渗出四周白边
    Box(
        modifier = modifier
            .clip(shape)
            .then(
                if (bitmap == null) {
                    Modifier.background(
                        Brush.linearGradient(
                            listOf(
                                accentFallback.copy(alpha = 0.85f),
                                lerp(accentFallback, Color.Black, 0.45f),
                            ),
                        ),
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(targetState = bitmap, animationSpec = tween(220), label = "yumaCoverFade") { bmp ->
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = contentScale,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (bleedCropScale > 1.001f) {
                                Modifier.graphicsLayer {
                                    scaleX = bleedCropScale
                                    scaleY = bleedCropScale
                                }
                            } else {
                                Modifier
                            },
                        ),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.36f),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
    }
}

/**
 * 对应 YumaPlayer `HomeSectionHeader.kt`（ndot 点阵标题 + 可选副标签与右箭头）。
 */
@Composable
fun YumaSectionHeader(
    title: String,
    colors: YumaMusicColorScheme,
    modifier: Modifier = Modifier,
    label: String? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.yumaClickable(onClick = onClick) else Modifier)
            .padding(horizontal = YumaDimens.ScreenHorizontalPadding, vertical = 10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            if (!label.isNullOrBlank()) {
                Text(
                    text = label,
                    fontFamily = YumaPoppinsFont,
                    fontSize = 12.sp,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = title,
                fontFamily = YumaDotMatrixFont,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                lineHeight = 28.sp,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onClick != null) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = colors.textPrimary.copy(alpha = 0.72f),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * 对应 YumaPlayer `PlayingIndicator.kt`：当前播放曲目上的三柱动态频谱波形。
 */
@Composable
fun YumaPlayingWaveIndicator(
    isPlaying: Boolean,
    color: Color = Color.White,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "yumaWave")
    val p1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(420, easing = LinearEasing), RepeatMode.Reverse),
        label = "w1",
    )
    val p2 by transition.animateFloat(
        initialValue = 0.9f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(tween(340, easing = LinearEasing), RepeatMode.Reverse),
        label = "w2",
    )
    val p3 by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(500, easing = LinearEasing), RepeatMode.Reverse),
        label = "w3",
    )
    Row(
        modifier = modifier.height(16.dp),
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        val h = if (isPlaying) listOf(p1, p2, p3) else listOf(0.35f, 0.55f, 0.35f)
        h.forEach { frac ->
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((16f * frac).dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(color),
            )
        }
    }
}

/**
 * 对应 YumaPlayer `YumaTrackRow.kt`（54dp 封面、70dp 最小行高、Flat/Segmented 双样式）。
 */
@Composable
fun YumaTrackRow(
    track: MusicTrack,
    repository: MusicRepository,
    colors: YumaMusicColorScheme,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    segmented: Boolean = false,
    segmentPosition: YumaSegmentPosition = YumaSegmentPosition.Single,
    trackIndex: Int? = null,
    onToggleFavorite: (() -> Unit)? = null,
    onSaveToNas: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
) {
    val shape = if (segmented) yumaSegmentShape(segmentPosition) else RoundedCornerShape(14.dp)
    val activeBg = if (isActive) colors.primary.copy(alpha = if (colors.isDark) 0.16f else 0.12f) else Color.Transparent

    val containerModifier = if (segmented) {
        modifier
            .fillMaxWidth()
            .yumaClickable(pressedScale = 0.97f, onClick = onClick)
            .yumaGlassCard(
                colors = colors,
                shape = shape,
                position = segmentPosition,
                backgroundColor = if (isActive) colors.primary.copy(alpha = 0.18f) else colors.glassBackground,
            )
            .heightIn(min = YumaDimens.TrackRowMinHeight)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    } else {
        modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .yumaClickable(pressedScale = 0.97f, onClick = onClick)
            .clip(shape)
            .background(activeBg, shape)
            .heightIn(min = YumaDimens.TrackRowMinHeight)
            .padding(horizontal = 8.dp, vertical = 8.dp)
    }

    Row(
        modifier = containerModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (trackIndex != null) {
            Box(
                modifier = Modifier.width(26.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isActive) {
                    YumaPlayingWaveIndicator(isPlaying = isPlaying, color = colors.primary)
                } else {
                    Text(
                        text = trackIndex.toString(),
                        fontFamily = YumaDotMatrixFont,
                        fontSize = 13.sp,
                        color = colors.textSecondary,
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
        }

        Box(
            modifier = Modifier
                .size(YumaDimens.TrackThumbnailSize)
                .border(
                    width = YumaDimens.CoverBorderThickness,
                    color = Color.White.copy(alpha = YumaDimens.CoverBorderAlpha),
                    shape = RoundedCornerShape(12.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = track.coverId.ifBlank { track.coverUrl },
                sizePx = 220,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxSize(),
            )
            if (isActive && trackIndex == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.48f)),
                    contentAlignment = Alignment.Center,
                ) {
                    YumaPlayingWaveIndicator(isPlaying = isPlaying, color = Color.White)
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = track.displayTitle,
                    fontFamily = YumaPoppinsFont,
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 15.sp,
                    color = if (isActive) colors.primary else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (track.source == MusicTrackSource.ONLINE_SERVER) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.primary.copy(alpha = 0.18f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = track.onlineSourcePlatform.takeIf { it.isNotBlank() }?.uppercase() ?: "在线",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                    }
                } else if (track.isLossless) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.White.copy(alpha = if (colors.isDark) 0.10f else 0.08f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "SQ",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            val subText = buildString {
                append(track.displayArtist)
                if (track.durationMs > 0L) {
                    append("  ")
                    append(formatMusicDuration(track.durationMs))
                }
            }
            Text(
                text = subText,
                fontFamily = YumaPoppinsFont,
                fontSize = 12.sp,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (onToggleFavorite != null && track.source == MusicTrackSource.FN_NAS) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .yumaClickable(pressedScale = 0.85f, onClick = onToggleFavorite)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "收藏",
                    tint = if (track.isFavorite) colors.primary else colors.textSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
        if (onSaveToNas != null && track.source == MusicTrackSource.ONLINE_SERVER) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .yumaClickable(pressedScale = 0.85f, onClick = onSaveToNas)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = "存至 NAS 曲库",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
        if (onMoreClick != null) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .yumaClickable(pressedScale = 0.85f, onClick = onMoreClick)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

private class StardustParticle(
    var normX: Float,
    var normY: Float,
    val vx: Float,
    val vy: Float,
    val radiusScale: Float,
    val alpha: Float,
    var phase: Float,
    val twinkleSpeed: Float,
)

/**
 * 1:1 复刻 YumaPlayer `PlayerProgressSlider.kt` 的星尘流体粒子进度条（见 `fullplayer.png`）：
 * - 48 颗漂浮闪烁星尘粒子、10dp→15dp 按压弹性膨胀、主色渐变胶囊 + 末端白光头 + 点阵时间读数。
 */
@Composable
fun YumaStardustSeekBar(
    positionMs: Long,
    durationMs: Long,
    accentColor: Color,
    isPlaying: Boolean,
    codecBadge: String,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var isDragging by remember { mutableStateOf(false) }
    var isPressed by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val safeDuration = durationMs.coerceAtLeast(1L)
    val liveFraction = (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val displayFraction = if (isDragging) dragFraction else liveFraction
    val displayPosMs = if (isDragging) (dragFraction * safeDuration).toLong() else positionMs

    val isInteracting = isPressed || isDragging
    val trackHeight by animateDpAsState(
        targetValue = if (isInteracting) 15.dp else 10.dp,
        animationSpec = tween(250),
        label = "stardustTrackH",
    )

    val particles = remember {
        val rng = Random(42)
        val twoPi = (2.0 * PI).toFloat()
        List(48) {
            StardustParticle(
                normX = rng.nextFloat(),
                normY = rng.nextFloat(),
                vx = (rng.nextFloat() - 0.5f) * 0.08f,
                vy = (rng.nextFloat() - 0.5f) * 0.22f,
                radiusScale = 0.55f + rng.nextFloat() * 0.85f,
                alpha = 0.30f + rng.nextFloat() * 0.65f,
                phase = rng.nextFloat() * twoPi,
                twinkleSpeed = 1.8f + rng.nextFloat() * 2.8f,
            )
        }
    }
    var frameTick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                for (p in particles) {
                    p.normX = (p.normX + p.vx * dt).let { if (it < 0f) 1f else if (it > 1f) 0f else it }
                    p.normY = (p.normY + p.vy * dt).let { if (it < 0f) 1f else if (it > 1f) 0f else it }
                    p.phase += p.twinkleSpeed * dt
                }
                frameTick++
            }
        }
    }

    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestDuration by rememberUpdatedState(safeDuration)
    val capsulePath = remember { Path() }
    val glowColors = remember { listOf(Color.White.copy(alpha = 0.28f), Color.Transparent) }

    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            isPressed = true
                            tryAwaitRelease()
                            isPressed = false
                        },
                        onTap = { off ->
                            val f = if (size.width > 0) (off.x / size.width.toFloat()).coerceIn(0f, 1f) else 0f
                            latestOnSeek((f * latestDuration).toLong())
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { off ->
                            isDragging = true
                            dragFraction = if (size.width > 0) (off.x / size.width.toFloat()).coerceIn(0f, 1f) else 0f
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            dragFraction = if (size.width > 0) (change.position.x / size.width.toFloat()).coerceIn(0f, 1f) else 0f
                        },
                        onDragEnd = {
                            val target = (dragFraction * latestDuration).toLong()
                            isDragging = false
                            latestOnSeek(target)
                        },
                        onDragCancel = { isDragging = false },
                    )
                },
        ) {
            @Suppress("UNUSED_EXPRESSION")
            frameTick
            val hPx = trackHeight.toPx()
            val top = (size.height - hPx) / 2f
            val cr = CornerRadius(hPx / 2f, hPx / 2f)

            drawRoundRect(
                color = Color.White.copy(alpha = 0.20f),
                topLeft = Offset(0f, top),
                size = Size(size.width, hPx),
                cornerRadius = cr,
            )

            val fillW = size.width * displayFraction
            if (fillW > 0.5f) {
                val brightExcess = ((accentColor.luminance() - 0.45f) / 0.55f).coerceIn(0f, 1f)
                val startMul = 0.45f - brightExcess * 0.17f
                val midMul = 1f - brightExcess * 0.48f
                val endMul = 1f - brightExcess * 0.42f
                val endColor = lerp(
                    lerp(Color.Black, accentColor, endMul),
                    Color.White,
                    0.08f * (1f - brightExcess),
                )
                val activeBrush = Brush.horizontalGradient(
                    0f to lerp(Color.Black, accentColor, startMul),
                    0.60f to lerp(Color.Black, accentColor, midMul),
                    1f to endColor,
                    startX = 0f,
                    endX = size.width.coerceAtLeast(1f),
                )

                capsulePath.reset()
                capsulePath.addRoundRect(RoundRect(0f, top, size.width, top + hPx, cr))
                clipPath(capsulePath) {
                    drawRoundRect(
                        brush = activeBrush,
                        topLeft = Offset(0f, top),
                        size = Size(fillW, hPx),
                        cornerRadius = cr,
                    )
                    val baseR = 1.4.dp.toPx()
                    val reveal = ((displayFraction - 0.04f) / 0.25f).coerceIn(0f, 1f)
                    if (reveal > 0f) {
                        val fadePx = hPx * 1.2f
                        clipRect(left = 0f, top = top, right = fillW, bottom = top + hPx) {
                            for (p in particles) {
                                val px = p.normX * size.width
                                if (px <= 0f || px >= fillW) continue
                                val lFade = (px / fadePx).coerceIn(0f, 1f)
                                val rFade = ((fillW - px) / fadePx).coerceIn(0f, 1f)
                                val yFade = (p.normY / 0.2f).coerceIn(0f, 1f) * ((1f - p.normY) / 0.2f).coerceIn(0f, 1f)
                                val twinkle = 0.45f + 0.55f * (0.5f + 0.5f * sin(p.phase))
                                val a = p.alpha * 0.85f * reveal * lFade * rFade * yFade * twinkle
                                if (a > 0.01f) {
                                    drawCircle(
                                        color = Color.White,
                                        radius = baseR * p.radiusScale * (0.85f + 0.25f * twinkle),
                                        center = Offset(px, top + p.normY * hPx),
                                        alpha = a,
                                    )
                                }
                            }
                        }
                    }
                    val tipX = (fillW.coerceIn(0f, size.width) - hPx * 0.5f).coerceAtLeast(0f)
                    val centerY = size.height / 2f
                    val glowR = hPx * 0.65f
                    translate(left = tipX, top = centerY) {
                        drawCircle(
                            brush = Brush.radialGradient(glowColors, center = Offset.Zero, radius = glowR),
                            radius = glowR,
                            center = Offset.Zero,
                        )
                        drawCircle(
                            color = Color.White,
                            radius = hPx * 0.32f,
                            center = Offset.Zero,
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
        ) {
            Text(
                text = formatMusicDuration(displayPosMs),
                fontFamily = YumaDotMatrixFont,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.align(Alignment.CenterStart),
            )
            if (codecBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(8.dp))
                        .background(accentColor.copy(alpha = 0.16f))
                        .border(0.6.dp, accentColor.copy(alpha = 0.32f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = codecBadge,
                        fontFamily = YumaPoppinsFont,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.88f),
                    )
                }
            }
            Text(
                text = formatMusicDuration(durationMs),
                fontFamily = YumaDotMatrixFont,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

fun formatMusicDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}
