package com.anibox.tv.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Apple TV (tvOS) 浅灰半透毛玻璃层次定义：
 * - [BAR]：顶部悬浮导航胶囊等浮于明亮海报/深冷画布之上的通透浅灰磨砂条；
 * - [PANEL]：设置面板、登录双栏、扫码引导卡片等大面积浅灰半透玻璃面板；
 * - [CARD]：直播频道卡、搜索键盘键、列表项等常规浅灰半透卡片；
 * - [PILL]：次要胶囊按钮、详情药丸、角标等轻盈浅灰玻璃控件。
 */
enum class TvGlassLevel {
    BAR,
    PANEL,
    CARD,
    PILL,
}

/**
 * 全站柔和中性浅冷灰氛围画布（替代实心死黑底）：
 * - 基色取中性冷石墨灰 `#1C1F26`，叠加左上大面积银白冷雾径向光与右下柔和微光；
 * - 零彩色色偏（所有色相留给影视海报本身），让叠于其上的浅灰半透玻璃容器自然显出通透层次。
 */
@Composable
fun TvGlassAmbientCanvas(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF1C1F26))
            .drawBehind {
                val w = size.width
                val h = size.height
                // 左上主冷银柔光（营造 Apple tvOS 轻盈透亮空间感）
                drawCircle(
                    brush = Brush.radialGradient(
                        0.00f to Color(0x38EEF3FC),
                        0.45f to Color(0x1ACFD8E8),
                        1.00f to Color.Transparent,
                        center = Offset(w * 0.16f, -h * 0.08f),
                        radius = w * 0.72f,
                    ),
                    radius = w * 0.72f,
                    center = Offset(w * 0.16f, -h * 0.08f),
                )
                // 右上柔和补光
                drawCircle(
                    brush = Brush.radialGradient(
                        0.00f to Color(0x22DCE4F2),
                        0.55f to Color(0x0CC4CEE0),
                        1.00f to Color.Transparent,
                        center = Offset(w * 0.88f, h * 0.10f),
                        radius = w * 0.56f,
                    ),
                    radius = w * 0.56f,
                    center = Offset(w * 0.88f, h * 0.10f),
                )
                // 底部微弱水平雾感回弹
                drawCircle(
                    brush = Brush.radialGradient(
                        0.00f to Color(0x1AD2DBE9),
                        0.60f to Color.Transparent,
                        center = Offset(w * 0.50f, h * 1.12f),
                        radius = w * 0.65f,
                    ),
                    radius = w * 0.65f,
                    center = Offset(w * 0.50f, h * 1.12f),
                )
            },
    )
}

/**
 * 统一的浅灰半透玻璃表面修饰器（垂直双段浅灰半透渐变 + 顶亮底柔玻璃折射高光细描边）。
 */
fun Modifier.tvFrostedGlass(
    shape: Shape,
    level: TvGlassLevel = TvGlassLevel.PANEL,
    borderWidth: Dp = 1.dp,
): Modifier {
    val fillColors = when (level) {
        TvGlassLevel.BAR -> listOf(
            Color(0x7A737B8A),
            Color(0x66565D6B),
        )
        TvGlassLevel.PANEL -> listOf(
            Color(0x3BE3E9F4),
            Color(0x24A9B3C5),
        )
        TvGlassLevel.CARD -> listOf(
            Color(0x30E4EAF5),
            Color(0x1DB0BACB),
        )
        TvGlassLevel.PILL -> listOf(
            Color(0x528A92A2),
            Color(0x3D6A7282),
        )
    }
    val borderColors = when (level) {
        TvGlassLevel.BAR -> listOf(
            Color(0x5CFFFFFF),
            Color(0x24FFFFFF),
        )
        TvGlassLevel.PANEL -> listOf(
            Color(0x45FFFFFF),
            Color(0x1AFFFFFF),
        )
        TvGlassLevel.CARD -> listOf(
            Color(0x38FFFFFF),
            Color(0x16FFFFFF),
        )
        TvGlassLevel.PILL -> listOf(
            Color(0x4DFFFFFF),
            Color(0x1EFFFFFF),
        )
    }
    return this
        .clip(shape)
        .background(Brush.verticalGradient(fillColors))
        .border(
            width = borderWidth,
            brush = Brush.verticalGradient(borderColors),
            shape = shape,
        )
}

