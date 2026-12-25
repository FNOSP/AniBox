package com.anibox.mobile.ui.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anibox.mobile.device.PlayerSeekBarStyle
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

private data class SeekChapterSeg(
    val start: Float,
    val end: Float,
    val activeColor: Color,
    val isHighlight: Boolean = false,
)

private val DEFAULT_CHAPTERS = listOf(
    SeekChapterSeg(0.00f, 0.06f, Color(0xFF94A3B8)),
    SeekChapterSeg(0.06f, 0.14f, Color(0xFFF59E0B), isHighlight = true),
    SeekChapterSeg(0.14f, 0.88f, Color(0xFF60A5FA)),
    SeekChapterSeg(0.88f, 0.95f, Color(0xFFF59E0B), isHighlight = true),
    SeekChapterSeg(0.95f, 1.00f, Color(0xFFA78BFA)),
)

/**
 * 5 款通用播放器进度条 Canvas 渲染组件：
 * 同时复用于真实播放器（PlayerBottomPanel）与「设备与交互」设置页的 5 款实时预览。
 */
@Composable
fun StyledSeekBarCanvas(
    style: PlayerSeekBarStyle,
    fraction: Float,
    isPlaying: Boolean,
    isDragging: Boolean,
    animateWave: Boolean = true,
    lightSurface: Boolean = false,
    height: Dp = 24.dp,
    introRange: ClosedFloatingPointRange<Float>? = null,
    outroRange: ClosedFloatingPointRange<Float>? = null,
    modifier: Modifier = Modifier,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val expand by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "seekbar_expand",
    )
    val waveAmpFactor by animateFloatAsState(
        targetValue = if (style == PlayerSeekBarStyle.WAVY && isPlaying && !isDragging && animateWave) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "seekbar_wave_amp",
    )

    val phase: Float = if (style == PlayerSeekBarStyle.WAVY && animateWave && isPlaying && !isDragging) {
        val infinite = rememberInfiniteTransition(label = "seekbar_wave_phase")
        val p by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "seekbar_wave_radians",
        )
        p
    } else {
        0f
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
    ) {
        when (style) {
            PlayerSeekBarStyle.WAVY -> drawWavySeekBar(clamped, expand, waveAmpFactor, phase, lightSurface, introRange, outroRange)
            PlayerSeekBarStyle.LIQUID_GLASS -> drawLiquidGlassSeekBar(clamped, expand, lightSurface, introRange, outroRange)
            PlayerSeekBarStyle.CHAPTER -> drawChapterSeekBar(clamped, expand, isDragging, lightSurface, introRange, outroRange)
            PlayerSeekBarStyle.NEON -> drawNeonSeekBar(clamped, expand, lightSurface, introRange, outroRange)
            PlayerSeekBarStyle.CAT_EAR -> drawCatEarSeekBar(clamped, expand, lightSurface, introRange, outroRange)
        }
    }
}

/** 根据真实片头/片尾区间动态生成章节分段（无标记时沿用预览默认分段）。 */
private fun buildDynamicChapters(
    introRange: ClosedFloatingPointRange<Float>?,
    outroRange: ClosedFloatingPointRange<Float>?,
): List<SeekChapterSeg> {
    if (introRange == null && outroRange == null) return DEFAULT_CHAPTERS
    val out = mutableListOf<SeekChapterSeg>()
    var cursor = 0f

    if (introRange != null) {
        val s = introRange.start.coerceIn(0f, 1f)
        val e = introRange.endInclusive.coerceIn(0f, 1f)
        if (e > s) {
            if (s > 0.005f) {
                out.add(SeekChapterSeg(0f, s, Color(0xFF94A3B8)))
            }
            out.add(SeekChapterSeg(s, e, Color(0xFFF59E0B), isHighlight = true))
            cursor = e
        }
    }

    if (outroRange != null) {
        val s = outroRange.start.coerceIn(cursor, 1f)
        val e = outroRange.endInclusive.coerceIn(cursor, 1f)
        if (e > s) {
            if (s - cursor > 0.005f) {
                out.add(SeekChapterSeg(cursor, s, Color(0xFF60A5FA)))
            }
            out.add(SeekChapterSeg(s, e, Color(0xFFF59E0B), isHighlight = true))
            cursor = e
            if (1f - cursor > 0.005f) {
                out.add(SeekChapterSeg(cursor, 1f, Color(0xFFA78BFA)))
            }
            return out
        }
    }

    if (1f - cursor > 0.005f) {
        out.add(SeekChapterSeg(cursor, 1f, Color(0xFF60A5FA)))
    }
    return if (out.isEmpty()) DEFAULT_CHAPTERS else out
}

