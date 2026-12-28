package com.anibox.tv.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.tv.R
import com.anibox.tv.ui.theme.rememberReducedMotion

private val TvBaloo2BrandFont = FontFamily(
    Font(R.font.baloo2_extrabold, FontWeight.ExtraBold),
)

private val OfficialBrandBrush = Brush.horizontalGradient(
    colorStops = arrayOf(
        0.00f to Color(0xFF5EC8E8),
        0.33f to Color(0xFF7B8FE8),
        0.66f to Color(0xFFC77BD8),
        1.00f to Color(0xFFF58EB5),
    ),
)

/**
 * 1:1 复刻官网（Fntv-net/web/src/pages/home.html + 20-nav.css）与桌面端同源彩色品牌标识：
 * - 图标：官网原版彩色猫耳图标 `anibox_brand_icon.png`（与 `Fntv-net/public/assets/anibox-icon.png` 逐字节一致）；
 * - 字体：原版内嵌 `Baloo 2 ExtraBold (800)`（OFL 1.1）；
 * - 渐变：#5EC8E8 (0%) -> #7B8FE8 (33%) -> #C77BD8 (66%) -> #F58EB5 (100%)；
 * - 动效：与官网 `brandFloat` 7s ease-in-out 同款轻微上下浮动（低性能档位与减少动态效果模式自动静止）。
 */
@Composable
fun TvBrandLogo(
    modifier: Modifier = Modifier,
    iconSize: Dp = 36.dp,
    fontSize: TextUnit = 29.sp,
    showTvBadge: Boolean = true,
) {
    val reduced = rememberReducedMotion()
    val lite = LocalTvLitePerformance.current
    val floatOffsetDp = if (reduced || lite) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "tv_brand_float")
        val y by transition.animateFloat(
            initialValue = 0f,
            targetValue = -1.6f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3500, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "tv_brand_float_y",
        )
        y
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Image(
            painter = painterResource(id = R.drawable.anibox_brand_icon),
            contentDescription = "AniBox",
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(iconSize),
        )
        Text(
            text = "AniBox",
            style = TextStyle(
                brush = OfficialBrandBrush,
                fontFamily = TvBaloo2BrandFont,
                fontSize = fontSize,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.5.sp,
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.30f),
                    offset = Offset(0f, 1.5f),
                    blurRadius = 6f,
                ),
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            modifier = Modifier.graphicsLayer {
                translationY = floatOffsetDp * density
            },
        )
        if (showTvBadge) {
            Text(
                text = "TV",
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.94f),
                    fontFamily = TvBaloo2BrandFont,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.6.sp,
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                ),
                modifier = Modifier
                    .tvFrostedGlass(
                        shape = RoundedCornerShape(8.dp),
                        level = TvGlassLevel.PILL,
                        borderWidth = 0.8.dp,
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}
