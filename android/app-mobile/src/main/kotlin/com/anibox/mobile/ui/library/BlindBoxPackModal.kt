package com.anibox.mobile.ui.library

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import org.json.JSONObject

/**
 * 全屏盲盒拆包舞台（100% 原版桌面端 BlindBoxStageEngine.ts + meshGradient.ts + orbFace.ts + blindBoxSound.ts + 60-blindbox-pack.css）：
 * - 18 片圆润 3D 侧边厚度切片 + 96 段随机锯齿撕裂 + 12 段卷曲铝箔封条 + 亮银内衬
 * - 32 道矢量彩虹流光 + 240Hz 子步进阻尼弹簧 + 螺旋出包 + 扇形展台 + 划过翻牌 + 3 层立体卡边 + 全息闪膜 + WebAudio 完整音效
 * - 飞牛片库签名海报通过 WebViewClient.shouldInterceptRequest 实时喂流，TMDB 海报直出
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BlindBoxPackModal(
    session: FnSession?,
    repository: FnMediaRepository?,
    theme: BlindBoxPackTheme,
    libItems: List<FnMediaItem>,
    trendingItems: List<DiscoverMediaItem>,
    libIndex: Map<String, FnMediaItem>,
    onThemeChange: (BlindBoxPackTheme) -> Unit = {},
    onOpenLib: (FnMediaItem) -> Unit,
    onOpenTmdb: (DiscoverMediaItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val safeTopDp = with(density) { WindowInsets.statusBars.getTop(this).toDp().value }
    val safeBottomDp = with(density) { WindowInsets.navigationBars.getBottom(this).toDp().value }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val recentKeys = remember { mutableSetOf<String>() }

    var activeMode by remember {
        mutableStateOf(
            if (libItems.isNotEmpty()) BlindBoxFilterMode.UNWATCHED
            else if (trendingItems.isNotEmpty()) BlindBoxFilterMode.TRENDING
            else BlindBoxFilterMode.UNWATCHED
        )
    }
    var currentRoll by remember { mutableStateOf<BlindBoxPackRoll?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val latestSession by rememberUpdatedState(session)
    val latestRepo by rememberUpdatedState(repository)
    val latestOnThemeChange by rememberUpdatedState(onThemeChange)
    val latestOnOpenLib by rememberUpdatedState(onOpenLib)
    val latestOnOpenTmdb by rememberUpdatedState(onOpenTmdb)
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    fun dealPackToWeb(wv: WebView?, targetMode: BlindBoxFilterMode, targetThemeCode: String) {
        if (wv == null) return
        val totalCap = (libItems.size + trendingItems.size).coerceAtLeast(1)
        if (recentKeys.size >= maxOf(5, (totalCap * 0.7f).toInt())) {
            recentKeys.clear()
        }
        val roll = drawBlindBoxPack(
            libItems = libItems,
            trendingItems = trendingItems,
            libIndex = libIndex,
            mode = targetMode,
            recentKeys = recentKeys,
            count = 5,
        )
        roll.entries.forEach { recentKeys += it.key }
        currentRoll = roll
        activeMode = targetMode

        val payload = JSONObject().apply {
            put("roll", serializeBlindBoxRoll(roll))
            put("themeCode", targetThemeCode)
            put("mode", targetMode.toJsMode())
            put("safeTopPx", safeTopDp)
            put("safeBottomPx", safeBottomDp)
        }.toString()
        wv.evaluateJavascript("window.__aniboxDealPack && window.__aniboxDealPack($payload);", null)
    }

    Dialog(
        onDismissRequest = {
            val wv = webViewRef
            if (wv != null) {
                wv.evaluateJavascript("window.__aniboxClearZoom && window.__aniboxClearZoom();") { res ->
                    if (res != "true") {
                        latestOnDismiss()
                    }
                }
            } else {
                latestOnDismiss()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webViewRef = this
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
                                fun onStageReady() {
                                    mainHandler.post {
                                        dealPackToWeb(webViewRef, activeMode, theme.code)
                                    }
                                }

                                @JavascriptInterface
                                fun onSwitchMode(modeStr: String) {
                                    mainHandler.post {
                                        val nextMode = jsModeToFilterMode(modeStr)
                                        dealPackToWeb(webViewRef, nextMode, theme.code)
                                    }
                                }

                                @JavascriptInterface
                                fun onAgain(nextThemeCode: String) {
                                    mainHandler.post {
                                        dealPackToWeb(webViewRef, activeMode, nextThemeCode)
                                    }
                                }

                                @JavascriptInterface
                                fun onThemeChange(themeCode: String) {
                                    mainHandler.post {
                                        val found = BLIND_BOX_THEMES.firstOrNull { it.code == themeCode }
                                        if (found != null) latestOnThemeChange(found)
                                    }
                                }

                                @JavascriptInterface
                                fun onOpenDetail(cardKey: String) {
                                    mainHandler.post {
                                        val entry = currentRoll?.entries?.firstOrNull { it.key == cardKey }
                                        latestOnDismiss()
                                        if (entry != null) {
                                            entry.libraryItem?.let(latestOnOpenLib)
                                                ?: entry.discoverItem?.let(latestOnOpenTmdb)
                                        }
                                    }
                                }

                                @JavascriptInterface
                                fun onClose() {
                                    mainHandler.post { latestOnDismiss() }
                                }
                            },
                            "AniBoxBridge",
                        )
                        webViewClient = createBlindBoxWebViewClient(
                            context = ctx,
                            sessionProvider = { latestSession },
                            repositoryProvider = { latestRepo },
                        )
                        loadUrl("https://anibox.assets/blindbox/stage.html")
                    }
                },
                onRelease = { wv ->
                    webViewRef = null
                    wv.stopLoading()
                    wv.destroy()
                },
            )
        }
    }
}
