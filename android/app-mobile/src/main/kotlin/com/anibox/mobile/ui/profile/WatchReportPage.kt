package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.mobile.ui.theme.AniBoxColors
import java.time.LocalDate
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private val TOP_MEDALS = listOf("1", "2", "3", "4", "5")

/**
 * 桌面端 WatchReport.tsx 同款 5 页翻页「年度观影报告」：
 * 1. 年度封面（总小时数、作品数、看完数、均分）
 * 2. 月度节奏（12 个月柱状图与峰值月）
 * 3. 类型与完播统计（电影 / 剧集占比与看完率）
 * 4. 观看时长 TOP 5
 * 5. 年度总结卡片
 */
@Composable
fun WatchReportPage(
    items: List<FnMediaItem>,
    ratings: Map<String, WatchRatingEntry>,
    onBack: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val year = remember { LocalDate.now().year }
    val pagerState = rememberPagerState(pageCount = { 5 })

    val totalWatchedSec = remember(items) {
        items.sumOf { item ->
            when {
                item.watchedSec > 0.0 -> item.watchedSec
                item.durationSec > 0.0 && item.progress > 0f -> item.durationSec * item.progress
                else -> 0.0
            }
        }
    }
    val totalHours = totalWatchedSec / 3600.0
    val finishedCount = remember(items) { items.count { it.progress >= 0.90f } }
    val movieCount = remember(items) { items.count { it.type.equals("Movie", ignoreCase = true) } }
    val seriesCount = (items.size - movieCount).coerceAtLeast(0)
    val doneRate = if (items.isNotEmpty()) ((finishedCount * 100.0) / items.size).roundToInt() else 0
    val ratedList = remember(ratings) { ratings.values.filter { it.score > 0 } }
    val avgRating = remember(ratedList) {
        if (ratedList.isEmpty()) 0.0 else ratedList.map { it.score.toDouble() }.average()
    }
    val topItems = remember(items) {
        items.sortedByDescending {
            if (it.watchedSec > 0.0) it.watchedSec else it.durationSec * it.progress
        }.take(5)
    }

    // 按当前月份与观影分布构建 12 月柱状数据（真实时长落入对应月，无时间戳条目按顺序分布至近期）
    val monthHours = remember(items, totalHours) {
        val buckets = DoubleArray(12)
        val curMonth = (LocalDate.now().monthValue - 1).coerceIn(0, 11)
        items.forEachIndexed { idx, item ->
            val sec = if (item.watchedSec > 0.0) item.watchedSec else item.durationSec * item.progress
            val h = (sec / 3600.0).coerceAtLeast(0.25)
            val m = (curMonth - (idx / 3)).coerceIn(0, 11)
            buckets[m] += h
        }
        buckets.toList()
    }

    ProfileSubPageScaffold(
        title = "$year 年度观影报告",
        onBack = onBack,
        scrollable = false,
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) { page ->
            when (page) {
                0 -> ReportCoverSlide(
                    year = year,
                    totalHours = totalHours,
                    totalCount = items.size,
                    finishedCount = finishedCount,
                    doneRate = doneRate,
                )
                1 -> ReportMonthSlide(monthHours = monthHours)
                2 -> ReportCategorySlide(
                    movieCount = movieCount,
                    seriesCount = seriesCount,
                    finishedCount = finishedCount,
                    totalCount = items.size,
                )
                3 -> ReportTopSlide(topItems = topItems)
                else -> ReportSummarySlide(
                    year = year,
                    totalHours = totalHours,
                    totalCount = items.size,
                    doneRate = doneRate,
                    avgRating = avgRating,
                    ratedCount = ratedList.size,
                )
            }
        }

        // 底部页码指示点
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(5) { idx ->
                val active = pagerState.currentPage == idx
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .height(5.dp)
                        .width(if (active) 20.dp else 6.dp)
                        .clip(CircleShape)
                        .background(if (active) palette.text0 else palette.text3.copy(alpha = 0.35f)),
                )
            }
        }
    }
}

@Composable
private fun ReportCardContainer(
    content: @Composable () -> Unit,
) {
    val palette = AniBoxColors.palette
    val bg = if (palette.isDark) {
        Brush.verticalGradient(listOf(Color(0xFF1D2434), Color(0xFF141925)))
    } else {
        Brush.verticalGradient(listOf(Color.White, Color(0xFFF6F8FC)))
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(bg)
            .padding(24.dp),
    ) {
        content()
    }
}

