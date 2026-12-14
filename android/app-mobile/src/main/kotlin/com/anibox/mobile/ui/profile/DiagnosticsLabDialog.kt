package com.anibox.mobile.ui.profile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.FnSession
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private data class ProbeEndpoint(
    val name: String,
    val url: String,
)

private data class ProbeResult(
    val name: String,
    val ok: Boolean,
    val code: Int,
    val latencyMs: Long,
    val note: String,
)

/**
 * 全面升级版「播放器与系统联调台」：
 * - Tab 0：播放与超分测试（一键拉起 libmpv 测试流、即时切换全部着色器与硬解模式）
 * - Tab 1：网络与镜像探活（并行探测飞牛 / TMDB / BGM / Trakt / 社区 / 反馈 / 弹弹play / GitHub）
 * - Tab 2：实时进程日志（Logcat 抓取、级别筛选、清空缓冲区、一键复制脱敏日志）
 * - Tab 3：设备诊断与 ZIP 导出（完整环境摘要、密钥注入布尔状态、打包脱敏诊断 ZIP）
 */
@Composable
fun DiagnosticsLabDialog(
    session: FnSession?,
    defaultShader: ShaderPreset,
    hwdecEnabled: Boolean,
    onSelectShader: (ShaderPreset) -> Unit,
    onToggleHwdec: (Boolean) -> Unit,
    onLaunchTestPlayer: () -> Unit,
    onOpenFeedback: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    var tab by remember { mutableIntStateOf(0) }
    var probeBusy by remember { mutableStateOf(false) }
    var probeResults by remember { mutableStateOf<List<ProbeResult>>(emptyList()) }

    var logLoading by remember { mutableStateOf(false) }
    var logFilter by remember { mutableStateOf("ALL") }
    var snapshot by remember { mutableStateOf<DiagnosticsSnapshot?>(null) }
    var actionHint by remember { mutableStateOf<String?>(null) }

    fun refreshSnapshot() {
        logLoading = true
        scope.launch {
            snapshot = MobileDiagnosticsCollector.collect(
                context = context,
                session = session,
                shader = defaultShader,
                hwdecEnabled = hwdecEnabled,
                maxLines = 400,
            )
            logLoading = false
        }
    }

    fun runProbes() {
        probeBusy = true
        scope.launch {
            val targets = buildList {
                if (session != null) {
                    add(ProbeEndpoint("飞牛影视服务器", session.server.trimEnd('/') + "/"))
                }
                add(ProbeEndpoint("TMDB 自建镜像", "https://tmdb.690075.xyz/"))
                add(ProbeEndpoint("Bangumi 镜像", "https://bgm.690075.xyz/"))
                add(ProbeEndpoint("Trakt 镜像", "https://trakt.690075.xyz/"))
                add(ProbeEndpoint("社区与账号服务", "https://inbox.690075.xyz/"))
                add(ProbeEndpoint("工单反馈服务", "https://stats.690075.xyz/"))
                add(ProbeEndpoint("弹弹play 接口", "https://api.dandanplay.net/api/v2/homepage"))
                add(ProbeEndpoint("GitHub Releases", "https://api.github.com/repos/FNOSP/AniBox/releases?per_page=1"))
            }
            probeResults = withContext(Dispatchers.IO) {
                coroutineScope {
                    targets.map { ep -> async { probeOnce(ep) } }.awaitAll()
                }
            }
            probeBusy = false
        }
    }

    LaunchedEffect(tab) {
        if (tab == 1 && probeResults.isEmpty() && !probeBusy) runProbes()
        if ((tab == 2 || tab == 3) && snapshot == null && !logLoading) refreshSnapshot()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .clip(RoundedCornerShape(24.dp))
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.96f else 0.98f))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 顶栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.BugReport, contentDescription = null, tint = palette.primary, modifier = Modifier.size(20.dp))
                    Text("播放器与系统联调台", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = palette.text0)
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(palette.bg2.copy(alpha = 0.7f))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = palette.text1, modifier = Modifier.size(16.dp))
                }
            }

            // 4 段 Tab 胶囊
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.bg2.copy(alpha = 0.65f))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                listOf("播放超分", "网络探活", "实时日志", "诊断打包").forEachIndexed { idx, label ->
                    val active = tab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (active) palette.bg1 else Color.Transparent)
                            .clickable {
                                tab = idx
                                actionHint = null
                            }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) palette.text0 else palette.text2,
                            maxLines = 1,
                        )
                    }
                }
            }

            // 内容区
            when (tab) {
                0 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 440.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // 一键拉起播放器测试流
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.primary)
                                .clickable {
                                    onDismiss()
                                    onLaunchTestPlayer()
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = palette.primaryOn, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("拉起 libmpv 测试流实机联调", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                        }

                        // 硬解开关
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.bg2.copy(alpha = 0.55f))
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column {
                                Text("硬件解码（mediacodec-copy）", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                                Text(
                                    text = if (hwdecEnabled) "当前：硬解加速已开启" else "当前：纯软件解码模式",
                                    fontSize = 11.sp,
                                    color = palette.text2,
                                )
                            }
                            Switch(
                                checked = hwdecEnabled,
                                onCheckedChange = onToggleHwdec,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = palette.primaryOn,
                                    checkedTrackColor = palette.primary,
                                ),
                            )
                        }

                        // 全部超分着色器快捷切换
                        Text("超分着色器即时切换", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text2)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ShaderPreset.entries.forEach { preset ->
                                val selected = preset == defaultShader
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (selected) palette.primarySoft else palette.bg2.copy(alpha = 0.45f))
                                        .clickable { onSelectShader(preset) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = preset.displayName,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) palette.primary else palette.text0,
                                    )
                                    if (selected) {
                                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = palette.primary, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("全链路服务连通性与延迟", fontSize = 12.sp, color = palette.text2)
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.primarySoft)
                                    .clickable(enabled = !probeBusy) { runProbes() }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (probeBusy) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, color = palette.primary, modifier = Modifier.size(12.dp))
                                } else {
                                    Icon(Icons.Rounded.NetworkCheck, contentDescription = null, tint = palette.primary, modifier = Modifier.size(14.dp))
                                }
                                Text(if (probeBusy) "探测中..." else "重新探测", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = palette.primary)
                            }
                        }

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 380.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            items(probeResults, key = { it.name }) { r ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(13.dp))
                                        .background(palette.bg2.copy(alpha = 0.52f))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            imageVector = if (r.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                            contentDescription = null,
                                            tint = if (r.ok) palette.success else palette.danger,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = r.name,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text0,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        text = if (r.ok) "HTTP ${r.code}  ${r.latencyMs}ms" else r.note,
                                        fontSize = 11.5.sp,
                                        color = if (r.ok) palette.success else palette.danger,
                                    )
                                }
                            }
                        }
                    }
                }

                2 -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("ALL", "E", "W", "I").forEach { lvl ->
                                    val on = logFilter == lvl
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (on) palette.primary else palette.bg2.copy(alpha = 0.65f))
                                            .clickable { logFilter = lvl }
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(lvl, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (on) palette.primaryOn else palette.text1)
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SmallIconBtn(Icons.Rounded.Refresh, "刷新") { refreshSnapshot() }
                                SmallIconBtn(Icons.Rounded.DeleteSweep, "清空") {
                                    MobileDiagnosticsCollector.clearLogcatBuffer()
                                    actionHint = "已清空 logcat 缓冲区"
                                    refreshSnapshot()
                                }
                                SmallIconBtn(Icons.Rounded.ContentCopy, "复制") {
                                    val text = snapshot?.combinedForUpload.orEmpty()
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("AniBox 诊断日志", text))
                                    actionHint = "已复制脱敏日志（${text.length} 字符）"
                                }
                            }
                        }

                        val rawLines = snapshot?.logcatText?.lines().orEmpty()
                        val filteredLines = remember(rawLines, logFilter) {
                            if (logFilter == "ALL") rawLines
                            else rawLines.filter { it.contains(" $logFilter/") || it.contains("$logFilter/") }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(340.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF0E131D))
                                .padding(10.dp),
                        ) {
                            if (logLoading) {
                                CircularProgressIndicator(
                                    color = palette.primary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.align(Alignment.Center).size(22.dp),
                                )
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    items(filteredLines.takeLast(200)) { line ->
                                        val color = when {
                                            line.contains(" E/") -> Color(0xFFFF7A85)
                                            line.contains(" W/") -> Color(0xFFFFC86B)
                                            else -> Color(0xFFD5E1F5)
                                        }
                                        Text(
                                            text = line,
                                            fontSize = 10.5.sp,
                                            lineHeight = 14.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = color,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                3 -> {
                    val snap = snapshot
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.bg2.copy(alpha = 0.55f))
                                .padding(12.dp),
                        ) {
                            Text(
                                text = snap?.headerText ?: "正在采集设备与构建环境信息...",
                                fontSize = 11.5.sp,
                                lineHeight = 17.sp,
                                fontFamily = FontFamily.Monospace,
                                color = palette.text0,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(palette.primary)
                                    .clickable {
                                        scope.launch {
                                            val cur = snap ?: MobileDiagnosticsCollector.collect(
                                                context = context,
                                                session = session,
                                                shader = defaultShader,
                                                hwdecEnabled = hwdecEnabled,
                                            )
                                            MobileDiagnosticsCollector.exportZip(context, cur)
                                                .onSuccess { file ->
                                                    actionHint = "已生成诊断包：${file.name}（${formatCacheSize(file.length())}）"
                                                }
                                                .onFailure {
                                                    actionHint = "打包失败：${it.message}"
                                                }
                                        }
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(Icons.Rounded.Archive, contentDescription = null, tint = palette.primaryOn, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("打包诊断 ZIP", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                            }

                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(palette.bg2.copy(alpha = 0.72f))
                                    .clickable {
                                        onDismiss()
                                        onOpenFeedback()
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Text("去反馈提交日志", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                            }
                        }
                    }
                }
            }

            if (!actionHint.isNullOrBlank()) {
                Text(text = actionHint!!, fontSize = 11.5.sp, color = palette.primary)
            }
        }
    }
}

@Composable
private fun SmallIconBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(palette.bg2.copy(alpha = 0.7f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = palette.text1, modifier = Modifier.size(15.dp))
    }
}

private fun probeOnce(ep: ProbeEndpoint): ProbeResult {
    val start = System.currentTimeMillis()
    return runCatching {
        val conn = (URL(ep.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 5000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "AniBox-Mobile/${BuildConfig.VERSION_NAME}")
        }
        try {
            val code = conn.responseCode
            val ms = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            ProbeResult(
                name = ep.name,
                ok = code in 200..499,
                code = code,
                latencyMs = ms,
                note = "HTTP $code",
            )
        } finally {
            conn.disconnect()
        }
    }.getOrElse { e ->
        ProbeResult(
            name = ep.name,
            ok = false,
            code = 0,
            latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
            note = e.javaClass.simpleName,
        )
    }
}
