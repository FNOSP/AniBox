package com.anibox.mobile.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnApiClient
import com.anibox.mobile.R
import com.anibox.mobile.ui.components.AtmosphereBackground
import com.anibox.mobile.ui.components.GlassCard
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

private enum class LoginTab(val label: String, val icon: ImageVector) {
    DIRECT("地址直连", Icons.Rounded.Dns),
    FN_ID("FN ID 远程", Icons.Rounded.Cloud),
}

/**
 * 飞牛影视登录页（Apple 液态玻璃风格）：
 * - AniBox 品牌 Logo 与返回按钮
 * - 两段式登录方式切换（地址直连 / FN ID 远程）+ 清晰简洁的登录说明
 * - 带前缀图标的输入框与密码显隐切换
 * - 隐私与数据安全说明卡（支持查看完整隐私说明弹窗）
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
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf(LoginTab.DIRECT) }
    var server by remember { mutableStateOf(initialSession?.server.orEmpty()) }
    var username by remember { mutableStateOf(initialSession?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var fnId by remember { mutableStateOf("") }
    var accessCode by remember { mutableStateOf(initialSession?.accessCode.orEmpty()) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showFnIdDialog by remember { mutableStateOf(false) }
    var showPrivacyDialog by remember { mutableStateOf(false) }

    AtmosphereBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 顶部返回按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                        .clickable(onClick = onSkipToPlayer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = palette.text0,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            // 品牌 Logo 与标题
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Image(
                    painter = painterResource(id = R.drawable.anibox_logo),
                    contentDescription = "AniBox",
                    modifier = Modifier
                        .size(56.dp)
                        .shadow(12.dp, RoundedCornerShape(16.dp))
                        .clip(RoundedCornerShape(16.dp)),
                )
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "连接飞牛影视",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = palette.text0,
                    )
                    Text(
                        text = "登录您的 NAS，同步片库、字幕与播放进度",
                        fontSize = 12.5.sp,
                        color = palette.text2,
                    )
                }
            }

            // 主表单液态玻璃卡片
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                strong = true,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // 登录方式两段切换胶囊
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassSurface(cornerRadius = 16.dp, isDark = palette.isDark)
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        LoginTab.entries.forEach { item ->
                            val selected = tab == item
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) palette.primary else Color.Transparent)
                                    .clickable {
                                        tab = item
                                        errorMsg = null
                                    }
                                    .padding(vertical = 9.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = null,
                                    tint = if (selected) palette.primaryOn else palette.text1,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(
                                    text = item.label,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) palette.primaryOn else palette.text1,
                                )
                            }
                        }
                    }

                    // 简明登录说明条
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.primary.copy(alpha = if (palette.isDark) 0.16f else 0.08f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = palette.primary,
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(15.dp),
                        )
                        Text(
                            text = when (tab) {
                                LoginTab.DIRECT -> "填写局域网 IP 与端口（如 192.168.1.10:5666）或自建域名，使用飞牛影视账号密码直接连接。"
                                LoginTab.FN_ID -> "输入您的 FN Connect 标识（6–30 位字母或数字），将通过飞牛官方安全页完成远程授权。"
                            },
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = palette.text1,
                        )
                    }

                    when (tab) {
                        LoginTab.DIRECT -> {
                            OutlinedTextField(
                                value = server,
                                onValueChange = { server = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                leadingIcon = {
                                    Icon(Icons.Rounded.Language, contentDescription = null, tint = palette.text2, modifier = Modifier.size(18.dp))
                                },
                                label = { Text("服务器地址", fontSize = 12.sp) },
                                placeholder = { Text("192.168.1.10:5666 或域名", fontSize = 13.sp) },
                                shape = RoundedCornerShape(14.dp),
                            )
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                leadingIcon = {
                                    Icon(Icons.Rounded.Person, contentDescription = null, tint = palette.text2, modifier = Modifier.size(18.dp))
                                },
                                label = { Text("账号", fontSize = 12.sp) },
                                shape = RoundedCornerShape(14.dp),
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                leadingIcon = {
                                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = palette.text2, modifier = Modifier.size(18.dp))
                                },
                                trailingIcon = {
                                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                        Icon(
                                            imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = if (passwordVisible) "隐藏密码" else "显示密码",
                                            tint = palette.text2,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                },
                                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                label = { Text("密码", fontSize = 12.sp) },
                                shape = RoundedCornerShape(14.dp),
                            )

                            val canSubmit = !isLoading && server.isNotBlank() && username.isNotBlank() && password.isNotBlank()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (canSubmit) palette.primary else palette.primary.copy(alpha = 0.45f))
                                    .clickable(enabled = canSubmit) {
                                        errorMsg = null
                                        isLoading = true
                                        scope.launch {
                                            apiClient.loginDirect(server, username, password)
                                                .onSuccess { (finalBase, token) ->
                                                    isLoading = false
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
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.primaryOn,
                                )
                            }
                        }

                        LoginTab.FN_ID -> {
                            OutlinedTextField(
                                value = fnId,
                                onValueChange = { fnId = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                leadingIcon = {
                                    Icon(Icons.Rounded.CloudQueue, contentDescription = null, tint = palette.text2, modifier = Modifier.size(18.dp))
                                },
                                label = { Text("FN ID", fontSize = 12.sp) },
                                placeholder = { Text("输入飞牛远程 ID", fontSize = 13.sp) },
                                shape = RoundedCornerShape(14.dp),
                            )
                            OutlinedTextField(
                                value = accessCode,
                                onValueChange = { accessCode = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                leadingIcon = {
                                    Icon(Icons.Rounded.Key, contentDescription = null, tint = palette.text2, modifier = Modifier.size(18.dp))
                                },
                                label = { Text("应用访问码（可选）", fontSize = 12.sp) },
                                placeholder = { Text("未开启门禁请留空", fontSize = 13.sp) },
                                shape = RoundedCornerShape(14.dp),
                            )

                            val canSubmit = fnId.trim().isNotEmpty()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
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
                                    fontSize = 14.5.sp,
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
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.danger.copy(alpha = 0.14f))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = palette.danger,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = msg,
                                fontSize = 12.sp,
                                color = palette.danger,
                            )
                        }
                    }
                }
            }

            // 隐私与安全说明卡片
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .liquidGlassSurface(cornerRadius = 16.dp, isDark = palette.isDark)
                    .clickable { showPrivacyDialog = true }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = Color(0xFF30A46C),
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "隐私与数据安全说明",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                    )
                    Text(
                        text = "您的服务器地址、账号与访问令牌仅保存在本机应用私有存储中，直连您的飞牛设备，绝不上传至第三方服务器。",
                        fontSize = 11.5.sp,
                        lineHeight = 16.5.sp,
                        color = palette.text2,
                    )
                    Text(
                        text = "查看完整隐私说明",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primary,
                    )
                }
            }

            // 底部轻量次级返回入口
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "暂不登录，先返回首页",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onSkipToPlayer)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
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

    if (showPrivacyDialog) {
        PrivacyNoticeDialog(onDismiss = { showPrivacyDialog = false })
    }
}
