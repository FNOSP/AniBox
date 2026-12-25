package com.anibox.mobile.ui

import android.app.Activity
import android.os.Build
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.core.view.WindowCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import com.anibox.mobile.ui.theme.GlasmioMotion
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.TvboxEpisode
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.auth.LoginScreen
import com.anibox.mobile.auth.FnConnectionState
import com.anibox.mobile.auth.LocalFnConnectionManager
import com.anibox.mobile.device.AppContentMode
import com.anibox.mobile.device.DeviceShellPrefStore
import androidx.compose.ui.zIndex
import com.anibox.mobile.ui.components.AniBoxToastHost
import com.anibox.mobile.ui.components.AtmosphereBackground
import com.anibox.mobile.ui.components.BottomNavBar
import com.anibox.mobile.ui.components.ConfirmDialogHostOverlay
import com.anibox.mobile.ui.components.ConfirmDialogHostState
import com.anibox.mobile.ui.components.ConnectionSwitchDialog
import com.anibox.mobile.ui.components.LiquidConfirmDialog
import com.anibox.mobile.ui.components.LocalConfirmDialogHost
import com.anibox.mobile.ui.components.LocalModeTransitionController
import com.anibox.mobile.ui.components.MainTab
import com.anibox.mobile.ui.components.ModeTransitionHost
import com.anibox.mobile.ui.navigation.TabletTopCapsule
import com.anibox.mobile.ui.novel.ArchiveNovel
import com.anibox.mobile.ui.novel.NovelDetailScreen
import com.anibox.mobile.ui.novel.NovelDiscoverScreen
import com.anibox.mobile.ui.novel.NovelReaderScreen
import com.anibox.mobile.ui.novel.NovelShelfScreen
import com.anibox.mobile.ui.novel.NovelVolume
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.detail.DetailScreen
import com.anibox.mobile.ui.home.HomeScreen
import com.anibox.mobile.ui.iptv.IptvLivePlayerScreen
import com.anibox.mobile.ui.iptv.IptvPlayContext
import com.anibox.mobile.ui.iptv.IptvRepository
import com.anibox.mobile.ui.duanju.DuanjuRepository
import com.anibox.mobile.ui.library.LibraryDetailScreen
import com.anibox.mobile.ui.library.LibraryScreen
import com.anibox.mobile.ui.person.PersonScreen
import com.anibox.mobile.ui.player.FullPlayerScreen
import com.anibox.mobile.tvbox.OnlinePlayContext
import com.anibox.mobile.ui.profile.MobileReleaseResult
import com.anibox.mobile.ui.profile.MobileUpdateChecker
import com.anibox.mobile.ui.profile.MobileUpdatePromptDialog
import com.anibox.mobile.ui.profile.NasServiceStore
import com.anibox.mobile.ui.profile.PlaybackCrashRecovery
import com.anibox.mobile.ui.profile.PlayerCrashGuard
import com.anibox.mobile.ui.profile.PlayerPrefConfig
import com.anibox.mobile.ui.profile.PlayerPrefStore
import com.anibox.mobile.ui.profile.ProfileScreen
import com.anibox.mobile.ui.profile.UiPerformanceMode
import com.anibox.mobile.ui.profile.UiPerformancePrefStore
import com.anibox.mobile.ui.profile.UiPerformanceSampler
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.ThemeMode
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun findAncestorLibrary(route: AppRoute): AppRoute.Library? {
    var cur: AppRoute? = route
    repeat(16) {
        when (val node = cur) {
            is AppRoute.Library -> return node
            is AppRoute.Detail -> cur = node.backTo
            is AppRoute.Person -> cur = node.backTo
            is AppRoute.Player -> cur = node.backTo
            else -> return null
        }
    }
    return null
}

private fun routeDepth(route: AppRoute): Int {
    var depth = 0
    var cur: AppRoute? = route
    repeat(16) {
        when (val node = cur) {
            is AppRoute.Detail -> {
                depth++
                cur = node.backTo
            }
            is AppRoute.Person -> {
                depth++
                cur = node.backTo
            }
            is AppRoute.Library -> {
                depth++
                return depth
            }
            else -> return depth
        }
    }
    return depth
}

