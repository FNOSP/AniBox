package com.anibox.tv.ui.iptv

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.ui.components.LocalTvLitePerformance
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay

/**
 * Apple TV 风格全屏直播左侧悬浮液态毛玻璃双栏选台抽屉：
 * - 外框采用同心圆圆角（24dp 外框 / 12~14dp 内部胶囊）+ 浅灰半透渐变玻璃面板，四周保留呼吸边距；
 * - 未聚焦分组与频道项零厚重描边（彻底告别砖块胶囊堆砌），仅当前选中分组/在播频道以温和半透底与微光指示点区分；
 * - 聚焦态切换高对比纯白圆角胶囊（深色文字、零超界放大裁切、零底部阴影脏边）；
 * - 顶部栏：「收藏 / 已收藏」+「线路 n/m」，列表首项按上键或遥控器菜单键均可稳定直达。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun TvLiveChannelDrawer(
    allChannels: List<TvIptvChannel>,
    groupNames: List<String>,
    favoriteIds: Set<String>,
    currentChannel: TvIptvChannel,
    currentLineIndex: Int,
    totalLineCount: Int = currentChannel.sources.size,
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
    val lineCount = totalLineCount.coerceAtLeast(1)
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

    val bringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 40.dp, bottomMargin = 68.dp)
    val drawerWidth = if (hasMultiGroups) 540.dp else 432.dp
    val drawerShape = RoundedCornerShape(24.dp)

    Box(
        modifier = modifier
            .padding(start = 18.dp, top = 18.dp, bottom = 18.dp)
            .width(drawerWidth)
            .fillMaxHeight()
            .clip(drawerShape)
            .background(
                Brush.verticalGradient(
                    0f to Color(0xE03A4150),
                    0.52f to Color(0xDA2F3542),
                    1f to Color(0xE2262C37),
                ),
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.28f),
                    0.45f to Color.White.copy(alpha = 0.14f),
                    1f to Color.White.copy(alpha = 0.08f),
                ),
                shape = drawerShape,
            )
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Menu) {
                    runCatching { favoriteFocus.requestFocus() }
                    true
                } else {
                    false
                }
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 顶部标题与明确可达的操作按钮栏（收藏 + 切换线路）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "频道列表",
                        color = palette.textPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${displayedChannels.size} 个频道",
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionPill(
                        onClick = { onToggleFavorite(targetFavChannel) },
                        selected = isFav,
                        horizontalPadding = 16.dp,
                        verticalPadding = 9.dp,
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
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (isFav) "已收藏" else "收藏",
                            color = fg,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    TvActionPill(
                        onClick = onSwitchLine,
                        horizontalPadding = 16.dp,
                        verticalPadding = 9.dp,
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
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = lineLabel,
                            color = fg,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // 细微玻璃分隔线
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.11f)),
            )

            // 主体：左栏轻盈分组 rail + 细竖分隔线 + 右栏通透频道列表
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (hasMultiGroups) {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides bringSpec) {
                        LazyColumn(
                            state = groupListState,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                            modifier = Modifier
                                .width(136.dp)
                                .fillMaxHeight()
                                .focusRestorer()
                                .focusGroup()
                                .tvDpadEdgeScroll(groupListState)
                                .tvVerticalFadingEdge(
                                    listState = groupListState,
                                    topFadeHeight = 20.dp,
                                    bottomFadeHeight = 32.dp,
                                ),
                        ) {
                            itemsIndexed(groupNames, key = { _, g -> "grp_$g" }) { idx, grp ->
                                val selected = grp == selectedGroup
                                val countHint = if (grp == "收藏") favoriteIds.size else 0
                                DrawerGroupCapsuleRow(
                                    label = grp,
                                    countHint = countHint,
                                    selected = selected,
                                    onClick = {
                                        onSelectGroup(grp)
                                        if (displayedChannels.isNotEmpty()) {
                                            runCatching { activeChannelFocus.requestFocus() }
                                        }
                                    },
                                    onFocused = {
                                        if (selectedGroup != grp) {
                                            onSelectGroup(grp)
                                        }
                                    },
                                    onDismiss = onDismiss,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(if (idx == activeGroupIdx) Modifier.focusRequester(activeGroupFocus) else Modifier)
                                        .focusProperties {
                                            if (idx == 0) up = favoriteFocus
                                            right = if (displayedChannels.isNotEmpty()) activeChannelFocus else favoriteFocus
                                        },
                                )
                            }
                        }
                    }

                    // 极细竖向毛玻璃分隔线，自然建立左右主次层级
                    Box(
                        modifier = Modifier
                            .padding(vertical = 10.dp)
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(Color.White.copy(alpha = 0.09f)),
                    )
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
                            fontSize = 15.sp,
                        )
                    }
                } else {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides bringSpec) {
                        LazyColumn(
                            state = channelListState,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .tvDpadEdgeScroll(channelListState)
                                .tvVerticalFadingEdge(
                                    listState = channelListState,
                                    topFadeHeight = 20.dp,
                                    bottomFadeHeight = 32.dp,
                                ),
                        ) {
                            itemsIndexed(displayedChannels, key = { _, ch -> "dr_${selectedGroup}_${ch.id}" }) { idx, ch ->
                                val active = ch.id == currentChannel.id
                                val chFav = ch.id in favoriteIds
                                DrawerChannelCapsuleRow(
                                    indexNumber = idx + 1,
                                    channel = ch,
                                    active = active,
                                    favorite = chFav,
                                    showGroupHint = !hasMultiGroups,
                                    onClick = { onPickChannel(displayedChannels, ch) },
                                    onFocused = { focusedChannelId = ch.id },
                                    onDismiss = onDismiss,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(if (idx == activeChannelIdx) Modifier.focusRequester(activeChannelFocus) else Modifier)
                                        .focusProperties {
                                            if (idx == 0) up = favoriteFocus
                                            left = if (hasMultiGroups) activeGroupFocus else FocusRequester.Cancel
                                        },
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
 * Apple TV 侧栏分组轻盈胶囊行：
 * - 未聚焦零描边透明通透；选中态呈现轻浅毛玻璃底 + 左侧 3dp 垂直圆角指示条；
 * - 聚焦态平滑过渡为纯白高对比胶囊（深色文字），无超界缩放裁切。
 */
