package com.anibox.tv.ui.iptv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay

/**
 * 全屏直播左侧浅灰毛玻璃遥控器选台抽屉（支持双栏分组 + 顶部明确可达的收藏/切线操作栏）：
 * - 顶部栏：「收藏 / 已收藏」+「换线路（n/m）」，列表首项按上键或遥控器菜单键均可稳定直达，左右键在两钮间顺滑切换；
 * - 左栏（多分组时显示）：聚焦即实时预览右侧频道，按右键/确定进入右侧频道列，按左键收起抽屉；
 * - 右栏（频道列）：打开抽屉自动滚动并落焦至当前正在播放的频道，按确定秒切并收起，按右键收起抽屉，按左键回分组栏。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun TvLiveChannelDrawer(
    allChannels: List<TvIptvChannel>,
    groupNames: List<String>,
    favoriteIds: Set<String>,
    currentChannel: TvIptvChannel,
    currentLineIndex: Int,
    selectedGroup: String,
    onSelectGroup: (String) -> Unit,
    onPickChannel: (groupChannels: List<TvIptvChannel>, pickedChannel: TvIptvChannel) -> Unit,
    onToggleFavorite: (TvIptvChannel) -> Unit,
    onSwitchLine: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val hasMultiGroups = groupNames.size > 1
    val displayedChannels = remember(allChannels, selectedGroup, favoriteIds) {
        when (selectedGroup) {
            "全部" -> allChannels
            "收藏" -> allChannels.filter { it.id in favoriteIds }
            else -> allChannels.filter { it.group == selectedGroup }
        }
    }

    val groupListState = rememberLazyListState()
    val channelListState = rememberLazyListState()
    val favoriteFocus = remember { FocusRequester() }
    val switchLineFocus = remember { FocusRequester() }
    val activeGroupFocus = remember { FocusRequester() }
    val activeChannelFocus = remember { FocusRequester() }

    val activeGroupIdx = remember(groupNames, selectedGroup) {
        groupNames.indexOf(selectedGroup).coerceAtLeast(0)
    }
    val activeChannelIdx = remember(displayedChannels, currentChannel.id) {
        val hit = displayedChannels.indexOfFirst { it.id == currentChannel.id }
        if (hit >= 0) hit else 0
    }
    var focusedChannelId by remember(currentChannel.id) { mutableStateOf(currentChannel.id) }
    val targetFavChannel = remember(focusedChannelId, displayedChannels, currentChannel) {
        displayedChannels.firstOrNull { it.id == focusedChannelId } ?: currentChannel
    }
    val isFav = targetFavChannel.id in favoriteIds
    val lineCount = currentChannel.sources.size.coerceAtLeast(1)
    val lineLabel = if (lineCount > 1) {
        "线路 ${(currentLineIndex % lineCount) + 1}/$lineCount"
    } else {
        "切换线路"
    }

    // 打开抽屉后自动定位当前分组与正在播放的频道，并把初始焦点交给当前频道项（无频道时落到收藏钮）
    LaunchedEffect(Unit) {
        if (hasMultiGroups && activeGroupIdx > 0) {
            runCatching { groupListState.scrollToItem((activeGroupIdx - 1).coerceAtLeast(0)) }
        }
        if (displayedChannels.isNotEmpty()) {
            runCatching { channelListState.scrollToItem((activeChannelIdx - 2).coerceAtLeast(0)) }
        }
        delay(60L)
        if (displayedChannels.isNotEmpty()) {
            runCatching { activeChannelFocus.requestFocus() }
        } else if (hasMultiGroups) {
            runCatching { activeGroupFocus.requestFocus() }
        } else {
            runCatching { favoriteFocus.requestFocus() }
        }
    }

    // 切换分组预览时确保新分组的目标频道滚入视口，保证按右键进入右栏频道列时 100% 挂载命中
    LaunchedEffect(selectedGroup) {
        if (displayedChannels.isNotEmpty()) {
            runCatching { channelListState.scrollToItem((activeChannelIdx - 2).coerceAtLeast(0)) }
        }
    }

    val bringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 36.dp, bottomMargin = 64.dp)
    val drawerWidth = if (hasMultiGroups) 516.dp else 420.dp

    Column(
        modifier = modifier
            .width(drawerWidth)
            .fillMaxHeight()
            .background(Color(0xD6333946))
            .border(1.dp, palette.glassBorder)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Menu) {
                    runCatching { favoriteFocus.requestFocus() }
                    true
                } else {
                    false
                }
            }
            .padding(horizontal = 22.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 顶部标题与明确可达的操作按钮栏（收藏 + 切换线路）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "频道列表",
                    color = palette.textPrimary,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "${displayedChannels.size} 个频道",
                    color = palette.textSecondary,
                    fontSize = 14.sp,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionPill(
                    onClick = { onToggleFavorite(targetFavChannel) },
                    selected = isFav,
                    horizontalPadding = 16.dp,
                    verticalPadding = 10.dp,
                    modifier = Modifier
                        .focusRequester(favoriteFocus)
                        .focusProperties {
                            right = switchLineFocus
                            left = FocusRequester.Cancel
                            up = FocusRequester.Cancel
                        },
                ) { _, fg ->
                    TvAnimatedIcon(
                        imageVector = if (isFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (isFav) "已收藏" else "收藏",
                        tint = if (isFav) palette.danger else fg,
                        modifier = Modifier.size(19.dp),
                    )
                    Text(
                        text = if (isFav) "已收藏" else "收藏",
                        color = fg,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                TvActionPill(
                    onClick = onSwitchLine,
                    horizontalPadding = 16.dp,
                    verticalPadding = 10.dp,
                    modifier = Modifier
                        .focusRequester(switchLineFocus)
                        .focusProperties {
                            left = favoriteFocus
                            right = FocusRequester.Cancel
                            up = FocusRequester.Cancel
                        },
                ) { _, fg ->
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = "切换线路",
                        tint = fg,
                        modifier = Modifier.size(19.dp),
                    )
                    Text(
                        text = lineLabel,
                        color = fg,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // 细分隔线
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.12f)),
        )

        // 主体：左栏分组 + 右栏频道列表
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (hasMultiGroups) {
                CompositionLocalProvider(LocalBringIntoViewSpec provides bringSpec) {
                    LazyColumn(
                        state = groupListState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 32.dp),
                        modifier = Modifier
                            .width(126.dp)
                            .fillMaxHeight()
                            .focusRestorer()
                            .focusGroup()
                            .tvDpadEdgeScroll(groupListState)
                            .tvVerticalFadingEdge(
                                listState = groupListState,
                                topFadeHeight = 16.dp,
                                bottomFadeHeight = 28.dp,
                            ),
                    ) {
                        itemsIndexed(groupNames, key = { _, g -> "grp_$g" }) { idx, grp ->
                            val selected = grp == selectedGroup
                            val countHint = when (grp) {
                                "收藏" -> favoriteIds.size
                                else -> 0
                            }
                            TvFocusCard(
                                onClick = {
                                    onSelectGroup(grp)
                                    if (displayedChannels.isNotEmpty()) {
                                        runCatching { activeChannelFocus.requestFocus() }
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                focusedScale = 1.03f,
                                unfocusedBg = if (selected) Color.White.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.05f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (idx == activeGroupIdx) Modifier.focusRequester(activeGroupFocus) else Modifier)
                                    .onFocusChanged { st ->
                                        if (st.isFocused && selectedGroup != grp) {
                                            onSelectGroup(grp)
                                        }
                                    }
                                    .focusProperties {
                                        if (idx == 0) up = favoriteFocus
                                        right = if (displayedChannels.isNotEmpty()) activeChannelFocus else favoriteFocus
                                    }
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) {
                                            onDismiss()
                                            true
                                        } else {
                                            false
                                        }
                                    },
                            ) { focused ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = grp,
                                        color = when {
                                            focused -> Color.White
                                            selected -> palette.accent
                                            else -> palette.textPrimary
                                        },
                                        fontSize = 16.sp,
                                        fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (countHint > 0) {
                                        Text(
                                            text = "$countHint",
                                            color = palette.textSecondary,
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 右栏频道列表
            if (displayedChannels.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (selectedGroup == "收藏") "暂未收藏任何频道" else "当前分组暂无频道",
                        color = palette.textSecondary,
                        fontSize = 16.sp,
                    )
                }
            } else {
                CompositionLocalProvider(LocalBringIntoViewSpec provides bringSpec) {
                    LazyColumn(
                        state = channelListState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 36.dp),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .tvDpadEdgeScroll(channelListState)
                            .tvVerticalFadingEdge(
                                listState = channelListState,
                                topFadeHeight = 16.dp,
                                bottomFadeHeight = 28.dp,
                            ),
                    ) {
                        itemsIndexed(displayedChannels, key = { _, ch -> "dr_${selectedGroup}_${ch.id}" }) { idx, ch ->
                            val active = ch.id == currentChannel.id
                            val chFav = ch.id in favoriteIds
                            TvFocusCard(
                                onClick = { onPickChannel(displayedChannels, ch) },
                                shape = RoundedCornerShape(13.dp),
                                focusedScale = 1.025f,
                                unfocusedBg = if (active) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (idx == activeChannelIdx) Modifier.focusRequester(activeChannelFocus) else Modifier)
                                    .onFocusChanged { st ->
                                        if (st.isFocused) {
                                            focusedChannelId = ch.id
                                        }
                                    }
                                    .focusProperties {
                                        if (idx == 0) up = favoriteFocus
                                        if (hasMultiGroups) {
                                            left = activeGroupFocus
                                        } else {
                                            left = FocusRequester.Cancel
                                        }
                                    }
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight) {
                                            onDismiss()
                                            true
                                        } else {
                                            false
                                        }
                                    },
                            ) { focused ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 13.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (active) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(if (focused) Color.White else palette.accent),
                                        )
                                    }
                                    Text(
                                        text = "${idx + 1}  ${ch.name}",
                                        color = when {
                                            focused -> Color.White
                                            active -> palette.accent
                                            else -> palette.textPrimary
                                        },
                                        fontSize = 17.sp,
                                        fontWeight = if (active || focused) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (chFav) {
                                        TvAnimatedIcon(
                                            imageVector = Icons.Rounded.Favorite,
                                            contentDescription = "已收藏",
                                            tint = palette.danger,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    if (!hasMultiGroups) {
                                        Text(
                                            text = ch.group,
                                            color = palette.textMuted,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                        )
                                    } else if (ch.sources.size > 1) {
                                        Text(
                                            text = "${ch.sources.size}线",
                                            color = palette.textSecondary,
                                            fontSize = 13.sp,
                                            maxLines = 1,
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
