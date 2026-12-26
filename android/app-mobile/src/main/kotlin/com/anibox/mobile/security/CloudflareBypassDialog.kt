package com.anibox.mobile.security

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 防劫持 Cloudflare 人机验证弹窗：
 * - 加载目标站点并自动拦截广告与非法外链；
 * - 实时监听 CookieManager 中的 `cf_clearance`，通过后自动保存并回调退出。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CloudflareBypassDialog(
    targetUrl: String,
    onCleared: (CfClearanceEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val palette = AniBoxColors.palette
    val host = remember(targetUrl) { runCatching { Uri.parse(targetUrl).host.orEmpty() }.getOrDefault("") }
    var blockedCount by remember { mutableIntStateOf(0) }
    var cleared by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(palette.bg1),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = palette.accent,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "安全验证",
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (blockedCount > 0) "$host · 已拦截 $blockedCount 次异常跳转" else host,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = palette.textSecondary,
                    )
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
                        settings.databaseEnabled = true
                        settings.setSupportMultipleWindows(false)
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webChromeClient = WebChromeClient()
                        webViewClient = object : AntiHijackWebViewClient(
                            allowedHost = host,
                            onBlockedNavigation = { blockedCount++ },
                        ) {
                            override fun onPageFinished(webView: WebView?, url: String?) {
                                super.onPageFinished(webView, url)
                                if (cleared || url.isNullOrBlank()) return
                                val cookies = runCatching {
                                    CookieManager.getInstance().getCookie(url).orEmpty()
                                }.getOrDefault("")
                                if (cookies.contains("cf_clearance=")) {
                                    cleared = true
                                    val ua = webView?.settings?.userAgentString.orEmpty()
                                    CfCookieStore.save(context, targetUrl, cookies, ua)
                                    val entry = CfClearanceEntry(
                                        host = host,
                                        cookieHeader = cookies,
                                        userAgent = ua,
                                        savedAtMs = System.currentTimeMillis(),
                                    )
                                    AniBoxHaptics.trigger(context, HapticEvent.SUCCESS, view)
                                    onCleared(entry)
                                }
                            }
                        }
                        loadUrl(targetUrl)
                    }
                },
            )
        }
    }
}
