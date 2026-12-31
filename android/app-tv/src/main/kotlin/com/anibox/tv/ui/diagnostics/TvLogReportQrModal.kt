package com.anibox.tv.ui.diagnostics

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.FnSession
import com.anibox.core.network.TvLogReportPayload
import com.anibox.core.network.TvPairPurpose
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvPairStage
import com.anibox.tv.diagnostics.TvDiagnosticsCollector
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.TvQrCodeImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * TV 端「联动手机扫码一键发布日志工单」居中毛玻璃弹窗：
 * - 打开后自动后台采集脱敏诊断日志（设备环境 + HDR/解码器 + 网络探活 + 报错记录 + 播放轨迹 + 进程 Logcat）；
 * - 端到端 AES-256-GCM 加密暂存至跨网中继，并生成 AniBox 手机端专属动态二维码；
 * - 实时呈现等待扫码 -> 已在手机打开 -> 已成功发布工单（附工单号）的完整闭环状态。
 */
@Composable
fun TvLogReportQrModal(
    request: TvLogReportLaunchRequest,
    session: FnSession?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val playerPrefs by container.prefStore.playerPrefs.collectAsState()
    val pairState by container.lanPushServer.sessionState.collectAsState()
    val activePair = pairState?.takeIf { it.purpose == TvPairPurpose.LOG_REPORT }

    val sessionOwner = remember(request.id) { Any() }
    var preparing by remember(request.id) { mutableStateOf(true) }
    var preparedPayload by remember(request.id) { mutableStateOf<TvLogReportPayload?>(null) }
    var prepareError by remember(request.id) { mutableStateOf<String?>(null) }
    var remainingSec by remember(request.id) { mutableIntStateOf(600) }

    fun collectAndStartSession(manual: Boolean) {
        preparing = true
        prepareError = null
        scope.launch {
            val payload = runCatching {
                TvDiagnosticsCollector.buildQrReportPayload(
                    context = context,
                    session = session,
                    playerPrefs = playerPrefs,
                    triggerSource = request.triggerSource,
                    explicitErrorSummary = request.errorSummary,
                    focusRecord = request.focusRecord,
                    extraContext = request.extraContext,
                )
            }.getOrElse { err ->
                preparing = false
                prepareError = err.message.orEmpty().ifBlank { "采集电视诊断日志失败" }
                return@launch
            }
            preparedPayload = payload
            preparing = false
            val wait = container.lanPushServer.createLogReportSession(
                payload = payload,
                manual = manual,
                owner = sessionOwner,
            )
            if (wait > 0) {
                TvToastBus.show("刷新太频繁，请 $wait 秒后再试")
            }
        }
    }

    DisposableEffect(sessionOwner) {
        collectAndStartSession(manual = false)
        onDispose {
            container.lanPushServer.clearSession(owner = sessionOwner)
        }
    }

    LaunchedEffect(activePair?.pairId, activePair?.stage) {
        val cur = activePair ?: return@LaunchedEffect
        while (cur.stage == TvPairStage.WAITING || cur.stage == TvPairStage.SCANNED) {
            val sec = cur.remainingSec()
            remainingSec = sec
            if (sec <= 0) {
                container.lanPushServer.markExpiredIfNeeded(cur.pairId)
                break
            }
            delay(1000L)
        }
    }

    val stage = activePair?.stage
    val logSizeKb = remember(preparedPayload) {
        val bytes = preparedPayload?.logText?.toByteArray(Charsets.UTF_8)?.size ?: 0
        String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    }

    val modalShape = RoundedCornerShape(TvMetrics.RadiusXl)
    val modalBgBrush = remember {
        Brush.verticalGradient(
            listOf(
                Color(0xFA242A36),
                Color(0xF51A1F29),
            ),
        )
    }
    val modalBorderBrush = remember {
        Brush.verticalGradient(
            listOf(
                Color(0x52FFFFFF),
                Color(0x1CFFFFFF),
            ),
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        val refreshFocus = remember { FocusRequester() }
        val closeFocus = remember { FocusRequester() }
        var modalHasFocus by remember { mutableStateOf(false) }

        LaunchedEffect(request.id) {
            for (attempt in 0 until 8) {
                delay(if (attempt == 0) 40L else 60L)
                if (modalHasFocus) break
                runCatching { closeFocus.requestFocus() }
            }
        }

        BackHandler(onBack = onDismiss)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xDE090C12))
                .padding(horizontal = 56.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 940.dp)
                    .fillMaxWidth()
                    .clip(modalShape)
                    .background(modalBgBrush)
                    .border(1.2.dp, modalBorderBrush, modalShape)
                    .onFocusChanged { modalHasFocus = it.hasFocus }
                    .focusGroup()
                    .padding(34.dp),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
            // 左栏：高清二维码或成功/异常状态块
            Column(
                modifier = Modifier.widthIn(min = 264.dp, max = 284.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(230.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            if (stage == TvPairStage.CONFIRMED) {
                                palette.success.copy(alpha = 0.18f)
                            } else {
                                Color(0xFF141821)
                            },
                        )
                        .border(
                            width = 1.dp,
                            color = if (stage == TvPairStage.CONFIRMED) {
                                palette.success.copy(alpha = 0.55f)
                            } else {
                                Color.White.copy(alpha = 0.24f)
                            },
                            shape = RoundedCornerShape(20.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        preparing || stage == null || stage == TvPairStage.LOADING -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(color = palette.accent, strokeWidth = 2.8.dp)
                                Text(
                                    text = if (preparing) "正在打包脱敏日志" else "正在加密上传中继",
                                    color = palette.textSecondary,
                                    fontSize = 15.sp,
                                )
                            }
                        }

                        !prepareError.isNullOrBlank() || stage == TvPairStage.ERROR -> {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                TvAnimatedIcon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = palette.danger,
                                    modifier = Modifier.size(42.dp),
                                )
                                Text(
                                    text = prepareError ?: activePair?.errorMsg.orEmpty().ifBlank { "生成二维码失败" },
                                    color = palette.danger,
                                    fontSize = 14.sp,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        stage == TvPairStage.CONFIRMED -> {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                TvAnimatedIcon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = palette.success,
                                    modifier = Modifier.size(56.dp),
                                )
                                Text(
                                    text = "已发布工单",
                                    color = palette.textPrimary,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                val tid = activePair?.ackTicketId.orEmpty()
                                if (tid.isNotBlank()) {
                                    Text(
                                        text = "工单号 $tid",
                                        color = palette.success,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        stage == TvPairStage.EXPIRED -> {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                TvAnimatedIcon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = palette.warning,
                                    modifier = Modifier.size(40.dp),
                                )
                                Text(
                                    text = "二维码已过期",
                                    color = palette.warning,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "请点击右侧刷新按钮重新生成",
                                    color = palette.textSecondary,
                                    fontSize = 14.sp,
                                )
                            }
                        }

                        else -> {
                            TvQrCodeImage(
                                content = activePair.qrContent,
                                modifier = Modifier.size(210.dp),
                                sizePx = 420,
                                padding = 10.dp,
                            )
                        }
                    }
                }

                // 二维码底部实时状态标签
                val statusColor = when (stage) {
                    TvPairStage.SCANNED -> palette.accent
                    TvPairStage.CONFIRMED -> palette.success
                    TvPairStage.ERROR -> palette.danger
                    TvPairStage.EXPIRED -> palette.warning
                    else -> palette.textSecondary
                }
                val statusLabel = when {
                    preparing -> "正在自动收集脱敏日志"
                    !prepareError.isNullOrBlank() -> "日志采集异常"
                    stage == TvPairStage.SCANNED -> "已在 ${activePair.scannedDevice.ifBlank { "手机端" }} 扫码，等待一键发布"
                    stage == TvPairStage.CONFIRMED -> "已由 ${activePair.scannedDevice.ifBlank { "手机端" }} 发布，可在手机查看回复"
                    stage == TvPairStage.EXPIRED -> "安全有效期已到，请刷新二维码"
                    stage == TvPairStage.ERROR -> "中继连接异常，请刷新重试"
                    stage == TvPairStage.WAITING -> {
                        val min = remainingSec / 60
                        val sec = remainingSec % 60
                        String.format(Locale.US, "端到端加密有效 %d:%02d（阅后即焚）", min, sec)
                    }
                    else -> "正在准备扫码通道"
                }
                Text(
                    text = statusLabel,
                    color = statusColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // 右栏：报错摘要、包含内容与遥控操作按钮
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(26.dp),
                    )
                    Text(
                        text = "手机扫码一键发布日志",
                        color = palette.textPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Text(
                    text = "打开最新版 AniBox 手机端任意「扫一扫」入口扫描左侧二维码，即可在手机预览脱敏日志并一键发布官方工单，后续回复同步至手机端「我的工单」。",
                    color = palette.textSecondary,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                )

                val summary = preparedPayload?.errorSummary?.ifBlank { request.errorSummary }.orEmpty()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF2D3443))
                        .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "触发来源：${request.triggerSource}",
                        color = palette.accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = summary.ifBlank { "包含最新设备环境、解码能力、报错记录与进程运行日志" },
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (preparedPayload != null) {
                        Text(
                            text = "已打包脱敏日志 $logSizeKb  报错记录 ${preparedPayload?.errorCount ?: 0} 条  AES-256 端到端加密",
                            color = palette.textMuted,
                            fontSize = 14.sp,
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvActionPill(
                        onClick = { collectAndStartSession(manual = true) },
                        enabled = !preparing,
                        horizontalPadding = 20.dp,
                        verticalPadding = 12.dp,
                        modifier = Modifier
                            .focusRequester(refreshFocus)
                            .focusProperties {
                                right = closeFocus
                                left = FocusRequester.Cancel
                                up = FocusRequester.Cancel
                                down = FocusRequester.Cancel
                            },
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(18.dp))
                        Text("刷新二维码", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }

                    TvActionPill(
                        onClick = onDismiss,
                        primary = true,
                        horizontalPadding = 24.dp,
                        verticalPadding = 12.dp,
                        modifier = Modifier
                            .focusRequester(closeFocus)
                            .focusProperties {
                                left = refreshFocus
                                right = FocusRequester.Cancel
                                up = FocusRequester.Cancel
                                down = FocusRequester.Cancel
                            },
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Close, null, tint = fg, modifier = Modifier.size(18.dp))
                        Text(
                            text = if (stage == TvPairStage.CONFIRMED) "完成" else "关闭",
                            color = fg,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            }
        }
    }
}
