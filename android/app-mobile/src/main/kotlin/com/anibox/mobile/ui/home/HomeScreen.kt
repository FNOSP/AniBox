package com.anibox.mobile.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.TmdbLogoClient
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.app.LocalAppContainer
import com.anibox.mobile.auth.LocalFnConnectionManager
import com.anibox.mobile.data.HomeFeedRepository
import com.anibox.mobile.device.DeviceShellPrefStore
import com.anibox.mobile.ui.components.PullRefreshFeedback
import com.anibox.mobile.ui.home.styles.HomeShowcaseData
import com.anibox.mobile.ui.home.styles.HomeShowcaseLayout
import kotlinx.coroutines.CancellationException

@Composable
fun HomeScreen(
    session: FnSession?,
    repository: FnMediaRepository,
    isDark: Boolean,
    scrollToTopSignal: Int = 0,
    refreshSignal: Int = 0,
    isActive: Boolean = true,
    onToggleTheme: () -> Unit,
    onOpenPlayer: (String?) -> Unit,
    onRestartPlayer: (String) -> Unit = { onOpenPlayer(it) },
    onOpenDetail: (String) -> Unit,
    onOpenLibrary: (String, String) -> Unit,
    onOpenLibraryFolder: (String, String, FnMediaItem) -> Unit = { _, _, _ -> },
    onOpenLogin: () -> Unit,
    onJumpToDiscover: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val appContainer = LocalAppContainer.current
    val connectionManager = LocalFnConnectionManager.current
    val routeSwitchTick = connectionManager?.routeSwitchTick?.collectAsState()?.value ?: 0

    val feedRepo = remember(appContainer, repository, context) {
        appContainer?.homeFeedRepository ?: HomeFeedRepository(
            appContext = context.applicationContext,
            mediaRepository = repository,
            tmdbLogoClient = TmdbLogoClient(BuildConfig.FNTV_TMDB_SECRET),
            mdblistClient = MdblistRatingsClient(BuildConfig.FNTV_BGM_SECRET),
        )
    }

    val cacheKey = feedRepo.cacheKeyFor(session)
    var snapshot by remember(cacheKey) { mutableStateOf(feedRepo.peekCache(cacheKey)) }
    val deviceShellConfig by DeviceShellPrefStore.state.collectAsState()
    var pullRefreshTick by remember { mutableIntStateOf(0) }
    var isRefreshing by remember { mutableStateOf(false) }
    var refreshFeedback by remember { mutableStateOf(PullRefreshFeedback.NONE) }
    var initialLoadDone by remember(cacheKey) { mutableStateOf(snapshot != null) }

    LaunchedEffect(Unit) {
        DeviceShellPrefStore.ensureLoaded(context)
    }

    LaunchedEffect(session?.server, session?.token, refreshSignal, pullRefreshTick, routeSwitchTick) {
        if (session == null) {
            feedRepo.clearCache()
            snapshot = null
            isRefreshing = false
            initialLoadDone = false
            return@LaunchedEffect
        }
        try {
            feedRepo.loadBaseHomeData(session)
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    connectionManager?.reportFailure(session, err)
                    if (pullRefreshTick > 0) refreshFeedback = PullRefreshFeedback.ERROR
                }
                .onSuccess { baseSnap ->
                    connectionManager?.reportSuccess(session)
                    if (pullRefreshTick > 0) refreshFeedback = PullRefreshFeedback.SUCCESS
                    snapshot = baseSnap
                    initialLoadDone = true
                    // 并发批量聚合 TMDB 透明 Logo / 状态与 MDBList 评分，一次性回写（1 次重组替代 20+ 次重组风暴）
                    val enriched = feedRepo.enrichHeroesBatch(baseSnap)
                    if (enriched != null) {
                        snapshot = enriched
                    }
                }
        } catch (err: Exception) {
            if (err is CancellationException) throw err
            connectionManager?.reportFailure(session, err)
        } finally {
            isRefreshing = false
            initialLoadDone = true
        }
    }

    val feed = remember(snapshot) {
        HomeShowcaseData.fromFnHomeData(
            snapshot?.data,
            snapshot?.heroRatings.orEmpty(),
            snapshot?.heroEnrich.orEmpty(),
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (session == null) {
            HomeGuestView(
                isDark = isDark,
                onToggleTheme = onToggleTheme,
                onOpenLogin = onOpenLogin,
                onJumpToDiscover = onJumpToDiscover,
            )
        } else if (snapshot == null && !initialLoadDone) {
            HomeLoadingSkeleton(modifier = Modifier.fillMaxSize())
        } else {
            HomeShowcaseLayout(
                style = deviceShellConfig.homeStyle,
                feed = feed,
                repository = repository,
                session = session,
                scrollToTopSignal = scrollToTopSignal,
                isRefreshing = isRefreshing,
                refreshFeedback = refreshFeedback,
                autoPlayActive = isActive,
                onRefresh = {
                    if (!isRefreshing) {
                        refreshFeedback = PullRefreshFeedback.NONE
                        isRefreshing = true
                        pullRefreshTick++
                    }
                },
                onOpenPlayer = { guid -> onOpenPlayer(guid) },
                onRestartPlayer = { guid -> onRestartPlayer(guid) },
                onOpenDetail = { guid -> onOpenDetail(guid) },
                onOpenLibrary = { libGuid, libName -> onOpenLibrary(libGuid, libName) },
                onOpenLibraryFolder = { libGuid, libName, folder -> onOpenLibraryFolder(libGuid, libName, folder) },
                headerOverlay = {},
            )
        }
    }
}
