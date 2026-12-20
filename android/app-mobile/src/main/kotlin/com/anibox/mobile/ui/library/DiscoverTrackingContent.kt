package com.anibox.mobile.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmAccountState
import com.anibox.core.model.BgmCalendarDay
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.BgmCollectStats
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.TraktCalendarItem
import com.anibox.core.model.TraktStatus
import com.anibox.core.model.TraktUserStats
import com.anibox.core.model.TraktWatchlistItem
import com.anibox.core.network.BgmAccountClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.TraktClient
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.LiquidConfirmDialog
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

private enum class TrackSourceFilter(val label: String) {
    ALL("全部"),
    TRAKT("Trakt"),
    BGM("新番"),
}

private data class TrackWeekEntry(
    val key: String,
    val source: String, // "trakt" | "bgm"
    val tmdbId: Int,
    val title: String,
    val posterUrl: String?,
    val backdropUrl: String?,
    val dayYmd: String,
    val timeLabel: String,
    val epLabel: String,
    val inLib: Boolean,
    val rawBgm: BgmCalendarItem? = null,
)

/**
 * 手机端「追剧平台」页（对齐桌面端 TrackingPane + PlatformSyncPanel，专为竖屏单手重构）：
 * - Trakt 平台连接状态、三列数据统计、观看历史与一键退出
 * - 7 天追剧周历（支持 < 本周 > 切周、全部/Trakt/新番筛选、按日筛选或本周全览）
 * - Trakt 追踪清单（Watchlist）横向书架与一键移出
 */
