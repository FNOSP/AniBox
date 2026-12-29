package com.anibox.mobile.ui.music.auth

import android.annotation.SuppressLint
import android.net.Uri
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.FnSession
import com.anibox.core.model.MusicSession
import com.anibox.core.network.FnServerUrl
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaMusicColorScheme
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.music.theme.yumaGlassCard
import kotlinx.coroutines.launch
import java.net.URLEncoder

/**
 * 飞牛音乐登录弹窗（YumaPlayer 28dp 磨砂卡片风格）：
 * - 自动预填当前 AniBox 影视端已连接的飞牛 NAS 地址与用户名，减少重复输入；
 * - 支持「账号密码直登」与「飞牛 NAS OAuth 一键授权」。
 */
@Composable
fun FnMusicLoginDialog(
    repository: MusicRepository,
    videoSession: FnSession?,
    colors: YumaMusicColorScheme,
    onLoggedIn: (MusicSession) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val existing = repository.currentSession()
    var server by remember {
        mutableStateOf(
            existing?.server?.takeIf { it.isNotBlank() }
                ?: videoSession?.server.orEmpty(),
        )
    }
    var username by remember {
        mutableStateOf(
            existing?.username?.takeIf { it.isNotBlank() }
                ?: videoSession?.username.orEmpty(),
        )
    }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var oauthTargetUrl by remember { mutableStateOf<String?>(null) }

    if (oauthTargetUrl != null) {
        FnMusicOAuthWebDialog(
            authUrl = oauthTargetUrl!!,
            onCodeReceived = { code ->
                oauthTargetUrl = null
                busy = true
                errorMsg = null
                scope.launch {
                    repository.loginOAuthCode(server, code)
                        .onSuccess { sess ->
                            busy = false
                            onLoggedIn(sess)
                        }
                        .onFailure { err ->
                            busy = false
                            errorMsg = err.message ?: "OAuth 换取飞牛音乐凭据失败"
                        }
                }
            },
            onDismiss = { oauthTargetUrl = null },
        )
        return
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .yumaGlassCard(
                    colors = colors,
                    shape = RoundedCornerShape(YumaDimens.BottomSheetCornerRadius),
                    backgroundColor = colors.sheetBackground,
                )
                .padding(22.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.primary.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "连接飞牛音乐",
                        fontFamily = YumaDotMatrixFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .yumaClickable(enabled = !busy, onClick = onDismiss)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                val fieldColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.primary,
                    unfocusedBorderColor = colors.glassBorder,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedLabelColor = colors.primary,
                    unfocusedLabelColor = colors.textSecondary,
                )

                OutlinedTextField(
                    value = server,
                    onValueChange = { server = it },
                    label = { Text("服务器地址", fontSize = 12.sp) },
                    placeholder = { Text("https://192.168.x.x:5667", fontSize = 13.sp, color = colors.textSecondary.copy(alpha = 0.6f)) },
                    leadingIcon = { Icon(Icons.Rounded.Public, null, tint = colors.textSecondary, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("飞牛音乐账号", fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Person, null, tint = colors.textSecondary, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码", fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Lock, null, tint = colors.textSecondary, modifier = Modifier.size(18.dp)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (!errorMsg.isNullOrBlank()) {
                    Text(
                        text = errorMsg!!,
                        fontFamily = YumaPoppinsFont,
                        fontSize = 12.sp,
                        color = Color(0xFFFF6B7A),
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .yumaClickable(enabled = !busy) {
                            if (server.isBlank() || username.isBlank() || password.isBlank()) {
                                errorMsg = "请完整填写服务器地址、账号与密码"
                                return@yumaClickable
                            }
                            busy = true
                            errorMsg = null
                            scope.launch {
                                repository.loginPassword(server, username, password)
                                    .onSuccess { sess ->
                                        busy = false
                                        onLoggedIn(sess)
                                    }
                                    .onFailure { err ->
                                        busy = false
                                        errorMsg = err.message ?: "登录失败"
                                    }
                            }
                        }
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            color = colors.onPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Text(
                            text = "账号密码登录",
                            fontFamily = YumaPoppinsFont,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = colors.onPrimary,
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .yumaClickable(enabled = !busy) {
                            if (server.isBlank()) {
                                errorMsg = "请先填写飞牛服务器地址"
                                return@yumaClickable
                            }
                            busy = true
                            errorMsg = null
                            scope.launch {
                                val norm = FnServerUrl.normalize(server)
                                repository.probeSysConfig(norm)
                                    .onSuccess { cfg ->
                                        busy = false
                                        if (cfg.oauthClientId.isBlank()) {
                                            errorMsg = "服务器未开启飞牛 OAuth 授权，请使用账号密码登录"
                                        } else {
                                            val redirectUri = URLEncoder.encode("$norm/music/oauth/result", "UTF-8")
                                            val cid = URLEncoder.encode(cfg.oauthClientId, "UTF-8")
                                            val appName = URLEncoder.encode("AniBox", "UTF-8")
                                            oauthTargetUrl = "$norm/signin?client_id=$cid&redirect_uri=$redirectUri&app_name=$appName"
                                        }
                                    }
                                    .onFailure { err ->
                                        busy = false
                                        errorMsg = err.message ?: "无法连接飞牛音乐服务器"
                                    }
                            }
                        }
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.sheetSurfaceElevated)
                        .border(0.7.dp, colors.glassBorder, RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = colors.textPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "飞牛 NAS 一键授权登录",
                            fontFamily = YumaPoppinsFont,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp,
                            color = colors.textPrimary,
                        )
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun FnMusicOAuthWebDialog(
    authUrl: String,
    onCodeReceived: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "飞牛音乐 OAuth 授权",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss) { Text("取消") }
                }
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                @SuppressLint("WebViewClientOnReceivedSslError")
                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?,
                                ) {
                                    handler?.proceed()
                                }

                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val uri = request?.url ?: return false
                                    if (uri.path.orEmpty().contains("/oauth/result")) {
                                        val code = uri.getQueryParameter("code").orEmpty()
                                        if (code.isNotBlank()) {
                                            onCodeReceived(code)
                                            return true
                                        }
                                    }
                                    return false
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    val uri = runCatching { Uri.parse(url.orEmpty()) }.getOrNull() ?: return
                                    if (uri.path.orEmpty().contains("/oauth/result")) {
                                        val code = uri.getQueryParameter("code").orEmpty()
                                        if (code.isNotBlank()) onCodeReceived(code)
                                    }
                                }
                            }
                            loadUrl(authUrl)
                        }
                    },
                )
            }
        }
    }
}
