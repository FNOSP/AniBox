package com.anibox.mobile.ui.duanju

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.LiquidConfirmDialog
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 短剧页顶部「继续观看」横向快捷轨（全出血滑动，点击直达上次集数与断点续播）。
 */
@Composable
internal fun DuanjuContinueWatchRail(
    recents: List<DuanjuDramaItem>,
    horizontalPadding: Dp = 16.dp,
    onResumeDrama: (DuanjuDramaItem) -> Unit,
    onOpenDetail: (DuanjuDramaItem) -> Unit,
    onOpenAllHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (recents.isEmpty()) return
    val palette = AniBoxColors.palette

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = null,
                    tint = palette.text1,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "继续观看",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onOpenAllHistory)
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "全部 ${recents.size}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                )
                AniBoxAnimatedIcon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = palette.text2,
                    modifier = Modifier.size(15.dp),
                )
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(recents.take(12), key = { "cw_${it.seriesId}" }) { item ->
                DuanjuContinueCard(
                    item = item,
                    onResume = { onResumeDrama(item) },
                    onOpenDetail = { onOpenDetail(item) },
                )
            }
        }
    }
}

@Composable
private fun DuanjuContinueCard(
    item: DuanjuDramaItem,
    onResume: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val epLabel = item.lastEpTitle.ifBlank {
        val epNo = (item.lastEpIndex ?: 0) + 1
        "第 $epNo 集"
    }
    val timeLabel = if (item.lastPositionSec > 3.0) formatDuanjuClock(item.lastPositionSec) else ""
    val agoLabel = formatDuanjuAgo(item.updatedAt)
    val cardBg = if (palette.isDark) Color(0xEB1B2334) else Color(0xF5FFFFFF)
    val cardBorder = if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color(0x160F172A)
    val cardShape = RoundedCornerShape(15.dp)

    Row(
        modifier = Modifier
            .width(220.dp)
            .height(88.dp)
            .glasmioPressScale(0.97f)
            .clip(cardShape)
            .background(cardBg)
            .border(0.8.dp, cardBorder, cardShape)
            .clickable(onClick = onResume)
            .padding(horizontal = 9.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(48.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(9.dp))
                .background(palette.bg2)
                .clickable(onClick = onOpenDetail),
        ) {
            DuanjuCoverImage(
                url = item.coverUrl,
                contentDescription = item.title,
                modifier = Modifier.fillMaxSize(),
            )
            if (item.progressRatio > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.45f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(item.progressRatio)
                            .background(palette.primary),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        ) {
            Text(
                text = item.title.ifBlank { "未命名短剧" },
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(epLabel, timeLabel).filter { it.isNotBlank() }.joinToString(" "),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = palette.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (agoLabel.isNotBlank()) {
                Text(
                    text = agoLabel,
                    fontSize = 12.sp,
                    color = palette.text2,
                    maxLines = 1,
                )
            }
        }

        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(palette.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            AniBoxAnimatedIcon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = "继续播放",
                tint = palette.primary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * 完整短剧观看历史记录模块（按「今天 / 昨天 / 更早」分组，支持一键续播、看选集、单条移除与清空全部）。
 * 可复用于发现页短剧「观看记录」标签及全局「我的 → 观影记录 → 短剧」。
 */
@Composable
fun DuanjuHistoryListContent(
    recents: List<DuanjuDramaItem>,
    onResumeDrama: (DuanjuDramaItem) -> Unit,
    onOpenDetail: ((DuanjuDramaItem) -> Unit)? = null,
    onRemove: (String) -> Unit,
    onClearAll: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    var confirmClear by remember { mutableStateOf(false) }

    val grouped = remember(recents) {
        val buckets = linkedMapOf<String, MutableList<DuanjuDramaItem>>(
            "今天" to mutableListOf(),
            "昨天" to mutableListOf(),
            "更早" to mutableListOf(),
        )
        recents.forEach { item ->
            buckets.getOrPut(duanjuDayBucket(item.updatedAt)) { mutableListOf() }.add(item)
        }
        buckets.entries.filter { it.value.isNotEmpty() }.map { it.key to it.value.toList() }
    }

    if (recents.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(220.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = null,
                    tint = palette.text3,
                    modifier = Modifier.size(30.dp),
                )
                Text(
                    text = "暂无短剧观看记录",
                    fontSize = 13.sp,
                    color = palette.text2,
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "dj_hist_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "共 ${recents.size} 部短剧",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f))
                        .clickable { confirmClear = true }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AniBoxAnimatedIcon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "清空记录",
                        tint = palette.text2,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "清空",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text1,
                    )
                }
            }
        }

        grouped.forEach { (bucket, rows) ->
            item(key = "dj_hist_bucket_$bucket") {
                Text(
                    text = bucket,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text1,
                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                )
            }
            items(rows, key = { "dj_hist_${it.seriesId}" }) { item ->
                DuanjuHistoryRow(
                    item = item,
                    onResume = { onResumeDrama(item) },
                    onOpenDetail = onOpenDetail?.let { cb -> { cb(item) } },
                    onRemove = { onRemove(item.seriesId) },
                )
            }
        }
    }

    if (confirmClear) {
        LiquidConfirmDialog(
            title = "清空短剧观看记录",
            message = "将清除全部 ${recents.size} 条短剧观看与续播记录",
            confirmText = "清空",
            destructive = true,
            onConfirm = {
                confirmClear = false
                onClearAll()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

@Composable
private fun DuanjuHistoryRow(
    item: DuanjuDramaItem,
    onResume: () -> Unit,
    onOpenDetail: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val epLabel = item.lastEpTitle.ifBlank {
        val epNo = (item.lastEpIndex ?: 0) + 1
        "第 $epNo 集"
    }
    val progressLabel = when {
        item.lastPositionSec > 3.0 && item.lastDurationSec > 3.0 ->
            "${formatDuanjuClock(item.lastPositionSec)} / ${formatDuanjuClock(item.lastDurationSec)}"
        item.lastPositionSec > 3.0 ->
            "已看 ${formatDuanjuClock(item.lastPositionSec)}"
        else -> ""
    }
    val ago = formatDuanjuAgo(item.updatedAt)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glasmioPressScale(0.98f)
            .liquidGlassSurface(cornerRadius = 16.dp, isDark = palette.isDark, strong = true)
            .clickable(onClick = onOpenDetail ?: onResume)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(54.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.bg2),
        ) {
            DuanjuCoverImage(
                url = item.coverUrl,
                contentDescription = item.title,
                modifier = Modifier.fillMaxSize(),
            )
            if (item.progressRatio > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.45f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(item.progressRatio)
                            .background(palette.primary),
                    )
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.title.ifBlank { "未命名短剧" },
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(epLabel, progressLabel).filter { it.isNotBlank() }.joinToString("  "),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = palette.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.episodeCount > 0) {
                    Text(
                        text = "全 ${item.episodeCount} 集",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
                if (ago.isNotBlank()) {
                    Text(
                        text = ago,
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.primary)
                    .clickable(onClick = onResume)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "续播",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.primaryOn,
                )
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f))
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "删除记录",
                    tint = palette.text2,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}
