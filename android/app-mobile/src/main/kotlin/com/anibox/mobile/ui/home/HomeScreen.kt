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
import com.anibox.core.model.FnHomeData
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.network.TmdbHeroEnrich
import com.anibox.core.network.TmdbLogoClient
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.home.styles.HomeShowcaseData
import com.anibox.mobile.ui.home.styles.HomeShowcaseLayout
import com.anibox.mobile.ui.home.styles.HomeStyle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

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
    onOpenDetail: (String) -> Unit,
    onOpenLibrary: (String, String) -> Unit,
    onOpenLibraryFolder: (String, String, FnMediaItem) -> Unit = { _, _, _ -> },
    onOpenLogin: () -> Unit,
    onJumpToDiscover: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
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
                .onSuccess { data ->
                    homeData = data
                    HomeMemoryCache.cacheKey = cacheKey
                    HomeMemoryCache.data = data
                    // 对齐桌面端逻辑：并发补拉 TMDB 透明底中文片名 Logo、状态/集数与 MDBList 多平台评分
                    Log.d("AniBoxLogo", "configured=${tmdbLogoClient.isConfigured} heroCount=${data.heroItems.size}")
                    if (tmdbLogoClient.isConfigured && data.heroItems.isNotEmpty()) {
                        val enriched = coroutineScope {
                            data.heroItems.map { hero ->
                                async {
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
                                    val updatedHero = if (hero.logoPath.isNullOrBlank() && enrich.logoUrl != null) {
                                        hero.copy(logoPath = enrich.logoUrl)
                                    } else {
                                        hero
                                    }
                                    val tid = enrich.tmdbId
                                    val ratings = if (tid != null && tid > 0 && mdblistClient.isConfigured) {
                                        mdblistClient.fetchRatings(tmdbId = tid, isMovie = isMovie)
                                    } else {
                                        emptyList()
                                    }
                                    Triple(updatedHero, ratings, enrich)
                                }
                            }.awaitAll()
                        }
                        val updated = data.copy(heroItems = enriched.map { it.first })
                        val ratingMap = buildMap<String, List<MultiRatingItem>> {
                            for ((hero, list, _) in enriched) {
                                if (list.isNotEmpty()) put(hero.guid, list)
                            }
                        }
                        val enrichMap = buildMap<String, TmdbHeroEnrich> {
                            for ((hero, _, info) in enriched) {
                                put(hero.guid, info)
                            }
                        }
                        homeData = updated
                        heroRatings = ratingMap
                        heroEnrich = enrichMap
                        HomeMemoryCache.data = updated
                        HomeMemoryCache.heroRatings = ratingMap
                        HomeMemoryCache.heroEnrich = enrichMap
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
                onOpenDetail = { guid -> onOpenDetail(guid) },
                onOpenLibrary = { libGuid, libName -> onOpenLibrary(libGuid, libName) },
                onOpenLibraryFolder = { libGuid, libName, folder -> onOpenLibraryFolder(libGuid, libName, folder) },
                headerOverlay = {},
            )
        }
    }
}
