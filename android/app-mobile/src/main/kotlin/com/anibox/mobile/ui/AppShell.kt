package com.anibox.mobile.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.auth.LoginScreen
import com.anibox.mobile.ui.components.AtmosphereBackground
import com.anibox.mobile.ui.components.BottomNavBar
import com.anibox.mobile.ui.components.MainTab
import com.anibox.mobile.ui.detail.DetailScreen
import com.anibox.mobile.ui.home.HomeScreen
import com.anibox.mobile.ui.library.LibraryDetailScreen
import com.anibox.mobile.ui.library.LibraryScreen
import com.anibox.mobile.ui.player.FullPlayerScreen
import com.anibox.mobile.ui.profile.PlayerPrefStore
import com.anibox.mobile.ui.profile.ProfileScreen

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
    data class Player(
        val targetGuid: String?,
        val episodes: List<FnEpisode> = emptyList(),
        val directRequest: PlaybackRequest? = null,
        val returnToDiagnosticsLab: Boolean = false,
        val backTo: AppRoute = Main,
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
    onToggleTheme: () -> Unit,
    onSaveSession: (FnSession) -> Unit,
    onClearSession: () -> Unit,
) {
    val context = LocalContext.current
    val prefStore = remember(context) { PlayerPrefStore(context) }
    var playerPrefs by remember { mutableStateOf(prefStore.load()) }

    LaunchedEffect(Unit) {
        controller.applyShader(playerPrefs.defaultShader)
        controller.setHwdec(if (playerPrefs.hwdecEnabled) "mediacodec-copy" else "no")
    }

    var route by remember { mutableStateOf<AppRoute>(AppRoute.Main) }
    var currentTab by remember { mutableStateOf(MainTab.HOME) }
    var tabCollapsed by remember { mutableStateOf(false) }
    var scrollToTopSignal by remember { mutableIntStateOf(0) }
    var homeRefreshSignal by remember { mutableIntStateOf(0) }
    var reopenDiagnosticsLab by remember { mutableStateOf(false) }
    var profileSubPageOpen by remember { mutableStateOf(false) }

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

    val r = route
    if (r is AppRoute.Login) {
        LoginScreen(
            apiClient = apiClient,
            initialSession = session,
            onLoginSuccess = { newSession ->
                onSaveSession(newSession)
                route = AppRoute.Main
            },
            onSkipToPlayer = { route = AppRoute.Main },
        )
        return
    }

    if (r is AppRoute.Player) {
        FullPlayerScreen(
            controller = controller,
            session = session,
            repository = mediaRepository,
            initialGuid = r.targetGuid,
            initialEpisodes = r.episodes,
            directRequest = r.directRequest,
            onProgressReported = { homeRefreshSignal++ },
            onBack = {
                if (r.returnToDiagnosticsLab) {
                    reopenDiagnosticsLab = true
                }
                route = r.backTo
                homeRefreshSignal++
            },
        )
        return
    }

    // Main 常驻保活在底层，Detail / Library 覆盖在上方，返回时 0ms 秒回原画面与滚动位置，绝不闪空
    Box(modifier = Modifier.fillMaxSize()) {
        val backdropLayer = rememberGraphicsLayer()
        var contentOriginInRoot by remember { mutableStateOf(Offset.Zero) }
        AtmosphereBackground {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(tabScrollConnection),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onGloballyPositioned { contentOriginInRoot = it.positionInRoot() }
                        .drawWithContent {
                            backdropLayer.record {
                                this@drawWithContent.drawContent()
                            }
                            drawLayer(backdropLayer)
                        },
                ) {
                    when (currentTab) {
                        MainTab.HOME -> HomeScreen(
                            session = session,
                            repository = mediaRepository,
                            isDark = isDark,
                            scrollToTopSignal = scrollToTopSignal,
                            refreshSignal = homeRefreshSignal,
                            onToggleTheme = onToggleTheme,
                            onOpenPlayer = { guid ->
                                route = AppRoute.Player(targetGuid = guid, backTo = AppRoute.Main)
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

                        MainTab.DISCOVER -> LibraryScreen(
                            session = session,
                            repository = mediaRepository,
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
                        )

                        MainTab.PROFILE -> ProfileScreen(
                            session = session,
                            repository = mediaRepository,
                            isDark = isDark,
                            defaultShader = playerPrefs.defaultShader,
                            hwdecEnabled = playerPrefs.hwdecEnabled,
                            onToggleTheme = onToggleTheme,
                            onSelectShader = { preset ->
                                val next = playerPrefs.copy(defaultShader = preset)
                                playerPrefs = next
                                prefStore.save(next)
                                controller.applyShader(preset)
                            },
                            onToggleHwdec = { enabled ->
                                val next = playerPrefs.copy(hwdecEnabled = enabled)
                                playerPrefs = next
                                prefStore.save(next)
                                controller.setHwdec(if (enabled) "mediacodec-copy" else "no")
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
                            onOpenDetail = { itemGuid ->
                                route = AppRoute.Detail(itemGuid = itemGuid, backTo = AppRoute.Main)
                            },
                            onSubPageOpenChange = { profileSubPageOpen = it },
                        )
                    }
                }
                // 未登录且处于首页引导页、或「我的」已进入全屏二级设置页时隐藏底部导航胶囊
                val hideBottomNav = (session == null && currentTab == MainTab.HOME) ||
                    (currentTab == MainTab.PROFILE && profileSubPageOpen)
                if (!hideBottomNav) {
                    BottomNavBar(
                        currentTab = currentTab,
                        collapsed = tabCollapsed,
                        backdropLayer = backdropLayer,
                        backdropOriginInRoot = contentOriginInRoot,
                        onExpand = {
                            tabCollapsed = false
                            scrollToTopSignal++
                        },
                        onSelect = {
                            currentTab = it
                            tabCollapsed = false
                        },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }

        if (r is AppRoute.Library) {
            if (session == null) {
                route = AppRoute.Login
            } else {
                AtmosphereBackground {
                    LibraryDetailScreen(
                        libraryGuid = r.guid,
                        libraryName = r.name,
                        session = session,
                        repository = mediaRepository,
                        initialFolder = r.initialFolder,
                        onBack = { route = AppRoute.Main },
                        onOpenDetail = { itemGuid ->
                            route = AppRoute.Detail(itemGuid = itemGuid, backTo = r)
                        },
                        onOpenPlayer = { itemGuid ->
                            route = AppRoute.Player(targetGuid = itemGuid, backTo = r)
                        },
                    )
                }
            }
        }

        if (r is AppRoute.Detail) {
            if (session == null) {
                route = AppRoute.Login
            } else {
                AtmosphereBackground {
                    DetailScreen(
                        itemGuid = r.itemGuid,
                        session = session,
                        repository = mediaRepository,
                        seedItem = r.seedItem,
                        onBack = { route = r.backTo },
                        onPlayGuid = { playGuid, epList ->
                            route = AppRoute.Player(targetGuid = playGuid, episodes = epList, backTo = r)
                        },
                    )
                }
            }
        }
    }
}
