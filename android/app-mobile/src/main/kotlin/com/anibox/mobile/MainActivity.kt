package com.anibox.mobile

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.core.view.WindowCompat
import com.anibox.mobile.device.AppOrientationLock
import com.anibox.mobile.device.DeviceShellPrefStore
import com.anibox.mobile.device.StatusBarTone
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnAuthxCredentials
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.auth.FnConnectionManager
import com.anibox.mobile.auth.LocalFnConnectionManager
import com.anibox.mobile.auth.SessionStore
import com.anibox.mobile.tvbox.SpiderDialogGuard
import com.anibox.mobile.player.BackgroundAudioService
import com.anibox.mobile.ui.AppShell
import com.anibox.mobile.ui.components.FnImageMemoryCache
import com.anibox.mobile.ui.components.LaunchSplashOverlay
import com.anibox.mobile.ui.player.PlayerPipHelper
import com.anibox.mobile.ui.profile.CrashHistoryStore
import com.anibox.mobile.ui.profile.PlayerPrefStore
import com.anibox.mobile.ui.profile.UiPerformanceSampler
import com.anibox.mobile.ui.theme.AniBoxTheme
import com.anibox.mobile.ui.theme.LocalThemeTransitionController
import com.anibox.mobile.ui.theme.ProvideAniBoxLayout
import com.anibox.mobile.ui.theme.ThemeMode
import com.anibox.mobile.ui.theme.ThemePreferenceStore
import com.anibox.mobile.ui.theme.ThemeTransitionHost

class MainActivity : ComponentActivity() {
    private lateinit var playerController: MpvPlayerController
    private lateinit var sessionStore: SessionStore
    private lateinit var themeStore: ThemePreferenceStore
    private lateinit var apiClient: FnApiClient
    private lateinit var mediaRepository: FnMediaRepository
    private lateinit var connectionManager: FnConnectionManager
    private var onSessionChangedFromManager: ((FnSession) -> Unit)? = null

    private var isInPipMode by mutableStateOf(false)
    @Volatile
    private var isPlayerActive: Boolean = false

