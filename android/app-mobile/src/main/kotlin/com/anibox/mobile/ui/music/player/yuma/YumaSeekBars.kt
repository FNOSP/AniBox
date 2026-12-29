package com.anibox.mobile.ui.music.player.yuma

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.music.components.formatMusicDuration
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.YumaSliderStyle
import com.anibox.mobile.ui.music.theme.yumaClickable
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private const val YumaStardustParticleCount = 48

private class YumaStardustParticle(
    var normX: Float,
    var normY: Float,
    val vx: Float,
    val vy: Float,
    val radiusScale: Float,
    val alpha: Float,
    var phase: Float,
    val twinkleSpeed: Float,
)

private fun wrapUnit(v: Float): Float = if (v < 0f) 1f else if (v > 1f) 0f else v

/**
 * 1:1 复刻 YumaPlayer `PlayerSeekBar.kt` + `PlayerProgressSlider.kt`：
 * - 支持 Stardust（48 粒子星尘漂浮 + 尾端 Automix 指示段 + 发光游标）/ Pixel（像素矩阵光波）/ Standard（极简胶囊）三风格
 * - 下方左右采用 `YumaDotMatrixFont` 点阵时间戳（`12sp`, `Color(0x80FFFFFF)`）
 * - 居中展示音质编解码器胶囊与沉浸模式睡眠定时徽章
 */
