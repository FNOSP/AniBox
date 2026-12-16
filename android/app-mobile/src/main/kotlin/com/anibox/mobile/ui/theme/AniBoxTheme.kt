package com.anibox.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 统一圆角 Token（对齐 Semi Design 分级克制原则，避免全站各自手写零散圆角）。
 */
object AniBoxRadius {
    val sm = 6.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val pill = 999.dp
}

/**
 * 统一间距 Token（4dp 基准网格）。
 */
object AniBoxSpace {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
}

/**
 * 统一层级阴影 Token（仅用于悬浮元素表达 Z 轴高度，对应 Semi shadow-elevated）。
 */
object AniBoxElevation {
    val elevated = 12.dp
}

/**
 * AniBox 语义化 Design Token（借鉴 Semi Design bg-0/1/2 + text-0/1/2/3 分层体系，
 * 保留 AniBox 冰川蓝灰主调与磨砂玻璃层次）。
 */
@Immutable
data class AniBoxPalette(
    val isDark: Boolean,
    // Semi 分层背景色：bg0 最底层画布 → bg1 一级容器/卡片 → bg2 二级浮层/子块
    val bg0: Color,
    val bg1: Color,
    val bg2: Color,
    // Semi 分级文本色：text0 主标题/正文 → text1 次要内容 → text2 辅助信息 → text3 占位弱化
    val text0: Color,
    val text1: Color,
    val text2: Color,
    val text3: Color,
    // 语义功能色
    val primary: Color,
    val primaryOn: Color,
    val primarySoft: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    // 边框与分隔线
    val border: Color,
    val divider: Color,
    // 磨砂玻璃与悬浮层（兼容既有页面）
    val bgTop: Color,
    val bgMid: Color,
    val bgBottom: Color,
    val bgGlow: Color,
    val bgGlowSecondary: Color,
    val glassFill: Color,
    val glassFillStrong: Color,
    val glassBorder: Color,
    val shadowAmbient: Color,
    val shadowSpot: Color,
    // 既有语义别名（避免未迁移页面大面积改动）
    val textPrimary: Color = text0,
    val textSecondary: Color = text1,
    val accent: Color = primary,
    val accentOn: Color = primaryOn,
    val accentSoft: Color = primarySoft,
)

private val DarkPalette = AniBoxPalette(
    isDark = true,
    bg0 = Color(0xFF131B2B),
    bg1 = Color(0xFF162033),
    bg2 = Color(0xFF1F2A40),
    text0 = Color(0xFFF0F2F5),
    text1 = Color(0xFFB5BFCF),
    text2 = Color(0xFF8C97AB),
    text3 = Color(0xFF647086),
    primary = Color(0xFFF2F4F8),
    primaryOn = Color(0xFF12161F),
    primarySoft = Color(0x22FFFFFF),
    success = Color(0xFF46A758),
    warning = Color(0xFFE5A033),
    danger = Color(0xFFFF7B7F),
    border = Color(0x24FFFFFF),
    divider = Color(0x1AFFFFFF),
    bgTop = Color(0xFF162033),
    bgMid = Color(0xFF131B2B),
    bgBottom = Color(0xFF0F1624),
    bgGlow = Color(0xFF3E63DD),
    bgGlowSecondary = Color(0xFF5B4B8A),
    glassFill = Color(0x1EFFFFFF),
    glassFillStrong = Color(0x30FFFFFF),
    glassBorder = Color(0x28FFFFFF),
    shadowAmbient = Color(0x66000000),
    shadowSpot = Color(0x66000000),
    accent = Color(0xFF6B8FFF),
    accentOn = Color(0xFFFFFFFF),
    accentSoft = Color(0x2A6B8FFF),
)

private val LightPalette = AniBoxPalette(
    isDark = false,
    bg0 = Color(0xFFE7EFFC),
    bg1 = Color(0xFFFFFFFF),
    bg2 = Color(0xFFF7F9FD),
    text0 = Color(0xFF161A23),
    text1 = Color(0xFF4F596B),
    text2 = Color(0xFF6E788B),
    text3 = Color(0xFF949DAE),
    primary = Color(0xFF181C24),
    primaryOn = Color(0xFFFFFFFF),
    primarySoft = Color(0x14181C24),
    success = Color(0xFF2B8A4E),
    warning = Color(0xFFD98200),
    danger = Color(0xFFC93B40),
    border = Color(0x14151B26),
    divider = Color(0x14151B26),
    bgTop = Color(0xFFEBF2FC),
    bgMid = Color(0xFFEEF3FA),
    bgBottom = Color(0xFFE8EEF9),
    bgGlow = Color(0xFFBBD1FA),
    bgGlowSecondary = Color(0xFFD9CEFA),
    glassFill = Color(0xD4FFFFFF),
    glassFillStrong = Color(0xF5FFFFFF),
    glassBorder = Color(0xE0FFFFFF),
    shadowAmbient = Color(0x1F0F172A),
    shadowSpot = Color(0x240F172A),
    accent = Color(0xFF3E63DD),
    accentOn = Color(0xFFFFFFFF),
    accentSoft = Color(0x1A3E63DD),
)

val LocalAniBoxPalette = staticCompositionLocalOf { DarkPalette }

object AniBoxColors {
    val palette: AniBoxPalette
        @Composable get() = LocalAniBoxPalette.current
}

@Composable
fun AniBoxTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkPalette else LightPalette
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.primary,
            onPrimary = palette.primaryOn,
            background = palette.bg0,
            onBackground = palette.text0,
            surface = palette.bg1,
            onSurface = palette.text0,
            surfaceVariant = palette.bg2,
            onSurfaceVariant = palette.text1,
            outline = palette.border,
            error = palette.danger,
        )
    } else {
        lightColorScheme(
            primary = palette.primary,
            onPrimary = palette.primaryOn,
            background = palette.bg0,
            onBackground = palette.text0,
            surface = palette.bg1,
            onSurface = palette.text0,
            surfaceVariant = palette.bg2,
            onSurfaceVariant = palette.text1,
            outline = palette.border,
            error = palette.danger,
        )
    }

    CompositionLocalProvider(LocalAniBoxPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