    private val pipControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!PlayerPipHelper.isValidControlIntent(intent)) return
            if (!::playerController.isInitialized) return
            when (intent?.getIntExtra(PlayerPipHelper.EXTRA_CONTROL_TYPE, -1)) {
                PlayerPipHelper.CONTROL_PLAY_PAUSE -> {
                    playerController.togglePause()
                    val s = playerController.state.value
                    PlayerPipHelper.updateParamsSafely(
                        activity = this@MainActivity,
                        videoWidth = s.videoWidth,
                        videoHeight = s.videoHeight,
                        isPlaying = s.isPlaying,
                        autoEnter = s.isPlaying,
                    )
                }
            }
        }
    }

    private fun initEdgeToEdge() {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashHistoryStore.installCrashHandler(this)
        // Android 12+ 系统冷启动首帧就绪后立即无缝交接给 Compose 优雅品牌启动层，消除双闪屏
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splashView ->
                splashView.remove()
            }
        }
        sessionStore = SessionStore(this)
        themeStore = ThemePreferenceStore(this)
        initEdgeToEdge()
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
        connectionManager = FnConnectionManager(
            context = this,
            apiClient = apiClient,
            sessionStore = sessionStore,
            onSessionUpdated = { updated ->
                onSessionChangedFromManager?.invoke(updated)
            },
        )
        playerController = MpvPlayerController(context = this, isTv = false)
        // PiP RemoteAction 由 SystemUI 跨进程触发，必须使用 RECEIVER_EXPORTED（内部通过随机 nonce 校验来源）
        ContextCompat.registerReceiver(
            this,
            pipControlReceiver,
            IntentFilter(PlayerPipHelper.ACTION_PIP_CONTROL),
            ContextCompat.RECEIVER_EXPORTED,
        )

        setContent {
            var session by remember { mutableStateOf(sessionStore.load()) }
            var themeMode by remember { mutableStateOf(themeStore.loadThemeMode()) }
            val deviceShellConfig by DeviceShellPrefStore.state.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val isDark = when (themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            LaunchedEffect(Unit) {
                DeviceShellPrefStore.ensureLoaded(this@MainActivity)
                onSessionChangedFromManager = { updated ->
                    session = updated
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    CrashHistoryStore.syncSystemExitReasons(this@MainActivity)
                    UiPerformanceSampler.ensureLoaded(this@MainActivity)
                }
            }
            LaunchedEffect(deviceShellConfig.keepScreenAwake) {
                if (deviceShellConfig.keepScreenAwake) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            LaunchedEffect(deviceShellConfig.statusBarTone, isDark) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                val lightStatusBarIcons = when (deviceShellConfig.statusBarTone) {
                    StatusBarTone.AUTO -> !isDark
                    StatusBarTone.DARK -> true
                    StatusBarTone.LIGHT -> false
                }
                controller.isAppearanceLightStatusBars = lightStatusBarIcons
            }
            LaunchedEffect(deviceShellConfig.orientationLock) {
                if (!isPlayerActive) {
                    requestedOrientation = when (deviceShellConfig.orientationLock) {
                        AppOrientationLock.AUTO -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        AppOrientationLock.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        AppOrientationLock.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                }
            }
            LaunchedEffect(session) {
                connectionManager.bindSession(session)
            }

            CompositionLocalProvider(LocalFnConnectionManager provides connectionManager) {
            ProvideAniBoxLayout {
                ThemeTransitionHost(
                    isDark = isDark,
                    onCommitThemeToggle = {
                        val nextMode = if (isDark) ThemeMode.LIGHT else ThemeMode.DARK
                        themeMode = nextMode
                        themeStore.saveThemeMode(nextMode)
                    },
                ) {
                    val themeTransitionController = LocalThemeTransitionController.current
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
                                themeMode = themeMode,
                                isInPipMode = isInPipMode,
                                onPlayerActiveChanged = { active ->
                                    isPlayerActive = active
                                    if (!active) {
                                        PlayerPipHelper.disableAutoEnter(this@MainActivity)
                                    }
                                },
                                onToggleTheme = {
                                    themeTransitionController?.toggle() ?: run {
                                        val nextMode = if (isDark) ThemeMode.LIGHT else ThemeMode.DARK
                                        themeMode = nextMode
                                        themeStore.saveThemeMode(nextMode)
                                    }
                                },
                                onSelectThemeMode = { mode ->
                                    themeMode = mode
                                    themeStore.saveThemeMode(mode)
                                },
                                onSaveSession = { newSession ->
                                    val saved = sessionStore.save(newSession)
                                    session = saved
                                    connectionManager.bindSession(saved)
                                },
                                onClearSession = {
                                    sessionStore.clear()
                                    session = null
                                    connectionManager.bindSession(null)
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
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            SpiderDialogGuard.dismissSpamDialogsIfAny(this)
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val bgAudioEnabled = PlayerPrefStore(this).load().backgroundAudioEnabled
        if (bgAudioEnabled) return
        // Android 8~11 手动在 onUserLeaveHint 自动进入画中画（Android 12+ 由 setAutoEnterEnabled 系统无缝接管）
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S &&
            isPlayerActive &&
            !isInPictureInPictureMode &&
            ::playerController.isInitialized
        ) {
            val s = playerController.state.value
            if (s.isPlaying) {
                PlayerPipHelper.enterPipSafely(
                    activity = this,
                    videoWidth = s.videoWidth,
                    videoHeight = s.videoHeight,
                    isPlaying = true,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (::connectionManager.isInitialized) {
            connectionManager.startNetworkObserver()
        }
    }

    override fun onStop() {
        UiPerformanceSampler.stopIfRunning()
        if (!isInPictureInPictureMode && ::connectionManager.isInitialized) {
            // 退至后台前立刻注销 ConnectivityManager.NetworkCallback，避免 cached 态持续触发系统 Binder 回调
            connectionManager.stopNetworkObserver()
        }
        if (!isInPictureInPictureMode && ::playerController.isInitialized) {
            val bgAudioEnabled = isPlayerActive && PlayerPrefStore(this).load().backgroundAudioEnabled
            val playing = playerController.state.value.isPlaying
            if (bgAudioEnabled && playing) {
                BackgroundAudioService.isPlayingProvider = { playerController.state.value.isPlaying }
                BackgroundAudioService.onTogglePauseCallback = { playerController.togglePause() }
                BackgroundAudioService.onStopCallback = { playerController.pause() }
                val title = BackgroundAudioService.currentTitleProvider?.invoke().orEmpty()
                    .ifBlank { "AniBox 后台播放中" }
                BackgroundAudioService.start(this, title = title, playing = true)
            } else {
                playerController.pause()
            }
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

    override fun onResume() {
        super.onResume()
        BackgroundAudioService.stop(this)
        if (::connectionManager.isInitialized) {
            connectionManager.checkNow(force = false)
        }
    }

    override fun onDestroy() {
        UiPerformanceSampler.stopIfRunning()
        onSessionChangedFromManager = null
        BackgroundAudioService.stop(this)
        BackgroundAudioService.currentTitleProvider = null
        BackgroundAudioService.isPlayingProvider = null
        BackgroundAudioService.onTogglePauseCallback = null
        BackgroundAudioService.onStopCallback = null
        if (::connectionManager.isInitialized) {
            connectionManager.release()
        }
        runCatching { unregisterReceiver(pipControlReceiver) }
        playerController.destroy()
        super.onDestroy()
    }
}
