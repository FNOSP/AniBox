package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.network.AniBoxAccountClient
import com.anibox.core.network.AniBoxAccountDevice
import com.anibox.core.network.AniBoxAccountSession
import com.anibox.core.network.AniBoxPendingRegister
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class AuthStage { LOGIN, REG_FORM, REG_CODE, RESET_FORM, RESET_CODE }

/**
 * AniBox 软件账号弹窗：
 * - 未登录：登录 / 注册（6 位邮箱验证码）/ 找回密码三态切换
 * - 已登录：查看账号资料、修改昵称、查看登录设备、退出登录
 */
@Composable
fun AniBoxAccountDialog(
    client: AniBoxAccountClient,
    store: AniBoxAccountStore,
    session: AniBoxAccountSession?,
    onSessionChanged: (AniBoxAccountSession?) -> Unit,
    onDismiss: () -> Unit,
) {
    if (session == null) {
        AniBoxAuthDialog(
            client = client,
            store = store,
            onLoggedIn = { next ->
                store.save(next)
                onSessionChanged(next)
                onDismiss()
            },
            onDismiss = onDismiss,
        )
    } else {
        AniBoxAccountManageDialog(
            client = client,
            store = store,
            session = session,
            onSessionChanged = onSessionChanged,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun AniBoxAuthDialog(
    client: AniBoxAccountClient,
    store: AniBoxAccountStore,
    onLoggedIn: (AniBoxAccountSession) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val metrics = context.resources.displayMetrics
    val screenDesc = "${metrics.widthPixels}x${metrics.heightPixels}"
    val scalePct = (metrics.density * 100f).toInt().coerceAtLeast(100)

    var stage by remember { mutableStateOf(AuthStage.LOGIN) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var password2 by remember { mutableStateOf("") }
    var nick by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var agreePrivacy by remember { mutableStateOf(false) }
    var pendingReg by remember { mutableStateOf<AniBoxPendingRegister?>(null) }
    var resetMasked by remember { mutableStateOf("") }
    var cooldown by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var errMsg by remember { mutableStateOf<String?>(null) }
    var infoMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(cooldown) {
        if (cooldown > 0) {
            delay(1000)
            cooldown--
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .liquidGlassSurface(cornerRadius = 24.dp, isDark = palette.isDark, strong = true)
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.94f else 0.96f))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "AniBox 账号",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(palette.bg2.copy(alpha = 0.7f))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = palette.text1,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // 登录 / 注册分段切换
            if (stage == AuthStage.LOGIN || stage == AuthStage.REG_FORM) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg2.copy(alpha = 0.65f))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        AuthStage.LOGIN to "登录",
                        AuthStage.REG_FORM to "注册新账号",
                    ).forEach { (target, label) ->
                        val active = stage == target
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) palette.bg1 else Color.Transparent)
                                .clickable {
                                    stage = target
                                    errMsg = null
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) palette.text0 else palette.text2,
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (stage) {
                    AuthStage.LOGIN -> {
                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Rounded.MailOutline, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Text("邮箱") },
                            placeholder = { Text("you@example.com") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Text("密码") },
                            placeholder = { Text("8 位以上，含字母与数字") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Text(
                                text = "忘记密码？",
                                fontSize = 12.sp,
                                color = palette.primary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        stage = AuthStage.RESET_FORM
                                        errMsg = null
                                        infoMsg = null
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }

                    AuthStage.REG_FORM -> {
                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Rounded.MailOutline, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Text("邮箱") },
                            placeholder = { Text("用于接收 6 位验证码") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Text("设置密码") },
                            placeholder = { Text("8 位以上，字母和数字") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                        OutlinedTextField(
                            value = nick,
                            onValueChange = { if (it.length <= 7) nick = it },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Rounded.PersonOutline, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Text("昵称（1–7 字）") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.bg2.copy(alpha = 0.45f))
                                .clickable { agreePrivacy = !agreePrivacy }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = agreePrivacy,
                                onCheckedChange = { agreePrivacy = it },
                                colors = CheckboxDefaults.colors(checkedColor = palette.primary),
                            )
                            Text(
                                text = "我已了解注册账号用于社区与跨端服务，可随时在设置中注销账号。",
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = palette.text1,
                            )
                        }
                    }

                    AuthStage.REG_CODE -> {
                        Text(
                            text = "验证码已发送至 ${pendingReg?.maskedEmail ?: email}，10 分钟内有效。",
                            fontSize = 13.sp,
                            color = palette.text1,
                        )
                        OutlinedTextField(
                            value = code,
                            onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) code = it },
                            singleLine = true,
                            label = { Text("6 位邮箱验证码") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = { stage = AuthStage.REG_FORM; errMsg = null }) {
                                Text("返回修改", fontSize = 12.sp)
                            }
                            TextButton(
                                enabled = cooldown == 0 && !busy,
                                onClick = {
                                    val pid = pendingReg?.pendingId ?: return@TextButton
                                    busy = true
                                    errMsg = null
                                    scope.launch {
                                        client.resendCode(pid)
                                            .onSuccess { cooldown = it }
                                            .onFailure { errMsg = it.message ?: "重发失败" }
                                        busy = false
                                    }
                                },
                            ) {
                                Text(
                                    text = if (cooldown > 0) "${cooldown}s 后可重发" else "重新发送验证码",
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }

                    AuthStage.RESET_FORM -> {
                        Text(
                            text = "输入已注册邮箱，发送 6 位重置验证码。",
                            fontSize = 13.sp,
                            color = palette.text1,
                        )
                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Rounded.MailOutline, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Text("注册邮箱") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                        TextButton(onClick = { stage = AuthStage.LOGIN; errMsg = null }) {
                            Text("返回登录", fontSize = 12.sp)
                        }
                    }

                    AuthStage.RESET_CODE -> {
                        Text(
                            text = "验证码已发送至 $resetMasked",
                            fontSize = 13.sp,
                            color = palette.text1,
                        )
                        OutlinedTextField(
                            value = code,
                            onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) code = it },
                            singleLine = true,
                            label = { Text("6 位验证码") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            singleLine = true,
                            label = { Text("新密码") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                        OutlinedTextField(
                            value = password2,
                            onValueChange = { password2 = it },
                            singleLine = true,
                            label = { Text("确认新密码") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        )
                    }
                }
            }

            if (!infoMsg.isNullOrBlank()) {
                Text(text = infoMsg!!, fontSize = 12.sp, color = palette.success)
            }
            if (!errMsg.isNullOrBlank()) {
                Text(text = errMsg!!, fontSize = 12.sp, color = palette.danger)
            }

            val actionLabel = when (stage) {
                AuthStage.LOGIN -> if (busy) "登录中..." else "登录 AniBox 账号"
                AuthStage.REG_FORM -> if (busy) "发送中..." else "发送验证码"
                AuthStage.REG_CODE -> if (busy) "验证中..." else "完成注册并登录"
                AuthStage.RESET_FORM -> if (busy) "发送中..." else "发送重置验证码"
                AuthStage.RESET_CODE -> if (busy) "提交中..." else "确认重置密码"
            }

            val canSubmit = !busy && when (stage) {
                AuthStage.LOGIN -> email.isNotBlank() && password.isNotEmpty()
                AuthStage.REG_FORM -> email.isNotBlank() && password.length >= 8 && nick.trim().length in 1..7 && agreePrivacy
                AuthStage.REG_CODE -> code.length == 6 && pendingReg != null
                AuthStage.RESET_FORM -> email.isNotBlank()
                AuthStage.RESET_CODE -> code.length == 6 && password.length >= 8 && password2.length >= 8
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (canSubmit) palette.primary else palette.primary.copy(alpha = 0.38f))
                    .clickable(enabled = canSubmit) {
                        busy = true
                        errMsg = null
                        infoMsg = null
                        scope.launch {
                            when (stage) {
                                AuthStage.LOGIN -> {
                                    client.login(email, password, store.getOrCreateDeviceCode(), screenDesc, scalePct)
                                        .onSuccess { onLoggedIn(it) }
                                        .onFailure { errMsg = it.message ?: "登录失败" }
                                }
                                AuthStage.REG_FORM -> {
                                    client.register(email, password, nick)
                                        .onSuccess { reg ->
                                            pendingReg = reg
                                            cooldown = reg.cooldownSec
                                            code = ""
                                            stage = AuthStage.REG_CODE
                                        }
                                        .onFailure { errMsg = it.message ?: "发送验证码失败" }
                                }
                                AuthStage.REG_CODE -> {
                                    val pid = pendingReg?.pendingId.orEmpty()
                                    client.verifyCode(pid, code, store.getOrCreateDeviceCode(), screenDesc, scalePct)
                                        .onSuccess { onLoggedIn(it) }
                                        .onFailure { errMsg = it.message ?: "验证失败" }
                                }
                                AuthStage.RESET_FORM -> {
                                    client.requestPasswordReset(email)
                                        .onSuccess { (masked, cd) ->
                                            resetMasked = masked
                                            cooldown = cd
                                            code = ""
                                            password = ""
                                            password2 = ""
                                            stage = AuthStage.RESET_CODE
                                        }
                                        .onFailure { errMsg = it.message ?: "发送失败" }
                                }
                                AuthStage.RESET_CODE -> {
                                    if (password != password2) {
                                        errMsg = "两次输入的新密码不一致"
                                    } else {
                                        client.confirmPasswordReset(email, code, password)
                                            .onSuccess {
                                                password = ""
                                                password2 = ""
                                                code = ""
                                                infoMsg = "密码已重置，请使用新密码登录"
                                                stage = AuthStage.LOGIN
                                            }
                                            .onFailure { errMsg = it.message ?: "重置失败" }
                                    }
                                }
                            }
                            busy = false
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        color = palette.primaryOn,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Text(
                        text = actionLabel,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryOn,
                    )
                }
            }
        }
    }
}

