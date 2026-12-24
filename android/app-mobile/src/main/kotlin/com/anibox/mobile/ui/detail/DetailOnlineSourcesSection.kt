package com.anibox.mobile.ui.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.network.TvboxEpisode
import com.anibox.core.network.TvboxRoad
import com.anibox.core.network.TvboxSearchItem
import com.anibox.core.network.TvboxSourceSearchGroup
import com.anibox.core.network.TvboxVodSource
import com.anibox.mobile.tvbox.MobileTvboxEngine
import com.anibox.mobile.tvbox.OnlinePlayContext
import com.anibox.mobile.tvbox.OnlineSourceSessionCache
import com.anibox.mobile.tvbox.OnlineWorkCacheEntry
import com.anibox.mobile.ui.profile.TvboxSourceStore
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.GlasmioMotion
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 在线源快速播放句柄：供详情页顶部主按钮在无本地资源时直接联动「在线播放」。
 */
data class OnlineQuickPlayState(
    val searching: Boolean = false,
    val label: String = "",
    val playAction: (() -> Unit)? = null,
)

/**
 * 详情页「在线源」面板（对齐桌面端 DetailView + WebrsPanel）：
 * - 无本地资源时自动并发搜索全部启用的 TVBox 点播源（JSON / XML / T4），并自动选中首个命中源展开选集；
 * - 同步把首集快捷播放能力上报给详情页主按钮，实现无资源剧集一键在线播放；
 * - 支持切换来源、切换播放线路、点击选集解析并直达全屏播放器。
 */
