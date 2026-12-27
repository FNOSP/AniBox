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
    val TopBarClearance = 82.dp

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
 * AniBox TV 深邃影院调色盘（基于 Radix Dark Slate / Indigo / Amber / Green / Red 规范）。
 */
@Immutable
data class TvPalette(
    val canvas: Color = Color(0xFF07090E),
    val surface1: Color = Color(0xFF10141F),
    val surface2: Color = Color(0xFF171D2C),
    val surface3: Color = Color(0xFF20283B),
    val glassBg: Color = Color(0xB8121723),
    val glassFill: Color = Color(0x1AFFFFFF),
    val glassFillFocused: Color = Color(0x33FFFFFF),
    val glassBorder: Color = Color(0x26FFFFFF),
    val focusRing: Color = Color(0xF0FFFFFF),
    val focusHalo: Color = Color(0x40FFFFFF),
    val textPrimary: Color = Color(0xFFF5F7FB),
    val textSecondary: Color = Color(0xFFB3BDCE),
    val textMuted: Color = Color(0xFF7C879C),
    val accent: Color = Color(0xFF6B93FF),
    val accentSoft: Color = Color(0x2B6B93FF),
    val primaryActionBg: Color = Color(0xFFF5F7FB),
    val primaryActionOn: Color = Color(0xFF0B0E14),
    val gold: Color = Color(0xFFF5C451),
    val success: Color = Color(0xFF46A758),
    val warning: Color = Color(0xFFE5A033),
    val danger: Color = Color(0xFFE5484D),
    val divider: Color = Color(0x1CFFFFFF),
)

val LocalTvPalette = staticCompositionLocalOf { TvPalette() }

object TvThemeTokens {
    val palette: TvPalette
        @Composable get() = LocalTvPalette.current
}

/**
 * 严格收敛为 3 个视觉字号层级（Display 28sp / Title 18sp / Body 14sp，最小不低于 12sp），
 * 通过字重与透明度区分信息主次。
 */
private val TvTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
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
