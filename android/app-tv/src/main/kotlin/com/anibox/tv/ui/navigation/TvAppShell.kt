package com.anibox.tv.ui.navigation

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.app.TvImageCache
import com.anibox.tv.data.TvLanPushEvent
import com.anibox.tv.data.TvPerformanceMode
import com.anibox.tv.ui.components.LocalTvLitePerformance
import com.anibox.tv.ui.components.TvMainTab
import com.anibox.tv.ui.components.TvOverlayToastHost
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.TvTopNavBar
import com.anibox.tv.ui.detail.TvDetailScreen
import com.anibox.tv.ui.discover.TvDiscoverScreen
import com.anibox.tv.ui.home.TvHomeScreen
import com.anibox.tv.ui.iptv.TvIptvScreen
import com.anibox.tv.ui.iptv.TvLivePlayerScreen
import com.anibox.tv.ui.library.TvLibraryScreen
import com.anibox.tv.ui.login.TvLoginScreen
import com.anibox.tv.ui.player.TvPlayerScreen
import com.anibox.tv.ui.profile.TvProfileScreen
import com.anibox.tv.ui.profile.TvProfileSection
import com.anibox.tv.ui.search.TvSearchScreen
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.TvThemeTokens
import com.anibox.tv.ui.theme.rememberReducedMotion
import kotlinx.coroutines.launch

/**
 * AniBox TV 全站主外壳：
 * - 统一管理顶层悬浮导航栏（首页 / 发现 / 直播 / 搜索 / 我的）与二级全屏路由；
 * - 全局监听手机扫码推送的配置同步事件，立即生效并刷新直播源；
 * - 遥控器返回键在二级页精准回退，在主页非首页时回到首页，首页二次返回确认退出。
 */
