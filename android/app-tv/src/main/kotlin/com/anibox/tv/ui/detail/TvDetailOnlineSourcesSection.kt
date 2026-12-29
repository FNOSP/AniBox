package com.anibox.tv.ui.detail

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.network.TvboxRoad
import com.anibox.core.network.TvboxSearchItem
import com.anibox.core.network.TvboxSourceSearchGroup
import com.anibox.core.tvbox.OnlinePlayContext
import com.anibox.core.tvbox.OnlineSourceSessionCache
import com.anibox.core.tvbox.OnlineWorkCacheEntry
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.rememberTvVerticalFocusChain
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 详情页顶部主按钮与在线源面板的快捷播放联动状态。
 */
data class TvOnlineQuickPlayState(
    val available: Boolean = false,
    val searching: Boolean = false,
    val label: String = "",
    val playAction: (() -> Unit)? = null,
)

/**
 * TV 端详情页「在线源」面板（对标手机端 DetailOnlineSourcesSection + 10-Foot 浅灰半透玻璃大屏适配）：
 * - 仅在影片未入库或无飞牛本地资源，且已启用在线源时展示并自动并发流式搜源；
 * - 首中即自动拉取线路与选集，并实时联动详情页顶部主按钮实现一键在线播放；
 * - 命中源横向胶囊、多线路切换、大屏 5 列遥控器选集网格，点击即解析直链进入全屏 TV 播放器。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvDetailOnlineSourcesSection(
    workTitle: String,
    autoSearch: Boolean,
    onPlayDirect: (PlaybackRequest, OnlinePlayContext) -> Unit,
    onQuickPlayStateChange: (TvOnlineQuickPlayState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val onlineState by container.onlineSourceStore.state.collectAsState()

    val enabledSources = remember(onlineState.vodSources) {
        onlineState.vodSources.filter { it.enabled }
    }
    if (!onlineState.panelEnabled || enabledSources.isEmpty() || workTitle.isBlank()) {
        LaunchedEffect(onlineState.panelEnabled, enabledSources.size, workTitle) {
            onQuickPlayStateChange(TvOnlineQuickPlayState(available = false))
        }
        return
    }

    val cached = remember(workTitle) { OnlineSourceSessionCache.get(workTitle) }
    var searching by remember(workTitle) { mutableStateOf(false) }
    var completedCount by remember(workTitle) { mutableIntStateOf(0) }
    var failedCount by remember(workTitle) { mutableIntStateOf(0) }
    var timeoutCount by remember(workTitle) { mutableIntStateOf(0) }
    var searchJob by remember(workTitle) { mutableStateOf<Job?>(null) }
    var roadsJob by remember(workTitle) { mutableStateOf<Job?>(null) }
    var hasSearched by remember(workTitle) { mutableStateOf(cached != null) }
    var groups by remember(workTitle) { mutableStateOf(cached?.groups.orEmpty()) }

    var selectedItem by remember(workTitle) { mutableStateOf(cached?.selectedItem) }
    var loadingRoads by remember(workTitle) { mutableStateOf(false) }
    var roads by remember(workTitle) { mutableStateOf(cached?.roads.orEmpty()) }
    var selectedRoadIdx by remember(workTitle) { mutableIntStateOf(cached?.selectedRoadIdx ?: 0) }
    var lastPlayedEpUrl by remember(workTitle) { mutableStateOf(cached?.lastPlayedEpUrl) }
    var resolvingEpUrl by remember(workTitle) { mutableStateOf<String?>(null) }
    var statusError by remember(workTitle) { mutableStateOf("") }
    var userManuallyPicked by remember(workTitle) { mutableStateOf(false) }
    val triedAutoKeys = remember(workTitle) { mutableSetOf<String>() }

    fun persistCache(
        nextGroups: List<TvboxSourceSearchGroup> = groups,
        nextSelected: TvboxSearchItem? = selectedItem,
        nextRoads: List<TvboxRoad> = roads,
        nextRoadIdx: Int = selectedRoadIdx,
        nextLastPlayed: String? = lastPlayedEpUrl,
    ) {
        OnlineSourceSessionCache.put(
            workTitle,
            OnlineWorkCacheEntry(
                groups = nextGroups,
                selectedItem = nextSelected,
                roads = nextRoads,
                selectedRoadIdx = nextRoadIdx,
                lastPlayedEpUrl = nextLastPlayed,
            ),
        )
    }

    fun itemKey(item: TvboxSearchItem): String = "${item.sourceId}|${item.vodId}"

    fun loadItemRoads(item: TvboxSearchItem, isAuto: Boolean = false) {
        val src = enabledSources.firstOrNull { it.id == item.sourceId } ?: return
        if (!isAuto) {
            userManuallyPicked = true
        } else {
            triedAutoKeys += itemKey(item)
        }
        roadsJob?.cancel()
        selectedItem = item
        loadingRoads = true
        roads = emptyList()
        selectedRoadIdx = 0
        statusError = ""
        persistCache(nextSelected = item, nextRoads = emptyList(), nextRoadIdx = 0)
        roadsJob = scope.launch {
            var loadedOk = false
            try {
                container.tvboxEngine.fetchRoads(src, item.vodId).fold(
                    onSuccess = { loaded ->
                        if (loaded.isNotEmpty()) {
                            loadedOk = true
                            roads = loaded
                            persistCache(nextSelected = item, nextRoads = loaded, nextRoadIdx = 0)
                        } else if (!isAuto) {
                            statusError = "未解析到有效选集"
                        }
                    },
                    onFailure = { err ->
                        if (!isAuto) {
                            statusError = err.message.orEmpty().ifBlank { "获取选集失败" }
                        }
                    },
                )
            } finally {
                loadingRoads = false
            }
            if (isAuto && !loadedOk && !userManuallyPicked) {
                val nextCandidate = groups
                    .asSequence()
                    .flatMap { it.items.asSequence() }
                    .firstOrNull { itemKey(it) !in triedAutoKeys }
                if (nextCandidate != null) {
                    loadItemRoads(nextCandidate, isAuto = true)
                }
            }
        }
    }

    fun playEpisode(
        sel: TvboxSearchItem,
        road: TvboxRoad,
        epIndex: Int,
    ) {
        val ep = road.episodes.getOrNull(epIndex) ?: return
        val src = enabledSources.firstOrNull { it.id == sel.sourceId } ?: return
        searchJob?.cancel()
        searching = false
        resolvingEpUrl = ep.url
        statusError = ""
        scope.launch {
            container.tvboxEngine.resolvePlayUrl(src, ep.url).fold(
                onSuccess = { play ->
                    lastPlayedEpUrl = ep.url
                    persistCache(nextLastPlayed = ep.url)
                    onPlayDirect(
                        PlaybackRequest(
                            url = play.url,
                            title = "${sel.title} ${ep.name}",
                            userAgent = play.userAgent.takeIf { it.isNotBlank() },
                            referer = play.referer.takeIf { it.isNotBlank() },
                        ),
                        OnlinePlayContext(
                            workTitle = workTitle,
                            source = src,
                            roadName = road.name,
                            episodes = road.episodes,
                            currentIndex = epIndex,
                        ),
                    )
                },
                onFailure = { err ->
                    statusError = err.message.orEmpty().ifBlank { "解析播放地址失败" }
                },
            )
            resolvingEpUrl = null
        }
    }

    fun triggerSearch() {
        searchJob?.cancel()
        roadsJob?.cancel()
        searching = true
        completedCount = 0
        failedCount = 0
        timeoutCount = 0
        hasSearched = true
        statusError = ""
        selectedItem = null
        loadingRoads = false
        roads = emptyList()
        selectedRoadIdx = 0
        groups = emptyList()
        userManuallyPicked = false
        triedAutoKeys.clear()
        OnlineSourceSessionCache.clear(workTitle)
        val collected = mutableListOf<TvboxSourceSearchGroup>()
        searchJob = scope.launch {
            try {
                container.tvboxEngine.searchStream(enabledSources, workTitle).collect { g ->
                    completedCount++
                    if (g.error == "超时") {
                        timeoutCount++
                    } else if (g.error.isNotBlank()) {
                        failedCount++
                    }
                    if (g.items.isNotEmpty()) {
                        collected += g
                        val snapshot = collected.toList()
                        groups = snapshot
                        persistCache(nextGroups = snapshot)
                        if (autoSearch && !userManuallyPicked && roads.isEmpty() && !loadingRoads) {
                            val nextCandidate = g.items.firstOrNull { itemKey(it) !in triedAutoKeys }
                            if (nextCandidate != null) {
                                loadItemRoads(nextCandidate, isAuto = true)
                            }
                        }
                    }
                }
                if (collected.isEmpty()) {
                    persistCache(nextGroups = emptyList())
                }
            } finally {
                searching = false
            }
        }
    }

    LaunchedEffect(workTitle, autoSearch, enabledSources.size) {
        if (autoSearch && !hasSearched && enabledSources.isNotEmpty()) {
            triggerSearch()
        }
    }

    LaunchedEffect(searching, loadingRoads, selectedItem, roads, selectedRoadIdx, lastPlayedEpUrl) {
        val sel = selectedItem
        val road = roads.getOrNull(selectedRoadIdx) ?: roads.firstOrNull()
        val targetIdx = if (road != null && !lastPlayedEpUrl.isNullOrBlank()) {
            road.episodes.indexOfFirst { it.url == lastPlayedEpUrl }.takeIf { it >= 0 } ?: 0
        } else {
            0
        }
        val targetEp = road?.episodes?.getOrNull(targetIdx)
        val next = when {
            sel != null && road != null && targetEp != null -> TvOnlineQuickPlayState(
                available = true,
                searching = false,
                label = "在线播放 ${targetEp.name}",
                playAction = { playEpisode(sel, road, targetIdx) },
            )
            searching || loadingRoads -> TvOnlineQuickPlayState(
                available = true,
                searching = true,
                label = "正在搜索在线源",
            )
            else -> TvOnlineQuickPlayState(
                available = true,
                searching = false,
                label = "搜索在线源",
                playAction = { triggerSearch() },
            )
        }
        onQuickPlayStateChange(next)
    }

    val hitItems = remember(groups) { groups.flatMap { it.items } }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = TvMetrics.OverscanHorizontal)
            .tvFrostedGlass(shape = RoundedCornerShape(TvMetrics.RadiusLg), level = TvGlassLevel.PANEL)
            .padding(24.dp)
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 顶部状态栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvAnimatedIcon(Icons.Rounded.Public, null, tint = palette.accent, modifier = Modifier.size(22.dp))
                Text(
                    text = "在线源",
                    color = palette.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = when {
                        searching && hitItems.isNotEmpty() -> "已命中 ${hitItems.size} 条（$completedCount / ${enabledSources.size}）"
                        searching -> "正在搜索 $completedCount / ${enabledSources.size}"
                        hitItems.isNotEmpty() -> "命中 ${hitItems.size} 条"
                        else -> "已启用 ${enabledSources.size} 个源"
                    },
                    color = palette.textSecondary,
                    fontSize = 15.sp,
                )
            }

            TvActionPill(
                onClick = {
                    if (searching) {
                        searchJob?.cancel()
                        searching = false
                    } else {
                        triggerSearch()
                    }
                },
                horizontalPadding = 18.dp,
                verticalPadding = 10.dp,
            ) { _, fg ->
                if (searching) {
                    CircularProgressIndicator(color = fg, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                } else {
                    TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(18.dp))
                }
                Text(
                    text = when {
                        searching -> "停止搜索"
                        hasSearched -> "重新搜索"
                        else -> "搜索资源"
                    },
                    color = fg,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        if (statusError.isNotBlank()) {
            Text(text = statusError, color = palette.danger, fontSize = 15.sp)
        }

        if (hasSearched && !searching && hitItems.isEmpty()) {
            val diag = buildList {
                if (timeoutCount > 0) add("超时 $timeoutCount")
                if (failedCount > 0) add("失败 $failedCount")
            }.joinToString(" / ")
            val msg = if (diag.isNotBlank()) {
                "未在当前启用的在线源中找到「$workTitle」（$diag）"
            } else {
                "未在当前启用的在线源中找到「$workTitle」"
            }
            Text(text = msg, color = palette.textSecondary, fontSize = 16.sp)
        }

        // 命中来源横排
        if (hitItems.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                items(hitItems.take(24), key = { "${it.sourceId}|${it.vodId}" }) { item ->
                    val isSel = selectedItem?.sourceId == item.sourceId && selectedItem?.vodId == item.vodId
                    var cardFocused by remember(item.sourceId, item.vodId) { mutableStateOf(false) }
                    val brightCard = isSel || cardFocused
                    TvFocusCard(
                        onClick = { loadItemRoads(item) },
                        shape = RoundedCornerShape(14.dp),
                        focusedScale = 1.04f,
                        unfocusedBg = if (isSel) palette.primaryActionBg else palette.surface1,
                        focusedBg = palette.primaryActionBg,
                        modifier = Modifier
                            .widthIn(min = 148.dp, max = 236.dp)
                            .onFocusChanged { cardFocused = it.isFocused },
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            val titleColor = if (brightCard) palette.primaryActionOn else palette.textPrimary
                            val subColor = if (brightCard) palette.primaryActionOn.copy(alpha = 0.78f) else palette.textSecondary
                            Text(
                                text = item.sourceName,
                                color = titleColor,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = if (item.remarks.isNotBlank()) "${item.title} ${item.remarks}" else item.title
                            Text(
                                text = sub,
                                color = subColor,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        if (loadingRoads) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Text("正在获取播放线路与选集", color = palette.textSecondary, fontSize = 16.sp)
            }
        }

        // 多线路切换 + 大屏 5 列显式焦点链选集网格（杜绝末行残缺集数不可达）
        if (roads.isNotEmpty() && selectedItem != null) {
            val activeRoad = roads.getOrNull(selectedRoadIdx) ?: roads.first()
            val episodeRows = remember(activeRoad.name, activeRoad.episodes) {
                activeRoad.episodes.chunked(5)
            }
            val roadAndEpChain = rememberTvVerticalFocusChain(
                buildList {
                    if (roads.size > 1) add("roads" to roads.size)
                    episodeRows.forEachIndexed { rIdx, rEps ->
                        add("ep_row_$rIdx" to rEps.size)
                    }
                },
            )
            if (roads.size > 1) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    roads.forEachIndexed { idx, road ->
                        TvActionPill(
                            onClick = {
                                selectedRoadIdx = idx
                                persistCache(nextRoadIdx = idx)
                            },
                            selected = idx == selectedRoadIdx,
                            horizontalPadding = 16.dp,
                            verticalPadding = 9.dp,
                            modifier = roadAndEpChain.itemModifier("roads", idx, blockLeftEdge = true),
                        ) { _, fg ->
                            Text(
                                text = road.name,
                                color = fg,
                                fontSize = 15.sp,
                                fontWeight = if (idx == selectedRoadIdx) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                episodeRows.forEachIndexed { rowIdx, rowEps ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowEps.forEachIndexed { colIdx, ep ->
                            val epIdx = rowIdx * 5 + colIdx
                            val resolving = resolvingEpUrl == ep.url
                            val highlighted = lastPlayedEpUrl == ep.url
                            TvActionPill(
                                onClick = {
                                    val sel = selectedItem ?: return@TvActionPill
                                    playEpisode(sel, activeRoad, epIdx)
                                },
                                enabled = !resolving,
                                selected = highlighted,
                                horizontalPadding = 16.dp,
                                verticalPadding = 11.dp,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 116.dp)
                                    .then(
                                        roadAndEpChain.itemModifier(
                                            rowKey = "ep_row_$rowIdx",
                                            itemIndex = colIdx,
                                            blockLeftEdge = true,
                                        ),
                                    ),
                            ) { _, fg ->
                                if (resolving) {
                                    CircularProgressIndicator(color = fg, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                } else {
                                    TvAnimatedIcon(Icons.Rounded.PlayArrow, null, tint = fg, modifier = Modifier.size(17.dp))
                                    Text(
                                        text = ep.name,
                                        color = fg,
                                        fontSize = 15.sp,
                                        fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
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
