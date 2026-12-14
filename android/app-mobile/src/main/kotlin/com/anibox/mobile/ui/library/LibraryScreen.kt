package com.anibox.mobile.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmCalendarDay
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.DiscoverShelfDef
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.DiscoverClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate

private enum class DiscoverTab(val label: String) {
    FLOW("精选流"),
    CALENDAR("每日放送"),
    SEARCH("高级检索"),
}

private object DiscoverMemoryCache {
    var libItems: List<FnMediaItem> = emptyList()
    var marqueeItems: List<DiscoverMediaItem> = emptyList()
    val shelves: MutableMap<String, List<DiscoverMediaItem>> = mutableMapOf()
    var bgmDays: List<BgmCalendarDay> = emptyList()
}

/**
 * AniBox 手机端发现页（完整对齐桌面端发现页功能，专为单手竖屏重构）：
 * - 精选流：今日焦点趋势横幅 + 热门排行榜 + 今日新番放送 + 地区/高分精选 + 平台/片厂精选
 * - 每日放送：Bangumi 周一至周日新番放送时间表
 * - 高级检索：飞牛媒体库 + TMDB 全库双源搜索 + 类型/当季/热门/排序筛选
 * - 全页自动匹配飞牛媒体库：已在库卡片标绿直进详情可播，未入库弹出精美预览弹窗
 */
