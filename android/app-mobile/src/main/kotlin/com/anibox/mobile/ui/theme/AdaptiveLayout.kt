package com.anibox.mobile.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class AniBoxWindowClass {
    /** 手机竖屏（width < 600dp） */
    COMPACT,
    /** 竖屏平板 / 折叠屏展开（600dp <= width < 840dp） */
    MEDIUM,
    /** 横屏平板 / 大屏（width >= 840dp） */
    EXPANDED,
}

@Immutable
data class AniBoxLayoutSpec(
    val windowClass: AniBoxWindowClass = AniBoxWindowClass.COMPACT,
    val widthDp: Int = 390,
    val heightDp: Int = 844,
    val smallestWidthDp: Int = 390,
) {
    val isTablet: Boolean get() = windowClass != AniBoxWindowClass.COMPACT
    val isExpanded: Boolean get() = windowClass == AniBoxWindowClass.EXPANDED
    val useNavigationRail: Boolean get() = windowClass == AniBoxWindowClass.EXPANDED || (isTablet && widthDp >= 720)

    /** 平板模式下整体排版适度放大，视觉更饱满易读 */
    val textScale: Float
        get() = when (windowClass) {
            AniBoxWindowClass.COMPACT -> 1.0f
            AniBoxWindowClass.MEDIUM -> 1.08f
            AniBoxWindowClass.EXPANDED -> 1.14f
        }

    val horizontalPadding: Dp
        get() = when (windowClass) {
            AniBoxWindowClass.COMPACT -> 16.dp
            AniBoxWindowClass.MEDIUM -> 24.dp
            AniBoxWindowClass.EXPANDED -> 28.dp
        }

    val sectionGap: Dp
        get() = when (windowClass) {
            AniBoxWindowClass.COMPACT -> 20.dp
            AniBoxWindowClass.MEDIUM -> 24.dp
            AniBoxWindowClass.EXPANDED -> 28.dp
        }

    /** 2:3 竖版海报网格列数 */
    val posterGridColumns: Int
        get() = when {
            widthDp >= 1160 -> 7
            widthDp >= 960 -> 6
            widthDp >= 740 -> 5
            widthDp >= 580 -> 4
            else -> 3
        }

    /** 横滑海报卡片宽度（发现页 / 首页推荐） */
    val posterRailCardWidth: Dp
        get() = when (windowClass) {
            AniBoxWindowClass.COMPACT -> 118.dp
            AniBoxWindowClass.MEDIUM -> 142.dp
            AniBoxWindowClass.EXPANDED -> 156.dp
        }

    /** 「继续观看」16:9 横卡宽度 */
    val continueCardWidth: Dp
        get() = when (windowClass) {
            AniBoxWindowClass.COMPACT -> 196.dp
            AniBoxWindowClass.MEDIUM -> 244.dp
            AniBoxWindowClass.EXPANDED -> 276.dp
        }

    /** 左侧导航栏宽度（使用 NavigationRail 时） */
    val railWidth: Dp get() = if (useNavigationRail) 96.dp else 0.dp

    fun spScaled(base: Float): TextUnit = (base * textScale).sp
}

val LocalAniBoxLayout = compositionLocalOf { AniBoxLayoutSpec() }

@Composable
fun ProvideAniBoxLayout(content: @Composable () -> Unit) {
    val cfg = LocalConfiguration.current
    val widthDp = cfg.screenWidthDp
    val heightDp = cfg.screenHeightDp
    val smallestWidthDp = cfg.smallestScreenWidthDp
    val windowClass = when {
        widthDp >= 840 -> AniBoxWindowClass.EXPANDED
        widthDp >= 600 -> AniBoxWindowClass.MEDIUM
        else -> AniBoxWindowClass.COMPACT
    }
    val spec = AniBoxLayoutSpec(
        windowClass = windowClass,
        widthDp = widthDp,
        heightDp = heightDp,
        smallestWidthDp = smallestWidthDp,
    )
    CompositionLocalProvider(LocalAniBoxLayout provides spec, content = content)
}
