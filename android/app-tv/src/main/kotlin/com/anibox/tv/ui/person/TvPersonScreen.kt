package com.anibox.tv.ui.person

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.TmdbPersonDetail
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TV_PERSON_GRID_COLUMNS = 5
private const val TV_PERSON_MORE_PAGE_STEP = 25

/**
 * TV 端演职人员详情页：
 * - 上方电影级演职人员 Hero（代表作横图/肖像柔暗氛围 + 肖像 + 生平元数据 + 快捷跳转 + 展开简介）；
 * - 分区一「已入库作品」：结合飞牛媒体库 TMDB ID 与归一化标题双维度比对，点击直达库内详情立即可播；
 * - 分区二「未入库作品」：支持「全部 / 剧集 / 电影」遥控器筛选与分批展开，点击直达详情页触发在线源搜源播放；
 * - 全程适配遥控器安全滚屏、首焦自动落位与返回键逐层回退。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvPersonScreen(
    personId: Int,
    personName: String,
    initialProfileUrl: String?,
    session: FnSession?,
    onBack: () -> Unit,
    onOpenLibraryItem: (FnMediaItem) -> Unit,
    onOpenDiscoverItem: (FnMediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val personKey = "${personId}_${personName}_${session?.accountCacheKey.orEmpty()}"

    val backFocus = remember(personKey) { FocusRequester() }
    val primaryHeroActionFocus = remember(personKey) { FocusRequester() }
    val firstInLibFocus = remember(personKey) { FocusRequester() }
    val firstNotInLibFocus = remember(personKey) { FocusRequester() }
    val retryFocus = remember(personKey) { FocusRequester() }

    var retryTick by remember(personKey) { mutableIntStateOf(0) }
    var loading by remember(personKey) { mutableStateOf(true) }
    var errorMsg by remember(personKey) { mutableStateOf<String?>(null) }
    var info by remember(personKey) { mutableStateOf<TmdbPersonDetail?>(null) }

    // 优先使用内存中已缓存的首页媒体库条目做 0ms 初筛，再异步拉取全库条目精准补齐
    val initialQuickIndex = remember(session?.accountCacheKey) {
        if (session == null) {
            TvLibraryMatchIndex()
        } else {
            val cachedHome = container.homeRepository.peek(session)?.data
            val seedItems = buildList {
                if (cachedHome != null) {
                    addAll(cachedHome.heroItems)
                    cachedHome.itemsByLibrary.values.forEach(::addAll)
                }
            }
            TvPersonDomain.buildLibraryIndex(seedItems)
        }
    }

    var stockLoading by remember(personKey) { mutableStateOf(session != null) }
    var stockReady by remember(personKey) { mutableStateOf(false) }
    var stockFailed by remember(personKey) { mutableStateOf(false) }
    var libIndex by remember(personKey) { mutableStateOf(initialQuickIndex) }

    var bioExpanded by remember(personKey) { mutableStateOf(false) }
    var notInLibFilter by remember(personKey) { mutableStateOf(TvPersonWorkFilter.ALL) }
    var notInLibLimit by remember(personKey) { mutableIntStateOf(TV_PERSON_MORE_PAGE_STEP) }
    var initialFocusGranted by remember(personKey) { mutableStateOf(false) }

    // 1. 拉取演职人员详细资料与全部参演/制作作品
    LaunchedEffect(personId, personName, retryTick) {
        loading = true
        errorMsg = null
        container.tmdbLogoClient.fetchPersonDetail(id = personId, name = personName)
            .onSuccess { detail ->
                info = detail
            }
            .onFailure { err ->
                errorMsg = err.message.orEmpty().ifBlank { "加载演职人员信息失败" }
            }
        loading = false
    }

    // 2. 拉取飞牛媒体库全量条目并构建「已入库 / 未入库」双维度索引
    LaunchedEffect(session?.accountCacheKey, retryTick) {
        if (session == null) {
            stockLoading = false
            stockReady = false
            stockFailed = false
            libIndex = TvLibraryMatchIndex()
            return@LaunchedEffect
        }
        stockLoading = true
        stockFailed = false
        runCatching {
            val allItems = container.mediaRepository.fetchAllLibraryItems(session)
            TvPersonDomain.buildLibraryIndex(allItems)
        }.onSuccess { fullIdx ->
            if (!fullIdx.isEmpty || libIndex.isEmpty) {
                libIndex = fullIdx
            }
            stockReady = true
        }.onFailure {
            stockFailed = libIndex.isEmpty
            stockReady = !libIndex.isEmpty
        }
        stockLoading = false
    }

    val displayName = info?.name?.takeIf { it.isNotBlank() } ?: personName
    val avatarUrl = info?.profileUrl?.takeIf { it.isNotBlank() } ?: initialProfileUrl
    val heroBackdrop = remember(info, avatarUrl) {
        TvPersonDomain.pickHeroBackdrop(info, avatarUrl)
    }

    val (inLibraryWorks, notInLibraryWorks) = remember(info?.works, libIndex) {
        TvPersonDomain.partitionWorks(info?.works.orEmpty(), libIndex)
    }

    val notInLibCounts = remember(notInLibraryWorks) {
        var series = 0
        var movie = 0
        for (entry in notInLibraryWorks) {
            when (TvPersonDomain.filterBucketOf(entry.work)) {
                TvPersonWorkFilter.SERIES -> series++
                TvPersonWorkFilter.MOVIE -> movie++
                TvPersonWorkFilter.ALL -> Unit
            }
        }
        series to movie
    }
    val showFilterTabs = notInLibCounts.first > 0 && notInLibCounts.second > 0
    val activeFilter = if (showFilterTabs) notInLibFilter else TvPersonWorkFilter.ALL
    val filteredNotInLib = remember(notInLibraryWorks, activeFilter) {
        if (activeFilter == TvPersonWorkFilter.ALL) {
            notInLibraryWorks
        } else {
            notInLibraryWorks.filter { TvPersonDomain.filterBucketOf(it.work) == activeFilter }
        }
    }
    val visibleNotInLib = remember(filteredNotInLib, notInLibLimit) {
        filteredNotInLib.take(notInLibLimit)
    }
    val remainingNotInLib = (filteredNotInLib.size - visibleNotInLib.size).coerceAtLeast(0)

    val inLibraryRows = remember(inLibraryWorks) { inLibraryWorks.chunked(TV_PERSON_GRID_COLUMNS) }
    val notInLibraryRows = remember(visibleNotInLib) { visibleNotInLib.chunked(TV_PERSON_GRID_COLUMNS) }

    val listState = rememberLazyListState()
    val bringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 96.dp, bottomMargin = 120.dp)

    fun scrollHeroToTopIfNeeded() {
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            scope.launch { listState.animateScrollToItem(0, 0) }
        }
    }

    // 计算两个分区在 LazyColumn 中的真实 itemIndex，支持 Hero 快捷按钮一键直达对应分区
    val hasExpandedBioItem = bioExpanded && !info?.biography.isNullOrBlank()
    val inLibHeaderIndex = 1 + if (hasExpandedBioItem) 1 else 0
    val inLibFirstRowIndex = inLibHeaderIndex + 1
    val inLibContentCount = if (inLibraryRows.isNotEmpty()) inLibraryRows.size else 1
    val notInLibHeaderIndex = inLibHeaderIndex + 1 + inLibContentCount
    val notInLibFirstRowIndex = notInLibHeaderIndex + 1

    fun jumpToSection(targetItemIndex: Int, targetFocus: FocusRequester) {
        scope.launch {
            val safeIdx = targetItemIndex.coerceAtLeast(0)
            val safeOffset = if (safeIdx == 0) 0 else -36
            runCatching { listState.animateScrollToItem(safeIdx, safeOffset) }
            for (attempt in 0 until 6) {
                delay(if (attempt == 0) 24L else 36L)
                if (runCatching { targetFocus.requestFocus(); true }.getOrDefault(false)) {
                    return@launch
                }
            }
        }
    }

    // 首次加载完成后自动把初始焦点落到 Hero 主操作按钮（保持首屏完整展示肖像/姓名/统计胶囊，按 Down 或 OK 即达作品网格）
    LaunchedEffect(loading, info != null, stockLoading, errorMsg != null) {
        if (initialFocusGranted) return@LaunchedEffect
        if (errorMsg != null && info == null) {
            delay(80L)
            if (runCatching { retryFocus.requestFocus(); true }.getOrDefault(false)) {
                initialFocusGranted = true
            }
            return@LaunchedEffect
        }
        if (info != null && (!stockLoading || !libIndex.isEmpty)) {
            delay(80L)
            val focusedOk = runCatching { primaryHeroActionFocus.requestFocus(); true }.getOrDefault(false) ||
                runCatching { backFocus.requestFocus(); true }.getOrDefault(false)
            if (focusedOk) {
                initialFocusGranted = true
            }
        }
    }

    val openEntry: (TvPersonWorkEntry) -> Unit = { entry ->
        val libItem = entry.libraryItem
        if (libItem != null) {
            onOpenLibraryItem(libItem)
        } else {
            onOpenDiscoverItem(TvPersonDomain.toDiscoverSeedItem(entry.work))
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas)
            .onPreviewKeyEvent { ev ->
                if (ev.key == Key.Back || ev.key == Key.Escape) {
                    if (ev.type == KeyEventType.KeyUp) onBack()
                    true
                } else {
                    false
                }
            },
    ) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides bringSpec) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .tvDpadEdgeScroll(listState),
                contentPadding = PaddingValues(bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                item(key = "person_hero") {
                    TvPersonHeroSection(
                        displayName = displayName,
                        avatarUrl = avatarUrl,
                        backdrop = heroBackdrop,
                        info = info,
                        inLibraryCount = inLibraryWorks.size,
                        notInLibraryCount = notInLibraryWorks.size,
                        stockReady = stockReady || !libIndex.isEmpty,
                        bioExpanded = bioExpanded,
                        onToggleBio = { bioExpanded = !bioExpanded },
                        onJumpInLibrary = {
                            if (inLibraryRows.isNotEmpty()) {
                                jumpToSection(inLibFirstRowIndex, firstInLibFocus)
                            }
                        },
                        onJumpNotInLibrary = {
                            if (notInLibraryRows.isNotEmpty()) {
                                jumpToSection(notInLibFirstRowIndex, firstNotInLibFocus)
                            }
                        },
                        onMoveDownFromHero = {
                            when {
                                inLibraryRows.isNotEmpty() -> {
                                    jumpToSection(inLibFirstRowIndex, firstInLibFocus)
                                    true
                                }
                                notInLibraryRows.isNotEmpty() -> {
                                    jumpToSection(notInLibFirstRowIndex, firstNotInLibFocus)
                                    true
                                }
                                else -> false
                            }
                        },
                        onBack = onBack,
                        onHeroFocus = ::scrollHeroToTopIfNeeded,
                        backFocusRequester = backFocus,
                        primaryActionFocusRequester = primaryHeroActionFocus,
                        repository = container.mediaRepository,
                        session = session,
                    )
                }

                if (loading && info == null) {
                    item(key = "person_loading") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 28.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = "正在加载演职人员资料与参演作品",
                                color = palette.textSecondary,
                                fontSize = 18.sp,
                            )
                        }
                    }
                } else if (errorMsg != null && info == null) {
                    item(key = "person_error") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = TvMetrics.OverscanHorizontal)
                                .tvFrostedGlass(
                                    shape = RoundedCornerShape(TvMetrics.RadiusLg),
                                    level = TvGlassLevel.PANEL,
                                )
                                .padding(horizontal = 32.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(
                                text = errorMsg.orEmpty(),
                                color = palette.textSecondary,
                                fontSize = 18.sp,
                            )
                            TvActionPill(
                                onClick = { retryTick++ },
                                primary = true,
                                modifier = Modifier.focusRequester(retryFocus),
                            ) { _, fg ->
                                TvAnimatedIcon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = fg,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text("重新加载", color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                } else if (info != null) {
                    val bio = info?.biography?.trim().orEmpty()
                    if (bioExpanded && bio.isNotBlank()) {
                        item(key = "person_bio_full") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = TvMetrics.OverscanHorizontal)
                                    .tvFrostedGlass(
                                        shape = RoundedCornerShape(TvMetrics.RadiusLg),
                                        level = TvGlassLevel.CARD,
                                    )
                                    .padding(horizontal = 24.dp, vertical = 20.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "人物简介",
                                    color = palette.textPrimary,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = bio,
                                    color = palette.textSecondary,
                                    fontSize = 16.sp,
                                    lineHeight = 25.sp,
                                )
                            }
                        }
                    }

                    if (info?.works.isNullOrEmpty()) {
                        item(key = "person_works_empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = TvMetrics.OverscanHorizontal)
                                    .tvFrostedGlass(
                                        shape = RoundedCornerShape(TvMetrics.RadiusMd),
                                        level = TvGlassLevel.CARD,
                                    )
                                    .padding(horizontal = 24.dp, vertical = 20.dp),
                            ) {
                                Text(
                                    text = "TMDB 暂无收录该演职人员的参演作品",
                                    color = palette.textSecondary,
                                    fontSize = 17.sp,
                                )
                            }
                        }
                    } else {
                        // ── 分区一：已入库作品 ──
                        item(key = "section_in_library_header") {
                            val badge = when {
                                session == null -> "未连接飞牛媒体库"
                                stockLoading && inLibraryWorks.isEmpty() -> "正在检索媒体库"
                                stockFailed && inLibraryWorks.isEmpty() -> "媒体库连接异常"
                                else -> "库内已有 ${inLibraryWorks.size} 部"
                            }
                            TvPersonSectionHeader(
                                title = "已入库作品",
                                badge = badge,
                                accent = inLibraryWorks.isNotEmpty(),
                            )
                        }

                        if (inLibraryRows.isNotEmpty()) {
                            itemsIndexed(
                                items = inLibraryRows,
                                key = { idx, _ -> "in_lib_row_$idx" },
                            ) { rowIdx, row ->
                                TvPersonWorkGridRow(
                                    row = row,
                                    columns = TV_PERSON_GRID_COLUMNS,
                                    firstCardFocusRequester = if (rowIdx == 0) firstInLibFocus else null,
                                    onMoveUp = if (rowIdx == 0) {
                                        {
                                            jumpToSection(0, primaryHeroActionFocus)
                                            true
                                        }
                                    } else {
                                        null
                                    },
                                    repository = container.mediaRepository,
                                    session = session,
                                    onOpen = openEntry,
                                )
                            }
                        } else {
                            item(key = "section_in_library_empty") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = TvMetrics.OverscanHorizontal)
                                        .tvFrostedGlass(
                                            shape = RoundedCornerShape(TvMetrics.RadiusMd),
                                            level = TvGlassLevel.CARD,
                                        )
                                        .padding(horizontal = 24.dp, vertical = 18.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (stockLoading && session != null) {
                                        CircularProgressIndicator(
                                            color = palette.textSecondary,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Text(
                                        text = when {
                                            session == null -> "请先在「我的」中连接飞牛影视服务器，连接后将自动识别已入库作品"
                                            stockLoading -> "正在比对飞牛媒体库中的已入库作品"
                                            stockFailed -> "媒体库暂不可达，无法完成库内比对"
                                            else -> "当前飞牛媒体库暂无收录该演职人员的作品"
                                        },
                                        color = palette.textSecondary,
                                        fontSize = 16.sp,
                                    )
                                }
                            }
                        }

                        // ── 分区二：未入库作品 ──
                        if (notInLibraryWorks.isNotEmpty()) {
                            item(key = "section_not_in_library_header") {
                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    TvPersonSectionHeader(
                                        title = "未入库作品",
                                        badge = "共 ${notInLibraryWorks.size} 部",
                                        accent = false,
                                    )
                                    if (showFilterTabs) {
                                        TvPersonFilterBar(
                                            active = activeFilter,
                                            totalCount = notInLibraryWorks.size,
                                            seriesCount = notInLibCounts.first,
                                            movieCount = notInLibCounts.second,
                                            onSelect = { selected ->
                                                notInLibFilter = selected
                                                notInLibLimit = TV_PERSON_MORE_PAGE_STEP
                                            },
                                        )
                                    }
                                }
                            }

                            itemsIndexed(
                                items = notInLibraryRows,
                                key = { idx, _ -> "not_in_lib_row_${activeFilter.name}_$idx" },
                            ) { rowIdx, row ->
                                TvPersonWorkGridRow(
                                    row = row,
                                    columns = TV_PERSON_GRID_COLUMNS,
                                    firstCardFocusRequester = if (rowIdx == 0) firstNotInLibFocus else null,
                                    repository = container.mediaRepository,
                                    session = session,
                                    onOpen = openEntry,
                                )
                            }

                            if (remainingNotInLib > 0) {
                                item(key = "section_not_in_library_more") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 4.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        TvActionPill(
                                            onClick = { notInLibLimit += TV_PERSON_MORE_PAGE_STEP },
                                            horizontalPadding = 28.dp,
                                            verticalPadding = 13.dp,
                                        ) { _, fg ->
                                            TvAnimatedIcon(
                                                imageVector = Icons.Rounded.ExpandMore,
                                                contentDescription = null,
                                                tint = fg,
                                                modifier = Modifier.size(22.dp),
                                            )
                                            Text(
                                                text = "加载更多未入库作品（剩余 $remainingNotInLib 部）",
                                                color = fg,
                                                fontSize = 17.sp,
                                                fontWeight = FontWeight.SemiBold,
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
}
