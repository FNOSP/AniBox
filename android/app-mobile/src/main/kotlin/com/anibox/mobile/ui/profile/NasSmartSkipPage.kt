package com.anibox.mobile.ui.profile

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun formatSec(sec: Double): String {
    if (!sec.isFinite() || sec <= 0.0) return "--:--"
    val total = kotlin.math.round(sec).toInt()
    return "%02d:%02d".format(total / 60, total % 60)
}

private fun formatRange(start: Double, end: Double): String =
    if (end > start) "${formatSec(start)} - ${formatSec(end)}" else "未检出"

private fun parseTimeText(raw: String): Double? {
    val s = raw.trim()
    if (s.isEmpty() || s == "--:--") return 0.0
    if (s.contains(":")) {
        val parts = s.split(":").map { it.trim().toDoubleOrNull() ?: return null }
        if (parts.any { it < 0 }) return null
        return when (parts.size) {
            2 -> parts[0] * 60.0 + parts[1]
            3 -> parts[0] * 3600.0 + parts[1] * 60.0 + parts[2]
            else -> null
        }
    }
    return s.toDoubleOrNull()?.takeIf { it >= 0.0 }
}

private fun statusLabel(st: String): String = when (st) {
    "PENDING" -> "排队中"
    "RUNNING" -> "分析中"
    "COMPLETED" -> "已完成"
    "FAILED" -> "失败"
    else -> st.ifBlank { "空闲" }
}

private fun normalizeTitleKey(raw: String): String =
    raw.lowercase()
        .replace(Regex("[\\s·•・:：\\-—_()（）\\[\\]【】]"), "")
        .trim()

private fun NasServiceStore.RemoteLocalSeries.totalEpisodes(): Int =
    seasons.sumOf { it.episodeCount }

private fun NasServiceStore.RemoteLocalSeries.analyzedEpisodes(): Int =
    seasons.sumOf { it.analyzedCount }

private fun NasServiceStore.RemoteLocalSeries.analysisCategory(): LocalSeriesFilter {
    val total = totalEpisodes()
    val done = analyzedEpisodes()
    return when {
        done <= 0 -> LocalSeriesFilter.UNANALYZED
        total > 0 && done >= total -> LocalSeriesFilter.ANALYZED
        else -> LocalSeriesFilter.PARTIAL
    }
}

/**
 * 手机端「NAS 片头片尾分析」二级管理页（左封面右数据布局 + 单行液态玻璃分段栏 + 筛选与排序）。
 */
