package com.anibox.mobile.ui.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.shadow
import com.anibox.mobile.ui.theme.GlasmioMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import com.anibox.mobile.ui.theme.TransparentRefreshIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.core.model.BgmCalendarDay
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.DiscoverShelfDef
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.DiscoverClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.TraktClient
import com.anibox.mobile.BuildConfig
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate

internal enum class DiscoverTab(val label: String, val shortLabel: String) {
    FLOW("精选流", "精选"),
    CALENDAR("每日放送", "放送"),
    SEARCH("高级检索", "检索"),
}

private object DiscoverMemoryCache {
    var libItems: List<FnMediaItem> = emptyList()
    var marqueeItems: List<DiscoverMediaItem> = emptyList()
    val shelves: MutableMap<String, List<DiscoverMediaItem>> = mutableMapOf()
    var bgmDays: List<BgmCalendarDay> = emptyList()
    var traktShows: List<DiscoverMediaItem> = emptyList()
    var traktMovies: List<DiscoverMediaItem> = emptyList()
}

/**
 * AniBox 手机端发现页（完整对齐桌面端发现页功能，专为单手竖屏重构）：
 * - 精选流：今日焦点趋势横幅 + 热门排行榜 + 今日新番放送 + 地区/高分精选 + 平台/片厂精选
 * - 每日放送：Bangumi 周一至周日新番放送时间表
 * - 高级检索：飞牛媒体库 + TMDB 全库双源搜索 + 类型/当季/热门/排序筛选
 * - 全页自动匹配飞牛媒体库：已在库卡片标绿直进详情可播，未入库弹出精美预览弹窗
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    session: FnSession?,
    repository: FnMediaRepository?,
    scrollToTopSignal: Int = 0,
    refreshSignal: Int = 0,
    onOpenDetail: (String) -> Unit,
    onOpenDiscoverDetail: (FnMediaItem) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val discoverClient = remember(context) {
        DiscoverClient(
            tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            cacheDir = context.cacheDir,
        )
    }
    val traktClient = remember(context) {
        TraktClient(
            tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            sessionStore = TraktSessionPrefs(context),
            cacheDir = context.cacheDir,
        )
    }

    var activeTab by remember { mutableStateOf(DiscoverTab.FLOW) }
    var headerCollapsed by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var manualRefreshing by remember { mutableStateOf(false) }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) {
            headerCollapsed = false
        }
    }
    LaunchedEffect(refreshSignal) {
        if (refreshSignal > 0 && !manualRefreshing) {
            refreshNonce++
        }
    }
    val headerNestedScroll = rememberDiscoverHeaderNestedScroll(
        collapsed = headerCollapsed,
        onCollapsedChange = { headerCollapsed = it },
    )

    // 飞牛库全量索引（用于「已在库」标签与快速检索）
    var libItems by remember { mutableStateOf(DiscoverMemoryCache.libItems) }
    val libIndex = remember(libItems) { DiscoverMatcher.buildIndex(libItems) }

    // 精选流各货架状态
    var marqueeItems by remember { mutableStateOf(DiscoverMemoryCache.marqueeItems) }
    var selectedRankTab by remember { mutableStateOf(DiscoverClient.RANK_TABS.first()) }
    var selectedAmbientTab by remember { mutableStateOf(DiscoverClient.AMBIENT_TABS.first()) }
    var selectedBrandTab by remember { mutableStateOf(DiscoverClient.BRAND_TABS.first()) }
    val shelvesMap = remember { mutableStateMapOf<String, List<DiscoverMediaItem>>().apply { putAll(DiscoverMemoryCache.shelves) } }
    var loadingKeys by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Bangumi 每日放送状态（含「放送表 / 我的追剧」二级切换）
    var bgmDays by remember { mutableStateOf(DiscoverMemoryCache.bgmDays) }
    var selectedWeekday by remember { mutableIntStateOf(LocalDate.now().dayOfWeek.value) }
    var calendarSubMode by remember { mutableIntStateOf(0) } // 0: 放送表, 1: 追剧周历

    // Trakt 实时风向标榜单状态
    var traktShows by remember { mutableStateOf(DiscoverMemoryCache.traktShows) }
    var traktMovies by remember { mutableStateOf(DiscoverMemoryCache.traktMovies) }

    // 高级检索状态
    var searchQuery by remember { mutableStateOf("") }
    var classicMediaType by remember { mutableStateOf("tv") }
    var classicSubTab by remember { mutableStateOf("season") }
    var classicSortByRating by remember { mutableStateOf(false) }
    var classicSearching by remember { mutableStateOf(false) }
    var classicResults by remember { mutableStateOf<List<DiscoverMediaItem>>(emptyList()) }

    val loadShelfIfNeeded: (DiscoverShelfDef, Boolean) -> Unit = { def, force ->
        if (force || !shelvesMap.containsKey(def.key)) {
            scope.launch {
                loadingKeys = loadingKeys + def.key
                try {
                    val res = discoverClient.fetchShelf(def, force = force)
                    if (res.isNotEmpty()) {
                        shelvesMap[def.key] = res
                        DiscoverMemoryCache.shelves[def.key] = res
                    }
                } finally {
                    loadingKeys = loadingKeys - def.key
                }
            }
        }
    }

    // 7 天磁盘缓存 + 内存缓存：冷启动直接本地秒读，7 天内不再全量重拉（仅手动刷新重拉）
    LaunchedEffect(session?.token, refreshNonce) {
        val force = refreshNonce > 0
        if (force) manualRefreshing = true
        try {
            coroutineScope {
                if (session != null && repository != null && (force || libItems.isEmpty())) {
                    launch {
                        runCatching {
                            val fetched = repository.fetchAllLibraryItems(session, force = force)
                            if (fetched.isNotEmpty()) {
                                libItems = fetched
                                DiscoverMemoryCache.libItems = fetched
                            }
                        }
                    }
                }
                if (force || marqueeItems.isEmpty()) {
                    launch {
                        loadingKeys = loadingKeys + DiscoverClient.MARQUEE_SHELF.key
                        try {
                            val res = discoverClient.fetchShelf(DiscoverClient.MARQUEE_SHELF, force = force)
                            if (res.isNotEmpty()) {
                                marqueeItems = res
                                DiscoverMemoryCache.marqueeItems = res
                            }
                        } finally {
                            loadingKeys = loadingKeys - DiscoverClient.MARQUEE_SHELF.key
                        }
                    }
                }
                if (force || bgmDays.isEmpty()) {
                    launch {
                        loadingKeys = loadingKeys + "bgm"
                        try {
                            val cal = discoverClient.fetchBgmCalendar(force = force)
                            if (cal.isNotEmpty()) {
                                bgmDays = cal
                                DiscoverMemoryCache.bgmDays = cal
                                val enriched = discoverClient.enrichBgmAiringTimes(cal, force = force)
                                if (enriched.isNotEmpty()) {
                                    bgmDays = enriched
                                    DiscoverMemoryCache.bgmDays = enriched
                                }
                            }
                        } finally {
                            loadingKeys = loadingKeys - "bgm"
                        }
                    }
                }
                launch { loadShelfIfNeeded(selectedRankTab, force) }
                launch { loadShelfIfNeeded(selectedAmbientTab, force) }
                launch { loadShelfIfNeeded(selectedBrandTab, force) }
                if (force || traktShows.isEmpty() || traktMovies.isEmpty()) {
                    launch {
                        loadingKeys = loadingKeys + "trakt"
                        try {
                            val shows = traktClient.fetchDiscover(mediaType = "tv", mode = "trending", limit = 12, force = force)
                            val movies = traktClient.fetchDiscover(mediaType = "movie", mode = "trending", limit = 12, force = force)
                            if (shows.isNotEmpty()) {
                                traktShows = shows
                                DiscoverMemoryCache.traktShows = shows
                            }
                            if (movies.isNotEmpty()) {
                                traktMovies = movies
                                DiscoverMemoryCache.traktMovies = movies
                            }
                        } finally {
                            loadingKeys = loadingKeys - "trakt"
                        }
                    }
                }
            }
        } finally {
            manualRefreshing = false
        }
    }

    // 高级检索 Tab：未输入关键词时按筛选条件加载 TMDB（支持顶部刷新按钮强制重拉）
    LaunchedEffect(activeTab, classicMediaType, classicSubTab, classicSortByRating, refreshNonce) {
        if (activeTab == DiscoverTab.SEARCH && searchQuery.trim().isEmpty()) {
            classicSearching = true
            classicResults = discoverClient.fetchClassicDiscover(
                mediaType = classicMediaType,
                subTab = classicSubTab,
                sortByRating = classicSortByRating,
            )
            classicSearching = false
        }
    }

    val triggerTmdbSearch: () -> Unit = {
        val q = searchQuery.trim()
        if (q.isNotEmpty()) {
            scope.launch {
                classicSearching = true
                classicResults = discoverClient.searchTmdb(q)
                classicSearching = false
            }
        }
    }

    val localMatches = remember(searchQuery, libItems) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) emptyList()
        else libItems.filter {
            it.title.lowercase().contains(q) || it.releaseYear.contains(q)
        }
    }

    val handleClickTmdb: (DiscoverMediaItem) -> Unit = { item ->
        val hit = DiscoverMatcher.findInLib(libIndex, item)
        if (hit != null) {
            onOpenDetail(hit.guid)
        } else {
            onOpenDiscoverDetail(
                FnMediaItem(
                    guid = "discover-${item.tmdbId}",
                    title = item.title,
                    type = if (item.mediaType == "movie") "Movie" else "TV",
                    posterPath = item.posterUrl,
                    backdropPath = item.backdropUrl ?: item.posterUrl,
                    overview = item.overview,
                    voteAverage = item.voteAverage,
                    releaseYear = item.year,
                )
            )
        }
    }

    val handleClickBgm: (BgmCalendarItem) -> Unit = { bgm ->
        val hit = DiscoverMatcher.findInLib(libIndex, bgm)
        if (hit != null) {
            onOpenDetail(hit.guid)
        } else {
            onOpenDiscoverDetail(
                FnMediaItem(
                    guid = "discover-bgm-${bgm.id}",
                    title = bgm.displayTitle,
                    type = "TV",
                    posterPath = bgm.imageUrl,
                    backdropPath = bgm.imageUrl,
                    voteAverage = bgm.score,
                    releaseYear = bgm.airDate.take(4),
                )
            )
        }
    }

    val todayBgmItems = remember(bgmDays) {
        val today = LocalDate.now().dayOfWeek.value
        bgmDays.firstOrNull { it.weekdayId == today }?.items.orEmpty()
    }

    val layout = LocalAniBoxLayout.current
    val compactHeader = headerCollapsed || layout.isTablet
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val expandedHeaderInset = statusTop + if (layout.isTablet) 58.dp else 104.dp
    val subScreenTopPad by animateDpAsState(
        targetValue = statusTop + if (layout.isTablet) 58.dp else if (compactHeader) 52.dp else 104.dp,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
        label = "discover_subscreen_top_pad",
    )
    val contentStartPad = if (layout.isTablet) 80.dp else 0.dp

    // 真悬浮液态玻璃顶栏 + 底层全屏内容（顶部支持原生下拉刷新，指示器避开悬浮顶栏）
    val refreshState = rememberPullToRefreshState()
    Box(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(headerNestedScroll),
    ) {
        PullToRefreshBox(
            isRefreshing = manualRefreshing,
            onRefresh = {
                if (!manualRefreshing) {
                    refreshNonce++
                }
            },
            state = refreshState,
            modifier = Modifier.fillMaxSize(),
            indicator = {
                TransparentRefreshIndicator(
                    state = refreshState,
                    isRefreshing = manualRefreshing,
                    tint = AniBoxColors.palette.text0,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = subScreenTopPad),
                )
            },
        ) {
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = contentStartPad),
                label = "discoverMainTabSwitch",
            ) { currentDiscoverTab ->
            when (currentDiscoverTab) {
                DiscoverTab.FLOW -> DiscoverFlowContent(
                    session = session,
                    repository = repository,
                    marqueeItems = marqueeItems,
                    rankTab = selectedRankTab,
                    rankItems = shelvesMap[selectedRankTab.key].orEmpty(),
                    todayBgmItems = todayBgmItems,
                    ambientTab = selectedAmbientTab,
                    ambientItems = shelvesMap[selectedAmbientTab.key].orEmpty(),
                    brandTab = selectedBrandTab,
                    brandItems = shelvesMap[selectedBrandTab.key].orEmpty(),
                    traktShows = traktShows,
                    traktMovies = traktMovies,
                    loadingKeys = loadingKeys,
                    libIndex = libIndex,
                    onSelectRankTab = {
                        selectedRankTab = it
                        loadShelfIfNeeded(it, false)
                    },
                    onSelectAmbientTab = {
                        selectedAmbientTab = it
                        loadShelfIfNeeded(it, false)
                    },
                    onSelectBrandTab = {
                        selectedBrandTab = it
                        loadShelfIfNeeded(it, false)
                    },
                    onJumpToCalendar = { activeTab = DiscoverTab.CALENDAR },
                    onClickTmdb = handleClickTmdb,
                    onClickBgm = handleClickBgm,
                    scrollToTopSignal = scrollToTopSignal,
                    topContentPadding = expandedHeaderInset,
                )

                DiscoverTab.CALENDAR -> {
                    val palette = AniBoxColors.palette
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = subScreenTopPad),
                    ) {
                        // 每日放送内置二级切换：新番放送表 / 我的追剧周历（浮起玻璃胶囊 + 平滑内容过渡）
                        val pillBg = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
                        val activeChipBg = if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color.White
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(pillBg)
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf("新番放送表", "我的追剧").forEachIndexed { idx, label ->
                                val active = calendarSubMode == idx
                                val bgColor by animateColorAsState(
                                    targetValue = if (active) activeChipBg else Color.Transparent,
                                    animationSpec = tween(180),
                                    label = "calSubBg_$idx",
                                )
                                val fgColor by animateColorAsState(
                                    targetValue = if (active) palette.text0 else palette.text2,
                                    animationSpec = tween(180),
                                    label = "calSubFg_$idx",
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(
                                            if (active && !palette.isDark) {
                                                Modifier.shadow(3.dp, RoundedCornerShape(9.dp), ambientColor = Color.Black.copy(alpha = 0.07f), spotColor = Color.Black.copy(alpha = 0.07f))
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(bgColor)
                                        .clickable { calendarSubMode = idx }
                                        .padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        color = fgColor,
                                    )
                                }
                            }
                        }

                        AnimatedContent(
                            targetState = calendarSubMode,
                            transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                            modifier = Modifier.weight(1f),
                            label = "calendarSubModeSwitch",
                        ) { mode ->
                            if (mode == 0) {
                                DiscoverCalendarContent(
                                    session = session,
                                    repository = repository,
                                    days = bgmDays,
                                    selectedWeekday = selectedWeekday,
                                    loading = "bgm" in loadingKeys,
                                    libIndex = libIndex,
                                    onSelectWeekday = { selectedWeekday = it },
                                    onClickBgm = handleClickBgm,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                DiscoverTrackingContent(
                                    session = session,
                                    repository = repository,
                                    traktClient = traktClient,
                                    bgmDays = bgmDays,
                                    libIndex = libIndex,
                                    onClickTmdb = handleClickTmdb,
                                    onClickBgm = handleClickBgm,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }

                DiscoverTab.SEARCH -> DiscoverSearchContent(
                    session = session,
                    repository = repository,
                    query = searchQuery,
                    mediaType = classicMediaType,
                    subTab = classicSubTab,
                    sortByRating = classicSortByRating,
                    searching = classicSearching,
                    localMatches = localMatches,
                    tmdbResults = classicResults,
                    libIndex = libIndex,
                    onQueryChange = { q ->
                        searchQuery = q
                        if (q.isBlank()) {
                            scope.launch {
                                classicSearching = true
                                classicResults = discoverClient.fetchClassicDiscover(
                                    mediaType = classicMediaType,
                                    subTab = classicSubTab,
                                    sortByRating = classicSortByRating,
                                )
                                classicSearching = false
                            }
                        }
                    },
                    onTriggerSearch = triggerTmdbSearch,
                    onClearSearch = {
                        searchQuery = ""
                        scope.launch {
                            classicSearching = true
                            classicResults = discoverClient.fetchClassicDiscover(
                                mediaType = classicMediaType,
                                subTab = classicSubTab,
                                sortByRating = classicSortByRating,
                            )
                            classicSearching = false
                        }
                    },
                    onSelectMediaType = { classicMediaType = it },
                    onSelectSubTab = { classicSubTab = it },
                    onSelectSortByRating = { classicSortByRating = it },
                    onOpenLocalItem = { local -> onOpenDetail(local.guid) },
                    onClickTmdb = handleClickTmdb,
                    modifier = Modifier.padding(top = subScreenTopPad),
                )
            }
            }
        }

        // 平板端：发现页标签移至屏幕左侧垂直居中（顶部只保留全局居中胶囊，视野完全通透）
        if (layout.isTablet) {
            DiscoverSideTabRail(
                activeTab = activeTab,
                refreshing = manualRefreshing || classicSearching,
                onSelectTab = { tab ->
                    activeTab = tab
                    headerCollapsed = false
                },
                onClickRefresh = { refreshNonce++ },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .zIndex(10f),
            )
        } else {
            // 手机端：悬浮液态玻璃顶栏 + 浅灰/深海蓝灰微透磨砂遮罩
            val headerPalette = AniBoxColors.palette
            val frostBase = if (headerPalette.isDark) Color(0xFF162033) else Color(0xFFEBF2FC)
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .zIndex(10f)
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to frostBase.copy(alpha = 0.84f),
                                0.74f to frostBase.copy(alpha = 0.68f),
                                1.0f to frostBase.copy(alpha = 0.0f),
                            )
                        )
                    )
                    .statusBarsPadding()
                    .padding(bottom = 12.dp),
            ) {
                DiscoverCollapsibleHeader(
                    activeTab = activeTab,
                    collapsed = compactHeader,
                    refreshing = manualRefreshing || classicSearching,
                    onSelectTab = { tab ->
                        activeTab = tab
                        headerCollapsed = false
                    },
                    onClickSearch = {
                        activeTab = DiscoverTab.SEARCH
                        headerCollapsed = false
                    },
                    onClickRefresh = { refreshNonce++ },
                )
            }
        }
    }
}