/** 在指定高度/留白/配色下绘制单个片头或片尾标记段（位于底轨之上、滑块之下）。 */
private fun DrawScope.drawStyledSkipRange(
    range: ClosedFloatingPointRange<Float>?,
    padPx: Float,
    barH: Float,
    fillColor: Color,
    tickColor: Color,
    glowColor: Color? = null,
    roundTickDot: Boolean = false,
) {
    if (range == null) return
    val s = range.start.coerceIn(0f, 1f)
    val e = range.endInclusive.coerceIn(0f, 1f)
    if (e <= s) return
    val trackW = (size.width - padPx * 2f).coerceAtLeast(1f)
    val sx = padPx + trackW * s
    val ex = padPx + trackW * e
    val segW = (ex - sx).coerceAtLeast(3.dp.toPx())
    val cy = size.height / 2f
    val r = barH / 2f

    if (glowColor != null) {
        val gPad = 2.dp.toPx()
        drawRoundRect(
            color = glowColor,
            topLeft = Offset(sx, cy - r - gPad),
            size = Size(segW, barH + gPad * 2f),
            cornerRadius = CornerRadius(r + gPad, r + gPad),
        )
    }

    drawRoundRect(
        color = fillColor,
        topLeft = Offset(sx, cy - r),
        size = Size(segW, barH),
        cornerRadius = CornerRadius(r, r),
    )

    if (roundTickDot) {
        val dotR = (barH * 0.58f).coerceAtLeast(2.2.dp.toPx())
        drawCircle(color = tickColor, radius = dotR, center = Offset(sx, cy))
        drawCircle(color = tickColor, radius = dotR, center = Offset(sx + segW, cy))
    } else {
        val tickH = barH + 3.dp.toPx()
        val tickW = 1.5.dp.toPx()
        drawRoundRect(
            color = tickColor,
            topLeft = Offset(sx - tickW / 2f, cy - tickH / 2f),
            size = Size(tickW, tickH),
            cornerRadius = CornerRadius(tickW / 2f, tickW / 2f),
        )
        drawRoundRect(
            color = tickColor,
            topLeft = Offset(sx + segW - tickW / 2f, cy - tickH / 2f),
            size = Size(tickW, tickH),
            cornerRadius = CornerRadius(tickW / 2f, tickW / 2f),
        )
    }
}

