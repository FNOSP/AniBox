package com.anibox.mobile.ui.iptv

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.components.IconMotionStyle
import com.anibox.mobile.ui.components.SkeletonBox
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.profile.NasServiceStore
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val GROUP_ALL = "__ALL__"
private const val GROUP_FAV = "__FAV__"

/**
 * 发现页「直播 IPTV」主视图：
 * - 自动感知 NAS 增强服务配对状态（配对完成后自动拉取 800+ 频道）；
 * - 顶部单行液态玻璃搜索栏 + 视图切换（网格/紧凑列表）；
 * - 「最近观看」16:9 荧幕横向轨 + 分类胶囊轨 + 自适应多列液态玻璃频道墙；
 * - 单击即播（自动传递同组列表支持播放器内换台），长按或点线路角标选择备用线路。
 */
@Composable
fun DiscoverIptvContent(
    refreshNonce: Int = 0,
    scrollToTopSignal: Int = 0,
    topContentPadding: Dp = 104.dp,
    onPlayChannel: (IptvPlayContext) -> Unit,
    onOpenNasSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val scope = rememberCoroutineScope()
    val nasStore = remember(context) { NasServiceStore(context) }

    val nasRevision by NasServiceStore.configRevision.collectAsState()
    val nasConfig = remember(nasRevision) { nasStore.load() }
    val repoState by IptvRepository.state.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var selectedGroup by remember { mutableStateOf(GROUP_ALL) }
    var viewLayout by remember(context) { mutableStateOf(IptvRepository.loadPreferredLayout(context)) }
    var linePickerChannel by remember { mutableStateOf<IptvChannel?>(null) }

    val listState = rememberLazyListState()
    val columnCount = when {
        viewLayout == IptvViewLayout.LIST -> 1
        layout.isTablet && layout.widthDp >= 900 -> 4
        layout.isTablet -> 3
        else -> 2
    }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) {
            listState.animateScrollToItem(0)
        }
    }

    // 首次进入或 NAS 配对状态变化时自动恢复缓存并向 NAS 同步
    LaunchedEffect(nasRevision, refreshNonce) {
        IptvRepository.ensureHydrated(context)
        if (nasConfig.isPairedReady() && nasConfig.useIptv) {
            IptvRepository.syncFromNas(context, force = refreshNonce > 0)
        }
    }

    // NAS 内置引擎刚冷启动初始化时，每 5 秒自动静默重试直到首份频道就绪
    LaunchedEffect(repoState.initializing, nasRevision) {
        if (!repoState.initializing || !nasConfig.isPairedReady() || !nasConfig.useIptv) return@LaunchedEffect
        repeat(12) {
            delay(5_000L)
            val res = IptvRepository.syncFromNas(context, force = true)
            if (res.isSuccess) return@LaunchedEffect
        }
    }

    val favoriteIds = remember(repoState.favorites) {
        repoState.favorites.map { it.id }.toHashSet()
    }

    val allChannels = remember(repoState.snapshot) {
        repoState.snapshot.groups.flatMap { it.channels }
    }

    // 分组校验：当切换 NAS 或取消全部收藏导致当前分组不存在时自动回到「全部」
    val groupNames = remember(repoState.snapshot.groups) {
        repoState.snapshot.groups.map { it.name }
    }
    LaunchedEffect(groupNames, repoState.favorites.size) {
        if (selectedGroup == GROUP_FAV && repoState.favorites.isEmpty()) {
            selectedGroup = GROUP_ALL
        } else if (selectedGroup != GROUP_ALL && selectedGroup != GROUP_FAV && selectedGroup !in groupNames) {
            selectedGroup = GROUP_ALL
        }
    }

    val visibleChannels = remember(selectedGroup, searchQuery, repoState.snapshot, repoState.favorites, allChannels) {
        val baseList = when (selectedGroup) {
            GROUP_ALL -> allChannels
            GROUP_FAV -> repoState.favorites
            else -> repoState.snapshot.groups.firstOrNull { it.name == selectedGroup }?.channels.orEmpty()
        }
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            baseList
        } else {
            val lower = q.lowercase()
            baseList.filter { ch ->
                ch.name.lowercase().contains(lower) || ch.group.lowercase().contains(lower)
            }
        }
    }

    fun launchChannel(channel: IptvChannel, listScope: List<IptvChannel>, lineIndex: Int = 0) {
        IptvRepository.recordRecent(context, channel)
        val idx = listScope.indexOfFirst { it.id == channel.id }.takeIf { it >= 0 } ?: 0
        val effectiveList = if (listScope.isNotEmpty()) listScope else listOf(channel)
        onPlayChannel(
            IptvPlayContext(
                groupName = channel.group,
                channels = effectiveList,
                currentIndex = idx,
                lineIndex = lineIndex,
            ),
        )
    }

    fun handleToggleFavorite(channel: IptvChannel) {
        val added = IptvRepository.toggleFavorite(context, channel)
        AniBoxToast.show(if (added) "已收藏 ${channel.name}" else "已取消收藏")
    }

    // 1. 未配对 NAS / 关闭开关 / 无缓存出错状态
    val guideMode: IptvGuideMode? = when {
        !nasConfig.isPairedReady() -> IptvGuideMode.UNPAIRED
        !nasConfig.useIptv -> IptvGuideMode.DISABLED
        repoState.snapshot.isEmpty && repoState.initializing -> IptvGuideMode.INITIALIZING
        repoState.snapshot.isEmpty && !repoState.loading && !repoState.errorMessage.isNullOrBlank() -> IptvGuideMode.ERROR
        else -> null
    }

    if (guideMode != null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(top = topContentPadding + 20.dp, bottom = 112.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            IptvGuideStateCard(
                mode = guideMode,
                errorMessage = repoState.errorMessage,
                onPrimaryAction = {
                    when (guideMode) {
                        IptvGuideMode.UNPAIRED -> onOpenNasSettings()
                        IptvGuideMode.DISABLED -> {
                            val next = nasConfig.copy(useIptv = true)
                            nasStore.save(next)
                            scope.launch { IptvRepository.syncFromNas(context, force = true, overrideConfig = next) }
                        }
                        IptvGuideMode.INITIALIZING, IptvGuideMode.ERROR -> {
                            scope.launch { IptvRepository.syncFromNas(context, force = true) }
                        }
                    }
                },
            )
        }
        return
    }

    // 2. 首次加载骨架屏（缓存为空且正在拉取）
    if (repoState.snapshot.isEmpty && repoState.loading) {
        IptvLoadingSkeleton(
            columns = if (layout.isTablet) 3 else 2,
            topContentPadding = topContentPadding,
            modifier = modifier,
        )
        return
    }

    // 3. 正式频道大厅（使用 LazyColumn 让横向胶囊轨与最近观看轨全出血滑出屏边，零硬切边）
    val gridRows = remember(visibleChannels, columnCount) {
        if (columnCount <= 1) emptyList() else visibleChannels.chunked(columnCount)
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = topContentPadding + 4.dp,
            bottom = 116.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 顶行：紧凑搜索胶囊 + 频道数 + 网格/列表切换
        item(key = "iptv_search_bar") {
            IptvToolbarRow(
                query = searchQuery,
                totalCount = repoState.snapshot.totalChannels,
                viewLayout = viewLayout,
                onQueryChange = { searchQuery = it },
                onToggleLayout = {
                    val next = if (viewLayout == IptvViewLayout.GRID) IptvViewLayout.LIST else IptvViewLayout.GRID
                    viewLayout = next
                    IptvRepository.savePreferredLayout(context, next)
                },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        // 最近观看横向荧幕轨（全出血延伸至屏幕边缘）
        if (searchQuery.isBlank() && repoState.recent.isNotEmpty()) {
            item(key = "iptv_recent_rail") {
                IptvQuickWatchRail(
                    title = "最近观看",
                    channels = repoState.recent,
                    favoriteIds = favoriteIds,
                    onPlay = { ch -> launchChannel(ch, repoState.recent) },
                    onToggleFavorite = ::handleToggleFavorite,
                    onLongClick = { linePickerChannel = it },
                    horizontalPadding = 16.dp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        // 分类筛选胶囊轨（全出血延伸至屏幕边缘，滑动自然无直切）
        item(key = "iptv_group_chips") {
            IptvGroupChipBar(
                groups = repoState.snapshot.groups,
                favoriteCount = repoState.favorites.size,
                totalCount = repoState.snapshot.totalChannels,
                selectedGroup = selectedGroup,
                onSelectGroup = { next ->
                    selectedGroup = next
                },
            )
        }

        // 搜索无命中提示
        if (visibleChannels.isEmpty()) {
            item(key = "iptv_empty_match") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AniBoxAnimatedIcon(
                        imageVector = Icons.Rounded.LiveTv,
                        contentDescription = null,
                        tint = palette.text3,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = if (searchQuery.isNotBlank()) "未找到匹配频道" else "该分组暂无频道",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text2,
                    )
                }
            }
        } else if (viewLayout == IptvViewLayout.LIST) {
            itemsIndexed(
                items = visibleChannels,
                key = { idx, ch -> "${selectedGroup}_list_${ch.id}_$idx" },
            ) { _, channel ->
                IptvChannelListRow(
                    channel = channel,
                    isFavorite = channel.id in favoriteIds,
                    onClick = { launchChannel(channel, visibleChannels) },
                    onLongClick = { linePickerChannel = channel },
                    onToggleFavorite = { handleToggleFavorite(channel) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        } else {
            itemsIndexed(
                items = gridRows,
                key = { rowIdx, row -> "${selectedGroup}_row_${row.firstOrNull()?.id.orEmpty()}_$rowIdx" },
            ) { _, row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    row.forEach { channel ->
                        IptvChannelGridCard(
                            channel = channel,
                            isFavorite = channel.id in favoriteIds,
                            onClick = { launchChannel(channel, visibleChannels) },
                            onLongClick = { linePickerChannel = channel },
                            onToggleFavorite = { handleToggleFavorite(channel) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat((columnCount - row.size).coerceAtLeast(0)) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    linePickerChannel?.let { target ->
        IptvLinePickerDialog(
            channel = target,
            isFavorite = target.id in favoriteIds,
            onPlayLine = { lineIdx ->
                launchChannel(target, visibleChannels, lineIndex = lineIdx)
            },
            onToggleFavorite = { handleToggleFavorite(target) },
            onDismiss = { linePickerChannel = null },
        )
    }
}

@Composable
private fun IptvToolbarRow(
    query: String,
    totalCount: Int,
    viewLayout: IptvViewLayout,
    onQueryChange: (String) -> Unit,
    onToggleLayout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 液态玻璃搜索框（42dp 高度，与顶部胶囊光学对齐）
        Row(
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .liquidGlassSurface(cornerRadius = 15.dp, isDark = palette.isDark, strong = true)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AniBoxAnimatedIcon(
                imageVector = Icons.Rounded.Search,
                contentDescription = "搜索频道",
                tint = palette.text2,
                modifier = Modifier.size(18.dp),
            )
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = if (totalCount > 0) "搜索 $totalCount 个直播频道" else "搜索直播频道",
                        fontSize = 14.sp,
                        color = palette.text3,
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 14.sp,
                        color = palette.text0,
                        fontWeight = FontWeight.Normal,
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (palette.isDark) Color.White.copy(alpha = 0.14f) else palette.bg2)
                        .clickable { onQueryChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    AniBoxAnimatedIcon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清空",
                        tint = palette.text1,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        // 网格 / 列表视图切换按钮
        Box(
            modifier = Modifier
                .size(42.dp)
                .liquidGlassSurface(cornerRadius = 15.dp, isDark = palette.isDark, strong = true)
                .clickable(onClick = onToggleLayout),
            contentAlignment = Alignment.Center,
        ) {
            AniBoxAnimatedIcon(
                imageVector = if (viewLayout == IptvViewLayout.GRID) {
                    Icons.AutoMirrored.Rounded.FormatListBulleted
                } else {
                    Icons.Rounded.GridView
                },
                contentDescription = if (viewLayout == IptvViewLayout.GRID) "切换列表视图" else "切换网格视图",
                tint = palette.text0,
                triggerKey = viewLayout,
                style = IconMotionStyle.BOUNCE,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun IptvGroupChipBar(
    groups: List<IptvGroup>,
    favoriteCount: Int,
    totalCount: Int,
    selectedGroup: String,
    onSelectGroup: (String) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
    ) {
        item(key = "chip_all") {
            IptvFilterChip(
                label = "全部",
                count = totalCount,
                selected = selectedGroup == GROUP_ALL,
                onClick = { onSelectGroup(GROUP_ALL) },
            )
        }
        if (favoriteCount > 0) {
            item(key = "chip_fav") {
                IptvFilterChip(
                    label = "收藏",
                    count = favoriteCount,
                    selected = selectedGroup == GROUP_FAV,
                    onClick = { onSelectGroup(GROUP_FAV) },
                )
            }
        }
        items(groups, key = { "chip_${it.name}" }) { g ->
            IptvFilterChip(
                label = g.name,
                count = g.channels.size,
                selected = selectedGroup == g.name,
                onClick = { onSelectGroup(g.name) },
            )
        }
    }
}

@Composable
private fun IptvFilterChip(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val bgColor by animateColorAsState(
        targetValue = when {
            selected -> palette.accent
            palette.isDark -> Color.White.copy(alpha = 0.09f)
            else -> Color.White.copy(alpha = 0.56f)
        },
        animationSpec = tween(160),
        label = "iptv_chip_bg",
    )
    val fgColor by animateColorAsState(
        targetValue = if (selected) Color.White else palette.text1,
        animationSpec = tween(160),
        label = "iptv_chip_fg",
    )

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fgColor,
            maxLines = 1,
        )
        Text(
            text = "$count",
            fontSize = 12.sp,
            fontWeight = FontWeight.Normal,
            color = fgColor.copy(alpha = if (selected) 0.85f else 0.65f),
            maxLines = 1,
        )
    }
}

@Composable
private fun IptvLoadingSkeleton(
    columns: Int,
    topContentPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val isDark = AniBoxColors.palette.isDark
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = topContentPadding + 4.dp,
            bottom = 116.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SkeletonBox(
                isDark = isDark,
                cornerRadius = 15.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(42.dp),
            )
        }
        item {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(4) {
                    SkeletonBox(
                        isDark = isDark,
                        cornerRadius = 999.dp,
                        modifier = Modifier
                            .width(72.dp)
                            .height(32.dp),
                    )
                }
            }
        }
        items(4) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                repeat(columns) {
                    SkeletonBox(
                        isDark = isDark,
                        cornerRadius = 18.dp,
                        modifier = Modifier
                            .weight(1f)
                            .height(126.dp),
                    )
                }
            }
        }
    }
}
