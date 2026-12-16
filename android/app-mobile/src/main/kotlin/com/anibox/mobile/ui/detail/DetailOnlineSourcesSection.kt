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
import com.anibox.mobile.tvbox.MobileTvboxEngine
import com.anibox.mobile.ui.profile.TvboxSourceStore
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.GlasmioMotion
import com.anibox.mobile.ui.theme.glasmioPressScale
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
    onPlayDirect: (PlaybackRequest) -> Unit,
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

    var searching by remember(workTitle) { mutableStateOf(false) }
    var hasSearched by remember(workTitle) { mutableStateOf(false) }
    var groups by remember(workTitle) { mutableStateOf<List<TvboxSourceSearchGroup>>(emptyList()) }

    var selectedItem by remember(workTitle) { mutableStateOf<TvboxSearchItem?>(null) }
    var loadingRoads by remember(workTitle) { mutableStateOf(false) }
    var roads by remember(workTitle) { mutableStateOf<List<TvboxRoad>>(emptyList()) }
    var selectedRoadIdx by remember(workTitle) { mutableIntStateOf(0) }
    var resolvingEpUrl by remember(workTitle) { mutableStateOf<String?>(null) }
    var statusError by remember(workTitle) { mutableStateOf("") }

    fun loadItemRoads(item: TvboxSearchItem) {
        val src = enabledSources.firstOrNull { it.id == item.sourceId } ?: return
        selectedItem = item
        loadingRoads = true
        roads = emptyList()
        selectedRoadIdx = 0
        statusError = ""
        scope.launch {
            engine.fetchRoads(src, item.vodId).fold(
                onSuccess = { roads = it },
                onFailure = { statusError = it.message ?: "获取选集失败" },
            )
            loadingRoads = false
        }
    }

    fun playEpisode(sel: TvboxSearchItem, ep: TvboxEpisode) {
        val src = enabledSources.firstOrNull { it.id == sel.sourceId } ?: return
        resolvingEpUrl = ep.url
        statusError = ""
        scope.launch {
            engine.resolvePlayUrl(src, ep.url).fold(
                onSuccess = { play ->
                    onPlayDirect(
                        PlaybackRequest(
                            url = play.url,
                            title = "${sel.title} - ${ep.name}",
                            userAgent = play.userAgent.takeIf { it.isNotBlank() },
                            referer = play.referer.takeIf { it.isNotBlank() },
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
        if (searching) return
        searching = true
        hasSearched = true
        statusError = ""
        selectedItem = null
        roads = emptyList()
        scope.launch {
            val res = engine.searchMulti(enabledSources, workTitle)
            groups = res
            searching = false
            // 无本地资源自动搜源时，自动展开第一个命中结果的线路与选集，打开详情页即可选集播放
            val firstHit = res.firstNotNullOfOrNull { it.items.firstOrNull() }
            if (autoSearch && firstHit != null) {
                loadItemRoads(firstHit)
            }
        }
    }

    LaunchedEffect(workTitle, autoSearch, enabledSources.size) {
        if (autoSearch && !hasSearched && enabledSources.isNotEmpty()) {
            triggerSearch()
        }
    }

    // 同步顶部主按钮的快捷在线播放状态
    LaunchedEffect(searching, loadingRoads, selectedItem, roads, selectedRoadIdx) {
        val sel = selectedItem
        val firstEp = roads.getOrNull(selectedRoadIdx)?.episodes?.firstOrNull()
            ?: roads.firstOrNull()?.episodes?.firstOrNull()
        val state = when {
            searching || loadingRoads -> OnlineQuickPlayState(searching = true, label = "正在搜索在线源…")
            sel != null && firstEp != null -> OnlineQuickPlayState(
                searching = false,
                label = "在线播放 ${firstEp.name}",
                playAction = { playEpisode(sel, firstEp) },
            )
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
                    text = "${enabledSources.size} 个源",
                    fontSize = 12.sp,
                    color = palette.text2,
                )
            }

            Row(
                modifier = Modifier
                    .glasmioPressScale(0.95f)
                    .clip(CircleShape)
                    .background(if (palette.isDark) Color.White.copy(alpha = 0.10f) else Color.White)
                    .clickable(enabled = !searching) { triggerSearch() }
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
                        searching -> "搜索中"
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
            Text(
                text = "未在当前启用的在线源中找到「$workTitle」",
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
                        val note = item.remarks.ifBlank { item.title }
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
                                .clickable { selectedRoadIdx = idx }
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
                    road.episodes.chunked(4).forEach { rowEps ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowEps.forEach { ep ->
                                OnlineEpisodeChip(
                                    episode = ep,
                                    resolving = resolvingEpUrl == ep.url,
                                    onClick = {
                                        val sel = selectedItem ?: return@OnlineEpisodeChip
                                        playEpisode(sel, ep)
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
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = modifier
            .height(36.dp)
            .glasmioPressScale(0.95f)
            .clip(RoundedCornerShape(10.dp))
            .background(if (palette.isDark) Color.White.copy(alpha = 0.09f) else Color.White)
            .clickable(enabled = !resolving, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (resolving) {
            CircularProgressIndicator(
                strokeWidth = 1.6.dp,
                color = palette.text0,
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
                    tint = palette.text1,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = episode.name,
                    fontSize = 12.sp,
                    color = palette.text0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