@Composable
private fun AniBoxAccountManageDialog(
    client: AniBoxAccountClient,
    store: AniBoxAccountStore,
    session: AniBoxAccountSession,
    onSessionChanged: (AniBoxAccountSession?) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    var editingNick by remember { mutableStateOf(false) }
    var nickInput by remember(session.nick) { mutableStateOf(session.nick) }
    var devices by remember { mutableStateOf<List<AniBoxAccountDevice>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(session.token) {
        client.fetchMe(session).onSuccess { refreshed ->
            store.save(refreshed)
            onSessionChanged(refreshed)
        }
        client.fetchDevices(session.token).onSuccess { devices = it }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .liquidGlassSurface(cornerRadius = 24.dp, isDark = palette.isDark, strong = true)
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.94f else 0.96f))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "@${session.nick.ifBlank { "AniBox 用户" }}",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                    )
                    if (session.role == "admin" || session.badge == "admin") {
                        Icon(
                            imageVector = Icons.Rounded.Verified,
                            contentDescription = "官方认证",
                            tint = palette.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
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

            if (session.email.isNotBlank()) {
                Text(text = session.email, fontSize = 12.sp, color = palette.text2)
            }

            // 修改昵称区
            if (editingNick) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = nickInput,
                        onValueChange = { if (it.length <= 7) nickInput = it },
                        singleLine = true,
                        label = { Text("新昵称（1–7 字）") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.primary)
                            .clickable(enabled = !busy && nickInput.trim().length in 1..7) {
                                busy = true
                                hint = null
                                scope.launch {
                                    client.changeNick(session, nickInput)
                                        .onSuccess { next ->
                                            store.save(next)
                                            onSessionChanged(next)
                                            editingNick = false
                                            hint = "昵称已更新"
                                        }
                                        .onFailure { hint = it.message ?: "修改失败" }
                                    busy = false
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Text("保存", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.bg2.copy(alpha = 0.55f))
                        .clickable { editingNick = true }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, tint = palette.primary, modifier = Modifier.size(16.dp))
                        Text("修改昵称", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                    }
                    Text(session.nick, fontSize = 12.sp, color = palette.text2)
                }
            }

            // 已登录设备摘要
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.bg2.copy(alpha = 0.45f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.Devices, contentDescription = null, tint = palette.text1, modifier = Modifier.size(15.dp))
                    Text(
                        text = "已登录设备（${devices.size.coerceAtLeast(1)}）",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text1,
                    )
                }
                devices.take(3).forEach { dev ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${dev.os} ${dev.screen}".trim(),
                            fontSize = 12.sp,
                            color = palette.text0,
                        )
                        Text(
                            text = if (dev.current) "当前设备" else dev.ipNet,
                            fontSize = 11.sp,
                            color = if (dev.current) palette.success else palette.text2,
                        )
                    }
                }
            }

            if (!hint.isNullOrBlank()) {
                Text(text = hint!!, fontSize = 12.sp, color = palette.primary)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.danger.copy(alpha = 0.14f))
                    .border(0.6.dp, palette.danger.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
                    .clickable(enabled = !busy) {
                        busy = true
                        scope.launch {
                            client.logout(session.token)
                            store.clear()
                            onSessionChanged(null)
                            busy = false
                            onDismiss()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (busy) "退出中..." else "退出 AniBox 账号",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.danger,
                )
            }
        }
    }
}
