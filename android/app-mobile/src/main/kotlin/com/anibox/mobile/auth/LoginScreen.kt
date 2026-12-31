package com.anibox.mobile.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnApiClient
import com.anibox.mobile.R
import com.anibox.mobile.ui.components.AtmosphereBackground
import com.anibox.mobile.ui.components.GlassCard
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.tvlink.MobileQrScanBus
import kotlinx.coroutines.launch

private enum class LoginTab(val label: String, val icon: ImageVector) {
    DIRECT("地址直连", Icons.Rounded.Dns),
    FN_ID("FN ID 远程", Icons.Rounded.Cloud),
}

/**
 * 飞牛影视登录页（Apple 液态玻璃紧凑一屏布局）：
 * - 顶部单行返回 + Logo + 标题，零多余留白
 * - 紧凑液态玻璃输入槽（46dp），默认状态下完整一屏全览，仅弹软键盘时支持滚动避让
 * - 内置简明登录说明与隐私安全说明卡（可展开完整隐私说明弹窗）
 */
@Composable
fun LoginScreen(
    apiClient: FnApiClient,
    initialSession: FnSession?,
    onLoginSuccess: (FnSession) -> Unit,
    onSkipToPlayer: () -> Unit,
) {
    BackHandler(onBack = onSkipToPlayer)

    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val historyStore = remember(context) { LoginHistoryStore(context) }

    var historyList by remember { mutableStateOf(historyStore.load()) }
    var tab by remember { mutableStateOf(LoginTab.DIRECT) }
    val initialRawServer = remember {
        initialSession?.server?.takeIf { it.isNotBlank() }
            ?: historyList.firstOrNull { it.mode == "direct" }?.server.orEmpty()
    }
    val initialParts = remember(initialRawServer) { parseServerParts(initialRawServer) }
    var useHttps by remember { mutableStateOf(initialParts.first) }
    var serverHost by remember { mutableStateOf(initialParts.second) }
    var serverPort by remember { mutableStateOf(initialParts.third) }
    var username by remember {
        mutableStateOf(
            initialSession?.username?.takeIf { it.isNotBlank() }
                ?: historyList.firstOrNull { it.mode == "direct" }?.username.orEmpty()
        )
    }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var fnId by remember {
        mutableStateOf(historyList.firstOrNull { it.mode == "fn_id" }?.fnId.orEmpty())
    }
    var accessCode by remember {
        mutableStateOf(
            initialSession?.accessCode?.takeIf { it.isNotBlank() }
                ?: historyList.firstOrNull { it.mode == "fn_id" }?.accessCode.orEmpty()
        )
    }
    var isLoading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showFnIdDialog by remember { mutableStateOf(false) }

    AtmosphereBackground {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            contentAlignment = if (layout.isLandscapeWide) Alignment.TopCenter else Alignment.TopStart,
        ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (layout.isLandscapeWide) Modifier.widthIn(max = 560.dp) else Modifier),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. 顶部单行：返回 + Logo + 标题
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clickable(onClick = onSkipToPlayer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = palette.text0,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Image(
                    painter = painterResource(id = R.drawable.anibox_logo),
                    contentDescription = "AniBox",
                    modifier = Modifier
                        .size(40.dp)
                        .shadow(8.dp, RoundedCornerShape(12.dp))
                        .clip(RoundedCornerShape(12.dp)),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = "连接飞牛影视",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = palette.text0,
                    )
                    Text(
                        text = "同步片库、字幕与播放进度",
                        fontSize = 11.5.sp,
                        color = palette.text2,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .liquidGlassSurface(cornerRadius = 12.dp, isDark = palette.isDark)
                        .clickable { MobileQrScanBus.open() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = "扫一扫",
                        tint = palette.text0,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // 2. 主表单液态玻璃卡片
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 20.dp,
                strong = true,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 登录方式两段切换胶囊
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        LoginTab.entries.forEach { item ->
                            val selected = tab == item
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (selected) palette.primary else Color.Transparent)
                                    .clickable {
                                        tab = item
                                        errorMsg = null
                                    }
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = null,
                                    tint = if (selected) palette.primaryOn else palette.text1,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(modifier = Modifier.size(5.dp))
                                Text(
                                    text = item.label,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) palette.primaryOn else palette.text1,
                                )
                            }
                        }
                    }

                    // 最近登录历史快捷胶囊（一键回填服务器/账号或 FN ID，支持单条删除）
                    if (historyList.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.History,
                                    contentDescription = null,
                                    tint = palette.text2,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "最近登录",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.text2,
                                )
                            }
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(historyList, key = { it.id }) { item ->
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                            .clickable {
                                                errorMsg = null
                                                if (item.mode == "fn_id") {
                                                    tab = LoginTab.FN_ID
                                                    fnId = item.fnId
                                                    accessCode = item.accessCode
                                                } else {
                                                    tab = LoginTab.DIRECT
                                                    val parts = parseServerParts(item.server)
                                                    useHttps = parts.first
                                                    serverHost = parts.second
                                                    serverPort = parts.third
                                                    username = item.username
                                                }
                                            }
                                            .padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Text(
                                            text = item.displayLabel,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text0,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "删除记录",
                                            tint = palette.text3,
                                            modifier = Modifier
                                                .size(13.dp)
                                                .clickable {
                                                    historyList = historyStore.remove(item.id)
                                                },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 账号体系醒目区分标语：直连填飞牛影视账号，FN ID 远程才填飞牛 NAS 系统账号
                    val isDirectTab = tab == LoginTab.DIRECT
                    val bannerAccent = if (isDirectTab) palette.warning else palette.primary
                    val bannerTitleColor = if (isDirectTab) {
                        if (palette.isDark) Color(0xFFFFCF70) else Color(0xFF9A5B00)
                    } else {
                        if (palette.isDark) Color(0xFF9DB8FF) else palette.primary
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(bannerAccent.copy(alpha = if (palette.isDark) 0.16f else 0.10f))
                            .border(
                                width = 1.dp,
                                color = bannerAccent.copy(alpha = if (palette.isDark) 0.42f else 0.34f),
                                shape = RoundedCornerShape(12.dp),
                            )
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = if (isDirectTab) Icons.Rounded.WarningAmber else Icons.Rounded.Info,
                            contentDescription = null,
                            tint = bannerTitleColor,
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(17.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = if (isDirectTab) {
                                    buildAnnotatedString {
                                        append("此处请登录「")
                                        withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold)) {
                                            append("飞牛影视")
                                        }
                                        append("」账号，不是「")
                                        withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold)) {
                                            append("飞牛 NAS")
                                        }
                                        append("」系统账号")
                                    }
                                } else {
                                    buildAnnotatedString {
                                        append("此处授权请登录「")
                                        withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold)) {
                                            append("飞牛 NAS")
                                        }
                                        append("」系统账号")
                                    }
                                },
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = bannerTitleColor,
                            )
                            Text(
                                text = if (isDirectTab) {
                                    "使用飞牛 NAS 账号请切换右侧「FN ID 远程」，直连端口留空默认 5666"
                                } else {
                                    "输入 6–30 位 FN ID 前往官方安全页授权，飞牛影视独立账号请切换「地址直连」"
                                },
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = palette.text1,
                            )
                        }
                    }

                    when (tab) {
                        LoginTab.DIRECT -> {
                            ServerAddressSplitInput(
                                useHttps = useHttps,
                                host = serverHost,
                                port = serverPort,
                                onToggleHttps = { useHttps = !useHttps },
                                onHostChange = { raw ->
                                    if (raw.contains("://") || raw.contains(":")) {
                                        val parsed = parseServerParts(raw)
                                        if (raw.contains("://")) useHttps = parsed.first
                                        serverHost = parsed.second
                                        if (parsed.third.isNotBlank()) serverPort = parsed.third
                                    } else {
                                        serverHost = raw.trim()
                                    }
                                },
                                onPortChange = { p ->
                                    val digits = p.filter { it.isDigit() }.take(5)
                                    serverPort = digits
                                },
                            )
                            CompactGlassInput(
                                value = username,
                                onValueChange = { username = it },
                                icon = Icons.Rounded.Person,
                                placeholder = "飞牛影视账号（非飞牛 NAS 账号）",
                            )
                            CompactGlassInput(
                                value = password,
                                onValueChange = { password = it },
                                icon = Icons.Rounded.Lock,
                                placeholder = "密码",
                                isPassword = true,
                                passwordVisible = passwordVisible,
                                onTogglePasswordVisible = { passwordVisible = !passwordVisible },
                            )

                            val canSubmit = !isLoading && serverHost.isNotBlank() && username.isNotBlank() && password.isNotBlank()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (canSubmit) palette.primary else palette.primary.copy(alpha = 0.45f))
                                    .clickable(enabled = canSubmit) {
                                        errorMsg = null
                                        isLoading = true
                                        val finalServerInput = composeServerUrl(useHttps, serverHost, serverPort)
                                        scope.launch {
                                            apiClient.loginDirect(finalServerInput, username, password)
                                                .onSuccess { (finalBase, token) ->
                                                    isLoading = false
                                                    historyList = historyStore.recordDirect(finalBase, username.trim())
                                                    onLoginSuccess(
                                                        FnSession(
                                                            server = finalBase,
                                                            username = username.trim(),
                                                            token = token,
                                                            loginMode = "direct",
                                                        )
                                                    )
                                                }
                                                .onFailure { err ->
                                                    isLoading = false
                                                    errorMsg = err.message ?: "登录失败，请检查地址或账号密码"
                                                }
                                        }
                                    },
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (isLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        color = palette.primaryOn,
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.size(8.dp))
                                }
                                Text(
                                    text = if (isLoading) "正在连接..." else "连接飞牛影视",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.primaryOn,
                                )
                            }
                        }

                        LoginTab.FN_ID -> {
                            CompactGlassInput(
                                value = fnId,
                                onValueChange = { fnId = it },
                                icon = Icons.Rounded.CloudQueue,
                                placeholder = "输入飞牛远程 FN ID",
                            )
                            CompactGlassInput(
                                value = accessCode,
                                onValueChange = { accessCode = it },
                                icon = Icons.Rounded.Key,
                                placeholder = "应用访问码（未开启门禁请留空）",
                            )

                            val canSubmit = fnId.trim().isNotEmpty()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (canSubmit) palette.primary else palette.primary.copy(alpha = 0.45f))
                                    .clickable(enabled = canSubmit) {
                                        errorMsg = null
                                        showFnIdDialog = true
                                    },
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "前往 FN Connect 授权登录",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.primaryOn,
                                )
                            }
                        }
                    }

                    errorMsg?.let { msg ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.danger.copy(alpha = 0.14f))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = palette.danger,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = msg,
                                fontSize = 11.5.sp,
                                color = palette.danger,
                            )
                        }
                    }
                }
            }

            // 3. 底部轻量返回入口（全尺寸可滚动，车机矮横屏与软键盘弹起时绝不裁剪）
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "暂不登录，先返回首页",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onSkipToPlayer)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
        }
    }

    if (showFnIdDialog) {
        FnIdLoginDialog(
            fnId = fnId,
            accessCode = accessCode,
            apiClient = apiClient,
            onSuccess = { session ->
                showFnIdDialog = false
                historyList = historyStore.recordFnId(fnId, accessCode)
                onLoginSuccess(session)
            },
            onError = { msg ->
                showFnIdDialog = false
                errorMsg = msg
            },
            onDismiss = {
                showFnIdDialog = false
            },
        )
    }
}

