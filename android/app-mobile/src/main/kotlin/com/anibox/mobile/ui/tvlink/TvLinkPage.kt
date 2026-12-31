package com.anibox.mobile.ui.tvlink

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.FnSession
import com.anibox.core.network.FeedbackClient
import com.anibox.core.network.TvLogReportPayload
import com.anibox.core.network.TvPairCommitBody
import com.anibox.core.network.TvPairPurpose
import com.anibox.core.network.TvPairQrPayload
import com.anibox.core.network.TvPairingProtocol
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.iptv.IptvRepository
import com.anibox.mobile.ui.profile.DanmakuSourceStore
import com.anibox.mobile.ui.profile.FeedbackLocalStore
import com.anibox.mobile.ui.profile.LocalEmbeddedInSplitPane
import com.anibox.mobile.ui.profile.NasServiceStore
import com.anibox.mobile.ui.profile.ProfileSubPageScaffold
import com.anibox.mobile.ui.profile.SettingsCardDivider
import com.anibox.mobile.ui.profile.SettingsGroupCard
import com.anibox.mobile.ui.profile.TvboxSourceStore
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class TvLinkPhase {
    HUB,             // 平板分栏嵌入态入口卡片，不自动抢占摄像头
    SCANNING,        // 全屏相机扫码
    CONNECTING,      // 与电视端安全握手
    AUTHORIZING,     // 按用途展示电视授权确认表单
    NAS_PAIR_CONFIRM,// 扫到 Web 端 NAS/音乐源配对码后的一键激活确认
    DONE,            // 授权完成结果反馈
}

private data class ScannedNasPairTarget(
    val serverUrl: String,
    val authCode: String,
)

/**
 * 手机端统一「扫一扫」与 AniBox 跨端联动页面：
 * - 自动识别并分发全部 AniBox 二维码协议：
 *   1. `anibox-tv://pair/v2?d=...`：TV 端扫码授权登录 / 同步配置 / 远程搜片 / 一键发布电视报错日志工单；
 *   2. `anibox://pair?...` 与 `anibox-music://pair?...`：一键配对并激活 Web 端 NAS 增强服务与音乐源引擎；
 *   3. 调用方自定义扫码结果回调（例如在线源页直接扫配置订阅链接回填）。
 */
