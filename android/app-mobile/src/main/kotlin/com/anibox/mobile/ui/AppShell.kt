package com.anibox.mobile.ui

import android.app.Activity
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.app.LocalAppContainer
import com.anibox.mobile.auth.FnConnectionState
import com.anibox.mobile.auth.LocalFnConnectionManager
import com.anibox.mobile.device.AppContentMode
import com.anibox.mobile.device.DeviceShellPrefStore
import com.anibox.mobile.device.StatusBarTone
import com.anibox.mobile.device.SystemBarsController
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.components.AtmosphereBackground
import com.anibox.mobile.ui.components.BottomNavBar
import com.anibox.mobile.ui.components.ConfirmDialogHostState
import com.anibox.mobile.ui.components.LocalConfirmDialogHost
import com.anibox.mobile.ui.components.LocalModeTransitionController
import com.anibox.mobile.ui.components.MainTab
import com.anibox.mobile.ui.components.ModeTransitionHost
import com.anibox.mobile.ui.duanju.DuanjuPlaySession
import com.anibox.mobile.ui.home.HomeScreen
import com.anibox.mobile.ui.iptv.IptvRepository
import com.anibox.mobile.ui.library.LibraryScreen
import com.anibox.mobile.ui.music.auth.FnMusicLoginDialog
import com.anibox.mobile.ui.music.components.MusicAudioOutputSheet
import com.anibox.mobile.ui.music.components.MusicCarFloatingMiniPlayer
import com.anibox.mobile.ui.music.detail.CollectionKind
import com.anibox.mobile.ui.music.detail.MusicDetailPage
import com.anibox.mobile.ui.music.detail.NamidaMusicDetailScreen
import com.anibox.mobile.ui.music.home.MusicHomeHost
import com.anibox.mobile.ui.music.library.NamidaMusicLibraryScreen
import com.anibox.mobile.ui.music.player.MusicFullPlayerHost
import com.anibox.mobile.ui.music.theme.MusicPlayerStyle
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.rememberAniBoxMusicGlassColors
import com.anibox.mobile.ui.music.theme.rememberYumaMusicColors
import com.anibox.mobile.ui.navigation.AnimatedHamburgerButton
import com.anibox.mobile.ui.navigation.AppOverlayHost
import com.anibox.mobile.ui.navigation.AppRoute
import com.anibox.mobile.ui.navigation.ModeSwitcherPopover
import com.anibox.mobile.ui.navigation.ProfileScaleDrawerHost
import com.anibox.mobile.ui.navigation.SideNavRail
import com.anibox.mobile.ui.navigation.TabletTopCapsule
import com.anibox.mobile.ui.navigation.buildDuanjuPlayerRoute
import com.anibox.mobile.ui.novel.NovelDiscoverScreen
import com.anibox.mobile.ui.novel.NovelShelfScreen
import com.anibox.mobile.ui.profile.HwdecMode
import com.anibox.mobile.ui.profile.MobileReleaseResult
import com.anibox.mobile.ui.profile.MobileUpdateChecker
import com.anibox.mobile.ui.profile.NasServiceStore
import com.anibox.mobile.ui.profile.PlaybackCrashRecovery
import com.anibox.mobile.ui.profile.PlayerCrashGuard
import com.anibox.mobile.ui.profile.PlayerPrefConfig
import com.anibox.mobile.ui.profile.PlayerPrefStore
import com.anibox.mobile.ui.profile.ProfileScreen
import com.anibox.mobile.ui.profile.UiPerformanceMode
import com.anibox.mobile.ui.profile.UiPerformancePrefStore
import com.anibox.mobile.ui.profile.UiPerformanceSampler
import com.anibox.mobile.ui.theme.GlasmioMotion
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.ThemeMode
import com.anibox.mobile.ui.tvlink.MobileQrScanBus
import com.anibox.mobile.ui.tvlink.TvLinkPage
import kotlinx.coroutines.delay