@Composable
fun TvAppShell(
    session: FnSession?,
    onSaveSession: (FnSession) -> Unit,
    onClearSession: () -> Unit,
) {
    val context = LocalContext.current
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()

    var currentTab by remember { mutableStateOf(TvMainTab.HOME) }
    var profileInitialSection by remember { mutableStateOf(TvProfileSection.ACCOUNT) }
    var route by remember { mutableStateOf<TvRoute>(TvRoute.Main) }
    var homeRefreshTick by remember { mutableIntStateOf(0) }
    var lastExitBackMs by remember { mutableLongStateOf(0L) }

    val topNavFocus = remember { FocusRequester() }
    val contentFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val playerPrefs by container.prefStore.playerPrefs.collectAsState()
    val isLitePerf = playerPrefs.performanceMode == TvPerformanceMode.LITE

    LaunchedEffect(isLitePerf) {
        TvImageCache.setLiteMode(isLitePerf)
    }

    // 全局监听手机扫码推送配置（M3U / NAS / 弹幕源），立刻落盘并异步同步直播频道
    LaunchedEffect(Unit) {
        container.lanPushServer.events.collect { ev ->
            if (ev is TvLanPushEvent.ConfigPush) {
                container.prefStore.updateNasIptvPrefs { cur ->
                    cur.copy(
                        nasBaseUrl = ev.nasBaseUrl.ifBlank { cur.nasBaseUrl },
                        nasAuthCode = ev.nasAuthCode.ifBlank { cur.nasAuthCode },
                        customM3uUrl = ev.customM3uUrl.ifBlank { cur.customM3uUrl },
                    )
                }
                if (ev.customDanmuUrl.isNotBlank()) {
                    container.prefStore.updateDanmakuPrefs { it.copy(customApiUrl = ev.customDanmuUrl) }
                }
                TvToastBus.show("已收到手机同步配置，正在拉取直播频道")
                val latest = container.prefStore.nasIptvPrefs.value
                scope.launch {
                    container.iptvRepository.sync(latest, force = true)
                        .onSuccess { count ->
                            if (count > 0) {
                                TvToastBus.show("已同步 $count 个直播频道")
                            }
                        }
                        .onFailure { err ->
                            TvToastBus.show(err.message.orEmpty().ifBlank { "拉取直播频道失败" })
                        }
                }
            }
        }
    }

    // 首次进入或切回主页时把默认焦点交给内容舞台
    LaunchedEffect(route, currentTab) {
        if (route is TvRoute.Main) {
            runCatching { contentFocus.requestFocus() }
        }
    }

    fun openDiscoverTmdb(item: DiscoverMediaItem) {
        val seed = FnMediaItem(
            guid = "discover-tmdb-${item.mediaType}-${item.tmdbId}",
            title = item.title,
            type = if (item.mediaType == "movie") "Movie" else "TV",
            posterPath = item.posterUrl,
            backdropPath = item.backdropUrl ?: item.posterUrl,
            overview = item.overview,
            voteAverage = item.voteAverage,
            releaseYear = item.year,
            tmdbId = item.tmdbId,
        )
        route = TvRoute.Detail(
            itemGuid = seed.guid,
            seedItem = seed,
            discoverOnly = true,
            backTo = route,
        )
    }

    fun openDiscoverBgm(bgm: BgmCalendarItem) {
        val seed = FnMediaItem(
            guid = "discover-bgm-${bgm.id}",
            title = bgm.displayTitle,
            type = "TV",
            posterPath = bgm.imageUrl,
            backdropPath = bgm.imageUrl,
            voteAverage = bgm.score,
            releaseYear = bgm.airDate.take(4),
            isAnimeHint = true,
        )
        route = TvRoute.Detail(
            itemGuid = seed.guid,
            seedItem = seed,
            discoverOnly = true,
            backTo = route,
        )
    }

    if (route is TvRoute.Main) {
        BackHandler {
            if (currentTab != TvMainTab.HOME) {
                currentTab = TvMainTab.HOME
                runCatching { topNavFocus.requestFocus() }
            } else {
                val now = System.currentTimeMillis()
                if (now - lastExitBackMs < 2000L) {
                    (context as? Activity)?.finish()
                } else {
                    lastExitBackMs = now
                    TvToastBus.show("再按一次返回键退出 AniBox TV")
                }
            }
        }
    }

    CompositionLocalProvider(LocalTvLitePerformance provides isLitePerf) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas),
    ) {
        when (val activeRoute = route) {
            TvRoute.Main -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    AnimatedContent(
                        targetState = currentTab,
                        transitionSpec = { TvMotion.pageTransition(reduced) },
                        label = "tv_main_tab",
                    ) { tab ->
                        when (tab) {
                            TvMainTab.HOME -> TvHomeScreen(
                                session = session,
                                refreshSignal = homeRefreshTick,
                                contentFocusRequester = contentFocus,
                                onOpenLogin = { route = TvRoute.Login(backTo = TvRoute.Main) },
                                onJumpDiscover = { currentTab = TvMainTab.DISCOVER },
                                onJumpIptv = { currentTab = TvMainTab.IPTV },
                                onPlayMedia = { item ->
                                    if (session == null) {
                                        route = TvRoute.Login(backTo = TvRoute.Main)
                                    } else {
                                        route = TvRoute.Player(
                                            targetGuid = item.guid,
                                            displayTitle = item.title,
                                            seriesTitle = item.title,
                                            logoUrl = item.logoPath,
                                            fallbackBackdrop = item.backdropPath ?: item.posterPath,
                                            backTo = TvRoute.Main,
                                        )
                                    }
                                },
                                onOpenDetail = { item ->
                                    route = TvRoute.Detail(
                                        itemGuid = item.guid,
                                        seedItem = item,
                                        discoverOnly = false,
                                        backTo = TvRoute.Main,
                                    )
                                },
                                onOpenLibrary = { lib, folder ->
                                    route = TvRoute.Library(library = lib, initialFolder = folder)
                                },
                            )

                            TvMainTab.DISCOVER -> TvDiscoverScreen(
                                session = session,
                                contentFocusRequester = contentFocus,
                                onOpenFnItem = { item ->
                                    route = TvRoute.Detail(
                                        itemGuid = item.guid,
                                        seedItem = item,
                                        discoverOnly = false,
                                        backTo = TvRoute.Main,
                                    )
                                },
                                onOpenDiscoverTmdb = ::openDiscoverTmdb,
                                onOpenDiscoverBgm = ::openDiscoverBgm,
                            )

                            TvMainTab.IPTV -> TvIptvScreen(
                                contentFocusRequester = contentFocus,
                                onOpenLivePlayer = { list, idx ->
                                    route = TvRoute.LivePlayer(
                                        channels = list,
                                        initialIndex = idx,
                                        backTo = TvRoute.Main,
                                    )
                                },
                                onJumpSettings = {
                                    profileInitialSection = TvProfileSection.NAS_IPTV
                                    currentTab = TvMainTab.PROFILE
                                },
                            )

                            TvMainTab.SEARCH -> TvSearchScreen(
                                session = session,
                                contentFocusRequester = contentFocus,
                                onOpenFnItem = { item ->
                                    route = TvRoute.Detail(
                                        itemGuid = item.guid,
                                        seedItem = item,
                                        discoverOnly = false,
                                        backTo = TvRoute.Main,
                                    )
                                },
                                onOpenDiscoverTmdb = ::openDiscoverTmdb,
                            )

                            TvMainTab.PROFILE -> TvProfileScreen(
                                session = session,
                                libraries = container.homeRepository.peek(session)?.data?.libraries.orEmpty(),
                                initialSection = profileInitialSection,
                                contentFocusRequester = contentFocus,
                                onOpenLogin = { route = TvRoute.Login(backTo = TvRoute.Main) },
                                onUpdateSession = onSaveSession,
                                onSignOut = {
                                    onClearSession()
                                    container.homeRepository.clear()
                                    TvToastBus.show("已退出飞牛账号")
                                },
                                onPlayWatchRecord = { guid, title ->
                                    if (session != null) {
                                        route = TvRoute.Player(
                                            targetGuid = guid,
                                            displayTitle = title,
                                            seriesTitle = title,
                                            backTo = TvRoute.Main,
                                        )
                                    } else {
                                        TvToastBus.show("请先连接飞牛服务器")
                                    }
                                },
                            )
                        }
                    }

                    TvTopNavBar(
                        currentTab = currentTab,
                        isLoggedIn = session != null,
                        username = session?.username.orEmpty(),
                        navFocusRequester = topNavFocus,
                        onSelectTab = { next ->
                            if (next == TvMainTab.PROFILE && currentTab != TvMainTab.PROFILE) {
                                profileInitialSection = TvProfileSection.ACCOUNT
                            }
                            currentTab = next
                        },
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }

            is TvRoute.Library -> {
                if (session == null) {
                    route = TvRoute.Main
                } else {
                    TvLibraryScreen(
                        library = activeRoute.library,
                        initialFolder = activeRoute.initialFolder,
                        session = session,
                        onBack = { route = TvRoute.Main },
                        onOpenDetail = { item ->
                            route = TvRoute.Detail(
                                itemGuid = item.guid,
                                seedItem = item,
                                discoverOnly = false,
                                backTo = activeRoute,
                            )
                        },
                        onPlayMedia = { item ->
                            route = TvRoute.Player(
                                targetGuid = item.guid,
                                displayTitle = item.title,
                                seriesTitle = item.title,
                                logoUrl = item.logoPath,
                                fallbackBackdrop = item.backdropPath ?: item.posterPath,
                                backTo = activeRoute,
                            )
                        },
                    )
                }
            }

            is TvRoute.Detail -> {
                TvDetailScreen(
                    itemGuid = activeRoute.itemGuid,
                    seedItem = activeRoute.seedItem,
                    discoverOnly = activeRoute.discoverOnly,
                    session = session,
                    onBack = { route = activeRoute.backTo },
                    onPlay = { targetGuid, displayTitle, seriesTitle, eps, mediaGuid, fromStart, logoUrl, fallbackBackdrop ->
                        route = TvRoute.Player(
                            targetGuid = targetGuid,
                            displayTitle = displayTitle,
                            seriesTitle = seriesTitle,
                            episodes = eps,
                            preferredMediaGuid = mediaGuid,
                            fromStart = fromStart,
                            logoUrl = logoUrl,
                            fallbackBackdrop = fallbackBackdrop,
                            backTo = activeRoute,
                        )
                    },
                )
            }

            is TvRoute.Player -> {
                if (session == null) {
                    route = activeRoute.backTo
                } else {
                    TvPlayerScreen(
                        initialTargetGuid = activeRoute.targetGuid,
                        initialTitle = activeRoute.displayTitle,
                        seriesTitle = activeRoute.seriesTitle,
                        episodes = activeRoute.episodes,
                        preferredMediaGuid = activeRoute.preferredMediaGuid,
                        fromStart = activeRoute.fromStart,
                        logoUrl = activeRoute.logoUrl,
                        fallbackBackdrop = activeRoute.fallbackBackdrop,
                        session = session,
                        onBack = {
                            homeRefreshTick++
                            route = activeRoute.backTo
                        },
                    )
                }
            }

            is TvRoute.LivePlayer -> {
                TvLivePlayerScreen(
                    channels = activeRoute.channels,
                    initialIndex = activeRoute.initialIndex,
                    onBack = { route = activeRoute.backTo },
                )
            }

            is TvRoute.Login -> {
                TvLoginScreen(
                    onBack = { route = activeRoute.backTo },
                    onLoginSuccess = { saved ->
                        onSaveSession(saved)
                        homeRefreshTick++
                        route = TvRoute.Main
                        currentTab = TvMainTab.HOME
                    },
                )
            }
        }

        TvOverlayToastHost()
    }
    }
}
