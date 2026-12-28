package com.anibox.tv

import android.content.ComponentCallbacks2
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.anibox.core.tvbox.SpiderDialogGuard
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.app.TvAppContainer
import com.anibox.tv.app.TvImageCache
import com.anibox.tv.ui.navigation.TvAppShell
import com.anibox.tv.ui.theme.AniBoxTvTheme

/**
 * AniBox TV 主入口 Activity：
 * - 全屏影院沉浸态与常亮保护；
 * - 按电视盒物理内存分级初始化图像缓存并响应系统 onTrimMemory 回收；
 * - 统一托管 TvAppContainer 生命周期（播放器内核与局域网扫码推送服务）。
 */
class MainActivity : ComponentActivity() {
    private lateinit var container: TvAppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SpiderDialogGuard.installToastFilter()
        TvImageCache.initForDevice(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyCinemaFullscreen()

        container = TvAppContainer(this)
        val initialSession = container.sessionStore.load()

        setContent {
            var session by remember { mutableStateOf(initialSession) }
            CompositionLocalProvider(LocalTvContainer provides container) {
                AniBoxTvTheme {
                    TvAppShell(
                        session = session,
                        onSaveSession = { updated ->
                            session = container.sessionStore.save(updated)
                        },
                        onClearSession = {
                            container.sessionStore.clear()
                            session = null
                        },
                    )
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
