package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlin.math.roundToInt

private enum class HistoryFilter(val label: String) {
    ALL("全部"),
    SERIES("剧集"),
    MOVIE("电影"),
    FINISHED("已看完"),
}

/**
 * 完整观影记录弹窗：
 * - 顶部观影汇总（总计 / 在看 / 已看完）
 * - 分类筛选胶囊
 * - 海报卡片列表（进度条、集数/年份、我的 5 星评分与短评、点击直达详情）
 */
@Composable
fun WatchHistoryDialog(
    items: List<FnMediaItem>,
    loading: Boolean,
    session: FnSession?,
    repository: FnMediaRepository?,
    ratings: Map<String, WatchRatingEntry>,
    onRefresh: () -> Unit,
    onSaveRating: (guid: String, entry: WatchRatingEntry) -> Unit,
    onOpenDetail: (guid: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    var filter by remember { mutableStateOf(HistoryFilter.ALL) }
    var ratingTarget by remember { mutableStateOf<FnMediaItem?>(null) }

    val finishedCount = remember(items) { items.count { it.progress >= 0.92f } }
    val watchingCount = (items.size - finishedCount).coerceAtLeast(0)

    val filtered = remember(items, filter) {
        when (filter) {
            HistoryFilter.ALL -> items
            HistoryFilter.MOVIE -> items.filter { it.type.equals("Movie", ignoreCase = true) }
            HistoryFilter.SERIES -> items.filter { !it.type.equals("Movie", ignoreCase = true) }
            HistoryFilter.FINISHED -> items.filter { it.progress >= 0.92f }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .liquidGlassSurface(cornerRadius = 24.dp, isDark = palette.isDark, strong = true)
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.94f else 0.96f))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 标题栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "观影记录",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(palette.bg2.copy(alpha = 0.7f))
                            .clickable(enabled = !loading, onClick = onRefresh),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (loading) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = palette.primary,
                                modifier = Modifier.size(14.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新",
                                tint = palette.text1,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(palette.bg2.copy(alpha = 0.7f))
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = palette.text1,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // 三项汇总统计
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.bg2.copy(alpha = 0.55f))
                    .padding(vertical = 10.dp, horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                HistoryStatCell("累计观看", items.size.toString(), palette.text0, palette.text2)
                HistoryStatCell("正在追看", watchingCount.toString(), palette.primary, palette.text2)
                HistoryStatCell("已看完", finishedCount.toString(), palette.success, palette.text2)
            }

            // 筛选胶囊
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HistoryFilter.entries.forEach { tab ->
                    val active = filter == tab
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) palette.primary else palette.bg2.copy(alpha = 0.6f))
                            .clickable { filter = tab }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = tab.label,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) palette.primaryOn else palette.text1,
                        )
                    }
                }
            }

            // 记录列表
            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (loading) "正在同步观影记录..." else "暂无符合条件的观影记录",
                        fontSize = 13.sp,
                        color = palette.text2,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(filtered, key = { it.guid }) { item ->
                        val targetGuid = item.parentGuid.ifBlank { item.guid }
                        val rating = ratings[targetGuid] ?: ratings[item.guid]
                        WatchHistoryRowItem(
                            item = item,
                            session = session,
                            repository = repository,
                            rating = rating,
                            onOpen = {
                                onDismiss()
                                onOpenDetail(targetGuid)
                            },
                            onRate = { ratingTarget = item },
                        )
                    }
                }
            }
        }
    }

    val editing = ratingTarget
    if (editing != null) {
        val targetGuid = editing.parentGuid.ifBlank { editing.guid }
        val existing = ratings[targetGuid] ?: ratings[editing.guid] ?: WatchRatingEntry()
        WatchRatingEditDialog(
            title = editing.title,
            initial = existing,
            onSave = { next ->
                onSaveRating(targetGuid, next)
                ratingTarget = null
            },
            onDismiss = { ratingTarget = null },
        )
    }
}

@Composable
private fun HistoryStatCell(
    label: String,
    value: String,
    valueColor: Color,
    labelColor: Color,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(text = value, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = valueColor)
        Text(text = label, fontSize = 11.sp, color = labelColor)
    }
}

@Composable
private fun WatchHistoryRowItem(
    item: FnMediaItem,
    session: FnSession?,
    repository: FnMediaRepository?,
    rating: WatchRatingEntry?,
    onOpen: () -> Unit,
    onRate: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val pct = (item.progress * 100f).roundToInt().coerceIn(0, 100)
    val finished = pct >= 92

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.bg2.copy(alpha = 0.52f))
            .clickable(onClick = onOpen)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .height(80.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.bg2),
        ) {
            if (repository != null) {
                FnPosterImage(
                    path = item.posterPath ?: item.backdropPath,
                    session = session,
                    repository = repository,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color.Black.copy(alpha = 0.45f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(item.progress.coerceIn(0.05f, 1f))
                        .fillMaxHeight()
                        .background(if (finished) palette.success else palette.primary),
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val metaText = buildList {
                if (item.seasonNumber > 0 && item.episodeNumber > 0) {
                    add("S${item.seasonNumber}E${item.episodeNumber}")
                } else if (item.episodeNumber > 0) {
                    add("第 ${item.episodeNumber} 集")
                } else if (item.releaseYear.isNotBlank()) {
                    add(item.releaseYear)
                }
                add(if (finished) "已看完" else "已看 $pct%")
            }.joinToString("  ")
            Text(
                text = metaText,
                fontSize = 12.sp,
                color = if (finished) palette.success else palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(palette.bg1.copy(alpha = 0.72f))
                        .clickable(onClick = onRate)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val stars = rating?.score ?: 0
                    if (stars > 0) {
                        repeat(stars) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = Color(0xFFF5A623),
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.StarBorder,
                            contentDescription = null,
                            tint = palette.text2,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(text = "打分", fontSize = 11.sp, color = palette.text2)
                    }
                }
                if (!rating?.review.isNullOrBlank()) {
                    Text(
                        text = rating!!.review,
                        fontSize = 11.sp,
                        color = palette.text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(palette.primarySoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = "查看详情",
                tint = palette.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun WatchRatingEditDialog(
    title: String,
    initial: WatchRatingEntry,
    onSave: (WatchRatingEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    var score by remember { mutableIntStateOf(initial.score) }
    var review by remember { mutableStateOf(initial.review) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassSurface(cornerRadius = 22.dp, isDark = palette.isDark, strong = true)
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.95f else 0.97f))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                (1..5).forEach { i ->
                    Icon(
                        imageVector = if (i <= score) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = "$i 星",
                        tint = if (i <= score) Color(0xFFF5A623) else palette.text3,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable { score = if (score == i) 0 else i }
                            .padding(3.dp),
                    )
                }
            }
            OutlinedTextField(
                value = review,
                onValueChange = { if (it.length <= 120) review = it },
                label = { Text("简短评语（可选）") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg2.copy(alpha = 0.7f))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("取消", fontSize = 13.sp, color = palette.text1)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.primary)
                        .border(0.5.dp, palette.primary, RoundedCornerShape(12.dp))
                        .clickable { onSave(WatchRatingEntry(score = score, review = review.trim())) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("保存评分", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                }
            }
        }
    }
}
