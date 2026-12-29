package com.anibox.mobile.ui.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlin.math.abs

/**
 * 发现页顶部滚动感知 NestedScrollConnection：
 * - 页面内容向上滚（手指上滑浏览下方内容，dy < 0）超过阈值时平滑收起分段胶囊到「发现」右侧；
 * - 页面内容向下滚（手指下滑回到顶部，dy > 0）超过阈值时平滑展开回整行胶囊。
 */
@Composable
internal fun rememberDiscoverHeaderNestedScroll(
    collapsed: Boolean,
    onCollapsedChange: (Boolean) -> Unit,
): NestedScrollConnection {
    val density = LocalDensity.current
    val collapseThresholdPx = remember(density) { with(density) { 26.dp.toPx() } }
    val expandThresholdPx = remember(density) { with(density) { 20.dp.toPx() } }

    return remember(collapsed, onCollapsedChange, collapseThresholdPx, expandThresholdPx) {
        var accum = 0f
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val dy = available.y
                if (abs(dy) < 0.5f) return Offset.Zero

                // 方向反转时清零累计，避免抖动误触
                if ((dy < 0f && accum > 0f) || (dy > 0f && accum < 0f)) {
                    accum = 0f
                }
                accum += dy

                if (!collapsed && accum <= -collapseThresholdPx) {
                    accum = 0f
                    onCollapsedChange(true)
                } else if (collapsed && accum >= expandThresholdPx) {
                    accum = 0f
                    onCollapsedChange(false)
                }
                return Offset.Zero
            }
        }
    }
}

/**
 * 发现页可收起顶部导航栏（Apple Spring 连续形变）：
 * - 展开态（collapsed = false）：
 *   第 1 行「发现」+ 右侧搜索 / 刷新按钮；
 *   第 2 行全宽 3 枚液态玻璃分段胶囊（精选流 / 每日放送 / 高级检索）。
 * - 收起态（collapsed = true）：
 *   同一枚分段胶囊沿连续轨迹向上收起并精准嵌入「发现」右侧、刷新按钮左侧，
 *   搜索按钮平滑淡出让位（胶囊内已含高级检索），选中高亮滑块带阻尼弹簧无缝跟随。
 */
