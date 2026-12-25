package com.anibox.mobile.ui.duanju

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.components.SkeletonBox
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.profile.NasServiceStore
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.launch

/**
 * 发现页「短剧」主视图（直连 NAS 内置红果短剧引擎）：
 * - 顶部单行液态玻璃折叠栏 + 可折叠分组标签/多维筛选面板，滚动时自动收起释放首屏空间；
 * - 顶部内嵌「继续观看」横滑历史轨 + 完整「观看记录」分组管理与精确断点续播；
 * - 点击剧集直连 FullPlayerScreen（AUTO 默认 ExoPlayer 零拷贝硬解直通，彻底根治音画不同步）。
 */
@Composable
fun DiscoverDuanjuContent(
    refreshNonce: Int = 0,
    scrollToTopSignal: Int = 0,
    headerTopInset: Dp = 0.dp,
    topContentPadding: Dp = 104.dp,
    collapsed: Boolean = false,
    onPlaySession: (DuanjuPlaySession) -> Unit,
    onOpenNasSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val scope = rememberCoroutineScope()
    val repo = remember(context) { DuanjuRepository(context) }
    val nasStore = remember(context) { NasServiceStore(context) }
    val nasRevision by NasServiceStore.configRevision.collectAsState()
    val historyRev by DuanjuRepository.historyRevision.collectAsState()

    var status by remember { mutableStateOf<DuanjuStatusSnapshot?>(null) }
    var mode by remember { mutableStateOf(DuanjuFeedMode.RECOMMEND) }
    var genre by remember { mutableStateOf(DuanjuGenre.SHORT_PLAY) }
    var filterRows by remember { mutableStateOf<List<DuanjuFilterRow>>(emptyList()) }
    var filters by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var queryInput by remember { mutableStateOf("") }
    var submittedQuery by remember { mutableStateOf("") }
    var tabsExpanded by remember { mutableStateOf(false) }
    var shareOpen by remember { mutableStateOf(false) }
    var shareInput by remember { mutableStateOf("") }
    var shareBusy by remember { mutableStateOf(false) }
    var resumingId by remember { mutableStateOf<String?>(null) }

    var items by remember { mutableStateOf<List<DuanjuDramaItem>>(emptyList()) }
    var hasMore by remember { mutableStateOf(false) }
    var nextOffset by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var favs by remember { mutableStateOf(repo.loadFavorites()) }
    var recents by remember { mutableStateOf(repo.loadRecents()) }
    var activeDrama by remember { mutableStateOf<DuanjuDramaItem?>(null) }
    val gridState = rememberLazyGridState()

    val favSet = remember(favs) { favs.map { it.seriesId }.toSet() }
    val recentMap = remember(recents) { recents.associateBy { it.seriesId } }

    LaunchedEffect(historyRev) {
        favs = repo.loadFavorites()
        recents = repo.loadRecents()
    }

    LaunchedEffect(collapsed) {
        if (collapsed && tabsExpanded) {
            tabsExpanded = false
        }
    }

    fun loadFeed(append: Boolean) {
        if (mode == DuanjuFeedMode.FAV || mode == DuanjuFeedMode.RECENT) return
        scope.launch {
            if (append) loadingMore = true else {
                loading = true
                errorMsg = null
            }
            val snap = repo.probeStatus()
            status = snap
            if (snap.state != DuanjuAccessState.READY) {
                items = emptyList()
                hasMore = false
                loading = false
                loadingMore = false
                return@launch
            }
            val off = if (append) nextOffset else 0
            repo.fetchFeed(mode, genre, filters, submittedQuery, off).fold(
                onSuccess = { page ->
                    items = if (!append) {
                        page.items
                    } else {
                        val seen = items.map { it.seriesId }.toHashSet()
                        items + page.items.filter { it.seriesId !in seen }
                    }
                    hasMore = page.hasMore
                    nextOffset = page.nextOffset
                },
                onFailure = { e ->
                    if (!append) errorMsg = e.message ?: "加载失败"
                },
            )
            loading = false
            loadingMore = false
        }
    }

    fun resumeDramaDirectly(drama: DuanjuDramaItem) {
        if (resumingId != null) return
        resumingId = drama.seriesId
        scope.launch {
            repo.fetchDetail(drama).fold(
                onSuccess = { detail ->
                    if (detail.episodes.isEmpty()) {
                        AniBoxToast.show("暂无可播放剧集")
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
                        recents = repo.recordRecent(
                            drama = detail.drama,
                            epIndex = targetIdx,
                            epTitle = ep.title,
                            positionSec = startSec,
                            durationSec = drama.lastDurationSec,
                        )
                        onPlaySession(
                            DuanjuPlaySession(
                                seriesId = detail.drama.seriesId,
                                seriesTitle = detail.drama.title,
                                episodes = detail.episodes,
                                initialIndex = targetIdx,
                                startPositionSec = startSec,
                            ),
                        )
                    }
                },
                onFailure = { e ->
                    AniBoxToast.show(e.message ?: "获取续播地址失败")
                },
            )
            resumingId = null
        }
    }

    LaunchedEffect(mode, genre, filters, submittedQuery, refreshNonce, nasRevision) {
        if (mode == DuanjuFeedMode.FAV) {
            favs = repo.loadFavorites()
        } else if (mode == DuanjuFeedMode.RECENT) {
            recents = repo.loadRecents()
        } else {
            loadFeed(false)
        }
    }

    LaunchedEffect(genre, status?.state) {
        if (status?.state == DuanjuAccessState.READY) {
            filterRows = repo.fetchFilters(genre)
        }
    }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) {
            gridState.animateScrollToItem(0)
        }
    }

    val visibleItems = when (mode) {
        DuanjuFeedMode.FAV -> favs
        DuanjuFeedMode.RECENT -> recents
        else -> items
    }
    val showGuide = status != null &&
        status?.state != DuanjuAccessState.READY &&
        mode != DuanjuFeedMode.FAV &&
        mode != DuanjuFeedMode.RECENT
    val toolbarVisible = !collapsed || tabsExpanded || shareOpen || submittedQuery.isNotBlank()
    val effectiveHeaderInset = if (headerTopInset > 0.dp) headerTopInset else topContentPadding
    val contentTopPad = topContentPadding + 52.dp
    val bottomPad = if (layout.useNavigationRail) 40.dp else 112.dp

    Box(modifier = modifier.fillMaxSize()) {
        if (mode == DuanjuFeedMode.RECENT && submittedQuery.isBlank()) {
            DuanjuHistoryListContent(
                recents = recents,
                onResumeDrama = ::resumeDramaDirectly,
                onOpenDetail = { activeDrama = it },
                onRemove = { sid -> recents = repo.removeRecent(sid) },
                onClearAll = { recents = repo.clearRecents() },
                contentPadding = PaddingValues(
                    start = layout.horizontalPadding,
                    end = layout.horizontalPadding,
                    top = contentTopPad,
                    bottom = bottomPad,
                ),
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(layout.posterGridColumns),
                state = gridState,
                contentPadding = PaddingValues(
                    start = layout.horizontalPadding,
                    end = layout.horizontalPadding,
                    top = contentTopPad,
                    bottom = bottomPad,
                ),
                horizontalArrangement = Arrangement.spacedBy(if (layout.isTablet) 14.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (layout.isTablet) 16.dp else 14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                // 顶部「继续观看」观看历史快捷轨（有记录且非收藏/搜索态时展示）
                if (!showGuide &&
                    submittedQuery.isBlank() &&
                    mode != DuanjuFeedMode.FAV &&
                    recents.isNotEmpty()
                ) {
                    item(key = "duanju_continue_rail", span = { GridItemSpan(maxLineSpan) }) {
                        DuanjuContinueWatchRail(
                            recents = recents,
                            horizontalPadding = 0.dp,
                            onResumeDrama = ::resumeDramaDirectly,
                            onOpenDetail = { activeDrama = it },
                            onOpenAllHistory = {
                                tabsExpanded = false
                                submittedQuery = ""
                                mode = DuanjuFeedMode.RECENT
                            },
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }

                if (showGuide) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        val snap = status!!
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp)
                                .liquidGlassSurface(cornerRadius = 20.dp, isDark = palette.isDark, strong = true)
                                .padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AniBoxAnimatedIcon(
                                imageVector = Icons.Rounded.Movie,
                                contentDescription = null,
                                tint = palette.text1,
                                modifier = Modifier.size(34.dp),
                            )
                            Text(
                                text = when (snap.state) {
                                    DuanjuAccessState.UNPAIRED -> "连接 NAS 接入红果短剧"
                                    DuanjuAccessState.DISABLED -> "NAS 短剧接入已关闭"
                                    DuanjuAccessState.INITIALIZING -> if (snap.updating) "NAS 红果内核更新中" else "NAS 红果引擎启动中"
                                    else -> "暂时无法连接 NAS 短剧"
                                },
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                            )
                            if (snap.message.isNotBlank()) {
                                Text(
                                    text = snap.message,
                                    fontSize = 13.sp,
                                    color = palette.text1,
                                    textAlign = TextAlign.Center,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (snap.localFlagDisabled) {
                                    Box(
                                        modifier = Modifier
                                            .glasmioPressScale(0.96f)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(palette.primary)
                                            .clickable {
                                                val cur = nasStore.load()
                                                nasStore.save(cur.copy(useDuanju = true))
                                                loadFeed(false)
                                            }
                                            .padding(horizontal = 16.dp, vertical = 9.dp),
                                    ) {
                                        Text("一键启用", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .glasmioPressScale(0.96f)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(palette.primary)
                                            .clickable(onClick = onOpenNasSettings)
                                            .padding(horizontal = 16.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        AniBoxAnimatedIcon(
                                            imageVector = Icons.Rounded.Settings,
                                            contentDescription = null,
                                            tint = palette.primaryOn,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text("前往 NAS 服务", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .glasmioPressScale(0.96f)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (palette.isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.06f))
                                        .clickable { loadFeed(false) }
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    AniBoxAnimatedIcon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        tint = palette.text0,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text("重试", fontSize = 13.sp, color = palette.text0)
                                }
                            }
                        }
                    }
                } else if (loading && visibleItems.isEmpty()) {
                    items(9, key = { "sk_$it" }) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SkeletonBox(
                                isDark = palette.isDark,
                                cornerRadius = 14.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(2f / 3f),
                            )
                            SkeletonBox(
                                isDark = palette.isDark,
                                cornerRadius = 6.dp,
                                modifier = Modifier
                                    .fillMaxWidth(0.78f)
                                    .height(14.dp),
                            )
                        }
                    }
                } else if (errorMsg != null && visibleItems.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(errorMsg.orEmpty(), fontSize = 13.sp, color = Color(0xFFFF453A))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.bg2)
                                    .clickable { loadFeed(false) }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Text("重试", fontSize = 13.sp, color = palette.text0)
                            }
                        }
                    }
                } else if (visibleItems.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 64.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (mode == DuanjuFeedMode.FAV) "还没有收藏短剧" else "暂无匹配内容",
                                fontSize = 13.sp,
                                color = palette.text2,
                            )
                        }
                    }
                } else {
                    items(visibleItems, key = { it.seriesId }) { drama ->
                        val favored = drama.seriesId in favSet
                        val rec = recentMap[drama.seriesId]
                        DuanjuPosterCard(
                            drama = drama,
                            favored = favored,
                            recent = rec,
                            onClick = { activeDrama = drama },
                            onToggleFav = { favs = repo.toggleFavorite(drama) },
                        )
                    }

                    if (mode != DuanjuFeedMode.FAV && hasMore) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .glasmioPressScale(0.96f)
                                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark, strong = true)
                                        .clickable(enabled = !loadingMore) { loadFeed(true) }
                                        .padding(horizontal = 22.dp, vertical = 9.dp),
                                ) {
                                    Text(
                                        text = if (loadingMore) "加载中…" else "加载更多",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.text0,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 顶层悬浮可折叠工具栏 + 分组标签/筛选抽屉（滚动时自动收起）
        AnimatedVisibility(
            visible = toolbarVisible,
            enter = fadeIn(tween(220)) + expandVertically(
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
                expandFrom = Alignment.Top,
            ),
            exit = fadeOut(tween(180)) + shrinkVertically(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
                shrinkTowards = Alignment.Top,
            ),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .zIndex(5f)
                .padding(top = effectiveHeaderInset),
        ) {
            DuanjuCollapsibleToolbar(
                mode = mode,
                genre = genre,
                filterRows = filterRows,
                filters = filters,
                queryInput = queryInput,
                submittedQuery = submittedQuery,
                tabsExpanded = tabsExpanded,
                shareOpen = shareOpen,
                shareInput = shareInput,
                shareBusy = shareBusy,
                favCount = favs.size,
                recentCount = recents.size,
                readyForFilters = status?.state == DuanjuAccessState.READY,
                onToggleTabsExpanded = {
                    tabsExpanded = !tabsExpanded
                    if (tabsExpanded) shareOpen = false
                },
                onSelectMode = { nextMode, autoCollapse ->
                    submittedQuery = ""
                    mode = nextMode
                    if (autoCollapse) tabsExpanded = false
                },
                onSelectGenre = { g ->
                    submittedQuery = ""
                    genre = g
                    filters = emptyMap()
                    if (mode != DuanjuFeedMode.LATEST && mode != DuanjuFeedMode.BROWSE) {
                        mode = DuanjuFeedMode.BROWSE
                    }
                },
                onChangeFilter = { key, value ->
                    submittedQuery = ""
                    filters = if (value.isNullOrBlank()) filters - key else filters + (key to value)
                    if (mode != DuanjuFeedMode.BROWSE) {
                        mode = DuanjuFeedMode.BROWSE
                    }
                },
                onClearFilters = { filters = emptyMap() },
                onQueryInputChange = { queryInput = it },
                onSubmitQuery = {
                    submittedQuery = queryInput.trim()
                    tabsExpanded = false
                },
                onClearQuery = {
                    queryInput = ""
                    submittedQuery = ""
                },
                onToggleShare = {
                    shareOpen = !shareOpen
                    if (shareOpen) tabsExpanded = false
                },
                onShareInputChange = { shareInput = it },
                onSubmitShare = {
                    val raw = shareInput.trim()
                    if (raw.isEmpty() || shareBusy) return@DuanjuCollapsibleToolbar
                    shareBusy = true
                    scope.launch {
                        repo.resolveShare(raw).fold(
                            onSuccess = { found ->
                                shareOpen = false
                                shareInput = ""
                                activeDrama = found
                            },
                            onFailure = { e ->
                                AniBoxToast.show(e.message ?: "解析失败")
                            },
                        )
                        shareBusy = false
                    }
                },
                onOpenHistoryMode = {
                    submittedQuery = ""
                    tabsExpanded = false
                    shareOpen = false
                    mode = if (mode == DuanjuFeedMode.RECENT) DuanjuFeedMode.RECOMMEND else DuanjuFeedMode.RECENT
                },
            )
        }
    }

    activeDrama?.let { drama ->
        DuanjuDetailDialog(
            drama = drama,
            repo = repo,
            favored = drama.seriesId in favSet,
            recentRecord = recentMap[drama.seriesId],
            onToggleFav = { favs = repo.toggleFavorite(drama) },
            onSwitchDrama = { next -> activeDrama = next },
            onDismiss = { activeDrama = null },
            onPlayEpisode = { fullDrama, eps, idx, startPos ->
                val epTitle = eps.getOrNull(idx)?.title.orEmpty()
                recents = repo.recordRecent(
                    drama = fullDrama,
                    epIndex = idx,
                    epTitle = epTitle,
                    positionSec = startPos,
                    durationSec = recentMap[fullDrama.seriesId]?.lastDurationSec ?: 0.0,
                )
                activeDrama = null
                onPlaySession(
                    DuanjuPlaySession(
                        seriesId = fullDrama.seriesId,
                        seriesTitle = fullDrama.title,
                        episodes = eps,
                        initialIndex = idx,
                        startPositionSec = startPos,
                    ),
                )
            },
        )
    }
}

