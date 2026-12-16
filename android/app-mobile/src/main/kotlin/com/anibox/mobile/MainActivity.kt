package com.anibox.mobile

import android.content.ComponentCallbacks2
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.view.WindowCompat
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnAuthxCredentials
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.auth.SessionStore
import com.anibox.mobile.tvbox.SpiderDialogGuard
import com.anibox.mobile.ui.AppShell
import com.anibox.mobile.ui.components.FnImageMemoryCache
import com.anibox.mobile.ui.components.LaunchSplashOverlay
import com.anibox.mobile.ui.theme.AniBoxTheme
import com.anibox.mobile.ui.theme.ThemePreferenceStore

class MainActivity : ComponentActivity() {
    private lateinit var playerController: MpvPlayerController
    private lateinit var sessionStore: SessionStore
    private lateinit var themeStore: ThemePreferenceStore
    private lateinit var apiClient: FnApiClient
    private lateinit var mediaRepository: FnMediaRepository
    private var currentDarkTheme: Boolean = false

    private fun applySystemBarAppearance(isDark: Boolean) {
        currentDarkTheme = isDark
        enableEdgeToEdge(
            statusBarStyle = if (isDark) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            },
            navigationBarStyle = if (isDark) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            },
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        // 浅色主题(isDark=false) -> 亮底深字(isAppearanceLightStatusBars=true)
        // 深色主题(isDark=true)  -> 暗底白字(isAppearanceLightStatusBars=false)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 12+ 系统冷启动首帧就绪后立即无缝交接给 Compose 优雅品牌启动层，消除双闪屏
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splashView ->
                splashView.remove()
            }
        }
        sessionStore = SessionStore(this)
        themeStore = ThemePreferenceStore(this)
        applySystemBarAppearance(themeStore.loadDarkTheme())
        apiClient = FnApiClient(
            FnAuthxCredentials(
                apiKey = BuildConfig.FN_AUTHX_KEY,
                apiSecret = BuildConfig.FN_AUTHX_SECRET,
            )
        )
        mediaRepository = FnMediaRepository(
            apiClient = apiClient,
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            cacheDir = applicationContext.cacheDir,
        )
        playerController = MpvPlayerController(context = this, isTv = false)

        setContent {
            var session by remember { mutableStateOf(sessionStore.load()) }
            var isDark by remember { mutableStateOf(themeStore.loadDarkTheme()) }

            SideEffect {
                applySystemBarAppearance(isDark)
            }

            AniBoxTheme(darkTheme = isDark) {
                var showLaunchSplash by remember { mutableStateOf(true) }
                var contentReveal by remember { mutableStateOf(false) }
                val contentScale by animateFloatAsState(
                    targetValue = if (contentReveal) 1f else 0.965f,
                    animationSpec = tween(360, easing = FastOutSlowInEasing),
                    label = "launch_content_scale",
                )
                val contentAlpha by animateFloatAsState(
                    targetValue = if (contentReveal) 1f else 0.72f,
                    animationSpec = tween(340, easing = FastOutSlowInEasing),
                    label = "launch_content_alpha",
                )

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
                        AppShell(
                            controller = playerController,
                            apiClient = apiClient,
                            mediaRepository = mediaRepository,
                            session = session,
                            isDark = isDark,
                            onToggleTheme = {
                                val next = !isDark
                                isDark = next
                                themeStore.saveDarkTheme(next)
                            },
                            onSaveSession = { newSession ->
                                sessionStore.save(newSession)
                                session = newSession
                            },
                            onClearSession = {
                                sessionStore.clear()
                                session = null
                            },
                        )
                    }

                    if (showLaunchSplash) {
                        LaunchSplashOverlay(
                            onExitStarted = { contentReveal = true },
                            onFinished = { showLaunchSplash = false },
                        )
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = !currentDarkTheme
            controller.isAppearanceLightNavigationBars = !currentDarkTheme
        } else {
            SpiderDialogGuard.dismissSpamDialogsIfAny(this)
        }
    }

    override fun onStop() {
        if (!isInPictureInPictureMode && ::playerController.isInitialized) {
            playerController.pause()
        }
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> FnImageMemoryCache.clear()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> FnImageMemoryCache.trimHalf()
        }
    }

    override fun onDestroy() {
        playerController.destroy()
        super.onDestroy()
    }
}
