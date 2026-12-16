package com.anibox.mobile.ui.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.R
import com.anibox.mobile.ui.components.MainTab
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 平板模式左侧悬浮液态玻璃侧边导航栏（对齐 iPadOS / Apple TV+ 体验）：
 * - 顶部显示 AniBox 品牌图标，中部居中排列 3 个带文字的大尺寸导航项；
 * - 选中项带圆角柔和胶囊底色与弹性微缩放；
 * - 重复点击当前 Tab 触发回顶与刷新。
 */
@Composable
fun TabletNavigationRail(
    activeTab: MainTab,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val items = listOf(
        Triple(MainTab.HOME, "首页", Icons.Rounded.Home),
        Triple(MainTab.DISCOVER, "发现", Icons.Rounded.Search),
        Triple(MainTab.PROFILE, "我的", Icons.Rounded.Person),
    )

    Box(
        modifier = modifier
            .width(96.dp)
            .fillMaxHeight()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(start = 12.dp, top = 14.dp, bottom = 14.dp, end = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(76.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(28.dp))
                .liquidGlassSurface(cornerRadius = 28.dp, isDark = palette.isDark, strong = true)
                .padding(vertical = 18.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 顶部品牌 Logo
            Image(
                painter = painterResource(id = R.drawable.anibox_logo),
                contentDescription = "AniBox",
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp)),
            )

            // 中部主导航项
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items.forEach { (tab, label, icon) ->
                    TabletRailItem(
                        icon = icon,
                        label = label,
                        selected = tab == activeTab,
                        onClick = { onSelect(tab) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun TabletRailItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val pillBg by animateColorAsState(
        targetValue = if (selected) {
            if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(180),
        label = "railPillBg_$label",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) palette.text0 else palette.text2,
        animationSpec = tween(180),
        label = "railFg_$label",
    )
    val iconSize by animateDpAsState(
        targetValue = if (selected) 25.dp else 23.dp,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 420f),
        label = "railIconSize_$label",
    )

    Column(
        modifier = Modifier
            .width(60.dp)
            .height(60.dp)
            .glasmioPressScale(0.94f)
            .clip(RoundedCornerShape(18.dp))
            .background(pillBg)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(iconSize),
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
        )
    }
}
