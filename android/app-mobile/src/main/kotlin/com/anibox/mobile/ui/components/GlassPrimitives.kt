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
 * 氛围渐变背景（对齐参考图深/浅双模式的通透蓝绿柔光底）。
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
            .background(
                if (palette.isDark) {
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF162033), Color(0xFF141C2B), Color(0xFF0F1624))
                    )
                } else {
                    Brush.verticalGradient(
                        colors = listOf(palette.bgTop, palette.bgMid, palette.bgBottom)
                    )
                }
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.bgGlow.copy(alpha = if (palette.isDark) 0.30f else 0.22f), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.22f),
                    radius = size.width * 1.15f,
                ),
                radius = size.width * 1.15f,
                center = Offset(size.width * 0.5f, size.height * 0.22f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.bgGlowSecondary.copy(alpha = if (palette.isDark) 0.18f else 0.14f), Color.Transparent),
                    center = Offset(size.width * 0.85f, size.height * 0.78f),
                    radius = size.width * 0.9f,
                ),
                radius = size.width * 0.9f,
                center = Offset(size.width * 0.85f, size.height * 0.78f),
            )
        }
        // 对齐主页 HomeShowcaseLayout 的深海蓝灰/浅雾通透罩层
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (palette.isDark) {
                        Brush.verticalGradient(
                            0f to Color(0x52162033),
                            0.45f to Color(0x82131B2B),
                            1f to Color(0xA80F1624),
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color(0x38EBF2FC),
                            0.5f to Color(0x4CEEF3FA),
                            1f to Color(0x5CE8EEF9),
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
