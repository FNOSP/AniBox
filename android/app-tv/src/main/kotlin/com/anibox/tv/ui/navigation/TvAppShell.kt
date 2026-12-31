package com.anibox.tv.ui.navigation

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.network.TvboxEpisode
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource
import com.anibox.core.tvbox.OnlinePlayContext
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.app.TvImageCache
import com.anibox.tv.data.TvConfigSyncApplier
import com.anibox.tv.data.TvLanPushEvent
import com.anibox.tv.data.TvPerformanceMode
import com.anibox.tv.diagnostics.TvCrashHistoryStore
import com.anibox.tv.diagnostics.TvPlayerCrashGuard
import com.anibox.tv.diagnostics.TvUiPerformanceSampler
import com.anibox.tv.ui.components.LocalTvLitePerformance
import com.anibox.tv.ui.components.TvGlassAmbientCanvas
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.TvMainTab
import com.anibox.tv.ui.components.TvOverlayToastHost
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.TvTopNavBar
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.detail.TvDetailScreen
import com.anibox.tv.ui.diagnostics.TvCrashRecoveryModal
import com.anibox.tv.ui.diagnostics.TvLogReportBus
import com.anibox.tv.ui.diagnostics.TvLogReportQrModal
import com.anibox.tv.ui.discover.TvDiscoverScreen
import com.anibox.tv.ui.duanju.TvDuanjuDetailScreen
import com.anibox.tv.ui.duanju.TvDuanjuPlayRouteBuilder
import com.anibox.tv.ui.duanju.TvDuanjuScreen
import com.anibox.tv.ui.home.TvHomeScreen
import com.anibox.tv.ui.iptv.TvIptvScreen
import com.anibox.tv.ui.iptv.TvLivePlayerScreen
import com.anibox.tv.ui.library.TvLibraryScreen
import com.anibox.tv.ui.login.TvLoginScreen
import com.anibox.tv.ui.person.TvPersonScreen
import com.anibox.tv.ui.player.TvPlayerScreen
import com.anibox.tv.ui.profile.TvProfileScreen
import com.anibox.tv.ui.profile.TvProfileSection
import com.anibox.tv.ui.search.TvSearchScreen
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.TvThemeTokens
import com.anibox.tv.ui.theme.rememberReducedMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * AniBox TV 全站主外壳：
 * - 统一管理顶层悬浮导航栏（首页 / 发现 / 直播 / 搜索 / 我的）与二级全屏路由；
 * - 全局监听手机扫码推送的配置同步事件，立即生效并刷新直播源；
 * - 遥控器返回键在二级页精准回退，在主页非首页时回到首页，首页二次返回确认退出。
 */
