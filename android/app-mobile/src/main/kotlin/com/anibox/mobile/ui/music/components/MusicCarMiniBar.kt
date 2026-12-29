package com.anibox.mobile.ui.music.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.theme.glasmioPressScale

private val CarMusicBrandRed = Color(0xFFF62C55)

/**
 * 旋转唱片 + 环形播放进度按钮（专供横屏/车机 `SideNavRail` 与平板横屏 `TabletTopCapsule` 使用）：
 * - 与竖屏底栏同款唱片进度圆环视觉，在无底部导航栏的大屏/车机形态下依然随时可一键展开全屏音乐播放器。
 */
@Composable
fun MusicDiscProgressButton(
    track: MusicTrack,
    repository: MusicRepository,
    isPlaying: Boolean,
    progressFraction: Float,
    accentColor: Color,
    isDark: Boolean,
    size: Dp = 44.dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val discRotation = remember { Animatable(0f) }
    LaunchedEffect(isPlaying, track.guid) {
        if (isPlaying) {
            while (true) {
                discRotation.animateTo(
                    targetValue = discRotation.value + 360f,
                    animationSpec = tween(durationMillis = 18_000, easing = LinearEasing),
                )
            }
        }
    }

    val ringTrackColor = if (isDark) Color.White.copy(alpha = 0.22f) else Color(0xFFD5DCE6)
    val resolvedAccent = remember(accentColor, isDark) {
        when {
            !isDark && accentColor.luminance() > 0.72f -> CarMusicBrandRed
            isDark && accentColor.luminance() < 0.18f -> CarMusicBrandRed
            else -> accentColor
        }
    }
    val coverKey = if (track.source == MusicTrackSource.ONLINE_SERVER) {
        track.coverUrl.ifBlank { track.coverId }
    } else {
        track.coverId.ifBlank { track.coverUrl }
    }
    val shellBg = if (isDark) Color(0xFF141821).copy(alpha = 0.84f) else Color.White.copy(alpha = 0.92f)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .glasmioPressScale(pressedScale = 0.90f)
            .shadow(
                elevation = if (isDark) 10.dp else 6.dp,
                shape = CircleShape,
                ambientColor = Color.Black.copy(alpha = if (isDark) 0.34f else 0.12f),
                spotColor = Color.Black.copy(alpha = if (isDark) 0.34f else 0.12f),
            )
            .clip(CircleShape)
            .background(shellBg)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 2.4.dp.toPx()
            val inset = stroke / 2f + 1.dp.toPx()
            val arcSize = Size(this.size.width - inset * 2f, this.size.height - inset * 2f)
            drawArc(
                color = ringTrackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            val sweep = (progressFraction.coerceIn(0f, 1f) * 360f).coerceAtLeast(8f)
            drawArc(
                color = resolvedAccent,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }

        YumaCoverImage(
            repository = repository,
            coverIdOrUrl = coverKey,
            sizePx = 160,
            shape = CircleShape,
            accentFallback = resolvedAccent.copy(alpha = 0.35f),
            modifier = Modifier
                .size(size - 9.dp)
                .graphicsLayer { rotationZ = discRotation.value },
        )
    }
}

/**
 * 车机 / 横屏平板专属底部悬浮播控胶囊（在无底部导航栏的大屏/车机音乐页右下角优雅悬浮）：
 * - 44dp+ 大触控热区（上一首 / 播放暂停 / 下一首），驾驶场景一秒盲操；
 * - 左侧旋转封面 + 环形进度 + 无限平滑跑马灯歌名与歌手，点按立即展开左右双栏全屏播放器。
 */
@Composable
fun MusicCarFloatingMiniPlayer(
    track: MusicTrack,
    repository: MusicRepository,
    isPlaying: Boolean,
    progressFraction: Float,
    accentColor: Color,
    isDark: Boolean,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor = if (isDark) Color(0xE8161B24) else Color(0xF2FFFFFF)
    val borderColor = if (isDark) Color.White.copy(alpha = 0.14f) else Color(0x18152036)
    val titleColor = if (isDark) Color(0xFFF4F7FB) else Color(0xFF141B29)
    val subColor = if (isDark) Color(0xFFA6B4CC) else Color(0xFF5A677D)
    val playBtnColor = remember(accentColor, isDark) {
        when {
            !isDark && accentColor.luminance() > 0.70f -> Color(0xFF3E63DD)
            isDark && accentColor.luminance() < 0.22f -> Color(0xFF6B8BFF)
            else -> accentColor
        }
    }
    val playIconTint = if (playBtnColor.luminance() > 0.50f) Color(0xFF121620) else Color.White
    val shape = RoundedCornerShape(28.dp)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(end = 18.dp, bottom = 14.dp, start = 18.dp)
            .widthIn(min = 316.dp, max = 430.dp)
            .height(60.dp)
            .shadow(
                elevation = if (isDark) 16.dp else 10.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = if (isDark) 0.42f else 0.12f),
                spotColor = Color.Black.copy(alpha = if (isDark) 0.42f else 0.14f),
            )
            .clip(shape)
            .background(bgColor)
            .border(0.9.dp, borderColor, shape)
            .padding(start = 8.dp, end = 8.dp),
    ) {
        // 左侧封面 + 歌名/歌手（整块大热区，轻点展开全屏双栏播放器）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(22.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onExpand,
                )
                .padding(end = 8.dp),
        ) {
            MusicDiscProgressButton(
                track = track,
                repository = repository,
                isPlaying = isPlaying,
                progressFraction = progressFraction,
                accentColor = accentColor,
                isDark = isDark,
                size = 44.dp,
                onClick = onExpand,
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                MusicMarqueeText(
                    text = track.displayTitle,
                    color = titleColor,
                    fontSize = 14.sp,
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.SemiBold,
                    resetKey = track.guid,
                    edgeFadeWidth = 12.dp,
                )
                MusicMarqueeText(
                    text = track.displayArtist,
                    color = subColor,
                    fontSize = 12.sp,
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.Normal,
                    resetKey = track.guid,
                    edgeFadeWidth = 12.dp,
                )
            }
        }

        // 右侧车机大热区三键播控
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .yumaClickable(pressedScale = 0.86f, onClick = onPrevious)
                    .clip(CircleShape),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "上一首",
                    tint = titleColor.copy(alpha = 0.88f),
                    modifier = Modifier.size(24.dp),
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .yumaClickable(pressedScale = 0.88f, onClick = onTogglePlayPause)
                    .clip(CircleShape)
                    .background(playBtnColor),
            ) {
                AnimatedContent(
                    targetState = isPlaying,
                    transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                    label = "carMiniPlayIcon",
                ) { playing ->
                    Icon(
                        imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playing) "暂停" else "播放",
                        tint = playIconTint,
                        modifier = Modifier.size(25.dp),
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .yumaClickable(pressedScale = 0.86f, onClick = onNext)
                    .clip(CircleShape),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "下一首",
                    tint = titleColor.copy(alpha = 0.88f),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}