@Composable
fun AppShell(
    controller: MpvPlayerController,
    apiClient: FnApiClient,
    mediaRepository: FnMediaRepository,
    session: FnSession?,
    isDark: Boolean,
    themeMode: ThemeMode = if (isDark) ThemeMode.DARK else ThemeMode.LIGHT,
    isInPipMode: Boolean = false,
    openMusicPlayerSignal: Int = 0,
    openMusicAudioOutputSignal: Int = 0,
    onEnsureMusicNotificationPermission: () -> Unit = {},
    onPlayerActiveChanged: (Boolean) -> Unit = {},
    onToggleTheme: () -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit = { onToggleTheme() },
    onSaveSession: (FnSession) -> Unit,
    onClearSession: () -> Unit,
) {
    val context = LocalContext.current
    val appContainer = LocalAppContainer.current
    val musicRepository = remember(appContainer, context) {
        appContainer?.musicRepository ?: MusicRepository(context.applicationContext)
    }
    val musicEngine = remember(appContainer, musicRepository, context) {
        appContainer?.musicPlaybackEngine ?: MusicPlaybackEngine(context.applicationContext, musicRepository)
    }
    val musicState by musicEngine.state.collectAsState()
    val musicSession by musicRepository.sessionStore.session.collectAsState()
    val musicPositionMs by musicEngine.positionMs.collectAsState()
    val musicProgressFraction = remember(musicPositionMs, musicState.durationMs, musicState.currentTrack) {
        val dur = musicState.durationMs.takeIf { it > 0L } ?: musicState.currentTrack?.durationMs ?: 0L
        if (dur > 0L) (musicPositionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
    }

    var showProfileDrawer by remember { mutableStateOf(false) }
    var showModePicker by remember { mutableStateOf(false) }
    var modePickerAnchor by remember { mutableStateOf(Offset.Zero) }
    var showMusicFullPlayer by remember { mutableStateOf(false) }
    var showMusicAudioOutputSheet by remember { mutableStateOf(false) }
    var showMusicLoginDialog by remember { mutableStateOf(false) }
    var musicDetailStack by remember { mutableStateOf<List<MusicDetailPage>>(emptyList()) }
    var musicRefreshSignal by remember { mutableIntStateOf(0) }
    var musicLibraryTabIndex by remember { mutableIntStateOf(0) }
    var musicLibraryTabNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(openMusicPlayerSignal) {
        if (openMusicPlayerSignal > 0 && musicState.hasActiveTrack) {
            DeviceShellPrefStore.update(context) { it.copy(contentMode = AppContentMode.MUSIC) }
            showProfileDrawer = false
            showModePicker = false
            showMusicFullPlayer = true
        }
    }
    LaunchedEffect(openMusicAudioOutputSignal) {
        if (openMusicAudioOutputSignal > 0) {
            showProfileDrawer = false
            showModePicker = false
            showMusicAudioOutputSheet = true
        }
    }
    LaunchedEffect(musicState.hasActiveTrack) {
        if (musicState.hasActiveTrack) {
            onEnsureMusicNotificationPermission()
        }
    }

    val prefStore = remember(context) { PlayerPrefStore(context) }
    var playerPrefs by remember { mutableStateOf(prefStore.load()) }
    var crashRecoveryAlert by remember { mutableStateOf<PlaybackCrashRecovery?>(null) }
    val perfSamplerState by UiPerformanceSampler.state.collectAsState()
    val uiPerfConfig by UiPerformancePrefStore.observe(context).collectAsState()
    val deviceShellConfig by DeviceShellPrefStore.state.collectAsState()

    fun applyPlayerPrefs(next: PlayerPrefConfig) {
        playerPrefs = next
        prefStore.save(next)
        controller.applyShader(next.defaultShader)
        controller.setPreferredEngineMode(next.engineMode)
        controller.setHwdec(next.effectiveMpvHwdec)
        controller.setSubtitleScale(next.subtitleScale)
    }

    LaunchedEffect(Unit) {
        DeviceShellPrefStore.ensureLoaded(context)
        MusicUiPreferences.ensureLoaded(context)
        val recovery = PlayerCrashGuard.checkAndRecoverIfNeeded(context, prefStore)
        if (recovery != null) {
            playerPrefs = recovery.updatedPrefs
            crashRecoveryAlert = recovery
        }
        controller.applyShader(playerPrefs.defaultShader)
        controller.setPreferredEngineMode(playerPrefs.engineMode)
        controller.setHwdec(playerPrefs.effectiveMpvHwdec)
        controller.setSubtitleScale(playerPrefs.subtitleScale)
    }

    var route by remember { mutableStateOf<AppRoute>(AppRoute.Main) }
    var currentTab by remember { mutableStateOf(MainTab.HOME) }
    var tabCollapsed by remember { mutableStateOf(false) }
    var scrollToTopSignal by remember { mutableIntStateOf(0) }
    var homeRefreshSignal by remember { mutableIntStateOf(0) }
    var detailRefreshSignal by remember { mutableIntStateOf(0) }
    var discoverScrollToTopSignal by remember { mutableIntStateOf(0) }
    var discoverRefreshSignal by remember { mutableIntStateOf(0) }
    var openNasSettingsSignal by remember { mutableIntStateOf(0) }
    var openMusicOnlineSettingsSignal by remember { mutableIntStateOf(0) }
    var reopenDiagnosticsLab by remember { mutableStateOf(false) }
    var profileSubPageOpen by remember { mutableStateOf(false) }
    var pendingUpdatePrompt by remember { mutableStateOf<MobileReleaseResult?>(null) }
    var showExitAppConfirm by remember { mutableStateOf(false) }
    val confirmDialogHost = remember { ConfirmDialogHostState() }
    val connectionManager = LocalFnConnectionManager.current
    val connState = connectionManager?.state?.collectAsState()?.value ?: FnConnectionState.Idle
    var dismissedConnKey by remember { mutableStateOf<String?>(null) }
    val activeConnAlertKey = when (connState) {
        is FnConnectionState.Unreachable -> "u:${connState.failedServer}"
        is FnConnectionState.AuthExpired -> "e:${connState.server}"
        else -> null
    }
    LaunchedEffect(activeConnAlertKey) {
        if (activeConnAlertKey == null) dismissedConnKey = null
    }
    val showConnectionDialog = session != null &&
        route !is AppRoute.Login &&
        route !is AppRoute.Player &&
        activeConnAlertKey != null &&
        dismissedConnKey != activeConnAlertKey

    LaunchedEffect(Unit) {
        IptvRepository.ensureHydrated(context)
        val nasCfg = NasServiceStore(context).load()
        if (nasCfg.isPairedReady() && nasCfg.useIptv) {
            IptvRepository.syncFromNas(context, force = false, overrideConfig = nasCfg)
        }
    }

    LaunchedEffect(Unit) {
        delay(300)
        MobileUpdateChecker.check(context, force = true).onSuccess { res ->
            if (res.hasUpdate && !MobileUpdateChecker.isVersionIgnored(context, res.latestVersion)) {
                pendingUpdatePrompt = res
            }
        }
    }

    val layout = LocalAniBoxLayout.current
    val useSideNavRail = layout.useNavigationRail
    val useTabletTopCapsule = layout.useTabletTopCapsule
    var lastLibraryRoute by remember { mutableStateOf<AppRoute.Library?>(null) }
    var lastOverlayRoute by remember { mutableStateOf<AppRoute?>(null) }
    var lastPlayerRoute by remember { mutableStateOf<AppRoute.Player?>(null) }

    val launchDuanjuPlay: (DuanjuPlaySession) -> Unit = { djSess ->
        buildDuanjuPlayerRoute(context, djSess, backTo = AppRoute.Main)?.let { route = it }
    }

    val r = route
    BackHandler(
        enabled = r is AppRoute.Main &&
            !profileSubPageOpen &&
            !showProfileDrawer &&
            !showModePicker &&
            !showMusicFullPlayer &&
            !showMusicAudioOutputSheet &&
            musicDetailStack.isEmpty() &&
            pendingUpdatePrompt == null &&
            confirmDialogHost.activeRequest == null &&
            !showConnectionDialog &&
            !showExitAppConfirm,
    ) {
        showExitAppConfirm = true
    }
    LaunchedEffect(r) {
        onPlayerActiveChanged(r is AppRoute.Player)
        if (r is AppRoute.Player) {
            // 打开视频播放器时暂停音乐，保证视听互斥
            musicEngine.pause()
        }
        if (r is AppRoute.Main) tabCollapsed = false
        if (r is AppRoute.Library) lastLibraryRoute = r
        if (r is AppRoute.Detail || r is AppRoute.Person) lastOverlayRoute = r
        if (r is AppRoute.Player) lastPlayerRoute = r
    }
    LaunchedEffect(profileSubPageOpen) {
        if (!profileSubPageOpen) tabCollapsed = false
    }

    // 单一事实源：尊重用户的 StatusBarTone 偏好；AUTO 时按当前页面背景自动反色
    val contentMode = deviceShellConfig.contentMode
    val isNovelMode = contentMode == AppContentMode.NOVEL
    val isMusicMode = contentMode == AppContentMode.MUSIC
    val musicUiSettings by MusicUiPreferences.settings.collectAsState()
    val yumaColors = rememberYumaMusicColors(
        isDark = isDark,
        accent = musicState.palette.vibrantColor,
    )
    // 音乐首页 / 曲库 / 详情页统一采用 AniBox 冰川浅蓝玻璃主题（彻底避免暖黄专辑色污染界面）
    val namidaColors = rememberAniBoxMusicGlassColors(isDark = isDark)
    val homeHasDarkHero = currentTab == MainTab.HOME && (contentMode == AppContentMode.VIDEO && session != null)
    val useDarkStatusBarIcons = when {
        r is AppRoute.Player -> false
        showMusicFullPlayer -> musicUiSettings.playerStyle == MusicPlayerStyle.NAMIDA && !isDark
        showProfileDrawer -> !isDark
        deviceShellConfig.statusBarTone == StatusBarTone.DARK -> true
        deviceShellConfig.statusBarTone == StatusBarTone.LIGHT -> false
        r is AppRoute.Detail || r is AppRoute.Person -> false
        r is AppRoute.Main && homeHasDarkHero -> false
        else -> !isDark
    }
    val useDarkNavBarIcons = when {
        r is AppRoute.Player -> false
        else -> !isDark
    }
    val immersiveNow = !isInPipMode && (r is AppRoute.Player || deviceShellConfig.immersiveFullscreen)
    LaunchedEffect(useDarkStatusBarIcons, useDarkNavBarIcons, immersiveNow) {
        val activity = context as? Activity ?: return@LaunchedEffect
        SystemBarsController.applySystemBars(
            activity = activity,
            immersive = immersiveNow,
            lightStatusBarIcons = useDarkStatusBarIcons,
            lightNavBarIcons = useDarkNavBarIcons,
        )
    }

    val tabScrollConnection = remember {
        object : NestedScrollConnection {
            private var accumulated = 0f
            private val threshold = 18f

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                val dy = consumed.y
                if (dy == 0f) return Offset.Zero
                if ((dy > 0f && accumulated < 0f) || (dy < 0f && accumulated > 0f)) {
                    accumulated = 0f
                }
                accumulated += dy
                if (accumulated < -threshold) {
                    tabCollapsed = true
                    accumulated = 0f
                } else if (accumulated > threshold) {
                    tabCollapsed = false
                    accumulated = 0f
                }
                return Offset.Zero
            }
        }
    }

    val isCoveredBySubRoute = r is AppRoute.Library || r is AppRoute.Detail || r is AppRoute.Person ||
        r is AppRoute.Login || r is AppRoute.NovelDetail || r is AppRoute.NovelReader ||
        (r is AppRoute.Player && r.backTo !is AppRoute.Main)
    val mainParallaxFraction by animateFloatAsState(
        targetValue = if (isCoveredBySubRoute && uiPerfConfig.motionEnabled) -GlasmioMotion.NavigationParallax else 0f,
        animationSpec = GlasmioMotion.navFloatSpec(),
        label = "mainParallax",
    )

    val hideMainNav = session == null && currentTab == MainTab.HOME && contentMode == AppContentMode.VIDEO
    val showTopLeftHamburger = r is AppRoute.Main &&
        !showMusicFullPlayer &&
        musicDetailStack.isEmpty() &&
        !useSideNavRail
    val allowBackdropBlur = when (uiPerfConfig.mode) {
        UiPerformanceMode.SMOOTH -> false
        UiPerformanceMode.QUALITY, UiPerformanceMode.AUTO -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    }
    val shouldRecordBackdrop = allowBackdropBlur && !showProfileDrawer && (
        (!isCoveredBySubRoute && r !is AppRoute.Player && !hideMainNav && !useTabletTopCapsule && !useSideNavRail) ||
            (pendingUpdatePrompt != null && r !is AppRoute.Player) ||
            ((showExitAppConfirm || confirmDialogHost.activeRequest != null || showConnectionDialog) && r !is AppRoute.Player)
        )

    val backdropLayer = rememberGraphicsLayer()
    var contentOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    CompositionLocalProvider(LocalConfirmDialogHost provides confirmDialogHost) {
        ModeTransitionHost(
            animationStyle = deviceShellConfig.modeSwitchAnimation,
            motionEnabled = uiPerfConfig.motionEnabled,
            onCommitModeChange = { explicitTarget ->
                val nextMode = explicitTarget ?: when (contentMode) {
                    AppContentMode.VIDEO -> AppContentMode.MUSIC
                    AppContentMode.MUSIC -> AppContentMode.NOVEL
                    AppContentMode.NOVEL -> AppContentMode.VIDEO
                }
                DeviceShellPrefStore.update(context) { it.copy(contentMode = nextMode) }
                musicDetailStack = emptyList()
                currentTab = MainTab.HOME
                tabCollapsed = false
            },
        ) {
            val modeTransitionController = LocalModeTransitionController.current
            val openProfileNasSettings: () -> Unit = {
                showModePicker = false
                showProfileDrawer = true
                openNasSettingsSignal++
            }
            val openProfileMusicOnlineSettings: () -> Unit = {
                showModePicker = false
                showProfileDrawer = true
                openMusicOnlineSettingsSignal++
            }
            Box(modifier = Modifier.fillMaxSize()) {
                val selectOrRefreshTab: (MainTab) -> Unit = { clicked ->
                    showModePicker = false
                    if (clicked == currentTab) {
                        when (clicked) {
                            MainTab.HOME -> {
                                scrollToTopSignal++
                                homeRefreshSignal++
                                musicRefreshSignal++
                            }
                            MainTab.DISCOVER -> {
                                discoverScrollToTopSignal++
                                discoverRefreshSignal++
                            }
                            MainTab.PROFILE -> {
                                if (isMusicMode) musicRefreshSignal++
                            }
                        }
                    } else {
                        currentTab = clicked
                        if (isMusicMode) musicDetailStack = emptyList()
                    }
                    tabCollapsed = false
                }
                val toggleModePickerFrom: (Offset) -> Unit = { origin ->
                    modePickerAnchor = origin
                    showModePicker = !showModePicker
                }
                val toggleImmersiveFullscreen: () -> Unit = {
                    val next = !deviceShellConfig.immersiveFullscreen
                    DeviceShellPrefStore.update(context) { it.copy(immersiveFullscreen = next) }
                    AniBoxToast.show(
                        if (next) "已开启全屏沉浸，边缘滑动可呼出系统栏" else "已退出全屏沉浸",
                    )
                }

                ProfileScaleDrawerHost(
                    isOpen = showProfileDrawer,
                    drawerCoversFullScreen = profileSubPageOpen,
                    gesturesEnabled = r is AppRoute.Main && !showMusicFullPlayer && musicDetailStack.isEmpty(),
                    onOpenChange = { open ->
                        showProfileDrawer = open
                        if (open) showModePicker = false
                    },
                    drawerContent = { drawerWidth, _ ->
                        ProfileScreen(
                            session = session,
                            repository = mediaRepository,
                            isDark = isDark,
                            themeMode = themeMode,
                            playerPrefs = playerPrefs,
                            defaultShader = playerPrefs.defaultShader,
                            autoAnimeShaderEnabled = playerPrefs.autoAnimeShaderEnabled,
                            hwdecEnabled = playerPrefs.hwdecEnabled,
                            onToggleTheme = onToggleTheme,
                            onSelectThemeMode = onSelectThemeMode,
                            onUpdatePlayerPrefs = { next -> applyPlayerPrefs(next) },
                            onSelectShader = { preset ->
                                applyPlayerPrefs(playerPrefs.copy(defaultShader = preset))
                            },
                            onToggleAutoAnimeShader = { enabled ->
                                applyPlayerPrefs(playerPrefs.copy(autoAnimeShaderEnabled = enabled))
                            },
                            onToggleHwdec = { enabled ->
                                val nextMode = if (enabled) {
                                    if (playerPrefs.hwdecMode == HwdecMode.SOFTWARE) {
                                        HwdecMode.MEDIACODEC_COPY
                                    } else {
                                        playerPrefs.hwdecMode
                                    }
                                } else {
                                    HwdecMode.SOFTWARE
                                }
                                applyPlayerPrefs(playerPrefs.copy(hwdecEnabled = enabled, hwdecMode = nextMode))
                            },
                            onStartHomePerfSample = {
                                showProfileDrawer = false
                                currentTab = MainTab.HOME
                            },
                            onOpenLogin = {
                                showProfileDrawer = false
                                route = AppRoute.Login
                            },
                            onLogout = {
                                onClearSession()
                                showProfileDrawer = false
                                currentTab = MainTab.HOME
                            },
                            onOpenPlayer = {
                                showProfileDrawer = false
                                route = AppRoute.Player(
                                    targetGuid = null,
                                    returnToDiagnosticsLab = true,
                                    backTo = AppRoute.Main,
                                )
                            },
                            onOpenDirectPlayer = { req ->
                                showProfileDrawer = false
                                route = AppRoute.Player(
                                    targetGuid = null,
                                    directRequest = req,
                                    returnToDiagnosticsLab = true,
                                    backTo = AppRoute.Main,
                                )
                            },
                            reopenDiagnosticsLab = reopenDiagnosticsLab,
                            onConsumeReopenDiagnosticsLab = { reopenDiagnosticsLab = false },
                            openNasSettingsSignal = openNasSettingsSignal,
                            openMusicOnlineSettingsSignal = openMusicOnlineSettingsSignal,
                            onOpenDetail = { itemGuid ->
                                showProfileDrawer = false
                                route = AppRoute.Detail(itemGuid = itemGuid, backTo = AppRoute.Main)
                            },
                            onPlayDuanju = { djSess ->
                                showProfileDrawer = false
                                launchDuanjuPlay(djSess)
                            },
                            onSubPageOpenChange = { profileSubPageOpen = it },
                            drawerMode = true,
                            drawerContentWidth = drawerWidth,
                            onCloseDrawer = { showProfileDrawer = false },
                        )
                    },
                    mainContent = { drawerProgress ->
                AtmosphereBackground(
                    modifier = Modifier.graphicsLayer {
                        translationX = size.width * mainParallaxFraction
                    },
                ) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        if (useSideNavRail && !hideMainNav) {
                            SideNavRail(
                                activeTab = currentTab,
                                isDark = isDark,
                                contentMode = contentMode,
                                modePickerOpen = showModePicker,
                                immersiveEnabled = deviceShellConfig.immersiveFullscreen,
                                onSelectTab = selectOrRefreshTab,
                                onToggleModePicker = toggleModePickerFrom,
                                onOpenProfileDrawer = {
                                    showModePicker = false
                                    showProfileDrawer = !showProfileDrawer
                                },
                                onToggleImmersive = toggleImmersiveFullscreen,
                                activeMusicTrack = musicState.currentTrack,
                                musicRepository = musicRepository,
                                musicIsPlaying = musicState.isPlaying,
                                musicProgressFraction = musicProgressFraction,
                                musicAccentColor = musicState.palette.vibrantColor,
                                onOpenMusicPlayer = { showMusicFullPlayer = true },
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .nestedScroll(tabScrollConnection),
                        ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { contentOriginInRoot = it.positionInRoot() }
                                .then(
                                    if (shouldRecordBackdrop) {
                                        Modifier.drawWithContent {
                                            backdropLayer.record {
                                                this@drawWithContent.drawContent()
                                            }
                                            drawLayer(backdropLayer)
                                        }
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            AnimatedContent(
                                targetState = currentTab to contentMode,
                                transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                                label = "mainTabSwitch",
                            ) { (tab, activeMode) ->
                                when {
                                    activeMode == AppContentMode.MUSIC -> when (tab) {
                                        MainTab.HOME -> MusicHomeHost(
                                            repository = musicRepository,
                                            engine = musicEngine,
                                            colors = namidaColors,
                                            scrollToTopSignal = scrollToTopSignal,
                                            refreshSignal = musicRefreshSignal,
                                            onOpenLogin = { showMusicLoginDialog = true },
                                            onOpenFavorites = {
                                                musicDetailStack = musicDetailStack + MusicDetailPage.Collection(
                                                    CollectionKind.FAVORITES,
                                                    "我喜欢",
                                                )
                                            },
                                            onOpenAlbum = { musicDetailStack = musicDetailStack + MusicDetailPage.Album(it) },
                                            onOpenArtist = { musicDetailStack = musicDetailStack + MusicDetailPage.Artist(it) },
                                            onOpenPlaylist = { musicDetailStack = musicDetailStack + MusicDetailPage.Playlist(it) },
                                            onOpenAllTracks = {
                                                musicDetailStack = musicDetailStack + MusicDetailPage.Collection(
                                                    CollectionKind.ALL_TRACKS,
                                                    "全部曲目",
                                                )
                                            },
                                            onOpenHistory = {
                                                musicDetailStack = musicDetailStack + MusicDetailPage.Collection(
                                                    CollectionKind.HISTORY,
                                                    "最近播放",
                                                )
                                            },
                                            onOpenLibraryAlbums = {
                                                musicLibraryTabIndex = 1
                                                musicLibraryTabNonce++
                                                currentTab = MainTab.DISCOVER
                                            },
                                            onOpenLibraryPlaylists = {
                                                musicLibraryTabIndex = 0
                                                musicLibraryTabNonce++
                                                currentTab = MainTab.DISCOVER
                                            },
                                            onOpenNasSettings = openProfileMusicOnlineSettings,
                                            onExpandPlayer = { showMusicFullPlayer = true },
                                        )

                                        else -> NamidaMusicLibraryScreen(
                                            repository = musicRepository,
                                            engine = musicEngine,
                                            colors = namidaColors,
                                            refreshSignal = musicRefreshSignal,
                                            requestedTabIndex = musicLibraryTabIndex,
                                            requestedTabNonce = musicLibraryTabNonce,
                                            onOpenLogin = { showMusicLoginDialog = true },
                                            onOpenMusicOnlineSettings = openProfileMusicOnlineSettings,
                                            onOpenFavorites = {
                                                musicDetailStack = musicDetailStack + MusicDetailPage.Collection(
                                                    CollectionKind.FAVORITES,
                                                    "我喜欢",
                                                )
                                            },
                                            onOpenHistory = {
                                                musicDetailStack = musicDetailStack + MusicDetailPage.Collection(
                                                    CollectionKind.HISTORY,
                                                    "最近播放",
                                                )
                                            },
                                            onOpenAllTracks = {
                                                musicDetailStack = musicDetailStack + MusicDetailPage.Collection(
                                                    CollectionKind.ALL_TRACKS,
                                                    "全部曲目",
                                                )
                                            },
                                            onOpenFolders = {
                                                musicDetailStack = musicDetailStack + MusicDetailPage.Folders
                                            },
                                            onOpenAlbum = { musicDetailStack = musicDetailStack + MusicDetailPage.Album(it) },
                                            onOpenArtist = { musicDetailStack = musicDetailStack + MusicDetailPage.Artist(it) },
                                            onOpenPlaylist = { musicDetailStack = musicDetailStack + MusicDetailPage.Playlist(it) },
                                            onExpandPlayer = { showMusicFullPlayer = true },
                                        )
                                    }

                                    tab == MainTab.HOME -> if (activeMode == AppContentMode.NOVEL) {
                                        NovelDiscoverScreen(
                                            onOpenBook = { book ->
                                                route = AppRoute.NovelDetail(book = book, backTo = AppRoute.Main)
                                            },
                                        )
                                    } else {
                                        HomeScreen(
                                            session = session,
                                            repository = mediaRepository,
                                            isDark = isDark,
                                            scrollToTopSignal = scrollToTopSignal,
                                            refreshSignal = homeRefreshSignal,
                                            isActive = r is AppRoute.Main && currentTab == MainTab.HOME,
                                            onToggleTheme = onToggleTheme,
                                            onOpenPlayer = { guid ->
                                                route = AppRoute.Player(targetGuid = guid, backTo = AppRoute.Main)
                                            },
                                            onRestartPlayer = { guid ->
                                                route = AppRoute.Player(targetGuid = guid, fromStart = true, backTo = AppRoute.Main)
                                            },
                                            onOpenDetail = { itemGuid ->
                                                route = AppRoute.Detail(itemGuid = itemGuid, backTo = AppRoute.Main)
                                            },
                                            onOpenLibrary = { libGuid, libName ->
                                                route = AppRoute.Library(guid = libGuid, name = libName)
                                            },
                                            onOpenLibraryFolder = { libGuid, libName, folder ->
                                                route = AppRoute.Library(
                                                    guid = libGuid,
                                                    name = libName,
                                                    initialFolder = folder,
                                                )
                                            },
                                            onOpenLogin = { route = AppRoute.Login },
                                            onJumpToDiscover = { currentTab = MainTab.DISCOVER },
                                        )
                                    }

                                    tab == MainTab.DISCOVER -> if (activeMode == AppContentMode.NOVEL) {
                                        NovelShelfScreen(
                                            onOpenDiscover = { currentTab = MainTab.HOME },
                                            onOpenBook = { book ->
                                                route = AppRoute.NovelDetail(book = book, backTo = AppRoute.Main)
                                            },
                                        )
                                    } else {
                                        LibraryScreen(
                                            session = session,
                                            repository = mediaRepository,
                                            scrollToTopSignal = discoverScrollToTopSignal,
                                            refreshSignal = discoverRefreshSignal,
                                            onOpenDetail = { itemGuid ->
                                                route = AppRoute.Detail(itemGuid = itemGuid, backTo = AppRoute.Main)
                                            },
                                            onOpenDiscoverDetail = { seed ->
                                                route = AppRoute.Detail(
                                                    itemGuid = seed.guid,
                                                    seedItem = seed,
                                                    backTo = AppRoute.Main,
                                                )
                                            },
                                            onPlayIptv = { iptvCtx ->
                                                val ch = iptvCtx.currentChannel
                                                if (ch != null) {
                                                    val req = PlaybackRequest(
                                                        url = ch.urlAt(iptvCtx.lineIndex),
                                                        title = ch.name,
                                                        userAgent = "AniBox/1.0",
                                                        initialShader = ShaderPreset.OFF,
                                                        isLive = true,
                                                    )
                                                    route = AppRoute.Player(
                                                        targetGuid = null,
                                                        directRequest = req,
                                                        iptvPlayContext = iptvCtx,
                                                        backTo = AppRoute.Main,
                                                    )
                                                }
                                            },
                                            onPlayDuanju = launchDuanjuPlay,
                                            onOpenNasSettings = openProfileNasSettings,
                                        )
                                    }

                                    else -> if (activeMode == AppContentMode.NOVEL) {
                                        NovelDiscoverScreen(
                                            onOpenBook = { book ->
                                                route = AppRoute.NovelDetail(book = book, backTo = AppRoute.Main)
                                            },
                                        )
                                    } else {
                                        HomeScreen(
                                            session = session,
                                            repository = mediaRepository,
                                            isDark = isDark,
                                            scrollToTopSignal = scrollToTopSignal,
                                            refreshSignal = homeRefreshSignal,
                                            isActive = r is AppRoute.Main && currentTab == MainTab.HOME,
                                            onToggleTheme = onToggleTheme,
                                            onOpenPlayer = { guid ->
                                                route = AppRoute.Player(targetGuid = guid, backTo = AppRoute.Main)
                                            },
                                            onRestartPlayer = { guid ->
                                                route = AppRoute.Player(targetGuid = guid, fromStart = true, backTo = AppRoute.Main)
                                            },
                                            onOpenDetail = { itemGuid ->
                                                route = AppRoute.Detail(itemGuid = itemGuid, backTo = AppRoute.Main)
                                            },
                                            onOpenLibrary = { libGuid, libName ->
                                                route = AppRoute.Library(guid = libGuid, name = libName)
                                            },
                                            onOpenLibraryFolder = { libGuid, libName, folder ->
                                                route = AppRoute.Library(
                                                    guid = libGuid,
                                                    name = libName,
                                                    initialFolder = folder,
                                                )
                                            },
                                            onOpenLogin = { route = AppRoute.Login },
                                            onJumpToDiscover = { currentTab = MainTab.DISCOVER },
                                        )
                                    }
                                }
                            }
                        }

                        // Namida 音乐二级详情页覆盖层（专辑 / 歌手 / 歌单 / 合集 / 文件夹）
                        val activeMusicDetail = musicDetailStack.lastOrNull()
                        androidx.compose.animation.AnimatedVisibility(
                            visible = isMusicMode && activeMusicDetail != null,
                            enter = GlasmioMotion.pushEnter(),
                            exit = GlasmioMotion.popExit(),
                        ) {
                            if (activeMusicDetail != null) {
                                NamidaMusicDetailScreen(
                                    page = activeMusicDetail,
                                    repository = musicRepository,
                                    engine = musicEngine,
                                    colors = namidaColors,
                                    onBack = {
                                        if (musicDetailStack.isNotEmpty()) {
                                            musicDetailStack = musicDetailStack.dropLast(1)
                                        }
                                    },
                                    onOpenAlbum = { album ->
                                        musicDetailStack = musicDetailStack + MusicDetailPage.Album(album)
                                    },
                                    onExpandPlayer = { showMusicFullPlayer = true },
                                )
                            }
                        }

                        // 软件左上角纯透明悬浮动效汉堡按钮（打开/收起「我的页面」缩放侧边抽屉）
                        androidx.compose.animation.AnimatedVisibility(
                            visible = showTopLeftHamburger,
                            enter = fadeIn(tween(180)),
                            exit = fadeOut(tween(140)),
                            modifier = Modifier.align(Alignment.TopStart),
                        ) {
                            AnimatedHamburgerButton(
                                drawerProgress = drawerProgress,
                                isDark = isDark,
                                onDarkBackdrop = homeHasDarkHero,
                                pulseKey = contentMode,
                                onClick = {
                                    showModePicker = false
                                    showProfileDrawer = !showProfileDrawer
                                },
                            )
                        }

                        if (useTabletTopCapsule && !hideMainNav) {
                            TabletTopCapsule(
                                activeTab = currentTab,
                                isDark = isDark,
                                onHeroBackdrop = currentTab == MainTab.HOME,
                                contentMode = contentMode,
                                modePickerOpen = showModePicker,
                                immersiveEnabled = deviceShellConfig.immersiveFullscreen,
                                onSelectTab = selectOrRefreshTab,
                                onToggleModePicker = toggleModePickerFrom,
                                onToggleImmersive = toggleImmersiveFullscreen,
                                activeMusicTrack = musicState.currentTrack,
                                musicRepository = musicRepository,
                                musicIsPlaying = musicState.isPlaying,
                                musicProgressFraction = musicProgressFraction,
                                musicAccentColor = musicState.palette.vibrantColor,
                                onOpenMusicPlayer = { showMusicFullPlayer = true },
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }

                        // 车机 / 横屏平板音乐模式右下角悬浮盲操播控胶囊（在无底部导航栏的大屏形态下随时切歌/暂停/展开双栏播放器）
                        val activeTrackForCarMini = musicState.currentTrack
                        androidx.compose.animation.AnimatedVisibility(
                            visible = (useSideNavRail || useTabletTopCapsule) &&
                                isMusicMode &&
                                activeTrackForCarMini != null &&
                                !showMusicFullPlayer &&
                                !hideMainNav,
                            enter = fadeIn(tween(220)) + slideInVertically(spring(dampingRatio = 0.85f, stiffness = 360f)) { it / 2 },
                            exit = fadeOut(tween(170)) + slideOutVertically(tween(180)) { it / 2 },
                            modifier = Modifier.align(Alignment.BottomEnd),
                        ) {
                            if (activeTrackForCarMini != null) {
                                MusicCarFloatingMiniPlayer(
                                    track = activeTrackForCarMini,
                                    repository = musicRepository,
                                    isPlaying = musicState.isPlaying,
                                    progressFraction = musicProgressFraction,
                                    accentColor = musicState.palette.vibrantColor,
                                    isDark = isDark,
                                    onPrevious = { musicEngine.skipPrevious() },
                                    onTogglePlayPause = { musicEngine.togglePlayPause() },
                                    onNext = { musicEngine.skipNext() },
                                    onExpand = { showMusicFullPlayer = true },
                                )
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = !hideMainNav && !useTabletTopCapsule && !useSideNavRail && !showMusicFullPlayer,
                            enter = GlasmioMotion.bottomBarEnter(),
                            exit = GlasmioMotion.bottomBarExit(),
                            modifier = Modifier.align(Alignment.BottomCenter),
                        ) {
                            BottomNavBar(
                                currentTab = currentTab,
                                collapsed = tabCollapsed,
                                contentMode = contentMode,
                                modePickerOpen = showModePicker,
                                onToggleModePicker = toggleModePickerFrom,
                                activeMusicTrack = musicState.currentTrack,
                                musicRepository = musicRepository,
                                musicIsPlaying = musicState.isPlaying,
                                musicProgressFraction = musicProgressFraction,
                                musicAccentColor = musicState.palette.vibrantColor,
                                onOpenMusicPlayer = { showMusicFullPlayer = true },
                                backdropLayer = if (shouldRecordBackdrop) backdropLayer else null,
                                backdropOriginInRoot = contentOriginInRoot,
                                onExpand = {
                                    tabCollapsed = false
                                    selectOrRefreshTab(currentTab)
                                },
                                onSelect = selectOrRefreshTab,
                            )
                        }
                        }
                    }
                }
                    },
                )

                // 底部/顶栏切换按钮触发的液态玻璃三态模式选择器（影视 | 音乐 | 小说）
                ModeSwitcherPopover(
                    visible = showModePicker,
                    currentMode = contentMode,
                    isDark = isDark,
                    anchorOrigin = modePickerAnchor,
                    alignment = if (useTabletTopCapsule) Alignment.TopCenter else Alignment.BottomCenter,
                    bottomPadding = if (useTabletTopCapsule) 0.dp else 80.dp,
                    topPadding = if (useTabletTopCapsule) 62.dp else 0.dp,
                    onSelectMode = { target, origin ->
                        modeTransitionController?.switchToMode(target, origin)
                    },
                    onDismiss = { showModePicker = false },
                )

                // 双样式全屏音乐播放器宿主（Namida 完整播放器 ↔ YumaPlayer 完整播放器随时一键互切，苹果风自然弹簧入场）
                AnimatedVisibility(
                    visible = showMusicFullPlayer && musicState.hasActiveTrack,
                    enter = slideInVertically(
                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
                        initialOffsetY = { it },
                    ) + fadeIn(tween(220)),
                    exit = slideOutVertically(
                        animationSpec = tween(210),
                        targetOffsetY = { it },
                    ) + fadeOut(tween(170)),
                ) {
                    MusicFullPlayerHost(
                        repository = musicRepository,
                        engine = musicEngine,
                        isDark = isDark,
                        onCollapse = { showMusicFullPlayer = false },
                        onOpenAudioOutput = { showMusicAudioOutputSheet = true },
                    )
                }

                // 零卡顿音频输出设备与通知栏样式切换玻璃面板
                MusicAudioOutputSheet(
                    visible = showMusicAudioOutputSheet,
                    isDark = isDark,
                    engine = musicEngine,
                    onDismiss = { showMusicAudioOutputSheet = false },
                )

                // 飞牛音乐登录弹窗
                if (showMusicLoginDialog) {
                    FnMusicLoginDialog(
                        repository = musicRepository,
                        videoSession = session,
                        colors = yumaColors,
                        onLoggedIn = {
                            showMusicLoginDialog = false
                            musicRefreshSignal++
                            AniBoxToast.show("已连接飞牛音乐：${it.username}")
                        },
                        onDismiss = { showMusicLoginDialog = false },
                    )
                }

                AppOverlayHost(
                    route = r,
                    lastLibraryRoute = lastLibraryRoute,
                    lastOverlayRoute = lastOverlayRoute,
                    lastPlayerRoute = lastPlayerRoute,
                    session = session,
                    apiClient = apiClient,
                    mediaRepository = mediaRepository,
                    controller = controller,
                    playerPrefs = playerPrefs,
                    isInPipMode = isInPipMode,
                    detailRefreshSignal = detailRefreshSignal,
                    backdropLayer = backdropLayer,
                    shouldRecordBackdrop = shouldRecordBackdrop,
                    contentOriginInRoot = contentOriginInRoot,
                    pendingUpdatePrompt = pendingUpdatePrompt,
                    confirmDialogHost = confirmDialogHost,
                    showConnectionDialog = showConnectionDialog,
                    connState = connState,
                    connectionManager = connectionManager,
                    perfSamplerState = perfSamplerState,
                    crashRecoveryAlert = crashRecoveryAlert,
                    showExitAppConfirm = showExitAppConfirm,
                    onRouteChange = { route = it },
                    onSaveSession = onSaveSession,
                    onSubtitleScaleChanged = { scale ->
                        val next = playerPrefs.copy(subtitleScale = scale)
                        playerPrefs = next
                        prefStore.save(next)
                    },
                    onHomeRefresh = { homeRefreshSignal++ },
                    onDetailRefresh = { detailRefreshSignal++ },
                    onReopenDiagnosticsLab = { reopenDiagnosticsLab = true },
                    onDismissUpdatePrompt = { pendingUpdatePrompt = null },
                    onResetDismissedConnKey = { dismissedConnKey = null },
                    onDismissConnectionAlert = { dismissedConnKey = activeConnAlertKey },
                    onDismissCrashRecovery = { openDiag ->
                        crashRecoveryAlert = null
                        if (openDiag) {
                            showProfileDrawer = true
                            reopenDiagnosticsLab = true
                        }
                    },
                    onDismissExitConfirm = { showExitAppConfirm = false },
                )

                // 全 App 统一「扫一扫」联动宿主（登录页 / 我的 / 反馈 / 诊断 / NAS / 音乐源 / 在线源统一复用）
                val activeQrScan by MobileQrScanBus.activeRequest.collectAsState()
                AnimatedVisibility(
                    visible = activeQrScan != null,
                    enter = GlasmioMotion.pushEnter(),
                    exit = GlasmioMotion.popExit(),
                ) {
                    activeQrScan?.let { scanReq ->
                        TvLinkPage(
                            session = session,
                            scannerTitle = scanReq.title,
                            scannerHint = scanReq.hint,
                            onCustomRawResult = scanReq.onCustomRawResult,
                            onTicketSubmitted = scanReq.onTicketSubmitted,
                            onDismiss = { MobileQrScanBus.dismiss() },
                        )
                    }
                }
            }
        }
    }
}
