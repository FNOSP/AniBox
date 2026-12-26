package com.anibox.core.model

import kotlinx.serialization.Serializable

/**
 * 发现页通用 TMDB 媒体条目（对齐桌面端 TmdbDiscoverItem）。
 */
@Serializable
data class DiscoverMediaItem(
    val tmdbId: Int,
    val mediaType: String, // "tv" | "movie"
    val title: String,
    val originalTitle: String = "",
    val overview: String = "",
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val date: String = "",
    val year: String = "",
    val voteAverage: Double = 0.0,
)

/**
 * 发现页货架配置定义（对齐桌面端 polarisDiscover.ts）。
 */
data class DiscoverShelfDef(
    val key: String,
    val label: String,
    val kind: String, // "trending_day" | "trending_week" | "discover"
    val mediaType: String, // "tv" | "movie"
    val sortBy: String? = null,
    val voteCountGte: Int? = null,
    val dateGteDaysAgo: Int? = null,
    val withGenres: String? = null,
    val withoutGenres: String? = null,
    val withNetworks: String? = null,
    val withCompanies: String? = null,
    val withOriginalLanguage: String? = null,
    val withOriginCountry: String? = null,
    val animeFilter: Boolean = false,
)

/**
 * Bangumi 每日新番放送条目。
 */
@Serializable
data class BgmCalendarItem(
    val id: Int,
    val name: String,
    val nameCn: String = "",
    val airDate: String = "",
    val score: Double = 0.0,
    val rank: Int = 0,
    val imageUrl: String? = null,
    val airTimeLabel: String = "",
    val nextEpisodeLabel: String = "",
) {
    val displayTitle: String get() = nameCn.ifBlank { name }
}

/**
 * Bangumi 星期分组（id: 1=周一 .. 7=周日）。
 */
@Serializable
data class BgmCalendarDay(
    val weekdayId: Int,
    val weekdayCn: String,
    val items: List<BgmCalendarItem>,
)
