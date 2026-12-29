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
    val RecentTrackCardWidth = 98.dp
    val RecentTrackCardHeight = 154.dp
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
 * 1:1 复刻 Namida `core/themes.dart`（`AppThemes._buildAppTheme`）与 `core/ntheme.colors.dart`（`NColorsData`）动态色彩体系。
 */
@Immutable
data class NamidaColorScheme(
    val isDark: Boolean,
    val accent: Color,
    val scaffold: Color,
    val surface: Color,
    val card: Color,
    val cardElevated: Color,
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
 * 按 Namida `AppThemes._buildAppTheme` 精确混合算法构造动态色彩（亮/暗双模式自适应当前封面主色）。
 */
@Composable
fun rememberNamidaColors(
    isDark: Boolean,
    rawAccent: Color = Color(0xFF7B77B9),
): NamidaColorScheme {
    val animatedAccent by animateColorAsState(
        targetValue = rawAccent,
        animationSpec = tween(420),
        label = "namidaDynamicAccent",
    )
    return remember(isDark, animatedAccent) {
        val accent = animatedAccent.copy(alpha = 1f)
        if (!isDark) {
            // 对应 themes.dart light 分支：
            // scaffold = alphaBlend(color 0.24, White)
            // card = alphaBlend(color 0.14 * 0.8, White)
            // cardTheme = alphaBlend(color 0.18 * 0.8, White)
            val mainMul = 0.8f
            val scaffold = alphaBlend(accent.copy(alpha = 0.20f), Color.White)
            val surface = alphaBlend(accent.copy(alpha = 0.12f), Color.White)
            val card = alphaBlend(accent.copy(alpha = 0.14f * mainMul), Color.White)
            val cardElevated = alphaBlend(accent.copy(alpha = 0.18f * mainMul), Color.White)
            val primary = lerp(accent, Color(0xFF2B2840), 0.28f)
            val secondary = lerp(accent, Color(0xFF56546A), 0.35f)
            val secondaryContainer = alphaBlend(accent.copy(alpha = 0.24f), Color.White)
            val onSurface = Color(0xFF1E1D24)
            val onSecondaryContainer = lerp(Color(0xFF1F1E28), primary, 0.25f)
            val iconBase = Color(0xC8282828)
            val iconTinted = alphaBlend(accent.copy(alpha = 0.47f), onSurface)
            val dialogBg = alphaBlend(accent.copy(alpha = 0.20f), Color.White)
            val playerTop = alphaBlend(onSurface.copy(alpha = 0.10f), alphaBlend(accent.copy(alpha = 0.30f), Color.White))
            val playerBot = alphaBlend(accent.copy(alpha = 0.22f), Color(0xFFF6F5FA))
            NamidaColorScheme(
                isDark = false,
                accent = accent,
                scaffold = scaffold,
                surface = surface,
                card = card,
                cardElevated = cardElevated,
                primary = primary,
                onPrimary = Color.White,
                secondary = secondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                onSurface = onSurface,
                textLarge = Color.Black.copy(alpha = 0.68f),
                textMedium = Color.Black.copy(alpha = 0.62f),
                textSmall = Color.Black.copy(alpha = 0.48f),
                icon = iconBase,
                iconTinted = iconTinted,
                dialogBackground = dialogBg,
                divider = Color(0x30646464),
                shadow = Color(0xB4646464),
                playerPanelBg = alphaBlend(accent.copy(alpha = 0.24f), Color.White),
                playerPanelTopTint = playerTop,
                playerPanelBottomTint = playerBot,
                waveformUnplayed = onSurface.copy(alpha = 0.16f),
                waveformPlayedStart = alphaBlend(accent.copy(alpha = 0.71f), onSurface).copy(alpha = 0.56f),
                waveformPlayedEnd = alphaBlend(accent.copy(alpha = 0.55f), onSurface).copy(alpha = 0.50f),
            )
        } else {
            // 对应 themes.dart dark 分支：
            // pitchGrey = rgb(35,35,35)
            // card = alphaBlend(color 0.14 * 0.8, pitchGrey)
            // cardTheme = alphaBlend(color 0.18 * 0.8, pitchGrey)
            val mainMul = 0.8f
            val pitchGrey = Color(0xFF232323)
            val scaffold = alphaBlend(accent.copy(alpha = 0.08f), Color(0xFF161517))
            val surface = alphaBlend(accent.copy(alpha = 0.10f), Color(0xFF1C1B1E))
            val card = alphaBlend(accent.copy(alpha = 0.14f * mainMul), pitchGrey)
            val cardElevated = alphaBlend(accent.copy(alpha = 0.18f * mainMul), pitchGrey)
            val primary = lerp(accent, Color.White, 0.24f)
            val secondary = lerp(accent, Color(0xFFC2BFC8), 0.35f)
            val secondaryContainer = alphaBlend(accent.copy(alpha = 0.22f), Color(0xFF262529))
            val onSurface = Color(0xFFEAE8EE)
            val onSecondaryContainer = Color(0xFFF0EEF4)
            val iconBase = Color(0xC8E9E9E9)
            val iconTinted = alphaBlend(accent.copy(alpha = 0.47f), onSurface)
            val dialogBg = alphaBlend(accent.copy(alpha = 0.12f), Color(0xFF18171A))
            val playerTop = alphaBlend(accent.copy(alpha = 0.18f), Color(0xFF1B1B20))
            val playerBot = alphaBlend(accent.copy(alpha = 0.12f), Color(0xFF151519))
            NamidaColorScheme(
                isDark = true,
                accent = accent,
                scaffold = scaffold,
                surface = surface,
                card = card,
                cardElevated = cardElevated,
                primary = primary,
                onPrimary = Color(0xFF141318),
                secondary = secondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                onSurface = onSurface,
                textLarge = Color.White.copy(alpha = 0.86f),
                textMedium = Color.White.copy(alpha = 0.74f),
                textSmall = Color.White.copy(alpha = 0.62f),
                icon = iconBase,
                iconTinted = iconTinted,
                dialogBackground = dialogBg,
                divider = Color(0x66323232),
                shadow = Color(0xDE0A0A0A),
                playerPanelBg = alphaBlend(accent.copy(alpha = 0.14f), Color(0xFF18181D)),
                playerPanelTopTint = playerTop,
                playerPanelBottomTint = playerBot,
                waveformUnplayed = onSurface.copy(alpha = 0.16f),
                waveformPlayedStart = alphaBlend(accent.copy(alpha = 0.71f), onSurface).copy(alpha = 0.62f),
                waveformPlayedEnd = alphaBlend(accent.copy(alpha = 0.55f), onSurface).copy(alpha = 0.52f),
            )
        }
    }
}