@Composable
private fun CompactGlassInput(
    value: String,
    onValueChange: (String) -> Unit,
    icon: ImageVector,
    placeholder: String,
    isPassword: Boolean = false,
    passwordVisible: Boolean = false,
    onTogglePasswordVisible: (() -> Unit)? = null,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .liquidGlassSurface(cornerRadius = 13.dp, isDark = palette.isDark)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.text2,
            modifier = Modifier.size(17.dp),
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 13.sp,
                    color = palette.text3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                visualTransformation = if (isPassword && !passwordVisible) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                textStyle = TextStyle(
                    fontSize = 13.5.sp,
                    color = palette.text0,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(palette.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (isPassword && onTogglePasswordVisible != null) {
            Icon(
                imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                contentDescription = if (passwordVisible) "隐藏密码" else "显示密码",
                tint = palette.text2,
                modifier = Modifier
                    .size(18.dp)
                    .clickable(onClick = onTogglePasswordVisible),
            )
        }
    }
}

/**
 * 三段式服务器地址输入槽：[http / https 切换胶囊] + [IP / 域名] + [: 端口（留空默认 5666）]
 */
@Composable
private fun ServerAddressSplitInput(
    useHttps: Boolean,
    host: String,
    port: String,
    onToggleHttps: () -> Unit,
    onHostChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .liquidGlassSurface(cornerRadius = 13.dp, isDark = palette.isDark)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 左侧 http / https 一键切换胶囊
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(
                    if (useHttps) palette.success.copy(alpha = 0.16f)
                    else palette.primary.copy(alpha = 0.13f)
                )
                .clickable(onClick = onToggleHttps)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (useHttps) "https://" else "http://",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = if (useHttps) palette.success else palette.primary,
            )
        }

        // 中间 IP / 域名输入
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (host.isEmpty()) {
                Text(
                    text = "IP 或域名",
                    fontSize = 13.sp,
                    color = palette.text3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = host,
                onValueChange = onHostChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontSize = 13.5.sp,
                    color = palette.text0,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(palette.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // 冒号分隔 + 右侧端口号输入（默认 5666）
        Text(
            text = ":",
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = palette.text2,
        )
        Box(
            modifier = Modifier
                .width(56.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(palette.bg2.copy(alpha = 0.50f))
                .padding(horizontal = 7.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (port.isEmpty()) {
                Text(
                    text = "5666",
                    fontSize = 12.5.sp,
                    color = palette.text3,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = port,
                onValueChange = onPortChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                textStyle = TextStyle(
                    fontSize = 13.sp,
                    color = palette.text0,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(palette.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun parseServerParts(raw: String): Triple<Boolean, String, String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return Triple(false, "", "")
    val https = trimmed.startsWith("https://", ignoreCase = true)
    val noScheme = trimmed
        .removePrefix("https://")
        .removePrefix("HTTPS://")
        .removePrefix("http://")
        .removePrefix("HTTP://")
        .substringBefore("/")
        .trim()
    val colonIdx = noScheme.lastIndexOf(':')
    return if (colonIdx > 0 && colonIdx < noScheme.length - 1) {
        val h = noScheme.substring(0, colonIdx).trim()
        val p = noScheme.substring(colonIdx + 1).filter { it.isDigit() }.take(5)
        Triple(https, h, p)
    } else {
        Triple(https, noScheme, "")
    }
}

private fun composeServerUrl(useHttps: Boolean, host: String, port: String): String {
    val scheme = if (useHttps) "https://" else "http://"
    val cleanHost = host.trim().trimEnd('/')
    val cleanPort = port.trim().ifBlank { "5666" }
    return "$scheme$cleanHost:$cleanPort"
}
