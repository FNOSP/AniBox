package com.anibox.mobile.ui.library

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors
import java.time.LocalTime
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal enum class SchedulePeriod(
    val title: String,
    val accentLight: Color,
    val accentDark: Color,
    val brushLight: Color,
    val brushDark: Color,
    val highlightBgLight: Color,
    val highlightBgDark: Color,
    val lineLight: Color,
    val lineDark: Color,
) {
    MORNING(
        title = "上午",
        accentLight = Color(0xFFE89A2E),
        accentDark = Color(0xFFFFCA62),
        brushLight = Color(0xFFFDE08D),
        brushDark = Color(0x99E8B34A),
        highlightBgLight = Color(0xFFFAF7EE),
        highlightBgDark = Color(0x22E8B34A),
        lineLight = Color(0xFFF1D494),
        lineDark = Color(0x66FFCA62),
    ),
    AFTERNOON(
        title = "下午",
        accentLight = Color(0xFF4F8FF6),
        accentDark = Color(0xFF7CB4FF),
        brushLight = Color(0xFF93C5FD),
        brushDark = Color(0x995C9BFF),
        highlightBgLight = Color(0xFFF2F7FF),
        highlightBgDark = Color(0x225C9BFF),
        lineLight = Color(0xFFBBD6FC),
        lineDark = Color(0x667CB4FF),
    ),
    EVENING(
        title = "晚间",
        accentLight = Color(0xFF8B6CF6),
        accentDark = Color(0xFFB794F6),
        brushLight = Color(0xFFC4B5FD),
        brushDark = Color(0x999F7AEA),
        highlightBgLight = Color(0xFFF6F3FE),
        highlightBgDark = Color(0x229F7AEA),
        lineLight = Color(0xFFD4C9FA),
        lineDark = Color(0x66B794F6),
    ),
}

internal fun currentSchedulePeriod(now: LocalTime = LocalTime.now()): SchedulePeriod {
    val h = now.hour
    return when {
        h in 5..11 -> SchedulePeriod.MORNING
        h in 12..17 -> SchedulePeriod.AFTERNOON
        else -> SchedulePeriod.EVENING
    }
}

/**
 * 判断今日某时段是否已过结束时间点（用于自动折叠）：
 * - 上午（05:00–11:59）：过了 12:00 自动折叠；
 * - 下午（12:00–17:59）：过了 18:00 自动折叠；
 * - 晚间（18:00–04:59）：当日最终档，不自动折叠。
 */
internal fun isSchedulePeriodPassed(
    period: SchedulePeriod,
    now: LocalTime = LocalTime.now(),
): Boolean = when (period) {
    SchedulePeriod.MORNING -> now.hour >= 12
    SchedulePeriod.AFTERNOON -> now.hour >= 18
    SchedulePeriod.EVENING -> false
}

/**
 * 解析放送时间（如 "21:00"、"01:30"、"12:00 更新"）并归入上午 / 下午 / 晚间；
 * 深夜 00:00–04:59 及未标明具体时刻的条目统一归入晚间黄金档。
 */
internal fun resolvePeriodForAirTime(airTimeLabel: String): SchedulePeriod {
    val match = Regex("(\\d{1,2})\\s*[:：]\\s*(\\d{2})").find(airTimeLabel)
        ?: return SchedulePeriod.EVENING
    val hour = match.groupValues[1].toIntOrNull() ?: return SchedulePeriod.EVENING
    return when {
        hour in 5..11 -> SchedulePeriod.MORNING
        hour in 12..17 -> SchedulePeriod.AFTERNOON
        else -> SchedulePeriod.EVENING
    }
}

/**
 * 追番排期时段折叠标题行（对齐参考图：上午/下午/晚间 + 太阳/云/弯月插画 + 手绘彩笔底线 + 共 N 部 + 折叠箭头）。
 */
@Composable
internal fun SchedulePeriodHeader(
    period: SchedulePeriod,
    count: Int,
    expanded: Boolean,
    highlighted: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val accent = if (palette.isDark) period.accentDark else period.accentLight
    val brushColor = if (palette.isDark) period.brushDark else period.brushLight
    val rowBg = if (highlighted) {
        if (palette.isDark) period.highlightBgDark else period.highlightBgLight
    } else {
        Color.Transparent
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(rowBg)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onToggle,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PeriodDecorEmblem(period = period, modifier = Modifier.size(28.dp))

            Box(contentAlignment = Alignment.BottomStart) {
                Canvas(
                    modifier = Modifier
                        .width(50.dp)
                        .height(7.dp)
                        .padding(bottom = 1.dp),
                ) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                brushColor.copy(alpha = 0.90f),
                                brushColor.copy(alpha = 0.45f),
                            ),
                        ),
                        topLeft = Offset(0f, size.height * 0.15f),
                        size = Size(size.width, size.height * 0.78f),
                        cornerRadius = CornerRadius(size.height, size.height),
                    )
                }
                Text(
                    text = period.title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                    modifier = Modifier.padding(bottom = 2.dp, start = 2.dp, end = 4.dp),
                )
            }

            SparkleStar(color = accent, modifier = Modifier.size(12.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "共 $count 部",
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                color = palette.text2,
            )
            val arrowRotation by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                label = "schedulePeriodArrowRotation",
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = palette.text2,
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { rotationZ = arrowRotation },
            )
        }
    }
}

