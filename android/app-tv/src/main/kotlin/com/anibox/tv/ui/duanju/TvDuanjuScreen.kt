package com.anibox.tv.ui.duanju

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.network.TvPairPurpose
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvDuanjuAccessState
import com.anibox.tv.data.TvDuanjuFeedMode
import com.anibox.tv.data.TvDuanjuFilterRow
import com.anibox.tv.data.TvDuanjuGenre
import com.anibox.tv.data.TvDuanjuItem
import com.anibox.tv.data.TvDuanjuPlaySession
import com.anibox.tv.data.TvDuanjuStatusSnapshot
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.TvQrCodeImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.launch

/**
 * TV 端「短剧」主视图（位于顶栏「直播」标签右侧）：
 * - 手机端扫码同步 NAS 增强服务后，直连 Web 端 `/api/v1/duanju/...` 获取推荐/热榜/新剧/今日上新/分类库/搜索/选集；
 * - 未同步配置时展示跨网加密二维码，手机端扫一扫即刻连通；
 * - 顶部支持模式切换、短剧搜索、类型与多维筛选、继续观看横滑轨，下方大屏 2:3 竖版海报墙无缝分页。
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun TvDuanjuScreen(
    contentFocusRequester: FocusRequester,
    onOpenDetail: (TvDuanjuItem) -> Unit,
    onPlaySession: (TvDuanjuPlaySession) -> Unit,
    onJumpSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val nasPrefs by container.prefStore.nasIptvPrefs.collectAsState()
    val favs by container.duanjuRepository.favorites.collectAsState()
    val recents by container.duanjuRepository.recents.collectAsState()

    val hasNasService = nasPrefs.nasBaseUrl.isNotBlank() && nasPrefs.nasAuthCode.isNotBlank()

    // 未同步 NAS 增强服务时，展示与直播页一致的手机扫码同步卡片
    if (!hasNasService) {
        val pairState by container.lanPushServer.sessionState.collectAsState()
        val sessionOwner = remember { Any() }
        DisposableEffect(sessionOwner) {
            container.lanPushServer.createSession(TvPairPurpose.CONFIG, owner = sessionOwner)
            onDispose {
                container.lanPushServer.clearSession(owner = sessionOwner)
            }
        }
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(
                    top = TvMetrics.TopBarClearance,
                    start = TvMetrics.OverscanHorizontal,
                    end = TvMetrics.OverscanHorizontal,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .tvFrostedGlass(shape = RoundedCornerShape(TvMetrics.RadiusXl), level = TvGlassLevel.PANEL)
                    .padding(32.dp),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvQrCodeImage(
                    content = pairState?.qrContent.orEmpty(),
                    modifier = Modifier.size(204.dp),
                    padding = 10.dp,
                )
                Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.width(460.dp)) {
                    Text("同步短剧服务", color = palette.textPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = "打开 AniBox 手机端「我的」扫一扫，同步 NAS 增强服务后即可直接连接 Web 端服务端观看短剧",
                        color = palette.textSecondary,
                        fontSize = 17.sp,
                        lineHeight = 25.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        TvActionPill(
                            onClick = onJumpSettings,
                            primary = true,
                            modifier = Modifier.focusRequester(contentFocusRequester),
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.Settings, null, tint = fg, modifier = Modifier.size(20.dp))
                            Text("前往设置", color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        }
                        TvActionPill(
                            onClick = {
                                val wait = container.lanPushServer.createSession(
                                    TvPairPurpose.CONFIG,
                                    manual = true,
                                    owner = sessionOwner,
                                )
                                if (wait > 0) {
                                    TvToastBus.show("刷新太频繁，请 $wait 秒后再试")
                                } else {
                                    TvToastBus.show("已刷新动态配对码")
                                }
                            },
                            horizontalPadding = 20.dp,
                            verticalPadding = 12.dp,
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(19.dp))
                            Text("刷新二维码", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
        return
    }

    var status by remember { mutableStateOf<TvDuanjuStatusSnapshot?>(null) }
    var mode by remember { mutableStateOf(TvDuanjuFeedMode.RECOMMEND) }
    var genre by remember { mutableStateOf(TvDuanjuGenre.SHORT_PLAY) }
    var filterRows by remember { mutableStateOf<List<TvDuanjuFilterRow>>(emptyList()) }
    var filters by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var searchQuery by remember { mutableStateOf("") }
    var searchDialogOpen by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }

    var items by remember { mutableStateOf<List<TvDuanjuItem>>(emptyList()) }
    var hasMore by remember { mutableStateOf(false) }
    var nextOffset by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var requestEpoch by remember { mutableIntStateOf(0) }
    var resumingId by remember { mutableStateOf<String?>(null) }

    val gridState = rememberLazyGridState()
    val favSet = remember(favs) { favs.mapTo(HashSet(favs.size)) { it.seriesId } }
    val recentMap = remember(recents) { recents.associateBy { it.seriesId } }

    fun loadFeed(append: Boolean) {
        if (mode == TvDuanjuFeedMode.FAV || mode == TvDuanjuFeedMode.RECENT) return
        if (append && (loading || loadingMore || !hasMore)) return
        val epoch = if (append) requestEpoch else (++requestEpoch)
        scope.launch {
            if (append) {
                loadingMore = true
            } else {
                loading = true
                errorMsg = null
            }
            val snap = container.duanjuRepository.probeStatus(nasPrefs)
            if (epoch != requestEpoch) return@launch
            status = snap
            if (snap.state != TvDuanjuAccessState.READY) {
                if (!append) {
                    items = emptyList()
                    hasMore = false
                }
                loading = false
                loadingMore = false
                return@launch
            }
            val off = if (append) nextOffset else 0
            container.duanjuRepository.fetchFeed(
                config = nasPrefs,
                mode = mode,
                genre = genre,
                filters = filters,
                query = searchQuery,
                offset = off,
            ).fold(
                onSuccess = { page ->
                    if (epoch != requestEpoch) return@fold
                    items = if (!append) {
                        page.items
                    } else {
                        val seen = items.mapTo(HashSet(items.size)) { it.seriesId }
                        items + page.items.filter { it.seriesId !in seen }
                    }
                    hasMore = page.hasMore
                    nextOffset = page.nextOffset
                },
                onFailure = { err ->
                    if (epoch != requestEpoch) return@fold
                    if (!append) errorMsg = err.message.orEmpty().ifBlank { "加载短剧列表失败" }
                },
            )
            if (epoch == requestEpoch) {
                loading = false
                loadingMore = false
            }
        }
    }

    fun resumeDramaDirectly(drama: TvDuanjuItem) {
        if (resumingId != null) return
        resumingId = drama.seriesId
        scope.launch {
            container.duanjuRepository.fetchDetail(nasPrefs, drama).fold(
                onSuccess = { detail ->
                    if (detail.episodes.isEmpty()) {
                        TvToastBus.show("暂无可播放剧集")
                    } else {
                        val targetIdx = (drama.lastEpIndex ?: 0).coerceIn(0, detail.episodes.lastIndex)
                        val startSec = if (drama.lastPositionSec > 3.0 &&
                            (drama.lastDurationSec <= 0.0 || drama.lastPositionSec < drama.lastDurationSec - 5.0)
                        ) {
                            drama.lastPositionSec
                        } else {
                            0.0
                        }
                        val ep = detail.episodes[targetIdx]
                        container.duanjuRepository.recordRecent(
                            drama = detail.drama,
                            epIndex = targetIdx,
                            epTitle = ep.title,
                            positionSec = startSec,
                            durationSec = drama.lastDurationSec,
                        )
                        onPlaySession(
                            TvDuanjuPlaySession(
                                seriesId = detail.drama.seriesId,
                                seriesTitle = detail.drama.title,
                                coverUrl = detail.drama.coverUrl,
                                episodes = detail.episodes,
                                initialIndex = targetIdx,
                                startPositionSec = startSec,
                            ),
                        )
                    }
                },
                onFailure = { err ->
                    TvToastBus.show(err.message.orEmpty().ifBlank { "获取续播地址失败" })
                },
            )
            resumingId = null
        }
    }

    LaunchedEffect(nasPrefs.nasBaseUrl, nasPrefs.nasAuthCode, mode, genre, filters, searchQuery, refreshTick) {
        if (mode != TvDuanjuFeedMode.FAV && mode != TvDuanjuFeedMode.RECENT) {
            loadFeed(append = false)
        }
        if (gridState.layoutInfo.totalItemsCount > 0) {
            runCatching { gridState.scrollToItem(0) }
        }
    }

    LaunchedEffect(genre, status?.state, nasPrefs.nasBaseUrl) {
        if (status?.state == TvDuanjuAccessState.READY) {
            filterRows = container.duanjuRepository.fetchFilters(nasPrefs, genre)
        }
    }

    val visibleItems = when {
        searchQuery.isNotBlank() -> items
        mode == TvDuanjuFeedMode.FAV -> favs
        mode == TvDuanjuFeedMode.RECENT -> recents
        else -> items
    }
    val showEngineGuide = status != null &&
        status?.state != TvDuanjuAccessState.READY &&
        mode != TvDuanjuFeedMode.FAV &&
        mode != TvDuanjuFeedMode.RECENT

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = TvMetrics.TopBarClearance),
    ) {
        // 顶部模式栏 + 短剧搜索 + 刷新
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(contentFocusRequester)
                    .focusRestorer()
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(TvDuanjuFeedMode.entries, key = { "dj_mode_${it.name}" }) { tabMode ->
                    val label = when (tabMode) {
                        TvDuanjuFeedMode.FAV -> if (favs.isNotEmpty()) "${tabMode.label} ${favs.size}" else tabMode.label
                        TvDuanjuFeedMode.RECENT -> if (recents.isNotEmpty()) "${tabMode.label} ${recents.size}" else tabMode.label
                        else -> tabMode.label
                    }
                    TvActionPill(
                        onClick = {
                            searchQuery = ""
                            mode = tabMode
                        },
                        selected = searchQuery.isBlank() && mode == tabMode,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                    ) { _, fg ->
                        Text(label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (searchQuery.isNotBlank()) {
                    TvActionPill(
                        onClick = { searchQuery = "" },
                        selected = true,
                        horizontalPadding = 16.dp,
                        verticalPadding = 10.dp,
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Clear, "清除搜索", tint = fg, modifier = Modifier.size(18.dp))
                        Text("清除「$searchQuery」", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
                TvActionPill(
                    onClick = { searchDialogOpen = true },
                    horizontalPadding = 16.dp,
                    verticalPadding = 10.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Search, "搜索短剧", tint = fg, modifier = Modifier.size(19.dp))
                    Text("搜索短剧", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
                TvActionPill(
                    onClick = { refreshTick++ },
                    horizontalPadding = 16.dp,
                    verticalPadding = 10.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Refresh, "刷新", tint = fg, modifier = Modifier.size(19.dp))
                    Text("刷新", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }

        // 「今日上新」或「分类库」模式下展示类型切换（短剧 / 漫剧 / AI 剧）与精选维度筛选
        if (!showEngineGuide && searchQuery.isBlank() && (mode == TvDuanjuFeedMode.LATEST || mode == TvDuanjuFeedMode.BROWSE)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = TvMetrics.OverscanHorizontal)
                    .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.focusGroup(),
                ) {
                    items(TvDuanjuGenre.entries, key = { "dj_genre_${it.name}" }) { g ->
                        TvActionPill(
                            onClick = {
                                genre = g
                                filters = emptyMap()
                            },
                            selected = genre == g,
                            horizontalPadding = 16.dp,
                            verticalPadding = 8.dp,
                        ) { _, fg ->
                            Text(g.label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                    if (mode == TvDuanjuFeedMode.BROWSE && filters.isNotEmpty()) {
                        item(key = "dj_filter_reset") {
                            TvActionPill(
                                onClick = { filters = emptyMap() },
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp,
                            ) { _, fg ->
                                TvAnimatedIcon(Icons.Rounded.Clear, null, tint = fg, modifier = Modifier.size(16.dp))
                                Text("重置筛选", color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                            }
                        }
                    }
                }

                if (mode == TvDuanjuFeedMode.BROWSE && filterRows.isNotEmpty()) {
                    filterRows.take(2).forEach { row ->
                        val activeVal = filters[row.key]
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.focusGroup(),
                        ) {
                            item(key = "dj_flt_lbl_${row.key}") {
                                Text(
                                    text = row.name,
                                    color = palette.textSecondary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                            }
                            item(key = "dj_flt_all_${row.key}") {
                                TvActionPill(
                                    onClick = { filters = filters - row.key },
                                    selected = activeVal.isNullOrBlank(),
                                    horizontalPadding = 14.dp,
                                    verticalPadding = 7.dp,
                                ) { _, fg ->
                                    Text("全部", color = fg, fontSize = 14.sp, maxLines = 1)
                                }
                            }
                            items(row.options.take(18), key = { "dj_flt_${row.key}_${it.value}" }) { opt ->
                                TvActionPill(
                                    onClick = { filters = filters + (row.key to opt.value) },
                                    selected = activeVal == opt.value,
                                    horizontalPadding = 14.dp,
                                    verticalPadding = 7.dp,
                                ) { _, fg ->
                                    Text(opt.label, color = fg, fontSize = 14.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 主体区域：引导状态 / 加载态 / 空态 / 大屏海报网格
        when {
            showEngineGuide -> {
                val snap = status!!
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = TvMetrics.OverscanHorizontal),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .width(560.dp)
                            .tvFrostedGlass(shape = RoundedCornerShape(TvMetrics.RadiusXl), level = TvGlassLevel.PANEL)
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        TvAnimatedIcon(Icons.Rounded.Movie, null, tint = palette.accent, modifier = Modifier.size(40.dp))
                        Text(
                            text = when (snap.state) {
                                TvDuanjuAccessState.DISABLED -> "Web 端红果短剧引擎未开启"
                                TvDuanjuAccessState.INITIALIZING -> if (snap.updating) "Web 端红果内核更新中" else "Web 端红果引擎启动中"
                                else -> "无法连接 Web 端短剧服务"
                            },
                            color = palette.textPrimary,
                            fontSize = 23.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (snap.message.isNotBlank()) {
                            Text(
                                text = snap.message,
                                color = palette.textSecondary,
                                fontSize = 16.sp,
                                lineHeight = 24.sp,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            TvActionPill(
                                onClick = { refreshTick++ },
                                primary = true,
                            ) { _, fg ->
                                TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(19.dp))
                                Text("重新检测", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            }
                            TvActionPill(
                                onClick = onJumpSettings,
                                horizontalPadding = 20.dp,
                                verticalPadding = 12.dp,
                            ) { _, fg ->
                                TvAnimatedIcon(Icons.Rounded.Settings, null, tint = fg, modifier = Modifier.size(19.dp))
                                Text("检查同步配置", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }

            loading && visibleItems.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                }
            }

            errorMsg != null && visibleItems.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(errorMsg.orEmpty(), color = palette.danger, fontSize = 18.sp)
                        TvActionPill(
                            onClick = { refreshTick++ },
                            primary = true,
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(19.dp))
                            Text("重试", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            visibleItems.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = when {
                            searchQuery.isNotBlank() -> "未找到与「$searchQuery」相关的短剧"
                            mode == TvDuanjuFeedMode.FAV -> "还没有收藏短剧"
                            mode == TvDuanjuFeedMode.RECENT -> "暂无短剧观看记录"
                            else -> "当前分类暂无短剧内容"
                        },
                        color = palette.textSecondary,
                        fontSize = 19.sp,
                    )
                }
            }

            else -> {
                val bringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 48.dp, bottomMargin = 104.dp)
                val showContinueRail = searchQuery.isBlank() && mode == TvDuanjuFeedMode.RECOMMEND && recents.isNotEmpty()
                val showSearchHint = searchQuery.isNotBlank()
                val headerSpanCount = (if (showContinueRail) 1 else 0) + (if (showSearchHint) 1 else 0)
                var focusedGridItemIdx by remember(mode, genre, searchQuery) { mutableIntStateOf(-1) }
                CompositionLocalProvider(LocalBringIntoViewSpec provides bringSpec) {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(minSize = 184.dp),
                        contentPadding = PaddingValues(
                            start = TvMetrics.OverscanHorizontal,
                            end = TvMetrics.OverscanHorizontal,
                            top = 12.dp,
                            bottom = 96.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalArrangement = Arrangement.spacedBy(22.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .tvDpadEdgeScroll(
                                gridState = gridState,
                                focusedItemIndexProvider = { focusedGridItemIdx },
                            )
                            .tvVerticalFadingEdge(
                                gridState = gridState,
                                topFadeHeight = 22.dp,
                                bottomFadeHeight = 52.dp,
                            ),
                    ) {
                        // 推荐页顶部内嵌「继续观看」横滑历史轨
                        if (showContinueRail) {
                            item(key = "dj_continue_rail", span = { GridItemSpan(maxLineSpan) }) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.onFocusChanged { st ->
                                        if (st.hasFocus) focusedGridItemIdx = 0
                                    },
                                ) {
                                    Text(
                                        text = "继续观看",
                                        color = palette.textPrimary,
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                                        modifier = Modifier
                                            .focusRestorer()
                                            .focusGroup(),
                                    ) {
                                        items(recents.take(12), key = { "dj_rec_${it.seriesId}" }) { rec ->
                                            TvDuanjuContinueCard(
                                                drama = rec,
                                                repository = container.mediaRepository,
                                                onClick = { resumeDramaDirectly(rec) },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (showSearchHint) {
                            item(key = "dj_search_hint", span = { GridItemSpan(maxLineSpan) }) {
                                Text(
                                    text = "「$searchQuery」的搜索结果（${visibleItems.size} 部）",
                                    color = palette.textSecondary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }

                        itemsIndexed(
                            items = visibleItems,
                            key = { idx, d -> "dj_${idx}_${d.seriesId}" },
                        ) { index, drama ->
                            val gridIdx = headerSpanCount + index
                            val itemMod = Modifier.onFocusChanged { st ->
                                if (st.hasFocus) {
                                    focusedGridItemIdx = gridIdx
                                }
                                if (st.hasFocus &&
                                    index >= (visibleItems.size - 10).coerceAtLeast(0) &&
                                    hasMore &&
                                    !loading &&
                                    !loadingMore &&
                                    mode != TvDuanjuFeedMode.FAV &&
                                    mode != TvDuanjuFeedMode.RECENT
                                ) {
                                    loadFeed(append = true)
                                }
                            }
                            TvDuanjuPosterCard(
                                drama = drama,
                                favored = drama.seriesId in favSet,
                                recent = recentMap[drama.seriesId],
                                repository = container.mediaRepository,
                                onClick = { onOpenDetail(drama) },
                                modifier = itemMod,
                            )
                        }

                        if (mode != TvDuanjuFeedMode.FAV && mode != TvDuanjuFeedMode.RECENT && (hasMore || loadingMore)) {
                            item(key = "dj_load_more", span = { GridItemSpan(maxLineSpan) }) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (loadingMore) {
                                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                                    } else {
                                        TvActionPill(
                                            onClick = { loadFeed(append = true) },
                                            horizontalPadding = 26.dp,
                                            verticalPadding = 12.dp,
                                        ) { _, fg ->
                                            Text("加载更多短剧", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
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

    if (searchDialogOpen) {
        TvDuanjuSearchDialog(
            initialQuery = searchQuery,
            onDismiss = { searchDialogOpen = false },
            onSubmit = { kw ->
                searchDialogOpen = false
                searchQuery = kw
            },
        )
    }
}