private fun DrawScope.drawWavySeekBar(
    fraction: Float,
    expand: Float,
    waveAmpFactor: Float,
    phase: Float,
    lightSurface: Boolean,
    introRange: ClosedFloatingPointRange<Float>?,
    outroRange: ClosedFloatingPointRange<Float>?,
) {
    val cy = size.height / 2f
    val pad = 4.dp.toPx()
    val trackW = (size.width - pad * 2f).coerceAtLeast(1f)
    val px = pad + trackW * fraction
    val strokeW = 3.5.dp.toPx()
    val inactiveTrack = if (lightSurface) Color(0xFF1E293B).copy(alpha = 0.14f) else Color.White.copy(alpha = 0.24f)

    // 未播放直线轨道
    if (px + 5.dp.toPx() < pad + trackW) {
        drawLine(
            color = inactiveTrack,
            start = Offset(px + 5.dp.toPx(), cy),
            end = Offset(pad + trackW, cy),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
    }

    // 片头/片尾区间高亮段（贴合波浪主轨 4dp 留白，位于滑块下方）
    drawStyledSkipRange(introRange, pad, strokeW + 1.dp.toPx(), Color(0xB876AC32), Color(0xFFA7E85A))
    drawStyledSkipRange(outroRange, pad, strokeW + 1.dp.toPx(), Color(0xB876AC32), Color(0xFFA7E85A))

    // 已播放正弦波浪轨道
    val endX = (px - 4.dp.toPx()).coerceAtLeast(pad)
    if (endX > pad) {
        val amp = 3.0.dp.toPx() * waveAmpFactor
        val waveLen = 20.dp.toPx()
        val path = Path()
        val step = 2.dp.toPx().coerceAtLeast(2f)
        var x = pad
        var first = true
        while (x <= endX) {
            val fade = min(1f, (endX - x) / 14.dp.toPx()).coerceAtLeast(0f)
            val y = cy + sin(((x - pad) / waveLen) * (2.0 * PI) - phase).toFloat() * amp * fade
            if (first) {
                path.moveTo(x, y)
                first = false
            } else {
                path.lineTo(x, y)
            }
            x += step
        }
        path.lineTo(endX, cy)
        drawPath(
            path = path,
            brush = Brush.horizontalGradient(
                colors = listOf(Color(0xFF3E63DD), Color(0xFF9E6BFF)),
                startX = pad,
                endX = endX.coerceAtLeast(pad + 1f),
            ),
            style = Stroke(width = strokeW, cap = StrokeCap.Round),
        )
    }

    // 竖向圆角胶囊滑块
    val thumbW = 4.5.dp.toPx()
    val thumbH = (13.dp + (4.dp * expand)).toPx()
    drawRoundRect(
        color = if (lightSurface) Color(0xFF3E63DD) else Color.White,
        topLeft = Offset(px - thumbW / 2f, cy - thumbH / 2f),
        size = Size(thumbW, thumbH),
        cornerRadius = CornerRadius(thumbW / 2f, thumbW / 2f),
    )
}

private fun DrawScope.drawLiquidGlassSeekBar(
    fraction: Float,
    expand: Float,
    lightSurface: Boolean,
    introRange: ClosedFloatingPointRange<Float>?,
    outroRange: ClosedFloatingPointRange<Float>?,
) {
    val cy = size.height / 2f
    val barH = (5.dp + (5.dp * expand)).toPx()
    val r = barH / 2f
    // 半透明玻璃底轨
    drawRoundRect(
        color = if (lightSurface) Color(0xFF3E63DD).copy(alpha = 0.14f) else Color.White.copy(alpha = 0.18f),
        topLeft = Offset(0f, cy - r),
        size = Size(size.width, barH),
        cornerRadius = CornerRadius(r, r),
    )
    // 已播柔光胶囊
    val fillW = (size.width * fraction).coerceIn(barH, size.width)
    val fillColors = if (lightSurface) {
        listOf(Color(0xFF5B86FF), Color(0xFF3E63DD))
    } else {
        listOf(Color.White.copy(alpha = 0.96f), Color(0xFFE0F2FE).copy(alpha = 0.80f))
    }
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = fillColors,
            startY = cy - r,
            endY = cy + r,
        ),
        topLeft = Offset(0f, cy - r),
        size = Size(fillW, barH),
        cornerRadius = CornerRadius(r, r),
    )
    // 液态玻璃专属冰绿透光片头/片尾段（同心圆角贴合玻璃内轨）
    drawStyledSkipRange(introRange, 0f, barH, Color(0x8834D399), Color(0xFFD1FAE5))
    drawStyledSkipRange(outroRange, 0f, barH, Color(0x8834D399), Color(0xFFD1FAE5))
    // 玻璃外框高光
    drawRoundRect(
        color = if (lightSurface) Color.White.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.30f),
        topLeft = Offset(0.5f, cy - r + 0.5f),
        size = Size((size.width - 1f).coerceAtLeast(1f), (barH - 1f).coerceAtLeast(1f)),
        cornerRadius = CornerRadius(r, r),
        style = Stroke(width = 0.8.dp.toPx()),
    )
}

