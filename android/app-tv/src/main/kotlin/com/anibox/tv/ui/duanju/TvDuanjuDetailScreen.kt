package com.anibox.tv.ui.duanju

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvDuanjuEpisode
import com.anibox.tv.data.TvDuanjuItem
import com.anibox.tv.data.TvDuanjuPlaySession
import com.anibox.tv.data.TvDuanjuSeasonLink
import com.anibox.tv.data.formatTvDuanjuClock
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.launch

/**
 * TV 端大屏短剧详情与选集页：
 * - 上方 Hero：2:3 竖版大海报 + 作品标题 / 集数 / 评分 / 标签 / 简介 + 续播 / 从头播放 / 收藏操作栏；
 * - 多季关联切换（当存在上下部/续集时显示）；
 * - 下方 30 集分组药丸 + 清晰大按钮选集网格（每行 6 集，按钮完整无省略号），全程适配遥控器安全上下滚屏。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun TvDuanjuDetailScreen(
    initialDrama: TvDuanjuItem,
    onBack: () -> Unit,
    onPlaySession: (TvDuanjuPlaySession) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val nasPrefs by container.prefStore.nasIptvPrefs.collectAsState()
    val favs by container.duanjuRepository.favorites.collectAsState()
    val recents by container.duanjuRepository.recents.collectAsState()

    var activeDrama by remember(initialDrama.seriesId) { mutableStateOf(initialDrama) }
    var meta by remember(activeDrama.seriesId) { mutableStateOf(activeDrama) }
    var episodes by remember(activeDrama.seriesId) { mutableStateOf<List<TvDuanjuEpisode>>(emptyList()) }
    var seasons by remember(activeDrama.seriesId) { mutableStateOf<List<TvDuanjuSeasonLink>>(emptyList()) }
    var loading by remember(activeDrama.seriesId) { mutableStateOf(true) }
    var errorMsg by remember(activeDrama.seriesId) { mutableStateOf<String?>(null) }
    var groupIdx by remember(activeDrama.seriesId) { mutableIntStateOf(0) }
    var reloadTick by remember { mutableIntStateOf(0) }

    val primaryPlayFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()

    val favored = remember(favs, meta.seriesId) { favs.any { it.seriesId == meta.seriesId } }
    val recentRecord = remember(recents, meta.seriesId) { recents.firstOrNull { it.seriesId == meta.seriesId } }
    val lastEpIndex = recentRecord?.lastEpIndex ?: meta.lastEpIndex
    val lastPosSec = recentRecord?.lastPositionSec ?: meta.lastPositionSec
    val lastDurSec = recentRecord?.lastDurationSec ?: meta.lastDurationSec

    LaunchedEffect(activeDrama.seriesId, reloadTick) {
        loading = true
        errorMsg = null
        container.duanjuRepository.fetchDetail(nasPrefs, activeDrama).fold(
            onSuccess = { detail ->
                meta = detail.drama
                episodes = detail.episodes
                val recIdx = recentRecord?.lastEpIndex ?: detail.drama.lastEpIndex
                if (recIdx != null && recIdx in detail.episodes.indices) {
                    groupIdx = recIdx / 30
                }
                seasons = container.duanjuRepository.fetchSeasons(
                    config = nasPrefs,
                    seriesId = detail.drama.seriesId,
                    title = detail.drama.title,
                    copyright = detail.drama.copyright,
                )
            },
            onFailure = { e ->
                errorMsg = e.message.orEmpty().ifBlank { "加载短剧选集失败" }
            },
        )
        loading = false
    }

    LaunchedEffect(loading) {
        if (!loading) {
            runCatching { primaryPlayFocus.requestFocus() }
        }
    }

    val groups = remember(episodes) {
        episodes.chunked(30).mapIndexed { i, chunk ->
            val start = i * 30
            val firstNo = chunk.firstOrNull()?.index ?: (start + 1)
            val lastNo = chunk.lastOrNull()?.index ?: (start + chunk.size)
            Triple("第 $firstNo-$lastNo 集", start, chunk)
        }
    }
    val hasResumeEp = lastEpIndex != null && lastEpIndex in episodes.indices
    val resumeIdx = if (hasResumeEp) lastEpIndex!! else 0
    val resumeStartSec = if (hasResumeEp && lastPosSec > 3.0 && (lastDurSec <= 0.0 || lastPosSec < lastDurSec - 5.0)) {
        lastPosSec
    } else {
        0.0
    }

    fun launchEpisode(idx: Int, startSec: Double) {
        if (episodes.isEmpty()) return
        val safeIdx = idx.coerceIn(0, episodes.lastIndex)
        val ep = episodes[safeIdx]
        container.duanjuRepository.recordRecent(
            drama = meta,
            epIndex = safeIdx,
            epTitle = ep.title,
            positionSec = startSec,
            durationSec = recentRecord?.lastDurationSec ?: 0.0,
        )
        onPlaySession(
            TvDuanjuPlaySession(
                seriesId = meta.seriesId,
                seriesTitle = meta.title,
                coverUrl = meta.coverUrl,
                episodes = episodes,
                initialIndex = safeIdx,
                startPositionSec = startSec,
            ),
        )
    }

    val bringSpec = rememberTvVerticalBringIntoViewSpec(topMargin = 56.dp, bottomMargin = 112.dp)

    Box(modifier = modifier.fillMaxSize()) {
        // 柔和深色氛围渐变底
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0xFF1F232C),
                        0.45f to Color(0xFF171A21),
                        1f to Color(0xFF12151B),
                    ),
                ),
        )

        CompositionLocalProvider(LocalBringIntoViewSpec provides bringSpec) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(
                    start = TvMetrics.OverscanHorizontal,
                    end = TvMetrics.OverscanHorizontal,
                    top = 34.dp,
                    bottom = 112.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(24.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .tvDpadEdgeScroll(listState)
                    .tvVerticalFadingEdge(
                        listState = listState,
                        topFadeHeight = 20.dp,
                        bottomFadeHeight = 56.dp,
                    ),
            ) {
                item(key = "duanju_detail_back") {
                    TvActionPill(
                        onClick = onBack,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                        modifier = Modifier.onFocusChanged { st ->
                            if (st.isFocused) {
                                scope.launch { listState.animateScrollToItem(0) }
                            }
                        },
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = fg, modifier = Modifier.size(19.dp))
                        Text("返回短剧", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                }

                item(key = "duanju_detail_hero") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(32.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(204.dp)
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(TvMetrics.RadiusLg))
                                .background(palette.surface2),
                        ) {
                            TvPosterImage(
                                repository = container.mediaRepository,
                                session = null,
                                path = meta.coverUrl.takeIf { it.isNotBlank() },
                                width = 480,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                text = meta.title.ifBlank { "未命名短剧" },
                                color = palette.textPrimary,
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )

                            val metaPieces = buildList {
                                if (episodes.isNotEmpty()) add("全 ${episodes.size} 集")
                                else if (meta.episodeCount > 0) add("全 ${meta.episodeCount} 集")
                                if (meta.score.isNotBlank()) add("${meta.score} 分")
                                if (meta.status.isNotBlank()) add(meta.status)
                                addAll(meta.tags.take(4))
                            }
                            if (metaPieces.isNotEmpty()) {
                                Text(
                                    text = metaPieces.joinToString("   "),
                                    color = palette.textSecondary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }

                            if (meta.intro.isNotBlank()) {
                                Text(
                                    text = meta.intro,
                                    color = palette.textSecondary.copy(alpha = 0.92f),
                                    fontSize = 16.sp,
                                    lineHeight = 25.sp,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Spacer(modifier = Modifier.height(4.dp))

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.focusGroup(),
                            ) {
                                val ctaLabel = when {
                                    hasResumeEp && resumeStartSec > 3.0 ->
                                        "续播 第 ${episodes[resumeIdx].index} 集  ${formatTvDuanjuClock(resumeStartSec)}"
                                    hasResumeEp ->
                                        "续播 第 ${episodes[resumeIdx].index} 集"
                                    else -> "立即播放"
                                }
                                TvActionPill(
                                    onClick = { launchEpisode(resumeIdx, resumeStartSec) },
                                    primary = true,
                                    horizontalPadding = 26.dp,
                                    verticalPadding = 13.dp,
                                    modifier = Modifier
                                        .focusRequester(primaryPlayFocus)
                                        .onFocusChanged { st ->
                                            if (st.isFocused) {
                                                scope.launch { listState.animateScrollToItem(0) }
                                            }
                                        },
                                ) { _, fg ->
                                    TvAnimatedIcon(Icons.Rounded.PlayArrow, null, tint = fg, modifier = Modifier.size(22.dp))
                                    Text(ctaLabel, color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                }

                                if (hasResumeEp) {
                                    TvActionPill(
                                        onClick = { launchEpisode(0, 0.0) },
                                        horizontalPadding = 20.dp,
                                        verticalPadding = 13.dp,
                                    ) { _, fg ->
                                        TvAnimatedIcon(Icons.Rounded.Replay, null, tint = fg, modifier = Modifier.size(20.dp))
                                        Text("从第 1 集播放", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                    }
                                }

                                TvActionPill(
                                    onClick = {
                                        val added = container.duanjuRepository.toggleFavorite(meta)
                                        TvToastBus.show(if (added) "已收藏《${meta.title}》" else "已取消收藏")
                                    },
                                    selected = favored,
                                    horizontalPadding = 20.dp,
                                    verticalPadding = 13.dp,
                                ) { _, fg ->
                                    TvAnimatedIcon(
                                        imageVector = if (favored) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                        contentDescription = "收藏",
                                        tint = if (favored) Color(0xFFFFD60A) else fg,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = if (favored) "已收藏" else "收藏",
                                        color = fg,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                }

                if (seasons.isNotEmpty()) {
                    item(key = "duanju_detail_seasons") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                text = "关联剧集",
                                color = palette.textPrimary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .focusRestorer()
                                    .focusGroup(),
                            ) {
                                items(seasons, key = { it.seriesId }) { s ->
                                    TvActionPill(
                                        onClick = {
                                            activeDrama = TvDuanjuItem(
                                                seriesId = s.seriesId,
                                                title = s.title,
                                                coverUrl = s.coverUrl,
                                                episodeCount = s.episodeCount,
                                                copyright = s.copyright,
                                            )
                                        },
                                        horizontalPadding = 18.dp,
                                        verticalPadding = 10.dp,
                                    ) { _, fg ->
                                        Text(
                                            text = if (s.episodeCount > 0) "${s.title}（${s.episodeCount} 集）" else s.title,
                                            color = fg,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "duanju_detail_episodes_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (episodes.isNotEmpty()) "选集播放（共 ${episodes.size} 集）" else "选集播放",
                            color = palette.textPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                when {
                    loading -> item(key = "duanju_ep_loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                        }
                    }

                    errorMsg != null -> item(key = "duanju_ep_err") {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(errorMsg.orEmpty(), color = palette.danger, fontSize = 17.sp)
                            TvActionPill(
                                onClick = { reloadTick++ },
                                primary = true,
                            ) { _, fg ->
                                TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(19.dp))
                                Text("重新加载", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    episodes.isEmpty() -> item(key = "duanju_ep_empty") {
                        Text("暂无可播放剧集", color = palette.textSecondary, fontSize = 17.sp)
                    }

                    else -> {
                        if (groups.size > 1) {
                            item(key = "duanju_ep_groups") {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier
                                        .focusRestorer()
                                        .focusGroup(),
                                ) {
                                    items(groups.indices.toList(), key = { "grp_$it" }) { i ->
                                        TvActionPill(
                                            onClick = { groupIdx = i },
                                            selected = i == groupIdx,
                                            horizontalPadding = 18.dp,
                                            verticalPadding = 10.dp,
                                        ) { _, fg ->
                                            Text(
                                                text = groups[i].first,
                                                color = fg,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        val curGroup = groups.getOrNull(groupIdx) ?: groups.first()
                        val epRows = curGroup.third.chunked(6)
                        items(epRows.size, key = { r -> "ep_row_${groupIdx}_$r" }) { rowIndex ->
                            val rowEps = epRows[rowIndex]
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                rowEps.forEachIndexed { colIndex, ep ->
                                    val globalIdx = curGroup.second + rowIndex * 6 + colIndex
                                    val isCurrent = globalIdx == lastEpIndex
                                    val startPos = if (isCurrent) resumeStartSec else 0.0
                                    TvFocusCard(
                                        onClick = { launchEpisode(globalIdx, startPos) },
                                        shape = RoundedCornerShape(TvMetrics.RadiusMd),
                                        focusedScale = 1.05f,
                                        unfocusedBg = if (isCurrent) palette.accent.copy(alpha = 0.28f) else palette.surface1,
                                        focusedBg = palette.primaryActionBg,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(54.dp),
                                    ) { focused ->
                                        Box(
                                            modifier = Modifier.fillMaxSize(),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "第 ${ep.index} 集",
                                                color = if (focused) palette.primaryActionOn else palette.textPrimary,
                                                fontSize = 16.sp,
                                                fontWeight = if (isCurrent || focused) FontWeight.SemiBold else FontWeight.Medium,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                repeat(6 - rowEps.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
