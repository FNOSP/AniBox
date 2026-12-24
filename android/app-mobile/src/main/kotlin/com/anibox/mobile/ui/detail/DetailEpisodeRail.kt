package com.anibox.mobile.ui.detail

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnSeason
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace

/**
 * 详情页选季 + 横滑选集组件：
 * - 左侧选季下拉触发器（多季弹出底部抽屉，单季简洁显示）；
 * - 右侧「全部 N 集」入口（点击弹出全集网格抽屉）；
 * - 主体横向 16:9 剧照卡片流，紧凑不霸屏，让下方扩展 Tab 立即露出。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DetailEpisodeRail(
    seasons: List<FnSeason>,
    selectedSeason: FnSeason?,
    episodes: List<FnEpisode>,
    loadingEpisodes: Boolean,
    repository: FnMediaRepository,
    session: FnSession,
    onSelectSeason: (FnSeason) -> Unit,
    onPlayEpisode: (FnEpisode) -> Unit,
    onEpisodeMoreClick: ((FnEpisode) -> Unit)? = null,
    onBatchCacheClick: (() -> Unit)? = null,
) {
    val palette = AniBoxColors.palette
    var showSeasonSheet by remember { mutableStateOf(false) }
    var showAllEpisodesSheet by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AniBoxSpace.lg),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val hasMultiSeasons = seasons.size > 1
            val seasonTitle = selectedSeason?.title ?: "选集"
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(AniBoxRadius.sm))
                    .then(
                        if (hasMultiSeasons) {
                            Modifier
                                .background(if (palette.isDark) Color.White.copy(0.10f) else Color.Black.copy(0.05f))
                                .clickable { showSeasonSheet = true }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        } else {
                            Modifier
                        }
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = seasonTitle,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                if (hasMultiSeasons) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "切换季",
                        tint = palette.text1,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (episodes.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onBatchCacheClick != null) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(AniBoxRadius.sm))
                                .background(if (palette.isDark) Color.White.copy(0.08f) else Color.Black.copy(0.05f))
                                .clickable(onClick = onBatchCacheClick)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = "缓存剧集",
                                tint = palette.text1,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "缓存",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text1,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { showAllEpisodesSheet = true },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "全部 ${episodes.size} 集",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text1,
                        )
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "全部集数",
                            tint = palette.text1,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }

        if (loadingEpisodes) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(124.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    color = palette.primary,
                    strokeWidth = 2.dp,
                )
            }
        } else {
            val effectiveEpisodes = episodes.map { ep ->
                val progOv = com.anibox.mobile.ui.components.MediaActionStateBus.progressOverrides[ep.guid]
                val watchedOv = com.anibox.mobile.ui.components.MediaActionStateBus.watchedOverrides[ep.guid]
                if (progOv == null && watchedOv == null) {
                    ep
                } else {
                    ep.copy(
                        watchedSec = progOv?.watchedSec ?: ep.watchedSec,
                        durationSec = progOv?.durationSec ?: ep.durationSec,
                        watched = watchedOv ?: ep.watched,
                    )
                }
            }
            val resumeGuid = remember(effectiveEpisodes) {
                val hasHistory = effectiveEpisodes.any { it.watched || it.watchedSec > 5.0 }
                effectiveEpisodes.lastOrNull { it.watchedSec > 5.0 && !it.watched }?.guid
                    ?: if (hasHistory) effectiveEpisodes.firstOrNull { !it.watched }?.guid else null
            }
            val listState = rememberLazyListState()
            var lastAutoScrollKey by remember { mutableStateOf<String?>(null) }

            LaunchedEffect(selectedSeason?.guid, effectiveEpisodes.size, resumeGuid) {
                if (effectiveEpisodes.isEmpty()) return@LaunchedEffect
                val scrollKey = "${selectedSeason?.guid}:$resumeGuid"
                if (scrollKey == lastAutoScrollKey) return@LaunchedEffect
                lastAutoScrollKey = scrollKey
                val targetIndex = if (resumeGuid != null) {
                    effectiveEpisodes.indexOfFirst { it.guid == resumeGuid }.coerceAtLeast(0)
                } else {
                    0
                }
                listState.scrollToItem(targetIndex)
            }

            LazyRow(
                state = listState,
                contentPadding = PaddingValues(horizontal = AniBoxSpace.lg),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(effectiveEpisodes, key = { it.guid }) { ep ->
                    val isResume = ep.guid == resumeGuid
                    val heading = formatEpisodeHeading(ep)
                    val overview = ep.overview.replace("\n", " ").trim()
                    val durationMin = (ep.durationSec / 60.0).toInt()

                    Column(
                        modifier = Modifier
                            .width(224.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                when {
                                    isResume -> palette.primary.copy(alpha = if (palette.isDark) 0.20f else 0.14f)
                                    palette.isDark -> Color.White.copy(alpha = 0.06f)
                                    else -> Color.White.copy(alpha = 0.56f)
                                }
                            )
                            .combinedClickable(
                                onClick = { onPlayEpisode(ep) },
                                onLongClick = onEpisodeMoreClick?.let { cb -> { cb(ep) } },
                            ),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f),
                        ) {
                            FnPosterImage(
                                repository = repository,
                                session = session,
                                path = ep.stillPath,
                                width = 560,
                                modifier = Modifier.fillMaxSize(),
                            )
                            val epWatched = com.anibox.mobile.ui.components.MediaActionStateBus.watchedOverrides[ep.guid] ?: ep.watched
                            if (epWatched) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(7.dp)
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color(0x99000000)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "已看完",
                                        tint = Color.White,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                            if (onEpisodeMoreClick != null) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(2.dp)
                                        .size(28.dp)
                                        .clickable { onEpisodeMoreClick(ep) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreHoriz,
                                        contentDescription = "更多操作",
                                        tint = Color.White.copy(alpha = 0.72f),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            if (ep.progress > 0f) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .background(Color.White.copy(0.24f)),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .fillMaxWidth(ep.progress)
                                            .background(palette.primary),
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 11.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = heading,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isResume) palette.primary else palette.text0,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 6.dp),
                                )
                                if (durationMin > 0) {
                                    Text(
                                        text = "${durationMin}m",
                                        fontSize = 11.sp,
                                        color = palette.text2,
                                    )
                                }
                            }
                            Text(
                                text = overview.ifBlank { "暂无单集简介" },
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = if (overview.isNotBlank()) palette.text1 else palette.text3,
                                minLines = 2,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    // 选季底部抽屉
    if (showSeasonSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSeasonSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.bg1,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AniBoxSpace.lg)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "选择季度",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                seasons.forEach { season ->
                    val selected = season.guid == selectedSeason?.guid
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(AniBoxRadius.md))
                            .background(if (selected) palette.bg2 else Color.Transparent)
                            .clickable {
                                onSelectSeason(season)
                                showSeasonSheet = false
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = season.title,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = palette.text0,
                            )
                            if (season.episodeCount > 0) {
                                Text(
                                    text = "共 ${season.episodeCount} 集",
                                    fontSize = 12.sp,
                                    color = palette.text2,
                                )
                            }
                        }
                        if (selected) {
                            Icon(Icons.Rounded.Check, null, tint = palette.primary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }

    // 全集数字编号快速跳集抽屉
    if (showAllEpisodesSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAllEpisodesSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.bg1,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AniBoxSpace.lg)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "${selectedSeason?.title ?: "选集"}（共 ${episodes.size} 集）",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                LazyVerticalGrid(
                    columns = GridCells.Fixed(5),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(episodes, key = { it.guid }) { rawEp ->
                        val progOv = com.anibox.mobile.ui.components.MediaActionStateBus.progressOverrides[rawEp.guid]
                        val watchedOv = com.anibox.mobile.ui.components.MediaActionStateBus.watchedOverrides[rawEp.guid]
                        val ep = if (progOv == null && watchedOv == null) {
                            rawEp
                        } else {
                            rawEp.copy(
                                watchedSec = progOv?.watchedSec ?: rawEp.watchedSec,
                                durationSec = progOv?.durationSec ?: rawEp.durationSec,
                                watched = watchedOv ?: rawEp.watched,
                            )
                        }
                        val activeBg = when {
                            ep.watchedSec > 5.0 && !ep.watched -> palette.primary.copy(alpha = 0.22f)
                            ep.watched -> palette.bg2.copy(alpha = 0.65f)
                            else -> palette.bg2
                        }
                        Box(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(activeBg)
                                .clickable {
                                    showAllEpisodesSheet = false
                                    onPlayEpisode(ep)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = ep.episodeNumber.toString(),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (ep.watched) palette.text2 else palette.text0,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        }
    }
}

private fun formatEpisodeHeading(ep: FnEpisode): String {
    val clean = ep.title.trim()
    val compact = clean.replace(" ", "")
    val stripped = if (compact.startsWith("第${ep.episodeNumber}集")) {
        clean.replaceFirst(Regex("^第\\s*${ep.episodeNumber}\\s*集\\s*"), "").trim()
    } else {
        clean
    }
    return if (stripped.isNotBlank()) {
        "${ep.episodeNumber}. $stripped"
    } else {
        "第 ${ep.episodeNumber} 集"
    }
}