@Composable
fun NasSmartSkipPage(
    session: FnSession? = null,
    repository: FnMediaRepository? = null,
    onOpenNasSettings: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val store = remember(context) { NasServiceStore(context) }

    var tab by remember { mutableStateOf(MobileSkipTab.LOCAL) }
    var localFilter by remember { mutableStateOf(LocalSeriesFilter.ALL) }
    var localSort by remember { mutableStateOf(LocalSeriesSort.UNANALYZED_FIRST) }

    var snap by remember { mutableStateOf<NasServiceStore.RemoteSkipListSnapshot?>(null) }
    var localSeries by remember { mutableStateOf<List<NasServiceStore.RemoteLocalSeries>>(emptyList()) }
    var excludedSeries by remember { mutableStateOf<List<NasServiceStore.RemoteExcludedSeries>>(emptyList()) }
    var posterByGuid by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var posterByTitle by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    var loading by remember { mutableStateOf(true) }
    var scanning by remember { mutableStateOf(false) }
    var connectErr by remember { mutableStateOf<String?>(null) }
    var expandedGroups by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var expandedSeries by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    var editingEp by remember { mutableStateOf<String?>(null) }
    var editSeasonGuid by remember { mutableStateOf("") }
    var editIntroStart by remember { mutableStateOf("00:00") }
    var editIntroEnd by remember { mutableStateOf("00:00") }
    var editCreditsStart by remember { mutableStateOf("00:00") }
    var editCreditsEnd by remember { mutableStateOf("00:00") }
    var editApplySeason by remember { mutableStateOf(false) }

    fun toast(msg: String) {
        AniBoxToast.show(msg)
    }

    fun resolvePoster(guid: String, title: String): String? {
        if (guid.isNotBlank()) {
            posterByGuid[guid]?.let { return it }
        }
        val key = normalizeTitleKey(title)
        if (key.isNotEmpty()) {
            posterByTitle[key]?.let { return it }
        }
        return null
    }

    fun reloadList(silent: Boolean = false) {
        scope.launch {
            if (!silent) loading = true
            store.fetchAnalysisList().onSuccess {
                snap = it
                connectErr = null
            }.onFailure { e ->
                if (!silent) connectErr = e.message ?: "连接 NAS 失败"
            }
            if (!silent) loading = false
        }
    }

    fun runScan(force: Boolean = false, silent: Boolean = false) {
        scope.launch {
            scanning = true
            store.scanLocalSeries(force = force).onSuccess { res ->
                localSeries = res.localSeries
                excludedSeries = res.excludedSeries
                connectErr = null
                if (!silent) toast("本地 ${res.localSeries.size} 部，已排除网盘 ${res.excludedSeries.size} 部")
            }.onFailure { e ->
                if (!silent) toast(e.message ?: "扫描失败")
            }
            scanning = false
        }
    }

    // 加载飞牛媒体库海报映射（仅走本地缓存，秒级命中）
    LaunchedEffect(session?.token, repository) {
        if (session != null && repository != null) {
            runCatching {
                val items = repository.fetchAllLibraryItems(session, force = false)
                val byGuid = HashMap<String, String>(items.size)
                val byTitle = HashMap<String, String>(items.size)
                items.forEach { item ->
                    val p = item.posterPath?.takeIf { it.isNotBlank() }
                        ?: item.backdropPath?.takeIf { it.isNotBlank() }
                        ?: return@forEach
                    if (item.guid.isNotBlank()) byGuid[item.guid] = p
                    val tk = normalizeTitleKey(item.title)
                    if (tk.isNotEmpty() && !byTitle.containsKey(tk)) byTitle[tk] = p
                }
                posterByGuid = byGuid
                posterByTitle = byTitle
            }
        }
    }

    LaunchedEffect(Unit) {
        reloadList(false)
        runScan(false, true)
    }

    val hasActiveTask = snap?.tasks?.any { it.status == "PENDING" || it.status == "RUNNING" } == true
    LaunchedEffect(hasActiveTask) {
        while (hasActiveTask) {
            delay(2500)
            store.fetchAnalysisList().onSuccess { snap = it }
        }
    }

    val filterCounts = remember(localSeries) {
        val unanalyzed = localSeries.count { it.analysisCategory() == LocalSeriesFilter.UNANALYZED }
        val analyzed = localSeries.count { it.analysisCategory() == LocalSeriesFilter.ANALYZED }
        val partial = localSeries.count { it.analysisCategory() == LocalSeriesFilter.PARTIAL }
        mapOf(
            LocalSeriesFilter.ALL to localSeries.size,
            LocalSeriesFilter.UNANALYZED to unanalyzed,
            LocalSeriesFilter.ANALYZED to analyzed,
            LocalSeriesFilter.PARTIAL to partial,
        )
    }

    val displayedLocalSeries = remember(localSeries, localFilter, localSort) {
        val filtered = when (localFilter) {
            LocalSeriesFilter.ALL -> localSeries
            else -> localSeries.filter { it.analysisCategory() == localFilter }
        }
        when (localSort) {
            LocalSeriesSort.UNANALYZED_FIRST -> filtered.sortedWith(
                compareBy<NasServiceStore.RemoteLocalSeries> {
                    when (it.analysisCategory()) {
                        LocalSeriesFilter.UNANALYZED -> 0
                        LocalSeriesFilter.PARTIAL -> 1
                        LocalSeriesFilter.ANALYZED -> 2
                        else -> 3
                    }
                }.thenByDescending { it.totalEpisodes() },
            )
            LocalSeriesSort.ANALYZED_FIRST -> filtered.sortedWith(
                compareBy<NasServiceStore.RemoteLocalSeries> {
                    when (it.analysisCategory()) {
                        LocalSeriesFilter.ANALYZED -> 0
                        LocalSeriesFilter.PARTIAL -> 1
                        LocalSeriesFilter.UNANALYZED -> 2
                        else -> 3
                    }
                }.thenByDescending { it.analyzedEpisodes() },
            )
            LocalSeriesSort.EPISODE_DESC -> filtered.sortedByDescending { it.totalEpisodes() }
            LocalSeriesSort.TITLE_ASC -> filtered.sortedBy { it.title }
        }
    }

    ProfileSubPageScaffold(
        title = "片头片尾分析",
        onBack = onDismiss,
    ) {
        if (connectErr != null) {
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "尚未连接 NAS 增强服务",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Text(text = connectErr.orEmpty(), fontSize = 12.sp, color = palette.text1)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.primary)
                            .clickable { onOpenNasSettings() }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    ) {
                        Text("前往配置 NAS 授权码", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                }
            }
            return@ProfileSubPageScaffold
        }

        // 重新设计的顶部状态条 + 单行液态玻璃分段栏
        NasSmartSkipHeaderCard(
            ffmpegReady = snap?.ffmpegReady == true,
            scanning = scanning,
            loading = loading,
            activeTab = tab,
            localCount = localSeries.size,
            resultCount = snap?.segments?.size ?: 0,
            excludedCount = excludedSeries.size,
            onSelectTab = { tab = it },
            onScan = { runScan(force = true, silent = false) },
            onRefresh = { reloadList(false) },
        )

        when (tab) {
            MobileSkipTab.LOCAL -> {
                if (localSeries.isNotEmpty()) {
                    NasSmartSkipFilterSortBar(
                        filter = localFilter,
                        sort = localSort,
                        counts = filterCounts,
                        onSelectFilter = { localFilter = it },
                        onSelectSort = { localSort = it },
                    )
                }

                if (scanning && localSeries.isEmpty()) {
                    SettingsGroupCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(10.dp))
                            Text("正在筛选 NAS 本地硬盘剧集…", fontSize = 13.sp, color = palette.text1)
                        }
                    }
                } else if (localSeries.isEmpty()) {
                    SettingsGroupCard {
                        Text(
                            text = "未发现可分析的 NAS 本地多集剧集（网盘 / STRM 已自动排除）",
                            fontSize = 13.sp,
                            color = palette.text1,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                } else if (displayedLocalSeries.isEmpty()) {
                    SettingsGroupCard {
                        Text(
                            text = "当前筛选「${localFilter.label}」下暂无剧集",
                            fontSize = 13.sp,
                            color = palette.text1,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                } else {
                    val taskMap = snap?.tasks?.associateBy { it.guid }.orEmpty()
                    val primaryBtnBg = if (palette.isDark) Color(0xFFF2F2F2) else Color(0xFF1C1D1B)
                    val primaryBtnFg = if (palette.isDark) Color(0xFF141413) else Color.White

                    displayedLocalSeries.forEach { series ->
                        val totalEp = series.totalEpisodes()
                        val doneEp = series.analyzedEpisodes()
                        val ratio = if (totalEp > 0) (doneEp.toFloat() / totalEp).coerceIn(0f, 1f) else 0f
                        val cat = series.analysisCategory()
                        val statusText = when (cat) {
                            LocalSeriesFilter.ANALYZED -> "已分析"
                            LocalSeriesFilter.PARTIAL -> "部分分析"
                            else -> "未分析"
                        }
                        val statusColor = when (cat) {
                            LocalSeriesFilter.ANALYZED -> Color(0xFF30D158)
                            LocalSeriesFilter.PARTIAL -> Color(0xFFFF9F0A)
                            else -> palette.text2
                        }
                        val isMultiSeason = series.seasons.size > 1
                        val seriesKey = series.seriesGuid.ifBlank { series.title }
                        val isExpanded = expandedSeries[seriesKey] == true
                        val expandArrowRot by animateFloatAsState(
                            targetValue = if (isExpanded) 180f else 0f,
                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
                            label = "series_expand_$seriesKey",
                        )

                        SettingsGroupCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                // 严格 1:2 比例：封面占 1 份，右边数据占 2 份
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    NasSmartSkipPosterThumb(
                                        title = series.title,
                                        posterPath = resolvePoster(series.seriesGuid, series.title),
                                        repository = repository,
                                        session = session,
                                        cornerRadius = 11.dp,
                                        modifier = Modifier.weight(1f),
                                    )

                                    Column(
                                        modifier = Modifier.weight(2f),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = series.title,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = palette.text0,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(statusColor.copy(alpha = 0.14f))
                                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = statusText,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = statusColor,
                                                )
                                            }
                                        }

                                        // 年份 / 季数 / 文件系统 + 集数进度
                                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                val meta = buildList {
                                                    if (series.year.isNotBlank()) add(series.year)
                                                    add("${series.seasons.size} 季")
                                                    add(series.fsType.ifBlank { "local" })
                                                }.joinToString("  ")
                                                Text(meta, fontSize = 11.5.sp, color = palette.text2)
                                                Text(
                                                    text = "$doneEp / $totalEp 集",
                                                    fontSize = 11.5.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Medium,
                                                    color = palette.text1,
                                                )
                                            }
                                            LinearProgressIndicator(
                                                progress = { ratio },
                                                color = statusColor,
                                                trackColor = palette.bg2.copy(alpha = 0.65f),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(4.dp)
                                                    .clip(RoundedCornerShape(99.dp)),
                                            )
                                        }

                                        // 底部操作：单季直接分析，多季默认折叠显示展开按钮
                                        if (!isMultiSeason) {
                                            val sea = series.seasons.firstOrNull()
                                            if (sea != null) {
                                                val task = taskMap[sea.seasonGuid]
                                                val running = task?.status == "PENDING" || task?.status == "RUNNING"
                                                val isPrimaryBtn = sea.analyzedCount == 0 && !running
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = if (running && task != null) {
                                                            "${statusLabel(task.status)} ${task.progress}%"
                                                        } else {
                                                            sea.title
                                                        },
                                                        fontSize = 12.sp,
                                                        color = if (running) palette.primary else palette.text2,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    Spacer(Modifier.width(8.dp))
                                                    Box(
                                                        modifier = Modifier
                                                            .glasmioPressScale(0.95f)
                                                            .clip(RoundedCornerShape(999.dp))
                                                            .background(if (isPrimaryBtn) primaryBtnBg else palette.bg2)
                                                            .clickable(enabled = !running && snap?.ffmpegReady == true) {
                                                                scope.launch {
                                                                    store.analyzeSeason(
                                                                        seasonGuid = sea.seasonGuid,
                                                                        seriesTitle = series.title,
                                                                        seasonTitle = sea.title,
                                                                        force = sea.analyzedCount > 0,
                                                                    ).onSuccess { cnt ->
                                                                        toast("已入队分析（本地 $cnt 集）")
                                                                        reloadList(true)
                                                                    }.onFailure { e ->
                                                                        toast(e.message ?: "提交失败")
                                                                    }
                                                                }
                                                            }
                                                            .padding(horizontal = 14.dp, vertical = 6.dp),
                                                    ) {
                                                        Text(
                                                            text = if (running) "${task?.progress ?: 0}%" else if (sea.analyzedCount > 0) "重扫" else "分析",
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = if (isPrimaryBtn) primaryBtnFg else palette.text0,
                                                        )
                                                    }
                                                }
                                            }
                                        } else {
                                            val activeSeasonTask = series.seasons.firstNotNullOfOrNull { s ->
                                                taskMap[s.seasonGuid]?.takeIf { it.status == "PENDING" || it.status == "RUNNING" }
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .glasmioPressScale(0.97f)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(palette.bg2.copy(alpha = 0.65f))
                                                    .clickable {
                                                        expandedSeries = expandedSeries + (seriesKey to !isExpanded)
                                                    }
                                                    .padding(horizontal = 11.dp, vertical = 7.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = if (activeSeasonTask != null) {
                                                        "${statusLabel(activeSeasonTask.status)} ${activeSeasonTask.progress}%"
                                                    } else if (isExpanded) {
                                                        "收起 ${series.seasons.size} 季"
                                                    } else {
                                                        "展开 ${series.seasons.size} 季"
                                                    },
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = if (activeSeasonTask != null) palette.primary else palette.text0,
                                                )
                                                Icon(
                                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                                    contentDescription = null,
                                                    tint = palette.text2,
                                                    modifier = Modifier
                                                        .size(16.dp)
                                                        .graphicsLayer { rotationZ = expandArrowRot },
                                                )
                                            }
                                        }
                                    }
                                }

                                // 多季剧集展开区（全宽紧凑列表，不再把封面下方拉出空洞）
                                if (isMultiSeason) {
                                    AnimatedVisibility(
                                        visible = isExpanded,
                                        enter = fadeIn(tween(180)) + expandVertically(
                                            animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
                                            expandFrom = Alignment.Top,
                                        ),
                                        exit = fadeOut(tween(140)) + shrinkVertically(
                                            animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
                                            shrinkTowards = Alignment.Top,
                                        ),
                                    ) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            HorizontalDivider(
                                                color = palette.divider.copy(alpha = 0.5f),
                                                modifier = Modifier.padding(bottom = 2.dp),
                                            )
                                            series.seasons.forEach { sea ->
                                                val task = taskMap[sea.seasonGuid]
                                                val running = task?.status == "PENDING" || task?.status == "RUNNING"
                                                val isPrimaryBtn = sea.analyzedCount == 0 && !running
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(9.dp))
                                                        .background(palette.bg2.copy(alpha = 0.45f))
                                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = sea.title,
                                                            fontSize = 12.5.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            color = palette.text0,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Text(
                                                            text = if (running && task != null) {
                                                                "${statusLabel(task.status)} ${task.progress}%"
                                                            } else {
                                                                "已分析 ${sea.analyzedCount}/${sea.episodeCount} 集"
                                                            },
                                                            fontSize = 11.sp,
                                                            color = if (running) palette.primary else palette.text2,
                                                        )
                                                    }
                                                    Spacer(Modifier.width(8.dp))
                                                    Box(
                                                        modifier = Modifier
                                                            .glasmioPressScale(0.95f)
                                                            .clip(RoundedCornerShape(999.dp))
                                                            .background(if (isPrimaryBtn) primaryBtnBg else palette.bg2)
                                                            .clickable(enabled = !running && snap?.ffmpegReady == true) {
                                                                scope.launch {
                                                                    store.analyzeSeason(
                                                                        seasonGuid = sea.seasonGuid,
                                                                        seriesTitle = series.title,
                                                                        seasonTitle = sea.title,
                                                                        force = sea.analyzedCount > 0,
                                                                    ).onSuccess { cnt ->
                                                                        toast("已入队分析（本地 $cnt 集）")
                                                                        reloadList(true)
                                                                    }.onFailure { e ->
                                                                        toast(e.message ?: "提交失败")
                                                                    }
                                                                }
                                                            }
                                                            .padding(horizontal = 12.dp, vertical = 5.dp),
                                                    ) {
                                                        Text(
                                                            text = if (running) "${task?.progress ?: 0}%" else if (sea.analyzedCount > 0) "重扫" else "分析",
                                                            fontSize = 11.5.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = if (isPrimaryBtn) primaryBtnFg else palette.text0,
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
                }
            }

            MobileSkipTab.RESULTS -> {
                val tasks = snap?.tasks.orEmpty()
                if (tasks.isNotEmpty()) {
                    Column {
                        SettingsSectionTitle("最近分析任务")
                        SettingsGroupCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                tasks.forEach { t ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = t.title.ifBlank { t.guid },
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = palette.text0,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Text(
                                                text = "${statusLabel(t.status)} ${t.progress}%",
                                                fontSize = 12.sp,
                                                color = palette.primary,
                                            )
                                        }
                                        LinearProgressIndicator(
                                            progress = { (t.progress.coerceIn(0, 100)) / 100f },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                                .clip(RoundedCornerShape(99.dp)),
                                        )
                                        if (t.message.isNotBlank()) {
                                            Text(t.message, fontSize = 11.sp, color = palette.text1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                val groups = (snap?.segments.orEmpty()).groupBy {
                    it.seasonGuid.ifBlank { it.seriesTitle.ifBlank { it.episodeGuid } }
                }
                SettingsSectionTitle("已分析分段明细（${snap?.segments?.size ?: 0} 集）")
                if (groups.isEmpty()) {
                    SettingsGroupCard {
                        Text(
                            text = "暂无已缓存的片头片尾分段",
                            fontSize = 13.sp,
                            color = palette.text1,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                } else {
                    groups.forEach { (key, list) ->
                        val first = list.first()
                        val seriesName = first.seriesTitle.ifBlank { "剧集分组 ${key.take(8)}" }
                        val seasonName = first.seasonTitle
                        val expanded = expandedGroups[key] == true
                        val introHit = list.count { it.introEnd > it.introStart }
                        val outroHit = list.count { it.creditsEnd > it.creditsStart }

                        SettingsGroupCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                // 严格 1:2 比例：左封面 1 份 + 右结果数据 2 份
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    NasSmartSkipPosterThumb(
                                        title = seriesName,
                                        posterPath = resolvePoster(first.seasonGuid, seriesName),
                                        repository = repository,
                                        session = session,
                                        cornerRadius = 11.dp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Column(
                                        modifier = Modifier.weight(2f),
                                        verticalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        Text(
                                            text = seriesName,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.text0,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (seasonName.isNotBlank()) {
                                            Text(
                                                text = seasonName,
                                                fontSize = 12.sp,
                                                color = palette.text2,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                text = "片头 $introHit/${list.size}",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = Color(0xFF30D158),
                                            )
                                            Text(
                                                text = "片尾 $outroHit/${list.size}",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = palette.primary,
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Box(
                                                modifier = Modifier
                                                    .glasmioPressScale(0.95f)
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(palette.bg2.copy(alpha = 0.75f))
                                                    .clickable {
                                                        expandedGroups = expandedGroups + (key to !expanded)
                                                    }
                                                    .padding(horizontal = 11.dp, vertical = 5.dp),
                                            ) {
                                                Text(
                                                    text = if (expanded) "收起明细" else "查看 / 微调",
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = palette.text0,
                                                )
                                            }
                                            if (first.seasonGuid.isNotBlank()) {
                                                Box(
                                                    modifier = Modifier
                                                        .glasmioPressScale(0.95f)
                                                        .clip(RoundedCornerShape(999.dp))
                                                        .background(Color(0xFFFF453A).copy(alpha = 0.12f))
                                                        .clickable {
                                                            scope.launch {
                                                                store.deleteSkipCache(seasonGuid = first.seasonGuid).onSuccess {
                                                                    toast("已清除本季缓存")
                                                                    reloadList(true)
                                                                }
                                                            }
                                                        }
                                                        .padding(horizontal = 11.dp, vertical = 5.dp),
                                                ) {
                                                    Text("清除本季", fontSize = 11.5.sp, color = Color(0xFFFF453A))
                                                }
                                            }
                                        }
                                    }
                                }

                                if (expanded) {
                                    HorizontalDivider(color = palette.divider.copy(alpha = 0.5f))
                                    list.forEach { seg ->
                                        val isEditing = editingEp == seg.episodeGuid
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(palette.bg2.copy(alpha = 0.5f))
                                                .padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = if (seg.episodeNumber > 0) "第 ${seg.episodeNumber} 集" else seg.episodeGuid.take(8),
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = palette.text0,
                                                )
                                                Text(
                                                    text = if (isEditing) "收起" else "编辑",
                                                    fontSize = 12.sp,
                                                    color = palette.primary,
                                                    modifier = Modifier.clickable {
                                                        if (isEditing) {
                                                            editingEp = null
                                                        } else {
                                                            editingEp = seg.episodeGuid
                                                            editSeasonGuid = seg.seasonGuid
                                                            editIntroStart = formatSec(seg.introStart).replace("--:--", "00:00")
                                                            editIntroEnd = formatSec(seg.introEnd).replace("--:--", "00:00")
                                                            editCreditsStart = formatSec(seg.creditsStart).replace("--:--", "00:00")
                                                            editCreditsEnd = formatSec(seg.creditsEnd).replace("--:--", "00:00")
                                                            editApplySeason = false
                                                        }
                                                    },
                                                )
                                            }
                                            Text(
                                                text = "片头 ${formatRange(seg.introStart, seg.introEnd)}  |  片尾 ${formatRange(seg.creditsStart, seg.creditsEnd)}",
                                                fontSize = 12.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = palette.text1,
                                            )

                                            if (isEditing) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    OutlinedTextField(
                                                        value = editIntroStart,
                                                        onValueChange = { editIntroStart = it },
                                                        label = { Text("片头开始", fontSize = 11.sp) },
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    OutlinedTextField(
                                                        value = editIntroEnd,
                                                        onValueChange = { editIntroEnd = it },
                                                        label = { Text("片头结束", fontSize = 11.sp) },
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                }
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    OutlinedTextField(
                                                        value = editCreditsStart,
                                                        onValueChange = { editCreditsStart = it },
                                                        label = { Text("片尾开始", fontSize = 11.sp) },
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    OutlinedTextField(
                                                        value = editCreditsEnd,
                                                        onValueChange = { editCreditsEnd = it },
                                                        label = { Text("片尾结束", fontSize = 11.sp) },
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                }
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                ) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Checkbox(
                                                            checked = editApplySeason,
                                                            onCheckedChange = { editApplySeason = it },
                                                        )
                                                        Text("同步本季全部", fontSize = 12.sp, color = palette.text0)
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(palette.primary)
                                                            .clickable {
                                                                val is0 = parseTimeText(editIntroStart)
                                                                val ie0 = parseTimeText(editIntroEnd)
                                                                val cs0 = parseTimeText(editCreditsStart)
                                                                val ce0 = parseTimeText(editCreditsEnd)
                                                                if (is0 == null || ie0 == null || cs0 == null || ce0 == null) {
                                                                    toast("请输入正确时间格式（如 01:30）")
                                                                    return@clickable
                                                                }
                                                                scope.launch {
                                                                    store.updateSegment(
                                                                        episodeGuid = seg.episodeGuid,
                                                                        seasonGuid = editSeasonGuid,
                                                                        introStart = is0,
                                                                        introEnd = ie0,
                                                                        creditsStart = cs0,
                                                                        creditsEnd = ce0,
                                                                        applyToSeason = editApplySeason,
                                                                    ).onSuccess { cnt ->
                                                                        editingEp = null
                                                                        toast("已保存（更新 $cnt 集）")
                                                                        reloadList(true)
                                                                    }.onFailure { e ->
                                                                        toast(e.message ?: "保存失败")
                                                                    }
                                                                }
                                                            }
                                                            .padding(horizontal = 12.dp, vertical = 7.dp),
                                                    ) {
                                                        Text("保存微调", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            MobileSkipTab.EXCLUDED -> {
                if (excludedSeries.isEmpty()) {
                    SettingsGroupCard {
                        Text(
                            text = "当前没有被排除的网盘或远程挂载剧集",
                            fontSize = 13.sp,
                            color = palette.text1,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                } else {
                    excludedSeries.forEach { ex ->
                        SettingsGroupCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                NasSmartSkipPosterThumb(
                                    title = ex.title,
                                    posterPath = resolvePoster(ex.seriesGuid, ex.title),
                                    repository = repository,
                                    session = session,
                                    width = 48.dp,
                                    height = 68.dp,
                                    cornerRadius = 8.dp,
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = ex.title,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.text0,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = ex.reason,
                                        fontSize = 12.sp,
                                        color = palette.text2,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            MobileSkipTab.SETTINGS -> {
                val rcfg = snap?.config ?: NasServiceStore.RemoteSmartSkipConfig()
                fun patchRemote(next: NasServiceStore.RemoteSmartSkipConfig) {
                    snap = snap?.copy(config = next)
                    scope.launch {
                        store.saveRemoteSmartSkipConfig(next).onSuccess { saved ->
                            snap = snap?.copy(config = saved)
                        }.onFailure { e ->
                            toast(e.message ?: "保存失败")
                            reloadList(true)
                        }
                    }
                }

                SettingsSectionTitle("NAS 跳过策略与分析计划")
                SettingsGroupCard {
                    MobileSkipSwitchRow("启用 NAS 本地分析结果", rcfg.enabled) {
                        patchRemote(rcfg.copy(enabled = it))
                    }
                    MobileSkipSwitchRow("跳过片头", rcfg.skipIntro) {
                        patchRemote(rcfg.copy(skipIntro = it))
                    }
                    MobileSkipSwitchRow("跳过片尾", rcfg.skipCredits) {
                        patchRemote(rcfg.copy(skipCredits = it))
                    }
                    MobileSkipSwitchRow("自动跳过", rcfg.autoSkip) {
                        patchRemote(rcfg.copy(autoSkip = it))
                    }
                    MobileSkipSwitchRow("定时扫描分析新增本地剧集", rcfg.scheduleEnabled) {
                        patchRemote(rcfg.copy(scheduleEnabled = it))
                    }
                    MobileSkipSwitchRow("播放本地剧集时后台自动分析", rcfg.autoAnalyzeOnPlay) {
                        patchRemote(rcfg.copy(autoAnalyzeOnPlay = it))
                    }
                }

                if ((snap?.segments?.size ?: 0) > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFFF453A).copy(alpha = 0.14f))
                            .clickable {
                                scope.launch {
                                    store.clearAllSkipCache().onSuccess {
                                        toast("已清空全部片头片尾缓存")
                                        reloadList(true)
                                    }
                                }
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("清空全部片头片尾缓存", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFFF453A))
                    }
                }
            }
        }
    }
}

@Composable
private fun MobileSkipSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, fontSize = 14.sp, color = palette.text0, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = palette.primary),
        )
    }
}
