package com.anibox.mobile.ui.profile

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.ui.components.LiquidConfirmDialog
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

/**
 * B 站弹幕账号登录与管理弹窗：
 * - 支持内置 WebView 登录 B 站并自动读取 SESSDATA 校验；
 * - 支持手动粘贴 Cookie / SESSDATA 校验保存；
 * - 支持「启用 B 站弹幕搜索」开关与一键退出登录。
 */
@Composable
fun BiliLoginDialog(
    store: DanmakuSourceStore,
    settings: DanmakuSourceSettings,
    onSettingsChanged: (DanmakuSourceSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    var manualCookie by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errMsg by remember { mutableStateOf("") }
    var noteMsg by remember { mutableStateOf("") }
    var showWebLogin by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }

    fun verifyAndSave(rawCookie: String) {
        scope.launch {
            busy = true
            errMsg = ""
            noteMsg = ""
            store.verifyBiliCookie(rawCookie)
                .onSuccess { (uname, uid) ->
                    val normalized = if (rawCookie.contains("=")) rawCookie.trim() else "SESSDATA=${rawCookie.trim()}"
                    val next = settings.copy(
                        biliCookie = normalized,
                        biliUsername = uname,
                        biliUid = uid,
                    )
                    store.save(next)
                    onSettingsChanged(next)
                    manualCookie = ""
                    noteMsg = "已连接 B 站账号「$uname」"
                }
                .onFailure { e ->
                    errMsg = e.message ?: "B 站校验失败"
                }
            busy = false
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(if (palette.isDark) Color(0xFF151926) else Color(0xFFF7F9FC))
                .border(1.dp, palette.border, RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("B 站弹幕账号", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = palette.text0)
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = palette.text0, modifier = Modifier.size(16.dp))
                }
            }

            // 登录状态卡
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (settings.biliLoggedIn) Color(0xFF30A46C) else palette.text3),
                    )
                    Column {
                        Text(
                            text = if (settings.biliLoggedIn) settings.biliUsername.ifBlank { "已登录" } else "未登录 B 站",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = if (settings.biliLoggedIn) "已启用登录态弹幕搜索" else "登录后可提升 B 站弹幕匹配与命中率",
                            fontSize = 11.sp,
                            color = palette.text2,
                        )
                    }
                }
                if (settings.biliLoggedIn) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.danger.copy(alpha = 0.14f))
                            .clickable {
                                confirmLogout = true
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Logout, null, tint = palette.danger, modifier = Modifier.size(13.dp))
                        Text("退出", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = palette.danger)
                    }
                }
            }

            // 启用开关
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("启用 B 站弹幕搜索", fontSize = 13.5.sp, color = palette.text0)
                Switch(
                    checked = settings.biliSearchEnabled,
                    onCheckedChange = { enabled ->
                        val next = settings.copy(biliSearchEnabled = enabled)
                        store.save(next)
                        onSettingsChanged(next)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = palette.primaryOn,
                        checkedTrackColor = palette.primary,
                    ),
                )
            }

            // 方式一：网页登录 B 站
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.primary)
                    .clickable(enabled = !busy) { showWebLogin = true },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Language, null, tint = palette.primaryOn, modifier = Modifier.size(16.dp))
                Text(
                    text = if (settings.biliLoggedIn) " 重新网页登录 B 站" else " 网页登录 B 站",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.primaryOn,
                )
            }

            // 方式二：手动粘贴 Cookie / SESSDATA
            OutlinedTextField(
                value = manualCookie,
                onValueChange = { manualCookie = it },
                placeholder = { Text("或手动粘贴 Cookie / SESSDATA", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                    .clickable(enabled = !busy && manualCookie.isNotBlank()) {
                        verifyAndSave(manualCookie)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (busy) "正在校验…" else "保存 Cookie",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (manualCookie.isNotBlank() && !busy) palette.primary else palette.text3,
                )
            }

            if (errMsg.isNotBlank()) {
                Text(errMsg, fontSize = 12.sp, color = palette.danger)
            }
            if (noteMsg.isNotBlank() && errMsg.isBlank()) {
                Text(noteMsg, fontSize = 12.sp, color = Color(0xFF30A46C))
            }
        }
    }

    if (showWebLogin) {
        BiliWebLoginModal(
            onCapturedCookie = { cookie ->
                showWebLogin = false
                verifyAndSave(cookie)
            },
            onDismiss = { showWebLogin = false },
        )
    }

    if (confirmLogout) {
        LiquidConfirmDialog(
            title = "退出 B 站账号",
            message = "退出后将清除已保存的 B 站登录 Cookie，确定要退出吗？",
            confirmText = "退出",
            cancelText = "取消",
            destructive = true,
            useOverlayHost = false,
            onConfirm = {
                confirmLogout = false
                val next = settings.copy(biliCookie = "", biliUsername = "", biliUid = "")
                store.save(next)
                onSettingsChanged(next)
                noteMsg = "已退出 B 站账号"
            },
            onDismiss = { confirmLogout = false },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BiliWebLoginModal(
    onCapturedCookie: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    var captured by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(if (palette.isDark) Color(0xFF10131C) else Color.White)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("登录哔哩哔哩（完成后自动识别）", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = palette.text0)
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = palette.text0, modifier = Modifier.size(16.dp))
                }
            }

            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (captured) return
                                val cookie = CookieManager.getInstance().getCookie("https://www.bilibili.com").orEmpty()
                                if (cookie.contains("SESSDATA=")) {
                                    captured = true
                                    onCapturedCookie(cookie)
                                }
                            }
                        }
                        loadUrl("https://passport.bilibili.com/h5-app/passport/login")
                    }
                },
                onRelease = { wv ->
                    wv.stopLoading()
                    wv.destroy()
                },
            )
        }
    }
}
