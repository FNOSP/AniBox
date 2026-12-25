package com.anibox.mobile.ui.theme

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.device.DeviceShellPrefStore
import com.anibox.mobile.device.NavBarPlacement

enum class AniBoxWindowClass {
    /** 手机竖屏（width < 600dp） */
    COMPACT,
    /** 竖屏平板 / 折叠屏展开 / 中等横屏（600dp <= width < 840dp） */
    MEDIUM,
    /** 横屏平板 / 车机大屏（width >= 840dp） */
    EXPANDED,
}

@Immutable
data class AniBoxLayoutSpec(
    val windowClass: AniBoxWindowClass = AniBoxWindowClass.COMPACT,
    val widthDp: Int = 390,
    val heightDp: Int = 844,
    val smallestWidthDp: Int = 390,
    val isCarUiMode: Boolean = false,
    val navBarPlacement: NavBarPlacement = NavBarPlacement.AUTO,
) {
    val isTablet: Boolean get() = windowClass != AniBoxWindowClass.COMPACT
    val isExpanded: Boolean get() = windowClass == AniBoxWindowClass.EXPANDED
    /** 宽屏横屏（覆盖平板横屏、车机中控屏、带鱼屏与手机横屏） */
    val isLandscapeWide: Boolean get() = widthDp > heightDp && widthDp >= 600
    /** 矮横屏（车机常见 1920x720 / 1280x720 / 1024x600 / 高 DPI 车机与手机横屏：宽 >= 600dp 且高 < 600dp） */
    val isCompactLandscape: Boolean get() = isLandscapeWide && heightDp < 600
    /** 车机特征判定：系统声明为车机，或处于宽横屏矮高形态 */
    val isCarLike: Boolean get() = isCarUiMode || isCompactLandscape
    /** 参考 LumiPlayer：大屏平板横屏判定（宽 > 高 且 最短边 >= 600dp） */
    val isTabletLandscape: Boolean get() = widthDp > heightDp && smallestWidthDp >= 600

    /**
     * 主导航是否采用左侧悬浮侧边栏（NavigationRail 范式）：
     * - AUTO 模式下：车机系统或矮横屏（height < 600dp 且宽横屏）自动启用左侧边栏，
     *   彻底释放车机上下系统栏/空调栏高危区并避免按钮裁剪；
     * - 支持用户在「设备与交互」手动指定左侧边栏 / 顶部胶囊 / 底部胶囊。
     */
    val useNavigationRail: Boolean
        get() = when (navBarPlacement) {
            NavBarPlacement.SIDE_RAIL -> widthDp >= 480
            NavBarPlacement.TOP_CAPSULE, NavBarPlacement.BOTTOM_PILL -> false
            NavBarPlacement.AUTO -> isCarUiMode || isCompactLandscape
        }

    /** 主导航是否采用顶部居中悬浮胶囊（大屏平板默认，或用户手动指定） */
    val useTabletTopCapsule: Boolean
        get() = when (navBarPlacement) {
            NavBarPlacement.TOP_CAPSULE -> true
            NavBarPlacement.SIDE_RAIL, NavBarPlacement.BOTTOM_PILL -> false
            NavBarPlacement.AUTO -> isTablet && !useNavigationRail
        }

    /**
     * 参考 LumiPlayer 平板居中限宽公式：
     * `max(24dp, (screenWidth - maxContentWidth) / 2)`
     * 手机端保持 16dp，平板横屏自动对称居中留白，避免卡片被拉成过宽长条。
     */
    fun centeredHorizontalPadding(maxContentWidthDp: Int = 820): Dp {
        if (!isTablet) return 16.dp
        val effectiveW = (widthDp - if (useNavigationRail) 76 else 0).coerceAtLeast(360)
        val side = ((effectiveW - maxContentWidthDp) / 2).coerceAtLeast(20)
        return side.dp
    }

    /** 平板模式下整体排版适度放大；矮横屏车机保持克制避免溢出 */
    val textScale: Float
        get() = when {
            isCompactLandscape -> 1.0f
            windowClass == AniBoxWindowClass.COMPACT -> 1.0f
            windowClass == AniBoxWindowClass.MEDIUM -> 1.08f
            else -> 1.14f
        }

    val horizontalPadding: Dp
        get() = when {
            isCompactLandscape -> 20.dp
            windowClass == AniBoxWindowClass.COMPACT -> 16.dp
            windowClass == AniBoxWindowClass.MEDIUM -> 24.dp
            else -> 28.dp
        }

    val sectionGap: Dp
        get() = when {
            isCompactLandscape -> 14.dp
            windowClass == AniBoxWindowClass.COMPACT -> 20.dp
            windowClass == AniBoxWindowClass.MEDIUM -> 24.dp
            else -> 28.dp
        }

    /** 2:3 竖版海报网格列数（扣除左侧边栏后的有效内容宽度） */
    val posterGridColumns: Int
        get() {
            val effW = (widthDp - if (useNavigationRail) 76 else 0).coerceAtLeast(320)
            return when {
                effW >= 1160 -> 7
                effW >= 960 -> 6
                effW >= 740 -> 5
                effW >= 580 -> 4
                else -> 3
            }
        }

    /** 横滑海报卡片宽度（发现页 / 首页推荐） */
    val posterRailCardWidth: Dp
        get() = when {
            isCompactLandscape -> 116.dp
            windowClass == AniBoxWindowClass.COMPACT -> 118.dp
            windowClass == AniBoxWindowClass.MEDIUM -> 124.dp
            else -> 128.dp
        }

    /** 「继续观看」16:9 横卡宽度（真平板大屏按 7:3 黄金比例精确配平 206dp，矮横屏保持 174dp 完整露底） */
    val continueCardWidth: Dp
        get() = when {
            !isTablet -> 196.dp
            heightDp >= 600 && widthDp >= 1000 -> 206.dp
            heightDp >= 600 -> 194.dp
            else -> 174.dp
        }

    /** 左侧导航栏宽度（使用 NavigationRail 时） */
    val railWidth: Dp get() = if (useNavigationRail) 76.dp else 0.dp

    fun spScaled(base: Float): TextUnit = (base * textScale).sp
}

val LocalAniBoxLayout = compositionLocalOf { AniBoxLayoutSpec() }

@Composable
fun ProvideAniBoxLayout(content: @Composable () -> Unit) {
    val cfg = LocalConfiguration.current
    val shellCfg by DeviceShellPrefStore.state.collectAsState()
    val widthDp = cfg.screenWidthDp
    val heightDp = cfg.screenHeightDp
    val smallestWidthDp = cfg.smallestScreenWidthDp
    val isCarUi = (cfg.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_CAR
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
        isCarUiMode = isCarUi,
        navBarPlacement = shellCfg.navBarPlacement,
    )
    CompositionLocalProvider(LocalAniBoxLayout provides spec, content = content)
}
