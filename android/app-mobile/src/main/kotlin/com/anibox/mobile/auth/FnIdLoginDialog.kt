package com.anibox.mobile.auth

import android.annotation.SuppressLint
import android.net.Uri
import android.net.http.SslError
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnApiClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder

private const val FNID_TAG = "AniBoxFnId"
private const val DESKTOP_CHROME_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

/**
 * FN ID 远程登录弹窗（原生 WebView）：
 * - 全链路监听 shouldOverrideUrlLoading + onPageStarted + onPageFinished，避免漏掉 302 服务端重定向；
 * - 启用 Cookie / 第三方 Cookie / 混合内容 / WebChromeClient，确保 5ddd.com 跳转局域网 http 或中继 https 授权页均正常渲染；
 * - 使用 @JavascriptInterface 原生桥接回传授权码，不再受 Android 明文拦截影响；
 * - 已处于 /signin 或 /oauth/result 时绝不重复跳走打断授权流程。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun FnIdLoginDialog(
    fnId: String,
    accessCode: String,
    apiClient: FnApiClient,
    onSuccess: (FnSession) -> Unit,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val cleanId = remember(fnId) { fnId.trim().trimStart('/') }
    val injectJs = remember(accessCode) { FnIdInjectScript.build(accessCode.trim()) }
    var statusText by remember { mutableStateOf("正在连接 FN Connect...") }
    var pollJob by remember { mutableStateOf<Job?>(null) }
    var exchangeStarted by remember { mutableStateOf(false) }
    var navigatedToSignin by remember { mutableStateOf(false) }
    var polledOrigin by remember { mutableStateOf<String?>(null) }
    var resolvedBase by remember { mutableStateOf<String?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun triggerExchange(rawBase: String, code: String) {
        if (code.isBlank() || exchangeStarted) return
        exchangeStarted = true
        pollJob?.cancel()
        val base = rawBase.ifBlank { resolvedBase.orEmpty() }
        Log.d(FNID_TAG, "triggerExchange base=$base codeLen=${code.length}")
        statusText = "已获取授权码，正在登录..."
        scope.launch {
            apiClient.exchangeOAuthCode(base, code)
                .onSuccess { (finalBase, token) ->
                    Log.d(FNID_TAG, "exchange success finalBase=$finalBase")
                    onSuccess(
                        FnSession(
                            server = finalBase,
                            username = cleanId,
                            token = token,
                            loginMode = "fnid",
                            accessCode = accessCode.trim(),
                        ),
                    )
                }
                .onFailure { err ->
                    Log.e(FNID_TAG, "exchange failed: ${err.message}")
                    onError("授权换取 token 失败: ${err.message}")
                }
        }
    }

    fun maybeHandleUrl(view: WebView, rawUrl: String?) {
        if (rawUrl.isNullOrBlank() || exchangeStarted) return
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return
        val scheme = uri.scheme.orEmpty().lowercase()
        if (scheme != "http" && scheme != "https") return
        val host = uri.host.orEmpty().lowercase()
        val path = uri.path.orEmpty()

        // 1) URL 回跳直带 code
        if (path.contains("/oauth/result")) {
            val code = uri.getQueryParameter("code").orEmpty()
            if (code.isNotEmpty()) {
                triggerExchange(originOf(uri), code)
            }
            return
        }

        // 2) 已在授权页，标记状态避免重复导航
        if (path.contains("/signin")) {
            navigatedToSignin = true
            val origin = originOf(uri)
            if (origin.isNotEmpty()) resolvedBase = origin
            statusText = "正在授权页完成登录..."
            return
        }

        // 3) 到达真实 NAS（排除 5ddd.com 门户与 fnos.net 根域），启动签名轮询拿 app_id 跳 /signin
        val isPortal = host == "5ddd.com" || host.endsWith(".5ddd.com") || host == "fnos.net"
        if (!isPortal && host.isNotEmpty()) {
            val origin = originOf(uri)
            if (origin.isNotEmpty() && polledOrigin != origin && !navigatedToSignin) {
                polledOrigin = origin
                resolvedBase = origin
                pollJob?.cancel()
                statusText = "已到达 NAS，正在准备授权页..."
                Log.d(FNID_TAG, "start poll sys/config origin=$origin url=$rawUrl")
                pollJob = scope.launch {
                    for (attempt in 1..30) {
                        if (exchangeStarted || navigatedToSignin) return@launch
                        val appId = apiClient.fetchOAuthAppId(origin)
                        if (!appId.isNullOrBlank()) {
                            if (exchangeStarted || navigatedToSignin) return@launch
                            navigatedToSignin = true
                            val redirectUri = "$origin/v/oauth/result"
                            val target = "$origin/signin?client_id=" +
                                URLEncoder.encode(appId, "UTF-8") +
                                "&redirect_uri=" +
                                URLEncoder.encode(redirectUri, "UTF-8")
                            Log.d(FNID_TAG, "poll ok (attempt=$attempt) -> load $target")
                            statusText = "正在跳转授权页..."
                            view.post { view.loadUrl(target) }
                            return@launch
                        }
                        Log.d(FNID_TAG, "poll attempt=$attempt/30 no appId yet")
                        delay(2000L)
                    }
                    if (!navigatedToSignin && !exchangeStarted) {
                        statusText = "请在页面中完成登录"
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            pollJob?.cancel()
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "FN ID 登录",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = statusText,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { webViewRef?.reload() }) {
                            Text("刷新", fontSize = 14.sp)
                        }
                        TextButton(onClick = onDismiss) {
                            Text("取消", fontSize = 14.sp)
                        }
                    }
                }

                AndroidView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webViewRef = this
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            val cookieMgr = CookieManager.getInstance()
                            cookieMgr.setAcceptCookie(true)
                            cookieMgr.setAcceptThirdPartyCookies(this, true)

                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(false)
                            settings.allowContentAccess = true
                            settings.allowFileAccess = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.textZoom = 100
                            // fnOS /signin 授权页是桌面端 SPA，Android WebView 默认 wv/Mobile UA 会导致授权表单不渲染（深灰屏）
                            settings.userAgentString = DESKTOP_CHROME_UA

                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                                    Log.d(
                                        FNID_TAG,
                                        "[Console:${msg.messageLevel()}] ${msg.message()} (${msg.sourceId()}:${msg.lineNumber()})",
                                    )
                                    return super.onConsoleMessage(msg)
                                }
                            }

                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onCode(code: String, origin: String) {
                                        post { triggerExchange(origin, code) }
                                    }

                                    @JavascriptInterface
                                    fun onLog(msg: String) {
                                        Log.d(FNID_TAG, "[JS] $msg")
                                    }
                                },
                                FnIdInjectScript.JS_BRIDGE_NAME,
                            )

                            webViewClient = object : WebViewClient() {
                                @SuppressLint("WebViewClientOnReceivedSslError")
                                override fun onReceivedSslError(
                                    view: WebView,
                                    handler: SslErrorHandler,
                                    error: SslError,
                                ) {
                                    handler.proceed()
                                }

                                override fun onReceivedError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    error: WebResourceError,
                                ) {
                                    if (request.isForMainFrame) {
                                        val msg = "加载失败(${error.errorCode}): ${error.description}"
                                        Log.w(FNID_TAG, "onReceivedError url=${request.url} $msg")
                                        statusText = msg
                                    }
                                }

                                override fun onPageStarted(
                                    view: WebView,
                                    url: String?,
                                    favicon: android.graphics.Bitmap?,
                                ) {
                                    Log.d(FNID_TAG, "onPageStarted url=$url")
                                    view.evaluateJavascript(injectJs, null)
                                    maybeHandleUrl(view, url)
                                }

                                override fun onPageFinished(view: WebView, url: String?) {
                                    Log.d(FNID_TAG, "onPageFinished url=$url")
                                    view.evaluateJavascript(injectJs, null)
                                    maybeHandleUrl(view, url)
                                }

                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    val uri = request.url
                                    val host = uri.host.orEmpty().lowercase()
                                    val path = uri.path.orEmpty()
                                    Log.d(FNID_TAG, "shouldOverrideUrlLoading url=$uri")

                                    // 1) 伪导航兜底信号拦截
                                    if (host == FnIdInjectScript.SIGNAL_HOST) {
                                        if (path == "/code") {
                                            val code = uri.getQueryParameter("c").orEmpty()
                                            val origin = uri.getQueryParameter("u").orEmpty()
                                            triggerExchange(origin, code)
                                        }
                                        return true
                                    }

                                    // 2) URL 直带 code 回跳拦截
                                    if (path.contains("/oauth/result")) {
                                        val code = uri.getQueryParameter("code").orEmpty()
                                        if (code.isNotEmpty()) {
                                            triggerExchange(originOf(uri), code)
                                            return true
                                        }
                                    }

                                    maybeHandleUrl(view, uri.toString())
                                    return false
                                }
                            }

                            loadUrl("https://5ddd.com/$cleanId")
                        }
                    },
                )
            }
        }
    }
}

private fun originOf(uri: Uri): String {
    val scheme = uri.scheme ?: return ""
    val host = uri.host ?: return ""
    val port = uri.port
    return if (port > 0 && port != 80 && port != 443) {
        "$scheme://$host:$port"
    } else {
        "$scheme://$host"
    }
}
