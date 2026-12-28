package com.anibox.tv.ui.navigation

import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.tvbox.OnlinePlayContext
import com.anibox.tv.data.TvDuanjuItem
import com.anibox.tv.data.TvIptvChannel

/**
 * TV 端在线源直链起播上下文（封装首集已解析直链 + 在线源选集切集信息）。
 */
data class TvOnlinePlayRoute(
    val initialRequest: PlaybackRequest,
    val context: OnlinePlayContext,
)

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

    data class Person(
        val personId: Int,
        val personName: String,
        val initialProfileUrl: String? = null,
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
        val onlinePlay: TvOnlinePlayRoute? = null,
        val backTo: TvRoute = Main,
    ) : TvRoute

    data class LivePlayer(
        val channels: List<TvIptvChannel>,
        val initialIndex: Int = 0,
        val backTo: TvRoute = Main,
    ) : TvRoute

    data class DuanjuDetail(
        val drama: TvDuanjuItem,
        val backTo: TvRoute = Main,
    ) : TvRoute

    data class Login(
        val backTo: TvRoute = Main,
    ) : TvRoute
}