@Composable
fun DetailOnlineSourcesSection(
    workTitle: String,
    autoSearch: Boolean,
    onPlayDirect: (PlaybackRequest, OnlinePlayContext) -> Unit,
    onQuickPlayStateChange: (OnlineQuickPlayState) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember(context) { MobileTvboxEngine.get(context) }
    val tvboxState by TvboxSourceStore.observe(context).collectAsState()

    val enabledSources = remember(tvboxState.vodSources) {
        tvboxState.vodSources.filter { it.enabled }
    }
    if (!tvboxState.panelEnabled || enabledSources.isEmpty() || workTitle.isBlank()) {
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
                engine.fetchRoads(src, item.vodId).fold(
                    onSuccess = { loaded ->
                        if (loaded.isNotEmpty()) {
                            loadedOk = true
                            roads = loaded
                            persistCache(nextSelected = item, nextRoads = loaded, nextRoadIdx = 0)
                        } else if (!isAuto) {
                            statusError = "未解析到有效选集"
                        }
                    },
                    onFailure = {
                        if (!isAuto) {
                            statusError = it.message ?: "获取选集失败"
                        }
                    },
                )
            } finally {
                loadingRoads = false
            }
            // 自动展开首个命中源失败时，顺延尝试下一个尚未试过的已命中源，避免顶部主按钮卡死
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
        val src: TvboxVodSource = enabledSources.firstOrNull { it.id == sel.sourceId } ?: return
        // 点击播放时中止后台尚未返回的慢源，优先把网络与 CPU 留给播放器
        searchJob?.cancel()
        searching = false
        resolvingEpUrl = ep.url
        statusError = ""
        scope.launch {
            engine.resolvePlayUrl(src, ep.url).fold(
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
                    statusError = err.message ?: "解析播放地址失败"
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
                engine.searchStream(enabledSources, workTitle).collect { g ->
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
                        // 首中即现：收到命中源且当前尚未成功展开任何线路时，立刻自动展开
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
        // 已有缓存直接复用，不再重复发起网络搜索（退出播放返回秒开）
        if (autoSearch && !hasSearched && enabledSources.isNotEmpty()) {
            triggerSearch()
        }
    }

    // 同步顶部主按钮的快捷在线播放状态（首中展开后即使后台仍在搜其余源也立即点亮可播）
    LaunchedEffect(searching, loadingRoads, selectedItem, roads, selectedRoadIdx, lastPlayedEpUrl) {
        val sel = selectedItem
        val road = roads.getOrNull(selectedRoadIdx) ?: roads.firstOrNull()
        val targetIdx = if (road != null && !lastPlayedEpUrl.isNullOrBlank()) {
            road.episodes.indexOfFirst { it.url == lastPlayedEpUrl }.takeIf { it >= 0 } ?: 0
        } else {
            0
        }
        val targetEp = road?.episodes?.getOrNull(targetIdx)
        val state = when {
            sel != null && road != null && targetEp != null -> OnlineQuickPlayState(
                searching = false,
                label = "在线播放 ${targetEp.name}",
                playAction = { playEpisode(sel, road, targetIdx) },
            )
            searching || loadingRoads -> OnlineQuickPlayState(searching = true, label = "正在搜索在线源…")
            else -> OnlineQuickPlayState(
                searching = false,
                label = "搜索在线源",
                playAction = { triggerSearch() },
            )
        }
        onQuickPlayStateChange(state)
    }

    val hitItems = remember(groups) {
        groups.flatMap { it.items }
    }

    val cardBg = if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(cardBg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 顶栏：在线源标题 + 搜源/刷新按钮
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Public,
                    contentDescription = null,
                    tint = palette.text0,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "在线源",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                )
                Text(
                    text = when {
                        searching && hitItems.isNotEmpty() -> "已命中 ${hitItems.size} 条 ($completedCount/${enabledSources.size})"
                        searching -> "已搜 $completedCount/${enabledSources.size}"
                        else -> "${enabledSources.size} 个源"
                    },
                    fontSize = 12.sp,
                    color = palette.text2,
                )
            }

            Row(
                modifier = Modifier
                    .glasmioPressScale(0.95f)
                    .clip(CircleShape)
                    .background(if (palette.isDark) Color.White.copy(alpha = 0.10f) else Color.White)
                    .clickable {
                        if (searching) {
                            searchJob?.cancel()
                            searching = false
                        } else {
                            triggerSearch()
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (searching) {
                    CircularProgressIndicator(
                        strokeWidth = 1.6.dp,
                        color = palette.text0,
                        modifier = Modifier.size(13.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = palette.text0,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = when {
                        searching -> "停止"
                        hasSearched -> "重新搜索"
                        else -> "搜索资源"
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text0,
                )
            }
        }

        if (statusError.isNotBlank()) {
            Text(
                text = statusError,
                fontSize = 12.sp,
                color = Color(0xFFE5484D),
            )
        }

        if (hasSearched && !searching && hitItems.isEmpty()) {
            val diagSuffix = buildList {
                if (timeoutCount > 0) add("超时 $timeoutCount")
                if (failedCount > 0) add("失败 $failedCount")
            }.joinToString(" / ")
            val emptyHint = if (diagSuffix.isNotBlank()) {
                "未在当前启用的在线源中找到「$workTitle」（$diagSuffix）"
            } else {
                "未在当前启用的在线源中找到「$workTitle」"
            }
            Text(
                text = emptyHint,
                fontSize = 12.sp,
                color = palette.text2,
            )
        }

        // 命中条目横向胶囊列表
        if (hitItems.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                hitItems.take(24).forEach { item ->
                    val isSel = selectedItem?.sourceId == item.sourceId && selectedItem?.vodId == item.vodId
                    val bg by animateColorAsState(
                        targetValue = if (isSel) palette.primary else if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.White,
                        animationSpec = tween(180),
                        label = "onlineHitBg",
                    )
                    val fg by animateColorAsState(
                        targetValue = if (isSel) palette.primaryOn else palette.text0,
                        animationSpec = tween(180),
                        label = "onlineHitFg",
                    )
                    val subFg by animateColorAsState(
                        targetValue = if (isSel) palette.primaryOn.copy(alpha = 0.78f) else palette.text2,
                        animationSpec = tween(180),
                        label = "onlineHitSubFg",
                    )
                    Column(
                        modifier = Modifier
                            .widthIn(max = 168.dp)
                            .glasmioPressScale(0.96f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(bg)
                            .clickable { loadItemRoads(item) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = item.sourceName,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val note = if (item.remarks.isNotBlank()) "${item.title} ${item.remarks}" else item.title
                        Text(
                            text = note,
                            fontSize = 11.sp,
                            color = subFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 加载选集状态
        if (loadingRoads) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = palette.text0,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "正在获取播放线路与选集…",
                    fontSize = 12.sp,
                    color = palette.text2,
                )
            }
        }

        // 线路切换 + 选集网格
        if (roads.isNotEmpty() && selectedItem != null) {
            val activeRoad = roads.getOrNull(selectedRoadIdx) ?: roads.first()
            if (roads.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    roads.forEachIndexed { idx, road ->
                        val on = idx == selectedRoadIdx
                        val bg by animateColorAsState(
                            targetValue = if (on) palette.primary else if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.White,
                            animationSpec = tween(180),
                            label = "roadBg_$idx",
                        )
                        val fg by animateColorAsState(
                            targetValue = if (on) palette.primaryOn else palette.text1,
                            animationSpec = tween(180),
                            label = "roadFg_$idx",
                        )
                        Box(
                            modifier = Modifier
                                .glasmioPressScale(0.95f)
                                .clip(CircleShape)
                                .background(bg)
                                .clickable {
                                    selectedRoadIdx = idx
                                    persistCache(nextRoadIdx = idx)
                                }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = road.name,
                                fontSize = 12.sp,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                color = fg,
                            )
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = activeRoad,
                transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                label = "onlineRoadEpisodes",
            ) { road ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    road.episodes.withIndex().toList().chunked(4).forEach { rowEps ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowEps.forEach { (epIdx, ep) ->
                                OnlineEpisodeChip(
                                    episode = ep,
                                    resolving = resolvingEpUrl == ep.url,
                                    highlighted = lastPlayedEpUrl == ep.url,
                                    onClick = {
                                        val sel = selectedItem ?: return@OnlineEpisodeChip
                                        playEpisode(sel, road, epIdx)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(4 - rowEps.size) { Spacer(modifier = Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnlineEpisodeChip(
    episode: TvboxEpisode,
    resolving: Boolean,
    highlighted: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val chipBg = when {
        highlighted -> palette.primary
        palette.isDark -> Color.White.copy(alpha = 0.09f)
        else -> Color.White
    }
    val chipFg = if (highlighted) palette.primaryOn else palette.text0
    Box(
        modifier = modifier
            .height(36.dp)
            .glasmioPressScale(0.95f)
            .clip(RoundedCornerShape(10.dp))
            .background(chipBg)
            .clickable(enabled = !resolving, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (resolving) {
            CircularProgressIndicator(
                strokeWidth = 1.6.dp,
                color = chipFg,
                modifier = Modifier.size(14.dp),
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = if (highlighted) chipFg else palette.text1,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = episode.name,
                    fontSize = 12.sp,
                    fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal,
                    color = chipFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
