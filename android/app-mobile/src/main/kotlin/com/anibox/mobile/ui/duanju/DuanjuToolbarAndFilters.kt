package com.anibox.mobile.ui.duanju

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

private val RANK_MODES = listOf(
    DuanjuFeedMode.RECOMMEND,
    DuanjuFeedMode.HOT,
    DuanjuFeedMode.NEW,
    DuanjuFeedMode.LATEST,
)

/**
 * 短剧页顶部紧凑工具栏 + 高可读折叠面板（频道标签 / 剧种 / 全量多维分类筛选 / 链接解析）：
 * - 展开面板与链接输入框均使用高不透明度雾面实体底色与清晰描边阴影，杜绝透穿底层海报和文字；
 * - 完整展示频道、剧种（短剧/漫剧/AI剧）及后端返回的全部分类筛选维度，点击任意题材直接切入分类库浏览。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DuanjuCollapsibleToolbar(
    mode: DuanjuFeedMode,
    genre: DuanjuGenre,
    filterRows: List<DuanjuFilterRow>,
    filters: Map<String, String>,
    queryInput: String,
    submittedQuery: String,
    tabsExpanded: Boolean,
    shareOpen: Boolean,
    shareInput: String,
    shareBusy: Boolean,
    favCount: Int,
    recentCount: Int,
    readyForFilters: Boolean,
    onToggleTabsExpanded: () -> Unit,
    onSelectMode: (DuanjuFeedMode, Boolean) -> Unit,
    onSelectGenre: (DuanjuGenre) -> Unit,
    onChangeFilter: (String, String?) -> Unit,
    onClearFilters: () -> Unit,
    onQueryInputChange: (String) -> Unit,
    onSubmitQuery: () -> Unit,
    onClearQuery: () -> Unit,
    onToggleShare: () -> Unit,
    onShareInputChange: (String) -> Unit,
    onSubmitShare: () -> Unit,
    onOpenHistoryMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val activeFilterCount = remember(filters) { filters.values.count { it.isNotBlank() } }
    val arrowRot by animateFloatAsState(
        targetValue = if (tabsExpanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
        label = "duanjuTabsArrow",
    )

    // 顶部控制条与展开面板的高可读实体雾面配色（杜绝透明穿透看不清）
    val barFill = if (palette.isDark) Color(0xEB1B2334) else Color(0xF2FFFFFF)
    val barBorder = if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color(0x180F172A)
    val panelFill = if (palette.isDark) Color(0xF6151C2C) else Color(0xFAFFFFFF)
    val panelBorder = if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color(0x1E0F172A)
    val panelShadow = Color.Black.copy(alpha = if (palette.isDark) 0.45f else 0.14f)
    val barShape = RoundedCornerShape(14.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 顶行单排控制条（40dp 统一高度，光学对齐）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 1. 当前标签折叠胶囊
            Row(
                modifier = Modifier
                    .height(40.dp)
                    .glasmioPressScale(0.96f)
                    .clip(barShape)
                    .background(if (tabsExpanded) palette.primary else barFill)
                    .then(
                        if (!tabsExpanded) Modifier.border(0.8.dp, barBorder, barShape) else Modifier,
                    )
                    .clickable(onClick = onToggleTabsExpanded)
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val labelText = when {
                    submittedQuery.isNotBlank() -> "搜索"
                    mode == DuanjuFeedMode.BROWSE && activeFilterCount > 0 -> "${mode.label} $activeFilterCount"
                    else -> mode.label
                }
                Text(
                    text = labelText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (tabsExpanded) palette.primaryOn else palette.text0,
                    maxLines = 1,
                )
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (tabsExpanded) "收起分类" else "展开分类",
                    tint = if (tabsExpanded) palette.primaryOn else palette.text1,
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { rotationZ = arrowRot },
                )
            }

            // 2. 高可读紧凑搜索框
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(barShape)
                    .background(barFill)
                    .border(0.8.dp, barBorder, barShape)
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "搜索",
                    tint = palette.text2,
                    modifier = Modifier.size(17.dp),
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (queryInput.isEmpty()) {
                        Text(
                            text = "搜索短剧",
                            fontSize = 13.sp,
                            color = palette.text3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = queryInput,
                        onValueChange = onQueryInputChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            fontSize = 13.sp,
                            color = palette.text0,
                            fontWeight = FontWeight.Normal,
                        ),
                        cursorBrush = SolidColor(palette.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSubmitQuery() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (queryInput.isNotEmpty() || submittedQuery.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(if (palette.isDark) Color.White.copy(alpha = 0.14f) else palette.bg2)
                            .clickable(onClick = onClearQuery),
                        contentAlignment = Alignment.Center,
                    ) {
                        AniBoxAnimatedIcon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "清空",
                            tint = palette.text1,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }

            // 3. 观看记录快捷按钮
            val historyActive = mode == DuanjuFeedMode.RECENT && submittedQuery.isBlank()
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .glasmioPressScale(0.95f)
                    .clip(barShape)
                    .background(if (historyActive) palette.primary else barFill)
                    .then(
                        if (!historyActive) Modifier.border(0.8.dp, barBorder, barShape) else Modifier,
                    )
                    .clickable(onClick = onOpenHistoryMode),
                contentAlignment = Alignment.Center,
            ) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = "观看记录",
                    tint = if (historyActive) palette.primaryOn else palette.text0,
                    modifier = Modifier.size(19.dp),
                )
            }

            // 4. 分享链接解析按钮
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .glasmioPressScale(0.95f)
                    .clip(barShape)
                    .background(if (shareOpen) palette.primary else barFill)
                    .then(
                        if (!shareOpen) Modifier.border(0.8.dp, barBorder, barShape) else Modifier,
                    )
                    .clickable(onClick = onToggleShare),
                contentAlignment = Alignment.Center,
            ) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.Link,
                    contentDescription = "解析链接",
                    tint = if (shareOpen) palette.primaryOn else palette.text0,
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        // 折叠展开区：分享链接输入框（高不透明度实体雾面卡片，绝不透穿底层内容）
        AnimatedVisibility(
            visible = shareOpen,
            enter = fadeIn(tween(200)) + expandVertically(spring(dampingRatio = 0.86f, stiffness = 400f)),
            exit = fadeOut(tween(160)) + shrinkVertically(spring(dampingRatio = 0.88f, stiffness = 420f)),
        ) {
            val shareCardShape = RoundedCornerShape(16.dp)
            val inputFill = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF1F5FA)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(12.dp, shareCardShape, ambientColor = panelShadow, spotColor = panelShadow)
                    .clip(shareCardShape)
                    .background(panelFill)
                    .border(0.9.dp, panelBorder, shareCardShape)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(inputFill)
                        .border(0.8.dp, barBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (shareInput.isEmpty()) {
                            Text("粘贴红果分享文案或链接", fontSize = 13.sp, color = palette.text2, maxLines = 1)
                        }
                        BasicTextField(
                            value = shareInput,
                            onValueChange = onShareInputChange,
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 13.sp, color = palette.text0),
                            cursorBrush = SolidColor(palette.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { onSubmitShare() }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.primary)
                        .clickable(enabled = !shareBusy, onClick = onSubmitShare)
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (shareBusy) "解析中" else "打开",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryOn,
                    )
                }
            }
        }

        // 折叠展开区：高可读完整频道标签 + 剧种 + 全量多维分类筛选抽屉
        AnimatedVisibility(
            visible = tabsExpanded,
            enter = fadeIn(tween(220)) + expandVertically(spring(dampingRatio = 0.85f, stiffness = 380f)),
            exit = fadeOut(tween(170)) + shrinkVertically(spring(dampingRatio = 0.88f, stiffness = 420f)),
        ) {
            val drawerShape = RoundedCornerShape(18.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 396.dp)
                    .shadow(14.dp, drawerShape, ambientColor = panelShadow, spotColor = panelShadow)
                    .clip(drawerShape)
                    .background(panelFill)
                    .border(0.9.dp, panelBorder, drawerShape)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                // 分组 1：频道与个人栏目
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    RANK_MODES.forEach { tab ->
                        val selected = submittedQuery.isBlank() && mode == tab
                        DuanjuFoldChip(
                            label = tab.label,
                            selected = selected,
                            onClick = { onSelectMode(tab, true) },
                        )
                    }
                    DuanjuFoldChip(
                        label = DuanjuFeedMode.BROWSE.label,
                        selected = submittedQuery.isBlank() && mode == DuanjuFeedMode.BROWSE,
                        onClick = { onSelectMode(DuanjuFeedMode.BROWSE, false) },
                    )
                    DuanjuFoldChip(
                        label = if (recentCount > 0) "观看记录 $recentCount" else "观看记录",
                        selected = submittedQuery.isBlank() && mode == DuanjuFeedMode.RECENT,
                        onClick = { onSelectMode(DuanjuFeedMode.RECENT, true) },
                    )
                    DuanjuFoldChip(
                        label = if (favCount > 0) "收藏 $favCount" else "收藏",
                        selected = submittedQuery.isBlank() && mode == DuanjuFeedMode.FAV,
                        onClick = { onSelectMode(DuanjuFeedMode.FAV, true) },
                    )
                }

                // 分组 2：剧种与完整分类筛选（就绪后始终可见，点选直接切入分类库浏览）
                if (readyForFilters) {
                    HorizontalDivider(color = panelBorder, thickness = 0.6.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "剧种",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text2,
                                modifier = Modifier.padding(end = 2.dp),
                            )
                            DuanjuGenre.entries.forEach { g ->
                                val genreActive = (mode == DuanjuFeedMode.BROWSE || mode == DuanjuFeedMode.LATEST) && genre == g
                                DuanjuFoldChip(
                                    label = g.label,
                                    selected = genreActive,
                                    compact = true,
                                    onClick = { onSelectGenre(g) },
                                )
                            }
                        }
                        if (activeFilterCount > 0) {
                            Text(
                                text = "重置",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(onClick = onClearFilters)
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                            )
                        }
                    }

                    if (filterRows.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            filterRows.forEach { row ->
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    contentPadding = PaddingValues(end = 4.dp),
                                ) {
                                    item {
                                        Text(
                                            text = row.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text2,
                                            modifier = Modifier.padding(end = 2.dp),
                                        )
                                    }
                                    item {
                                        val isAllSelected = mode == DuanjuFeedMode.BROWSE && filters[row.key].isNullOrEmpty()
                                        DuanjuFoldChip(
                                            label = "全部",
                                            selected = isAllSelected,
                                            compact = true,
                                            onClick = { onChangeFilter(row.key, null) },
                                        )
                                    }
                                    items(row.options, key = { "${row.key}_${it.value}" }) { opt ->
                                        DuanjuFoldChip(
                                            label = opt.label,
                                            selected = mode == DuanjuFeedMode.BROWSE && filters[row.key] == opt.value,
                                            compact = true,
                                            onClick = { onChangeFilter(row.key, opt.value) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DuanjuFoldChip(
    label: String,
    selected: Boolean,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val bg by animateColorAsState(
        targetValue = when {
            selected -> palette.primary
            palette.isDark -> Color.White.copy(alpha = 0.11f)
            else -> Color(0xFFEDF1F7)
        },
        animationSpec = tween(150),
        label = "djFoldChipBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) palette.primaryOn else palette.text0,
        animationSpec = tween(150),
        label = "djFoldChipFg",
    )
    Box(
        modifier = Modifier
            .glasmioPressScale(0.96f)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(
                horizontal = if (compact) 11.dp else 13.dp,
                vertical = if (compact) 5.dp else 7.dp,
            ),
    ) {
        Text(
            text = label,
            fontSize = if (compact) 12.sp else 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}