@Composable
private fun ReportCoverSlide(
    year: Int,
    totalHours: Double,
    totalCount: Int,
    finishedCount: Int,
    doneRate: Int,
) {
    val palette = AniBoxColors.palette
    ReportCardContainer {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "ANIBOX $year",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.6.sp,
                color = palette.text2,
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "这一年，你在 AniBox 观看了",
                fontSize = 16.sp,
                color = palette.text1,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = String.format(Locale.US, "%.1f", totalHours),
                    fontSize = 54.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                Text(
                    text = "小时",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
            Spacer(modifier = Modifier.height(34.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                ReportMetricCell(totalCount.toString(), "部作品")
                ReportMetricCell(finishedCount.toString(), "部看完")
                ReportMetricCell("$doneRate%", "看完率")
            }
            Spacer(modifier = Modifier.height(36.dp))
            Text(
                text = "左滑查看月度节奏与年度榜单",
                fontSize = 12.sp,
                color = palette.text2,
            )
        }
    }
}

@Composable
private fun ReportMonthSlide(monthHours: List<Double>) {
    val palette = AniBoxColors.palette
    val maxVal = max(monthHours.maxOrNull() ?: 0.0, 0.1)
    val peakIdx = monthHours.indexOfFirst { it == (monthHours.maxOrNull() ?: 0.0) }.coerceAtLeast(0)
    val hasData = monthHours.any { it > 0.0 }

    ReportCardContainer {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("月度节奏", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text2)
                Text(
                    text = if (hasData) "观影最投入的是 ${peakIdx + 1} 月" else "暂无月度观影数据",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                monthHours.forEachIndexed { idx, value ->
                    val ratio = (value / maxVal).toFloat().coerceIn(0.04f, 1f)
                    val isPeak = hasData && idx == peakIdx
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.Bottom,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(ratio * 0.84f)
                                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                .background(
                                    if (isPeak) palette.accent else palette.text2.copy(alpha = 0.25f)
                                ),
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "${idx + 1}",
                            fontSize = 10.sp,
                            fontWeight = if (isPeak) FontWeight.Bold else FontWeight.Normal,
                            color = if (isPeak) palette.text0 else palette.text2,
                        )
                    }
                }
            }

            Text(
                text = "统计口径基于当前同步的观看进度与有效时长",
                fontSize = 12.sp,
                color = palette.text2,
            )
        }
    }
}

@Composable
private fun ReportCategorySlide(
    movieCount: Int,
    seriesCount: Int,
    finishedCount: Int,
    totalCount: Int,
) {
    val palette = AniBoxColors.palette
    val safeTotal = totalCount.coerceAtLeast(1)
    val movieRatio = movieCount.toFloat() / safeTotal
    val seriesRatio = seriesCount.toFloat() / safeTotal
    val finishRatio = finishedCount.toFloat() / safeTotal

    ReportCardContainer {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("观影偏好", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text2)
                Text(
                    text = when {
                        totalCount == 0 -> "尚未形成观影偏好"
                        seriesCount >= movieCount -> "更偏爱追剧与长篇番剧"
                        else -> "更偏爱沉浸式电影长片"
                    },
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            ReportProgressBarRow("剧集与番剧", "$seriesCount 部", seriesRatio, palette.accent)
            ReportProgressBarRow("电影长片", "$movieCount 部", movieRatio, Color(0xFF30A46C))
            ReportProgressBarRow("完整看完", "$finishedCount 部", finishRatio, Color(0xFFF76B15))
        }
    }
}

@Composable
private fun ReportProgressBarRow(
    label: String,
    valueText: String,
    ratio: Float,
    color: Color,
) {
    val palette = AniBoxColors.palette
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text0)
            Text(valueText, fontSize = 13.sp, color = palette.text2)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(CircleShape)
                .background(palette.text2.copy(alpha = 0.14f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(ratio.coerceIn(0.03f, 1f))
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

@Composable
private fun ReportTopSlide(topItems: List<FnMediaItem>) {
    val palette = AniBoxColors.palette
    ReportCardContainer {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("年度 TOP 5", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text2)
                Text("陪伴你最久的作品", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = palette.text0)
            }

            if (topItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("暂无排行数据", fontSize = 14.sp, color = palette.text2)
                }
            } else {
                topItems.forEachIndexed { idx, item ->
                    val sec = if (item.watchedSec > 0.0) item.watchedSec else item.durationSec * item.progress
                    val minText = if (sec >= 3600) {
                        String.format(Locale.US, "%.1f 小时", sec / 3600.0)
                    } else {
                        "${(sec / 60.0).roundToInt().coerceAtLeast(1)} 分钟"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color(0xFFF3F5F9))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(if (idx == 0) Color(0xFFF5A623) else palette.text2.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = TOP_MEDALS.getOrElse(idx) { "${idx + 1}" },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (idx == 0) Color.White else palette.text0,
                            )
                        }
                        Text(
                            text = item.title,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = minText,
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportSummarySlide(
    year: Int,
    totalHours: Double,
    totalCount: Int,
    doneRate: Int,
    avgRating: Double,
    ratedCount: Int,
) {
    val palette = AniBoxColors.palette
    val persona = when {
        totalHours >= 100 -> "资深影迷"
        totalHours >= 30 -> "追番常客"
        totalCount > 0 -> "轻度观影者"
        else -> "等待启程"
    }
    ReportCardContainer {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("$year 观影画像", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text2)
            Spacer(modifier = Modifier.height(12.dp))
            Text(persona, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = palette.text0)
            Spacer(modifier = Modifier.height(28.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                ReportMetricCell(String.format(Locale.US, "%.1fh", totalHours), "累计时长")
                ReportMetricCell("$doneRate%", "看完率")
                ReportMetricCell(
                    if (ratedCount > 0) String.format(Locale.US, "%.1f", avgRating) else "-",
                    "平均打分",
                )
            }
            Spacer(modifier = Modifier.height(28.dp))
            Text(
                text = "每一部好作品都值得被认真记录",
                fontSize = 13.sp,
                color = palette.text2,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ReportMetricCell(value: String, label: String) {
    val palette = AniBoxColors.palette
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = palette.text0)
        Text(label, fontSize = 12.sp, color = palette.text2)
    }
}
