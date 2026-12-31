package com.anibox.tv.ui.login

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.FnSession
import com.anibox.core.network.TvPairPurpose
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvConfigSyncApplier
import com.anibox.tv.data.TvConfigSyncBundle
import com.anibox.tv.data.TvLanPushEvent
import com.anibox.tv.data.TvPairStage
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvGlassAmbientCanvas
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.TvQrCodeImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalFocusChain
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * TV 端双栏登录页（自适应 480dp 平板模式与 540dp+ 影院屏，无内容截断）：
 * - 左栏：AniBox 手机端专属动态一次性二维码（仅 AniBox 手机端扫一扫可识别，有效期 180 秒可刷新，实时展示握手授权态）；
 * - 右栏：Apple TV 风格紧凑手动直连表单 + 最近服务器一键回填。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvLoginScreen(
    onBack: () -> Unit,
    onLoginSuccess: (FnSession) -> Unit,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()
    val history = remember { container.sessionStore.loadHistory() }
    val existing = remember { container.sessionStore.load() }

    var server by remember { mutableStateOf(existing?.server ?: history.firstOrNull()?.server ?: "http://192.168.") }
    var username by remember { mutableStateOf(existing?.username ?: history.firstOrNull()?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val pairState by container.lanPushServer.sessionState.collectAsState()
    var remainingSec by remember { mutableIntStateOf(600) }

    val sessionOwner = remember { Any() }
    val backFocus = remember { FocusRequester() }
    val qrRefreshFocus = remember { FocusRequester() }
    val extraHistory = remember(history) { history.drop(1).take(2) }
    val formChain = rememberTvVerticalFocusChain(
        buildList {
            add("server" to 1)
            add("username" to 1)
            add("password" to 1)
            add("primary_actions" to if (history.isNotEmpty()) 2 else 1)
            if (extraHistory.isNotEmpty()) {
                add("extra_history" to extraHistory.size)
            }
        },
    )

    // 进页后把初始焦点可靠落到左栏「换一码」（方便扫码或按右键进入表单），避免遥控器无焦点盲摸
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { qrRefreshFocus.requestFocus() }
    }

    fun refreshQrCode(manual: Boolean = true) {
        val cooldown = container.lanPushServer.createSession(
            TvPairPurpose.LOGIN,
            manual = manual,
            owner = sessionOwner,
        )
        if (cooldown > 0) {
            TvToastBus.show("刷新太频繁，请 $cooldown 秒后再试")
        }
    }

    fun applyOptionalConfigSync(bundle: TvConfigSyncBundle?, fromDevice: String = "") {
        TvConfigSyncApplier.apply(
            container = container,
            bundle = bundle,
            scope = scope,
            fromDevice = fromDevice,
            showToast = false,
        )
    }

    fun submitLogin(srv: String, usr: String, pwd: String, syncBundle: TvConfigSyncBundle? = null) {
        if (busy) return
        val cleanSrv = srv.trim()
        val cleanUsr = usr.trim()
        if (cleanSrv.isBlank() || cleanUsr.isBlank()) {
            errorMsg = "请填写服务器地址与用户名"
            return
        }
        busy = true
        errorMsg = null
        scope.launch {
            container.apiClient.loginDirect(cleanSrv, cleanUsr, pwd)
                .onSuccess { (finalBase, token) ->
                    val saved = container.sessionStore.save(
                        FnSession(
                            server = finalBase,
                            username = cleanUsr,
                            token = token,
                            loginMode = "direct",
                        ),
                    )
                    applyOptionalConfigSync(syncBundle)
                    busy = false
                    TvToastBus.show("已连接飞牛服务器")
                    onLoginSuccess(saved)
                }
                .onFailure { err ->
                    busy = false
                    val msg = err.message.orEmpty().ifBlank { "登录失败，请核对地址与账号密码" }
                    AppErrorReporter.reportThrowable("TV登录", msg, err)
                    errorMsg = msg
                }
        }
    }

    // 进入登录页时联网生成 10 分钟动态一次性二维码，离开时立刻销毁并停止轮询
    DisposableEffect(sessionOwner) {
        container.lanPushServer.createSession(TvPairPurpose.LOGIN, manual = false, owner = sessionOwner)
        onDispose {
            container.lanPushServer.clearSession(owner = sessionOwner)
        }
    }

    // 每秒更新动态码剩余有效期（10 分钟周期）
    LaunchedEffect(pairState?.pairId, pairState?.stage) {
        val cur = pairState ?: return@LaunchedEffect
        while (cur.stage == TvPairStage.WAITING || cur.stage == TvPairStage.SCANNED) {
            val sec = cur.remainingSec()
            remainingSec = sec
            if (sec <= 0) break
            delay(1000L)
        }
    }

    // 监听手机端专属签名授权事件（一键传输会话或推账号密码）
    LaunchedEffect(Unit) {
        container.lanPushServer.events.collect { ev ->
            when (ev) {
                is TvLanPushEvent.FnSessionTransfer -> {
                    val saved = container.sessionStore.save(ev.session)
                    applyOptionalConfigSync(ev.configSync, ev.fromDevice)
                    val onlineTip = if (ev.configSync?.tvboxSyncProvided == true) "并同步在线源" else ""
                    val tip = if (ev.fromDevice.isNotBlank()) {
                        "已接收 ${ev.fromDevice} 扫码授权$onlineTip"
                    } else {
                        "手机扫码授权成功$onlineTip"
                    }
                    TvToastBus.show(tip)
                    onLoginSuccess(saved)
                }
                is TvLanPushEvent.FnLogin -> {
                    server = ev.server
                    username = ev.username
                    password = ev.password
                    TvToastBus.show("已收到手机端推送的登录信息")
                    submitLogin(ev.server, ev.username, ev.password, ev.configSync)
                }
                else -> Unit
            }
        }
    }

    BackHandler(onBack = onBack)

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
    ) {
        TvGlassAmbientCanvas()
        val compact = maxHeight <= 510.dp
        val outerVerticalPad = if (compact) 16.dp else 26.dp
        val outerHorizontalPad = if (compact) 32.dp else TvMetrics.OverscanHorizontal
        val cardPad = if (compact) 20.dp else 28.dp
        val cardGap = if (compact) 20.dp else 28.dp
        val qrSize = if (compact) 158.dp else 204.dp
        val fieldHeight = if (compact) 42.dp else 48.dp
        val formSpacing = if (compact) 10.dp else 13.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = outerHorizontalPad, vertical = outerVerticalPad),
            verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                TvActionPill(
                    onClick = onBack,
                    horizontalPadding = 18.dp,
                    verticalPadding = if (compact) 8.dp else 10.dp,
                    modifier = Modifier
                        .focusRequester(backFocus)
                        .focusProperties {
                            down = qrRefreshFocus
                            right = formChain.requesterOf("server", 0)
                        },
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.ArrowBack, "返回", tint = fg, modifier = Modifier.size(20.dp))
                    Text("返回", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                }
                Text(
                    text = "连接飞牛影视",
                    color = palette.textPrimary,
                    fontSize = if (compact) 24.sp else 30.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(cardGap),
            ) {
                // 左栏：AniBox 手机端专属动态扫码授权
                Column(
                    modifier = Modifier
                        .weight(0.92f)
                        .fillMaxHeight()
                        .tvFrostedGlass(shape = RoundedCornerShape(TvMetrics.RadiusXl), level = TvGlassLevel.PANEL)
                        .padding(horizontal = cardPad, vertical = if (compact) 16.dp else 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TvAnimatedIcon(
                            Icons.Rounded.QrCodeScanner,
                            null,
                            tint = palette.accent,
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            text = "AniBox 手机端扫码登录",
                            color = palette.textPrimary,
                            fontSize = if (compact) 19.sp else 23.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }

                    Spacer(modifier = Modifier.height(if (compact) 12.dp else 18.dp))

                    val curPair = pairState
                    Box(
                        modifier = Modifier.size(qrSize),
                        contentAlignment = Alignment.Center,
                    ) {
                        TvQrCodeImage(
                            content = curPair?.qrContent.orEmpty(),
                            modifier = Modifier.fillMaxSize(),
                            padding = if (compact) 8.dp else 10.dp,
                        )

                        // 加载中 / 已扫码 / 已确认 / 已过期 / 联网异常 动态蒙层
                        when (curPair?.stage) {
                            null, TvPairStage.LOADING -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xD9383E4A)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            color = palette.accent,
                                            strokeWidth = 2.5.dp,
                                            modifier = Modifier.size(26.dp),
                                        )
                                        Text(
                                            text = "正在生成",
                                            color = palette.textSecondary,
                                            fontSize = 12.sp,
                                        )
                                    }
                                }
                            }

                            TvPairStage.ERROR -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xE0383E4A))
                                        .padding(12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = curPair.errorMsg.ifBlank { "联网失败" },
                                            color = palette.danger,
                                            fontSize = 12.sp,
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        TvActionPill(
                                            onClick = { refreshQrCode(manual = true) },
                                            primary = true,
                                            horizontalPadding = 14.dp,
                                            verticalPadding = 6.dp,
                                        ) { _, fg ->
                                            TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(14.dp))
                                            Text("重试", color = fg, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }

                            TvPairStage.SCANNED -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xD9383E4A))
                                        .padding(14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        TvAnimatedIcon(
                                            Icons.Rounded.CheckCircle,
                                            null,
                                            tint = palette.success,
                                            modifier = Modifier.size(34.dp),
                                        )
                                        Text(
                                            text = "已在手机扫码",
                                            color = palette.textPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            text = curPair.scannedDevice.ifBlank { "请在手机端确认授权" },
                                            color = palette.textSecondary,
                                            fontSize = 12.sp,
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }

                            TvPairStage.CONFIRMED -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xD9383E4A)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            color = palette.accent,
                                            strokeWidth = 2.5.dp,
                                            modifier = Modifier.size(28.dp),
                                        )
                                        Text(
                                            text = "正在登录",
                                            color = palette.textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }

                            TvPairStage.EXPIRED -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xEB0D121C))
                                        .padding(12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Text(
                                            text = "二维码已过期",
                                            color = palette.textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        TvActionPill(
                                            onClick = { refreshQrCode() },
                                            primary = true,
                                            horizontalPadding = 16.dp,
                                            verticalPadding = 7.dp,
                                        ) { _, fg ->
                                            TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(15.dp))
                                            Text("刷新", color = fg, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }

                            else -> Unit
                        }
                    }

                    Spacer(modifier = Modifier.height(if (compact) 12.dp else 16.dp))

                    Text(
                        text = "打开 AniBox 手机端「我的」扫一扫授权",
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(modifier = Modifier.height(if (compact) 8.dp else 10.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val timeText = String.format(Locale.US, "%02d:%02d", remainingSec / 60, remainingSec % 60)
                        val statusText = when (curPair?.stage) {
                            null, TvPairStage.LOADING -> "正在联网"
                            TvPairStage.SCANNED -> "等待手机确认"
                            TvPairStage.EXPIRED -> "已暂停"
                            TvPairStage.ERROR -> "请重试或手动登录"
                            else -> "有效 $timeText"
                        }
                        Text(
                            text = statusText,
                            color = if (curPair?.stage == TvPairStage.SCANNED) palette.success else palette.textSecondary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        TvActionPill(
                            onClick = { refreshQrCode(manual = true) },
                            horizontalPadding = 14.dp,
                            verticalPadding = 7.dp,
                            modifier = Modifier
                                .focusRequester(qrRefreshFocus)
                                .focusProperties {
                                    up = backFocus
                                    left = FocusRequester.Cancel
                                    down = FocusRequester.Cancel
                                    right = formChain.firstAvailableRequester()
                                },
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(16.dp))
                            Text("换一码", color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                // 右栏：遥控器手动直连输入（紧凑浅灰半透玻璃，480dp 下整屏完整不截断）
                Column(
                    modifier = Modifier
                        .weight(1.12f)
                        .fillMaxHeight()
                        .tvFrostedGlass(shape = RoundedCornerShape(TvMetrics.RadiusXl), level = TvGlassLevel.PANEL)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = cardPad, vertical = if (compact) 16.dp else 22.dp),
                    verticalArrangement = Arrangement.spacedBy(formSpacing),
                ) {
                    Text(
                        text = "手动直连登录",
                        color = palette.textPrimary,
                        fontSize = if (compact) 19.sp else 23.sp,
                        fontWeight = FontWeight.SemiBold,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.warning.copy(alpha = 0.16f))
                            .border(
                                width = 1.dp,
                                color = palette.warning.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(12.dp),
                            )
                            .padding(horizontal = 12.dp, vertical = if (compact) 7.dp else 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvAnimatedIcon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = palette.warning,
                            modifier = Modifier.size(if (compact) 18.dp else 20.dp),
                        )
                        Text(
                            text = buildAnnotatedString {
                                withStyle(SpanStyle(color = palette.warning, fontWeight = FontWeight.Bold)) {
                                    append("此处请登录「飞牛影视」账号，不是「飞牛 NAS」系统账号。")
                                }
                                withStyle(SpanStyle(color = palette.textSecondary)) {
                                    append("使用 NAS 账号请在手机端「FN ID 远程」登录后扫码同步。")
                                }
                            },
                            fontSize = if (compact) 12.5.sp else 14.sp,
                            lineHeight = if (compact) 17.sp else 20.sp,
                        )
                    }

                    TvCompactTextField(
                        label = "服务器地址",
                        value = server,
                        onValueChange = { server = it },
                        placeholder = "http://192.168.1.10:5666",
                        fieldHeight = fieldHeight,
                        inputModifier = formChain.itemModifier(
                            rowKey = "server",
                            itemIndex = 0,
                            upOverride = backFocus,
                            leftOverride = qrRefreshFocus,
                        ),
                        onMoveUp = { runCatching { backFocus.requestFocus() } },
                        onMoveDown = { runCatching { formChain.requesterOf("username", 0).requestFocus() } },
                        onMoveLeft = { runCatching { qrRefreshFocus.requestFocus() } },
                        onSubmitEnter = { runCatching { formChain.requesterOf("username", 0).requestFocus() } },
                    )

                    TvCompactTextField(
                        label = "飞牛影视账号",
                        value = username,
                        onValueChange = { username = it },
                        placeholder = "输入飞牛影视账号（非飞牛 NAS 账号）",
                        fieldHeight = fieldHeight,
                        inputModifier = formChain.itemModifier(
                            rowKey = "username",
                            itemIndex = 0,
                            leftOverride = qrRefreshFocus,
                        ),
                        onMoveUp = { runCatching { formChain.requesterOf("server", 0).requestFocus() } },
                        onMoveDown = { runCatching { formChain.requesterOf("password", 0).requestFocus() } },
                        onMoveLeft = { runCatching { qrRefreshFocus.requestFocus() } },
                        onSubmitEnter = { runCatching { formChain.requesterOf("password", 0).requestFocus() } },
                    )

                    TvCompactTextField(
                        label = "密码",
                        value = password,
                        onValueChange = { password = it },
                        placeholder = "输入密码",
                        isPassword = true,
                        fieldHeight = fieldHeight,
                        inputModifier = formChain.itemModifier(
                            rowKey = "password",
                            itemIndex = 0,
                            leftOverride = qrRefreshFocus,
                        ),
                        onMoveUp = { runCatching { formChain.requesterOf("username", 0).requestFocus() } },
                        onMoveDown = { runCatching { formChain.entryRequester("primary_actions", 0).requestFocus() } },
                        onMoveLeft = { runCatching { qrRefreshFocus.requestFocus() } },
                        onSubmitEnter = { submitLogin(server, username, password) },
                    )

                    if (!errorMsg.isNullOrBlank()) {
                        Text(
                            text = errorMsg.orEmpty(),
                            color = palette.danger,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    FlowRow(
                        modifier = Modifier.padding(top = if (compact) 2.dp else 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TvActionPill(
                            onClick = { submitLogin(server, username, password) },
                            primary = true,
                            enabled = !busy,
                            horizontalPadding = 28.dp,
                            verticalPadding = if (compact) 10.dp else 13.dp,
                            modifier = formChain.itemModifier(
                                rowKey = "primary_actions",
                                itemIndex = 0,
                                leftOverride = qrRefreshFocus,
                            ),
                        ) { _, fg ->
                            if (busy) {
                                CircularProgressIndicator(color = fg, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            } else {
                                TvAnimatedIcon(Icons.Rounded.Login, null, tint = fg, modifier = Modifier.size(20.dp))
                            }
                            Text(
                                text = if (busy) "正在连接" else "立即登录",
                                color = fg,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }

                        if (history.isNotEmpty()) {
                            val latest = history.first()
                            TvActionPill(
                                onClick = {
                                    server = latest.server
                                    username = latest.username
                                },
                                horizontalPadding = 16.dp,
                                verticalPadding = if (compact) 9.dp else 12.dp,
                                modifier = formChain.itemModifier(
                                    rowKey = "primary_actions",
                                    itemIndex = 1,
                                ),
                            ) { _, fg ->
                                Text(
                                    text = "填入 ${latest.username.ifBlank { latest.server.substringAfter("://") }}",
                                    color = fg,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    if (extraHistory.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            extraHistory.forEachIndexed { idx, rec ->
                                TvActionPill(
                                    onClick = {
                                        server = rec.server
                                        username = rec.username
                                    },
                                    horizontalPadding = 14.dp,
                                    verticalPadding = 7.dp,
                                    modifier = formChain.itemModifier(
                                        rowKey = "extra_history",
                                        itemIndex = idx,
                                        leftOverride = if (idx == 0) qrRefreshFocus else null,
                                    ),
                                ) { _, fg ->
                                    Text(
                                        text = "${rec.username} ${rec.server.substringAfter("://")}",
                                        color = fg,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        softWrap = false,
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

/**
 * Apple TV 风格紧凑深槽输入框：
 * 去除 Material 浮动标签破坏边框线条的问题，支持焦点白环高光，保证小屏 TV 与平板模式一屏完整排布。
 */
@Composable
private fun TvCompactTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    fieldHeight: Dp,
    isPassword: Boolean = false,
    inputModifier: Modifier = Modifier,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    onMoveLeft: () -> Unit = {},
    onSubmitEnter: () -> Unit = {},
) {
    val palette = TvThemeTokens.palette
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = label,
            color = if (focused) palette.textPrimary else palette.textSecondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(fieldHeight)
                .clip(shape)
                .background(if (focused) palette.surface2 else palette.surface1)
                .border(
                    width = if (focused) 1.5.dp else 1.dp,
                    color = if (focused) palette.focusRing else palette.glassBorder,
                    shape = shape,
                )
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = palette.textMuted,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                interactionSource = interaction,
                textStyle = TextStyle(
                    color = palette.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                ),
                cursorBrush = SolidColor(palette.accent),
                visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = if (isPassword) {
                    KeyboardOptions(keyboardType = KeyboardType.Password)
                } else {
                    KeyboardOptions.Default
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(inputModifier)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            Key.DirectionUp -> {
                                onMoveUp()
                                true
                            }
                            Key.DirectionDown -> {
                                onMoveDown()
                                true
                            }
                            Key.DirectionLeft -> {
                                if (value.isEmpty()) {
                                    onMoveLeft()
                                    true
                                } else {
                                    false
                                }
                            }
                            Key.Enter, Key.NumPadEnter -> {
                                onSubmitEnter()
                                true
                            }
                            else -> false
                        }
                    },
            )
        }
    }
}
