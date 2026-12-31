package com.anibox.tv.ui.profile

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.model.MobilePlayTracer
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.network.DiagnosticsRedactor
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.diagnostics.TvCrashHistoryStore
import com.anibox.tv.diagnostics.TvDeviceCapabilityInspector
import com.anibox.tv.diagnostics.TvDiagnosticsCollector
import com.anibox.tv.diagnostics.TvDiagnosticsSnapshot
import com.anibox.tv.diagnostics.TvProbeResult
import com.anibox.tv.diagnostics.TvUiPerformanceSampler
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalFocusChain
import com.anibox.tv.ui.diagnostics.TvLogReportBus
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TV 端「问题诊断与检验」中心（完整移植手机端 DiagnosticsLabDialog + 手机扫码一键发工单）：
 * - Tab 0「异常与日志」：一键扫码联动手机发布日志、自动捕获报错列表（选中单条直接扫码上报）、设备与环境摘要、实时进程日志筛选查看；
 * - Tab 1「网络探活」：10 路全链路服务并行连通性与延迟检验，结果自动并入上报日志；
 * - Tab 2「硬件与播放检验」：HDR/刷新率硬件能力、MediaCodec 解码器检验、15 秒界面流畅度采样、6 路主流格式测试流一键真机试播。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvProfileDiagnosticsPane(
    session: FnSession?,
    onLaunchDirectTestPlay: (PlaybackRequest) -> Unit,
    onStartHomePerfSample: () -> Unit,
) {
    val context = LocalContext.current
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val playerPrefs by container.prefStore.playerPrefs.collectAsState()
    val crashRecords by TvCrashHistoryStore.records.collectAsState()
    val perfState by TvUiPerformanceSampler.state.collectAsState()

    var activeTab by remember { mutableIntStateOf(0) } // 0: 异常与日志, 1: 网络探活, 2: 硬件与播放检验
    var logFilter by remember { mutableStateOf("ALL") }
    var logLoading by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf<TvDiagnosticsSnapshot?>(null) }

    var probeBusy by remember { mutableStateOf(false) }
    var probeResults by remember { mutableStateOf(TvDeviceCapabilityInspector.lastProbeResults()) }

    val displayHdrSummary = remember(context) {
        TvDeviceCapabilityInspector.detectDisplayAndHdrCapabilities(context)
    }
    val codecSummary = remember {
        TvDeviceCapabilityInspector.detectMediaCodecCapabilities()
    }
    val envRows = remember(context, session, playerPrefs) {
        TvDiagnosticsCollector.buildEnvironmentRows(context, session, playerPrefs)
    }

    fun refreshDiagnostics() {
        logLoading = true
        scope.launch {
            withContext(Dispatchers.IO) {
                TvCrashHistoryStore.syncSystemExitReasons(context)
                TvUiPerformanceSampler.ensureLoaded(context)
            }
            TvCrashHistoryStore.markAllRead(context)
            snapshot = TvDiagnosticsCollector.collect(
                context = context,
                session = session,
                playerPrefs = playerPrefs,
                maxLines = 400,
            )
            logLoading = false
        }
    }

    fun runNetworkProbes() {
        if (probeBusy) return
        probeBusy = true
        scope.launch {
            probeResults = TvDeviceCapabilityInspector.runNetworkProbes(session)
            probeBusy = false
            val failCount = probeResults.count { !it.ok }
            TvToastBus.show(
                if (failCount == 0) "全部 ${probeResults.size} 项服务连通正常" else "探活完成，$failCount 项存在异常",
            )
        }
    }

    LaunchedEffect(Unit) {
        refreshDiagnostics()
    }

    LaunchedEffect(activeTab) {
        if (activeTab == 1 && probeResults.isEmpty() && !probeBusy) {
            runNetworkProbes()
        }
    }

    val visibleRecords = remember(crashRecords) { crashRecords.take(10) }
    val formatSamples = TvDeviceCapabilityInspector.formatTestSamples
    val logFilterOptions = listOf("ALL" to "全部", "E" to "错误", "W" to "警告", "I" to "信息")

    val focusRows = remember(activeTab, visibleRecords.size, probeResults.size) {
        buildList {
            add("diag_tabs" to 3)
            when (activeTab) {
                0 -> {
                    add("log_primary_ops" to 3)
                    visibleRecords.forEachIndexed { idx, _ -> add("crash_rec_$idx" to 1) }
                    add("log_filters" to logFilterOptions.size)
                }
                1 -> {
                    add("probe_ops" to 2)
                }
                2 -> {
                    add("perf_ops" to 2)
                    formatSamples.forEachIndexed { idx, _ -> add("format_sample_$idx" to 1) }
                }
            }
        }
    }
    val focusChain = rememberTvVerticalFocusChain(focusRows)

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        // 顶部 3 段诊断胶囊切换
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            listOf("异常与日志", "网络探活", "硬件与播放检验").forEachIndexed { idx, label ->
                TvActionPill(
                    onClick = { activeTab = idx },
                    selected = activeTab == idx,
                    horizontalPadding = 22.dp,
                    verticalPadding = 11.dp,
                    modifier = focusChain.itemModifier("diag_tabs", idx),
                ) { _, fg ->
                    Text(label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        when (activeTab) {
            // Tab 0：手机扫码一键上报 + 报错记录 + 设备环境 + 实时运行日志
            0 -> {
                ProfileSectionCard(title = "手机扫码一键发布日志") {
                    Text(
                        text = "无需在电视端打字。点击下方按钮自动打包脱敏环境、硬件能力、报错堆栈与进程日志，使用 AniBox 手机端扫码即可一键发布官方工单并接收后续回复。",
                        color = palette.textSecondary,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TvActionPill(
                            onClick = {
                                TvLogReportBus.open(
                                    triggerSource = "问题诊断",
                                    errorSummary = crashRecords.firstOrNull()?.let { "[${it.kind.label}] ${it.reason}" }.orEmpty(),
                                    focusRecord = crashRecords.firstOrNull(),
                                )
                            },
                            primary = true,
                            horizontalPadding = 22.dp,
                            verticalPadding = 12.dp,
                            modifier = focusChain.itemModifier("log_primary_ops", 0),
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.QrCodeScanner, null, tint = fg, modifier = Modifier.size(20.dp))
                            Text("扫码发布日志", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }

                        TvActionPill(
                            onClick = {
                                refreshDiagnostics()
                                TvToastBus.show("已刷新电视端诊断日志")
                            },
                            horizontalPadding = 18.dp,
                            verticalPadding = 12.dp,
                            modifier = focusChain.itemModifier("log_primary_ops", 1),
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(19.dp))
                            Text("刷新采集", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }

                        TvActionPill(
                            onClick = {
                                TvCrashHistoryStore.clearRecords(context)
                                TvDiagnosticsCollector.clearLogcatBuffer()
                                refreshDiagnostics()
                                TvToastBus.show("已清空报错记录与进程日志")
                            },
                            horizontalPadding = 18.dp,
                            verticalPadding = 12.dp,
                            modifier = focusChain.itemModifier("log_primary_ops", 2),
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.DeleteSweep, null, tint = fg, modifier = Modifier.size(19.dp))
                            Text("清空日志", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                ProfileSectionCard(
                    title = if (crashRecords.isEmpty()) "报错与异常记录" else "报错与异常记录（${crashRecords.size} 条，点击可针对该报错扫码发布）",
                ) {
                    if (visibleRecords.isEmpty()) {
                        Text(
                            text = "暂无自动捕获的报错或异常闪退记录",
                            color = palette.textSecondary,
                            fontSize = 15.sp,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            visibleRecords.forEachIndexed { idx, rec ->
                                TvFocusCard(
                                    onClick = {
                                        TvLogReportBus.open(
                                            triggerSource = rec.kind.label,
                                            errorSummary = "[${rec.kind.label}] ${rec.reason}",
                                            focusRecord = rec,
                                        )
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    focusedScale = 1.015f,
                                    unfocusedBg = palette.surface1,
                                    focusedBg = palette.surface2,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(focusChain.itemModifier("crash_rec_$idx", 0)),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 18.dp, vertical = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(palette.danger.copy(alpha = 0.22f))
                                                    .padding(horizontal = 10.dp, vertical = 3.dp),
                                            ) {
                                                Text(
                                                    text = rec.kind.label,
                                                    color = palette.danger,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                            Text(
                                                text = "${rec.formattedTime()}  确定键扫码上报",
                                                color = palette.textMuted,
                                                fontSize = 14.sp,
                                            )
                                        }
                                        Text(
                                            text = rec.reason.ifBlank { "未返回附加描述" },
                                            color = palette.textPrimary,
                                            fontSize = 15.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                ProfileSectionCard(title = "设备与运行环境") {
                    envRows.forEach { (k, v) ->
                        InfoLine(k, v)
                    }
                }

                ProfileSectionCard(title = "实时进程日志与播放轨迹") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        logFilterOptions.forEachIndexed { idx, (code, label) ->
                            TvActionPill(
                                onClick = { logFilter = code },
                                selected = logFilter == code,
                                horizontalPadding = 16.dp,
                                verticalPadding = 8.dp,
                                modifier = focusChain.itemModifier("log_filters", idx),
                            ) { _, fg ->
                                Text(label, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }

                    val traceLines = remember(snapshot) {
                        DiagnosticsRedactor.redact(MobilePlayTracer.dump())
                            .lines()
                            .filter { it.isNotBlank() && !it.startsWith("(暂无") }
                    }
                    val logcatLines = remember(snapshot) {
                        snapshot?.logcatText?.lines().orEmpty().filter { it.isNotBlank() }
                    }
                    val mergedLines = remember(traceLines, logcatLines) {
                        buildList {
                            if (traceLines.isNotEmpty()) {
                                add("=== 内存链路与报错轨迹 (${traceLines.size} 条) ===")
                                addAll(traceLines)
                            }
                            if (logcatLines.isNotEmpty()) {
                                if (isNotEmpty()) add("=== 进程 Logcat (${logcatLines.size} 行) ===")
                                addAll(logcatLines)
                            }
                        }
                    }
                    val filteredLines = remember(mergedLines, logFilter) {
                        when (logFilter) {
                            "ALL" -> mergedLines
                            "E" -> mergedLines.filter {
                                it.contains(" E/") || it.contains("E/") ||
                                    it.contains("[ERR-") || it.contains("[MPV-E]") ||
                                    it.startsWith("===")
                            }
                            "W" -> mergedLines.filter {
                                it.contains(" W/") || it.contains("W/") ||
                                    it.contains("[MPV-W]") || it.startsWith("===")
                            }
                            else -> mergedLines.filter {
                                it.contains(" $logFilter/") || it.contains("$logFilter/") || it.startsWith("===")
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0x450C0F14))
                            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (logLoading) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(color = palette.accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                Text("正在读取脱敏运行日志", color = palette.textSecondary, fontSize = 14.sp)
                            }
                        } else if (filteredLines.isEmpty()) {
                            Text("当前筛选条件下暂无日志输出", color = palette.textMuted, fontSize = 14.sp)
                        } else {
                            filteredLines.takeLast(36).forEach { line ->
                                val lineColor = when {
                                    line.startsWith("===") -> palette.accent
                                    line.contains(" E/") || line.contains("[ERR-") || line.contains("[MPV-E]") -> palette.danger
                                    line.contains(" W/") || line.contains("[MPV-W]") -> palette.warning
                                    else -> palette.textSecondary
                                }
                                Text(
                                    text = line,
                                    color = lineColor,
                                    fontSize = 14.sp,
                                    lineHeight = 19.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // Tab 1：全链路网络探活检验
            1 -> {
                ProfileSectionCard(title = "全链路服务连通性与延迟探活") {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        TvActionPill(
                            onClick = ::runNetworkProbes,
                            primary = true,
                            enabled = !probeBusy,
                            horizontalPadding = 22.dp,
                            verticalPadding = 11.dp,
                            modifier = focusChain.itemModifier("probe_ops", 0),
                        ) { _, fg ->
                            if (probeBusy) {
                                CircularProgressIndicator(color = fg, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            } else {
                                TvAnimatedIcon(Icons.Rounded.NetworkCheck, null, tint = fg, modifier = Modifier.size(20.dp))
                            }
                            Text(if (probeBusy) "探测中" else "重新探测", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }

                        TvActionPill(
                            onClick = {
                                val failSummary = probeResults.filter { !it.ok }
                                    .joinToString("，") { "${it.name}(${it.note})" }
                                TvLogReportBus.open(
                                    triggerSource = "网络探活检验",
                                    errorSummary = if (failSummary.isNotBlank()) "网络探活异常：$failSummary" else "附带全链路网络探活结果",
                                )
                            },
                            horizontalPadding = 20.dp,
                            verticalPadding = 11.dp,
                            modifier = focusChain.itemModifier("probe_ops", 1),
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.QrCodeScanner, null, tint = fg, modifier = Modifier.size(19.dp))
                            Text("带探活结果扫码上报", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    if (probeResults.isEmpty() && probeBusy) {
                        Text("正在并行测试核心服务延迟", color = palette.textSecondary, fontSize = 15.sp)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            probeResults.forEach { r ->
                                TvProbeResultRow(result = r)
                            }
                        }
                    }
                }
            }

            // Tab 2：电视硬件能力检验、15 秒帧率采样与主流格式测试流
            2 -> {
                ProfileSectionCard(title = "电视显示 HDR 与刷新率能力") {
                    Text(
                        text = displayHdrSummary,
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        lineHeight = 23.sp,
                    )
                }

                ProfileSectionCard(title = "MediaCodec 音视频解码器检验") {
                    Text(
                        text = codecSummary,
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        lineHeight = 23.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }

                ProfileSectionCard(title = "界面流畅度 15 秒采样") {
                    val sampleDesc = when {
                        perfState.running -> "正在采集帧耗时，剩余 ${perfState.remainingSec} 秒"
                        perfState.lastResult != null -> perfState.lastResult!!.summaryLine()
                        else -> "切回首页遥控浏览 15 秒，统计真实帧耗时 P50 / P95 与超过 50ms 掉帧数，结果自动写入诊断日志"
                    }
                    Text(sampleDesc, color = palette.textSecondary, fontSize = 15.sp, lineHeight = 22.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        TvActionPill(
                            onClick = {
                                val act = context as? Activity
                                if (act != null && TvUiPerformanceSampler.startSampling(act) { res ->
                                        TvToastBus.show("采样完成：P95 ${res.p95Ms}ms，掉帧 ${res.longFrames}")
                                    }
                                ) {
                                    TvToastBus.show("已开始 15 秒首页流畅度采样")
                                    onStartHomePerfSample()
                                } else {
                                    TvToastBus.show("当前正在采样或无法启动")
                                }
                            },
                            primary = true,
                            enabled = !perfState.running,
                            horizontalPadding = 22.dp,
                            verticalPadding = 11.dp,
                            modifier = focusChain.itemModifier("perf_ops", 0),
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.Speed, null, tint = fg, modifier = Modifier.size(20.dp))
                            Text(
                                text = if (perfState.running) "采样中 (${perfState.remainingSec}s)" else "采样首页 15 秒",
                                color = fg,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }

                        TvActionPill(
                            onClick = {
                                TvLogReportBus.open(
                                    triggerSource = "硬件与性能检验",
                                    errorSummary = perfState.lastResult?.summaryLine() ?: "上传电视硬件解码能力与显示 HDR 检验日志",
                                )
                            },
                            horizontalPadding = 20.dp,
                            verticalPadding = 11.dp,
                            modifier = focusChain.itemModifier("perf_ops", 1),
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.QrCodeScanner, null, tint = fg, modifier = Modifier.size(19.dp))
                            Text("带检验结果扫码上报", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                ProfileSectionCard(title = "主流视音频格式基准流真机试播") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        formatSamples.forEachIndexed { idx, sample ->
                            TvFocusCard(
                                onClick = {
                                    onLaunchDirectTestPlay(
                                        PlaybackRequest(
                                            url = sample.url,
                                            title = sample.title,
                                            initialShader = playerPrefs.defaultShader,
                                        ),
                                    )
                                },
                                shape = RoundedCornerShape(14.dp),
                                focusedScale = 1.015f,
                                unfocusedBg = palette.surface1,
                                focusedBg = palette.surface2,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(focusChain.itemModifier("format_sample_$idx", 0)),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(palette.accentSoft)
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = sample.badge,
                                            color = palette.accent,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            text = sample.title,
                                            color = palette.textPrimary,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = sample.desc,
                                            color = palette.textSecondary,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    TvAnimatedIcon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = "试播",
                                        tint = palette.accent,
                                        modifier = Modifier.size(22.dp),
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

@Composable
private fun TvProbeResultRow(result: TvProbeResult) {
    val palette = TvThemeTokens.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            TvAnimatedIcon(
                imageVector = if (result.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = if (result.ok) palette.success else palette.danger,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = result.name,
                color = palette.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = if (result.ok) "HTTP ${result.code}  ${result.latencyMs}ms" else result.note,
            color = if (result.ok) palette.success else palette.danger,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
