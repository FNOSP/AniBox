package com.anibox.core.model

import kotlinx.serialization.Serializable

@Serializable
data class TraktStatus(
    val connected: Boolean = false,
    val username: String = "",
    val userSlug: String = "",
    val clientSource: String = "builtin", // "builtin" | "custom"
    val customClientId: String = "",
    val expiresAtMs: Long = 0L,
)

@Serializable
data class TraktDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresIn: Int = 600,
    val interval: Int = 5,
)

@Serializable
data class TraktPollResult(
    val status: String, // "ok" | "pending" | "slow_down" | "expired" | "denied"
    val session: TraktStatus? = null,
    val error: String = "",
)

@Serializable
data class TraktCalendarItem(
    val tmdbId: Int,
    val mediaType: String = "tv",
    val title: String,
    val originalTitle: String = "",
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val firstAired: String = "",
    val season: Int = 0,
    val episode: Int = 0,
    val episodeTitle: String = "",
    val fromLibrary: Boolean = false,
)

@Serializable
data class TraktWatchlistItem(
    val tmdbId: Int,
    val mediaType: String, // "tv" | "movie"
    val title: String,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val year: String = "",
    val listedAt: String = "",
)

@Serializable
data class TraktUserStats(
    val watchedMovies: Int = 0,
    val watchedShows: Int = 0,
    val watchedEpisodes: Int = 0,
    val totalPlays: Int = 0,
    val totalMinutes: Int = 0,
    val ratingsCount: Int = 0,
    val commentsCount: Int = 0,
)

@Serializable
data class TraktHistoryTopTitle(
    val title: String,
    val minutes: Int,
    val plays: Int,
    val type: String, // "movie" | "show"
)

@Serializable
data class TraktWatchHistorySummary(
    val entries: Int = 0,
    val totalMinutes: Int = 0,
    val movies: Int = 0,
    val episodes: Int = 0,
    val activeDays: Int = 0,
    val topTitles: List<TraktHistoryTopTitle> = emptyList(),
)
