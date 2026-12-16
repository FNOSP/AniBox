package com.anibox.mobile.ui.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors

private data class SideTabSpec(
    val tab: DiscoverTab,
    val icon: ImageVector,
)

private val DISCOVER_SIDE_TABS = listOf(
    SideTabSpec(DiscoverTab.FLOW, Icons.Rounded.AutoAwesome),
    SideTabSpec(DiscoverTab.CALENDAR, Icons.Rounded.CalendarMonth),
    SideTabSpec(DiscoverTab.SEARCH, Icons.Rounded.Search),
)

/**
 * 平板模式发现页左侧居中悬浮液态玻璃标签切换栏：
 * - 将「精选 / 放送 / 检索」从顶部移至屏幕左侧垂直居中，彻底释放顶部空间；
 * - 选中态带阻尼弹簧垂直滑动指示器，底部附带轻量刷新按钮。
 */
@Composable
internal fun DiscoverSideTabRail(
    activeTab: DiscoverTab,
    refreshing: Boolean,
    onSelectTab: (DiscoverTab) -> Unit,
    onClickRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val isDark = palette.isDark

    // 与顶部 TabletTopCapsule 保持 1:1 统一的真悬浮液态玻璃材质与阴影
    val shellBg = if (isDark) Color(0xFF141821).copy(alpha = 0.68f) else Color.White.copy(alpha = 0.86f)
    val activeBg = if (isDark) Color.White.copy(alpha = 0.22f) else Color(0xFF151820).copy(alpha = 0.08f)
    val activeFg = if (isDark) Color.White else Color(0xFF11141C)
    val idleFg = if (isDark) Color.White.copy(alpha = 0.66f) else Color(0xFF5E6575)
    val dividerColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.07f)

    val itemHeight = 52.dp
    val activeIndex = DISCOVER_SIDE_TABS.indexOfFirst { it.tab == activeTab }.coerceAtLeast(0)
    val indicatorOffsetY by animateDpAsState(
        targetValue = itemHeight * activeIndex,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
        label = "discoverSideRailOffset",
    )

    val spinAngle = if (refreshing) {
        val transition = rememberInfiniteTransition(label = "discoverSideRefreshSpin")
        val anim by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 820, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "discoverSideRefreshAngle",
        )
        anim
    } else {
        0f
    }

    Column(
        modifier = modifier
            .padding(start = 14.dp)
            .width(58.dp)
            .shadow(
                elevation = if (isDark) 12.dp else 8.dp,
                shape = RoundedCornerShape(28.dp),
                ambientColor = Color.Black.copy(alpha = if (isDark) 0.32f else 0.10f),
                spotColor = Color.Black.copy(alpha = if (isDark) 0.32f else 0.10f),
            )
            .clip(RoundedCornerShape(28.dp))
            .background(shellBg)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(itemHeight * DISCOVER_SIDE_TABS.size),
        ) {
            // 垂直滑动选中指示胶囊
            Box(
                modifier = Modifier
                    .offset(y = indicatorOffsetY)
                    .fillMaxWidth()
                    .height(itemHeight)
                    .clip(RoundedCornerShape(22.dp))
                    .background(activeBg),
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                DISCOVER_SIDE_TABS.forEach { spec ->
                    val selected = spec.tab == activeTab
                    val tint by animateColorAsState(
                        targetValue = if (selected) activeFg else idleFg,
                        animationSpec = tween(160),
                        label = "discoverSideTint_${spec.tab.name}",
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(itemHeight)
                            .clip(RoundedCornerShape(22.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSelectTab(spec.tab) },
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                    ) {
                        Icon(
                            imageVector = spec.icon,
                            contentDescription = spec.tab.label,
                            tint = tint,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = spec.tab.shortLabel,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = tint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .width(26.dp)
                .height(0.5.dp)
                .background(dividerColor),
        )

        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClickRefresh,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "刷新",
                tint = idleFg,
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { rotationZ = spinAngle },
            )
        }
    }
}