@Composable
fun YumaFullSeekBar(
    positionMs: Long,
    durationMs: Long,
    accentColor: Color,
    isPlaying: Boolean,
    sliderStyle: YumaSliderStyle,
    showCodecBadge: Boolean,
    codecBadge: String,
    sleepTimerRemainingSeconds: Int?,
    sleepAfterCurrentTrack: Boolean,
    showSleepBadgeInline: Boolean,
    onSeek: (Long) -> Unit,
    onBadgeClick: () -> Unit = {},
    onSleepBadgeClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val safeDur = durationMs.coerceAtLeast(1L)
    var isPressed by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val isInteracting = isPressed || isDragging

    val fraction = if (isDragging) dragFraction else (positionMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
    val displayPosMs = if (isDragging) (dragFraction * safeDur).toLong() else positionMs

    val animatedAccent by animateColorAsState(
        targetValue = accentColor,
        animationSpec = tween(420),
        label = "yumaSeekAccent",
    )

    val isStardust = sliderStyle == YumaSliderStyle.STARDUST
    val isPixel = sliderStyle == YumaSliderStyle.PIXEL

    val trackHeight by animateDpAsState(
        targetValue = when {
            isStardust -> if (isInteracting) 15.dp else 10.dp
            else -> if (isInteracting) 7.dp else 4.dp
        },
        animationSpec = tween(250),
        label = "yumaSeekHeight",
    )
    val pixelScale by animateFloatAsState(
        targetValue = if (isInteracting) 1.2f else 1f,
        animationSpec = tween(200),
        label = "yumaPixelScale",
    )

    // Stardust 48 粒子系统（精确对齐 PlayerProgressSlider.kt 参数）
    val particles = remember(isStardust) {
        if (!isStardust) emptyList()
        else {
            val rng = Random(42)
            val twoPi = (2.0 * PI).toFloat()
            List(YumaStardustParticleCount) {
                YumaStardustParticle(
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
    }
    var particleFrame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isStardust, isPlaying) {
        if (!isStardust || !isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        while (isActive) {
            withFrameNanos { nanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1e9f).coerceAtMost(0.05f)
                lastNanos = nanos
                for (p in particles) {
                    p.normX = wrapUnit(p.normX + p.vx * dt)
                    p.normY = wrapUnit(p.normY + p.vy * dt)
                    p.phase += p.twinkleSpeed * dt
                }
                particleFrame++
            }
        }
    }

    // Pixel 流动光波相位
    val pixelWavePhase = remember { Animatable(0f) }
    LaunchedEffect(isPixel, isPlaying) {
        if (!isPixel || !isPlaying) return@LaunchedEffect
        while (isActive) {
            pixelWavePhase.animateTo(1f, tween(2200, easing = LinearEasing))
            pixelWavePhase.snapTo(0f)
        }
    }

    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestDur by rememberUpdatedState(safeDur)
    val capsulePath = remember { Path() }

    // 尾端柔和过渡指示区（对齐 fullplayer.png 右侧 8% 淡粉胶囊段）
    val markerStartFraction = if (durationMs > 20_000L) 0.91f else 1f

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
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
                        onTap = { pos ->
                            val f = (pos.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                            latestOnSeek((f * latestDur).toLong())
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { pos ->
                            isPressed = false
                            isDragging = true
                            dragFraction = (pos.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            dragFraction = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            val target = (dragFraction * latestDur).toLong()
                            isDragging = false
                            latestOnSeek(target)
                        },
                        onDragCancel = {
                            isDragging = false
                        },
                    )
                },
        ) {
            if (size.width <= 0f) return@Canvas

            if (isPixel) {
                val centerY = size.height * 0.5f
                val targetPitchPx = 11.dp.toPx()
                val count = (size.width / targetPitchPx).roundToInt().coerceIn(22, 44)
                val approxStep = if (count > 1) size.width / count else size.width
                val maxBasePx = (approxStep * 0.72f).coerceIn(5.dp.toPx(), 10.dp.toPx())
                val edgeInset = maxBasePx * 0.5f
                val usableWidth = (size.width - maxBasePx).coerceAtLeast(0f)
                val stepX = if (count > 1) usableWidth / (count - 1) else 0f
                val maxPx = (maxBasePx * pixelScale).coerceAtMost(size.height * 0.85f)
                val basePx = maxPx * 0.625f
                val rawPos = fraction * (count - 1)
                val fullIdx = rawPos.toInt().coerceIn(0, count - 1)
                val slotFrac = (rawPos - fullIdx).coerceIn(0f, 1f)
                val wavePos = pixelWavePhase.value
                val headColor = lerp(animatedAccent, Color.White, 0.45f)
                val tailColor = animatedAccent.copy(alpha = 0.42f)
                val unfilledColor = Color.White.copy(alpha = 0.22f)
                val markerUnfilled = animatedAccent.copy(alpha = 0.45f)
                val markerStartX = size.width * markerStartFraction

                for (i in 0 until count) {
                    val cx = edgeInset + i * stepX
                    val color: Color
                    val px: Float
                    if (fraction <= 0.001f) {
                        color = if (cx >= markerStartX) markerUnfilled else unfilledColor
                        px = basePx
                    } else if (i < fullIdx) {
                        val trailT = if (fullIdx > 0) i.toFloat() / fullIdx else 1f
                        val d = abs(trailT - wavePos)
                        val wave = (1f - (d / 0.22f)).coerceIn(0f, 1f)
                        val nearHead = ((trailT - 0.85f) / 0.15f).coerceIn(0f, 1f)
                        val crest = maxOf(wave, nearHead * 0.55f)
                        val baseCol = lerp(tailColor, animatedAccent, (0.28f + 0.72f * trailT).coerceIn(0f, 1f))
                        color = lerp(baseCol, headColor, crest * 0.50f)
                        px = basePx + (maxPx - basePx) * crest
                    } else if (i == fullIdx) {
                        color = lerp(animatedAccent, headColor, 0.80f)
                        px = maxPx
                    } else if (i == fullIdx + 1 && slotFrac > 0.02f) {
                        val target = if (cx >= markerStartX) markerUnfilled else unfilledColor
                        color = lerp(target, headColor, slotFrac)
                        px = basePx + (maxPx - basePx) * slotFrac
                    } else {
                        color = if (cx >= markerStartX) markerUnfilled else unfilledColor
                        px = basePx
                    }
                    val half = px * 0.5f
                    drawRect(
                        color = color,
                        topLeft = Offset(cx - half, centerY - half),
                        size = Size(px, px),
                    )
                }
                return@Canvas
            }

            val hPx = trackHeight.toPx()
            val top = (size.height - hPx) * 0.5f
            val corner = CornerRadius(hPx * 0.5f, hPx * 0.5f)

            // 底轨
            drawRoundRect(
                color = Color.White.copy(alpha = 0.20f),
                topLeft = Offset(0f, top),
                size = Size(size.width, hPx),
                cornerRadius = corner,
            )

            // 尾端 Automix 提示段（对齐 fullplayer.png 右侧淡粉尾段）
            if (markerStartFraction < 0.999f) {
                val startX = size.width * markerStartFraction
                drawRoundRect(
                    color = animatedAccent.copy(alpha = 0.45f),
                    topLeft = Offset(startX, top),
                    size = Size(size.width - startX, hPx),
                    cornerRadius = corner,
                )
            }

            val fillWidth = (size.width * fraction).coerceIn(0f, size.width)
            if (fillWidth <= 0.5f) return@Canvas

            if (isStardust) {
                @Suppress("UNUSED_EXPRESSION")
                particleFrame

                val brightExcess = ((animatedAccent.luminance() - 0.45f) / 0.55f).coerceIn(0f, 1f)
                val startMul = 0.45f - brightExcess * 0.17f
                val midMul = 1f - brightExcess * 0.48f
                val endMul = 1f - brightExcess * 0.42f
                val endColor = lerp(
                    lerp(Color.Black, animatedAccent, endMul),
                    Color.White,
                    0.08f * (1f - brightExcess),
                )
                val activeBrush = Brush.horizontalGradient(
                    0f to lerp(Color.Black, animatedAccent, startMul),
                    0.60f to lerp(Color.Black, animatedAccent, midMul),
                    1f to endColor,
                    startX = 0f,
                    endX = size.width,
                )

                capsulePath.reset()
                capsulePath.addRoundRect(
                    RoundRect(0f, top, size.width, top + hPx, corner, corner, corner, corner),
                )
                clipPath(capsulePath) {
                    clipRect(left = 0f, top = top, right = fillWidth, bottom = top + hPx) {
                        drawRect(brush = activeBrush, topLeft = Offset(0f, top), size = Size(fillWidth, hPx))
                        val baseR = hPx * 0.17f
                        for (p in particles) {
                            val px = p.normX * size.width
                            if (px > fillWidth + baseR) continue
                            val py = top + p.normY * hPx
                            val twinkle = 0.55f + 0.45f * sin(p.phase)
                            drawCircle(
                                color = Color.White.copy(alpha = (p.alpha * twinkle).coerceIn(0f, 1f)),
                                radius = (baseR * p.radiusScale).coerceAtLeast(0.9f),
                                center = Offset(px, py),
                            )
                        }
                    }
                    // 游标柔和辉光 + 亮白核心圆点
                    val headX = fillWidth.coerceIn(hPx * 0.5f, size.width - hPx * 0.5f)
                    val headY = top + hPx * 0.5f
                    val glowR = hPx * 1.15f
                    translate(left = headX, top = headY) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                listOf(Color.White.copy(alpha = 0.34f), Color.Transparent),
                                center = Offset.Zero,
                                radius = glowR,
                            ),
                            radius = glowR,
                            center = Offset.Zero,
                        )
                    }
                    drawCircle(
                        color = Color.White.copy(alpha = 0.96f),
                        radius = hPx * 0.36f,
                        center = Offset(headX, headY),
                    )
                }
            } else {
                // Standard 极简实色胶囊条
                drawRoundRect(
                    color = animatedAccent,
                    topLeft = Offset(0f, top),
                    size = Size(fillWidth, hPx),
                    cornerRadius = corner,
                )
                drawCircle(
                    color = Color.White,
                    radius = hPx * 0.85f,
                    center = Offset(fillWidth.coerceIn(hPx, size.width - hPx), top + hPx * 0.5f),
                )
            }
        }

        // 下方点阵时间戳 + 居中编解码器胶囊 / 睡眠定时徽章
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
        ) {
            Text(
                text = formatMusicDuration(displayPosMs),
                fontFamily = YumaDotMatrixFont,
                fontSize = 12.sp,
                color = Color(0x80FFFFFF),
                modifier = Modifier.align(Alignment.CenterStart),
            )

            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(
                    visible = showCodecBadge && codecBadge.isNotBlank(),
                    enter = fadeIn(tween(240)),
                    exit = fadeOut(tween(200)),
                ) {
                    Box(
                        modifier = Modifier
                            .yumaClickable(pressedScale = 0.94f, onClick = onBadgeClick)
                            .clip(CircleShape)
                            .background(Color(0x1AFFFFFF))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = codecBadge,
                            fontFamily = YumaPoppinsFont,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 10.sp,
                            color = Color.White.copy(alpha = 0.82f),
                        )
                    }
                }
                if (showSleepBadgeInline) {
                    YumaSleepTimerBadge(
                        remainingSeconds = sleepTimerRemainingSeconds,
                        sleepAfterTrack = sleepAfterCurrentTrack,
                        accentColor = animatedAccent,
                        onClick = onSleepBadgeClick,
                    )
                }
            }

            Text(
                text = formatMusicDuration(durationMs),
                fontFamily = YumaDotMatrixFont,
                fontSize = 12.sp,
                color = Color(0x80FFFFFF),
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

/**
 * 1:1 复刻 YumaPlayer `PlayerToolbar.kt` 中的 `SleepTimerTopBadge`。
 */
@Composable
fun YumaSleepTimerBadge(
    remainingSeconds: Int?,
    sleepAfterTrack: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = when {
        remainingSeconds != null && remainingSeconds > 0 -> "%02d:%02d".format(remainingSeconds / 60, remainingSeconds % 60)
        sleepAfterTrack -> "本首结束"
        else -> return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .yumaClickable(pressedScale = 0.90f, onClick = onClick)
            .clip(CircleShape)
            .background(accentColor.copy(alpha = 0.18f))
            .border(1.dp, accentColor.copy(alpha = 0.34f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Bedtime,
            contentDescription = "睡眠定时",
            tint = accentColor,
            modifier = Modifier.size(13.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            fontFamily = YumaDotMatrixFont,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.92f),
        )
    }
}
