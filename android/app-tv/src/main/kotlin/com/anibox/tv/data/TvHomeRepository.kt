package com.anibox.tv.data

import android.content.Context
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.FnHomeData
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.network.TmdbHeroEnrich
import com.anibox.core.network.TmdbLogoClient
import com.anibox.tv.app.TvImageCache
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope

data class TvHomeSnapshot(
    val cacheKey: String,
    val data: FnHomeData,
    val heroRatings: Map<String, List<MultiRatingItem>> = emptyMap(),
    val heroEnrich: Map<String, TmdbHeroEnrich> = emptyMap(),
    val heroEnrichLoaded: Boolean = false,
)

/**
 * TV 首页数据编排仓库（对齐桌面端与手机端，批量并发富化 TMDB 透明片名 Logo 与多平台评分）。
 */
class TvHomeRepository(
    private val appContext: Context,
    private val mediaRepository: FnMediaRepository,
    private val tmdbLogoClient: TmdbLogoClient,
    private val mdblistClient: MdblistRatingsClient,
) {
    @Volatile
    private var cached: TvHomeSnapshot? = null

    fun cacheKeyFor(session: FnSession?): String? =
        session?.let { "${it.accountCacheKey}|${it.token}" }

    fun peek(session: FnSession?): TvHomeSnapshot? {
        val key = cacheKeyFor(session) ?: return null
        return cached?.takeIf { it.cacheKey == key }
    }

    fun clear() {
        cached = null
    }

    suspend fun loadBase(session: FnSession): Result<TvHomeSnapshot> {
        val key = cacheKeyFor(session) ?: return Result.failure(IllegalStateException("会话为空"))
        return mediaRepository.loadHomeData(session).map { raw ->
            val prefilled = raw.heroItems.map { hero ->
                val isMovie = hero.type == "Movie"
                val logo = hero.logoPath?.takeIf { it.isNotBlank() }
                    ?: TvImageCache.getCachedLogo(
                        context = appContext,
                        guid = hero.guid,
                        title = hero.title,
                        isMovie = isMovie,
                        year = hero.releaseYear,
                    )
                val cachedBackdrop = TvImageCache.getCachedBackdrop(
                    context = appContext,
                    guid = hero.guid,
                    title = hero.title,
                    isMovie = isMovie,
                    year = hero.releaseYear,
                )
                if (!logo.isNullOrBlank()) {
                    TvImageCache.putCachedLogo(appContext, logo, hero.guid, hero.title, isMovie, hero.releaseYear)
                }
                hero.copy(
                    logoPath = logo ?: hero.logoPath,
                    backdropPath = cachedBackdrop ?: hero.backdropPath,
                )
            }
            val prev = peek(session)
            val snap = TvHomeSnapshot(
                cacheKey = key,
                data = raw.copy(heroItems = prefilled),
                heroRatings = prev?.heroRatings.orEmpty(),
                heroEnrich = prev?.heroEnrich.orEmpty(),
                heroEnrichLoaded = prev?.heroEnrichLoaded == true,
            )
            cached = snap
            snap
        }.onFailure { err ->
            AppErrorReporter.reportThrowable("TV首页网络", err.message.orEmpty().ifBlank { "加载首页媒体库失败" }, err)
        }
    }

    suspend fun enrichHeroes(base: TvHomeSnapshot): TvHomeSnapshot? {
        if (!tmdbLogoClient.isConfigured || base.data.heroItems.isEmpty()) {
            return if (base.heroEnrichLoaded) null else base.copy(heroEnrichLoaded = true).also {
                if (cached?.cacheKey == base.cacheKey) cached = it
            }
        }
        val enrichedList = supervisorScope {
            base.data.heroItems.map { hero ->
                async {
                    runCatching {
                        val isMovie = hero.type == "Movie"
                        val enrich = tmdbLogoClient.fetchHeroEnrich(
                            title = hero.title,
                            isMovie = isMovie,
                            year = hero.releaseYear,
                            tmdbIdHint = hero.tmdbId,
                        )
                        val tid = enrich.tmdbId
                        val ratings = if (tid != null && tid > 0 && mdblistClient.isConfigured) {
                            mdblistClient.fetchRatings(tmdbId = tid, isMovie = isMovie)
                        } else {
                            emptyList()
                        }
                        if (!enrich.logoUrl.isNullOrBlank()) {
                            TvImageCache.putCachedLogo(
                                appContext,
                                enrich.logoUrl,
                                hero.guid,
                                hero.title,
                                isMovie,
                                hero.releaseYear,
                            )
                        }
                        if (!enrich.backdropUrl.isNullOrBlank()) {
                            TvImageCache.putCachedBackdrop(
                                appContext,
                                enrich.backdropUrl,
                                hero.guid,
                                hero.title,
                                isMovie,
                                hero.releaseYear,
                            )
                        }
                        Triple(hero.guid, enrich, ratings)
                    }.getOrNull()
                }
            }.awaitAll().filterNotNull()
        }
        if (enrichedList.isEmpty()) {
            return if (base.heroEnrichLoaded) null else base.copy(heroEnrichLoaded = true).also {
                if (cached?.cacheKey == base.cacheKey) cached = it
            }
        }

        val logoMap = HashMap<String, String>(enrichedList.size)
        val backdropMap = HashMap<String, String>(enrichedList.size)
        val nextEnrich = LinkedHashMap(base.heroEnrich)
        val nextRatings = LinkedHashMap(base.heroRatings)
        var changed = !base.heroEnrichLoaded
        for ((guid, enrich, ratings) in enrichedList) {
            if (!enrich.logoUrl.isNullOrBlank()) logoMap[guid] = enrich.logoUrl!!
            if (!enrich.backdropUrl.isNullOrBlank()) backdropMap[guid] = enrich.backdropUrl!!
            if (nextEnrich[guid] != enrich) {
                nextEnrich[guid] = enrich
                changed = true
            }
            if (ratings.isNotEmpty() && nextRatings[guid] != ratings) {
                nextRatings[guid] = ratings
                changed = true
            }
        }
        val updatedHeroes = base.data.heroItems.map { item ->
            val logo = logoMap[item.guid]
            val backdrop = backdropMap[item.guid]
            val nextLogo = if (logo != null && item.logoPath != logo) logo else item.logoPath
            val nextBackdrop = if (backdrop != null && item.backdropPath != backdrop) backdrop else item.backdropPath
            if (nextLogo != item.logoPath || nextBackdrop != item.backdropPath) {
                changed = true
                item.copy(logoPath = nextLogo, backdropPath = nextBackdrop)
            } else {
                item
            }
        }
        if (!changed) return null
        val merged = base.copy(
            data = base.data.copy(heroItems = updatedHeroes),
            heroRatings = nextRatings,
            heroEnrich = nextEnrich,
            heroEnrichLoaded = true,
        )
        if (cached?.cacheKey == base.cacheKey) {
            cached = merged
        }
        return merged
    }
}