private fun DrawScope.drawChapterSeekBar(
    fraction: Float,
    expand: Float,
    isDragging: Boolean,
    lightSurface: Boolean,
    introRange: ClosedFloatingPointRange<Float>?,
    outroRange: ClosedFloatingPointRange<Float>?,
) {
    val cy = size.height / 2f
    val gap = 3.dp.toPx()
    val px = size.width * fraction
    val chapters = buildDynamicChapters(introRange, outroRange)
    val currentSeg = chapters.firstOrNull { fraction in it.start..it.end } ?: chapters.last()

    chapters.forEach { seg ->
        val sx = seg.start * size.width + if (seg.start > 0f) gap / 2f else 0f
        val ex = seg.end * size.width - if (seg.end < 1f) gap / 2f else 0f
        val segW = (ex - sx).coerceAtLeast(2f)
        val isCurrent = seg == currentSeg
        val barH = when {
            isCurrent && isDragging -> 8.dp.toPx()
            isCurrent -> 5.dp.toPx()
            else -> 3.6.dp.toPx()
        }
        val r = barH / 2f
        val bgColor = when {
            seg.isHighlight -> Color(0x55F59E0B)
            lightSurface -> Color(0xFF1E293B).copy(alpha = 0.14f)
            else -> Color.White.copy(alpha = 0.22f)
        }
        drawRoundRect(
            color = bgColor,
            topLeft = Offset(sx, cy - r),
            size = Size(segW, barH),
            cornerRadius = CornerRadius(r, r),
        )
        if (px > sx) {
            val fillW = (px - sx).coerceAtMost(segW)
            drawRoundRect(
                color = seg.activeColor,
                topLeft = Offset(sx, cy - r),
                size = Size(fillW, barH),
                cornerRadius = CornerRadius(r, r),
            )
        }
    }

    val radius = (5.dp + (2.2.dp * expand)).toPx()
    val thumbX = px.coerceIn(radius, size.width - radius)
    if (lightSurface) {
        drawCircle(color = Color(0xFF3E63DD), radius = radius + 1.dp.toPx(), center = Offset(thumbX, cy))
    }
    drawCircle(
        color = Color.White,
        radius = radius,
        center = Offset(thumbX, cy),
    )
}

private fun DrawScope.drawNeonSeekBar(
    fraction: Float,
    expand: Float,
    lightSurface: Boolean,
    introRange: ClosedFloatingPointRange<Float>?,
    outroRange: ClosedFloatingPointRange<Float>?,
) {
    val cy = size.height / 2f
    val barH = (4.5.dp + (2.5.dp * expand)).toPx()
    val r = barH / 2f
    drawRoundRect(
        color = if (lightSurface) Color(0xFF1E293B).copy(alpha = 0.14f) else Color.White.copy(alpha = 0.18f),
        topLeft = Offset(0f, cy - r),
        size = Size(size.width, barH),
        cornerRadius = CornerRadius(r, r),
    )
    // 霓虹流光专属发光青绿片头/片尾区间光带（位于滑块之下）
    drawStyledSkipRange(introRange, 0f, barH, Color(0xBD34D399), Color(0xFF6EE7B7), glowColor = Color(0x4434D399))
    drawStyledSkipRange(outroRange, 0f, barH, Color(0xBD34D399), Color(0xFF6EE7B7), glowColor = Color(0x4434D399))
    val fillW = (size.width * fraction).coerceIn(barH, size.width)
    // 柔和发光底晕
    drawRoundRect(
        brush = Brush.horizontalGradient(
            colors = listOf(Color(0x4438BDF8), Color(0x55818CF8), Color(0x66F472B6)),
            startX = 0f,
            endX = fillW.coerceAtLeast(1f),
        ),
        topLeft = Offset(0f, cy - r - 2.dp.toPx()),
        size = Size(fillW, barH + 4.dp.toPx()),
        cornerRadius = CornerRadius(r + 2.dp.toPx(), r + 2.dp.toPx()),
    )
    // 主流光轨道
    drawRoundRect(
        brush = Brush.horizontalGradient(
            colors = listOf(Color(0xFF38BDF8), Color(0xFF818CF8), Color(0xFFF472B6)),
            startX = 0f,
            endX = fillW.coerceAtLeast(1f),
        ),
        topLeft = Offset(0f, cy - r),
        size = Size(fillW, barH),
        cornerRadius = CornerRadius(r, r),
    )
    val outerR = (8.dp + (3.dp * expand)).toPx()
    val innerR = (4.5.dp + (1.5.dp * expand)).toPx()
    val cx = (size.width * fraction).coerceIn(outerR, size.width - outerR)
    drawCircle(color = Color(0x44F472B6), radius = outerR, center = Offset(cx, cy))
    drawCircle(color = if (lightSurface) Color(0xFFF472B6) else Color.White, radius = innerR, center = Offset(cx, cy))
}

