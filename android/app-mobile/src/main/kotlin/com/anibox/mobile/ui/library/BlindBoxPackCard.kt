package com.anibox.mobile.ui.library

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.mobile.ui.theme.AniBoxColors
import org.json.JSONObject

/**
 * 发现页顶部盲盒横幅（替换原发现页趋势横幅位置）：
 * 直接运行桌面端原版 60-blindbox-pack.css + meshGradient.ts + orbFace.ts + 18 片 3D 侧边厚度，
 * 左边 100% 原版 3D 镀铝复合膜补充包，右边信息区（计数胶囊 + 换色按钮 + 标题 + 拆一包 CTA）。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BlindBoxPackCard(
    theme: BlindBoxPackTheme,
    unwatchedCount: Int,
    totalCount: Int,
    onCycleTheme: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val latestOnOpen by rememberUpdatedState(onOpen)
    val latestOnCycleTheme by rememberUpdatedState(onCycleTheme)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var pageLoaded by remember { mutableStateOf(false) }

    val tileBorder = if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF0F172A).copy(alpha = 0.09f)
    val payloadJson = remember(theme.code, unwatchedCount, totalCount, palette.isDark) {
        JSONObject().apply {
            put("themeCode", theme.code)
            put("unwatchedCount", unwatchedCount)
            put("totalCount", totalCount)
            put("isDark", palette.isDark)
        }.toString()
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(194.dp)
            .clip(RoundedCornerShape(20.dp))
            .border(1.dp, tileBorder, RoundedCornerShape(20.dp)),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(AndroidColor.TRANSPARENT)
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    overScrollMode = View.OVER_SCROLL_NEVER
                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = false
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = false
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        mediaPlaybackRequiresUserGesture = false
                    }
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onOpen() {
                                mainHandler.post { latestOnOpen() }
                            }

                            @JavascriptInterface
                            fun onCycleTheme() {
                                mainHandler.post { latestOnCycleTheme() }
                            }
                        },
                        "AniBoxBridge",
                    )
                    webViewClient = createBlindBoxWebViewClient(
                        context = ctx,
                        sessionProvider = { null },
                        repositoryProvider = { null },
                        onPageFinished = { wv ->
                            pageLoaded = true
                            wv.evaluateJavascript("window.__aniboxUpdateTile && window.__aniboxUpdateTile($payloadJson);", null)
                        },
                    )
                    loadUrl("https://anibox.assets/blindbox/tile.html")
                }
            },
            update = { wv ->
                if (pageLoaded) {
                    wv.evaluateJavascript("window.__aniboxUpdateTile && window.__aniboxUpdateTile($payloadJson);", null)
                }
            },
            onRelease = { wv ->
                wv.stopLoading()
                wv.destroy()
            },
        )
    }
}
