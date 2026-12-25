package com.anibox.mobile.data

import android.content.Context
import android.util.Log
import com.anibox.core.model.FnHomeData
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.network.TmdbHeroEnrich
import com.anibox.core.network.TmdbLogoClient
import com.anibox.mobile.ui.components.LogoUrlCache
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope

data class HomeFeedSnapshot(
    val cacheKey: String,
    val data: FnHomeData,
    val heroRatings: Map<String, List<MultiRatingItem>> = emptyMap(),
    val heroEnrich: Map<String, TmdbHeroEnrich> = emptyMap(),
)

/**
 * 首页数据编排与缓存仓库：
 * - 将首页网络加载、磁盘 Logo 预填、TMDB/MDBList 并发聚合全部从 `HomeScreen` UI 层剥离；
 * - 并发拉取全部轮播富化后一次性批量合并回写，消除旧实现单条到达连续触发 20+ 次整页重组的卡顿。
 */
class HomeFeedRepository(
    private val appContext: Context,
    private val mediaRepository: FnMediaRepository,
    private val tmdbLogoClient: TmdbLogoClient,
    private val mdblistClient: MdblistRatingsClient,
) {
    @Volatile
    private var cached: HomeFeedSnapshot? = null

    fun cacheKeyFor(session: FnSession?): String? =
        if (session != null) "${session.accountCacheKey}|${session.token}" else null

    fun peekCache(cacheKey: String?): HomeFeedSnapshot? {
        if (cacheKey == null) return null
        return cached?.takeIf { it.cacheKey == cacheKey }
    }

    fun clearCache() {
        cached = null
    }

    suspend fun loadBaseHomeData(session: FnSession): Result<HomeFeedSnapshot> {
        val key = cacheKeyFor(session) ?: return Result.failure(IllegalStateException("会话为空"))
        return mediaRepository.loadHomeData(session).map { rawData ->
            val prefilledHeroes = rawData.heroItems.map { hero ->
                val isMovie = hero.type == "Movie"
                val cachedLogo = hero.logoPath?.takeIf { it.isNotBlank() }
                    ?: LogoUrlCache.get(
                        context = appContext,
                        guid = hero.guid,
                        title = hero.title,
                        isMovie = isMovie,
                        year = hero.releaseYear,
                    )
                if (cachedLogo != null) {
                    LogoUrlCache.put(
                        context = appContext,
                        logoUrl = cachedLogo,
                        guid = hero.guid,
                        title = hero.title,
                        isMovie = isMovie,
                        year = hero.releaseYear,
                    )
                    hero.copy(logoPath = cachedLogo)
                } else {
                    hero
                }
            }
            val data = rawData.copy(heroItems = prefilledHeroes)
            val prev = peekCache(key)
            val snapshot = HomeFeedSnapshot(
                cacheKey = key,
                data = data,
                heroRatings = prev?.heroRatings.orEmpty(),
                heroEnrich = prev?.heroEnrich.orEmpty(),
            )
            cached = snapshot
            snapshot
        }
    }

    /**
     * 后台并发拉取全部轮播的 TMDB 透明 Logo / 集数状态 与 MDBList 评分，
     * 聚合完成后一次性产出不可变快照，将 20+ 次连续重组收敛为 1 次！
     */
    suspend fun enrichHeroesBatch(base: HomeFeedSnapshot): HomeFeedSnapshot? {
        if (!tmdbLogoClient.isConfigured || base.data.heroItems.isEmpty()) return null
        Log.d("AniBoxLogo", "configured=true heroCount=${base.data.heroItems.size}")

        val results = supervisorScope {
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
                            LogoUrlCache.put(
                                context = appContext,
                                logoUrl = enrich.logoUrl,
                                guid = hero.guid,
                                title = hero.title,
                                isMovie = isMovie,
                                year = hero.releaseYear,
                            )
                        }
                        Triple(hero.guid, enrich, ratings)
                    }.getOrNull()
                }
            }.awaitAll().filterNotNull()
        }

        if (results.isEmpty()) return null

        val logoByGuid = HashMap<String, String>(results.size)
        val nextEnrich = LinkedHashMap<String, TmdbHeroEnrich>(base.heroEnrich)
        val nextRatings = LinkedHashMap<String, List<MultiRatingItem>>(base.heroRatings)
        var changed = false

        for ((guid, enrich, ratings) in results) {
            if (!enrich.logoUrl.isNullOrBlank()) {
                logoByGuid[guid] = enrich.logoUrl!!
            }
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
            val newLogo = logoByGuid[item.guid]
            if (newLogo != null && item.logoPath != newLogo) {
                changed = true
                item.copy(logoPath = newLogo)
            } else {
                item
            }
        }
        if (!changed) return null

        val merged = HomeFeedSnapshot(
            cacheKey = base.cacheKey,
            data = base.data.copy(heroItems = updatedHeroes),
            heroRatings = nextRatings,
            heroEnrich = nextEnrich,
        )
        // 仅当当前账号缓存仍属于本次加载时才回写，防止切换账号/登出后旧结果污染缓存
        if (cached?.cacheKey == base.cacheKey) {
            cached = merged
        }
        return merged
    }
}
