package com.anibox.mobile.ui

import android.app.Activity
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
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
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.auth.FnConnectionState
import com.anibox.mobile.auth.LocalFnConnectionManager
import com.anibox.mobile.device.AppContentMode
import com.anibox.mobile.device.DeviceShellPrefStore
import com.anibox.mobile.device.StatusBarTone
import com.anibox.mobile.device.SystemBarsController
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
import com.anibox.mobile.ui.navigation.AppOverlayHost
import com.anibox.mobile.ui.navigation.AppRoute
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
    onPlayerActiveChanged: (Boolean) -> Unit = {},
    onToggleTheme: () -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit = { onToggleTheme() },
    onSaveSession: (FnSession) -> Unit,
    onClearSession: () -> Unit,
) {
    val context = LocalContext.current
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
            pendingUpdatePrompt == null &&
            confirmDialogHost.activeRequest == null &&
            !showConnectionDialog &&
            !showExitAppConfirm,
    ) {
        showExitAppConfirm = true
    }
    LaunchedEffect(r) {
        onPlayerActiveChanged(r is AppRoute.Player)
        if (r is AppRoute.Main) tabCollapsed = false
        if (r is AppRoute.Library) lastLibraryRoute = r
        if (r is AppRoute.Detail || r is AppRoute.Person) lastOverlayRoute = r
        if (r is AppRoute.Player) lastPlayerRoute = r
    }
    LaunchedEffect(profileSubPageOpen) {
        if (!profileSubPageOpen) tabCollapsed = false
    }

    // 单一事实源：尊重用户的 StatusBarTone 偏好；AUTO 时按当前页面背景自动反色
    val isNovelMode = deviceShellConfig.contentMode == AppContentMode.NOVEL
    val useDarkStatusBarIcons = when {
        r is AppRoute.Player -> false
        deviceShellConfig.statusBarTone == StatusBarTone.DARK -> true
        deviceShellConfig.statusBarTone == StatusBarTone.LIGHT -> false
        r is AppRoute.Detail || r is AppRoute.Person -> false
        r is AppRoute.Main && currentTab == MainTab.HOME && !isNovelMode -> false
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

    val hideMainNav = (session == null && currentTab == MainTab.HOME && !isNovelMode) ||
        (!useTabletTopCapsule && !useSideNavRail && currentTab == MainTab.PROFILE && profileSubPageOpen)
    val allowBackdropBlur = when (uiPerfConfig.mode) {
        UiPerformanceMode.SMOOTH -> false
        UiPerformanceMode.QUALITY, UiPerformanceMode.AUTO -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    }
    val shouldRecordBackdrop = allowBackdropBlur && (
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
            onCommitModeToggle = {
                val nextMode = if (isNovelMode) AppContentMode.VIDEO else AppContentMode.NOVEL
                DeviceShellPrefStore.update(context) { it.copy(contentMode = nextMode) }
                tabCollapsed = false
            },
        ) {
            val modeTransitionController = LocalModeTransitionController.current
            Box(modifier = Modifier.fillMaxSize()) {
                val selectOrRefreshTab: (MainTab) -> Unit = { clicked ->
                    if (clicked == currentTab) {
                        when (clicked) {
                            MainTab.HOME -> {
                                scrollToTopSignal++
                                homeRefreshSignal++
                            }
                            MainTab.DISCOVER -> {
                                discoverScrollToTopSignal++
                                discoverRefreshSignal++
                            }
                            MainTab.PROFILE -> Unit
                        }
                    } else {
                        currentTab = clicked
                    }
                    tabCollapsed = false
                }
                val toggleImmersiveFullscreen: () -> Unit = {
                    val next = !deviceShellConfig.immersiveFullscreen
                    DeviceShellPrefStore.update(context) { it.copy(immersiveFullscreen = next) }
                    AniBoxToast.show(
                        if (next) "已开启全屏沉浸，边缘滑动可呼出系统栏" else "已退出全屏沉浸",
                    )
                }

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
                                novelMode = isNovelMode,
                                immersiveEnabled = deviceShellConfig.immersiveFullscreen,
                                onSelectTab = selectOrRefreshTab,
                                onToggleMode = { origin -> modeTransitionController?.switchMode(origin) },
                                onToggleImmersive = toggleImmersiveFullscreen,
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
                                targetState = currentTab,
                                transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                                label = "mainTabSwitch",
                            ) { tab ->
                                when (tab) {
                                    MainTab.HOME -> if (isNovelMode) {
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

                                    MainTab.DISCOVER -> if (isNovelMode) {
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
                                            onOpenNasSettings = {
                                                currentTab = MainTab.PROFILE
                                                openNasSettingsSignal++
                                            },
                                        )
                                    }

                                    MainTab.PROFILE -> ProfileScreen(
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
                                        onStartHomePerfSample = { currentTab = MainTab.HOME },
                                        onOpenLogin = { route = AppRoute.Login },
                                        onLogout = {
                                            onClearSession()
                                            currentTab = MainTab.HOME
                                        },
                                        onOpenPlayer = {
                                            route = AppRoute.Player(
                                                targetGuid = null,
                                                returnToDiagnosticsLab = true,
                                                backTo = AppRoute.Main,
                                            )
                                        },
                                        onOpenDirectPlayer = { req ->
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
                                        onOpenDetail = { itemGuid ->
                                            route = AppRoute.Detail(itemGuid = itemGuid, backTo = AppRoute.Main)
                                        },
                                        onPlayDuanju = launchDuanjuPlay,
                                        onSubPageOpenChange = { profileSubPageOpen = it },
                                    )
                                }
                            }
                        }

                        if (useTabletTopCapsule && !hideMainNav) {
                            TabletTopCapsule(
                                activeTab = currentTab,
                                isDark = isDark,
                                onHeroBackdrop = currentTab == MainTab.HOME,
                                novelMode = isNovelMode,
                                immersiveEnabled = deviceShellConfig.immersiveFullscreen,
                                onSelectTab = selectOrRefreshTab,
                                onToggleMode = { origin -> modeTransitionController?.switchMode(origin) },
                                onToggleImmersive = toggleImmersiveFullscreen,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = !hideMainNav && !useTabletTopCapsule && !useSideNavRail,
                            enter = GlasmioMotion.bottomBarEnter(),
                            exit = GlasmioMotion.bottomBarExit(),
                            modifier = Modifier.align(Alignment.BottomCenter),
                        ) {
                            BottomNavBar(
                                currentTab = currentTab,
                                collapsed = tabCollapsed,
                                novelMode = isNovelMode,
                                onToggleMode = { origin -> modeTransitionController?.switchMode(origin) },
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
                            currentTab = MainTab.PROFILE
                            reopenDiagnosticsLab = true
                        }
                    },
                    onDismissExitConfirm = { showExitAppConfirm = false },
                )
            }
        }
    }
}