@Composable
internal fun DiscoverCollapsibleHeader(
    activeTab: DiscoverTab,
    collapsed: Boolean,
    refreshing: Boolean = false,
    onSelectTab: (DiscoverTab) -> Unit,
    onClickSearch: () -> Unit,
    onClickRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette

    // 仅在真正刷新时启用无限旋转动画，避免静置状态下每帧空转唤醒渲染管线
    val refreshSpin = if (refreshing) {
        rememberInfiniteTransition(label = "discover_refresh_spin").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 750, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "discover_refresh_angle",
        ).value
    } else {
        0f
    }

    // Apple 风格轻微阻尼 Spring，过渡自然流畅不生硬
    val p by animateFloatAsState(
        targetValue = if (collapsed) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.86f,
            stiffness = 380f,
        ),
        label = "discover_header_collapse",
    )

    val topRowHeight = 40.dp
    val expandedPillHeight = 42.dp
    val collapsedPillHeight = 34.dp
    val gapExpanded = 10.dp

    val totalHeight = lerp(topRowHeight + gapExpanded + expandedPillHeight, topRowHeight, p)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
            .height(totalHeight),
    ) {
        val availWidth = maxWidth
        val titleFontSize = (22f + (18.5f - 22f) * p).sp
        val hamburgerAvoidPad = 46.dp
        val titleSlotWidth = 42.dp + hamburgerAvoidPad
        val refreshBtnSize = lerp(36.dp, 32.dp, p)
        val searchBtnSize = 36.dp

        // 1. 左侧「发现」标题（避让全局左上角汉堡切换按钮，收起时微缩字号与胶囊视觉平衡）
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = hamburgerAvoidPad)
                .height(topRowHeight),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = "发现",
                fontSize = titleFontSize,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
                maxLines = 1,
            )
        }

        // 2. 右侧搜索 / 刷新按钮：收起时搜索钮平滑缩放淡出，刷新钮稳居最右侧且置顶可点
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .zIndex(4f)
                .height(topRowHeight),
            horizontalArrangement = Arrangement.spacedBy(lerp(8.dp, 0.dp, p)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val searchAlpha = (1f - p * 1.45f).coerceIn(0f, 1f)
            if (searchAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .size(lerp(searchBtnSize, 0.dp, p))
                        .graphicsLayer {
                            alpha = searchAlpha
                            val sc = 1f - 0.35f * p
                            scaleX = sc
                            scaleY = sc
                        }
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark, strong = true)
                        .clickable(enabled = !collapsed, onClick = onClickSearch),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索",
                        tint = palette.text0,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(refreshBtnSize)
                    .clickable(onClick = onClickRefresh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "刷新",
                    tint = if (refreshing) palette.primary else palette.text0,
                    modifier = Modifier
                        .size(lerp(20.dp, 19.dp, p))
                        .graphicsLayer {
                            rotationZ = if (refreshing) refreshSpin else 0f
                        },
                )
            }
        }

        // 3. 同一枚液态玻璃分段胶囊：从第 2 行全宽连续形变收起到「发现」右侧
        val expandedX = 0.dp
        val expandedY = topRowHeight + gapExpanded
        val expandedW = availWidth

        val collapsedX = titleSlotWidth + 4.dp
        val collapsedY = (topRowHeight - collapsedPillHeight) / 2f
        val collapsedW = (availWidth - collapsedX - refreshBtnSize - 4.dp).coerceAtLeast(212.dp)

        val pillX = lerp(expandedX, collapsedX, p)
        val pillY = lerp(expandedY, collapsedY, p)
        val pillW = lerp(expandedW, collapsedW, p)
        val pillH = lerp(expandedPillHeight, collapsedPillHeight, p)
        val pillRadius = lerp(18.dp, 17.dp, p)
        val innerPad = lerp(4.dp, 2.5.dp, p)
        val innerRadius = (pillRadius - innerPad).coerceAtLeast(12.dp)
        val tabFontSize = (12.5f + (11.5f - 12.5f) * p).sp

        Box(
            modifier = Modifier
                .zIndex(2f)
                .offset(x = pillX, y = pillY)
                .width(pillW)
                .height(pillH)
                .liquidGlassSurface(cornerRadius = pillRadius, isDark = palette.isDark, strong = true)
                .padding(innerPad),
        ) {
            // 滑动选中高亮药丸（带轻微 Spring 回弹）
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val tabs = DiscoverTab.entries
                val selectedIdx = tabs.indexOf(activeTab).coerceAtLeast(0)
                val segWidth = maxWidth / tabs.size
                val indicatorOffset by animateDpAsState(
                    targetValue = segWidth * selectedIdx,
                    animationSpec = spring(
                        dampingRatio = 0.82f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "discover_tab_indicator",
                )

                val indicatorShape = RoundedCornerShape(innerRadius)
                val indicatorBg = if (palette.isDark) {
                    Color.White.copy(alpha = 0.16f)
                } else {
                    Color.White
                }
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(segWidth)
                        .fillMaxHeight()
                        .shadow(
                            elevation = if (palette.isDark) 0.dp else 4.dp,
                            shape = indicatorShape,
                            ambientColor = Color.Black.copy(alpha = 0.08f),
                            spotColor = Color.Black.copy(alpha = 0.08f),
                        )
                        .clip(indicatorShape)
                        .background(indicatorBg),
                )

                Row(modifier = Modifier.fillMaxSize()) {
                    tabs.forEach { tab ->
                        val selected = activeTab == tab
                        val labelColor by animateColorAsState(
                            targetValue = if (selected) palette.text0 else palette.text2,
                            animationSpec = tween(180),
                            label = "discover_tab_color_${tab.name}",
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(indicatorShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onSelectTab(tab) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (p > 0.55f) tab.shortLabel else tab.label,
                                fontSize = tabFontSize,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = labelColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
