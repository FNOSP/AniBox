package com.anibox.tv

import android.content.ComponentCallbacks2
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.anibox.core.tvbox.SpiderDialogGuard
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.app.TvAppContainer
import com.anibox.tv.app.TvImageCache
import com.anibox.tv.app.TvLegacyTlsSupport
import com.anibox.tv.diagnostics.TvCrashHistoryStore
import com.anibox.tv.diagnostics.TvUiPerformanceSampler
import com.anibox.tv.ui.components.TvLaunchSplashOverlay
import com.anibox.tv.ui.navigation.TvAppShell
import com.anibox.tv.ui.theme.AniBoxTvTheme
import com.anibox.tv.ui.theme.TvMotion

/**
 * AniBox TV 主入口 Activity：
 * - 全屏影院沉浸态与常亮保护；
 * - Android 12+ 系统冷启动首帧零延迟无缝交接至 Compose 透明 PNG 品牌启动页，告别黑底与白框；
 * - 按电视盒物理内存分级初始化图像缓存并响应系统 onTrimMemory 回收；
 * - 统一托管 TvAppContainer 生命周期（播放器内核与局域网扫码推送服务）。
 */
class MainActivity : ComponentActivity() {
    private lateinit var container: TvAppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvCrashHistoryStore.installCrashHandler(this)
        TvLegacyTlsSupport.installIfNeeded(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splashView ->
                splashView.remove()
            }
        }
        SpiderDialogGuard.installToastFilter()
        TvImageCache.initForDevice(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyCinemaFullscreen()

        container = TvAppContainer(this)
        container.usageStatsReporter.start()
        val initialSession = container.sessionStore.load()

        setContent {
            var session by remember { mutableStateOf(initialSession) }
            var showLaunchSplash by remember { mutableStateOf(true) }
            var contentReveal by remember { mutableStateOf(false) }
            val contentScale by animateFloatAsState(
                targetValue = if (contentReveal) 1f else 0.975f,
                animationSpec = tween(durationMillis = 340, easing = TvMotion.EaseOutApple),
                label = "tv_launch_content_scale",
            )
            val contentAlpha by animateFloatAsState(
                targetValue = if (contentReveal) 1f else 0.78f,
                animationSpec = tween(durationMillis = 320, easing = TvMotion.EaseOutApple),
                label = "tv_launch_content_alpha",
            )

            CompositionLocalProvider(LocalTvContainer provides container) {
                AniBoxTvTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    if (showLaunchSplash) {
                                        scaleX = contentScale
                                        scaleY = contentScale
                                        alpha = contentAlpha
                                    }
                                },
                        ) {
                            TvAppShell(
                                session = session,
                                splashFinished = !showLaunchSplash,
                                onSaveSession = { updated ->
                                    session = container.sessionStore.save(updated)
                                },
                                onClearSession = {
                                    container.sessionStore.clear()
                                    session = null
                                },
                            )
                        }

                        if (showLaunchSplash) {
                            TvLaunchSplashOverlay(
                                onExitStarted = { contentReveal = true },
                                onFinished = { showLaunchSplash = false },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyCinemaFullscreen()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::container.isInitialized) {
            container.usageStatsReporter.checkOnForeground()
        }
    }

    override fun onStop() {
        if (::container.isInitialized) {
            container.playerController.pause()
        }
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> TvImageCache.clearAll()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> TvImageCache.trimHalf()
        }
    }

    override fun onDestroy() {
        TvUiPerformanceSampler.stopIfRunning()
        if (::container.isInitialized) {
            container.release()
        }
        super.onDestroy()
    }

    private fun applyCinemaFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}
