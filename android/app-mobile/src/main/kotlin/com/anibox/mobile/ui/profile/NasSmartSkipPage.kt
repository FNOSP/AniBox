package com.anibox.mobile.ui.profile

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class MobileSkipTab(val label: String) {
    LOCAL("本地剧集"),
    RESULTS("任务与结果"),
    EXCLUDED("已排除网盘"),
    SETTINGS("跳过设置"),
}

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

/**
 * 手机端「NAS 片头片尾分析」二级管理页（与 Web / 桌面端全功能同步）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NasSmartSkipPage(
    onOpenNasSettings: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val store = remember(context) { NasServiceStore(context) }

    var tab by remember { mutableStateOf(MobileSkipTab.LOCAL) }
    var snap by remember { mutableStateOf<NasServiceStore.RemoteSkipListSnapshot?>(null) }
    var localSeries by remember { mutableStateOf<List<NasServiceStore.RemoteLocalSeries>>(emptyList()) }
    var excludedSeries by remember { mutableStateOf<List<NasServiceStore.RemoteExcludedSeries>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var scanning by remember { mutableStateOf(false) }
    var connectErr by remember { mutableStateOf<String?>(null) }
    var expandedGroups by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    var editingEp by remember { mutableStateOf<String?>(null) }
    var editSeasonGuid by remember { mutableStateOf("") }
    var editIntroStart by remember { mutableStateOf("00:00") }
    var editIntroEnd by remember { mutableStateOf("00:00") }
    var editCreditsStart by remember { mutableStateOf("00:00") }
    var editCreditsEnd by remember { mutableStateOf("00:00") }
    var editApplySeason by remember { mutableStateOf(false) }

    fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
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

    ProfileSubPageScaffold(
        title = "NAS 片头片尾分析",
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

        // 顶部状态概览 + 分页胶囊
        SettingsGroupCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (snap?.ffmpegReady == true) "NAS ffmpeg 已就绪" else "NAS 未检测到 ffmpeg",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (snap?.ffmpegReady == true) Color(0xFF30D158) else Color(0xFFFF9F0A),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.bg2.copy(alpha = 0.8f))
                                .clickable(enabled = !scanning) { runScan(force = true, silent = false) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(if (scanning) "筛选中…" else "重新扫描", fontSize = 12.sp, color = palette.text0)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.bg2.copy(alpha = 0.8f))
                                .clickable(enabled = !loading) { reloadList(false) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text("刷新", fontSize = 12.sp, color = palette.text0)
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MobileSkipTab.entries.forEach { item ->
                        val active = tab == item
                        val badge = when (item) {
                            MobileSkipTab.LOCAL -> " ${localSeries.size}"
                            MobileSkipTab.RESULTS -> " ${snap?.segments?.size ?: 0}"
                            MobileSkipTab.EXCLUDED -> " ${excludedSeries.size}"
                            MobileSkipTab.SETTINGS -> ""
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) palette.primary else palette.bg2.copy(alpha = 0.7f))
                                .clickable { tab = item }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "${item.label}$badge",
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) Color.White else palette.text0,
                            )
                        }
                    }
                }
            }
        }

        when (tab) {
            MobileSkipTab.LOCAL -> {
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
                } else {
                    val taskMap = snap?.tasks?.associateBy { it.guid }.orEmpty()
                    localSeries.forEach { series ->
                        SettingsGroupCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = series.title,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.text0,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = series.fsType.ifBlank { "local" },
                                        fontSize = 11.sp,
                                        color = Color(0xFF30D158),
                                    )
                                }
                                series.seasons.forEach { sea ->
                                    val task = taskMap[sea.seasonGuid]
                                    val running = task?.status == "PENDING" || task?.status == "RUNNING"
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${sea.title}（已分析 ${sea.analyzedCount}/${sea.episodeCount} 集）",
                                                fontSize = 12.sp,
                                                color = palette.text1,
                                            )
                                            if (running && task != null) {
                                                Text(
                                                    text = "${statusLabel(task.status)} ${task.progress}%",
                                                    fontSize = 11.sp,
                                                    color = palette.primary,
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (sea.analyzedCount == 0) palette.primary else palette.bg2)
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
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Text(
                                                text = if (running) "${task?.progress ?: 0}%" else if (sea.analyzedCount > 0) "重扫" else "分析",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = if (sea.analyzedCount == 0) Color.White else palette.text0,
                                            )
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
                        val title = listOf(first.seriesTitle, first.seasonTitle).filter { it.isNotBlank() }.joinToString(" / ")
                            .ifBlank { "剧集分组 ${key.take(8)}" }
                        val expanded = expandedGroups[key] == true
                        val introHit = list.count { it.introEnd > it.introStart }
                        val outroHit = list.count { it.creditsEnd > it.creditsStart }

                        SettingsGroupCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = palette.text0)
                                Text(
                                    text = "已分析 ${list.size} 集，片头 $introHit/${list.size}，片尾 $outroHit/${list.size}",
                                    fontSize = 12.sp,
                                    color = palette.text1,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(palette.primary.copy(alpha = 0.14f))
                                            .clickable {
                                                expandedGroups = expandedGroups + (key to !expanded)
                                            }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = if (expanded) "收起明细" else "展开查看 / 编辑",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.primary,
                                        )
                                    }
                                    if (first.seasonGuid.isNotBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Color(0xFFFF453A).copy(alpha = 0.12f))
                                                .clickable {
                                                    scope.launch {
                                                        store.deleteSkipCache(seasonGuid = first.seasonGuid).onSuccess {
                                                            toast("已清除本季缓存")
                                                            reloadList(true)
                                                        }
                                                    }
                                                }
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                        ) {
                                            Text("清除本季", fontSize = 12.sp, color = Color(0xFFFF453A))
                                        }
                                    }
                                }

                                if (expanded) {
                                    list.forEach { seg ->
                                        val isEditing = editingEp == seg.episodeGuid
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(palette.bg2.copy(alpha = 0.55f))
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
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            excludedSeries.forEach { ex ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(ex.title, fontSize = 13.sp, color = palette.text0, modifier = Modifier.weight(1f))
                                    Text(ex.reason, fontSize = 12.sp, color = palette.text1)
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
