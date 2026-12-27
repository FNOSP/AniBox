package com.anibox.tv.ui.login

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvLanPushEvent
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvQrCodeImage
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.launch

/**
 * TV 端双栏零打字登录页：
 * - 左栏：局域网手机扫码推送（打开手机浏览器填写飞牛地址与账号即可秒连）；
 * - 右栏：遥控器直连输入 + 登录历史一键回填。
 */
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

    val qrUrl = remember {
        container.lanPushServer.start()
        container.lanPushServer.buildUrl(tab = "login")
    }

    fun submitLogin(srv: String, usr: String, pwd: String) {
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
                    busy = false
                    TvToastBus.show("已连接飞牛服务器")
                    onLoginSuccess(saved)
                }
                .onFailure { err ->
                    busy = false
                    errorMsg = err.message.orEmpty().ifBlank { "登录失败，请核对地址与账号密码" }
                }
        }
    }

    LaunchedEffect(Unit) {
        container.lanPushServer.events.collect { ev ->
            if (ev is TvLanPushEvent.FnLogin) {
                server = ev.server
                username = ev.username
                password = ev.password
                TvToastBus.show("已收到手机推送的登录信息")
                submitLogin(ev.server, ev.username, ev.password)
            }
        }
    }

    BackHandler(onBack = onBack)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF18223C), palette.canvas),
                    radius = 1200f,
                ),
            )
            .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 32.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                TvActionPill(onClick = onBack, horizontalPadding = 14.dp, verticalPadding = 9.dp) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.ArrowBack, "返回", tint = fg, modifier = Modifier.size(18.dp))
                    Text("返回", color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                Text(
                    text = "连接飞牛影视",
                    color = palette.textPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
            ) {
                // 左栏：手机扫码零打字登录
                Column(
                    modifier = Modifier
                        .weight(0.95f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(TvMetrics.RadiusXl))
                        .background(palette.glassBg)
                        .border(1.dp, palette.glassBorder, RoundedCornerShape(TvMetrics.RadiusXl))
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TvAnimatedIcon(Icons.Rounded.QrCodeScanner, null, tint = palette.accent, modifier = Modifier.size(22.dp))
                        Text(
                            text = "手机扫码免输入登录",
                            color = palette.textPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    TvQrCodeImage(
                        content = qrUrl,
                        modifier = Modifier.size(220.dp),
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = qrUrl,
                        color = palette.accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "同一 Wi-Fi 下使用手机扫码打开网页，填写服务器即可秒连",
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                    )
                }

                // 右栏：遥控器直连输入
                Column(
                    modifier = Modifier
                        .weight(1.15f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(TvMetrics.RadiusXl))
                        .background(palette.surface1)
                        .border(1.dp, palette.glassBorder, RoundedCornerShape(TvMetrics.RadiusXl))
                        .verticalScroll(rememberScrollState())
                        .padding(32.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        text = "手动直连登录",
                        color = palette.textPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                    )

                    val fieldColors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = palette.focusRing,
                        unfocusedBorderColor = palette.glassBorder,
                        focusedTextColor = palette.textPrimary,
                        unfocusedTextColor = palette.textPrimary,
                        focusedContainerColor = palette.canvas,
                        unfocusedContainerColor = palette.canvas,
                        focusedLabelColor = palette.accent,
                        unfocusedLabelColor = palette.textSecondary,
                    )

                    OutlinedTextField(
                        value = server,
                        onValueChange = { server = it },
                        label = { Text("服务器地址（如 http://192.168.1.10:5666）") },
                        singleLine = true,
                        colors = fieldColors,
                        shape = RoundedCornerShape(TvMetrics.RadiusMd),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("飞牛用户名") },
                        singleLine = true,
                        colors = fieldColors,
                        shape = RoundedCornerShape(TvMetrics.RadiusMd),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = fieldColors,
                        shape = RoundedCornerShape(TvMetrics.RadiusMd),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (!errorMsg.isNullOrBlank()) {
                        Text(
                            text = errorMsg.orEmpty(),
                            color = palette.danger,
                            fontSize = 13.sp,
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvActionPill(
                            onClick = { submitLogin(server, username, password) },
                            primary = true,
                            enabled = !busy,
                            horizontalPadding = 28.dp,
                            verticalPadding = 12.dp,
                        ) { _, fg ->
                            if (busy) {
                                CircularProgressIndicator(color = fg, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            } else {
                                TvAnimatedIcon(Icons.Rounded.Login, null, tint = fg, modifier = Modifier.size(18.dp))
                            }
                            Text(
                                text = if (busy) "正在连接" else "立即登录",
                                color = fg,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    if (history.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("最近服务器", color = palette.textSecondary, fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            history.take(3).forEach { rec ->
                                TvActionPill(
                                    onClick = {
                                        server = rec.server
                                        username = rec.username
                                    },
                                    horizontalPadding = 14.dp,
                                    verticalPadding = 8.dp,
                                ) { _, fg ->
                                    Text(
                                        text = "${rec.username} ${rec.server.substringAfter("://").take(22)}",
                                        color = fg,
                                        fontSize = 12.sp,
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
