package com.anibox.mobile.ui.duanju

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 短剧详情与选集弹层（30 集分组 + 多季关联 + 精确断点续播 + 收藏）。
 */
@Composable
fun DuanjuDetailDialog(
    drama: DuanjuDramaItem,
    repo: DuanjuRepository,
    favored: Boolean,
    recentRecord: DuanjuDramaItem?,
    onToggleFav: () -> Unit,
    onSwitchDrama: (DuanjuDramaItem) -> Unit,
    onDismiss: () -> Unit,
    onPlayEpisode: (DuanjuDramaItem, List<DuanjuEpisodeItem>, Int, Double) -> Unit,
) {
    val palette = AniBoxColors.palette
    val lastEpIndex = recentRecord?.lastEpIndex ?: drama.lastEpIndex
    val lastPosSec = recentRecord?.lastPositionSec ?: drama.lastPositionSec
    val lastDurSec = recentRecord?.lastDurationSec ?: drama.lastDurationSec

    var loading by remember(drama.seriesId) { mutableStateOf(true) }
    var err by remember(drama.seriesId) { mutableStateOf<String?>(null) }
    var meta by remember(drama.seriesId) { mutableStateOf(drama) }
    var episodes by remember(drama.seriesId) { mutableStateOf<List<DuanjuEpisodeItem>>(emptyList()) }
    var seasons by remember(drama.seriesId) { mutableStateOf<List<DuanjuSeasonLink>>(emptyList()) }
    var groupIdx by remember(drama.seriesId) { mutableIntStateOf(0) }

    LaunchedEffect(drama.seriesId) {
        loading = true
        err = null
        repo.fetchDetail(drama).fold(
            onSuccess = { detail ->
                meta = detail.drama
                episodes = detail.episodes
                if (lastEpIndex != null && lastEpIndex in detail.episodes.indices) {
                    groupIdx = lastEpIndex / 30
                }
                seasons = repo.fetchSeasons(detail.drama.seriesId, detail.drama.title, detail.drama.copyright)
            },
            onFailure = { e -> err = e.message ?: "加载选集失败" },
        )
        loading = false
    }

    val groups = remember(episodes) {
        episodes.chunked(30).mapIndexed { i, chunk ->
            val start = i * 30
            val firstNo = chunk.firstOrNull()?.index ?: (start + 1)
            val lastNo = chunk.lastOrNull()?.index ?: (start + chunk.size)
            Triple("$firstNo-$lastNo", start, chunk)
        }
    }
    val hasResumeEp = lastEpIndex != null && lastEpIndex in episodes.indices
    val resumeIdx = if (hasResumeEp) lastEpIndex!! else 0
    val resumeStartSec = if (hasResumeEp && lastPosSec > 3.0 && (lastDurSec <= 0.0 || lastPosSec < lastDurSec - 5.0)) {
        lastPosSec
    } else {
        0.0
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 650.dp)
                .liquidGlassSurface(cornerRadius = 22.dp, isDark = palette.isDark, strong = true)
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.96f else 0.98f))
                .border(0.5.dp, palette.border, RoundedCornerShape(22.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(88.dp)
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg2),
                    contentAlignment = Alignment.Center,
                ) {
                    DuanjuCoverImage(
                        url = meta.coverUrl,
                        contentDescription = meta.title,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = meta.title.ifBlank { "未命名短剧" },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f))
                                .clickable(onClick = onToggleFav),
                            contentAlignment = Alignment.Center,
                        ) {
                            AniBoxAnimatedIcon(
                                imageVector = if (favored) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                contentDescription = "收藏",
                                tint = if (favored) Color(0xFFFFB800) else palette.text1,
                                triggerKey = favored,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f))
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            AniBoxAnimatedIcon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = palette.text1,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }

                    Text(
                        text = buildList {
                            if (episodes.isNotEmpty()) add("全 ${episodes.size} 集")
                            if (meta.score.isNotBlank()) add("${meta.score} 分")
                            if (meta.status.isNotBlank()) add(meta.status)
                            addAll(meta.tags.take(3))
                        }.joinToString("  "),
                        fontSize = 12.sp,
                        color = palette.text1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (meta.intro.isNotBlank()) {
                        Text(
                            text = meta.intro,
                            fontSize = 12.sp,
                            color = palette.text2,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 17.sp,
                        )
                    }

                    val ctaLabel = when {
                        hasResumeEp && resumeStartSec > 3.0 ->
                            "续播 第${episodes[resumeIdx].index}集 ${formatDuanjuClock(resumeStartSec)}"
                        hasResumeEp ->
                            "续播 第${episodes[resumeIdx].index}集"
                        else -> "立即播放"
                    }
                    Row(
                        modifier = Modifier
                            .glasmioPressScale(0.96f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (episodes.isNotEmpty()) palette.primary else palette.bg2)
                            .clickable(enabled = !loading && episodes.isNotEmpty()) {
                                onPlayEpisode(meta, episodes, resumeIdx, resumeStartSec)
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AniBoxAnimatedIcon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = palette.primaryOn,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = ctaLabel,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.primaryOn,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (seasons.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(seasons, key = { it.seriesId }) { s ->
                        DialogSmallPill(label = s.title, selected = false) {
                            onSwitchDrama(
                                DuanjuDramaItem(
                                    seriesId = s.seriesId,
                                    title = s.title,
                                    coverUrl = s.coverUrl,
                                    episodeCount = s.episodeCount,
                                    copyright = s.copyright,
                                ),
                            )
                        }
                    }
                }
            }

            when {
                loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = palette.primary, strokeWidth = 2.dp)
                }
                err != null -> Text(err.orEmpty(), fontSize = 13.sp, color = Color(0xFFFF453A))
                episodes.isEmpty() -> Text("暂无可播放剧集", fontSize = 13.sp, color = palette.text2)
                else -> {
                    if (groups.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(groups.indices.toList()) { i ->
                                DialogSmallPill(label = groups[i].first, selected = i == groupIdx) {
                                    groupIdx = i
                                }
                            }
                        }
                    }
                    val cur = groups.getOrNull(groupIdx) ?: groups.first()
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(5),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                    ) {
                        items(cur.third.size) { localIdx ->
                            val ep = cur.third[localIdx]
                            val globalIdx = cur.second + localIdx
                            val selected = globalIdx == lastEpIndex
                            val startPos = if (selected) resumeStartSec else 0.0
                            Box(
                                modifier = Modifier
                                    .height(36.dp)
                                    .glasmioPressScale(0.95f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) palette.primary
                                        else if (palette.isDark) Color.White.copy(alpha = 0.08f)
                                        else Color.Black.copy(alpha = 0.05f),
                                    )
                                    .clickable { onPlayEpisode(meta, episodes, globalIdx, startPos) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = ep.index.toString(),
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) palette.primaryOn else palette.text0,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogSmallPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (selected) palette.primary
                else if (palette.isDark) Color.White.copy(alpha = 0.08f)
                else Color.Black.copy(alpha = 0.05f),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) palette.primaryOn else palette.text1,
        )
    }
}