private fun DrawScope.drawCatEarSeekBar(
    fraction: Float,
    expand: Float,
    lightSurface: Boolean,
    introRange: ClosedFloatingPointRange<Float>?,
    outroRange: ClosedFloatingPointRange<Float>?,
) {
    val cy = size.height / 2f
    val barH = (4.dp + (2.dp * expand)).toPx()
    val r = barH / 2f
    drawRoundRect(
        color = if (lightSurface) Color(0xFF1E293B).copy(alpha = 0.14f) else Color.White.copy(alpha = 0.18f),
        topLeft = Offset(0f, cy - r),
        size = Size(size.width, barH),
        cornerRadius = CornerRadius(r, r),
    )
    val fillW = (size.width * fraction).coerceIn(barH, size.width)
    drawRoundRect(
        brush = Brush.horizontalGradient(
            colors = listOf(Color(0xFF34D399), Color(0xFF60A5FA), Color(0xFFF472B6)),
            startX = 0f,
            endX = fillW.coerceAtLeast(1f),
        ),
        topLeft = Offset(0f, cy - r),
        size = Size(fillW, barH),
        cornerRadius = CornerRadius(r, r),
    )
    // 猫耳萌系专属暖杏琥珀片头/片尾区间（圆润小圆点端点，位于猫耳滑块之下）
    drawStyledSkipRange(introRange, 0f, barH, Color(0xC8FBBF24), Color(0xFFFEF08A), roundTickDot = true)
    drawStyledSkipRange(outroRange, 0f, barH, Color(0xC8FBBF24), Color(0xFFFEF08A), roundTickDot = true)

    // 迷你猫耳剪影滑块
    val s = (7.8.dp + (2.dp * expand)).toPx()
    val cx = (size.width * fraction).coerceIn(s, size.width - s)
    val catPath = Path().apply {
        moveTo(cx - s * 0.72f, cy + s * 0.52f)
        quadraticTo(cx - s * 0.92f, cy, cx - s * 0.74f, cy - s * 0.72f)
        lineTo(cx - s * 0.30f, cy - s * 0.42f)
        quadraticTo(cx, cy - s * 0.54f, cx + s * 0.30f, cy - s * 0.42f)
        lineTo(cx + s * 0.74f, cy - s * 0.72f)
        quadraticTo(cx + s * 0.92f, cy, cx + s * 0.72f, cy + s * 0.52f)
        quadraticTo(cx, cy + s * 0.85f, cx - s * 0.72f, cy + s * 0.52f)
        close()
    }
    drawPath(path = catPath, color = Color(0x5534D399), style = Stroke(width = 2.5.dp.toPx()))
    drawPath(path = catPath, color = Color(0xFF86EFAC))

    val playPath = Path().apply {
        moveTo(cx - s * 0.16f, cy - s * 0.24f)
        lineTo(cx + s * 0.30f, cy + s * 0.04f)
        lineTo(cx - s * 0.16f, cy + s * 0.32f)
        close()
    }
    drawPath(path = playPath, color = Color(0xFF3B82F6))
}