@Composable
private fun DuanjuPosterCard(
    drama: DuanjuDramaItem,
    favored: Boolean,
    recent: DuanjuDramaItem?,
    onClick: () -> Unit,
    onToggleFav: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val lastEpIdx = recent?.lastEpIndex ?: drama.lastEpIndex
    val progress = recent?.progressRatio ?: drama.progressRatio

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glasmioPressScale(0.96f)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.bg2),
        ) {
            DuanjuCoverImage(
                url = drama.coverUrl,
                contentDescription = drama.title,
                modifier = Modifier.fillMaxSize(),
            )

            // 底部柔和暗角，让角标与进度条在任何明暗封面上都清晰可读
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(54.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.72f),
                        ),
                    ),
            )

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.48f))
                    .clickable(onClick = onToggleFav),
                contentAlignment = Alignment.Center,
            ) {
                AniBoxAnimatedIcon(
                    imageVector = if (favored) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = "收藏",
                    tint = if (favored) Color(0xFFFFB800) else Color.White.copy(alpha = 0.9f),
                    triggerKey = favored,
                    modifier = Modifier.size(15.dp),
                )
            }

            if (lastEpIdx != null && lastEpIdx >= 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 6.dp, bottom = 7.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.primary)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("第${lastEpIdx + 1}集", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White)
                }
            } else if (drama.score.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 6.dp, bottom = 7.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("${drama.score}分", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFFFD60A))
                }
            }

            if (drama.episodeCount > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 6.dp, bottom = 7.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("${drama.episodeCount}集", fontSize = 12.sp, color = Color.White)
                }
            }

            if (progress > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.36f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress)
                            .background(palette.primary),
                    )
                }
            }
        }

        Text(
            text = drama.title.ifBlank { "未命名短剧" },
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (drama.category.isNotBlank()) {
            Text(
                text = drama.category,
                fontSize = 12.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
