package com.anibox.mobile.ui.profile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
 * 可折叠的筛选 + 排序工具栏：
 * - 收起态仅显示一行完整不截断的「筛选：当前状态 ⌄」+「⇅ 排序」；
 * - 点击筛选胶囊平滑展开全部 4 个筛选选项与 4 个排序选项，选中后自动收起。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NasSmartSkipFilterSortBar(
    filter: LocalSeriesFilter,
    sort: LocalSeriesSort,
    counts: Map<LocalSeriesFilter, Int>,
    onSelectFilter: (LocalSeriesFilter) -> Unit,
    onSelectSort: (LocalSeriesSort) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val activeBg = if (palette.isDark) Color(0xFFF2F2F2) else Color(0xFF1C1D1B)
    val activeFg = if (palette.isDark) Color(0xFF141413) else Color.White
    val idleBg = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)

    var expanded by remember { mutableStateOf(false) }
    val arrowRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "filter_arrow_rot",
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val currentCnt = counts[filter] ?: 0
            Row(
                modifier = Modifier
                    .glasmioPressScale(0.96f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (expanded || filter != LocalSeriesFilter.ALL) activeBg else idleBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                val fg = if (expanded || filter != LocalSeriesFilter.ALL) activeFg else palette.text0
                Icon(
                    imageVector = Icons.Rounded.FilterList,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "${filter.label} $currentCnt",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = fg,
                    maxLines = 1,
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = fg.copy(alpha = 0.8f),
                    modifier = Modifier
                        .size(15.dp)
                        .graphicsLayer { rotationZ = arrowRot },
                )
            }

            Row(
                modifier = Modifier
                    .glasmioPressScale(0.96f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(idleBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        val entries = LocalSeriesSort.entries
                        onSelectSort(entries[(entries.indexOf(sort) + 1) % entries.size])
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SwapVert,
                    contentDescription = "切换排序",
                    tint = palette.text0,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = sort.label,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text0,
                    maxLines = 1,
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(180)) + expandVertically(
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
                expandFrom = Alignment.Top,
            ),
            exit = fadeOut(tween(140)) + shrinkVertically(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
                shrinkTowards = Alignment.Top,
            ),
        ) {
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "分析状态",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text2,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LocalSeriesFilter.entries.forEach { item ->
                            val selected = item == filter
                            val cnt = counts[item] ?: 0
                            Box(
                                modifier = Modifier
                                    .glasmioPressScale(0.95f)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (selected) activeBg else idleBg)
                                    .clickable {
                                        onSelectFilter(item)
                                        expanded = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = "${item.label} $cnt",
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) activeFg else palette.text0,
                                )
                            }
                        }
                    }

                    Text(
                        text = "排序方式",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text2,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LocalSeriesSort.entries.forEach { item ->
                            val selected = item == sort
                            Box(
                                modifier = Modifier
                                    .glasmioPressScale(0.95f)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (selected) activeBg else idleBg)
                                    .clickable {
                                        onSelectSort(item)
                                        expanded = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = item.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) activeFg else palette.text0,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 2:3 剧集竖版封面组件（支持固定宽高，也支持配合 `Modifier.weight(1f)` 自动按 2:3 比例撑满 1/3 列宽）。
 */
@Composable
internal fun NasSmartSkipPosterThumb(
    title: String,
    posterPath: String?,
    repository: FnMediaRepository?,
    session: FnSession?,
    width: Dp? = null,
    height: Dp? = null,
    cornerRadius: Dp = 12.dp,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val shape = RoundedCornerShape(cornerRadius)
    val borderColor = if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)

    val sizeModifier = if (width != null && height != null) {
        modifier.width(width).height(height)
    } else {
        modifier.aspectRatio(2f / 3f)
    }

    Box(
        modifier = sizeModifier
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
                width = 300,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = title.trim().take(1).ifEmpty { "剧" },
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text2.copy(alpha = 0.72f),
            )
        }
    }
}
