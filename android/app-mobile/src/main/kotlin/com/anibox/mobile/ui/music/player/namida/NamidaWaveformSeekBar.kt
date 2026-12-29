package com.anibox.mobile.ui.music.player.namida

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.music.components.formatMusicDuration
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaDimens
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

private const val NamidaWaveBarCount = 76
private const val NamidaBarWidthFraction = 0.54f

/**
 * 为指定曲目生成逼真、确定性的音乐振幅波形包络（模拟前奏渐强 → 主歌 → 副歌高潮 → 尾奏渐弱），
 * 1:1 还原 Namida `waveform.dart` 的视觉观感。
 */
private fun generateDeterministicWaveform(seedKey: String): FloatArray {
    val rng = Random(seedKey.hashCode().toLong() * 31L + 7919L)
    val raw = FloatArray(NamidaWaveBarCount)
    val chorusCenterA = 0.34f + rng.nextFloat() * 0.12f
    val chorusCenterB = 0.70f + rng.nextFloat() * 0.10f
    for (i in 0 until NamidaWaveBarCount) {
        val t = i.toFloat() / (NamidaWaveBarCount - 1)
        val introOutro = when {
            t < 0.08f -> (t / 0.08f) * 0.72f + 0.16f
            t > 0.92f -> ((1f - t) / 0.08f) * 0.72f + 0.14f
            else -> 1f
        }
        val peakA = exp(-((t - chorusCenterA) * (t - chorusCenterA)) / 0.025f).toFloat()
        val peakB = exp(-((t - chorusCenterB) * (t - chorusCenterB)) / 0.030f).toFloat()
        val rhythm = 0.52f + 0.24f * sin(t * PI.toFloat() * (14f + rng.nextFloat() * 4f))
        val detail = 0.22f + rng.nextFloat() * 0.78f
        val v = (0.18f + 0.42f * detail + 0.32f * maxOf(peakA, peakB) * rhythm) * introOutro
        raw[i] = v.coerceIn(0.08f, 1f)
    }
    // 轻微 3 点平滑，保持 Namida 波形细腻律动又不过度锯齿
    return FloatArray(NamidaWaveBarCount) { i ->
        val prev = raw[(i - 1).coerceAtLeast(0)]
        val cur = raw[i]
        val next = raw[(i + 1).coerceAtMost(NamidaWaveBarCount - 1)]
        (prev * 0.18f + cur * 0.64f + next * 0.18f).coerceIn(0.08f, 1f)
    }
}

/**
 * 1:1 复刻 Namida `waveform.dart`（`WaveformComponent` + `_NamidaWaveBarsPainter`）：
 * - 76 根等距高精度圆角竖柱（`barWidthFraction = 0.54`, `barsMinHeight = 3.dp`, `barsMaxHeight = 62.dp`, `barRadius = 5.dp`）
 * - 未播底色 `onSurface 16%`，已播主色线性渐变 `playedColors` 精确裁剪绘制
 * - 支持触摸点击/拖动实时 Seek + 局部果冻弹性波浪反馈 + 拖动时间气泡提示
 */
