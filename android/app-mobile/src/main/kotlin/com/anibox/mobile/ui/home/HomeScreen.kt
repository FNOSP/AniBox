package com.anibox.mobile.ui.home

import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.anibox.core.model.FnHomeData
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.network.TmdbHeroEnrich
import com.anibox.core.network.TmdbLogoClient
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.LogoUrlCache
import com.anibox.mobile.ui.home.styles.HomeShowcaseData
import com.anibox.mobile.ui.home.styles.HomeShowcaseLayout
import com.anibox.mobile.ui.home.styles.HomeStyle
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private object HomeMemoryCache {
    var cacheKey: String? = null
    var data: FnHomeData? = null
    var heroRatings: Map<String, List<MultiRatingItem>> = emptyMap()
    var heroEnrich: Map<String, TmdbHeroEnrich> = emptyMap()
}

@Composable
fun HomeScreen(
    session: FnSession?,
    repository: FnMediaRepository,
    isDark: Boolean,
    scrollToTopSignal: Int = 0,
    refreshSignal: Int = 0,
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
    val cacheKey = if (session != null) "${session.server}|${session.token}" else null
    var homeData by remember(cacheKey) {
        mutableStateOf(if (cacheKey != null && HomeMemoryCache.cacheKey == cacheKey) HomeMemoryCache.data else null)
    }
    var heroRatings by remember(cacheKey) {
        mutableStateOf(if (cacheKey != null && HomeMemoryCache.cacheKey == cacheKey) HomeMemoryCache.heroRatings else emptyMap())
    }
    var heroEnrich by remember(cacheKey) {
        mutableStateOf(if (cacheKey != null && HomeMemoryCache.cacheKey == cacheKey) HomeMemoryCache.heroEnrich else emptyMap())
    }
    val tmdbLogoClient = remember { TmdbLogoClient(BuildConfig.FNTV_TMDB_SECRET) }
    val mdblistClient = remember { MdblistRatingsClient(BuildConfig.FNTV_BGM_SECRET) }
    var pullRefreshTick by remember { mutableIntStateOf(0) }
    var isRefreshing by remember { mutableStateOf(false) }

    LaunchedEffect(session?.server, session?.token, refreshSignal, pullRefreshTick) {
        if (session == null) {
            HomeMemoryCache.cacheKey = null
            HomeMemoryCache.data = null
            HomeMemoryCache.heroRatings = emptyMap()
            HomeMemoryCache.heroEnrich = emptyMap()
            homeData = null
            heroRatings = emptyMap()
            heroEnrich = emptyMap()
            isRefreshing = false
            return@LaunchedEffect
        }
        try {
            repository.loadHomeData(session)
                .onSuccess { rawData ->
                    // 同步 0ms 从磁盘/内存 LogoUrlCache 预填已缓存透明 Logo，首帧直接渲染不闪烁
                    val prefilledHeroes = rawData.heroItems.map { hero ->
                        val isMovie = hero.type == "Movie"
                        val cachedLogo = hero.logoPath?.takeIf { it.isNotBlank() }
                            ?: LogoUrlCache.get(context, guid = hero.guid, title = hero.title, isMovie = isMovie, year = hero.releaseYear)
                        if (cachedLogo != null) {
                            LogoUrlCache.put(context, cachedLogo, guid = hero.guid, title = hero.title, isMovie = isMovie, year = hero.releaseYear)
                            hero.copy(logoPath = cachedLogo)
                        } else {
                            hero
                        }
                    }
                    val data = rawData.copy(heroItems = prefilledHeroes)
                    homeData = data
                    HomeMemoryCache.cacheKey = cacheKey
                    HomeMemoryCache.data = data

                    // 后台逐条并发补拉 TMDB 透明 Logo、状态/集数与 MDBList 评分：单条到位即刻更新，不再等全部 awaitAll() 阻塞
                    Log.d("AniBoxLogo", "configured=${tmdbLogoClient.isConfigured} heroCount=${data.heroItems.size}")
                    if (tmdbLogoClient.isConfigured && data.heroItems.isNotEmpty()) {
                        coroutineScope {
                            data.heroItems.forEach { hero ->
                                launch {
                                    val isMovie = hero.type == "Movie"
                                    val enrich = tmdbLogoClient.fetchHeroEnrich(
                                        title = hero.title,
                                        isMovie = isMovie,
                                        year = hero.releaseYear,
                                        tmdbIdHint = hero.tmdbId,
                                    )
                                    Log.d(
                                        "AniBoxLogo",
                                        "title=${hero.title} hit=${enrich.logoUrl != null} tmdbId=${enrich.tmdbId} status=${enrich.statusLabel} eps=${enrich.episodeCount}",
                                    )
                                    if (!enrich.logoUrl.isNullOrBlank()) {
                                        LogoUrlCache.put(
                                            context = context,
                                            logoUrl = enrich.logoUrl,
                                            guid = hero.guid,
                                            title = hero.title,
                                            isMovie = isMovie,
                                            year = hero.releaseYear,
                                        )
                                        val cur = homeData
                                        if (cur != null) {
                                            val next = cur.copy(
                                                heroItems = cur.heroItems.map { item ->
                                                    if (item.guid == hero.guid && item.logoPath != enrich.logoUrl) {
                                                        item.copy(logoPath = enrich.logoUrl)
                                                    } else {
                                                        item
                                                    }
                                                },
                                            )
                                            homeData = next
                                            HomeMemoryCache.data = next
                                        }
                                    }
                                    heroEnrich = heroEnrich + (hero.guid to enrich)
                                    HomeMemoryCache.heroEnrich = heroEnrich

                                    val tid = enrich.tmdbId
                                    if (tid != null && tid > 0 && mdblistClient.isConfigured) {
                                        val ratings = mdblistClient.fetchRatings(tmdbId = tid, isMovie = isMovie)
                                        if (ratings.isNotEmpty()) {
                                            heroRatings = heroRatings + (hero.guid to ratings)
                                            HomeMemoryCache.heroRatings = heroRatings
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
        } finally {
            isRefreshing = false
        }
    }

    val feed = remember(homeData, heroRatings, heroEnrich) {
        HomeShowcaseData.fromFnHomeData(homeData, heroRatings, heroEnrich)
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (session == null) {
            HomeGuestView(
                isDark = isDark,
                onToggleTheme = onToggleTheme,
                onOpenLogin = onOpenLogin,
                onJumpToDiscover = onJumpToDiscover,
            )
        } else {
            HomeShowcaseLayout(
                style = HomeStyle.PORTRAIT_FULL,
                feed = feed,
                repository = repository,
                session = session,
                scrollToTopSignal = scrollToTopSignal,
                isRefreshing = isRefreshing,
                onRefresh = {
                    if (!isRefreshing) {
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
