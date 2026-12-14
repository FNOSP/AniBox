package com.anibox.mobile.ui.profile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import android.view.WindowManager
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
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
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
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.StrmResolveTrace
import com.anibox.core.network.StrmResolver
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

private data class ProbeEndpoint(val name: String, val url: String)

private data class ProbeResult(
    val name: String,
    val ok: Boolean,
    val code: Int,
    val latencyMs: Long,
    val note: String,
)

private data class VideoFormatSample(
    val title: String,
    val badge: String,
    val desc: String,
    val url: String,
)

private val FORMAT_TEST_SAMPLES = listOf(
    VideoFormatSample(
        title = "Dolby Vision 杜比视界 (HLS)",
        badge = "DV",
        desc = "测试杜比视界 Profile 5/8 与 16bit FBO 色调映射",
        url = "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8",
    ),
    VideoFormatSample(
        title = "Dolby Digital Plus (E-AC-3 5.1)",
        badge = "EAC3",
        desc = "测试杜比数字+ 多声道环绕音轨解码与声道混音",
        url = "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_adv_example_hevc/master.m3u8",
    ),
    VideoFormatSample(
        title = "DTS / AC-3 5.1 环绕音效测试",
        badge = "DTS",
        desc = "测试 libmpv FFmpeg 原生 DTS/AC-3 5.1 多声道输出",
        url = "https://media.w3.org/2010/05/sintel/trailer.mp4",
    ),
    VideoFormatSample(
        title = "HDR10 / HEVC 10bit",
        badge = "HDR10",
        desc = "测试 BT.2020 10bit HDR 色调映射与 16bit FBO 渲染",
        url = "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_16x9/bipbop_16x9_variant.m3u8",
    ),
    VideoFormatSample(
        title = "4K UHD H.264 / 60fps",
        badge = "4K 60",
        desc = "测试高码率高帧率硬解吞吐与 Anime4K 着色器负载",
        url = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
    ),
    VideoFormatSample(
        title = "AV1 现代编码测试",
        badge = "AV1",
        desc = "测试 Android MediaCodec AV1 硬解或 dav1d 软解回退",
        url = "https://storage.googleapis.com/exoplayer-test-media-1/mp4/frame-counter-one-hour.mp4",
    ),
)

/**
 * 全面升级版「播放器与系统联调台」：
 * - Tab 0：格式与 STRM（本机硬件 HDR 能力检测、HDR10/HLG/4K60/AV1/SDR 主流测试流、STRM/302 链探测与直播）
 * - Tab 1：播放超分（硬解切换、全部 Anime4K 超分着色器即时切换）
 * - Tab 2：网络探活（8 路核心服务并行延迟与状态实测）
 * - Tab 3：日志与诊断（实时进程 Logcat 筛选/清空/复制、设备摘要与脱敏 ZIP 诊断包打包）
 */
