package com.anibox.mobile.ui.profile

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

internal enum class MobileSkipTab(val shortLabel: String) {
    LOCAL("本地"),
    RESULTS("结果"),
    EXCLUDED("网盘"),
    SETTINGS("设置"),
}

internal enum class LocalSeriesFilter(val label: String) {
    ALL("全部"),
    UNANALYZED("未分析"),
    ANALYZED("已分析"),
    PARTIAL("部分分析"),
}

internal enum class LocalSeriesSort(val label: String) {
    UNANALYZED_FIRST("未分析优先"),
    ANALYZED_FIRST("已分析优先"),
    EPISODE_DESC("集数最多"),
    TITLE_ASC("按名称"),
}

/**
 * 顶部状态条 + Apple 风格单行液态玻璃分段控制器（彻底替代折行蓝白药丸）。
 */
@Composable
internal fun NasSmartSkipHeaderCard(
    ffmpegReady: Boolean,
    scanning: Boolean,
    loading: Boolean,
    activeTab: MobileSkipTab,
    localCount: Int,
    resultCount: Int,
    excludedCount: Int,
    onSelectTab: (MobileSkipTab) -> Unit,
    onScan: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val statusColor = if (ffmpegReady) Color(0xFF30D158) else Color(0xFFFF9F0A)
    val actionBg = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 第 1 行：精简状态圆点 + 右侧紧凑图标按钮（扫描 / 刷新）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = if (ffmpegReady) "NAS ffmpeg 就绪" else "未检测到 ffmpeg",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text1,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .glasmioPressScale(0.95f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(actionBg)
                        .clickable(enabled = !scanning, onClick = onScan)
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (scanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.6.dp,
                            color = palette.text0,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Radar,
                            contentDescription = null,
                            tint = palette.text0,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Text(
                        text = if (scanning) "扫描中" else "扫描",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text0,
                    )
                }

                Row(
                    modifier = Modifier
                        .glasmioPressScale(0.95f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(actionBg)
                        .clickable(enabled = !loading, onClick = onRefresh)
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = palette.text0,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "刷新",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text0,
                    )
                }
            }
        }

        // 第 2 行：单行 4 等分液态玻璃分段控制器（Spring 滑块）
        val tabs = MobileSkipTab.entries
        val selectedIdx = tabs.indexOf(activeTab).coerceAtLeast(0)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark, strong = true)
                .padding(3.dp),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val segWidth = maxWidth / tabs.size
                val indicatorOffset by animateDpAsState(
                    targetValue = segWidth * selectedIdx,
                    animationSpec = spring(
                        dampingRatio = 0.84f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "skip_seg_indicator",
                )
                val innerShape = RoundedCornerShape(11.dp)
                val indicatorBg = if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color.White

                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(segWidth)
                        .fillMaxHeight()
                        .shadow(
                            elevation = if (palette.isDark) 0.dp else 3.dp,
                            shape = innerShape,
                            ambientColor = Color.Black.copy(alpha = 0.08f),
                            spotColor = Color.Black.copy(alpha = 0.08f),
                        )
                        .clip(innerShape)
                        .background(indicatorBg),
                )

                Row(modifier = Modifier.fillMaxSize()) {
                    tabs.forEach { item ->
                        val selected = item == activeTab
                        val countStr = when (item) {
                            MobileSkipTab.LOCAL -> if (localCount > 0) " $localCount" else ""
                            MobileSkipTab.RESULTS -> if (resultCount > 0) " $resultCount" else ""
                            MobileSkipTab.EXCLUDED -> if (excludedCount > 0) " $excludedCount" else ""
                            MobileSkipTab.SETTINGS -> ""
                        }
                        val fg by animateColorAsState(
                            targetValue = if (selected) palette.text0 else palette.text2,
                            animationSpec = tween(150),
                            label = "skip_seg_fg_${item.name}",
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(innerShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onSelectTab(item) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${item.shortLabel}$countStr",
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = fg,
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

/**
 * 本地剧集筛选（全部 / 未分析 / 已分析 / 部分分析）+ 排序切换条。
 */
@Composable
internal fun NasSmartSkipFilterSortBar(
    filter: LocalSeriesFilter,
    sort: LocalSeriesSort,
    counts: Map<LocalSeriesFilter, Int>,
    onSelectFilter: (LocalSeriesFilter) -> Unit,
    onCycleSort: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val activeBg = if (palette.isDark) Color(0xFFF2F2F2) else Color(0xFF1C1D1B)
    val activeFg = if (palette.isDark) Color(0xFF141413) else Color.White
    val idleBg = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LazyRow(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(LocalSeriesFilter.entries, key = { it.name }) { item ->
                val selected = item == filter
                val cnt = counts[item] ?: 0
                val bg by animateColorAsState(
                    targetValue = if (selected) activeBg else idleBg,
                    animationSpec = tween(150),
                    label = "filter_bg_${item.name}",
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) activeFg else palette.text1,
                    animationSpec = tween(150),
                    label = "filter_fg_${item.name}",
                )
                Box(
                    modifier = Modifier
                        .glasmioPressScale(0.95f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(bg)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onSelectFilter(item) }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "${item.label} $cnt",
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = fg,
                        maxLines = 1,
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .glasmioPressScale(0.95f)
                .clip(RoundedCornerShape(999.dp))
                .background(idleBg)
                .clickable(onClick = onCycleSort)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SwapVert,
                contentDescription = "切换排序",
                tint = palette.text0,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = sort.label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text0,
                maxLines = 1,
            )
        }
    }
}

/**
 * 2:3 剧集竖版封面组件（有海报时通过 FnPosterImage 加载，无海报时优雅渐变首字占位）。
 */
@Composable
internal fun NasSmartSkipPosterThumb(
    title: String,
    posterPath: String?,
    repository: FnMediaRepository?,
    session: FnSession?,
    width: Dp = 72.dp,
    height: Dp = 104.dp,
    cornerRadius: Dp = 10.dp,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val shape = RoundedCornerShape(cornerRadius)
    val borderColor = if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)

    Box(
        modifier = modifier
            .width(width)
            .height(height)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        if (palette.isDark) Color(0xFF25324A) else Color(0xFFE3EAF6),
                        if (palette.isDark) Color(0xFF1A2233) else Color(0xFFD2DCEE),
                    ),
                ),
            )
            .border(0.7.dp, borderColor, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (!posterPath.isNullOrBlank() && repository != null && session != null) {
            FnPosterImage(
                repository = repository,
                session = session,
                path = posterPath,
                width = 240,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = title.trim().take(1).ifEmpty { "剧" },
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text2.copy(alpha = 0.72f),
            )
        }
    }
}