@Composable
fun DiscoverTrackingContent(
    session: FnSession?,
    repository: FnMediaRepository?,
    traktClient: TraktClient,
    bgmDays: List<BgmCalendarDay>,
    libIndex: Map<String, FnMediaItem>,
    onClickTmdb: (DiscoverMediaItem) -> Unit,
    onClickBgm: (BgmCalendarItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val today = remember { LocalDate.now() }
    val todayMonday = remember { today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
    val ymdFmt = remember { DateTimeFormatter.ISO_LOCAL_DATE }

    val bgmClient = remember(context) {
        BgmAccountClient(
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            sessionStore = BgmSessionPrefs(context),
            cacheDir = context.cacheDir,
        )
    }

    var traktStatus by remember { mutableStateOf(traktClient.getStatus()) }
    var traktStats by remember { mutableStateOf<TraktUserStats?>(null) }
    var bgmAcct by remember { mutableStateOf(bgmClient.getAccountState()) }
    var bgmStats by remember { mutableStateOf(bgmClient.getCachedStats()) }
    var bgmSettingsOpen by remember { mutableStateOf(false) }
    var confirmTraktLogout by remember { mutableStateOf(false) }
    var weekStart by remember { mutableStateOf(todayMonday) }
    // -1 表示「本周全部」，0..6 表示周一到周日
    var selectedDayOffset by remember { mutableIntStateOf(-1) }
    var sourceFilter by remember { mutableStateOf(TrackSourceFilter.ALL) }

    var calendarItems by remember { mutableStateOf<List<TraktCalendarItem>>(emptyList()) }
    var watchlist by remember { mutableStateOf<List<TraktWatchlistItem>>(emptyList()) }
    var loadingWeek by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    var connectOpen by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }

    // 加载 Trakt 基础统计与追剧清单
    LaunchedEffect(traktStatus.connected, refreshNonce) {
        if (!traktStatus.connected) {
            traktStats = null
            watchlist = emptyList()
            calendarItems = emptyList()
            return@LaunchedEffect
        }
        coroutineScope {
            val statsDef = async { traktClient.fetchUserStats() }
            val wlDef = async { traktClient.fetchWatchlist() }
            traktStats = statsDef.await()
            watchlist = wlDef.await()
        }
    }

    // 加载当前周 Trakt 日历（提前 1 天拉 9 天再按本地日期过滤）
    LaunchedEffect(traktStatus.connected, weekStart, refreshNonce) {
        if (!traktStatus.connected) {
            calendarItems = emptyList()
            return@LaunchedEffect
        }
        loadingWeek = true
        val queryStart = weekStart.minusDays(1).format(ymdFmt)
        calendarItems = traktClient.fetchCalendarWeek(queryStart, 9)
        loadingWeek = false
    }

    // 融合 Trakt 周历 + Bangumi 在看追番 + 飞牛库内在更番剧
    val weekEntries = remember(weekStart, sourceFilter, calendarItems, bgmDays, bgmStats, libIndex) {
        val minYmd = weekStart.format(ymdFmt)
        val maxYmd = weekStart.plusDays(6).format(ymdFmt)
        val out = mutableListOf<TrackWeekEntry>()
        val seenKeys = mutableSetOf<String>()
        val traktNormTitles = mutableSetOf<String>()

        if (sourceFilter != TrackSourceFilter.BGM) {
            for (c in calendarItems) {
                val localDay = toLocalYmd(c.firstAired)
                if (localDay < minYmd || localDay > maxYmd) continue
                val key = "tr_${c.tmdbId}_${c.season}_${c.episode}_$localDay"
                if (!seenKeys.add(key)) continue
                traktNormTitles += c.title.lowercase().trim()
                val epLabel = when {
                    c.season > 0 && c.episode > 0 -> "第${c.season}季 第${c.episode}集"
                    c.episode > 0 -> "第${c.episode}集"
                    else -> "剧集更新"
                }
                val dummy = DiscoverMediaItem(tmdbId = c.tmdbId, mediaType = "tv", title = c.title)
                out += TrackWeekEntry(
                    key = key,
                    source = "trakt",
                    tmdbId = c.tmdbId,
                    title = c.title,
                    posterUrl = c.posterUrl,
                    backdropUrl = c.backdropUrl,
                    dayYmd = localDay,
                    timeLabel = formatAirClock(c.firstAired),
                    epLabel = epLabel,
                    inLib = DiscoverMatcher.findInLib(libIndex, dummy) != null,
                )
            }
        }

        if (sourceFilter != TrackSourceFilter.TRAKT && (weekStart == todayMonday || sourceFilter == TrackSourceFilter.BGM)) {
            val bgmDoingIds = bgmStats.entries.filter { it.type == 3 }.mapTo(mutableSetOf()) { it.subjectId }
            val bgmDoingNames = bgmStats.entries
                .filter { it.type == 3 }
                .flatMap { listOf(it.displayTitle, it.name) }
                .map { it.lowercase().trim() }
                .filter { it.isNotBlank() }
                .toSet()
            for (day in bgmDays) {
                val offset = day.weekdayId - 1
                if (offset !in 0..6) continue
                val dayYmd = weekStart.plusDays(offset.toLong()).format(ymdFmt)
                for (bgm in day.items) {
                    val inLib = DiscoverMatcher.findInLib(libIndex, bgm) != null
                    val inBgmDoing = bgm.id in bgmDoingIds ||
                        bgm.displayTitle.lowercase().trim() in bgmDoingNames ||
                        bgm.name.lowercase().trim() in bgmDoingNames
                    if (!inLib && !inBgmDoing) continue
                    if (bgm.displayTitle.lowercase().trim() in traktNormTitles) continue
                    val key = "bgm_${bgm.id}_$dayYmd"
                    if (!seenKeys.add(key)) continue
                    out += TrackWeekEntry(
                        key = key,
                        source = "bgm",
                        tmdbId = 0,
                        title = bgm.displayTitle,
                        posterUrl = bgm.imageUrl,
                        backdropUrl = bgm.imageUrl,
                        dayYmd = dayYmd,
                        timeLabel = bgm.airTimeLabel,
                        epLabel = bgm.nextEpisodeLabel.ifBlank { "新番更新" },
                        inLib = inLib,
                        rawBgm = bgm,
                    )
                }
            }
        }

        out.sortedWith(compareBy<TrackWeekEntry> { it.dayYmd }.thenBy { it.timeLabel })
    }

    val filteredEntries = remember(weekEntries, selectedDayOffset, weekStart) {
        if (selectedDayOffset !in 0..6) weekEntries
        else {
            val targetYmd = weekStart.plusDays(selectedDayOffset.toLong()).format(ymdFmt)
            weekEntries.filter { it.dayYmd == targetYmd }
        }
    }

    val dayCounts = remember(weekEntries, weekStart) {
        IntArray(7) { idx ->
            val ymd = weekStart.plusDays(idx.toLong()).format(ymdFmt)
            weekEntries.count { it.dayYmd == ymd }
        }
    }

    val weekdayLabels = listOf("一", "二", "三", "四", "五", "六", "日")

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Trakt 平台账号与统计卡片
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .liquidGlassSurface(cornerRadius = 18.dp, isDark = palette.isDark, strong = true)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (traktStatus.connected) Color(0xFF30A46C) else palette.text3),
                        )
                        Text(
                            text = "Trakt",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = if (traktStatus.connected) traktStatus.username.ifBlank { "已授权" } else "未连接",
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }

                    if (!traktStatus.connected) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.primary)
                                .clickable { connectOpen = true }
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Rounded.Link, null, tint = palette.primaryOn, modifier = Modifier.size(14.dp))
                            Text("连接", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallActionPill(icon = Icons.Rounded.Refresh, label = "刷新") { refreshNonce++ }
                            SmallActionPill(icon = Icons.Rounded.History, label = "历史") { historyOpen = true }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                    .clickable {
                                        confirmTraktLogout = true
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = "退出 Trakt", tint = palette.text1, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }

                if (traktStatus.connected && traktStats != null) {
                    val s = traktStats!!
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TrackStatCell(value = s.totalPlays.toString(), label = "播放次数", modifier = Modifier.weight(1f))
                        TrackStatCell(value = s.watchedShows.toString(), label = "追看剧集", modifier = Modifier.weight(1f))
                        TrackStatCell(value = s.watchedMovies.toString(), label = "观看电影", modifier = Modifier.weight(1f))
                    }
                }

                // Bangumi 追番账号状态行（与个人页共用同一份本地凭证）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (bgmAcct.bound) Color(0xFF30A46C) else palette.text3),
                        )
                        Text("Bangumi", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = palette.text0)
                        Text(
                            text = if (bgmAcct.bound) {
                                "${bgmAcct.nickname.ifBlank { bgmAcct.username }}  在看 ${bgmStats.doing}"
                            } else "未连接",
                            fontSize = 12.sp,
                            color = palette.text2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!bgmAcct.bound) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.primary)
                                .clickable { bgmSettingsOpen = true }
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Rounded.Link, null, tint = palette.primaryOn, modifier = Modifier.size(14.dp))
                            Text("连接", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
                        }
                    } else {
                        SmallActionPill(
                            icon = Icons.Rounded.Refresh,
                            label = "同步",
                        ) { bgmSettingsOpen = true }
                    }
                }
            }
        }

        // 2. 追剧周历头栏 + 7 天日期选择器
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "${weekStart.year} 年 ${weekStart.monthValue} 月",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = "本周 ${weekEntries.size} 项更新",
                            fontSize = 11.5.sp,
                            color = palette.text2,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                            .padding(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable { weekStart = weekStart.minusWeeks(1) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一周", tint = palette.text0, modifier = Modifier.size(16.dp))
                        }
                        Text(
                            text = "本周",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    weekStart = todayMonday
                                    selectedDayOffset = -1
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable { weekStart = weekStart.plusWeeks(1) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.ChevronRight, contentDescription = "下一周", tint = palette.text0, modifier = Modifier.size(16.dp))
                        }
                    }
                }

                // 数据源筛选 + 全部/按日切换
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TrackSourceFilter.entries.forEach { f ->
                            val active = sourceFilter == f
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .then(
                                        if (active) Modifier.background(palette.primary)
                                        else Modifier.liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                    )
                                    .clickable { sourceFilter = f }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = f.label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (active) palette.primaryOn else palette.text1,
                                )
                            }
                        }
                    }

                    if (selectedDayOffset != -1) {
                        Text(
                            text = "查看整周",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.primary,
                            modifier = Modifier.clickable { selectedDayOffset = -1 },
                        )
                    }
                }

                // 7 天日历条
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlassSurface(cornerRadius = 16.dp, isDark = palette.isDark)
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    for (i in 0..6) {
                        val d = weekStart.plusDays(i.toLong())
                        val isToday = d == today
                        val isSelected = selectedDayOffset == i
                        val hasItems = dayCounts[i] > 0
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    when {
                                        isSelected -> palette.primary
                                        isToday -> palette.primary.copy(alpha = 0.14f)
                                        else -> Color.Transparent
                                    }
                                )
                                .clickable {
                                    selectedDayOffset = if (selectedDayOffset == i) -1 else i
                                }
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = weekdayLabels[i],
                                fontSize = 10.5.sp,
                                color = if (isSelected) palette.primaryOn.copy(alpha = 0.85f) else palette.text2,
                            )
                            Text(
                                text = d.dayOfMonth.toString(),
                                fontSize = 14.sp,
                                fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) palette.primaryOn else palette.text0,
                            )
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            !hasItems -> Color.Transparent
                                            isSelected -> palette.primaryOn
                                            else -> palette.primary
                                        }
                                    ),
                            )
                        }
                    }
                }
            }
        }

        // 3. 本周 / 当日追剧更新列表
        if (loadingWeek && filteredEntries.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.2.dp, color = palette.primary)
                }
            }
        } else if (filteredEntries.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .liquidGlassSurface(cornerRadius = 16.dp, isDark = palette.isDark)
                        .padding(vertical = 28.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.CalendarMonth, null, tint = palette.text3, modifier = Modifier.size(26.dp))
                    Text(
                        text = if (!traktStatus.connected && sourceFilter == TrackSourceFilter.TRAKT) {
                            "连接 Trakt 后即可查看个人追剧周历"
                        } else {
                            "当前时段暂无追剧更新"
                        },
                        fontSize = 13.sp,
                        color = palette.text2,
                    )
                }
            }
        } else {
            items(filteredEntries, key = { it.key }) { entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark)
                        .clickable {
                            if (entry.source == "bgm" && entry.rawBgm != null) {
                                onClickBgm(entry.rawBgm)
                            } else if (entry.tmdbId > 0) {
                                onClickTmdb(
                                    DiscoverMediaItem(
                                        tmdbId = entry.tmdbId,
                                        mediaType = "tv",
                                        title = entry.title,
                                        posterUrl = entry.posterUrl,
                                        backdropUrl = entry.backdropUrl,
                                        date = entry.dayYmd,
                                        year = entry.dayYmd.take(4),
                                    )
                                )
                            }
                        }
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(48.dp)
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(palette.bg2),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!entry.posterUrl.isNullOrBlank()) {
                            FnPosterImage(
                                repository = repository,
                                session = session,
                                path = entry.posterUrl,
                                width = 240,
                                modifier = Modifier.matchParentSize(),
                            )
                        } else {
                            Icon(Icons.Rounded.Movie, null, tint = palette.text3, modifier = Modifier.size(18.dp))
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = entry.title,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.text0,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (entry.inLib) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(Color(0xD92B8A4E))
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                ) {
                                    Text("已在库", fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                }
                            }
                        }
                        Text(
                            text = listOf(entry.dayYmd.drop(5), entry.timeLabel, entry.epLabel)
                                .filter { it.isNotBlank() }
                                .joinToString("  "),
                            fontSize = 11.5.sp,
                            color = palette.text2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 4. Trakt 追踪清单（Watchlist）
        if (watchlist.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Trakt 追踪清单",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = "${watchlist.size} 部",
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(watchlist, key = { "${it.mediaType}_${it.tmdbId}" }) { w ->
                            val item = DiscoverMediaItem(
                                tmdbId = w.tmdbId,
                                mediaType = w.mediaType,
                                title = w.title,
                                posterUrl = w.posterUrl,
                                backdropUrl = w.backdropUrl,
                                year = w.year,
                            )
                            Box(modifier = Modifier.width(108.dp)) {
                                DiscoverPosterTile(
                                    session = session,
                                    repository = repository,
                                    title = w.title,
                                    subtitle = w.year.ifBlank { if (w.mediaType == "movie") "电影" else "剧集" },
                                    posterUrl = w.posterUrl,
                                    score = 0.0,
                                    rankNumber = null,
                                    inLibrary = DiscoverMatcher.findInLib(libIndex, item) != null,
                                    onClick = { onClickTmdb(item) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(5.dp)
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xB30D111A))
                                        .clickable {
                                            watchlist = watchlist.filterNot { it.mediaType == w.mediaType && it.tmdbId == w.tmdbId }
                                            scope.launch {
                                                traktClient.toggleWatchlist(w.mediaType, w.tmdbId, false)
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.Close, contentDescription = "移出清单", tint = Color.White, modifier = Modifier.size(13.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (connectOpen) {
        TraktConnectDialog(
            traktClient = traktClient,
            status = traktStatus,
            onConnected = { next ->
                traktStatus = next
                refreshNonce++
            },
            onStatusChanged = { next -> traktStatus = next },
            onDismiss = { connectOpen = false },
        )
    }

    if (confirmTraktLogout) {
        LiquidConfirmDialog(
            title = "退出 Trakt",
            message = "退出后将断开当前 Trakt 授权，确定要退出吗？",
            confirmText = "退出",
            cancelText = "取消",
            destructive = true,
            onConfirm = {
                confirmTraktLogout = false
                scope.launch {
                    traktStatus = traktClient.disconnect()
                }
            },
            onDismiss = { confirmTraktLogout = false },
        )
    }

    if (historyOpen) {
        TraktHistoryDialog(
            traktClient = traktClient,
            onDismiss = { historyOpen = false },
        )
    }

    if (bgmSettingsOpen) {
        BgmSettingsDialog(
            bgmClient = bgmClient,
            acct = bgmAcct,
            stats = bgmStats,
            onAccountChanged = { nextAcct, nextStats ->
                bgmAcct = nextAcct
                bgmStats = nextStats
            },
            onDismiss = { bgmSettingsOpen = false },
        )
    }
}

@Composable
private fun SmallActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, null, tint = palette.text0, modifier = Modifier.size(13.dp))
        Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = palette.text0)
    }
}

@Composable
private fun TrackStatCell(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f))
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(value, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = palette.text0)
        Text(label, fontSize = 10.5.sp, color = palette.text2)
    }
}

private fun toLocalYmd(isoOrYmd: String): String {
    val s = isoOrYmd.trim()
    if (s.length <= 10) return s.take(10)
    return runCatching {
        Instant.parse(s).atZone(ZoneId.systemDefault()).toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
    }.getOrElse { s.take(10) }
}

private fun formatAirClock(isoOrYmd: String): String {
    val s = isoOrYmd.trim()
    if (s.length <= 10) return ""
    return runCatching {
        val t = Instant.parse(s).atZone(ZoneId.systemDefault()).toLocalTime()
        "%02d:%02d".format(t.hour, t.minute)
    }.getOrDefault("")
}