/**
 * Apple tvOS 风格滚动容器上下边缘柔和透明羽化（`BlendMode.DstIn` Smoothstep 渐隐）：
 * - 彻底消除滚动容器顶/底“一刀硬切”的丑陋截断感，让超出卡片如雾般自然消融进浅灰氛围画布；
 * - [topClearance] 为顶部完全消融安全带（例如顶栏下方区域），防止向上滚出的内容与顶部悬浮导航打架；
 * - 当上下均无需羽化（未滚离顶且无下溢）时自动关闭离屏合成，零额外 GPU 开销。
 */
fun Modifier.tvVerticalFadingEdge(
    topFadeHeight: Dp = 36.dp,
    bottomFadeHeight: Dp = 48.dp,
    topClearance: Dp = 0.dp,
    topStrengthProvider: () -> Float = { 1f },
    bottomStrengthProvider: () -> Float = { 1f },
): Modifier = this
    .graphicsLayer {
        val topS = topStrengthProvider().coerceIn(0f, 1f)
        val botS = bottomStrengthProvider().coerceIn(0f, 1f)
        compositingStrategy = if (topS > 0.002f || botS > 0.002f) {
            CompositingStrategy.Offscreen
        } else {
            CompositingStrategy.Auto
        }
    }
    .drawWithContent {
        drawContent()
        val topS = topStrengthProvider().coerceIn(0f, 1f)
        val botS = bottomStrengthProvider().coerceIn(0f, 1f)
        if (topS <= 0.002f && botS <= 0.002f) return@drawWithContent

        val h = size.height
        if (h <= 4f) return@drawWithContent

        // 顶部柔和 Smoothstep 渐隐（可选顶栏安全消融带）
        if (topS > 0.002f && topFadeHeight > 0.dp) {
            val clearPx = topClearance.toPx().coerceIn(0f, h * 0.35f)
            val fadePx = topFadeHeight.toPx().coerceAtMost((h - clearPx) * 0.45f)
            val totalTop = clearPx + fadePx
            if (totalTop > 1f) {
                val cStart = (clearPx / totalTop).coerceIn(0f, 0.92f)
                val span = (1f - cStart).coerceAtLeast(0.01f)
                // 随着 topS 0→1 渐进压低透明区最低 alpha，确保刚起步 1px 滚动也不突变闪烁
                val minAlpha = 1f - topS
                fun topColor(t: Float): Color {
                    val smooth = t * t * (3f - 2f * t)
                    return Color.Black.copy(alpha = (minAlpha + (1f - minAlpha) * smooth).coerceIn(0f, 1f))
                }
                val stops = mutableListOf<Pair<Float, Color>>()
                stops += 0f to topColor(0f)
                if (cStart > 0.005f) {
                    stops += cStart to topColor(0f)
                }
                stops += (cStart + span * 0.22f) to topColor(0.22f)
                stops += (cStart + span * 0.48f) to topColor(0.48f)
                stops += (cStart + span * 0.74f) to topColor(0.74f)
                stops += 1f to Color.Black
                drawRect(
                    brush = Brush.verticalGradient(
                        colorStops = stops.toTypedArray(),
                        startY = 0f,
                        endY = totalTop,
                    ),
                    topLeft = Offset.Zero,
                    size = Size(size.width, totalTop),
                    blendMode = BlendMode.DstIn,
                )
            }
        }

        // 底部柔和 Smoothstep 渐隐
        if (botS > 0.002f && bottomFadeHeight > 0.dp) {
            val fadePx = bottomFadeHeight.toPx().coerceAtMost(h * 0.40f)
            if (fadePx > 1f) {
                val startY = h - fadePx
                val minAlpha = 1f - botS
                fun botColor(t: Float): Color {
                    val smooth = t * t * (3f - 2f * t)
                    return Color.Black.copy(alpha = (1f - (1f - minAlpha) * smooth).coerceIn(0f, 1f))
                }
                drawRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Black,
                        0.26f to botColor(0.26f),
                        0.54f to botColor(0.54f),
                        0.80f to botColor(0.80f),
                        1.00f to botColor(1f),
                        startY = startY,
                        endY = h,
                    ),
                    topLeft = Offset(0f, startY),
                    size = Size(size.width, fadePx),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
    }

/** 绑定 [ScrollState] 的精确渐进上下羽化（顶部随滚动距离连续淡入，底部随触底连续淡出）。 */
fun Modifier.tvVerticalFadingEdge(
    scrollState: ScrollState,
    topFadeHeight: Dp = 44.dp,
    bottomFadeHeight: Dp = 54.dp,
    topClearance: Dp = 0.dp,
    rampPx: Float = 56f,
): Modifier = tvVerticalFadingEdge(
    topFadeHeight = topFadeHeight,
    bottomFadeHeight = bottomFadeHeight,
    topClearance = topClearance,
    topStrengthProvider = {
        val v = scrollState.value.toFloat()
        if (v <= 0f) 0f else (v / rampPx).coerceIn(0f, 1f)
    },
    bottomStrengthProvider = {
        val max = scrollState.maxValue
        if (max <= 0 || max == Int.MAX_VALUE) {
            0f
        } else {
            val rem = (max - scrollState.value).toFloat()
            if (rem <= 0f) 0f else (rem / rampPx).coerceIn(0f, 1f)
        }
    },
)

/** 绑定 [LazyListState] 的丝滑动画上下羽化。 */
fun Modifier.tvVerticalFadingEdge(
    listState: LazyListState,
    topFadeHeight: Dp = 28.dp,
    bottomFadeHeight: Dp = 44.dp,
    topClearance: Dp = 0.dp,
): Modifier = composed {
    val showTop by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val showBottom by remember(listState) { derivedStateOf { listState.canScrollForward } }
    val topAlpha by animateFloatAsState(
        targetValue = if (showTop) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "lazy_list_top_fade",
    )
    val bottomAlpha by animateFloatAsState(
        targetValue = if (showBottom) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "lazy_list_bot_fade",
    )
    tvVerticalFadingEdge(
        topFadeHeight = topFadeHeight,
        bottomFadeHeight = bottomFadeHeight,
        topClearance = topClearance,
        topStrengthProvider = { topAlpha },
        bottomStrengthProvider = { bottomAlpha },
    )
}

/** 绑定 [LazyGridState] 的丝滑动画上下羽化。 */
fun Modifier.tvVerticalFadingEdge(
    gridState: LazyGridState,
    topFadeHeight: Dp = 28.dp,
    bottomFadeHeight: Dp = 44.dp,
    topClearance: Dp = 0.dp,
): Modifier = composed {
    val showTop by remember(gridState) { derivedStateOf { gridState.canScrollBackward } }
    val showBottom by remember(gridState) { derivedStateOf { gridState.canScrollForward } }
    val topAlpha by animateFloatAsState(
        targetValue = if (showTop) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "lazy_grid_top_fade",
    )
    val bottomAlpha by animateFloatAsState(
        targetValue = if (showBottom) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "lazy_grid_bot_fade",
    )
    tvVerticalFadingEdge(
        topFadeHeight = topFadeHeight,
        bottomFadeHeight = bottomFadeHeight,
        topClearance = topClearance,
        topStrengthProvider = { topAlpha },
        bottomStrengthProvider = { bottomAlpha },
    )
}