@Composable
private fun DrawerGroupCapsuleRow(
    label: String,
    countHint: Int,
    selected: Boolean,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val lite = LocalTvLitePerformance.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)

    val containerBg by animateColorAsState(
        targetValue = when {
            focused -> Color.White.copy(alpha = 0.94f)
            selected -> Color.White.copy(alpha = 0.14f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = 150),
        label = "drawer_grp_bg",
    )
    val textColor by animateColorAsState(
        targetValue = when {
            focused -> Color(0xFF141820)
            selected -> Color.White
            else -> palette.textSecondary
        },
        animationSpec = tween(durationMillis = 150),
        label = "drawer_grp_fg",
    )

    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = containerBg,
            focusedContainerColor = Color.White.copy(alpha = 0.94f),
            pressedContainerColor = Color.White.copy(alpha = 0.86f),
            contentColor = textColor,
            focusedContentColor = Color(0xFF141820),
        ),
        scale = ClickableSurfaceDefaults.scale(
            focusedScale = 1.0f,
            pressedScale = 0.99f,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border.None,
            focusedBorder = Border(BorderStroke(1.dp, Color.White), shape = shape),
            pressedBorder = Border.None,
        ),
        glow = ClickableSurfaceDefaults.glow(
            glow = Glow.None,
            focusedGlow = if (lite) Glow.None else Glow(Color.White.copy(alpha = 0.22f), 8.dp),
            pressedGlow = Glow.None,
        ),
        modifier = modifier
            .onFocusChanged { st ->
                focused = st.isFocused
                if (st.isFocused) onFocused()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) {
                    onDismiss()
                    true
                } else {
                    false
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(16.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            focused -> palette.accent
                            selected -> Color.White.copy(alpha = 0.88f)
                            else -> Color.Transparent
                        },
                    ),
            )
            Text(
                text = label,
                color = textColor,
                fontSize = 15.sp,
                fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (countHint > 0) {
                Text(
                    text = "$countHint",
                    color = if (focused) Color(0xFF475061) else palette.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

/**
 * Apple TV 侧栏频道列表轻盈胶囊行：
 * - 未聚焦零描边，消除整墙密集框线；当前在播频道以温和半透胶囊底 + 微光脉冲点醒目标识；
 * - 聚焦态切换纯白高对比液态胶囊，序号等宽对齐，频道名与红心/线路数完整显示。
 */
@Composable
private fun DrawerChannelCapsuleRow(
    indexNumber: Int,
    channel: TvIptvChannel,
    active: Boolean,
    favorite: Boolean,
    showGroupHint: Boolean,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val lite = LocalTvLitePerformance.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)

    val containerBg by animateColorAsState(
        targetValue = when {
            focused -> Color.White.copy(alpha = 0.95f)
            active -> Color.White.copy(alpha = 0.13f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = 150),
        label = "drawer_ch_bg",
    )
    val mainFg by animateColorAsState(
        targetValue = when {
            focused -> Color(0xFF141820)
            active -> Color.White
            else -> palette.textPrimary.copy(alpha = 0.90f)
        },
        animationSpec = tween(durationMillis = 150),
        label = "drawer_ch_fg",
    )
    val subFg = when {
        focused -> Color(0xFF4B5565)
        active -> Color.White.copy(alpha = 0.72f)
        else -> palette.textMuted
    }

    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = containerBg,
            focusedContainerColor = Color.White.copy(alpha = 0.95f),
            pressedContainerColor = Color.White.copy(alpha = 0.88f),
            contentColor = mainFg,
            focusedContentColor = Color(0xFF141820),
        ),
        scale = ClickableSurfaceDefaults.scale(
            focusedScale = 1.0f,
            pressedScale = 0.99f,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border.None,
            focusedBorder = Border(BorderStroke(1.dp, Color.White), shape = shape),
            pressedBorder = Border.None,
        ),
        glow = ClickableSurfaceDefaults.glow(
            glow = Glow.None,
            focusedGlow = if (lite) Glow.None else Glow(Color.White.copy(alpha = 0.24f), 9.dp),
            pressedGlow = Glow.None,
        ),
        modifier = modifier
            .onFocusChanged { st ->
                focused = st.isFocused
                if (st.isFocused) onFocused()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight) {
                    onDismiss()
                    true
                } else {
                    false
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (active) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (focused) palette.accent else Color(0xFF34D399)),
                )
            } else {
                Spacer(modifier = Modifier.width(7.dp))
            }

            Text(
                text = "$indexNumber",
                color = subFg,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 24.dp),
            )

            Text(
                text = channel.name,
                color = mainFg,
                fontSize = 16.sp,
                fontWeight = if (active || focused) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            if (favorite) {
                TvAnimatedIcon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = "已收藏",
                    tint = palette.danger,
                    modifier = Modifier.size(16.dp),
                )
            }

            if (showGroupHint) {
                Text(
                    text = channel.group,
                    color = subFg,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            } else if (channel.sources.size > 1) {
                Text(
                    text = "${channel.sources.size}线",
                    color = subFg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}
