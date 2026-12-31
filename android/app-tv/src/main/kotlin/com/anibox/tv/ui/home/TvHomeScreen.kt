package com.anibox.tv.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.applyOverridesToContinueWatching
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.tvDpadEdgeScroll
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.components.tvVerticalFadingEdge
import com.anibox.tv.ui.components.rememberTvVerticalBringIntoViewSpec
import com.anibox.tv.ui.diagnostics.TvLogReportBus
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * TV 端首页（结构对齐桌面端：全宽沉浸电影 Hero + 继续观看 + 媒体库快捷入口 + 各库海报墙）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvHomeScreen(
    session: FnSession?,
    refreshSignal: Int,
    splashFinished: Boolean = true,
    hasBlockingModal: Boolean = false,
    contentFocusRequester: FocusRequester,
    topNavFocusRequester: FocusRequester? = null,
    topNavHasFocus: Boolean = false,
    onRegisterEnterFromTopNav: ((() -> Boolean)?) -> Unit = {},
    onRegisterRecoverUpFromTopNav: ((() -> Boolean)?) -> Unit = {},
    onRegisterCommitHomeTab: ((() -> Boolean)?) -> Unit = {},
    onOpenLogin: () -> Unit,
    onJumpDiscover: () -> Unit,
    onJumpIptv: () -> Unit,
    onPlayMedia: (FnMediaItem) -> Unit,
    onOpenDetail: (FnMediaItem) -> Unit,
    onOpenLibrary: (FnLibrary, FnMediaItem?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val nasIptvPrefs by container.prefStore.nasIptvPrefs.collectAsState()
    val progressOverrides by container.playbackSyncBus.progressOverrides.collectAsState()
    val playbackSyncTick by container.playbackSyncBus.syncTick.collectAsState()
    var snapshot by remember(session?.accountCacheKey) { mutableStateOf(container.homeRepository.peek(session)) }
    var loading by remember(session?.accountCacheKey) { mutableStateOf(session != null && snapshot == null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(session?.server, session?.token, refreshSignal, playbackSyncTick, retryTick) {
        if (session == null) {
            container.homeRepository.clear()
            snapshot = null
            loading = false
            errorMsg = null
            return@LaunchedEffect
        }
        loading = snapshot == null
        errorMsg = null
        container.homeRepository.loadBase(session)
            .onFailure { err ->
                loading = false
                errorMsg = err.message.orEmpty().ifBlank { "无法连接飞牛服务器" }
            }
            .onSuccess { base ->
                snapshot = base
                loading = false
                val enriched = container.homeRepository.enrichHeroes(base)
                if (enriched != null) {
                    snapshot = enriched
                }
            }
    }

    if (session == null) {
        TvHomeGuestStage(
            primaryFocusRequester = contentFocusRequester,
            onOpenLogin = onOpenLogin,
            onJumpDiscover = onJumpDiscover,
            onJumpIptv = onJumpIptv,
            modifier = modifier,
        )
        return
    }

    if (loading && snapshot == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
        }
        return
    }

    if (snapshot == null && errorMsg != null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = errorMsg.orEmpty(),
                    color = palette.textSecondary,
                    fontSize = 19.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    TvActionPill(
                        onClick = { retryTick++ },
                        primary = true,
                        modifier = Modifier.focusRequester(contentFocusRequester),
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(21.dp))
                        Text("重新连接", color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                    TvActionPill(onClick = onOpenLogin) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.Login, null, tint = fg, modifier = Modifier.size(21.dp))
                        Text("切换服务器", color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                    TvActionPill(
                        onClick = {
                            TvLogReportBus.open(
                                triggerSource = "首页连接报错",
                                errorSummary = errorMsg.orEmpty().ifBlank { "无法连接飞牛服务器" },
                            )
                        },
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.QrCodeScanner, null, tint = fg, modifier = Modifier.size(20.dp))
                        Text("扫码上报日志", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        return
    }

    val currentSnap = snapshot ?: return
    val data = currentSnap.data
    val visibleLibs = remember(data.libraries, nasIptvPrefs.hiddenLibraryGuids) {
        data.libraries.filterNot { it.guid in nasIptvPrefs.hiddenLibraryGuids }
    }
    val nonEmptyShelfLibs = remember(visibleLibs, data.itemsByLibrary) {
        visibleLibs.filter { lib -> data.itemsByLibrary[lib.guid].orEmpty().isNotEmpty() }
    }
    val validContinue = remember(data.continueWatching, progressOverrides) {
        applyOverridesToContinueWatching(
            continueWatching = data.continueWatching.filterNot { it.type == "LiveChannel" },
            overrides = progressOverrides,
        )
    }
    val hasHero = data.heroItems.isNotEmpty()
    val hasContinue = validContinue.isNotEmpty()
    val canDock = hasHero && hasContinue
    val listState = rememberLazyListState()
    val lifecycleOwner = LocalLifecycleOwner.current
    var appResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> appResumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> appResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val heroVisible by remember(listState) {
        derivedStateOf {
            val heroInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }
            isHeroStageSufficientlyVisible(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                heroItemHeightPx = heroInfo?.size ?: 0,
            )
        }
    }
    // 轮播索引提升至首页外层保留，滚入下方片库导致首屏项回收后拉回顶部时原位续播不硬跳回第 1 部
    var heroActiveIndex by remember(session.accountCacheKey) { mutableIntStateOf(0) }
    // 桌面端同款默认全屏沉浸（isDocked = false），按下键/滚轮缩右上小图展继续观看；滚入下方片库保持停泊态
    var heroDocked by remember(session.accountCacheKey) { mutableStateOf(false) }
    var heroControlFocused by remember(session.accountCacheKey) { mutableStateOf(false) }
    var continueRowFocused by remember(session.accountCacheKey) { mutableStateOf(false) }
    var homeContentHasFocus by remember(session.accountCacheKey) { mutableStateOf(false) }
    var dockAnimGuard by remember(session.accountCacheKey) { mutableStateOf(false) }
    var wasBelowTop by remember(session.accountCacheKey) { mutableStateOf(false) }
    var initialHeroFocused by remember(session.accountCacheKey) { mutableStateOf(false) }

    val scrollController = rememberTvHomeImmersiveScrollController(
        listState = listState,
        canDock = canDock,
        isDocked = heroDocked,
        onDockedChange = { target -> heroDocked = target },
    )

    val setHeroDocked: (Boolean) -> Unit = { target ->
        scrollController.syncDockedState(target)
        heroDocked = target
    }

    val focusCoordinator = rememberTvHomeFocusCoordinator(
        listState = listState,
        topNavFocusRequester = topNavFocusRequester,
        heroPlayFocusRequester = contentFocusRequester,
    )
    focusCoordinator.hasHero = hasHero
    focusCoordinator.hasContinue = hasContinue
    focusCoordinator.hasLibraryRow = visibleLibs.isNotEmpty()
    focusCoordinator.shelfGuids = nonEmptyShelfLibs.map { it.guid }
    focusCoordinator.isHeroDocked = heroDocked
    focusCoordinator.onDockedChange = setHeroDocked
    focusCoordinator.onPrepareLeaveHeroStage = {
        heroControlFocused = false
        continueRowFocused = false
        dockAnimGuard = false
    }

    DisposableEffect(focusCoordinator) {
        onRegisterEnterFromTopNav { focusCoordinator.enterHomeFromTopNav() }
        onRegisterRecoverUpFromTopNav { focusCoordinator.stepUpFromCurrentViewport() }
        onRegisterCommitHomeTab { focusCoordinator.collapseBackToTopHero() }
        onDispose {
            onRegisterEnterFromTopNav(null)
            onRegisterRecoverUpFromTopNav(null)
            onRegisterCommitHomeTab(null)
        }
    }

    // 首次加载完首页数据时自动把焦点可靠交到全屏 Hero「继续播放」按钮（最多重试 8 帧直到真实回执命中），
    // 若当前顶层存在模态弹窗（如安全保护恢复 / 扫码上报日志）则暂缓抢焦，等弹窗关闭后再恢复落焦。
    LaunchedEffect(hasHero, initialHeroFocused, hasBlockingModal) {
        if (hasHero && !initialHeroFocused && !hasBlockingModal) {
            initialHeroFocused = true
            for (attempt in 0 until 8) {
                kotlinx.coroutines.delay(if (attempt == 0) 120L else 90L)
                if (hasBlockingModal || heroControlFocused || continueRowFocused || focusCoordinator.isScrolledBelowTop()) {
                    return@LaunchedEffect
                }
                runCatching { contentFocusRequester.requestFocus() }
            }
        }
    }

    // 滑动失焦自动接管：当鼠标滚轮或触控划屏将原本聚焦的 Hero/卡片滑出视口回收（既不在顶栏、首页内容区也无焦点）时，
    // 在滚动停稳后立即把焦点无感恢复到当前视口最完整可见的行，确保随时按遥控器 Up 都能一路丝滑走回顶部。
    LaunchedEffect(
        listState.isScrollInProgress,
        listState.firstVisibleItemIndex,
        homeContentHasFocus,
        topNavHasFocus,
        hasBlockingModal,
    ) {
        if (!hasBlockingModal && !listState.isScrollInProgress && !homeContentHasFocus && !topNavHasFocus) {
            kotlinx.coroutines.delay(90L)
            if (!hasBlockingModal && !listState.isScrollInProgress && !homeContentHasFocus && !topNavHasFocus) {
                focusCoordinator.focusCurrentVisibleRow()
            }
        }
    }

    // 在首页停泊态（继续观看展开）或已滚至下方媒体库/片库时，按一次返回键一键丝滑滚回顶部全屏 Hero 并落焦「继续播放」，
    // 不直接触发退出弹窗；仅在首页最顶部全屏 Hero 态按返回键才交由 TvAppShell 提示二次返回退出。
    val canCollapseToTopHero by remember(listState, heroDocked, hasHero) {
        derivedStateOf {
            hasHero && (heroDocked || listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8)
        }
    }
    BackHandler(enabled = canCollapseToTopHero) {
        focusCoordinator.collapseBackToTopHero()
    }

    LaunchedEffect(heroDocked) {
        if (heroDocked) {
            scrollController.syncDockedState(true)
            dockAnimGuard = true
            if (!focusCoordinator.isNavigating && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset > 0) {
                listState.animateScrollToItem(0, 0)
            }
            kotlinx.coroutines.delay(520L)
            dockAnimGuard = false
        } else {
            scrollController.syncDockedState(false)
            dockAnimGuard = false
            // 若 focusCoordinator 正在执行回顶导航，切勿与其争夺 listState MutatorMutex 导致动画被打断卡在半山腰
            if (!focusCoordinator.isNavigating && (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)) {
                listState.animateScrollToItem(0, 0)
            }
            // 鼠标滚轮/拖拽将停泊态收起回全屏时，主动回收隐藏「继续观看」残留焦点并还焦 Hero 主按钮
            if (!focusCoordinator.isNavigating && continueRowFocused && hasHero) {
                continueRowFocused = false
                runCatching { contentFocusRequester.requestFocus() }
            }
        }
    }

    LaunchedEffect(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) {
        val belowTop = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 4
        if (wasBelowTop && !belowTop) {
            scrollController.markReachedTopNow()
        }
        wasBelowTop = belowTop
        if (belowTop && !heroDocked && !scrollController.isInCollapseGuard()) {
            heroDocked = true
        }
    }

    // 首屏防乱推 + 下方媒体库/海报墙安全缓冲 BringIntoView 规范：
    // 1) 仅当列表已在绝对顶部时，首屏展开动画期（dockAnimGuard）或焦点位于首屏底部「继续观看」方框内才返回 0，
    //    阻止 LazyColumn 把首屏往上顶撞顶栏；一旦当前仍滚在半截，放行正常回顶，杜绝上滑卡死；
    // 2) 聚焦下方「媒体库 / 海报墙」时，顶部保留 TopBarClearance + 52dp 让上方区块标题完整露在悬浮顶栏之下，
    //    底部保留 96dp 让海报卡下方的片名与留白完整托进画面，绝不被顶栏或底缘遮挡。
    val shelfBringSpec = rememberTvVerticalBringIntoViewSpec(
        topMargin = TvMetrics.TopBarClearance + 52.dp,
        bottomMargin = 96.dp,
    )
    val homeVerticalBringSpec = remember(shelfBringSpec, listState) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float,
            ): Float {
                val atAbsoluteTop = listState.firstVisibleItemIndex == 0 &&
                    listState.firstVisibleItemScrollOffset <= 6
                // 位于绝对顶部且处于全屏沉浸态、展开动画期、或焦点在首屏 Hero/继续观看区域时，
                // 禁止 LazyColumn 为满足下方 shelfBringSpec 的 96dp 底距而把首屏上推 60dp 误触发停泊态。
                if (atAbsoluteTop && (!heroDocked || dockAnimGuard || continueRowFocused || heroControlFocused)) {
                    return 0f
                }
                return shelfBringSpec.calculateScrollDistance(offset, size, containerSize)
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onFocusChanged { homeContentHasFocus = it.hasFocus }
            .tvHomeImmersiveScroll(scrollController),
    ) {
        val viewportHeight = maxHeight
        CompositionLocalProvider(LocalBringIntoViewSpec provides homeVerticalBringSpec) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .tvDpadEdgeScroll(listState)
                    .tvVerticalFadingEdge(
                        topFadeHeight = 44.dp,
                        bottomFadeHeight = 0.dp,
                        topClearance = TvMetrics.TopBarClearance - 14.dp,
                        topStrengthProvider = {
                            when {
                                listState.firstVisibleItemIndex > 0 -> 1f
                                listState.firstVisibleItemScrollOffset > 36 ->
                                    ((listState.firstVisibleItemScrollOffset - 36) / 100f).coerceIn(0f, 1f)
                                else -> 0f
                            }
                        },
                        bottomStrengthProvider = { 0f },
                    ),
                contentPadding = PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(26.dp),
            ) {
                if (hasHero) {
                    item(key = "home_hero_stage") {
                        TvHomeHeroStage(
                            items = data.heroItems,
                            continueWatching = validContinue,
                            heroRatings = currentSnap.heroRatings,
                            heroEnrich = currentSnap.heroEnrich,
                            heroEnrichLoaded = currentSnap.heroEnrichLoaded,
                            repository = container.mediaRepository,
                            session = session,
                            viewportHeight = viewportHeight,
                            autoPlayActive = heroVisible && splashFinished && appResumed,
                            activeIndex = heroActiveIndex,
                            onActiveIndexChange = { nextIdx -> heroActiveIndex = nextIdx },
                            isDocked = heroDocked,
                            onDockedChange = setHeroDocked,
                            onHeroControlFocusChanged = { focused ->
                                heroControlFocused = focused
                                focusCoordinator.reportRowFocused(TvHomeFocusCoordinator.ROW_HERO, focused)
                            },
                            onContinueFocusChanged = { focused ->
                                continueRowFocused = focused
                                focusCoordinator.reportRowFocused(TvHomeFocusCoordinator.ROW_CONTINUE, focused)
                                if (focused) {
                                    focusCoordinator.ensureHeroStageFullyVisible()
                                }
                            },
                            playButtonFocusRequester = contentFocusRequester,
                            continueRowFocusRequester = focusCoordinator.continueRowFocusRequester,
                            continueInitialFocusIndex = focusCoordinator.lastRowFocusIndex(TvHomeFocusCoordinator.ROW_CONTINUE),
                            onRememberContinueFocusIndex = { idx ->
                                focusCoordinator.rememberRowFocusIndex(TvHomeFocusCoordinator.ROW_CONTINUE, idx)
                            },
                            onMoveUpToTopNav = { focusCoordinator.moveFromHeroUp() },
                            onMoveDownFromHeroWithoutContinue = { focusCoordinator.moveFromHeroDownWithoutContinue() },
                            onMoveDownFromContinue = { focusCoordinator.moveFromContinueDown() },
                            onMoveUpFromContinueToHero = { focusCoordinator.moveFromContinueUpToHero() },
                            onPlay = onPlayMedia,
                            onOpenDetail = onOpenDetail,
                        )
                    }
                } else {
                    item(key = "home_top_spacer") {
                        Spacer(modifier = Modifier.height(TvMetrics.TopBarClearance))
                    }
                    if (hasContinue) {
                        item(key = "home_continue_row") {
                            TvContinueRow(
                                items = validContinue,
                                repository = container.mediaRepository,
                                session = session,
                                onResume = onPlayMedia,
                            )
                        }
                    }
                }

                if (visibleLibs.isNotEmpty()) {
                    item(key = "home_lib_shortcuts") {
                        TvLibraryShortcutsRow(
                            libraries = visibleLibs,
                            itemsByLibrary = data.itemsByLibrary,
                            repository = container.mediaRepository,
                            session = session,
                            onOpenLibrary = { lib -> onOpenLibrary(lib, null) },
                            rowFocusRequester = focusCoordinator.libraryRowFocusRequester,
                            initialFocusIndex = focusCoordinator.lastRowFocusIndex(TvHomeFocusCoordinator.ROW_LIBRARY),
                            onRememberFocusIndex = { idx ->
                                focusCoordinator.rememberRowFocusIndex(TvHomeFocusCoordinator.ROW_LIBRARY, idx)
                            },
                            onRowFocusChanged = { focused ->
                                focusCoordinator.reportRowFocused(TvHomeFocusCoordinator.ROW_LIBRARY, focused)
                            },
                            onMoveUp = { focusCoordinator.moveFromLibraryRowUp() },
                            onMoveDown = { focusCoordinator.moveFromLibraryRowDown() },
                        )
                    }
                }

                itemsIndexed(nonEmptyShelfLibs, key = { _, lib -> "shelf_${lib.guid}" }) { shelfIdx, lib ->
                    val shelfItems = data.itemsByLibrary[lib.guid].orEmpty()
                    val shelfKey = "shelf_${lib.guid}"
                    TvMediaShelfRow(
                        library = lib,
                        items = shelfItems,
                        repository = container.mediaRepository,
                        session = session,
                        onOpenItem = { item ->
                            if (item.type == "Directory" || item.type == "Folder") {
                                onOpenLibrary(lib, item)
                            } else if (item.type == "LiveChannel") {
                                onPlayMedia(item)
                            } else {
                                onOpenDetail(item)
                            }
                        },
                        onOpenLibrary = { target -> onOpenLibrary(target, null) },
                        rowFocusRequester = focusCoordinator.shelfFocusRequester(lib.guid),
                        initialFocusIndex = focusCoordinator.lastRowFocusIndex(shelfKey),
                        onRememberFocusIndex = { idx -> focusCoordinator.rememberRowFocusIndex(shelfKey, idx) },
                        onRowFocusChanged = { focused ->
                            focusCoordinator.reportRowFocused(shelfKey, focused)
                        },
                        onMoveUp = { focusCoordinator.moveFromShelfUp(shelfIdx) },
                        onMoveDown = { focusCoordinator.moveFromShelfDown(shelfIdx) },
                        isLastShelf = shelfIdx == nonEmptyShelfLibs.lastIndex,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvHomeGuestStage(
    primaryFocusRequester: FocusRequester,
    onOpenLogin: () -> Unit,
    onJumpDiscover: () -> Unit,
    onJumpIptv: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 64.dp)
                .tvFrostedGlass(shape = RoundedCornerShape(TvMetrics.RadiusXl), level = TvGlassLevel.PANEL)
                .padding(horizontal = 56.dp, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(
                text = "AniBox 客厅影院",
                color = palette.textPrimary,
                fontSize = 38.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "连接飞牛影视同步海报墙与续播进度，或直接探索发现页与电视直播",
                color = palette.textSecondary,
                fontSize = 18.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TvActionPill(
                    onClick = onOpenLogin,
                    primary = true,
                    horizontalPadding = 30.dp,
                    verticalPadding = 15.dp,
                    modifier = Modifier.focusRequester(primaryFocusRequester),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Login, null, tint = fg, modifier = Modifier.size(22.dp))
                    Text("连接飞牛影视", color = fg, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
                TvActionPill(
                    onClick = onJumpDiscover,
                    horizontalPadding = 26.dp,
                    verticalPadding = 15.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Explore, null, tint = fg, modifier = Modifier.size(22.dp))
                    Text("浏览发现页", color = fg, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                TvActionPill(
                    onClick = onJumpIptv,
                    horizontalPadding = 26.dp,
                    verticalPadding = 15.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.LiveTv, null, tint = fg, modifier = Modifier.size(22.dp))
                    Text("观看电视直播", color = fg, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
