package com.anibox.mobile.ui.music.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anibox.mobile.R
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 1:1 复刻 Namida `core/themes.dart` 字体定义：`fontFamily = "LexendDeca"`。
 */
val NamidaLexendFont = FontFamily(
    Font(R.font.namida_lexend_regular, FontWeight.Normal),
    Font(R.font.namida_lexend_medium, FontWeight.Medium),
    Font(R.font.namida_lexend_semibold, FontWeight.SemiBold),
    Font(R.font.namida_lexend_bold, FontWeight.Bold),
)

/**
 * 1:1 对齐 Namida `core/dimensions.dart`、`home_page.dart`、`playlists_page.dart`、`track_tile.dart` 的核心尺寸。
 */
object NamidaDimens {
    val PageHorizontalPadding = 12.dp
    val HomeHeaderPadding = 24.dp
    val MixCardWidth = 240.dp
    val MixCardHeight = 198.dp
    val RecentTrackCardWidth = 104.dp
    val RecentTrackCardHeight = 158.dp
    val AlbumCardRadius = 12.dp
    val TrackTileHeight = 68.dp
    val TrackThumbSize = 52.dp
    val PlaylistThumbSize = 56.dp
    val TileBottomMargin = 4.dp
    val CardRadius = 14.dp
    val ChipRadius = 8.dp
    val DialogRadius = 24.dp
    val PlayerCoverRadius = 16.dp
    val PlayerWaveformHeight = 64.dp
}

/**
 * 音乐界面的统一配色模型（同时兼容 AniBox 浅蓝氛围玻璃主界面与 Namida 全屏动态播放器）。
 */
@Immutable
data class NamidaColorScheme(
    val isDark: Boolean,
    val accent: Color,
    val scaffold: Color,
    val surface: Color,
    val card: Color,
    val cardElevated: Color,
    val glassBorder: Color,
    val primary: Color,
    val onPrimary: Color,
    val secondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val onSurface: Color,
    val textLarge: Color,
    val textMedium: Color,
    val textSmall: Color,
    val icon: Color,
    val iconTinted: Color,
    val dialogBackground: Color,
    val divider: Color,
    val shadow: Color,
    val playerPanelBg: Color,
    val playerPanelTopTint: Color,
    val playerPanelBottomTint: Color,
    val waveformUnplayed: Color,
    val waveformPlayedStart: Color,
    val waveformPlayedEnd: Color,
)

private fun alphaBlend(foreground: Color, background: Color): Color = foreground.compositeOver(background)

/**
 * 全站统一「AniBox 冰川浅蓝玻璃色调」音乐主界面配色：
 * - 严格对齐 `AniBoxTheme.kt`（浅色 `#E7EFFC` 浅蓝氛围玻璃 + `#3E63DD` 冰川主蓝 + 通透白玻璃卡片与亮白描边；
 *   深色 `#131B2B` 深海蓝灰 + `#6B8FFF` 亮蓝 + 半透白玻璃卡片），绝不再受暖黄专辑封面染色污染整页底色。
 */
