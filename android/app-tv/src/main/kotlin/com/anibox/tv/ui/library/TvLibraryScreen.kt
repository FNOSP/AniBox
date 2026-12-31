package com.anibox.tv.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.home.TvMediaPosterTile
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private const val LIBRARY_PAGE_SIZE = 60
private const val LIBRARY_PREFETCH_THRESHOLD = 15

/**
 * 单个媒体库完整大屏海报墙网格页（支持文件夹多级钻取与三保险无缝无限分页）：
 * - 严格单页串行递增（loadedPage + 1）加互斥锁，杜绝跳页、丢页与重复请求；
 * - 滚动可见末尾预取 + 遥控器焦点接近底部预取 + 页脚可聚焦「加载下一页」兜底按钮，
 *   保证大库（上百部作品）无论用遥控器还是滚轮都能连续顺滑浏览到最后一部。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvLibraryScreen(
    library: FnLibrary,
    initialFolder: FnMediaItem?,
    session: FnSession,
    onBack: () -> Unit,
    onOpenDetail: (FnMediaItem) -> Unit,
    onPlayMedia: (FnMediaItem) -> Unit,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val folderStack = remember(library.guid, initialFolder?.guid) {
        mutableStateListOf<FnMediaItem>().apply {
            if (initialFolder != null) add(initialFolder)
        }
    }
    val currentFolder = folderStack.lastOrNull()
    val levelKey = "${library.guid}:${currentFolder?.guid.orEmpty()}"

    var items by remember(levelKey) { mutableStateOf<List<FnMediaItem>>(emptyList()) }
    var loadedPage by remember(levelKey) { mutableIntStateOf(0) }
    var total by remember(levelKey) { mutableIntStateOf(0) }
    var hasMore by remember(levelKey) { mutableStateOf(true) }
    var loading by remember(levelKey) { mutableStateOf(true) }
    var loadError by remember(levelKey) { mutableStateOf<String?>(null) }
    var reloadTick by remember(levelKey) { mutableIntStateOf(0) }
    var requestEpoch by remember(levelKey) { mutableIntStateOf(0) }
    var initialFocusGranted by remember(levelKey) { mutableStateOf(false) }

    // 每次切换子目录或手动刷新时新建 LazyGridState 自然回到顶部第 0 项，
    // 彻底杜绝在 LazyVerticalGrid 尚未挂载前调用 gridState.scrollToItem(0) 触发 waitForFirstLayout() 永久死锁！
    val gridState = remember(levelKey, reloadTick) { LazyGridState() }
    val firstCardFocus = remember(levelKey) { FocusRequester() }
    val refreshFocus = remember(levelKey) { FocusRequester() }
    val retryFocus = remember(levelKey) { FocusRequester() }
    var focusedGridIndex by remember(levelKey) { mutableIntStateOf(-1) }

    BackHandler {
        if (folderStack.isNotEmpty()) {
            folderStack.removeAt(folderStack.lastIndex)
        } else {
            onBack()
        }
    }

    fun fetchNextPage(reset: Boolean = false) {
        if (!reset && (loading || !hasMore)) return
        val targetEpoch = if (reset) {
            requestEpoch + 1
        } else {
            requestEpoch
        }
        if (reset) {
            requestEpoch = targetEpoch
            items = emptyList()
            loadedPage = 0
            total = 0
            hasMore = true
            initialFocusGranted = false
        }
        val nextPage = if (reset) 1 else loadedPage + 1
        loading = true
        loadError = null
        val folderGuid = currentFolder?.guid

        scope.launch {
            val result = runCatching {
                container.mediaRepository.fetchLibraryPage(
                    session = session,
                    ancestorGuid = library.guid,
                    page = nextPage,
                    pageSize = LIBRARY_PAGE_SIZE,
                    parentGuid = folderGuid,
                )
            }
            // 若期间已切换目录或触发刷新，直接丢弃过期回包
            if (requestEpoch != targetEpoch) return@launch
            result.onSuccess { res ->
                val merged = if (reset) {
                    res.items.distinctBy { it.guid }
                } else {
                    val existing = items.mapTo(HashSet(items.size + res.items.size)) { it.guid }
                    items + res.items.filter { existing.add(it.guid) }
                }
                items = merged
                loadedPage = nextPage
                val resolvedTotal = maxOf(res.total, merged.size)
                total = resolvedTotal
                hasMore = res.items.isNotEmpty() && (
                    if (res.total > 0) merged.size < res.total else res.hasMore
                )
                loadError = null
            }.onFailure { err ->
                loadError = err.message.orEmpty().ifBlank { "加载列表失败，请重试" }
            }
            loading = false
        }
    }

    // 进入媒体库、切换子目录或手动刷新时立即拉取第 1 页（切勿在此前调用未挂载 gridState.scrollToItem 引发死锁）
    LaunchedEffect(levelKey, reloadTick) {
        fetchNextPage(reset = true)
    }

    // 首批内容就绪后将初始焦点交给第一张卡片；空库或报错时把焦点交给重试/刷新按钮，防止遥控器失焦
    LaunchedEffect(levelKey, items.isNotEmpty(), loading, loadError) {
        if (items.isNotEmpty() && !initialFocusGranted) {
            initialFocusGranted = true
            runCatching { firstCardFocus.requestFocus() }
        } else if (!loading && items.isEmpty()) {
            if (loadError != null) {
                runCatching { retryFocus.requestFocus() }
            } else {
                runCatching { refreshFocus.requestFocus() }
            }
        }
    }

    // 滚动监听预取：滚到距离末尾 <= 15 项（提前约 2~3 行）自动加载下一页
    LaunchedEffect(gridState, levelKey, items.size, hasMore, loading, loadError) {
        if (!hasMore || loading || loadError != null || items.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            val layout = gridState.layoutInfo
            val lastVisibleIndex = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisibleIndex >= (items.size - LIBRARY_PREFETCH_THRESHOLD).coerceAtLeast(0)
        }
            .distinctUntilChanged()
            .collect { nearEnd ->
                if (nearEnd && hasMore && !loading && loadError == null) {
                    fetchNextPage(reset = false)
                }
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 28.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                TvActionPill(
                    onClick = {
                        if (folderStack.isNotEmpty()) {
                            folderStack.removeAt(folderStack.lastIndex)
                        } else {
                            onBack()
                        }
                    },
                    horizontalPadding = 18.dp,
                    verticalPadding = 11.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = fg, modifier = Modifier.size(21.dp))
                    Text("返回", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                }

                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val heading = if (currentFolder != null) {
                        "${library.name} / ${currentFolder.title}"
                    } else {
                        library.name
                    }
                    Text(
                        text = heading,
                        color = palette.textPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    val countSummary = when {
                        total > 0 && hasMore && items.isNotEmpty() -> "已加载 ${items.size} / 共 $total 项"
                        total > 0 -> "共 $total 项"
                        items.isNotEmpty() -> "已加载 ${items.size} 项"
                        else -> ""
                    }
                    if (countSummary.isNotBlank()) {
                        Text(
                            text = countSummary,
                            color = palette.textSecondary,
                            fontSize = 16.sp,
                        )
                    }
                }
            }

            TvActionPill(
                onClick = {
                    TvToastBus.show("正在刷新 ${currentFolder?.title ?: library.name}")
                    reloadTick++
                },
                horizontalPadding = 20.dp,
                verticalPadding = 11.dp,
                modifier = Modifier.focusRequester(refreshFocus),
            ) { _, fg ->
                TvAnimatedIcon(Icons.Rounded.Refresh, "刷新", tint = fg, modifier = Modifier.size(21.dp))
                Text("刷新", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            }
        }

        if (loading && items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
            }
        } else if (items.isEmpty() && loadError != null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(loadError.orEmpty(), color = palette.danger, fontSize = 18.sp)
                    TvActionPill(
                        onClick = { fetchNextPage(reset = true) },
                        primary = true,
                        modifier = Modifier.focusRequester(retryFocus),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(20.dp))
                        Text("重新加载", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("当前媒体库暂无可展示内容", color = palette.textSecondary, fontSize = 19.sp)
            }
        } else {
            val gridBringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 48.dp, bottomMargin = 104.dp)
            CompositionLocalProvider(LocalBringIntoViewSpec provides gridBringSpec) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(minSize = 188.dp),
                    contentPadding = PaddingValues(
                        start = TvMetrics.OverscanHorizontal,
                        end = TvMetrics.OverscanHorizontal,
                        top = 18.dp,
                        bottom = 96.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .tvDpadEdgeScroll(
                            gridState = gridState,
                            focusedItemIndexProvider = { focusedGridIndex },
                        )
                        .tvVerticalFadingEdge(
                            gridState = gridState,
                            topFadeHeight = 26.dp,
                            bottomFadeHeight = 46.dp,
                        ),
                ) {
                    itemsIndexed(items, key = { _, it -> "grid_${it.guid}" }) { index, item ->
                        val itemModifier = Modifier.onFocusChanged { state ->
                            if (state.hasFocus) {
                                focusedGridIndex = index
                                if (index >= (items.size - LIBRARY_PREFETCH_THRESHOLD).coerceAtLeast(0) &&
                                    hasMore &&
                                    !loading &&
                                    loadError == null
                                ) {
                                    fetchNextPage(reset = false)
                                }
                            }
                        }
                        TvMediaPosterTile(
                            item = item,
                            repository = container.mediaRepository,
                            session = session,
                            onClick = {
                                when (item.type) {
                                    "Directory", "Folder" -> folderStack.add(item)
                                    "LiveChannel" -> onPlayMedia(item)
                                    else -> onOpenDetail(item)
                                }
                            },
                            modifier = itemModifier,
                            cardFocusRequester = if (index == 0) firstCardFocus else null,
                        )
                    }

                    // 底部跨全列页脚：展示加载中进度 / 可聚焦「加载下一页」兜底钮 / 已加载全部提示
                    item(key = "library_footer", span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp, bottom = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                loading -> {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            strokeWidth = 2.2.dp,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Text(
                                            text = if (total > 0) {
                                                "正在加载下一页（已显示 ${items.size} / 共 $total 项）"
                                            } else {
                                                "正在加载更多..."
                                            },
                                            color = palette.textSecondary,
                                            fontSize = 16.sp,
                                        )
                                    }
                                }
                                loadError != null -> {
                                    TvActionPill(
                                        onClick = { fetchNextPage(reset = false) },
                                        primary = true,
                                    ) { _, fg ->
                                        TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(20.dp))
                                        Text("加载下一页失败，点击重试", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                hasMore -> {
                                    val remain = (total - items.size).coerceAtLeast(0)
                                    TvActionPill(
                                        onClick = { fetchNextPage(reset = false) },
                                        horizontalPadding = 24.dp,
                                        verticalPadding = 12.dp,
                                    ) { _, fg ->
                                        TvAnimatedIcon(Icons.Rounded.ExpandMore, null, tint = fg, modifier = Modifier.size(22.dp))
                                        Text(
                                            text = if (remain > 0) "加载下一页（剩余 $remain 项）" else "加载下一页",
                                            color = fg,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                                else -> {
                                    Text(
                                        text = "已显示全部 ${items.size} 项",
                                        color = palette.textMuted,
                                        fontSize = 15.sp,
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
