package com.anibox.mobile.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
) {
    MORNING(
        title = "上午",
        accentLight = Color(0xFFE08A1E),
        accentDark = Color(0xFFFFC95C),
        brushLight = Color(0xFFFDE08D),
        brushDark = Color(0x88E8B34A),
    ),
    AFTERNOON(
        title = "下午",
        accentLight = Color(0xFF3B82F6),
        accentDark = Color(0xFF7CB4FF),
        brushLight = Color(0xFF93C5FD),
        brushDark = Color(0x885C9BFF),
    ),
    EVENING(
        title = "晚上",
        accentLight = Color(0xFF8B5CF6),
        accentDark = Color(0xFFB794F6),
        brushLight = Color(0xFFC4B5FD),
        brushDark = Color(0x889F7AEA),
    ),
    ALL_DAY(
        title = "当日放送",
        accentLight = Color(0xFF0EA5E9),
        accentDark = Color(0xFF7DD3FC),
        brushLight = Color(0xFFBAE6FD),
        brushDark = Color(0x8838BDF8),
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
 * 解析 Bangumi/TMDB 放送时间文案（如 "23:30"、"01:00"、"12:00 更新"）并归入对应时段。
 * 深夜 00:00–04:59 归入晚上档（符合日本深夜动画排期习惯）。
 */
internal fun resolvePeriodForAirTime(airTimeLabel: String): SchedulePeriod {
    val match = Regex("(\\d{1,2})\\s*[:：]\\s*(\\d{2})").find(airTimeLabel)
        ?: return SchedulePeriod.ALL_DAY
    val hour = match.groupValues[1].toIntOrNull() ?: return SchedulePeriod.ALL_DAY
    return when {
        hour in 5..11 -> SchedulePeriod.MORNING
        hour in 12..17 -> SchedulePeriod.AFTERNOON
        hour in 18..23 || hour in 0..4 -> SchedulePeriod.EVENING
        else -> SchedulePeriod.ALL_DAY
    }
}

/**
 * 追番排期时段头部装饰：
 * 复刻青空次元上午(暖太阳)/下午(云遮太阳)/晚上(弯月星辰) + 彩笔手绘下划线 + 四芒星点缀。
 */
@Composable
internal fun SchedulePeriodHeader(
    period: SchedulePeriod,
    count: Int,
    isCurrentPeriodToday: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val accent = if (palette.isDark) period.accentDark else period.accentLight
    val brushColor = if (palette.isDark) period.brushDark else period.brushLight

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PeriodDecorEmblem(period = period, modifier = Modifier.size(30.dp))

            Box(contentAlignment = Alignment.BottomStart) {
                // 彩笔手绘感底部高光笔触
                Canvas(
                    modifier = Modifier
                        .width(if (period == SchedulePeriod.ALL_DAY) 78.dp else 48.dp)
                        .height(8.dp)
                        .padding(bottom = 1.dp),
                ) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                brushColor.copy(alpha = 0.85f),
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
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                    modifier = Modifier.padding(bottom = 2.dp, start = 2.dp, end = 4.dp),
                )
            }

            // 精致四芒星点缀
            SparkleStar(color = accent, modifier = Modifier.size(13.dp))

            if (isCurrentPeriodToday) {
                Text(
                    text = "精彩放送中",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                )
            }
        }

        Text(
            text = "$count 部",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text2,
        )
    }
}

@Composable
internal fun ScheduleCaptionMoonIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.62f, h * 0.12f)
            cubicTo(w * 0.24f, h * 0.18f, w * 0.14f, h * 0.60f, w * 0.36f, h * 0.82f)
            cubicTo(w * 0.56f, h * 0.98f, w * 0.84f, h * 0.86f, w * 0.90f, h * 0.68f)
            cubicTo(w * 0.66f, h * 0.74f, w * 0.44f, h * 0.56f, w * 0.48f, h * 0.32f)
            cubicTo(w * 0.50f, h * 0.22f, w * 0.55f, h * 0.16f, w * 0.62f, h * 0.12f)
            close()
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = w * 0.09f, cap = StrokeCap.Round),
        )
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
                // 8 道暖阳短射线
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

            SchedulePeriod.AFTERNOON, SchedulePeriod.ALL_DAY -> {
                // 右上暖太阳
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
                // 前景白云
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
                // 柔和金黄弯月 + 右上小星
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
                // 右上星光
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