@Composable
fun rememberAniBoxMusicGlassColors(isDark: Boolean): NamidaColorScheme {
    val palette = AniBoxColors.palette
    return remember(isDark, palette) {
        if (!isDark) {
            val iceBlue = Color(0xFF3E63DD)
            val skyBlue = Color(0xFF5B8DEF)
            NamidaColorScheme(
                isDark = false,
                accent = skyBlue,
                scaffold = Color(0xFFE7EFFC),
                surface = Color(0xA6F4F8FF),
                card = Color(0xB8FFFFFF),
                cardElevated = Color(0xDCFFFFFF),
                glassBorder = Color(0xE8FFFFFF),
                primary = iceBlue,
                onPrimary = Color.White,
                secondary = Color(0xFF556B9A),
                secondaryContainer = Color(0xCCDCE8FF),
                onSecondaryContainer = Color(0xFF1A2540),
                onSurface = Color(0xFF161A23),
                textLarge = Color(0xFF161A23),
                textMedium = Color(0xFF47546B),
                textSmall = Color(0xFF6B7890),
                icon = Color(0xFF4A5873),
                iconTinted = iceBlue,
                dialogBackground = Color(0xF5F2F7FF),
                divider = Color(0x1E233554),
                shadow = Color(0x220F172A),
                playerPanelBg = Color(0xFFE8F0FC),
                playerPanelTopTint = Color(0xFFDFEAFB),
                playerPanelBottomTint = Color(0xFFEDF3FC),
                waveformUnplayed = Color(0x2B1E2D4A),
                waveformPlayedStart = iceBlue.copy(alpha = 0.85f),
                waveformPlayedEnd = skyBlue.copy(alpha = 0.72f),
            )
        } else {
            val brightBlue = Color(0xFF6B8FFF)
            val cyanBlue = Color(0xFF5EC8E8)
            NamidaColorScheme(
                isDark = true,
                accent = brightBlue,
                scaffold = Color(0xFF131B2B),
                surface = Color(0xCC182338),
                card = Color(0x1CFFFFFF),
                cardElevated = Color(0x28FFFFFF),
                glassBorder = Color(0x2EFFFFFF),
                primary = brightBlue,
                onPrimary = Color(0xFF0E1525),
                secondary = Color(0xFF9EB4E0),
                secondaryContainer = Color(0x363E63DD),
                onSecondaryContainer = Color(0xFFEBF1FF),
                onSurface = Color(0xFFF0F4FC),
                textLarge = Color(0xFFF2F5FA),
                textMedium = Color(0xFFB5C2D8),
                textSmall = Color(0xFF8897B2),
                icon = Color(0xFFC5D0E6),
                iconTinted = cyanBlue,
                dialogBackground = Color(0xF2172236),
                divider = Color(0x24FFFFFF),
                shadow = Color(0x88070B14),
                playerPanelBg = Color(0xFF141E30),
                playerPanelTopTint = Color(0xFF1A2842),
                playerPanelBottomTint = Color(0xFF0F1624),
                waveformUnplayed = Color(0x2EFFFFFF),
                waveformPlayedStart = brightBlue.copy(alpha = 0.88f),
                waveformPlayedEnd = cyanBlue.copy(alpha = 0.72f),
            )
        }
    }
}

/**
 * Namida 完整全屏播放器动态主题（融合 AniBox 清爽冰蓝基调，避免浅色下暖黄封面将面板染浊）。
 */
