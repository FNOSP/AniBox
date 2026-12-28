package com.anibox.tv.ui.navigation

import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnMediaItem
import com.anibox.tv.data.TvIptvChannel

/**
 * TV 端全站导航路由定义。
 */
sealed interface TvRoute {
    data object Main : TvRoute

    data class Library(
        val library: FnLibrary,
        val initialFolder: FnMediaItem? = null,
    ) : TvRoute

    data class Detail(
        val itemGuid: String,
        val seedItem: FnMediaItem? = null,
        val discoverOnly: Boolean = false,
        val backTo: TvRoute = Main,
    ) : TvRoute

    data class Player(
        val targetGuid: String,
        val displayTitle: String = "",
        val seriesTitle: String = "",
        val episodes: List<FnEpisode> = emptyList(),
        val preferredMediaGuid: String? = null,
        val fromStart: Boolean = false,
        val logoUrl: String? = null,
        val fallbackBackdrop: String? = null,
        val backTo: TvRoute = Main,
    ) : TvRoute

    data class LivePlayer(
        val channels: List<TvIptvChannel>,
        val initialIndex: Int = 0,
        val backTo: TvRoute = Main,
    ) : TvRoute

    data class Login(
        val backTo: TvRoute = Main,
    ) : TvRoute
}