@Composable
fun NamidaWaveformSeekBar(
    trackKey: String,
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    colors: NamidaColorScheme,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val safeDur = durationMs.coerceAtLeast(1L)
    val bars = remember(trackKey) { generateDeterministicWaveform(trackKey) }

    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var pokeCenter by remember { mutableFloatStateOf(-1f) }
    val pokeStrength = remember { Animatable(0f) }

    val fraction = if (isDragging) dragFraction else (positionMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
    val displayDragMs = (dragFraction * safeDur).toLong()

    // 播放中轻柔脉动（幅度极克制，保留清晰波形质感）
    val pulseTrans = rememberInfiniteTransition(label = "namidaWavePulse")
    val pulsePhase by pulseTrans.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "namidaWavePhase",
    )

    // 切歌平滑展开波形（对齐 waveform.dart _animation）
    val revealAnim = remember(trackKey) { Animatable(0.35f) }
    LaunchedEffect(trackKey) {
        revealAnim.animateTo(1f, tween(450))
    }

    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestDur by rememberUpdatedState(safeDur)

    fun triggerJellyPoke(frac: Float) {
        pokeCenter = frac
        scope.launch {
            pokeStrength.snapTo(1f)
            pokeStrength.animateTo(0f, tween(380))
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(NamidaDimens.PlayerWaveformHeight)
                .pointerInput(trackKey) {
                    detectTapGestures { pos ->
                        val f = (pos.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        triggerJellyPoke(f)
                        latestOnSeek((f * latestDur).toLong())
                    }
                }
                .pointerInput(trackKey) {
                    detectHorizontalDragGestures(
                        onDragStart = { pos ->
                            isDragging = true
                            val f = (pos.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                            dragFraction = f
                            pokeCenter = f
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val f = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                            dragFraction = f
                            pokeCenter = f
                        },
                        onDragEnd = {
                            val target = (dragFraction * latestDur).toLong()
                            isDragging = false
                            triggerJellyPoke(dragFraction)
                            latestOnSeek(target)
                        },
                        onDragCancel = {
                            isDragging = false
                        },
                    )
                },
        ) {
            if (size.width <= 0f || bars.isEmpty()) return@Canvas
            val count = bars.size
            val pitch = size.width / count
            val barW = (pitch * NamidaBarWidthFraction).coerceAtLeast(1.5f)
            val gapOffset = (pitch - barW) * 0.5f
            val minH = 3.dp.toPx()
            val maxH = (size.height * 0.92f).coerceAtLeast(minH)
            val centerY = size.height * 0.5f
            val radius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
            val reveal = revealAnim.value
            val jellyAmp = if (isDragging) 0.24f else pokeStrength.value * 0.22f

            fun barHeightAt(i: Int): Float {
                val normX = i.toFloat() / (count - 1).coerceAtLeast(1)
                var factor = reveal
                if (isPlaying) {
                    val distToHead = abs(normX - fraction)
                    if (distToHead < 0.08f) {
                        val ripple = 1f + 0.08f * sin(pulsePhase + i * 0.7f) * (1f - distToHead / 0.08f)
                        factor *= ripple
                    }
                }
                if (jellyAmp > 0.005f && pokeCenter >= 0f) {
                    val dist = abs(normX - pokeCenter)
                    if (dist < 0.14f) {
                        factor *= 1f + jellyAmp * (1f - dist / 0.14f)
                    }
                }
                return (bars[i] * maxH * factor).coerceIn(minH, size.height)
            }

            // 1. 未播背景全波形
            for (i in 0 until count) {
                val left = i * pitch + gapOffset
                val h = barHeightAt(i)
                drawRoundRect(
                    color = colors.waveformUnplayed,
                    topLeft = Offset(left, centerY - h * 0.5f),
                    size = Size(barW, h),
                    cornerRadius = radius,
                )
            }

            // 2. 已播前景色精确裁剪渐变（对齐 waveform.dart playedColors）
            val playedW = (size.width * fraction).coerceIn(0f, size.width)
            if (playedW > 0.5f) {
                val playedBrush = Brush.horizontalGradient(
                    colors = listOf(colors.waveformPlayedStart, colors.waveformPlayedEnd),
                    startX = 0f,
                    endX = playedW,
                )
                clipRect(left = 0f, top = 0f, right = playedW, bottom = size.height) {
                    for (i in 0 until count) {
                        val left = i * pitch + gapOffset
                        if (left > playedW) break
                        val h = barHeightAt(i)
                        drawRoundRect(
                            brush = playedBrush,
                            topLeft = Offset(left, centerY - h * 0.5f),
                            size = Size(barW, h),
                            cornerRadius = radius,
                        )
                    }
                }
            }
        }

        // 拖动时居中微浮现实时跳转时间胶囊（对齐 _SeekPositionText）
        AnimatedVisibility(
            visible = isDragging,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.primary.copy(alpha = 0.88f))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            ) {
                Text(
                    text = formatMusicDuration(displayDragMs),
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.5.sp,
                    color = colors.onPrimary,
                )
            }
        }
    }
}
