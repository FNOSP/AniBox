package com.anibox.mobile.ui.music.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anibox.mobile.R

/**
 * YumaPlayer 字体体系（对应 designsystem/.../ui/theme/Type.kt）：
 * - DotMatrixFont: ndot.otf（首页大标题、歌曲主标题、计数、播放时间）
 * - AppFont: poppins.ttf（正文与副标题）
 * - LyricsFont: sfprodisplaybold.ttf（全屏沉浸歌词）
 */
val YumaDotMatrixFont = FontFamily(Font(R.font.yuma_ndot))
val YumaPoppinsFont = FontFamily(Font(R.font.yuma_poppins))
val YumaLyricsFont = FontFamily(Font(R.font.yuma_sfprodisplaybold))

/**
 * 精确对齐 YumaPlayer `SettingsDimensions.kt` 与 `HeroCarouselTokens.kt` 的核心尺寸与常量。
 */
object YumaDimens {
    val SpaceXS = 4.dp
    val SpaceS = 8.dp
    val SpaceM = 12.dp
    val SpaceL = 16.dp
    val SpaceXL = 24.dp

    val RadiusS = 8.dp
    val RadiusM = 12.dp
    val RadiusL = 16.dp
    val RadiusXL = 24.dp

    val ScreenHorizontalPadding = 16.dp
    val SectionSpacing = 12.dp
    val SegmentGap = 3.dp
    val SegmentedCornerLarge = 22.dp
    val SegmentedCornerSmall = 6.dp
    val GlassCornerRadius = 18.dp
    val GlassBorderThickness = 0.7.dp
    val CoverBorderThickness = 1.dp
    const val CoverBorderAlpha = 0.14f
    val BottomSheetCornerRadius = 28.dp
    val TrackThumbnailSize = 54.dp
    val TrackRowMinHeight = 70.dp

    const val PressScale = 0.96f

    // PlayerTransportControls.kt 精确值
    val CapsuleHeight = 88.dp
    val CapsuleMarginHoriz = 8.dp
    val CapsulePadHorizontal = 12.dp
    val CapsuleBorderWidth = 0.5.dp
    val OuterButtonSize = 48.dp
    val OuterIconSize = 24.dp
    val SkipButtonSize = 54.dp
    val CenterButtonSize = 72.dp

    // OverlayCapsuleShell.kt 精确值
    val LyricsCapsuleHeight = 64.dp
    val LyricsCapsuleRadius = 24.dp
    val LyricsCapsuleHorizontalPadding = 20.dp
}

/**
 * 精确对齐 YumaPlayer `HeroCarouselTokens.kt` 的 Hero 遮罩与文字配色。
 */
object YumaHeroTokens {
    const val HeroDim = 0.18f
    const val ScrimTopEnd = 0.28f
    const val ScrimTopStartAlpha = 0.70f
    const val ScrimTopMidAlpha = 0.38f
    const val ScrimTopMidRatio = 0.475f
    const val ScrimBottomStart = 0.58f
    const val ScrimBottomEnd = 0.989f
    const val ScrimBottomMidAlpha = 0.30f
    const val ScrimBottomEndAlpha = 0.60f
    const val ScrimBottomMidRatio = 0.457f

    val ArtOverlayTextPrimary = Color(0xFFFFFFFF)
    val ArtOverlayTextSecondary = Color(0xD1FFFFFF)
    val ArtOverlayButtonSurface = Color(0xE0FFFFFF)
    val ArtOverlayButtonContent = Color(0xFF1E1E1E)
    val ArtOverlayButtonSecondarySurface = Color(0x47FFFFFF)

    fun scrimBlack(gradient: Float): Color =
        Color.Black.copy(alpha = 1f - (1f - HeroDim) * (1f - gradient))
}

enum class YumaSegmentPosition { Single, First, Middle, Last }

fun yumaSegmentPosition(index: Int, count: Int): YumaSegmentPosition = when {
    count <= 1 -> YumaSegmentPosition.Single
    index == 0 -> YumaSegmentPosition.First
    index == count - 1 -> YumaSegmentPosition.Last
    else -> YumaSegmentPosition.Middle
}

fun yumaSegmentShape(position: YumaSegmentPosition): RoundedCornerShape = when (position) {
    YumaSegmentPosition.Single -> RoundedCornerShape(YumaDimens.SegmentedCornerLarge)
    YumaSegmentPosition.First -> RoundedCornerShape(
        topStart = YumaDimens.SegmentedCornerLarge,
        topEnd = YumaDimens.SegmentedCornerLarge,
        bottomStart = YumaDimens.SegmentedCornerSmall,
        bottomEnd = YumaDimens.SegmentedCornerSmall,
    )
    YumaSegmentPosition.Middle -> RoundedCornerShape(YumaDimens.SegmentedCornerSmall)
    YumaSegmentPosition.Last -> RoundedCornerShape(
        topStart = YumaDimens.SegmentedCornerSmall,
        topEnd = YumaDimens.SegmentedCornerSmall,
        bottomStart = YumaDimens.SegmentedCornerLarge,
        bottomEnd = YumaDimens.SegmentedCornerLarge,
    )
}

fun yumaSegmentAlphas(position: YumaSegmentPosition): Pair<Float, Float> = when (position) {
    YumaSegmentPosition.Single -> 0.20f to 0.04f
    YumaSegmentPosition.First -> 0.20f to 0.08f
    YumaSegmentPosition.Middle -> 0.08f to 0.08f
    YumaSegmentPosition.Last -> 0.08f to 0.04f
}

/**
 * 精确对齐 YumaPlayer `YumaTheme.kt`（darkYumaColorScheme / lightYumaColorScheme）。
 */