@Composable
fun TvLinkPage(
    session: FnSession?,
    onDismiss: () -> Unit,
    scannerTitle: String = "扫一扫",
    scannerHint: String = "支持扫描 AniBox 电视二维码、电视日志码与 NAS 配对码",
    onCustomRawResult: ((String) -> Boolean)? = null,
    onTicketSubmitted: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val embedded = LocalEmbeddedInSplitPane.current
    val scope = rememberCoroutineScope()

    val nasConfig = remember(context) { NasServiceStore(context).load() }
    val danmakuSources = remember(context) { DanmakuSourceStore(context).load() }
    val tvboxState = remember(context) { TvboxSourceStore.load(context) }
    val feedbackStore = remember(context) { FeedbackLocalStore(context) }
    val feedbackClient = remember { FeedbackClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET) }
    val enabledOnlineCount = remember(tvboxState) { tvboxState.vodSources.count { it.enabled } }
    val hasOnlineSources = remember(tvboxState) {
        tvboxState.panelEnabled || tvboxState.vodSources.isNotEmpty() || tvboxState.liveSources.isNotEmpty()
    }

    var phase by remember(embedded) {
        mutableStateOf(if (embedded) TvLinkPhase.HUB else TvLinkPhase.SCANNING)
    }
    var scanBanner by remember { mutableStateOf<String?>(null) }
    var activePayload by remember { mutableStateOf<TvPairQrPayload?>(null) }
    var connectedTvDevice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var doneMessage by remember { mutableStateOf("") }
    var doneSubMessage by remember { mutableStateOf("") }

    // LOG_REPORT 模式状态
    var receivedTvLogReport by remember { mutableStateOf<TvLogReportPayload?>(null) }
    var logReportMessage by remember { mutableStateOf("") }
    var logReportContact by remember(feedbackStore) { mutableStateOf(feedbackStore.loadLastContact()) }
    var logReportIncludeLog by remember { mutableStateOf(true) }

    // Web NAS 配对码状态
    var scannedNasTarget by remember { mutableStateOf<ScannedNasPairTarget?>(null) }

    // LOGIN 模式状态
    var useCurrentSession by remember(session) { mutableStateOf(session != null) }
    var alsoSyncNasConfig by remember(nasConfig, danmakuSources) {
        mutableStateOf(
            nasConfig.normalizedBaseUrl().isNotEmpty() ||
                danmakuSources.customSources.any { it.enabled && it.baseUrl.isNotBlank() },
        )
    }
    var alsoSyncOnlineSources by remember(tvboxState) {
        mutableStateOf(tvboxState.panelEnabled || tvboxState.vodSources.isNotEmpty())
    }
    var manualServer by remember(session) { mutableStateOf(session?.server ?: "http://192.168.") }
    var manualUsername by remember(session) { mutableStateOf(session?.username.orEmpty()) }
    var manualPassword by remember { mutableStateOf("") }

    // CONFIG 模式状态
    var cfgNasUrl by remember(nasConfig) { mutableStateOf(nasConfig.normalizedBaseUrl()) }
    var cfgNasCode by remember(nasConfig) { mutableStateOf(nasConfig.authCode) }
    var cfgM3uUrl by remember(nasConfig) { mutableStateOf("") }
    var cfgDanmuUrl by remember(danmakuSources) {
        mutableStateOf(
            danmakuSources.customSources.firstOrNull { it.enabled && it.baseUrl.isNotBlank() }?.baseUrl.orEmpty(),
        )
    }
    var cfgSyncOnlineSources by remember(tvboxState) {
        mutableStateOf(tvboxState.panelEnabled || tvboxState.vodSources.isNotEmpty())
    }

    // SEARCH 模式状态
    var searchKeyword by remember { mutableStateOf("") }
    var sentKeywords by remember { mutableStateOf<List<String>>(emptyList()) }
    var searchToast by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(scanBanner) {
        if (!scanBanner.isNullOrBlank()) {
            delay(3200L)
            scanBanner = null
        }
    }

    fun handleQrRawText(raw: String) {
        if (phase == TvLinkPhase.CONNECTING) return
        val trimmed = raw.trim()

        // 1. 优先识别 AniBox TV 跨网加密二维码（任意扫码入口均可无缝联动电视登录/同步/搜片/日志上报）
        if (trimmed.startsWith(TvPairingProtocol.SCHEME_PREFIX) || trimmed.startsWith("anibox-tv://pair/v1?")) {
            val parsed = TvPairingProtocol.parseQrContent(trimmed)
            if (parsed.isFailure) {
                scanBanner = parsed.exceptionOrNull()?.message ?: "无法识别该电视二维码"
                return
            }
            val payload = parsed.getOrThrow()
            if (payload.isExpired()) {
                scanBanner = "电视二维码已过期，请在电视端点击刷新"
                return
            }

            activePayload = payload
            actionError = null
            scanBanner = null
            phase = TvLinkPhase.CONNECTING
            scope.launch {
                TvLinkClient.handshake(
                    payload = payload,
                    mobileUser = session?.username.orEmpty(),
                ).onSuccess { res ->
                    connectedTvDevice = res.tvDevice
                    val effectivePurpose = TvPairPurpose.fromWireOrNull(res.serverPurpose) ?: payload.parsedPurpose
                    val syncedPayload = if (effectivePurpose.wire != payload.purpose) {
                        payload.copy(purpose = effectivePurpose.wire)
                    } else {
                        payload
                    }
                    activePayload = syncedPayload
                    if (syncedPayload.parsedPurpose == TvPairPurpose.LOG_REPORT) {
                        val report = res.tvLogReport
                        if (report == null) {
                            scanBanner = "电视端未返回诊断日志，请刷新电视二维码重试"
                            phase = if (embedded) TvLinkPhase.HUB else TvLinkPhase.SCANNING
                            return@onSuccess
                        }
                        receivedTvLogReport = report
                        logReportMessage = report.buildDefaultTicketMessage()
                        logReportIncludeLog = true
                    } else {
                        receivedTvLogReport = null
                    }
                    phase = TvLinkPhase.AUTHORIZING
                }.onFailure { err ->
                    val msg = err.message ?: "无法连接到电视端"
                    scanBanner = msg
                    phase = if (embedded) TvLinkPhase.HUB else TvLinkPhase.SCANNING
                }
            }
            return
        }

        // 2. 识别 Web 端 NAS 增强服务 / 音乐源引擎配对二维码（anibox:// 或 anibox-music://）
        if (trimmed.startsWith("anibox://", ignoreCase = true) ||
            trimmed.startsWith("anibox-music://", ignoreCase = true)
        ) {
            if (onCustomRawResult?.invoke(trimmed) == true) {
                onDismiss()
                return
            }
            val (srv, auth) = NasServiceStore.parseMusicLinkOrPair(trimmed)
            if (srv.isNotBlank()) {
                scannedNasTarget = ScannedNasPairTarget(serverUrl = srv, authCode = auth)
                actionError = null
                scanBanner = null
                phase = TvLinkPhase.NAS_PAIR_CONFIRM
                return
            }
        }

        // 3. 交由特定调用方消费（例如在线源页扫码识别 http(s) 订阅链接）
        if (onCustomRawResult?.invoke(trimmed) == true) {
            onDismiss()
            return
        }

        scanBanner = "未识别到 AniBox 电视二维码或 NAS 配对码"
    }

    val hubGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            QrCodeImageDecoder.decodeFromUri(context, uri)
                .onSuccess { text -> handleQrRawText(text) }
                .onFailure { err -> scanBanner = err.message ?: "图片中未识别到二维码" }
        }
    }

    fun submitAuthorization() {
        val payload = activePayload ?: return
        if (busy) return
        actionError = null

        if (payload.parsedPurpose == TvPairPurpose.LOG_REPORT) {
            val report = receivedTvLogReport
            if (report == null) {
                actionError = "电视端日志数据缺失，请重新扫码"
                return
            }
            val content = logReportMessage.trim().ifBlank { report.buildDefaultTicketMessage() }
            if (content.length < 4) {
                actionError = "请填写至少 4 个字的问题说明"
                return
            }
            busy = true
            scope.launch {
                val uploadLog = if (logReportIncludeLog) {
                    buildString {
                        appendLine("[TV 日志扫码代发] 手机端：AniBox Mobile v${BuildConfig.VERSION_NAME} (${TvLinkClient.currentMobileDeviceName()})")
                        append(report.logText)
                    }
                } else {
                    ""
                }
                feedbackClient.submit(
                    message = content,
                    contact = logReportContact,
                    aid = feedbackStore.getOrCreateAid(),
                    appVersion = report.tvAppVersion.ifBlank { "1.0.0" },
                    osDesc = report.tvOsDesc.ifBlank { "Android TV" },
                    arch = report.tvArch.ifBlank { "arm64-v8a" },
                    logText = uploadLog,
                    page = "tv-qr-report",
                ).onSuccess { ticketId ->
                    feedbackStore.saveLastContact(logReportContact)
                    feedbackStore.prependTicket(ticketId, content)
                    onTicketSubmitted?.invoke(ticketId)
                    // 尽力将工单号加密回传电视端（即便电视已关闭扫码弹窗也不影响工单发布成功）
                    TvLinkClient.commit(
                        payload = payload,
                        commitBody = TvPairCommitBody(
                            mode = "log_report_ack",
                            ticketId = ticketId,
                            ticketSummary = content.take(60),
                        ),
                    )
                    busy = false
                    doneMessage = "电视日志工单已发布（$ticketId）"
                    doneSubMessage = "后续开发者回复可在「我的 → 问题反馈 → 我的工单」中查看并继续沟通"
                    phase = TvLinkPhase.DONE
                }.onFailure { err ->
                    busy = false
                    val msg = err.message ?: "发布电视日志工单失败"
                    AppErrorReporter.reportThrowable("反馈", "TV扫码代发工单失败：$msg", err)
                    actionError = msg
                }
            }
            return
        }

        val packedVodSources = tvboxState.vodSources
            .sortedByDescending { it.enabled }
            .take(120)
            .map { src -> if (src.ext.length > 4096) src.copy(ext = src.ext.take(4096)) else src }
        val packedLiveSources = tvboxState.liveSources.take(24)

        val body = when (payload.parsedPurpose) {
            TvPairPurpose.LOGIN -> {
                val syncNasUrl = if (alsoSyncNasConfig) nasConfig.normalizedBaseUrl() else ""
                val syncNasCode = if (alsoSyncNasConfig) nasConfig.authCode else ""
                val syncDanmu = if (alsoSyncNasConfig) {
                    danmakuSources.customSources.firstOrNull { it.enabled && it.baseUrl.isNotBlank() }?.baseUrl.orEmpty()
                } else {
                    ""
                }
                val syncOnline = alsoSyncOnlineSources && hasOnlineSources
                if (useCurrentSession && session != null) {
                    TvPairCommitBody(
                        mode = "session",
                        session = session,
                        nasBaseUrl = syncNasUrl,
                        nasAuthCode = syncNasCode,
                        customDanmuUrl = syncDanmu,
                        tvboxSyncProvided = syncOnline,
                        tvboxPanelEnabled = if (syncOnline) tvboxState.panelEnabled else false,
                        tvboxLastConfigUrl = if (syncOnline) tvboxState.lastConfigUrl else "",
                        tvboxVodSources = if (syncOnline) packedVodSources else emptyList(),
                        tvboxLiveSources = if (syncOnline) packedLiveSources else emptyList(),
                    )
                } else {
                    val srv = manualServer.trim()
                    val usr = manualUsername.trim()
                    if (srv.isBlank() || usr.isBlank()) {
                        actionError = "请填写服务器地址与用户名"
                        return
                    }
                    TvPairCommitBody(
                        mode = "credentials",
                        server = srv,
                        username = usr,
                        password = manualPassword,
                        nasBaseUrl = syncNasUrl,
                        nasAuthCode = syncNasCode,
                        customDanmuUrl = syncDanmu,
                        tvboxSyncProvided = syncOnline,
                        tvboxPanelEnabled = if (syncOnline) tvboxState.panelEnabled else false,
                        tvboxLastConfigUrl = if (syncOnline) tvboxState.lastConfigUrl else "",
                        tvboxVodSources = if (syncOnline) packedVodSources else emptyList(),
                        tvboxLiveSources = if (syncOnline) packedLiveSources else emptyList(),
                    )
                }
            }

            TvPairPurpose.CONFIG -> {
                val syncOnline = cfgSyncOnlineSources && hasOnlineSources
                if (cfgNasUrl.isBlank() && cfgNasCode.isBlank() && cfgM3uUrl.isBlank() && cfgDanmuUrl.isBlank() && !syncOnline) {
                    actionError = "请至少填写或开启一项需要同步到电视的配置"
                    return
                }
                TvPairCommitBody(
                    mode = "config",
                    nasBaseUrl = cfgNasUrl.trim(),
                    nasAuthCode = cfgNasCode.trim(),
                    customM3uUrl = cfgM3uUrl.trim(),
                    customDanmuUrl = cfgDanmuUrl.trim(),
                    tvboxSyncProvided = syncOnline,
                    tvboxPanelEnabled = if (syncOnline) tvboxState.panelEnabled else false,
                    tvboxLastConfigUrl = if (syncOnline) tvboxState.lastConfigUrl else "",
                    tvboxVodSources = if (syncOnline) packedVodSources else emptyList(),
                    tvboxLiveSources = if (syncOnline) packedLiveSources else emptyList(),
                )
            }

            TvPairPurpose.SEARCH -> {
                val kw = searchKeyword.trim()
                if (kw.isBlank()) {
                    actionError = "请输入要推送到电视的片名或关键词"
                    return
                }
                TvPairCommitBody(mode = "search", keyword = kw)
            }

            TvPairPurpose.LOG_REPORT -> return
        }

        busy = true
        scope.launch {
            TvLinkClient.commit(payload, body)
                .onSuccess { resp ->
                    busy = false
                    if (payload.parsedPurpose == TvPairPurpose.SEARCH) {
                        val kw = searchKeyword.trim()
                        sentKeywords = (listOf(kw) + sentKeywords.filterNot { it == kw }).take(6)
                        searchKeyword = ""
                        searchToast = resp.msg.ifBlank { "已推送搜索词：$kw" }
                    } else {
                        doneMessage = resp.msg.ifBlank { "已完成电视端授权" }
                        doneSubMessage = ""
                        phase = TvLinkPhase.DONE
                    }
                }
                .onFailure { err ->
                    busy = false
                    actionError = err.message ?: "发送到电视端失败"
                }
        }
    }

    when (phase) {
        TvLinkPhase.SCANNING -> {
            BackHandler {
                if (embedded) phase = TvLinkPhase.HUB else onDismiss()
            }
            TvQrScannerView(
                bannerMessage = scanBanner,
                onQrDetected = ::handleQrRawText,
                onBannerMessage = { scanBanner = it },
                onBack = { if (embedded) phase = TvLinkPhase.HUB else onDismiss() },
                title = scannerTitle,
                hintText = scannerHint,
                modifier = modifier,
            )
        }

        TvLinkPhase.HUB -> {
            ProfileSubPageScaffold(
                title = "连接 AniBox TV",
                onBack = onDismiss,
            ) {
                SettingsGroupCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF0A84FF).copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tv,
                                contentDescription = null,
                                tint = Color(0xFF0A84FF),
                                modifier = Modifier.size(30.dp),
                            )
                        }
                        Text(
                            text = "扫码授权电视端登录、同步与日志上报",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = "请先在电视打开 AniBox TV 的登录、直播配置、问题诊断或报错页面，再使用本机扫描屏幕上的动态二维码",
                            fontSize = 13.sp,
                            color = palette.text2,
                        )
                        if (!scanBanner.isNullOrBlank()) {
                            Text(
                                text = scanBanner.orEmpty(),
                                fontSize = 13.sp,
                                color = palette.danger,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = { phase = TvLinkPhase.SCANNING },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF0A84FF),
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.QrCodeScanner, null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("开启扫一扫", fontWeight = FontWeight.SemiBold)
                            }
                            OutlinedButton(
                                onClick = { hubGalleryLauncher.launch("image/*") },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.PhotoLibrary, null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("相册识别", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        TvLinkPhase.CONNECTING -> {
            ProfileSubPageScaffold(
                title = "连接电视",
                onBack = { phase = if (embedded) TvLinkPhase.HUB else TvLinkPhase.SCANNING },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 80.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        CircularProgressIndicator(color = Color(0xFF0A84FF))
                        Text(
                            text = "正在与 ${activePayload?.tvDevice.orEmpty().ifBlank { "AniBox TV" }} 建立安全连接",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                        )
                    }
                }
            }
        }

        TvLinkPhase.AUTHORIZING -> {
            val payload = activePayload
            val purpose = payload?.parsedPurpose ?: TvPairPurpose.LOGIN
            val pageTitle = when (purpose) {
                TvPairPurpose.LOGIN -> "授权登录电视"
                TvPairPurpose.CONFIG -> "同步配置到电视"
                TvPairPurpose.SEARCH -> "向电视推送搜索"
                TvPairPurpose.LOG_REPORT -> "一键发布电视日志"
            }
            ProfileSubPageScaffold(
                title = pageTitle,
                onBack = { phase = if (embedded) TvLinkPhase.HUB else TvLinkPhase.SCANNING },
            ) {
                // 目标电视设备摘要卡
                SettingsGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF0A84FF).copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tv,
                                contentDescription = null,
                                tint = Color(0xFF0A84FF),
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = connectedTvDevice.ifBlank { "AniBox TV" },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.text0,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "端到端加密通道已建立，支持跨网络授权",
                                fontSize = 12.sp,
                                color = palette.success,
                            )
                        }
                    }
                }

                val fieldColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFF0A84FF),
                    unfocusedBorderColor = palette.text3.copy(alpha = 0.35f),
                    focusedTextColor = palette.text0,
                    unfocusedTextColor = palette.text0,
                    focusedLabelColor = Color(0xFF0A84FF),
                    unfocusedLabelColor = palette.text2,
                )

                when (purpose) {
                    TvPairPurpose.LOGIN -> {
                        if (session != null) {
                            SettingsGroupCard {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        ModeChoiceChip(
                                            text = "当前账号一键授权",
                                            selected = useCurrentSession,
                                            onClick = { useCurrentSession = true },
                                            modifier = Modifier.weight(1f),
                                        )
                                        ModeChoiceChip(
                                            text = "输入其他账号",
                                            selected = !useCurrentSession,
                                            onClick = { useCurrentSession = false },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    if (useCurrentSession) {
                                        SettingsCardDivider()
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                text = "即将授权给电视的飞牛账号",
                                                fontSize = 12.sp,
                                                color = palette.text2,
                                            )
                                            Text(
                                                text = session.username.ifBlank { "飞牛影视账号" },
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = palette.text0,
                                            )
                                            Text(
                                                text = session.server,
                                                fontSize = 13.sp,
                                                color = palette.text2,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (session.hasDualRoutes) {
                                                Text(
                                                    text = "将同时同步内网与外网双线路配置",
                                                    fontSize = 12.sp,
                                                    color = Color(0xFF0A84FF),
                                                )
                                            }
                                        }
                                    } else {
                                        OutlinedTextField(
                                            value = manualServer,
                                            onValueChange = { manualServer = it },
                                            label = { Text("飞牛服务器地址") },
                                            singleLine = true,
                                            colors = fieldColors,
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = manualUsername,
                                            onValueChange = { manualUsername = it },
                                            label = { Text("用户名") },
                                            singleLine = true,
                                            colors = fieldColors,
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = manualPassword,
                                            onValueChange = { manualPassword = it },
                                            label = { Text("密码") },
                                            singleLine = true,
                                            visualTransformation = PasswordVisualTransformation(),
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                            colors = fieldColors,
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                        } else {
                            SettingsGroupCard {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = "手机端当前未登录飞牛，可直接填写服务器信息推送给电视登录",
                                        fontSize = 13.sp,
                                        color = palette.text2,
                                    )
                                    OutlinedTextField(
                                        value = manualServer,
                                        onValueChange = { manualServer = it },
                                        label = { Text("飞牛服务器地址") },
                                        singleLine = true,
                                        colors = fieldColors,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = manualUsername,
                                        onValueChange = { manualUsername = it },
                                        label = { Text("用户名") },
                                        singleLine = true,
                                        colors = fieldColors,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = manualPassword,
                                        onValueChange = { manualPassword = it },
                                        label = { Text("密码") },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        colors = fieldColors,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }

                        if (nasConfig.normalizedBaseUrl().isNotEmpty() ||
                            danmakuSources.customSources.any { it.enabled && it.baseUrl.isNotBlank() }
                        ) {
                            SettingsGroupCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "一并同步 NAS 服务与弹幕源",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text0,
                                        )
                                        Text(
                                            text = "同步本机已配置的 NAS 增强服务授权与自建弹幕地址",
                                            fontSize = 12.sp,
                                            color = palette.text2,
                                        )
                                    }
                                    Switch(
                                        checked = alsoSyncNasConfig,
                                        onCheckedChange = { alsoSyncNasConfig = it },
                                    )
                                }
                            }
                        }

                        if (hasOnlineSources) {
                            SettingsGroupCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "一并同步在线源",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text0,
                                        )
                                        val statusDesc = if (tvboxState.panelEnabled) {
                                            "已开启，将同步 ${tvboxState.vodSources.size} 个点播源（启用 $enabledOnlineCount 个）"
                                        } else {
                                            "将同步 ${tvboxState.vodSources.size} 个在线源配置至电视"
                                        }
                                        Text(
                                            text = statusDesc,
                                            fontSize = 12.sp,
                                            color = palette.text2,
                                        )
                                    }
                                    Switch(
                                        checked = alsoSyncOnlineSources,
                                        onCheckedChange = { alsoSyncOnlineSources = it },
                                    )
                                }
                            }
                        }
                    }

                    TvPairPurpose.CONFIG -> {
                        if (hasOnlineSources) {
                            SettingsGroupCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "同步本机在线源清单",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text0,
                                        )
                                        val statusDesc = if (tvboxState.panelEnabled) {
                                            "已开启，将同步 ${tvboxState.vodSources.size} 个点播源（启用 $enabledOnlineCount 个）"
                                        } else {
                                            "当前共 ${tvboxState.vodSources.size} 个源，同步后可在电视端直接开启使用"
                                        }
                                        Text(
                                            text = statusDesc,
                                            fontSize = 12.sp,
                                            color = palette.text2,
                                        )
                                    }
                                    Switch(
                                        checked = cfgSyncOnlineSources,
                                        onCheckedChange = { cfgSyncOnlineSources = it },
                                    )
                                }
                            }
                        }
                        SettingsGroupCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedTextField(
                                    value = cfgM3uUrl,
                                    onValueChange = { cfgM3uUrl = it },
                                    label = { Text("自定义 IPTV 订阅地址（M3U / M3U8）") },
                                    singleLine = true,
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = cfgNasUrl,
                                    onValueChange = { cfgNasUrl = it },
                                    label = { Text("AniBox NAS 增强服务地址") },
                                    singleLine = true,
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = cfgNasCode,
                                    onValueChange = { cfgNasCode = it },
                                    label = { Text("NAS 授权码（ABK1_）") },
                                    singleLine = true,
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = cfgDanmuUrl,
                                    onValueChange = { cfgDanmuUrl = it },
                                    label = { Text("自建弹幕服务地址") },
                                    singleLine = true,
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }

                    TvPairPurpose.SEARCH -> {
                        SettingsGroupCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                OutlinedTextField(
                                    value = searchKeyword,
                                    onValueChange = { searchKeyword = it },
                                    label = { Text("输入片名或番剧名称") },
                                    singleLine = true,
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (!searchToast.isNullOrBlank()) {
                                    Text(
                                        text = searchToast.orEmpty(),
                                        fontSize = 13.sp,
                                        color = palette.success,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                if (sentKeywords.isNotEmpty()) {
                                    Text("已发送记录", fontSize = 12.sp, color = palette.text2)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        sentKeywords.take(3).forEach { hist ->
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(Color(0xFF0A84FF).copy(alpha = 0.14f))
                                                    .clickable { searchKeyword = hist }
                                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                            ) {
                                                Text(hist, fontSize = 12.sp, color = Color(0xFF0A84FF))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    TvPairPurpose.LOG_REPORT -> {
                        val report = receivedTvLogReport
                        if (report != null) {
                            TvLogReportConfirmSection(
                                report = report,
                                message = logReportMessage,
                                onMessageChange = { logReportMessage = it },
                                contact = logReportContact,
                                onContactChange = { logReportContact = it },
                                includeLog = logReportIncludeLog,
                                onIncludeLogChange = { logReportIncludeLog = it },
                                fieldColors = fieldColors,
                            )
                        }
                    }
                }

                if (!actionError.isNullOrBlank()) {
                    Text(
                        text = actionError.orEmpty(),
                        fontSize = 13.sp,
                        color = palette.danger,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                val submitLabel = when (purpose) {
                    TvPairPurpose.LOGIN -> if (useCurrentSession && session != null) "确认授权登录电视" else "推送账号至电视登录"
                    TvPairPurpose.CONFIG -> "同步配置到电视"
                    TvPairPurpose.SEARCH -> "发送到电视搜索"
                    TvPairPurpose.LOG_REPORT -> "一键发布电视日志工单"
                }

                Button(
                    onClick = ::submitAuthorization,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF0A84FF),
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (purpose == TvPairPurpose.SEARCH) Icons.Rounded.Search else Icons.Rounded.Send,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(submitLabel, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        TvLinkPhase.NAS_PAIR_CONFIRM -> {
            val target = scannedNasTarget
            ProfileSubPageScaffold(
                title = "配对 NAS 增强服务",
                onBack = { phase = if (embedded) TvLinkPhase.HUB else TvLinkPhase.SCANNING },
            ) {
                SettingsGroupCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "已识别 AniBox NAS 增强服务配对码",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = "服务地址：${target?.serverUrl.orEmpty()}",
                            fontSize = 13.sp,
                            color = palette.text1,
                        )
                        Text(
                            text = if (target?.authCode.isNullOrBlank()) "授权码：未附带（激活后可在设置页补充）" else "授权码：已自动解析",
                            fontSize = 13.sp,
                            color = palette.text2,
                        )
                    }
                }
                if (!actionError.isNullOrBlank()) {
                    Text(
                        text = actionError.orEmpty(),
                        fontSize = 13.sp,
                        color = palette.danger,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                Button(
                    onClick = {
                        if (busy || target == null) return@Button
                        busy = true
                        actionError = null
                        scope.launch {
                            val store = NasServiceStore(context)
                            val baseCfg = store.load().copy(
                                enabled = true,
                                serverUrl = target.serverUrl,
                                authCode = target.authCode.ifBlank { store.load().authCode },
                            )
                            store.save(baseCfg)
                            val res = store.activateAndProbe(baseCfg, BuildConfig.VERSION_NAME)
                            busy = false
                            res.onSuccess { r ->
                                val synced = baseCfg.copy(
                                    enabled = true,
                                    instanceId = r.instanceId,
                                    useIptv = true,
                                    iptvPlaylistPath = r.iptvEndpoint,
                                    iptvEpgPath = r.iptvEpgEndpoint,
                                    iptvServerVersion = r.iptvVersion,
                                )
                                store.save(synced)
                                if (r.iptv) {
                                    IptvRepository.syncFromNas(context, force = true, overrideConfig = synced)
                                }
                                connectedTvDevice = target.serverUrl
                                doneMessage = "NAS 增强服务已激活（v${r.serverVersion.ifBlank { "2.0" }}）"
                                doneSubMessage = "弹幕、直播、短剧与音乐源引擎配置已自动联动就绪"
                                phase = TvLinkPhase.DONE
                            }.onFailure { err ->
                                actionError = err.message ?: "激活 NAS 增强服务失败"
                            }
                        }
                    },
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF0A84FF),
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("一键保存并激活 NAS 服务", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        TvLinkPhase.DONE -> {
            val doneTitle = when (activePayload?.parsedPurpose) {
                TvPairPurpose.LOG_REPORT -> "电视日志已发布"
                else -> if (scannedNasTarget != null && activePayload == null) "NAS 服务已配对" else "电视授权完成"
            }
            ProfileSubPageScaffold(
                title = doneTitle,
                onBack = onDismiss,
            ) {
                SettingsGroupCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = palette.success,
                            modifier = Modifier.size(54.dp),
                        )
                        Text(
                            text = doneMessage.ifBlank { "已完成电视端授权" },
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = connectedTvDevice.ifBlank { "AniBox TV" },
                            fontSize = 13.sp,
                            color = palette.text2,
                        )
                        if (doneSubMessage.isNotBlank()) {
                            Text(
                                text = doneSubMessage,
                                fontSize = 13.sp,
                                color = palette.text1,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { phase = TvLinkPhase.SCANNING },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("继续扫码", fontWeight = FontWeight.SemiBold)
                            }
                            Button(
                                onClick = {
                                    if (embedded) phase = TvLinkPhase.HUB else onDismiss()
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF0A84FF),
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("完成", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val shape = RoundedCornerShape(11.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (selected) Color(0xFF0A84FF) else palette.text3.copy(alpha = 0.12f),
            )
            .border(
                width = 1.dp,
                color = if (selected) Color(0xFF0A84FF) else Color.Transparent,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (selected) Color.White else palette.text1,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
