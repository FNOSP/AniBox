package com.anibox.mobile.ui.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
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
    SideTabSpec(DiscoverTab.IPTV, Icons.Rounded.LiveTv),
    SideTabSpec(DiscoverTab.DUANJU, Icons.Rounded.Movie),
    SideTabSpec(DiscoverTab.CALENDAR, Icons.Rounded.CalendarMonth),
    SideTabSpec(DiscoverTab.SEARCH, Icons.Rounded.Search),
)

/**
 * 车机 / 矮横屏 / 启用左侧主导航时的发现页顶部水平液态玻璃标签胶囊条：
 * - 单行横排 5 个子分区切换按钮 + 刷新按钮，支持 horizontalScroll 永不裁剪；
 * - 避免与左侧主 SideNavRail 冲突，同时在 360~540dp 矮横屏车机上彻底解决竖向 325dp 侧栏上下溢出裁剪问题。
 */
@Composable
internal fun DiscoverCompactTopTabStrip(
    activeTab: DiscoverTab,
    refreshing: Boolean,
    extraTopPaddingDp: Int = 8,
    onSelectTab: (DiscoverTab) -> Unit,
    onClickRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val isDark = palette.isDark
    val shellBg = if (isDark) Color(0xFF141821).copy(alpha = 0.78f) else Color.White.copy(alpha = 0.90f)
    val activeBg = if (isDark) Color.White.copy(alpha = 0.22f) else Color(0xFF151820).copy(alpha = 0.09f)
    val activeFg = if (isDark) Color.White else Color(0xFF11141C)
    val idleFg = if (isDark) Color.White.copy(alpha = 0.68f) else Color(0xFF5E6575)

    val spinAngle = if (refreshing) {
        val transition = rememberInfiniteTransition(label = "discoverTopStripSpin")
        val anim by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 820, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "discoverTopStripAngle",
        )
        anim
    } else {
        0f
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .displayCutoutPadding()
            .padding(start = 16.dp, end = 16.dp, top = extraTopPaddingDp.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .shadow(
                    elevation = if (isDark) 10.dp else 6.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.30f else 0.10f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.30f else 0.10f),
                )
                .clip(CircleShape)
                .background(shellBg)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DISCOVER_SIDE_TABS.forEach { spec ->
                val selected = spec.tab == activeTab
                val bg by animateColorAsState(
                    targetValue = if (selected) activeBg else Color.Transparent,
                    animationSpec = tween(160),
                    label = "discoverTopBg_${spec.tab.name}",
                )
                val tint by animateColorAsState(
                    targetValue = if (selected) activeFg else idleFg,
                    animationSpec = tween(160),
                    label = "discoverTopFg_${spec.tab.name}",
                )
                Row(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(CircleShape)
                        .background(bg)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelectTab(spec.tab) },
                        )
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = spec.icon,
                        contentDescription = spec.tab.label,
                        tint = tint,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = spec.tab.shortLabel,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = tint,
                        maxLines = 1,
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .size(42.dp)
                .shadow(
                    elevation = if (isDark) 10.dp else 6.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.30f else 0.10f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.30f else 0.10f),
                )
                .clip(CircleShape)
                .background(shellBg)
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
                tint = if (refreshing) palette.primary else activeFg,
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { rotationZ = spinAngle },
            )
        }
    }
}

/**
 * 大屏平板发现页左侧居中真悬浮液态玻璃标签切换栏：
 * - 展开态：竖向悬浮胶囊（精选 / IPTV / 短剧 / 放送 / 检索 + 刷新），自动避让四边系统栏与刘海，并支持滚动兜底；
 * - 下滑自动收缩态（collapsed = true）：丝滑收缩为一枚 46dp 圆形液态玻璃悬浮球，点击或回滑立即展开。
 */
@Composable
internal fun DiscoverSideTabRail(
    activeTab: DiscoverTab,
    collapsed: Boolean,
    refreshing: Boolean,
    onSelectTab: (DiscoverTab) -> Unit,
    onExpand: () -> Unit,
    onClickRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val isDark = palette.isDark

    val shellBg = if (isDark) Color(0xFF141821).copy(alpha = 0.68f) else Color.White.copy(alpha = 0.86f)
    val activeBg = if (isDark) Color.White.copy(alpha = 0.22f) else Color(0xFF151820).copy(alpha = 0.08f)
    val activeFg = if (isDark) Color.White else Color(0xFF11141C)
    val idleFg = if (isDark) Color.White.copy(alpha = 0.66f) else Color(0xFF5E6575)
    val dividerColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.07f)

    val activeSpec = DISCOVER_SIDE_TABS.firstOrNull { it.tab == activeTab } ?: DISCOVER_SIDE_TABS.first()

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

    Box(
        modifier = modifier
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(start = 14.dp, top = 8.dp, bottom = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        AnimatedContent(
            targetState = collapsed,
            transitionSpec = {
                (fadeIn(tween(200)) + scaleIn(spring(dampingRatio = 0.82f, stiffness = 420f), initialScale = 0.84f)) togetherWith
                    (fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.84f))
            },
            label = "discoverSideRailCollapse",
        ) { isCollapsed ->
            if (isCollapsed) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .shadow(
                            elevation = if (isDark) 12.dp else 8.dp,
                            shape = CircleShape,
                            ambientColor = Color.Black.copy(alpha = if (isDark) 0.34f else 0.12f),
                            spotColor = Color.Black.copy(alpha = if (isDark) 0.34f else 0.12f),
                        )
                        .clip(CircleShape)
                        .background(shellBg)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onExpand,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = activeSpec.icon,
                        contentDescription = activeSpec.tab.label,
                        tint = activeFg,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .width(58.dp)
                        .shadow(
                            elevation = if (isDark) 12.dp else 8.dp,
                            shape = RoundedCornerShape(28.dp),
                            ambientColor = Color.Black.copy(alpha = if (isDark) 0.32f else 0.10f),
                            spotColor = Color.Black.copy(alpha = if (isDark) 0.32f else 0.10f),
                        )
                        .clip(RoundedCornerShape(28.dp))
                        .background(shellBg)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(itemHeight * DISCOVER_SIDE_TABS.size),
                    ) {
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
                                        fontSize = 12.sp,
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
        }
    }
}