@Composable
fun TvAppShell(
    session: FnSession?,
    splashFinished: Boolean = true,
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
    var topNavHasFocus by remember { mutableStateOf(false) }
    var switchFromTopNav by remember { mutableStateOf(false) }
    var focusTopNavTick by remember { mutableIntStateOf(0) }
    var homeEnterFromTopNav by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var homeRecoverUpFromTopNav by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var homeCommitTab by remember { mutableStateOf<(() -> Boolean)?>(null) }

    val topNavFocus = remember { FocusRequester() }
    val contentFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val playerPrefs by container.prefStore.playerPrefs.collectAsState()
    val isLitePerf = playerPrefs.performanceMode == TvPerformanceMode.LITE
    val activeLogReportReq by TvLogReportBus.activeRequest.collectAsState()
    val perfSamplerState by TvUiPerformanceSampler.state.collectAsState()
    var crashRecoveryPrompt by remember { mutableStateOf<Triple<String, String, String>?>(null) } // title, msg, errSummary
    val hasBlockingModal = crashRecoveryPrompt != null || activeLogReportReq != null
    var hadBlockingModal by remember { mutableStateOf(false) }

    LaunchedEffect(isLitePerf) {
        TvImageCache.setLiteMode(isLitePerf)
    }

    // 启动初始化：同步 Android 11+ 历史进程崩溃退出原因、加载性能采样记录、执行播放闪退熔断检测
    LaunchedEffect(Unit) {
        val recovery = withContext(Dispatchers.IO) {
            TvCrashHistoryStore.syncSystemExitReasons(context)
            TvUiPerformanceSampler.ensureLoaded(context)
            TvPlayerCrashGuard.checkAndRecoverIfNeeded(context, container.prefStore)
        }
        if (recovery != null) {
            crashRecoveryPrompt = Triple(recovery.title, recovery.message, recovery.errorSummary)
        } else {
            val fatal = withContext(Dispatchers.IO) {
                TvCrashHistoryStore.consumeUnpromptedFatalCrash(context)
            }
            if (fatal != null) {
                crashRecoveryPrompt = Triple(
                    "检测到上次异常退出",
                    "上次运行发生「${fatal.kind.label}」（${fatal.formattedTime()}），系统已自动保留脱敏现场日志，是否使用手机扫码一键上报？",
                    "[${fatal.kind.label}] ${fatal.reason}",
                )
            }
        }
    }

    // 全局监听手机扫码推送配置与日志工单回执
    LaunchedEffect(Unit) {
        container.lanPushServer.events.collect { ev ->
            when (ev) {
                is TvLanPushEvent.ConfigPush -> {
                    TvConfigSyncApplier.apply(
                        container = container,
                        bundle = ev.bundle,
                        scope = scope,
                        fromDevice = ev.fromDevice,
                        showToast = true,
                    )
                }
                is TvLanPushEvent.LogReportAck -> {
                    TvToastBus.show("已通过 ${ev.fromDevice.ifBlank { "手机端" }} 发布工单（${ev.ticketId}）")
                }
                else -> Unit
            }
        }
    }

    // 首次进入或从二级页切回主页时把默认焦点交给内容舞台（有顶层模态弹窗时不抢焦）
    LaunchedEffect(route) {
        if (route is TvRoute.Main && !hasBlockingModal) {
            runCatching { contentFocus.requestFocus() }
        }
    }

    // 顶层模态弹窗关闭后，若位于主页则温和把焦点还给当前主页内容区，防止焦点悬空
    LaunchedEffect(hasBlockingModal) {
        if (hadBlockingModal && !hasBlockingModal && route is TvRoute.Main) {
            kotlinx.coroutines.delay(40L)
            runCatching { contentFocus.requestFocus() }
        }
        hadBlockingModal = hasBlockingModal
    }

    // 非顶栏触发的切页（如首页“浏览发现页”、直播“前往设置”等）才自动聚焦到新页面内容区；
    // 用户在顶部标签栏左右按键切换时严格保留顶栏焦点，确保可以一路连续顺滑直切所有页面。
    LaunchedEffect(currentTab) {
        if (route is TvRoute.Main) {
            if (switchFromTopNav || topNavHasFocus) {
                switchFromTopNav = false
            } else {
                runCatching { contentFocus.requestFocus() }
            }
        }
    }

    // 返回键切回首页时，等待 currentTab = HOME 重组完成后再把焦点落至「首页」标签，防止命中旧标签触发反弹
    LaunchedEffect(focusTopNavTick) {
        if (focusTopNavTick > 0 && route is TvRoute.Main) {
            runCatching { topNavFocus.requestFocus() }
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
                topNavHasFocus = true
                currentTab = TvMainTab.HOME
                focusTopNavTick++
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
        modifier = Modifier.fillMaxSize(),
    ) {
        TvGlassAmbientCanvas()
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
                                splashFinished = splashFinished,
                                hasBlockingModal = hasBlockingModal,
                                contentFocusRequester = contentFocus,
                                topNavFocusRequester = topNavFocus,
                                topNavHasFocus = topNavHasFocus,
                                onRegisterEnterFromTopNav = { handler -> homeEnterFromTopNav = handler },
                                onRegisterRecoverUpFromTopNav = { handler -> homeRecoverUpFromTopNav = handler },
                                onRegisterCommitHomeTab = { handler -> homeCommitTab = handler },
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

                            TvMainTab.DUANJU -> TvDuanjuScreen(
                                contentFocusRequester = contentFocus,
                                onOpenDetail = { drama ->
                                    route = TvRoute.DuanjuDetail(
                                        drama = drama,
                                        backTo = TvRoute.Main,
                                    )
                                },
                                onPlaySession = { djSess ->
                                    val built = TvDuanjuPlayRouteBuilder.build(
                                        session = djSess,
                                        nasPrefs = container.prefStore.nasIptvPrefs.value,
                                        repository = container.duanjuRepository,
                                        backgroundScope = scope,
                                    )
                                    if (built != null) {
                                        route = TvRoute.Player(
                                            targetGuid = "online:${built.context.currentIndex}",
                                            displayTitle = built.initialRequest.title,
                                            seriesTitle = djSess.seriesTitle,
                                            fallbackBackdrop = djSess.coverUrl.takeIf { it.isNotBlank() },
                                            onlinePlay = built,
                                            backTo = TvRoute.Main,
                                        )
                                    }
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
                                onPlayFnLive = { item ->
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
                                onOpenDiscoverTmdb = ::openDiscoverTmdb,
                                onOpenLivePlayer = { list, idx ->
                                    route = TvRoute.LivePlayer(
                                        channels = list,
                                        initialIndex = idx,
                                        backTo = TvRoute.Main,
                                    )
                                },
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
                                    container.playbackSyncBus.clear()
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
                                onLaunchDirectTestPlay = { req ->
                                    val testSource = TvboxVodSource(
                                        id = "diag_test",
                                        name = "格式基准测试",
                                        kind = TvboxSourceKind.MACCMS,
                                        api = "",
                                    )
                                    val testCtx = OnlinePlayContext(
                                        workTitle = req.title.ifBlank { "格式基准测试" },
                                        source = testSource,
                                        roadName = "基准流",
                                        episodes = listOf(TvboxEpisode(name = "测试流", url = req.url)),
                                        currentIndex = 0,
                                        directStreamMode = true,
                                        preferDirectEngine = req.preferDirectEngine,
                                    )
                                    route = TvRoute.Player(
                                        targetGuid = "online:0",
                                        displayTitle = req.title.ifBlank { "格式基准测试" },
                                        seriesTitle = req.title.ifBlank { "格式基准测试" },
                                        onlinePlay = TvOnlinePlayRoute(
                                            initialRequest = req,
                                            context = testCtx,
                                        ),
                                        backTo = TvRoute.Main,
                                    )
                                },
                                onStartHomePerfSample = {
                                    currentTab = TvMainTab.HOME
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
                            switchFromTopNav = true
                            if (next == TvMainTab.PROFILE && currentTab != TvMainTab.PROFILE) {
                                profileInitialSection = TvProfileSection.ACCOUNT
                            }
                            currentTab = next
                        },
                        onCommitTab = { tab ->
                            val handled = if (tab == TvMainTab.HOME) {
                                homeCommitTab?.invoke() == true || homeEnterFromTopNav?.invoke() == true
                            } else {
                                false
                            }
                            if (!handled) {
                                runCatching { contentFocus.requestFocus() }
                            }
                        },
                        onMoveUp = {
                            if (currentTab == TvMainTab.HOME) {
                                homeRecoverUpFromTopNav?.invoke() == true
                            } else {
                                false
                            }
                        },
                        onMoveDown = {
                            val handled = if (currentTab == TvMainTab.HOME) {
                                homeEnterFromTopNav?.invoke() == true
                            } else {
                                false
                            }
                            if (handled) {
                                true
                            } else {
                                runCatching { contentFocus.requestFocus(); true }.getOrDefault(false)
                            }
                        },
                        onNavFocusChanged = { topNavHasFocus = it },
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
                    onPlayOnline = { req, ctx, logoUrl, fallbackBackdrop ->
                        route = TvRoute.Player(
                            targetGuid = "online:${ctx.currentIndex}",
                            displayTitle = req.title.ifBlank { ctx.workTitle },
                            seriesTitle = ctx.workTitle,
                            logoUrl = logoUrl,
                            fallbackBackdrop = fallbackBackdrop,
                            onlinePlay = TvOnlinePlayRoute(initialRequest = req, context = ctx),
                            backTo = activeRoute,
                        )
                    },
                    onOpenPerson = { member ->
                        route = TvRoute.Person(
                            personId = member.id,
                            personName = member.name,
                            initialProfileUrl = member.profileUrl,
                            backTo = activeRoute,
                        )
                    },
                )
            }

            is TvRoute.Person -> {
                TvPersonScreen(
                    personId = activeRoute.personId,
                    personName = activeRoute.personName,
                    initialProfileUrl = activeRoute.initialProfileUrl,
                    session = session,
                    onBack = { route = activeRoute.backTo },
                    onOpenLibraryItem = { item ->
                        route = TvRoute.Detail(
                            itemGuid = item.guid,
                            seedItem = item,
                            discoverOnly = false,
                            backTo = activeRoute,
                        )
                    },
                    onOpenDiscoverItem = { seed ->
                        route = TvRoute.Detail(
                            itemGuid = seed.guid,
                            seedItem = seed,
                            discoverOnly = true,
                            backTo = activeRoute,
                        )
                    },
                )
            }

            is TvRoute.Player -> {
                if (session == null && activeRoute.onlinePlay == null) {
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
                        onlinePlay = activeRoute.onlinePlay,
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

            is TvRoute.DuanjuDetail -> {
                TvDuanjuDetailScreen(
                    initialDrama = activeRoute.drama,
                    onBack = { route = activeRoute.backTo },
                    onPlaySession = { djSess ->
                        val built = TvDuanjuPlayRouteBuilder.build(
                            session = djSess,
                            nasPrefs = container.prefStore.nasIptvPrefs.value,
                            repository = container.duanjuRepository,
                            backgroundScope = scope,
                        )
                        if (built != null) {
                            route = TvRoute.Player(
                                targetGuid = "online:${built.context.currentIndex}",
                                displayTitle = built.initialRequest.title,
                                seriesTitle = djSess.seriesTitle,
                                fallbackBackdrop = djSess.coverUrl.takeIf { it.isNotBlank() },
                                onlinePlay = built,
                                backTo = activeRoute,
                            )
                        }
                    },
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

        // 性能采样进行中顶部轻量浮标
        if (perfSamplerState.running) {
            Text(
                text = "流畅度采样中 剩余 ${perfSamplerState.remainingSec} 秒",
                color = palette.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 84.dp, end = TvMetrics.OverscanHorizontal)
                    .tvFrostedGlass(shape = RoundedCornerShape(TvMetrics.RadiusPill), level = TvGlassLevel.BAR)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }

        // 启动检测到上次播放闪退/崩溃时的恢复引导弹窗
        val recoveryPrompt = crashRecoveryPrompt
        if (recoveryPrompt != null && activeLogReportReq == null) {
            TvCrashRecoveryModal(
                title = recoveryPrompt.first,
                message = recoveryPrompt.second,
                onReportByQr = {
                    val summary = recoveryPrompt.third
                    crashRecoveryPrompt = null
                    TvLogReportBus.open(
                        triggerSource = "异常闪退恢复",
                        errorSummary = summary,
                    )
                },
                onDismiss = { crashRecoveryPrompt = null },
            )
        }

        // 全局「手机扫码一键发布 TV 日志工单」毛玻璃弹窗（播放器 / 直播 / 诊断页 / 崩溃恢复共用）
        val logReq = activeLogReportReq
        if (logReq != null) {
            TvLogReportQrModal(
                request = logReq,
                session = session,
                onDismiss = { TvLogReportBus.dismiss() },
            )
        }

        TvOverlayToastHost()
    }
    }
}