@Immutable
data class YumaMusicColorScheme(
    val isDark: Boolean,
    val background: Color,
    val primary: Color,
    val onPrimary: Color,
    val glassBackground: Color,
    val glassBorder: Color,
    val sheetBackground: Color,
    val sheetSurfaceElevated: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val chipSelectedBackground: Color,
    val chipSelectedContent: Color,
    val chipUnselectedBackground: Color,
    val chipUnselectedContent: Color,
)

@Composable
fun rememberYumaMusicColors(
    isDark: Boolean,
    accent: Color = Color(0xFFF4A8B8),
): YumaMusicColorScheme = remember(isDark, accent) {
    if (isDark) {
        val baseBg = Color(0xFF0A0A0D)
        val baseFill = Color(0xFF151519)
        val baseBorder = Color(0xFF2B2B33)
        val matteFill = lerp(baseFill, accent, 0.08f)
        val matteBorder = lerp(baseBorder, accent, 0.35f)
        val sheetBg = lerp(Color(0xFF111115), accent, 0.11f)
        val sheetElev = lerp(Color(0xFF1A1A20), accent, 0.15f)
        YumaMusicColorScheme(
            isDark = true,
            background = baseBg,
            primary = accent,
            onPrimary = Color(0xFF121212),
            glassBackground = matteFill.copy(alpha = 0.68f),
            glassBorder = matteBorder.copy(alpha = 0.22f),
            sheetBackground = sheetBg,
            sheetSurfaceElevated = sheetElev,
            textPrimary = Color(0xFFFFFFFF),
            textSecondary = Color(0xFFFFFFFF).copy(alpha = 0.65f),
            chipSelectedBackground = accent,
            chipSelectedContent = Color(0xFF121212),
            chipUnselectedBackground = matteFill.copy(alpha = 0.72f),
            chipUnselectedContent = Color(0xFFFFFFFF).copy(alpha = 0.76f),
        )
    } else {
        val deepAccent = lerp(accent, Color(0xFF2C2634), 0.35f)
        val matteFill = lerp(Color(0xFFE6E6E4), deepAccent, 0.10f)
        val matteBorder = lerp(Color(0xFFC8CDD4), deepAccent, 0.35f)
        val sheetBg = lerp(Color(0xFFF4F4F6), deepAccent, 0.05f)
        val sheetElev = lerp(Color(0xFFEAECEF), deepAccent, 0.08f)
        YumaMusicColorScheme(
            isDark = false,
            background = Color(0xFFF5F5F7),
            primary = deepAccent,
            onPrimary = Color.White,
            glassBackground = matteFill.copy(alpha = 0.80f),
            glassBorder = matteBorder.copy(alpha = 0.55f),
            sheetBackground = sheetBg,
            sheetSurfaceElevated = sheetElev,
            textPrimary = Color(0xFF141519),
            textSecondary = Color(0xFF141519).copy(alpha = 0.65f),
            chipSelectedBackground = deepAccent,
            chipSelectedContent = Color.White,
            chipUnselectedBackground = matteFill,
            chipUnselectedContent = Color(0xFF3E424D),
        )
    }
}

/**
 * 对应 YumaPlayer `YumaModifiers.kt`：`.yumaClickable(...)` 须置于 `.yumaGlassCard(...)` 之前以驱动整卡缩放。
 */
fun Modifier.yumaClickable(
    enabled: Boolean = true,
    pressedScale: Float = YumaDimens.PressScale,
    onClick: () -> Unit,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "yumaPressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            enabled = enabled,
            interactionSource = interaction,
            indication = null,
            onClick = onClick,
        )
}

/**
 * 对应 YumaPlayer `YumaModifiers.kt` 中的静态哑光玻璃卡 + 分组位置渐进描边。
 */
fun Modifier.yumaGlassCard(
    colors: YumaMusicColorScheme,
    shape: Shape = RoundedCornerShape(YumaDimens.GlassCornerRadius),
    position: YumaSegmentPosition = YumaSegmentPosition.Single,
    backgroundColor: Color = colors.glassBackground,
    strokeWidth: Dp = YumaDimens.GlassBorderThickness,
): Modifier {
    val (topA, botA) = yumaSegmentAlphas(position)
    val topCol = if (colors.isDark) Color.White.copy(alpha = topA) else Color.White.copy(alpha = (topA * 2.5f).coerceAtMost(0.85f))
    val botCol = if (colors.isDark) Color.White.copy(alpha = botA) else colors.glassBorder.copy(alpha = 0.45f)
    return this
        .clip(shape)
        .background(backgroundColor, shape)
        .border(
            width = strokeWidth,
            brush = Brush.verticalGradient(0f to topCol, 1f to botCol),
            shape = shape,
        )
}

/**
 * 对应 YumaPlayer `PlayerGradientBackdrop.kt` 精确四段深邃渐变背景算法。
 */
fun buildYumaPlayerGradientBrush(bg: Color, heightPx: Float, glowTransition: Float = 0f): Brush {
    val charcoalTone = lerp(Color(0xFF080808), bg, 0.05f)
    val midTone = lerp(bg, Color(0xFF101010), 0.50f)
    val deepTone = lerp(bg, Color(0xFF060606), 0.90f)

    val stop0 = lerp(bg, charcoalTone, glowTransition)
    val stop35 = lerp(bg, charcoalTone, glowTransition)
    val stop70 = lerp(midTone, bg.copy(alpha = 0.70f), glowTransition)
    val stop100 = lerp(deepTone, charcoalTone, glowTransition)

    return Brush.verticalGradient(
        0.0f to stop0,
        0.35f to stop35,
        0.70f to stop70,
        1.0f to stop100,
        startY = 0f,
        endY = heightPx.coerceAtLeast(1f),
    )
}
