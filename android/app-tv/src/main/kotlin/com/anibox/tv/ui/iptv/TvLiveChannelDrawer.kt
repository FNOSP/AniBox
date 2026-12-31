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
 * - 未聚焦分组与频道项零厚重描边，仅当前选中分组/在播频道以温和半透底与微光指示点区分；
 * - 极简零门槛收藏交互：
 *   1) 每个频道行尾内置独立可聚焦心形收藏钮：聚焦任意台轻按 1 下右键即落心形钮，按确定一键收藏/取消收藏；
 *   2) 频道行内支持长按确认键（OK）或按菜单/收藏键直接一键切换收藏，无需离开列表；
 *   3) 顶部栏「收藏当前台」固定作用于正在播放的频道，绝不因上滑经过第 1 台而被误改目标。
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
    val focusedChannel = remember(focusedChannelId, displayedChannels, currentChannel) {
        displayedChannels.firstOrNull { it.id == focusedChannelId } ?: currentChannel
    }
    // 顶部收藏按钮固定对应当前正在播放的频道，避免上滑经过第 1 台时目标被篡改
    val isCurrentFav = currentChannel.id in favoriteIds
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

    // 在「收藏」分组下取消了最后一个收藏频道导致右栏变空时，安全把焦点归还左栏分组或顶部操作栏
    LaunchedEffect(selectedGroup, displayedChannels.isEmpty()) {
        if (selectedGroup == "收藏" && displayedChannels.isEmpty()) {
            delay(40L)
            if (hasMultiGroups) {
                runCatching { activeGroupFocus.requestFocus() }
            } else {
                runCatching { favoriteFocus.requestFocus() }
            }
        }
    }

    val bringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 40.dp, bottomMargin = 68.dp)
    val drawerWidth = if (hasMultiGroups) 588.dp else 468.dp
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
                if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Menu || ev.key == Key.Bookmark)) {
                    // 菜单键 / 收藏键：直接一键切换当前高亮频道的收藏状态，零路径跳转
                    onToggleFavorite(focusedChannel)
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
                        onClick = { onToggleFavorite(currentChannel) },
                        selected = isCurrentFav,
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
                            imageVector = if (isCurrentFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = if (isCurrentFav) "已收藏当前台" else "收藏当前台",
                            tint = if (isCurrentFav) palette.danger else fg,
                            triggerKey = isCurrentFav,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (isCurrentFav) "已收藏当前" else "收藏当前",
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
                                    isFirstRow = idx == 0,
                                    hasMultiGroups = hasMultiGroups,
                                    activeGroupFocus = activeGroupFocus,
                                    topFavFocus = favoriteFocus,
                                    topLineFocus = switchLineFocus,
                                    entryFocusRequester = if (idx == activeChannelIdx) activeChannelFocus else null,
                                    onClick = { onPickChannel(displayedChannels, ch) },
                                    onToggleFavorite = { onToggleFavorite(ch) },
                                    onFocused = { focusedChannelId = ch.id },
                                    onDismiss = onDismiss,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }

            // 底栏极简一键操作微提示（12sp 淡灰，不占主视觉）
            Text(
                text = "按右键或长按确认键快速收藏频道",
                color = palette.textMuted.copy(alpha = 0.80f),
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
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
 * Apple TV 侧栏频道列表轻盈胶囊行（频道主体 + 行尾独立心形快捷收藏钮）：
 * - 频道主体：按确定立即切台、长按确定一键收藏/取消收藏、按右键直达本行心形收藏钮、按左键回分组列；
 * - 行尾心形钮：按确定一键收藏/取消收藏（支持上下连续批量收藏）、按左键回频道名、再按右键关闭抽屉。
 */
@Composable
private fun DrawerChannelCapsuleRow(
    indexNumber: Int,
    channel: TvIptvChannel,
    active: Boolean,
    favorite: Boolean,
    showGroupHint: Boolean,
    isFirstRow: Boolean,
    hasMultiGroups: Boolean,
    activeGroupFocus: FocusRequester,
    topFavFocus: FocusRequester,
    topLineFocus: FocusRequester,
    entryFocusRequester: FocusRequester?,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onFocused: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val lite = LocalTvLitePerformance.current
    val mainFocus = remember { FocusRequester() }
    val favFocus = remember { FocusRequester() }
    var mainFocused by remember { mutableStateOf(false) }
    var favFocused by remember { mutableStateOf(false) }
    val rowHighlighted = mainFocused || favFocused
    val shape = RoundedCornerShape(14.dp)
    val favShape = RoundedCornerShape(12.dp)

    val containerBg by animateColorAsState(
        targetValue = when {
            mainFocused -> Color.White.copy(alpha = 0.95f)
            favFocused -> Color.White.copy(alpha = 0.16f)
            active -> Color.White.copy(alpha = 0.13f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = 150),
        label = "drawer_ch_bg",
    )
    val mainFg by animateColorAsState(
        targetValue = when {
            mainFocused -> Color(0xFF141820)
            active || favFocused -> Color.White
            else -> palette.textPrimary.copy(alpha = 0.90f)
        },
        animationSpec = tween(durationMillis = 150),
        label = "drawer_ch_fg",
    )
    val subFg = when {
        mainFocused -> Color(0xFF4B5565)
        active || favFocused -> Color.White.copy(alpha = 0.76f)
        else -> palette.textMuted
    }

    val favBg by animateColorAsState(
        targetValue = when {
            favFocused -> Color.White.copy(alpha = 0.96f)
            favorite -> palette.danger.copy(alpha = 0.16f)
            mainFocused -> Color.White.copy(alpha = 0.10f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = 150),
        label = "drawer_ch_fav_bg",
    )
    val favTint by animateColorAsState(
        targetValue = when {
            favorite -> palette.danger
            favFocused -> Color(0xFF141820)
            mainFocused -> Color.White.copy(alpha = 0.78f)
            else -> Color.White.copy(alpha = 0.34f)
        },
        animationSpec = tween(durationMillis = 150),
        label = "drawer_ch_fav_tint",
    )

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            onClick = onClick,
            onLongClick = onToggleFavorite,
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
            modifier = Modifier
                .weight(1f)
                .focusRequester(mainFocus)
                .then(if (entryFocusRequester != null) Modifier.focusRequester(entryFocusRequester) else Modifier)
                .focusProperties {
                    if (isFirstRow) up = topFavFocus
                    left = if (hasMultiGroups) activeGroupFocus else FocusRequester.Cancel
                    right = favFocus
                }
                .onFocusChanged { st ->
                    mainFocused = st.isFocused
                    if (st.isFocused) onFocused()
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
                            .background(if (mainFocused) palette.accent else Color(0xFF34D399)),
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
                    fontWeight = if (active || rowHighlighted) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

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

        // 行尾独立心形收藏钮：轻按 1 下右键直达，再按右键收起抽屉
        Surface(
            onClick = onToggleFavorite,
            shape = ClickableSurfaceDefaults.shape(shape = favShape),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = favBg,
                focusedContainerColor = Color.White.copy(alpha = 0.96f),
                pressedContainerColor = Color.White.copy(alpha = 0.88f),
                contentColor = favTint,
                focusedContentColor = if (favorite) palette.danger else Color(0xFF141820),
            ),
            scale = ClickableSurfaceDefaults.scale(
                focusedScale = 1.04f,
                pressedScale = 0.96f,
            ),
            border = ClickableSurfaceDefaults.border(
                border = Border.None,
                focusedBorder = Border(BorderStroke(1.2.dp, Color.White), shape = favShape),
                pressedBorder = Border.None,
            ),
            glow = ClickableSurfaceDefaults.glow(
                glow = Glow.None,
                focusedGlow = if (lite) Glow.None else Glow(Color.White.copy(alpha = 0.24f), 8.dp),
                pressedGlow = Glow.None,
            ),
            modifier = Modifier
                .size(44.dp)
                .focusRequester(favFocus)
                .focusProperties {
                    if (isFirstRow) up = topLineFocus
                    left = mainFocus
                }
                .onFocusChanged { st ->
                    favFocused = st.isFocused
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
            Box(
                modifier = Modifier.size(44.dp),
                contentAlignment = Alignment.Center,
            ) {
                TvAnimatedIcon(
                    imageVector = if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (favorite) "取消收藏 ${channel.name}" else "收藏 ${channel.name}",
                    tint = favTint,
                    triggerKey = favorite,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
