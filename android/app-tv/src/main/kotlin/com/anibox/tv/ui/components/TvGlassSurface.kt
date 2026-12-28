package com.anibox.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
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
