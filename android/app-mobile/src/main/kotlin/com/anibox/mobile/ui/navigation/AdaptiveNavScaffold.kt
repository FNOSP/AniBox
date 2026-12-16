package com.anibox.mobile.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.MainTab
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 基于 Google 官方 Material 3 Adaptive `NavigationSuiteScaffold` 的平板导航容器：
 * - 宽屏（width >= 1080dp）自动呈现常驻侧边抽屉（NavigationDrawer）；
 * - 普通平板（720dp <= width < 1080dp）自动呈现标准侧边导航栏（NavigationRail）；
 * - 隐藏导航时自动切为 NavigationSuiteType.None；
 * - 配色与 AniBox 单色高雅主题完全一致，无刺眼蓝块。
 */
@Composable
fun AdaptiveTabletNavScaffold(
    activeTab: MainTab,
    hideNav: Boolean,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current

    val navContainerColor = if (palette.isDark) Color(0xFF141821) else Color(0xFFF6F7FA)
    val indicatorColor = if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)

    val layoutType = when {
        hideNav -> NavigationSuiteType.None
        layout.widthDp >= 1080 -> NavigationSuiteType.NavigationDrawer
        else -> NavigationSuiteType.NavigationRail
    }

    val itemColors = NavigationSuiteDefaults.itemColors(
        navigationRailItemColors = NavigationRailItemDefaults.colors(
            selectedIconColor = palette.text0,
            selectedTextColor = palette.text0,
            indicatorColor = indicatorColor,
            unselectedIconColor = palette.text2,
            unselectedTextColor = palette.text2,
        ),
        navigationDrawerItemColors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = indicatorColor,
            selectedIconColor = palette.text0,
            selectedTextColor = palette.text0,
            unselectedContainerColor = Color.Transparent,
            unselectedIconColor = palette.text2,
            unselectedTextColor = palette.text2,
        ),
    )

    val suiteColors = NavigationSuiteDefaults.colors(
        navigationRailContainerColor = navContainerColor,
        navigationRailContentColor = palette.text0,
        navigationDrawerContainerColor = navContainerColor,
        navigationDrawerContentColor = palette.text0,
    )

    val items = listOf(
        Triple(MainTab.HOME, "首页", Icons.Rounded.Home to Icons.Outlined.Home),
        Triple(MainTab.DISCOVER, "发现", Icons.Rounded.Search to Icons.Outlined.Search),
        Triple(MainTab.PROFILE, "我的", Icons.Rounded.Person to Icons.Outlined.Person),
    )

    NavigationSuiteScaffold(
        modifier = modifier,
        layoutType = layoutType,
        navigationSuiteColors = suiteColors,
        containerColor = Color.Transparent,
        navigationSuiteItems = {
            items.forEach { (tab, label, icons) ->
                val selected = tab == activeTab
                item(
                    selected = selected,
                    onClick = { onSelect(tab) },
                    colors = itemColors,
                    icon = {
                        Icon(
                            imageVector = if (selected) icons.first else icons.second,
                            contentDescription = label,
                        )
                    },
                    label = {
                        Text(
                            text = label,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    },
                )
            }
        },
        content = content,
    )
}