@Composable
fun LibraryScreen(
    session: FnSession?,
    repository: FnMediaRepository?,
    onOpenDetail: (String) -> Unit,
    onOpenDiscoverDetail: (FnMediaItem) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val discoverClient = remember(context) {
        DiscoverClient(
            tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            cacheDir = context.cacheDir,
        )
    }

    var activeTab by remember { mutableStateOf(DiscoverTab.FLOW) }
    var refreshNonce by remember { mutableIntStateOf(0) }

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

    // Bangumi 每日放送状态
    var bgmDays by remember { mutableStateOf(DiscoverMemoryCache.bgmDays) }
    var selectedWeekday by remember { mutableIntStateOf(LocalDate.now().dayOfWeek.value) }

    // 高级检索状态
    var searchQuery by remember { mutableStateOf("") }
    var classicMediaType by remember { mutableStateOf("tv") }
    var classicSubTab by remember { mutableStateOf("season") }
    var classicSortByRating by remember { mutableStateOf(false) }
    var classicSearching by remember { mutableStateOf(false) }
    var classicResults by remember { mutableStateOf<List<DiscoverMediaItem>>(emptyList()) }

    // 盲盒弹窗状态
    var blindBoxThemeIdx by remember { mutableIntStateOf(0) }
    var blindBoxOpen by remember { mutableStateOf(false) }

    val loadShelfIfNeeded: (DiscoverShelfDef, Boolean) -> Unit = { def, force ->
        if (force || !shelvesMap.containsKey(def.key)) {
            scope.launch {
                loadingKeys = loadingKeys + def.key
                val res = discoverClient.fetchShelf(def, force = force)
                if (res.isNotEmpty()) {
                    shelvesMap[def.key] = res
                    DiscoverMemoryCache.shelves[def.key] = res
                }
                loadingKeys = loadingKeys - def.key
            }
        }
    }

    // 7 天磁盘缓存 + 内存缓存：冷启动直接本地秒读，7 天内不再全量重拉（仅手动刷新重拉）
    LaunchedEffect(session?.token, refreshNonce) {
        val force = refreshNonce > 0
        coroutineScope {
            if (session != null && repository != null && (force || libItems.isEmpty())) {
                launch {
                    val fetched = repository.fetchAllLibraryItems(session, force = force)
                    if (fetched.isNotEmpty()) {
                        libItems = fetched
                        DiscoverMemoryCache.libItems = fetched
                    }
                }
            }
            if (force || marqueeItems.isEmpty()) {
                launch {
                    loadingKeys = loadingKeys + DiscoverClient.MARQUEE_SHELF.key
                    val res = discoverClient.fetchShelf(DiscoverClient.MARQUEE_SHELF, force = force)
                    if (res.isNotEmpty()) {
                        marqueeItems = res
                        DiscoverMemoryCache.marqueeItems = res
                    }
                    loadingKeys = loadingKeys - DiscoverClient.MARQUEE_SHELF.key
                }
            }
            if (force || bgmDays.isEmpty()) {
                launch {
                    loadingKeys = loadingKeys + "bgm"
                    val cal = discoverClient.fetchBgmCalendar(force = force)
                    if (cal.isNotEmpty()) {
                        bgmDays = cal
                        DiscoverMemoryCache.bgmDays = cal
                        loadingKeys = loadingKeys - "bgm"
                        val enriched = discoverClient.enrichBgmAiringTimes(cal, force = force)
                        if (enriched.isNotEmpty()) {
                            bgmDays = enriched
                            DiscoverMemoryCache.bgmDays = enriched
                        }
                    } else {
                        loadingKeys = loadingKeys - "bgm"
                    }
                }
            }
            launch { loadShelfIfNeeded(selectedRankTab, force) }
            launch { loadShelfIfNeeded(selectedAmbientTab, force) }
            launch { loadShelfIfNeeded(selectedBrandTab, force) }
        }
    }

    // 高级检索 Tab：未输入关键词时按筛选条件加载 TMDB
    LaunchedEffect(activeTab, classicMediaType, classicSubTab, classicSortByRating) {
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

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 顶部标题栏 + 快捷搜索 / 刷新按钮
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "发现",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                        .clickable { activeTab = DiscoverTab.SEARCH },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索",
                        tint = palette.text0,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                        .clickable { refreshNonce++ },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "刷新",
                        tint = palette.text0,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // 3 枚液态玻璃分段胶囊：精选流 / 每日放送 / 高级检索
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .liquidGlassSurface(cornerRadius = 18.dp, isDark = palette.isDark, strong = true)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DiscoverTab.entries.forEach { tab ->
                val selected = activeTab == tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) palette.primary else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable { activeTab = tab }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.label,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) palette.primaryOn else palette.text1,
                    )
                }
            }
        }

        // 内容区
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            when (activeTab) {
                DiscoverTab.FLOW -> DiscoverFlowContent(
                    session = session,
                    repository = repository,
                    blindBoxTheme = BLIND_BOX_THEMES[blindBoxThemeIdx % BLIND_BOX_THEMES.size],
                    unwatchedCount = libItems.count { it.watchedSec <= 5.0 },
                    totalLibCount = libItems.size,
                    rankTab = selectedRankTab,
                    rankItems = shelvesMap[selectedRankTab.key].orEmpty(),
                    todayBgmItems = todayBgmItems,
                    ambientTab = selectedAmbientTab,
                    ambientItems = shelvesMap[selectedAmbientTab.key].orEmpty(),
                    brandTab = selectedBrandTab,
                    brandItems = shelvesMap[selectedBrandTab.key].orEmpty(),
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
                    onCycleBlindBoxTheme = { blindBoxThemeIdx = (blindBoxThemeIdx + 1) % BLIND_BOX_THEMES.size },
                    onOpenBlindBox = { blindBoxOpen = true },
                    onClickTmdb = handleClickTmdb,
                    onClickBgm = handleClickBgm,
                )

                DiscoverTab.CALENDAR -> DiscoverCalendarContent(
                    session = session,
                    repository = repository,
                    days = bgmDays,
                    selectedWeekday = selectedWeekday,
                    loading = "bgm" in loadingKeys,
                    libIndex = libIndex,
                    onSelectWeekday = { selectedWeekday = it },
                    onClickBgm = handleClickBgm,
                )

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
                )
            }
        }
    }

    if (blindBoxOpen) {
        val trendingPool = remember(marqueeItems, shelvesMap.size) {
            (marqueeItems + shelvesMap.values.flatten()).distinctBy { "${it.mediaType}_${it.tmdbId}" }
        }
        BlindBoxPackModal(
            session = session,
            repository = repository,
            theme = BLIND_BOX_THEMES[blindBoxThemeIdx % BLIND_BOX_THEMES.size],
            libItems = libItems,
            trendingItems = trendingPool,
            libIndex = libIndex,
            onThemeChange = { nextTheme ->
                val idx = BLIND_BOX_THEMES.indexOf(nextTheme)
                if (idx >= 0) blindBoxThemeIdx = idx
            },
            onOpenLib = { item -> onOpenDetail(item.guid) },
            onOpenTmdb = handleClickTmdb,
            onDismiss = { blindBoxOpen = false },
        )
    }
}