@Composable
fun rememberNamidaColors(
    isDark: Boolean,
    rawAccent: Color = Color(0xFF5B8DEF),
): NamidaColorScheme {
    // 将专辑提取色与 AniBox 冰蓝柔顺融合，既保留封面色彩氛围又彻底消除发黄脏感
    val harmonizedAccent = remember(rawAccent, isDark) {
        val iceRef = if (isDark) Color(0xFF6B8FFF) else Color(0xFF4B7BEC)
        lerp(rawAccent.copy(alpha = 1f), iceRef, if (isDark) 0.34f else 0.48f)
    }
    val animatedAccent by animateColorAsState(
        targetValue = harmonizedAccent,
        animationSpec = tween(420),
        label = "namidaDynamicAccent",
    )
    return remember(isDark, animatedAccent) {
        val accent = animatedAccent.copy(alpha = 1f)
        if (!isDark) {
            val iceCanvas = Color(0xFFEAF1FD)
            val scaffold = alphaBlend(accent.copy(alpha = 0.14f), iceCanvas)
            val surface = alphaBlend(accent.copy(alpha = 0.08f), Color(0xFFF3F7FE))
            val card = Color(0xBDFFFFFF)
            val cardElevated = Color(0xDCFFFFFF)
            val primary = lerp(accent, Color(0xFF2848A8), 0.25f)
            val secondary = lerp(accent, Color(0xFF4F6080), 0.32f)
            val secondaryContainer = alphaBlend(accent.copy(alpha = 0.18f), Color(0xFFEBF2FE))
            val onSurface = Color(0xFF161E2E)
            val onSecondaryContainer = lerp(Color(0xFF1A2540), primary, 0.22f)
            val iconBase = Color(0xFF445470)
            val iconTinted = alphaBlend(accent.copy(alpha = 0.52f), onSurface)
            val dialogBg = alphaBlend(accent.copy(alpha = 0.12f), Color(0xF6F4F8FF))
            val playerTop = alphaBlend(accent.copy(alpha = 0.20f), Color(0xFFE3ECFC))
            val playerBot = alphaBlend(accent.copy(alpha = 0.12f), Color(0xFFEEF4FD))
            NamidaColorScheme(
                isDark = false,
                accent = accent,
                scaffold = scaffold,
                surface = surface,
                card = card,
                cardElevated = cardElevated,
                glassBorder = Color(0xE0FFFFFF),
                primary = primary,
                onPrimary = Color.White,
                secondary = secondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                onSurface = onSurface,
                textLarge = Color(0xFF161E2E),
                textMedium = Color(0xFF42506A),
                textSmall = Color(0xFF66758F),
                icon = iconBase,
                iconTinted = iconTinted,
                dialogBackground = dialogBg,
                divider = Color(0x20213352),
                shadow = Color(0x36132240),
                playerPanelBg = alphaBlend(accent.copy(alpha = 0.16f), Color(0xFFE9F1FD)),
                playerPanelTopTint = playerTop,
                playerPanelBottomTint = playerBot,
                waveformUnplayed = onSurface.copy(alpha = 0.18f),
                waveformPlayedStart = alphaBlend(accent.copy(alpha = 0.78f), onSurface).copy(alpha = 0.68f),
                waveformPlayedEnd = alphaBlend(accent.copy(alpha = 0.58f), onSurface).copy(alpha = 0.55f),
            )
        } else {
            val deepCanvas = Color(0xFF121A2A)
            val scaffold = alphaBlend(accent.copy(alpha = 0.08f), deepCanvas)
            val surface = alphaBlend(accent.copy(alpha = 0.10f), Color(0xFF172236))
            val card = Color(0x1EFFFFFF)
            val cardElevated = Color(0x2AFFFFFF)
            val primary = lerp(accent, Color.White, 0.24f)
            val secondary = lerp(accent, Color(0xFFBAC8E0), 0.35f)
            val secondaryContainer = alphaBlend(accent.copy(alpha = 0.22f), Color(0xFF1E2B42))
            val onSurface = Color(0xFFECF1FA)
            val onSecondaryContainer = Color(0xFFF2F6FF)
            val iconBase = Color(0xFFD0DBF0)
            val iconTinted = alphaBlend(accent.copy(alpha = 0.52f), onSurface)
            val dialogBg = alphaBlend(accent.copy(alpha = 0.14f), Color(0xF5152034))
            val playerTop = alphaBlend(accent.copy(alpha = 0.18f), Color(0xFF18243A))
            val playerBot = alphaBlend(accent.copy(alpha = 0.10f), Color(0xFF0F1624))
            NamidaColorScheme(
                isDark = true,
                accent = accent,
                scaffold = scaffold,
                surface = surface,
                card = card,
                cardElevated = cardElevated,
                glassBorder = Color(0x2CFFFFFF),
                primary = primary,
                onPrimary = Color(0xFF0F1626),
                secondary = secondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                onSurface = onSurface,
                textLarge = Color.White.copy(alpha = 0.90f),
                textMedium = Color.White.copy(alpha = 0.74f),
                textSmall = Color.White.copy(alpha = 0.58f),
                icon = iconBase,
                iconTinted = iconTinted,
                dialogBackground = dialogBg,
                divider = Color(0x2AFFFFFF),
                shadow = Color(0xCC060A14),
                playerPanelBg = alphaBlend(accent.copy(alpha = 0.13f), Color(0xFF131D2F)),
                playerPanelTopTint = playerTop,
                playerPanelBottomTint = playerBot,
                waveformUnplayed = onSurface.copy(alpha = 0.18f),
                waveformPlayedStart = alphaBlend(accent.copy(alpha = 0.76f), onSurface).copy(alpha = 0.68f),
                waveformPlayedEnd = alphaBlend(accent.copy(alpha = 0.58f), onSurface).copy(alpha = 0.56f),
            )
        }
    }
}
