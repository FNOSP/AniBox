package com.anibox.mobile.ui.home

import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.anibox.core.model.FnHomeData
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.MultiRatingItem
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
    val tmdbLogoClient = remember { TmdbLogoClient(BuildConfig.FNTV_TMDB_SECRET) }
    val mdblistClient = remember { MdblistRatingsClient(BuildConfig.FNTV_BGM_SECRET) }

    LaunchedEffect(session?.server, session?.token, refreshSignal) {
        if (session == null) {
            HomeMemoryCache.cacheKey = null
            HomeMemoryCache.data = null
            HomeMemoryCache.heroRatings = emptyMap()
            homeData = null
            heroRatings = emptyMap()
            return@LaunchedEffect
        }
        repository.loadHomeData(session)
            .onSuccess { data ->
                homeData = data
                HomeMemoryCache.cacheKey = cacheKey
                HomeMemoryCache.data = data
                // 对齐桌面端逻辑：并发补拉 TMDB 透明底中文片名 Logo 与 MDBList 多平台评分
                Log.d("AniBoxLogo", "configured=${tmdbLogoClient.isConfigured} heroCount=${data.heroItems.size}")
                if (tmdbLogoClient.isConfigured && data.heroItems.isNotEmpty()) {
                    val enriched = coroutineScope {
                        data.heroItems.map { hero ->
                            async {
                                val isMovie = hero.type == "Movie"
                                val (tmdbId, logoUrl) = tmdbLogoClient.findTitleLogoAndId(
                                    title = hero.title,
                                    isMovie = isMovie,
                                    year = hero.releaseYear,
                                )
                                Log.d("AniBoxLogo", "title=${hero.title} hit=${logoUrl != null} tmdbId=$tmdbId")
                                val updatedHero = if (hero.logoPath.isNullOrBlank() && logoUrl != null) {
                                    hero.copy(logoPath = logoUrl)
                                } else {
                                    hero
                                }
                                val ratings = if (tmdbId != null && tmdbId > 0 && mdblistClient.isConfigured) {
                                    mdblistClient.fetchRatings(tmdbId = tmdbId, isMovie = isMovie)
                                } else {
                                    emptyList()
                                }
                                updatedHero to ratings
                            }
                        }.awaitAll()
                    }
                    val updated = data.copy(heroItems = enriched.map { it.first })
                    val ratingMap = buildMap<String, List<MultiRatingItem>> {
                        for ((hero, list) in enriched) {
                            if (list.isNotEmpty()) put(hero.guid, list)
                        }
                    }
                    homeData = updated
                    heroRatings = ratingMap
                    HomeMemoryCache.data = updated
                    HomeMemoryCache.heroRatings = ratingMap
                }
            }
    }

    val feed = remember(homeData, heroRatings) { HomeShowcaseData.fromFnHomeData(homeData, heroRatings) }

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
                onOpenPlayer = { guid -> onOpenPlayer(guid) },
                onOpenDetail = { guid -> onOpenDetail(guid) },
                onOpenLibrary = { libGuid, libName -> onOpenLibrary(libGuid, libName) },
                headerOverlay = {},
            )
        }
    }
}