@Composable
fun DiagnosticsLabDialog(
    session: FnSession?,
    defaultShader: ShaderPreset,
    hwdecEnabled: Boolean,
    onSelectShader: (ShaderPreset) -> Unit,
    onToggleHwdec: (Boolean) -> Unit,
    onLaunchTestPlayer: () -> Unit,
    onLaunchDirectRequest: (PlaybackRequest) -> Unit,
    onOpenFeedback: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    var tab by remember { mutableIntStateOf(0) }
    var probeBusy by remember { mutableStateOf(false) }
    var probeResults by remember { mutableStateOf<List<ProbeResult>>(emptyList()) }

    // STRM / 302 探测状态
    var strmInput by remember { mutableStateOf("") }
    var strmBusy by remember { mutableStateOf(false) }
    var strmTrace by remember { mutableStateOf<StrmResolveTrace?>(null) }

    // 日志与诊断状态
    var logLoading by remember { mutableStateOf(false) }
    var logFilter by remember { mutableStateOf("ALL") }
    var snapshot by remember { mutableStateOf<DiagnosticsSnapshot?>(null) }
    var actionHint by remember { mutableStateOf<String?>(null) }

    val hdrSummary = remember(context) { detectDeviceHdrCapabilities(context) }
    val codecSummary = remember { detectMediaCodecCapabilities() }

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
        if (tab == 2 && probeResults.isEmpty() && !probeBusy) runProbes()
        if (tab == 3 && snapshot == null && !logLoading) refreshSnapshot()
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
                listOf("格式STRM", "超分硬解", "网络探活", "日志诊断").forEachIndexed { idx, label ->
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

            when (tab) {
                // Tab 0：HDR / 主流格式测试 + STRM / 302 链探测与直播
                0 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // 本机硬件 HDR 与 MediaCodec 解码能力检测卡
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.bg2.copy(alpha = 0.55f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text("本机屏幕 HDR 硬件能力", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text0)
                            Text(hdrSummary, fontSize = 11.5.sp, lineHeight = 16.sp, color = palette.text2)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text("MediaCodec 视频解码器支持", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text0)
                            Text(codecSummary, fontSize = 11.sp, lineHeight = 16.sp, color = palette.text1)
                        }

                        // 主流格式测试流列表
                        Text("主流视音频格式测试（杜比 / DTS / HDR / AV1）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text2)
                        FORMAT_TEST_SAMPLES.forEach { sample ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(palette.bg2.copy(alpha = 0.48f))
                                    .clickable {
                                        onDismiss()
                                        onLaunchDirectRequest(
                                            PlaybackRequest(
                                                url = sample.url,
                                                title = sample.title,
                                                initialShader = defaultShader,
                                            )
                                        )
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(palette.primarySoft)
                                        .padding(horizontal = 7.dp, vertical = 4.dp),
                                ) {
                                    Text(sample.badge, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = palette.primary)
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(sample.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.text0)
                                    Text(sample.desc, fontSize = 11.sp, color = palette.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "播放", tint = palette.primary, modifier = Modifier.size(18.dp))
                            }
                        }

                        // STRM / 302 重定向链实战适配与测试
                        Text("STRM / 302 网盘直链解析与实机测试", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text2)
                        OutlinedTextField(
                            value = strmInput,
                            onValueChange = { strmInput = it },
                            label = { Text("输入 .strm 链接、STRM 文本或 302 直链") },
                            placeholder = { Text("https://.../video.strm 或 115/Alist 302 链接") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(13.dp),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(palette.bg2.copy(alpha = 0.72f))
                                    .clickable(enabled = strmInput.isNotBlank() && !strmBusy) {
                                        strmBusy = true
                                        scope.launch {
                                            strmTrace = StrmResolver.resolve(strmInput.trim())
                                            strmBusy = false
                                        }
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                if (strmBusy) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, color = palette.primary, modifier = Modifier.size(14.dp))
                                } else {
                                    Icon(Icons.Rounded.Link, contentDescription = null, tint = palette.text0, modifier = Modifier.size(15.dp))
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (strmBusy) "解析中..." else "探测 302/STRM", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (strmInput.isNotBlank()) palette.primary else palette.primary.copy(alpha = 0.38f))
                                    .clickable(enabled = strmInput.isNotBlank() && !strmBusy) {
                                        scope.launch {
                                            strmBusy = true
                                            val trace = strmTrace?.takeIf { it.inputUrl == strmInput.trim() }
                                                ?: StrmResolver.resolve(strmInput.trim())
                                            strmTrace = trace
                                            strmBusy = false
                                            val playUrl = trace.finalUrl.ifBlank { strmInput.trim() }
                                            onDismiss()
                                            onLaunchDirectRequest(
                                                PlaybackRequest(
                                                    url = playUrl,
                                                    title = if (trace.isStrmText) "STRM 直链测试" else "自定义直链测试",
                                                    initialShader = defaultShader,
                                                )
                                            )
                                        }
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = palette.primaryOn, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("真机直播", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                            }
                        }

                        val trace = strmTrace
                        if (trace != null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.bg2.copy(alpha = 0.50f))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                val statusLine = if (trace.error != null) {
                                    "解析异常：${trace.error}"
                                } else {
                                    "HTTP ${trace.statusCode}  ${trace.latencyMs}ms  " +
                                        (if (trace.isStrmText) "STRM已解析  " else "") +
                                        (if (trace.isExternalRedirect) "跨外域(自动剥离飞牛头)" else "同域直连")
                                }
                                Text(statusLine, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = if (trace.error != null) palette.danger else palette.success)
                                if (trace.hops.isNotEmpty()) {
                                    Text("跳转链：${trace.hops.size} 跳", fontSize = 11.sp, color = palette.text2)
                                }
                                Text(
                                    text = "最终流：${trace.finalUrl}",
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = palette.text1,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // Tab 1：超分与硬解
                1 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 440.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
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
                            Text("拉起默认基准流测试超分", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                        }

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
                                    text = if (hwdecEnabled) "当前：硬解加速已开启（16bit HDR FBO）" else "当前：纯软件解码模式",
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

                // Tab 2：网络探活
                2 -> {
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

                // Tab 3：实时日志 + 诊断包打包
                3 -> {
                    val snap = snapshot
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
                                    val text = snap?.combinedForUpload.orEmpty()
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("AniBox 诊断日志", text))
                                    actionHint = "已复制脱敏日志（${text.length} 字符）"
                                }
                            }
                        }

                        val rawLines = snap?.logcatText?.lines().orEmpty()
                        val filteredLines = remember(rawLines, logFilter) {
                            if (logFilter == "ALL") rawLines
                            else rawLines.filter { it.contains(" $logFilter/") || it.contains("$logFilter/") }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(270.dp)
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

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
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
                                Icon(Icons.Rounded.Archive, contentDescription = null, tint = palette.primaryOn, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("打包诊断 ZIP", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.bg2.copy(alpha = 0.72f))
                                    .clickable {
                                        onDismiss()
                                        onOpenFeedback()
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Text("提交反馈并附日志", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = palette.text0)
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

@Suppress("DEPRECATION")
private fun detectDeviceHdrCapabilities(context: Context): String {
    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return "无法读取显示设备信息"
    val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching { context.display }.getOrNull() ?: wm.defaultDisplay
    } else {
        wm.defaultDisplay
    } ?: return "未检测到主屏幕"
    val caps = display.hdrCapabilities ?: return "当前屏幕仅支持 SDR（libmpv 将自动启用 BT.2446a 色调映射）"
    val types = caps.supportedHdrTypes.map { t ->
        when (t) {
            Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
            Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
            Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
            Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
            else -> "HDR($t)"
        }
    }
    val peak = caps.desiredMaxLuminance.toInt()
    return if (types.isEmpty()) {
        "当前屏幕仅支持 SDR（libmpv 自动启用 BT.2446a 16bit 色调映射）"
    } else {
        val peakText = if (peak > 0) "  峰值亮度 ${peak} nits" else ""
        "硬件支持：${types.joinToString(" / ")}$peakText"
    }
}

private fun detectMediaCodecCapabilities(): String {
    return runCatching {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        fun probe(mime: String, requireMain10: Boolean = false): String {
            val matched = codecs.filter { info ->
                info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            if (matched.isEmpty()) return "不支持"
            val hw = matched.firstOrNull { info ->
                val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isHardwareAccelerated
                } else {
                    val n = info.name.lowercase()
                    !n.startsWith("omx.google.") && !n.startsWith("c2.android.") && !n.contains("sw")
                }
                if (!isHw) return@firstOrNull false
                if (!requireMain10) return@firstOrNull true
                runCatching {
                    info.getCapabilitiesForType(mime).profileLevels.any {
                        it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                            it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                            it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
                    }
                }.getOrDefault(false)
            }
            if (hw != null) return "硬解 (${hw.name.substringAfterLast('.')})"
            val sw = matched.first()
            return "软解 (${sw.name.substringAfterLast('.')})"
        }
        listOf(
            "视频  HEVC 10bit：${probe("video/hevc", requireMain10 = true)}",
            "视频  Dolby Vision：${probe("video/dolby-vision")}",
            "视频  AV1：${probe("video/av01")}  VP9：${probe("video/x-vnd.on2.vp9")}",
            "音频  Dolby AC-3：${probe("audio/ac3")}  E-AC-3：${probe("audio/eac3")}",
            "音频  DTS：${probe("audio/vnd.dts")}  TrueHD：${probe("audio/true-hd")}",
            "音频  FLAC：${probe("audio/flac")}  Opus：${probe("audio/opus")}（libmpv 内置软解兜底）",
        ).joinToString("\n")
    }.getOrElse { "解码器检测失败：${it.message}" }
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
