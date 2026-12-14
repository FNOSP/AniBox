package com.anibox.mobile.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 全站统一氛围玻璃微透背景（1:1 对齐首页 HomeShowcaseLayout 的深/浅玻璃微透氛围底）：
 * - 底层：与首页逐字节一致的底色（深色 #141C2B / 浅色 #E7EFFC）
 * - 中层：多组超大半径柔和弥散彩光（青蓝 / 淡紫 / 柔粉），还原首页 62dp 模糊海报的微光层次
 * - 顶层：与首页逐字节一致的整屏半透明玻璃雾罩（浅色通透柔光白雾 / 深色通透深海蓝灰雾）
 */
@Composable
fun AtmosphereBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (palette.isDark) Color(0xFF141C2B) else Color(0xFFE7EFFC)),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // 1. 左上柔和青蓝弥散光
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF5EC8E8).copy(alpha = if (palette.isDark) 0.34f else 0.36f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.18f, size.height * 0.16f),
                    radius = size.width * 0.95f,
                ),
                radius = size.width * 0.95f,
                center = Offset(size.width * 0.18f, size.height * 0.16f),
            )
            // 2. 右上品牌蓝紫弥散光
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF7B8FE8).copy(alpha = if (palette.isDark) 0.38f else 0.32f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.82f, size.height * 0.24f),
                    radius = size.width * 1.05f,
                ),
                radius = size.width * 1.05f,
                center = Offset(size.width * 0.82f, size.height * 0.24f),
            )
            // 3. 中部柔紫粉光晕
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFC77BD8).copy(alpha = if (palette.isDark) 0.22f else 0.24f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.32f, size.height * 0.56f),
                    radius = size.width * 0.92f,
                ),
                radius = size.width * 0.92f,
                center = Offset(size.width * 0.32f, size.height * 0.56f),
            )
            // 4. 右下暖粉/深紫光晕
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFF58EB5).copy(alpha = if (palette.isDark) 0.18f else 0.22f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.85f, size.height * 0.78f),
                    radius = size.width * 0.95f,
                ),
                radius = size.width * 0.95f,
                center = Offset(size.width * 0.85f, size.height * 0.78f),
            )
        }
        // 整屏柔和半透明玻璃雾罩（与首页 HomeShowcaseLayout.kt:186-198 逐字节一致）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (palette.isDark) {
                        Brush.verticalGradient(
                            0f to Color(0x66162033),
                            0.45f to Color(0x94131B2B),
                            1f to Color(0xBA0F1624),
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color(0x6AEBF2FC),
                            0.45f to Color(0x9CEEF3FA),
                            1f to Color(0xBCE8EEF9),
                        )
                    }
                ),
        )
        content()
    }
}

/**
 * 全站统一「液态玻璃」表面修饰符：
 * - 通透中性玻璃底（浅色 28%/42% 白、深色 8%/14% 白，绝不做死白/死黑实心块）；
 * - 顶部 45° 柔光内高光 + 极细环绕内描边（无外投影，完美融入氛围模糊底）。
 */
fun Modifier.liquidGlassSurface(
    cornerRadius: Dp = 14.dp,
    isDark: Boolean,
    strong: Boolean = false,
    accentBorder: Color? = null,
): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    val fill = if (isDark) {
        Color.White.copy(alpha = if (strong) 0.14f else 0.08f)
    } else {
        Color.White.copy(alpha = if (strong) 0.42f else 0.28f)
    }
    val topHighlight = if (isDark) Color.White.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.88f)
    val edgeBorder = accentBorder ?: if (isDark) Color.White.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.62f)
    return this
        .clip(shape)
        .background(fill)
        .drawWithContent {
            drawContent()
            val r = cornerRadius.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
            drawRoundRect(
                brush = Brush.verticalGradient(
                    0f to topHighlight,
                    0.38f to Color.Transparent,
                    0.85f to Color.Transparent,
                    1f to topHighlight.copy(alpha = if (isDark) 0.10f else 0.30f),
                ),
                topLeft = Offset(0.5f, 0.5f),
                size = Size(size.width - 1f, size.height - 1f),
                cornerRadius = CornerRadius(r, r),
                style = Stroke(width = 1.dp.toPx()),
            )
            drawRoundRect(
                color = edgeBorder,
                topLeft = Offset(0.5f, 0.5f),
                size = Size(size.width - 1f, size.height - 1f),
                cornerRadius = CornerRadius(r, r),
                style = Stroke(width = if (accentBorder != null) 1.2.dp.toPx() else 0.8.dp.toPx()),
            )
        }
}

/**
 * 全站统一液态玻璃卡片容器（自动复用 liquidGlassSurface）。
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    strong: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = modifier.liquidGlassSurface(
            cornerRadius = cornerRadius,
            isDark = palette.isDark,
            strong = strong,
        ),
        content = content,
    )
}

/**
 * 右上角圆形毛玻璃深浅模式切换按钮（太阳 / 月亮图标）。
 */
@Composable
fun ThemeToggleButton(
    isDark: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (isDark) Color(0x66121212) else Color(0xA6F4F5F7)
    val border = if (isDark) Color.White.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.08f)
    val iconTint = if (isDark) Color.White else Color.Black
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, border, CircleShape)
            .clickable(onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
            contentDescription = if (isDark) "切换浅色" else "切换深色",
            tint = iconTint,
            modifier = Modifier.size(20.dp),
        )
    }
}
