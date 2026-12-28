package com.anibox.tv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Apple TV (tvOS) 同心圆圆角与安全区间距规范。
 * 遵循 3 米观影距离 10-Foot UI 视觉尺度，外层容器圆角 = 内层圆角 + 内边距。
 */
object TvMetrics {
    val OverscanHorizontal = 48.dp
    val OverscanVertical = 28.dp
    val TopBarClearance = 92.dp

    val RadiusSm = 10.dp
    val RadiusMd = 14.dp
    val RadiusLg = 18.dp
    val RadiusXl = 24.dp
    val RadiusPill = 999.dp

    val SpaceXs = 6.dp
    val SpaceSm = 10.dp
    val SpaceMd = 16.dp
    val SpaceLg = 24.dp
    val SpaceXl = 36.dp
}

/**
 * AniBox TV 浅灰半透玻璃影院调色盘（基于 Apple tvOS / Radix Neutral Gray 规范，告别实心黑）：
 */
@Immutable
data class TvPalette(
    val canvas: Color = Color(0xFF1C1F26),
    val surface1: Color = Color(0x2CE6ECF5),
    val surface2: Color = Color(0x42EEF3FA),
    val surface3: Color = Color(0x59F2F6FC),
    val glassBg: Color = Color(0x6E6C7382),
    val glassFill: Color = Color(0x2EE6ECF5),
    val glassFillFocused: Color = Color(0x4FF2F6FC),
    val glassBorder: Color = Color(0x3DFFFFFF),
    val focusRing: Color = Color(0xF5FFFFFF),
    val focusHalo: Color = Color(0x47FFFFFF),
    val textPrimary: Color = Color(0xFFF7F9FC),
    val textSecondary: Color = Color(0xDCE4EAF4),
    val textMuted: Color = Color(0xA8C8D1E0),
    val accent: Color = Color(0xFF6BA6FF),
    val accentSoft: Color = Color(0x336BA6FF),
    val primaryActionBg: Color = Color(0xFFF7F9FC),
    val primaryActionOn: Color = Color(0xFF11141B),
    val gold: Color = Color(0xFFF5C451),
    val success: Color = Color(0xFF4CD964),
    val warning: Color = Color(0xFFFFC043),
    val danger: Color = Color(0xFFFF6961),
    val divider: Color = Color(0x24FFFFFF),
)

val LocalTvPalette = staticCompositionLocalOf { TvPalette() }

object TvThemeTokens {
    val palette: TvPalette
        @Composable get() = LocalTvPalette.current
}

/**
 * 严格收敛为 3 个客厅 3 米 10-Foot 视觉字号层级（Display 38sp / Title 24sp / Body 16-18sp，
 * 次级辅助文本不低于 14sp），通过字重与透明度区分信息主次。
 */
private val TvTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 38.sp,
        lineHeight = 44.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 17.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
    ),
)

@Composable
fun AniBoxTvTheme(
    content: @Composable () -> Unit,
) {
    val palette = TvPalette()
    val scheme = darkColorScheme(
        primary = palette.primaryActionBg,
        onPrimary = palette.primaryActionOn,
        secondary = palette.accent,
        onSecondary = Color.White,
        background = palette.canvas,
        onBackground = palette.textPrimary,
        surface = palette.surface1,
        onSurface = palette.textPrimary,
        surfaceVariant = palette.surface2,
        onSurfaceVariant = palette.textSecondary,
        outline = palette.glassBorder,
        error = palette.danger,
    )
    CompositionLocalProvider(LocalTvPalette provides palette) {
        MaterialTheme(
            colorScheme = scheme,
            typography = TvTypography,
            content = content,
        )
    }
}
