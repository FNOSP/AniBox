package com.anibox.mobile.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import java.util.Locale

/**
 * 桌面端 mpv ModernGlass (`modernz.conf`) 同款配色与液态玻璃样式常量。
 */
internal object PlayerGlassTokens {
    val PanelBase = Color(0x9C17181C)       // glass_color=#17181C 半透深灰玻璃
    val PillBase = Color(0x8817181C)        // 顶栏/手势胶囊略轻透
    val TopHighlight = Color(0x28FFFFFF)    // 45° 顶部柔光高光
    val BorderColor = Color(0x22FFFFFF)     // glass_border_opacity 细描边
    val SeekFg = Color(0xFFF7E1E2)          // modernz.conf seekbarfg_color=#F7E1E2
    val SeekBg = Color(0x5A999999)          // modernz.conf seekbarbg_color=#999999
    val MutedText = Color(0xFFC4CCD8)       // 亮色画面下同样清晰的柔灰文字
    val ActiveChipBg = Color(0x38FFFFFF)
}

/**
 * 对照桌面端 ModernGlass 的悬浮暗色液态玻璃面板修饰符。
 */
internal fun Modifier.mpvGlassPanel(
    cornerRadius: Dp = 24.dp,
    baseColor: Color = PlayerGlassTokens.PanelBase,
): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    return this
        .clip(shape)
        .background(baseColor, shape)
        .drawWithContent {
            val r = cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
            drawRoundRect(
                brush = Brush.verticalGradient(
                    0f to PlayerGlassTokens.TopHighlight,
                    0.38f to Color.Transparent,
                    1f to Color(0x0AFFFFFF),
                ),
                cornerRadius = CornerRadius(r, r),
            )
            drawContent()
            val stroke = 0.85.dp.toPx()
            val half = stroke / 2f
            drawRoundRect(
                color = PlayerGlassTokens.BorderColor,
                topLeft = Offset(half, half),
                size = Size(size.width - stroke, size.height - stroke),
                cornerRadius = CornerRadius((r - half).coerceAtLeast(0f), (r - half).coerceAtLeast(0f)),
                style = Stroke(width = stroke),
            )
        }
}

@Composable
internal fun MpvControlButton(
    onClick: () -> Unit,
    size: Dp = 36.dp,
    active: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(if (active) PlayerGlassTokens.ActiveChipBg else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

internal fun formatPlayerTime(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0L)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