private sealed interface AppRoute {
    data object Main : AppRoute
    data class Library(
        val guid: String,
        val name: String,
        val initialFolder: FnMediaItem? = null,
    ) : AppRoute
    data class Detail(
        val itemGuid: String,
        val seedItem: FnMediaItem? = null,
        val backTo: AppRoute = Main,
    ) : AppRoute
    data class Person(
        val id: Int,
        val name: String,
        val profileUrl: String? = null,
        val backTo: AppRoute = Main,
    ) : AppRoute
    data class Player(
        val targetGuid: String?,
        val episodes: List<FnEpisode> = emptyList(),
        val preferredMediaGuid: String? = null,
        val fromStart: Boolean = false,
        val directRequest: PlaybackRequest? = null,
        val onlinePlayContext: OnlinePlayContext? = null,
        val iptvPlayContext: IptvPlayContext? = null,
        val returnToDiagnosticsLab: Boolean = false,
        val backTo: AppRoute = Main,
        val launchId: Long = System.nanoTime(),
    ) : AppRoute
    data class NovelDetail(
        val book: ArchiveNovel,
        val backTo: AppRoute = Main,
    ) : AppRoute
    data class NovelReader(
        val book: ArchiveNovel,
        val volumes: List<NovelVolume>,
        val chapterIndex: Int,
        val backTo: AppRoute,
    ) : AppRoute
    data object Login : AppRoute
}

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

    fun applyPlayerPrefs(next: PlayerPrefConfig) {
        playerPrefs = next
        prefStore.save(next)
        controller.applyShader(next.defaultShader)
        controller.setPreferredEngineMode(next.engineMode)
        controller.setHwdec(next.effectiveMpvHwdec)
        controller.setSubtitleScale(next.subtitleScale)
    }

    LaunchedEffect(Unit) {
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
    val useTabletTopCapsule = layout.isTablet
    var lastLibraryRoute by remember { mutableStateOf<AppRoute.Library?>(null) }
    var lastOverlayRoute by remember { mutableStateOf<AppRoute?>(null) }
    var lastPlayerRoute by remember { mutableStateOf<AppRoute.Player?>(null) }

    val launchDuanjuPlay: (com.anibox.mobile.ui.duanju.DuanjuPlaySession) -> Unit = { djSess ->
        val ep = djSess.episodes.getOrNull(djSess.initialIndex) ?: djSess.episodes.firstOrNull()
        if (ep != null) {
            val safeIdx = djSess.initialIndex.coerceIn(0, djSess.episodes.lastIndex)
            val djRepo = DuanjuRepository(context)
            val dummySource = TvboxVodSource(
                id = "nas_hongguo",
                name = "红果短剧",
                kind = TvboxSourceKind.ANI_JSON_API,
                api = "",
            )
            val sid = djSess.seriesId.trim()
            val danmakuUrls = djSess.episodes.map { e ->
                val vid = e.vid.trim()
                if (sid.isNotEmpty() && vid.isNotEmpty() && sid.all { it.isDigit() } && vid.all { it.isDigit() }) {
                    val durSec = when {
                        e.duration > 36_000 -> e.duration / 1000
                        e.duration > 0 -> e.duration
                        else -> 0
                    }
                    if (durSec > 0) {
                        "https://hongguoduanju.com/player/$sid/$vid?id=hongguo:v1:$sid:$vid:$durSec"
                    } else {
                        "https://hongguoduanju.com/player/$sid/$vid"
                    }
                } else {
                    ""
                }
            }
            val onlineCtx = OnlinePlayContext(
                workTitle = djSess.seriesTitle,
                source = dummySource,
                roadName = "NAS 红果",
                episodes = djSess.episodes.map { e ->
                    TvboxEpisode(name = e.title, url = e.streamUrl)
                },
                currentIndex = safeIdx,
                directStreamMode = true,
                preferDirectEngine = true,
                danmakuDirectUrls = danmakuUrls,
                onPrewarmNext = { nextIdx ->
                    val nextVid = djSess.episodes.getOrNull(nextIdx)?.vid
                    if (!nextVid.isNullOrBlank()) {
                        CoroutineScope(Dispatchers.IO).launch {
                            djRepo.prewarmVid(nextVid)
                        }
                    }
                },
                onEpisodeSwitched = { switchedIdx ->
                    val title = djSess.episodes.getOrNull(switchedIdx)?.title.orEmpty()
                    djRepo.updateRecentEpisode(djSess.seriesId, switchedIdx, title)
                },
                onProgressUpdate = { epIdx, posSec, durSec ->
                    val title = djSess.episodes.getOrNull(epIdx)?.title.orEmpty()
                    djRepo.updateRecentProgress(djSess.seriesId, epIdx, title, posSec, durSec)
                },
            )
            val req = PlaybackRequest(
                url = ep.streamUrl,
                title = "${djSess.seriesTitle} ${ep.title}",
                startPositionSec = djSess.startPositionSec,
                initialShader = ShaderPreset.OFF,
                preferDirectEngine = true,
            )
            route = AppRoute.Player(
                targetGuid = null,
                directRequest = req,
                onlinePlayContext = onlineCtx,
                backTo = AppRoute.Main,
            )
        }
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

    // 单一事实源：按当前页面背景明暗统一控制顶部状态栏与底部导航栏图标反色
    // - 首页(全出血 Hero 大海报)、详情页(深色剧照横幅)、播放器 -> 始终白色状态栏图标(lightStatusBars = false)
    // - 发现页 / 我的页 / 媒体库 / 登录页 -> 浅色主题深色图标(!isDark)，深色主题白色图标
    val useDarkStatusBarIcons = when {
        r is AppRoute.Detail -> false
        r is AppRoute.Person -> false
        r is AppRoute.Player -> false
        r is AppRoute.Main && currentTab == MainTab.HOME -> false
        else -> !isDark
    }
    val useDarkNavBarIcons = when {
        r is AppRoute.Player -> false
        else -> !isDark
    }
    LaunchedEffect(useDarkStatusBarIcons, useDarkNavBarIcons) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        val decor = window.decorView
        val controller = WindowCompat.getInsetsController(window, decor)
        controller.isAppearanceLightStatusBars = useDarkStatusBarIcons
        controller.isAppearanceLightNavigationBars = useDarkNavBarIcons
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            var flags = decor.systemUiVisibility
            flags = if (useDarkStatusBarIcons) {
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            } else {
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            }
            decor.systemUiVisibility = flags
        }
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

    // Glasmio iOS 27 导航视差：被二级页覆盖时，底层主页向左平滑位移 30%（关闭界面动效或流畅优先时直接置 0）
    val isCoveredBySubRoute = r is AppRoute.Library || r is AppRoute.Detail || r is AppRoute.Person ||
        r is AppRoute.Login || r is AppRoute.NovelDetail || r is AppRoute.NovelReader ||
        (r is AppRoute.Player && r.backTo !is AppRoute.Main)
    val mainParallaxFraction by animateFloatAsState(
        targetValue = if (isCoveredBySubRoute && uiPerfConfig.motionEnabled) -GlasmioMotion.NavigationParallax else 0f,
        animationSpec = GlasmioMotion.navFloatSpec(),
        label = "mainParallax",
    )

    val deviceShellConfig by DeviceShellPrefStore.state.collectAsState()
    val isNovelMode = deviceShellConfig.contentMode == AppContentMode.NOVEL
    LaunchedEffect(Unit) {
        DeviceShellPrefStore.ensureLoaded(context)
    }

    // 仅在底层主界面真正需要实时模糊（底部液态玻璃导航栏可见 / 更新弹窗 / 磨砂确认弹窗打开）且未选「流畅优先」时才录制 backdropLayer
    val hideMainNav = (session == null && currentTab == MainTab.HOME && !isNovelMode) ||
        (!useTabletTopCapsule && currentTab == MainTab.PROFILE && profileSubPageOpen)
    val allowBackdropBlur = when (uiPerfConfig.mode) {
        UiPerformanceMode.SMOOTH -> false
        UiPerformanceMode.QUALITY -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        UiPerformanceMode.AUTO -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    }
    val shouldRecordBackdrop = allowBackdropBlur && (
        (!isCoveredBySubRoute && r !is AppRoute.Player && !hideMainNav && !useTabletTopCapsule) ||
            (pendingUpdatePrompt != null && r !is AppRoute.Player) ||
            ((showExitAppConfirm || confirmDialogHost.activeRequest != null || showConnectionDialog) && r !is AppRoute.Player)
        )

    // Main 常驻保活在底层，Detail / Library / Login 以 iOS 27 临界阻尼滑入覆盖，返回 0ms 秒回原画面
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
        AtmosphereBackground(
            modifier = Modifier.graphicsLayer {
                translationX = size.width * mainParallaxFraction
            },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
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
                            }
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
                                    if (playerPrefs.hwdecMode == com.anibox.mobile.ui.profile.HwdecMode.SOFTWARE) {
                                        com.anibox.mobile.ui.profile.HwdecMode.MEDIACODEC_COPY
                                    } else {
                                        playerPrefs.hwdecMode
                                    }
                                } else {
                                    com.anibox.mobile.ui.profile.HwdecMode.SOFTWARE
                                }
                                applyPlayerPrefs(playerPrefs.copy(hwdecEnabled = enabled, hwdecMode = nextMode))
                            },
                            onStartHomePerfSample = {
                                currentTab = MainTab.HOME
                            },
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
                // iPadOS / Apple TV+ 风格平板顶部唯一居中悬浮玻璃胶囊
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

                if (useTabletTopCapsule && !hideMainNav) {
                    TabletTopCapsule(
                        activeTab = currentTab,
                        isDark = isDark,
                        onHeroBackdrop = currentTab == MainTab.HOME,
                        onSelectTab = selectOrRefreshTab,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }

                // 手机端：底部悬浮液态玻璃胶囊（平板模式下由上方居中悬浮玻璃胶囊替代）
                AnimatedVisibility(
                    visible = !hideMainNav && !useTabletTopCapsule,
                    enter = GlasmioMotion.bottomBarEnter(),
                    exit = GlasmioMotion.bottomBarExit(),
                    modifier = Modifier.align(Alignment.BottomCenter),
                ) {
                    BottomNavBar(
                        currentTab = currentTab,
                        collapsed = tabCollapsed,
                        novelMode = isNovelMode,
                        onToggleMode = { origin ->
                            modeTransitionController?.switchMode(origin)
                        },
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

        val activeLibraryRoute: AppRoute.Library? = remember(r) {
            findAncestorLibrary(r)
        }

        // 媒体库在进入作品详情页、演员页或播放器期间保持存活，返回时 0ms 原位恢复滚动位置与已加载分页
        AnimatedVisibility(
            visible = activeLibraryRoute != null && session != null,
            enter = GlasmioMotion.pushEnter(),
            exit = GlasmioMotion.popExit(),
        ) {
            val libRoute = activeLibraryRoute ?: lastLibraryRoute
            if (libRoute != null && session != null) {
                AtmosphereBackground {
                    LibraryDetailScreen(
                        libraryGuid = libRoute.guid,
                        libraryName = libRoute.name,
                        session = session,
                        repository = mediaRepository,
                        initialFolder = libRoute.initialFolder,
                        isActive = r is AppRoute.Library,
                        onBack = { route = AppRoute.Main },
                        onOpenDetail = { itemGuid ->
                            route = AppRoute.Detail(itemGuid = itemGuid, backTo = libRoute)
                        },
                        onOpenPlayer = { itemGuid ->
                            route = AppRoute.Player(targetGuid = itemGuid, backTo = libRoute)
                        },
                    )
                }
            }
        }

        // 详情页与演职人员页共享覆盖层，支持 Detail -> Person -> Detail 任意深度切换与精准返回
        val activeOverlayRoute: AppRoute? = when {
            r is AppRoute.Detail || r is AppRoute.Person -> r
            r is AppRoute.Player && (r.backTo is AppRoute.Detail || r.backTo is AppRoute.Person) -> r.backTo
            else -> null
        }

        AnimatedVisibility(
            visible = activeOverlayRoute != null && session != null,
            enter = GlasmioMotion.pushEnter(),
            exit = GlasmioMotion.popExit(),
        ) {
            val overlayRoute = activeOverlayRoute ?: lastOverlayRoute
            if (overlayRoute != null && session != null) {
                AnimatedContent(
                    targetState = overlayRoute,
                    transitionSpec = {
                        val pushing = routeDepth(targetState) >= routeDepth(initialState)
                        GlasmioMotion.levelTransition(forward = pushing)
                    },
                    label = "detailPersonOverlay",
                ) { currentOverlay ->
                    AtmosphereBackground {
                        when (currentOverlay) {
                            is AppRoute.Detail -> DetailScreen(
                                itemGuid = currentOverlay.itemGuid,
                                session = session,
                                repository = mediaRepository,
                                seedItem = currentOverlay.seedItem,
                                refreshSignal = detailRefreshSignal,
                                onBack = { route = currentOverlay.backTo },
                                onPlayGuid = { playGuid, epList, mediaGuid ->
                                    route = AppRoute.Player(
                                        targetGuid = playGuid,
                                        episodes = epList,
                                        preferredMediaGuid = mediaGuid,
                                        backTo = currentOverlay,
                                    )
                                },
                                onPlayDirect = { req, onlineCtx ->
                                    route = AppRoute.Player(
                                        targetGuid = null,
                                        directRequest = req,
                                        onlinePlayContext = onlineCtx,
                                        backTo = currentOverlay,
                                    )
                                },
                                onOpenPerson = { member ->
                                    route = AppRoute.Person(
                                        id = member.id,
                                        name = member.name,
                                        profileUrl = member.profileUrl,
                                        backTo = currentOverlay,
                                    )
                                },
                            )

                            is AppRoute.Person -> PersonScreen(
                                personId = currentOverlay.id,
                                personName = currentOverlay.name,
                                initialProfileUrl = currentOverlay.profileUrl,
                                session = session,
                                repository = mediaRepository,
                                onBack = { route = currentOverlay.backTo },
                                onOpenLibraryItem = { itemGuid ->
                                    route = AppRoute.Detail(
                                        itemGuid = itemGuid,
                                        backTo = currentOverlay,
                                    )
                                },
                                onOpenDiscoverItem = { seed ->
                                    route = AppRoute.Detail(
                                        itemGuid = seed.guid,
                                        seedItem = seed,
                                        backTo = currentOverlay,
                                    )
                                },
                            )

                            else -> Unit
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = r is AppRoute.Login || ((r is AppRoute.Library || r is AppRoute.Detail || r is AppRoute.Person) && session == null),
            enter = GlasmioMotion.pushEnter(),
            exit = GlasmioMotion.popExit(),
        ) {
            LoginScreen(
                apiClient = apiClient,
                initialSession = session,
                onLoginSuccess = { newSession ->
                    onSaveSession(newSession)
                    route = AppRoute.Main
                },
                onSkipToPlayer = { route = AppRoute.Main },
            )
        }

        // 播放器作为最顶层覆盖层：全程保活底层主页 / 媒体库 / 详情页，起播淡入放大、返回平滑淡出 0ms 瞬回原位
        AnimatedVisibility(
            visible = r is AppRoute.Player,
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) +
                androidx.compose.animation.scaleIn(
                    animationSpec = androidx.compose.animation.core.tween(240),
                    initialScale = 0.96f,
                ),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(180)),
        ) {
            val playerRoute = (r as? AppRoute.Player) ?: lastPlayerRoute
            if (playerRoute != null) {
                key(playerRoute.launchId) {
                    val iptvCtx = playerRoute.iptvPlayContext
                    if (iptvCtx != null) {
                        IptvLivePlayerScreen(
                            controller = controller,
                            iptvContext = iptvCtx,
                            isInPipMode = isInPipMode,
                            onBack = {
                                route = playerRoute.backTo
                            },
                        )
                    } else {
                        FullPlayerScreen(
                            controller = controller,
                            session = session,
                            repository = mediaRepository,
                            initialGuid = playerRoute.targetGuid,
                            initialEpisodes = playerRoute.episodes,
                            preferredMediaGuid = playerRoute.preferredMediaGuid,
                            fromStart = playerRoute.fromStart,
                            directRequest = playerRoute.directRequest,
                            onlinePlayContext = playerRoute.onlinePlayContext,
                            defaultShader = playerPrefs.defaultShader,
                            autoAnimeShaderEnabled = playerPrefs.autoAnimeShaderEnabled,
                            isInPipMode = isInPipMode,
                            onSubtitleScaleChanged = { scale ->
                                val next = playerPrefs.copy(subtitleScale = scale)
                                playerPrefs = next
                                prefStore.save(next)
                            },
                            onProgressReported = {
                                homeRefreshSignal++
                                detailRefreshSignal++
                            },
                            onBack = {
                                if (playerRoute.returnToDiagnosticsLab) {
                                    reopenDiagnosticsLab = true
                                }
                                route = playerRoute.backTo
                                homeRefreshSignal++
                                if (playerRoute.backTo is AppRoute.Detail) {
                                    detailRefreshSignal++
                                }
                            },
                        )
                    }
                }
            }
        }

        // 轻小说详情页覆盖层
        val novelDetailRoute = (r as? AppRoute.NovelDetail)
            ?: (r as? AppRoute.NovelReader)?.backTo as? AppRoute.NovelDetail
        AnimatedVisibility(
            visible = novelDetailRoute != null,
            enter = GlasmioMotion.pushEnter(),
            exit = GlasmioMotion.popExit(),
        ) {
            if (novelDetailRoute != null) {
                BackHandler(enabled = r is AppRoute.NovelDetail) {
                    route = novelDetailRoute.backTo
                }
                AtmosphereBackground {
                    NovelDetailScreen(
                        initialBook = novelDetailRoute.book,
                        onBack = { route = novelDetailRoute.backTo },
                        onStartRead = { book, volumes, chapterIndex ->
                            route = AppRoute.NovelReader(
                                book = book,
                                volumes = volumes,
                                chapterIndex = chapterIndex,
                                backTo = novelDetailRoute,
                            )
                        },
                    )
                }
            }
        }

        // 轻小说沉浸式阅读器覆盖层
        val novelReaderRoute = r as? AppRoute.NovelReader
        AnimatedVisibility(
            visible = novelReaderRoute != null,
            enter = GlasmioMotion.pushEnter(),
            exit = GlasmioMotion.popExit(),
        ) {
            if (novelReaderRoute != null) {
                BackHandler(enabled = true) {
                    route = novelReaderRoute.backTo
                }
                NovelReaderScreen(
                    book = novelReaderRoute.book,
                    volumes = novelReaderRoute.volumes,
                    initialChapterIndex = novelReaderRoute.chapterIndex,
                    onBack = { route = novelReaderRoute.backTo },
                )
            }
        }

        var lastUpdatePrompt by remember { mutableStateOf<MobileReleaseResult?>(null) }
        val activeUpdatePrompt = pendingUpdatePrompt
        if (activeUpdatePrompt != null) {
            lastUpdatePrompt = activeUpdatePrompt
        }
        AnimatedVisibility(
            visible = activeUpdatePrompt != null && r !is AppRoute.Player,
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) +
                androidx.compose.animation.scaleIn(
                    animationSpec = androidx.compose.animation.core.spring(
                        dampingRatio = 0.82f,
                        stiffness = 420f,
                    ),
                    initialScale = 0.92f,
                ),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(170)) +
                androidx.compose.animation.scaleOut(
                    animationSpec = androidx.compose.animation.core.tween(170),
                    targetScale = 0.95f,
                ),
        ) {
            val promptRelease = activeUpdatePrompt ?: lastUpdatePrompt
            if (promptRelease != null) {
                MobileUpdatePromptDialog(
                    release = promptRelease,
                    backdropLayer = backdropLayer,
                    backdropOriginInRoot = contentOriginInRoot,
                    onIgnoreVersion = { ver ->
                        MobileUpdateChecker.ignoreVersion(context, ver)
                    },
                    onDismiss = {
                        pendingUpdatePrompt = null
                    },
                )
            }
        }

        ConfirmDialogHostOverlay(
            hostState = confirmDialogHost,
            backdropLayer = if (shouldRecordBackdrop) backdropLayer else null,
            backdropOriginInRoot = contentOriginInRoot,
        )

        if (showConnectionDialog && session != null) {
            ConnectionSwitchDialog(
                state = connState,
                session = session,
                backdropLayer = if (shouldRecordBackdrop) backdropLayer else null,
                backdropOriginInRoot = contentOriginInRoot,
                onSaveAndSwitch = { lan, wan, mode ->
                    dismissedConnKey = null
                    connectionManager?.updateRoutes(lan, wan, mode)
                },
                onQuickSwitchAlternate = {
                    dismissedConnKey = null
                    connectionManager?.switchToAlternate()
                },
                onRelogin = {
                    dismissedConnKey = activeConnAlertKey
                    route = AppRoute.Login
                },
                onDismiss = {
                    dismissedConnKey = activeConnAlertKey
                },
            )
        }

        if (perfSamplerState.running && r !is AppRoute.Player) {
            val p = AniBoxColors.palette
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 60.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(p.primary)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "正在采样首页流畅度  剩余 ${perfSamplerState.remainingSec}s",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = p.primaryOn,
                )
            }
        }

        crashRecoveryAlert?.let { recovery ->
            LiquidConfirmDialog(
                title = recovery.title,
                message = recovery.message,
                confirmText = "知道了",
                cancelText = "查看诊断",
                onConfirm = { crashRecoveryAlert = null },
                onDismiss = {
                    crashRecoveryAlert = null
                    currentTab = MainTab.PROFILE
                    reopenDiagnosticsLab = true
                },
            )
        }

        if (showExitAppConfirm) {
            LiquidConfirmDialog(
                title = "退出 AniBox",
                message = "确定要退出当前应用吗？",
                confirmText = "退出",
                cancelText = "取消",
                destructive = true,
                onConfirm = {
                    showExitAppConfirm = false
                    (context as? Activity)?.finish()
                },
                onDismiss = {
                    showExitAppConfirm = false
                },
            )
        }

        AniBoxToastHost(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(99f),
        )
    }
    }
    }
}
