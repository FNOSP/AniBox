package com.anibox.mobile.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anibox.core.model.BgmCalendarDay
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.rememberAppStarted
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private val FULL_WEEKDAYS = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
private val SCHEDULE_PRIMARY_PURPLE = Color(0xFF7B6DF6)

private fun mondayOfWeek(date: LocalDate): LocalDate =
    date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

private fun extractTimeOnly(raw: String): String {
    val m = Regex("(\\d{1,2})\\s*[:：]\\s*(\\d{2})").find(raw) ?: return "今日"
    val hh = m.groupValues[1].padStart(2, '0')
    val mm = m.groupValues[2]
    return "$hh:$mm"
}

/**
 * 追番放送表（按参考图还原）：
 * - 顶部 7 列「周一 12/21 … 周日 12/27」，选中项圆角薰衣草紫块 + 底部短横杠，透明渐变悬浮透底；
 * - 支持左右滑动 HorizontalPager 丝滑切换周一至周日；
 * - 下方固定展示「上午 / 下午 / 晚间」三个可折叠时段区（含太阳/云/弯月插画与共 N 部）；
 * - 时段内部采用竖条时间线展示：左侧时刻 + 连载/库内小标签 | 中间竖向时间线与空心圆点 | 竖版封面 | 番名 + 集数。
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
    headerTopInset: Dp = 0.dp,
    expandedHeaderInset: Dp = 0.dp,
    scrollToTopSignal: Int = 0,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val today = remember { LocalDate.now() }
    val todayWeekday = today.dayOfWeek.value
    val weekStart = remember(today) { mondayOfWeek(today) }
    val isAppStarted = rememberAppStarted()
    var nowTime by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(isAppStarted) {
        if (!isAppStarted) return@LaunchedEffect
        nowTime = LocalTime.now()
        while (true) {
            delay(60_000L)
            nowTime = LocalTime.now()
        }
    }
    val nowPeriod = currentSchedulePeriod(nowTime)

    val initialPage = (selectedWeekday - 1).coerceIn(0, 6)
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { 7 })

    // 左右滑动切换星期时同步外部状态
    LaunchedEffect(pagerState.currentPage) {
        val pageWeekday = pagerState.currentPage + 1
        if (pageWeekday != selectedWeekday) {
            onSelectWeekday(pageWeekday)
        }
    }
    // 外部更改 selectedWeekday 时同步 Pager 位置
    LaunchedEffect(selectedWeekday) {
        val target = (selectedWeekday - 1).coerceIn(0, 6)
        if (target != pagerState.currentPage && !pagerState.isScrollInProgress) {
            pagerState.animateScrollToPage(target)
        }
    }

    val daysByWeekday = remember(days) { days.associateBy { it.weekdayId } }
    val listTopPadding = expandedHeaderInset + 70.dp

    Box(modifier = modifier.fillMaxSize()) {
        // 1. 底层全屏左右滑动 Pager（滚动时内容穿过顶部透明星期栏与主顶栏背后）
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val pageWeekday = page + 1
            val pageItems = daysByWeekday[pageWeekday]?.items.orEmpty()
            val itemsByPeriod = remember(pageItems) {
                val grouped = pageItems.groupBy { resolvePeriodForAirTime(it.airTimeLabel) }
                mapOf(
                    SchedulePeriod.MORNING to grouped[SchedulePeriod.MORNING].orEmpty().sortedBy { extractTimeOnly(it.airTimeLabel) },
                    SchedulePeriod.AFTERNOON to grouped[SchedulePeriod.AFTERNOON].orEmpty().sortedBy { extractTimeOnly(it.airTimeLabel) },
                    SchedulePeriod.EVENING to grouped[SchedulePeriod.EVENING].orEmpty().sortedBy { extractTimeOnly(it.airTimeLabel) },
                )
            }
            val isTodayPage = pageWeekday == todayWeekday
            val manualToggled = remember(pageWeekday) { mutableSetOf<SchedulePeriod>() }
            val expandedState = remember(pageWeekday) {
                mutableStateMapOf(
                    SchedulePeriod.MORNING to !(isTodayPage && isSchedulePeriodPassed(SchedulePeriod.MORNING, nowTime)),
                    SchedulePeriod.AFTERNOON to !(isTodayPage && isSchedulePeriodPassed(SchedulePeriod.AFTERNOON, nowTime)),
                    SchedulePeriod.EVENING to !(isTodayPage && isSchedulePeriodPassed(SchedulePeriod.EVENING, nowTime)),
                )
            }
            // 停留在今日页期间跨过 12:00 / 18:00 时，自动折叠已过时段（尊重用户手动展开操作）
            LaunchedEffect(isTodayPage, nowTime.hour) {
                if (isTodayPage) {
                    SchedulePeriod.entries.forEach { period ->
                        if (isSchedulePeriodPassed(period, nowTime) && period !in manualToggled) {
                            expandedState[period] = false
                        }
                    }
                }
            }
            val listState = rememberLazyListState()
            LaunchedEffect(scrollToTopSignal) {
                if (scrollToTopSignal > 0 && pagerState.currentPage == page) {
                    listState.animateScrollToItem(0)
                }
            }

            if (loading && pageItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = listTopPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = SCHEDULE_PRIMARY_PURPLE,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(28.dp),
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = listTopPadding,
                        bottom = 112.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val periods = listOf(
                        SchedulePeriod.MORNING,
                        SchedulePeriod.AFTERNOON,
                        SchedulePeriod.EVENING,
                    )
                    periods.forEach { period ->
                        val list = itemsByPeriod[period].orEmpty()
                        val isExpanded = expandedState[period] != false
                        val isCurrentHighlight = pageWeekday == todayWeekday && period == nowPeriod

                        item(key = "period_hdr_${pageWeekday}_${period.name}") {
                            SchedulePeriodHeader(
                                period = period,
                                count = list.size,
                                expanded = isExpanded,
                                highlighted = isCurrentHighlight,
                                onToggle = {
                                    manualToggled.add(period)
                                    expandedState[period] = !isExpanded
                                },
                            )
                        }

                        if (list.isNotEmpty()) {
                            item(key = "period_body_${pageWeekday}_${period.name}") {
                                AnimatedVisibility(
                                    visible = isExpanded,
                                    enter = expandVertically(
                                        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                                        expandFrom = Alignment.Top,
                                    ) + fadeIn(animationSpec = tween(durationMillis = 220)),
                                    exit = shrinkVertically(
                                        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                                        shrinkTowards = Alignment.Top,
                                    ) + fadeOut(animationSpec = tween(durationMillis = 160)),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        list.forEachIndexed { idx, bgm ->
                                            val inLib = remember(bgm.id, libIndex) {
                                                DiscoverMatcher.findInLib(libIndex, bgm) != null
                                            }
                                            ScheduleTimelineRow(
                                                item = bgm,
                                                period = period,
                                                inLibrary = inLib,
                                                isFirst = idx == 0,
                                                isLast = idx == list.lastIndex,
                                                session = session,
                                                repository = repository,
                                                onClick = { onClickBgm(bgm) },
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

        // 2. 顶层悬浮透明星期 Tab 栏（纯透明底，避免与主顶栏渐变产生接缝横线，内容从背后通透滑过）
        val activeWeekday = pagerState.currentPage + 1
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .zIndex(5f)
                .padding(top = headerTopInset)
                .padding(bottom = 6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (wd in 1..7) {
                    val date = weekStart.plusDays((wd - 1).toLong())
                    val selected = wd == activeWeekday
                    val isToday = wd == todayWeekday
                    val pillBg by animateColorAsState(
                        targetValue = if (selected) SCHEDULE_PRIMARY_PURPLE else Color.Transparent,
                        animationSpec = tween(180),
                        label = "weekPillBg_$wd",
                    )
                    val dateStr = String.format(Locale.US, "%02d/%02d", date.monthValue, date.dayOfMonth)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    onSelectWeekday(wd)
                                    scope.launch { pagerState.animateScrollToPage(wd - 1) }
                                },
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .size(46.dp)
                                .glasmioPressScale(0.93f)
                                .clip(RoundedCornerShape(13.dp))
                                .background(pillBg),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = FULL_WEEKDAYS[wd - 1],
                                style = TextStyle(
                                    fontSize = 13.5.sp,
                                    lineHeight = 15.sp,
                                    fontWeight = if (selected || isToday) FontWeight.Bold else FontWeight.Medium,
                                    color = when {
                                        selected -> Color.White
                                        isToday -> SCHEDULE_PRIMARY_PURPLE
                                        else -> palette.text0
                                    },
                                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                                ),
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = dateStr,
                                style = TextStyle(
                                    fontSize = 11.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                    color = when {
                                        selected -> Color.White.copy(alpha = 0.90f)
                                        isToday -> SCHEDULE_PRIMARY_PURPLE.copy(alpha = 0.85f)
                                        else -> palette.text2
                                    },
                                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                                ),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(14.dp)
                                .height(3.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (selected) SCHEDULE_PRIMARY_PURPLE else Color.Transparent),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduleTimelineRow(
    item: BgmCalendarItem,
    period: SchedulePeriod,
    inLibrary: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    session: FnSession?,
    repository: FnMediaRepository?,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val lineColor = if (palette.isDark) period.lineDark else period.lineLight
    val nodeStrokeColor = if (palette.isDark) period.accentDark else period.accentLight
    val nodeFillColor = if (palette.isDark) Color(0xFF141821) else Color.White
    val timeText = remember(item.airTimeLabel) { extractTimeOnly(item.airTimeLabel) }

    val badgeBg = when {
        inLibrary && palette.isDark -> Color(0x2E22C55E)
        inLibrary -> Color(0xFFE7F7EE)
        palette.isDark -> Color(0x2B7B6DF6)
        else -> Color(0xFFEEEBFE)
    }
    val badgeFg = when {
        inLibrary && palette.isDark -> Color(0xFF7BF2AE)
        inLibrary -> Color(0xFF188B4E)
        palette.isDark -> Color(0xFFB7ACFF)
        else -> Color(0xFF6B5CE7)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // 1. 最左侧时间与状态标签列
        Column(
            modifier = Modifier
                .width(62.dp)
                .padding(top = 12.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = timeText,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
                maxLines = 1,
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badgeBg)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = if (inLibrary) "库内已有" else "连载中",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = badgeFg,
                    maxLines = 1,
                )
            }
        }

        // 2. 中间竖向时间线 + 空心圆点节点
        Canvas(
            modifier = Modifier
                .width(18.dp)
                .fillMaxHeight(),
        ) {
            val cx = size.width / 2f
            val nodeY = 8.dp.toPx()
            val nodeR = 3.5.dp.toPx()
            val strokePx = 1.4.dp.toPx()

            if (!isFirst) {
                drawLine(
                    color = lineColor,
                    start = Offset(cx, 0f),
                    end = Offset(cx, (nodeY - nodeR).coerceAtLeast(0f)),
                    strokeWidth = strokePx,
                )
            }
            if (!isLast) {
                drawLine(
                    color = lineColor,
                    start = Offset(cx, nodeY + nodeR),
                    end = Offset(cx, size.height),
                    strokeWidth = strokePx,
                )
            } else {
                // 末项延伸至海报底部收尾，保持视觉完整
                drawLine(
                    color = lineColor,
                    start = Offset(cx, nodeY + nodeR),
                    end = Offset(cx, size.height - 6.dp.toPx()),
                    strokeWidth = strokePx,
                )
            }
            drawCircle(
                color = nodeFillColor,
                radius = nodeR,
                center = Offset(cx, nodeY),
            )
            drawCircle(
                color = nodeStrokeColor,
                radius = nodeR,
                center = Offset(cx, nodeY),
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        // 3. 竖版封面 + 右侧番名与集数信息
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(top = 4.dp, bottom = 12.dp, end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(64.dp)
                    .height(88.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(
                        width = 0.5.dp,
                        color = if (palette.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f),
                        shape = RoundedCornerShape(10.dp),
                    ),
            ) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = item.imageUrl,
                    width = 320,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.displayTitle,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text0,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val subLine = buildList {
                    if (item.nextEpisodeLabel.isNotBlank()) add(item.nextEpisodeLabel)
                    if (item.score > 0.0) add("★ ${String.format(Locale.US, "%.1f", item.score)}")
                }.joinToString("  ")
                if (subLine.isNotBlank()) {
                    Text(
                        text = subLine,
                        fontSize = 13.sp,
                        color = palette.text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
