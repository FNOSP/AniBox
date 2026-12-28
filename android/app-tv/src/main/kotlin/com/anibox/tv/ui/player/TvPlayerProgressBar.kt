package com.anibox.tv.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Prime 风格进度条行（对标 izuko-tv TvPlayerProgressRow + TvProgressTrackView）：
 * - 整行是一个独立焦点节点：未聚焦时圆点隐藏，聚焦时纯白圆点出现（示焦即圆点本身，无多余外框）；
 * - 左侧显示当前播放时间，右侧平时显示 `-剩余时间`（拖拽预览中切为总时长，并用透明占位定宽防抖）；
 * - 轨道自绘 6dp 圆头进度条 + 智能片头/片尾章节标记点；
 * - 拖拽预览中已播白段留在原位、纯白圆点脱离滑动，并在圆点上方浮出时间与相对差值预览气泡。
 */
@Composable
internal fun TvPlayerProgressRow(
    positionSec: Double,
    durationSec: Double,
    isScrubbing: Boolean,
    scrubTargetSec: Double,
    chapterRatios: List<Float>,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    val safeDuration = durationSec.coerceAtLeast(0.0)
    val playRatio = if (safeDuration > 0.5) (positionSec / safeDuration).toFloat().coerceIn(0f, 1f) else 0f
    val thumbRatio = if (isScrubbing && safeDuration > 0.5) {
        (scrubTargetSec / safeDuration).toFloat().coerceIn(0f, 1f)
    } else {
        playRatio
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { if (it.isFocused) onFocused() }
            .focusable(interactionSource = interactionSource),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧当前播放位置（拖拽预览期间保持原位参照）
        Text(
            text = formatClock(positionSec),
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )

        // 中间全宽自绘轨道 + 圆点上方预览气泡
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 18.dp)
                .height(34.dp),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val trackH = 8.dp.toPx()
                val inset = 2.dp.toPx()
                val thumbSlot = 16.dp.toPx()
                val thumbRadius = 11.dp.toPx()
                val chapterRadius = 3.dp.toPx()
                val top = (size.height - trackH) / 2f
                val trackW = (size.width - inset * 2f).coerceAtLeast(1f)
                val corner = CornerRadius(trackH / 2f, trackH / 2f)

                // 底轨（白 30%）
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.30f),
                    topLeft = Offset(inset, top),
                    size = Size(trackW, trackH),
                    cornerRadius = corner,
                )

                // 已播放段（拖拽中保留原位，纯白高亮）
                val playedW = (trackW * playRatio).coerceIn(0f, trackW)
                if (playedW > 0.5f) {
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(inset, top),
                        size = Size(playedW, trackH),
                        cornerRadius = corner,
                    )
                }

                // 拖拽预览偏移高亮段（白 55% 指示已拖范围）
                if (isScrubbing && abs(thumbRatio - playRatio) > 0.002f) {
                    val leftRatio = minOf(playRatio, thumbRatio)
                    val rightRatio = maxOf(playRatio, thumbRatio)
                    val segLeft = inset + trackW * leftRatio
                    val segW = (trackW * (rightRatio - leftRatio)).coerceAtLeast(2f)
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.58f),
                        topLeft = Offset(segLeft, top),
                        size = Size(segW, trackH),
                        cornerRadius = corner,
                    )
                }

                // 片头 / 片尾章节圆点标记
                for (r in chapterRatios) {
                    val clamped = r.coerceIn(0.01f, 0.99f)
                    drawCircle(
                        color = Color(0xFFFFD180).copy(alpha = 0.92f),
                        radius = chapterRadius,
                        center = Offset(inset + trackW * clamped, size.height / 2f),
                    )
                }

                // 圆点即示焦：未聚焦隐藏，聚焦或拖拽中出现
                if (focused || isScrubbing) {
                    val cx = thumbSlot / 2f + (size.width - thumbSlot) * thumbRatio
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.36f),
                        radius = thumbRadius + 1.2.dp.toPx(),
                        center = Offset(cx, size.height / 2f + 1.dp.toPx()),
                    )
                    drawCircle(
                        color = Color.White,
                        radius = thumbRadius,
                        center = Offset(cx, size.height / 2f),
                    )
                }
            }

            // 拖拽预览浮窗：紧贴圆点上方 10dp，水平跟随并夹紧不越出轨道边缘
            if (isScrubbing) {
                val deltaSec = (scrubTargetSec - positionSec).roundToInt()
                val deltaText = when {
                    deltaSec > 0 -> "+${formatDelta(deltaSec)}"
                    deltaSec < 0 -> "-${formatDelta(-deltaSec)}"
                    else -> ""
                }
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .layout { measurable, constraints ->
                            val bubble = measurable.measure(Constraints())
                            val gap = 12.dp.roundToPx()
                            val thumbSlot = 16.dp.toPx()
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                val cx = thumbSlot / 2f + (constraints.maxWidth - thumbSlot) * thumbRatio
                                val maxX = (constraints.maxWidth - bubble.width).coerceAtLeast(0)
                                val x = (cx - bubble.width / 2f).roundToInt().coerceIn(0, maxX)
                                bubble.place(x, -gap - bubble.height)
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xC2525967))
                            .border(0.8.dp, Color.White.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatClock(scrubTargetSec),
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (deltaText.isNotEmpty()) {
                            Text(
                                text = deltaText,
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }

        // 右侧时间：平时 `-剩余`，拖拽预览中切为总长，按 `-总长` 定宽防进度条晃动
        val widthPlaceholder = if (safeDuration > 0.5) "-${formatClock(safeDuration)}" else "00:00"
        val trailingText = when {
            safeDuration <= 0.5 -> "00:00"
            isScrubbing -> formatClock(safeDuration)
            else -> "-${formatClock((safeDuration - positionSec).coerceAtLeast(0.0))}"
        }
        Box(contentAlignment = Alignment.CenterEnd) {
            Text(
                text = widthPlaceholder,
                color = Color.Transparent,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = trailingText,
                color = Color.White.copy(alpha = 0.90f),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * 纯视频态贴底极细进度条（对标 izuko-tv TvIdleProgressBar）：
 * 全宽贴屏幕最底缘 2dp，无任何额外边框，不抢观影注意力。
 */
@Composable
internal fun TvIdleProgressBar(
    positionSec: Double,
    durationSec: Double,
    modifier: Modifier = Modifier,
) {
    val ratio = if (durationSec > 1.0) (positionSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp),
    ) {
        drawRect(color = Color.White.copy(alpha = 0.24f))
        val w = (size.width * ratio).coerceIn(0f, size.width)
        if (w > 0.5f) {
            drawRect(
                color = Color.White.copy(alpha = 0.85f),
                size = Size(w, size.height),
            )
        }
    }
}

internal fun formatClock(sec: Double): String {
    val total = sec.coerceAtLeast(0.0).toLong()
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

private fun formatDelta(absSec: Int): String {
    val m = absSec / 60
    val s = absSec % 60
    return if (m > 0) {
        String.format(Locale.US, "%d:%02d", m, s)
    } else {
        "${s}s"
    }
}
