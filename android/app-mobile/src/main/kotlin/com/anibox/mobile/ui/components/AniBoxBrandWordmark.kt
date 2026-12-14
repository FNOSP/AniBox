package com.anibox.mobile.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.anibox.mobile.R

private val Baloo2BrandFont = FontFamily(
    Font(R.font.baloo2_extrabold, FontWeight.ExtraBold),
)

/**
 * 1:1 复刻桌面端 TitleBar.tsx:206-223 + 36-logo.css 的彩色 AniBox 品牌字标：
 * - 字体：原版内嵌 Baloo 2 ExtraBold (800)
 * - 渐变：#5EC8E8 (0%) -> #7B8FE8 (33%) -> #C77BD8 (66%) -> #F58EB5 (100%)
 */
@Composable
fun AniBoxBrandWordmark(
    fontSize: TextUnit = 30.sp,
    modifier: Modifier = Modifier,
) {
    val brandBrush = Brush.horizontalGradient(
        colorStops = arrayOf(
            0.00f to Color(0xFF5EC8E8),
            0.33f to Color(0xFF7B8FE8),
            0.66f to Color(0xFFC77BD8),
            1.00f to Color(0xFFF58EB5),
        )
    )
    Text(
        text = "AniBox",
        style = TextStyle(
            brush = brandBrush,
            fontFamily = Baloo2BrandFont,
            fontSize = fontSize,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.5.sp,
        ),
        modifier = modifier,
    )
}
