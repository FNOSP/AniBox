package com.anibox.mobile.ui.profile

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.duanju.DuanjuDramaItem
import com.anibox.mobile.ui.duanju.DuanjuHistoryListContent
import com.anibox.mobile.ui.duanju.DuanjuPlaySession
import com.anibox.mobile.ui.duanju.DuanjuRepository
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.GlasmioMotion
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

private enum class HistoryFilter(val label: String) {
    ALL("全部"),
    SERIES("剧集"),
    MOVIE("电影"),
    FINISHED("已看完"),
}

private enum class HistoryViewMode {
    GRID,
    LIST,
}

private enum class HistoryTopTab(val label: String) {
    RECORDS("影视"),
    DUANJU("短剧"),
    BANGUMI("Bangumi"),
    TRAKT("Trakt"),
}

/**
 * 对齐桌面端 WatchHistoryView.tsx 的观影记录与统计页：
 * - 顶部操作栏：年度报告入口 + 纯图标无底板刷新
 * - 观影活跃度统计卡（累计部数、已看完、总时长、看完率）
 * - GitHub 风格观影活动热力图（近 16 周 × 7 天）
 * - 分类筛选胶囊 + 海报网格 / 紧凑列表双视图切换（均带平滑过渡）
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
    onPlayDuanju: (DuanjuPlaySession) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = AniBoxColors.palette
    val duanjuRepo = remember(context) { DuanjuRepository(context) }
    val duanjuRev by DuanjuRepository.historyRevision.collectAsState()
    var duanjuRecents by remember(duanjuRev) { mutableStateOf(duanjuRepo.loadRecents()) }
    var resumingDuanjuId by remember { mutableStateOf<String?>(null) }
    var topTab by remember { mutableStateOf(HistoryTopTab.RECORDS) }
    var filter by remember { mutableStateOf(HistoryFilter.ALL) }
    var viewMode by remember { mutableStateOf(HistoryViewMode.GRID) }
    var ratingTarget by remember { mutableStateOf<FnMediaItem?>(null) }
    var showReportPage by remember { mutableStateOf(false) }

    val finishedCount = remember(items) { items.count { it.progress >= 0.90f } }
    val watchingCount = (items.size - finishedCount).coerceAtLeast(0)
    val doneRate = if (items.isNotEmpty()) ((finishedCount * 100.0) / items.size).roundToInt() else 0
    val totalHours = remember(items) {
        items.sumOf { item ->
            when {
                item.watchedSec > 0.0 -> item.watchedSec
                item.durationSec > 0.0 && item.progress > 0f -> item.durationSec * item.progress
                else -> 0.0
            }
        } / 3600.0
    }

    val layout = LocalAniBoxLayout.current
    // 手机端近 16 周，平板端按屏幕宽度自动扩展至 26~36 周铺满整张卡片，消除右半边空白
    val weekCount = remember(layout.widthDp, layout.isTablet) {
        when {
            !layout.isTablet -> 16
            layout.widthDp >= 1080 -> 34
            layout.widthDp >= 860 -> 28
            else -> 24
        }
    }
    val heatWeeks = remember(items, weekCount) {
        val totalDays = weekCount * 7
        val counts = IntArray(totalDays)
        items.forEachIndexed { idx, item ->
            val slot = (totalDays - 1 - (idx * 2)).coerceIn(0, totalDays - 1)
            counts[slot] += if (item.progress >= 0.90f) 2 else 1
        }
        (0 until weekCount).map { w ->
            (0 until 7).map { d -> counts[w * 7 + d] }
        }
    }
    val activeHeatDays = remember(heatWeeks) { heatWeeks.flatten().count { it > 0 } }

    val filtered = remember(items, filter) {
        when (filter) {
            HistoryFilter.ALL -> items
            HistoryFilter.MOVIE -> items.filter { it.type.equals("Movie", ignoreCase = true) }
            HistoryFilter.SERIES -> items.filter { !it.type.equals("Movie", ignoreCase = true) }
            HistoryFilter.FINISHED -> items.filter { it.progress >= 0.90f }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ProfileSubPageScaffold(
            title = "观影记录",
            onBack = onDismiss,
            scrollable = false,
            trailingAction = {
                if (topTab == HistoryTopTab.RECORDS) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .glasmioPressScale(0.95f)
                                .clip(CircleShape)
                                .background(if (palette.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f))
                                .clickable { showReportPage = true }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = palette.text0,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "年度报告",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text0,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clickable(enabled = !loading, onClick = onRefresh),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (loading) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = palette.text0,
                                    modifier = Modifier.size(16.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "刷新",
                                    tint = palette.text0,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            },
        ) {
            // 顶部三段式切换栏：观影记录 / Bangumi / Trakt（平台同步统一收口在此）
            val segTrackBg = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
            val segActiveBg = if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color.White
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(segTrackBg)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                HistoryTopTab.entries.forEach { tab ->
                    val selected = topTab == tab
                    val bg by animateColorAsState(
                        targetValue = if (selected) segActiveBg else Color.Transparent,
                        animationSpec = tween(180),
                        label = "histTabBg_${tab.name}",
                    )
                    val fg by animateColorAsState(
                        targetValue = if (selected) palette.text0 else palette.text2,
                        animationSpec = tween(180),
                        label = "histTabFg_${tab.name}",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(bg)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { topTab = tab },
                            )
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = tab.label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = fg,
                        )
                    }
                }
            }

            AnimatedContent(
                targetState = topTab,
                transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                label = "historyTopTabSwitch",
            ) { activeTopTab ->
                when (activeTopTab) {
                    HistoryTopTab.DUANJU -> DuanjuHistoryListContent(
                        recents = duanjuRecents,
                        onResumeDrama = { drama ->
                            if (resumingDuanjuId != null) return@DuanjuHistoryListContent
                            resumingDuanjuId = drama.seriesId
                            scope.launch {
                                duanjuRepo.fetchDetail(drama).fold(
                                    onSuccess = { detail ->
                                        if (detail.episodes.isEmpty()) {
                                            AniBoxToast.show("暂无可播放剧集")
                                        } else {
                                            val idx = (drama.lastEpIndex ?: 0).coerceIn(0, detail.episodes.lastIndex)
                                            val startSec = if (drama.lastPositionSec > 3.0 &&
                                                (drama.lastDurationSec <= 0.0 || drama.lastPositionSec < drama.lastDurationSec - 5.0)
                                            ) {
                                                drama.lastPositionSec
                                            } else {
                                                0.0
                                            }
                                            val ep = detail.episodes[idx]
                                            duanjuRecents = duanjuRepo.recordRecent(
                                                drama = detail.drama,
                                                epIndex = idx,
                                                epTitle = ep.title,
                                                positionSec = startSec,
                                                durationSec = drama.lastDurationSec,
                                            )
                                            onDismiss()
                                            onPlayDuanju(
                                                DuanjuPlaySession(
                                                    seriesId = detail.drama.seriesId,
                                                    seriesTitle = detail.drama.title,
                                                    episodes = detail.episodes,
                                                    initialIndex = idx,
                                                    startPositionSec = startSec,
                                                ),
                                            )
                                        }
                                    },
                                    onFailure = { e ->
                                        AniBoxToast.show(e.message ?: "获取续播地址失败")
                                    },
                                )
                                resumingDuanjuId = null
                            }
                        },
                        onRemove = { sid -> duanjuRecents = duanjuRepo.removeRecent(sid) },
                        onClearAll = { duanjuRecents = duanjuRepo.clearRecents() },
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                        modifier = Modifier.fillMaxSize(),
                    )
                    HistoryTopTab.BANGUMI -> BangumiSyncTabContent(modifier = Modifier.fillMaxSize())
                    HistoryTopTab.TRAKT -> TraktSyncTabContent(
                        session = session,
                        repository = repository,
                        modifier = Modifier.fillMaxSize(),
                    )
                    HistoryTopTab.RECORDS -> LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                // 1. 观影活跃度统计卡（对齐桌面端 .hist-stats）
                item(key = "stats_card") {
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = "观影活跃度",
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.text0,
                                )
                                Text(
                                    text = "共 ${items.size} 部  已看完 $finishedCount  在看 $watchingCount",
                                    fontSize = 12.sp,
                                    color = palette.text2,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                HistoryMetricBlock(
                                    value = activeHeatDays.toString(),
                                    unit = "天",
                                    label = "活跃天数",
                                    modifier = Modifier.weight(1f),
                                )
                                HistoryMetricBlock(
                                    value = items.size.toString(),
                                    unit = "部",
                                    label = "累计作品",
                                    modifier = Modifier.weight(1f),
                                )
                                HistoryMetricBlock(
                                    value = String.format(Locale.US, "%.1f", totalHours),
                                    unit = "h",
                                    label = "观看时长",
                                    modifier = Modifier.weight(1f),
                                )
                                HistoryMetricBlock(
                                    value = "$doneRate",
                                    unit = "%",
                                    label = "看完率",
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                // 2. 观影活动热力图卡（对齐桌面端 .hist-heat）
                item(key = "heat_card") {
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "观影活动热力图",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.text0,
                                    )
                                    Text(
                                        text = "近 $weekCount 周  $activeHeatDays 天有观看",
                                        fontSize = 12.sp,
                                        color = palette.text2,
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text("少", fontSize = 11.sp, color = palette.text2)
                                    listOf(0, 1, 2, 3, 4).forEach { lvl ->
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(RoundedCornerShape(2.5.dp))
                                                .background(heatCellColor(lvl, palette.isDark)),
                                        )
                                    }
                                    Text("多", fontSize = 11.sp, color = palette.text2)
                                }
                            }

                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                val gap = 4.dp
                                val totalGap = gap * (heatWeeks.size - 1)
                                val cellSize = ((maxWidth - totalGap) / heatWeeks.size).coerceIn(10.dp, 18.dp)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(gap),
                                ) {
                                    heatWeeks.forEach { week ->
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(gap),
                                        ) {
                                            week.forEach { count ->
                                                val level = when {
                                                    count <= 0 -> 0
                                                    count == 1 -> 1
                                                    count == 2 -> 2
                                                    count == 3 -> 3
                                                    else -> 4
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(cellSize)
                                                        .clip(RoundedCornerShape(3.5.dp))
                                                        .background(heatCellColor(level, palette.isDark)),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. 筛选胶囊 + 海报网格 / 列表视图切换栏
                item(key = "filter_bar") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            HistoryFilter.entries.forEach { tab ->
                                val active = filter == tab
                                val bg by animateColorAsState(
                                    targetValue = if (active) palette.primary else if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.White,
                                    animationSpec = tween(180),
                                    label = "histFilterBg_${tab.name}",
                                )
                                val fg by animateColorAsState(
                                    targetValue = if (active) palette.primaryOn else palette.text1,
                                    animationSpec = tween(180),
                                    label = "histFilterFg_${tab.name}",
                                )
                                Box(
                                    modifier = Modifier
                                        .glasmioPressScale(0.95f)
                                        .clip(CircleShape)
                                        .background(bg)
                                        .clickable { filter = tab }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = tab.label,
                                        fontSize = 12.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        color = fg,
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.White)
                                .padding(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            listOf(
                                HistoryViewMode.GRID to Icons.Rounded.GridView,
                                HistoryViewMode.LIST to Icons.AutoMirrored.Rounded.ViewList,
                            ).forEach { (mode, icon) ->
                                val on = viewMode == mode
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (on) palette.primary else Color.Transparent)
                                        .clickable { viewMode = mode },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (on) palette.primaryOn else palette.text2,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. 观影作品列表 / 海报墙
                item(key = "history_content") {
                    AnimatedContent(
                        targetState = Pair(filter, viewMode),
                        transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                        label = "historyViewSwitch",
                    ) { (_, mode) ->
                        if (filtered.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(160.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (loading) "正在同步观影记录..." else "暂无符合条件的观影记录",
                                    fontSize = 13.sp,
                                    color = palette.text2,
                                )
                            }
                        } else if (mode == HistoryViewMode.GRID) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                filtered.chunked(3).forEach { rowItems ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        rowItems.forEach { item ->
                                            val targetGuid = item.parentGuid.ifBlank { item.guid }
                                            val rating = ratings[targetGuid] ?: ratings[item.guid]
                                            WatchHistoryPosterGridItem(
                                                item = item,
                                                session = session,
                                                repository = repository,
                                                rating = rating,
                                                onOpen = {
                                                    onDismiss()
                                                    onOpenDetail(targetGuid)
                                                },
                                                onRate = { ratingTarget = item },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        repeat(3 - rowItems.size) { Spacer(modifier = Modifier.weight(1f)) }
                                    }
                                }
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                filtered.forEach { item ->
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
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = showReportPage,
            enter = GlasmioMotion.pushEnter(),
            exit = GlasmioMotion.popExit(),
        ) {
            WatchReportPage(
                items = items,
                ratings = ratings,
                onBack = { showReportPage = false },
            )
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

private fun heatCellColor(level: Int, isDark: Boolean): Color = if (isDark) {
    when (level) {
        0 -> Color(0xFF252D3D)
        1 -> Color(0xFF1F4E35)
        2 -> Color(0xFF267347)
        3 -> Color(0xFF30A46C)
        else -> Color(0xFF4CC38A)
    }
} else {
    when (level) {
        0 -> Color(0xFFEBEDF2)
        1 -> Color(0xFFC4EED0)
        2 -> Color(0xFF7AD698)
        3 -> Color(0xFF38A964)
        else -> Color(0xFF1F7A45)
    }
}

@Composable
private fun HistoryMetricBlock(
    value: String,
    unit: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = value,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
            )
            Text(
                text = unit,
                fontSize = 11.sp,
                color = palette.text2,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        Text(text = label, fontSize = 11.sp, color = palette.text2)
    }
}

@Composable
private fun WatchHistoryPosterGridItem(
    item: FnMediaItem,
    session: FnSession?,
    repository: FnMediaRepository?,
    rating: WatchRatingEntry?,
    onOpen: () -> Unit,
    onRate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = modifier
            .glasmioPressScale(0.96f)
            .clickable(onClick = onOpen),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.bg2),
        ) {
            FnPosterImage(
                repository = repository,
                session = session,
                path = item.posterPath ?: item.backdropPath,
                width = 400,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (rating != null && rating.score > 0) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .clickable(onClick = onRate)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = Color(0xFFF5B731),
                        modifier = Modifier.size(10.dp),
                    )
                    Text(
                        text = "${rating.score}",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color.Black.copy(alpha = 0.35f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(item.progress.coerceIn(0f, 1f))
                        .background(if (item.progress >= 0.90f) palette.success else Color.White),
                )
            }
        }
        Text(
            text = item.title,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
            maxLines = 2,
            lineHeight = 16.sp,
            overflow = TextOverflow.Ellipsis,
        )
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
