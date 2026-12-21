package com.anibox.mobile.ui.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmCalendarDay
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private val SHORT_WEEKDAYS = listOf("一", "二", "三", "四", "五", "六", "日")
private val FULL_WEEKDAYS = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

private fun mondayOfWeek(date: LocalDate): LocalDate =
    date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

private data class SchedulePeriodGroup(
    val period: SchedulePeriod,
    val items: List<BgmCalendarItem>,
)

/**
 * 青空次元风格追番排期表（替换原每日放送）：
 * - 顶部 7 天星期胶囊条（含当周具体日期与今日圆点标识）；
 * - 当日时段氛围提示条（今日自动高亮当前上午/下午/晚上时段）；
 * - 按上午 / 下午 / 晚上时段分组渲染，每组带专属矢量插画头饰 + 手绘彩笔下划线 + 星星点缀；
 * - 下方为自适应 3 列（平板 4–5 列）2:3 竖版高清海报网格，保留库内已收录绿标与评分/时间胶囊。
 */
@Composable
fun DiscoverCalendarContent(
    session: FnSession?,
    repository: FnMediaRepository?,
    days: List<BgmCalendarDay>,
    selectedWeekday: Int,
    loading: Boolean,
    libIndex: Map<String, FnMediaItem>,
    onSelectWeekday: (Int) -> Unit,
    onClickBgm: (BgmCalendarItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val today = remember { LocalDate.now() }
    val todayWeekday = today.dayOfWeek.value
    val weekStart = remember(today) { mondayOfWeek(today) }
    val nowPeriod = remember { currentSchedulePeriod() }

    val activeDay = days.firstOrNull { it.weekdayId == selectedWeekday }
    val activeItems = activeDay?.items.orEmpty()
    val inLibCount = remember(activeItems, libIndex) {
        activeItems.count { DiscoverMatcher.findInLib(libIndex, it) != null }
    }
    val isViewingToday = selectedWeekday == todayWeekday

    // 按上午 / 下午 / 晚上智能分组；若全天均无具体时刻则合并为当前时段展示，确保不丢片且无空分组
    val periodGroups = remember(activeItems) {
        if (activeItems.isEmpty()) {
            emptyList()
        } else {
            val grouped = activeItems.groupBy { resolvePeriodForAirTime(it.airTimeLabel) }
            val orderedTimed = listOf(
                SchedulePeriod.MORNING,
                SchedulePeriod.AFTERNOON,
                SchedulePeriod.EVENING,
            ).mapNotNull { p ->
                val list = grouped[p].orEmpty().sortedBy { it.airTimeLabel }
                if (list.isNotEmpty()) SchedulePeriodGroup(p, list) else null
            }
            val untimed = grouped[SchedulePeriod.ALL_DAY].orEmpty()
            buildList {
                addAll(orderedTimed)
                if (untimed.isNotEmpty()) {
                    val fallbackPeriod = if (orderedTimed.isEmpty()) nowPeriod else SchedulePeriod.ALL_DAY
                    add(SchedulePeriodGroup(fallbackPeriod, untimed))
                }
            }
        }
    }

    val columns = when {
        layout.widthDp >= 900 -> 5
        layout.widthDp >= 600 -> 4
        else -> 3
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. 顶部 7 天追番星期切换条
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f))
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (wd in 1..7) {
                val date = weekStart.plusDays((wd - 1).toLong())
                val selected = wd == selectedWeekday
                val isToday = wd == todayWeekday
                val bgColor by animateColorAsState(
                    targetValue = if (selected) palette.primary else Color.Transparent,
                    animationSpec = tween(durationMillis = 180),
                    label = "scheduleDayBg",
                )
                val labelColor = when {
                    selected -> Color.White
                    isToday -> palette.primary
                    else -> palette.text1
                }
                val dateColor = when {
                    selected -> Color.White.copy(alpha = 0.92f)
                    isToday -> palette.primary
                    else -> palette.text2
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(bgColor)
                        .clickable { onSelectWeekday(wd) }
                        .padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (isToday) "今" else SHORT_WEEKDAYS[wd - 1],
                        fontSize = 12.sp,
                        fontWeight = if (selected || isToday) FontWeight.Bold else FontWeight.Medium,
                        color = labelColor,
                    )
                    Text(
                        text = date.dayOfMonth.toString(),
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = dateColor,
                    )
                }
            }
        }

        // 2. 时段氛围摘要条
        val bannerAccent = if (palette.isDark) nowPeriod.accentDark else nowPeriod.accentLight
        val bannerBg = if (palette.isDark) {
            Brush.horizontalGradient(
                listOf(bannerAccent.copy(alpha = 0.16f), Color.White.copy(alpha = 0.04f)),
            )
        } else {
            Brush.horizontalGradient(
                listOf(bannerAccent.copy(alpha = 0.12f), Color.Black.copy(alpha = 0.02f)),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bannerBg)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ScheduleCaptionMoonIcon(
                    tint = bannerAccent,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = if (isViewingToday) {
                        "${nowPeriod.title}时段，精彩正在放送中"
                    } else {
                        "${FULL_WEEKDAYS.getOrElse(selectedWeekday - 1) { "" }}追番排期"
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text0,
                )
            }
            Text(
                text = buildString {
                    append("${activeItems.size} 部")
                    if (inLibCount > 0) append("  库内 $inLibCount")
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text2,
            )
        }

        // 3. 主体排期列表
        if (loading && activeItems.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    color = palette.primary,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(28.dp),
                )
            }
        } else if (periodGroups.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ScheduleCaptionMoonIcon(
                        tint = palette.text2.copy(alpha = 0.55f),
                        modifier = Modifier.size(30.dp),
                    )
                    Text(
                        text = "这一天暂时没有放送安排",
                        fontSize = 13.sp,
                        color = palette.text2,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 2.dp,
                    bottom = 112.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                periodGroups.forEach { group ->
                    item(key = "header_${selectedWeekday}_${group.period.name}") {
                        SchedulePeriodHeader(
                            period = group.period,
                            count = group.items.size,
                            isCurrentPeriodToday = isViewingToday && group.period == nowPeriod,
                        )
                    }
                    val rows = group.items.chunked(columns)
                    items(
                        count = rows.size,
                        key = { rowIdx -> "row_${selectedWeekday}_${group.period.name}_$rowIdx" },
                    ) { rowIdx ->
                        val rowItems = rows[rowIdx]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            rowItems.forEach { bgm ->
                                val inLib = remember(bgm.id, libIndex) {
                                    DiscoverMatcher.findInLib(libIndex, bgm) != null
                                }
                                ScheduleAnimeCard(
                                    item = bgm,
                                    inLibrary = inLib,
                                    session = session,
                                    repository = repository,
                                    onClick = { onClickBgm(bgm) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(columns - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduleAnimeCard(
    item: BgmCalendarItem,
    inLibrary: Boolean,
    session: FnSession?,
    repository: FnMediaRepository?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
                .border(
                    width = 0.6.dp,
                    color = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f),
                    shape = RoundedCornerShape(12.dp),
                ),
        ) {
            FnPosterImage(
                repository = repository,
                session = session,
                path = item.imageUrl,
                width = 400,
                modifier = Modifier.fillMaxSize(),
            )

            // 底部暗角保护文字清晰
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(44.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.72f),
                        ),
                    ),
            )

            // 左上：库内已有标识
            if (inLibrary) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xD91A9E5A))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "库内",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }

            // 右上：评分
            if (item.score > 0.0) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xA6000000))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = Color(0xFFFFC94D),
                        modifier = Modifier.size(10.dp),
                    )
                    Text(
                        text = String.format(Locale.US, "%.1f", item.score),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }

            // 底部播出时刻与集数
            val bottomTag = listOf(item.airTimeLabel, item.nextEpisodeLabel)
                .filter { it.isNotBlank() }
                .joinToString(" ")
            if (bottomTag.isNotBlank()) {
                Text(
                    text = bottomTag,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = 0.94f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                )
            }
        }

        Text(
            text = item.displayTitle,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.text0,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}