@Composable
private fun PeriodDecorEmblem(
    period: SchedulePeriod,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        when (period) {
            SchedulePeriod.MORNING -> {
                val cx = w * 0.50f
                val cy = h * 0.52f
                val r = w * 0.24f
                val rayColor = Color(0xFFE88F3C)
                for (i in 0 until 8) {
                    val angle = i * (PI / 4.0)
                    val sx = cx + (r * 1.32f) * cos(angle).toFloat()
                    val sy = cy + (r * 1.32f) * sin(angle).toFloat()
                    val ex = cx + (r * 1.78f) * cos(angle).toFloat()
                    val ey = cy + (r * 1.78f) * sin(angle).toFloat()
                    drawLine(
                        color = rayColor,
                        start = Offset(sx, sy),
                        end = Offset(ex, ey),
                        strokeWidth = w * 0.065f,
                        cap = StrokeCap.Round,
                    )
                }
                drawCircle(color = Color(0xFFFFDF7E), radius = r, center = Offset(cx, cy))
                drawCircle(
                    color = rayColor,
                    radius = r,
                    center = Offset(cx, cy),
                    style = Stroke(width = w * 0.06f),
                )
            }

            SchedulePeriod.AFTERNOON -> {
                val sunCenter = Offset(w * 0.62f, h * 0.38f)
                val sunR = w * 0.20f
                for (i in -2..2) {
                    val angle = (-PI / 2.0) + i * 0.62
                    drawLine(
                        color = Color(0xFFE89844),
                        start = Offset(
                            sunCenter.x + sunR * 1.25f * cos(angle).toFloat(),
                            sunCenter.y + sunR * 1.25f * sin(angle).toFloat(),
                        ),
                        end = Offset(
                            sunCenter.x + sunR * 1.65f * cos(angle).toFloat(),
                            sunCenter.y + sunR * 1.65f * sin(angle).toFloat(),
                        ),
                        strokeWidth = w * 0.055f,
                        cap = StrokeCap.Round,
                    )
                }
                drawCircle(color = Color(0xFFFFDF7E), radius = sunR, center = sunCenter)
                drawCircle(
                    color = Color(0xFFE89844),
                    radius = sunR,
                    center = sunCenter,
                    style = Stroke(width = w * 0.05f),
                )
                val cloudPath = Path().apply {
                    addOval(Rect(w * 0.14f, h * 0.46f, w * 0.56f, h * 0.84f))
                    addOval(Rect(w * 0.34f, h * 0.40f, w * 0.72f, h * 0.80f))
                    addOval(Rect(w * 0.50f, h * 0.52f, w * 0.84f, h * 0.84f))
                }
                drawPath(path = cloudPath, color = Color(0xFFF6FAFF))
                drawRoundRect(
                    color = Color(0xFF9BBFF5),
                    topLeft = Offset(w * 0.15f, h * 0.52f),
                    size = Size(w * 0.68f, h * 0.32f),
                    cornerRadius = CornerRadius(h * 0.18f, h * 0.18f),
                    style = Stroke(width = w * 0.055f),
                )
            }

            SchedulePeriod.EVENING -> {
                val moonPath = Path().apply {
                    moveTo(w * 0.52f, h * 0.14f)
                    cubicTo(w * 0.14f, h * 0.22f, w * 0.08f, h * 0.68f, w * 0.34f, h * 0.84f)
                    cubicTo(w * 0.56f, h * 0.96f, w * 0.80f, h * 0.82f, w * 0.84f, h * 0.64f)
                    cubicTo(w * 0.60f, h * 0.72f, w * 0.38f, h * 0.54f, w * 0.42f, h * 0.30f)
                    cubicTo(w * 0.44f, h * 0.22f, w * 0.48f, h * 0.17f, w * 0.52f, h * 0.14f)
                    close()
                }
                drawPath(path = moonPath, color = Color(0xFFFBE185))
                drawPath(
                    path = moonPath,
                    color = Color(0xFF7B7792),
                    style = Stroke(width = w * 0.05f, cap = StrokeCap.Round),
                )
                drawSparklePath(
                    cx = w * 0.76f,
                    cy = h * 0.30f,
                    r = w * 0.13f,
                    color = Color(0xFFFBE185),
                )
            }
        }
    }
}

@Composable
private fun SparkleStar(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        drawSparklePath(
            cx = size.width / 2f,
            cy = size.height / 2f,
            r = size.minDimension * 0.46f,
            color = color,
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSparklePath(
    cx: Float,
    cy: Float,
    r: Float,
    color: Color,
) {
    val path = Path().apply {
        moveTo(cx, cy - r)
        quadraticTo(cx, cy, cx + r, cy)
        quadraticTo(cx, cy, cx, cy + r)
        quadraticTo(cx, cy, cx - r, cy)
        quadraticTo(cx, cy, cx, cy - r)
        close()
    }
    drawPath(path = path, color = color)
}
