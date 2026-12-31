package com.anibox.mobile.ui.navigation

import android.content.Context
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.TvboxEpisode
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource
import com.anibox.mobile.app.AppBackgroundScope
import com.anibox.core.tvbox.OnlinePlayContext
import com.anibox.mobile.ui.duanju.DuanjuPlaySession
import com.anibox.mobile.ui.duanju.DuanjuRepository
import com.anibox.mobile.ui.iptv.IptvPlayContext
import com.anibox.mobile.ui.novel.ArchiveNovel
import com.anibox.mobile.ui.novel.NovelVolume

/**
 * 手机端全站导航路由定义与纯导航辅助函数（从 AppShell 中剥离）。
 */
internal sealed interface AppRoute {
    data object Main : AppRoute
    data class Library(
        val guid: String,
        val name: String,
        val initialFolder: FnMediaItem? = null,
    ) : AppRoute

    data class Detail(
        val itemGuid: String,
        val seedItem: FnMediaItem? = null,
        val backTo: AppRoute = Main,
    ) : AppRoute

    data class Person(
        val id: Int,
        val name: String,
        val profileUrl: String? = null,
        val backTo: AppRoute = Main,
    ) : AppRoute

    data class Player(
        val targetGuid: String?,
        val episodes: List<FnEpisode> = emptyList(),
        val initialSeriesTitle: String = "",
        val preferredMediaGuid: String? = null,
        val fromStart: Boolean = false,
        val directRequest: PlaybackRequest? = null,
        val onlinePlayContext: OnlinePlayContext? = null,
        val iptvPlayContext: IptvPlayContext? = null,
        val returnToDiagnosticsLab: Boolean = false,
        val backTo: AppRoute = Main,
        val launchId: Long = System.nanoTime(),
    ) : AppRoute

    data class NovelDetail(
        val book: ArchiveNovel,
        val backTo: AppRoute = Main,
    ) : AppRoute

    data class NovelReader(
        val book: ArchiveNovel,
        val volumes: List<NovelVolume>,
        val chapterIndex: Int,
        val backTo: AppRoute,
    ) : AppRoute

    data object Login : AppRoute
}

internal fun findAncestorLibrary(route: AppRoute): AppRoute.Library? {
    var cur: AppRoute? = route
    repeat(16) {
        when (val node = cur) {
            is AppRoute.Library -> return node
            is AppRoute.Detail -> cur = node.backTo
            is AppRoute.Person -> cur = node.backTo
            is AppRoute.Player -> cur = node.backTo
            else -> return null
        }
    }
    return null
}

internal fun routeDepth(route: AppRoute): Int {
    var depth = 0
    var cur: AppRoute? = route
    repeat(16) {
        when (val node = cur) {
            is AppRoute.Detail -> {
                depth++
                cur = node.backTo
            }
            is AppRoute.Person -> {
                depth++
                cur = node.backTo
            }
            is AppRoute.Library -> {
                depth++
                return depth
            }
            else -> return depth
        }
    }
    return depth
}

/**
 * 将短剧播放会话装配为播放器路由（含原生红果弹幕直链、下一集预热、进度回写回调）。
 */
internal fun buildDuanjuPlayerRoute(
    context: Context,
    djSess: DuanjuPlaySession,
    backTo: AppRoute = AppRoute.Main,
): AppRoute.Player? {
    val ep = djSess.episodes.getOrNull(djSess.initialIndex) ?: djSess.episodes.firstOrNull() ?: return null
    val safeIdx = djSess.initialIndex.coerceIn(0, djSess.episodes.lastIndex)
    val djRepo = DuanjuRepository(context.applicationContext)
    val dummySource = TvboxVodSource(
        id = "nas_hongguo",
        name = "红果短剧",
        kind = TvboxSourceKind.ANI_JSON_API,
        api = "",
    )
    val sid = djSess.seriesId.trim()
    val danmakuUrls = djSess.episodes.map { e ->
        val vid = e.vid.trim()
        if (sid.isNotEmpty() && vid.isNotEmpty() && sid.all { it.isDigit() } && vid.all { it.isDigit() }) {
            val durSec = when {
                e.duration > 36_000 -> e.duration / 1000
                e.duration > 0 -> e.duration
                else -> 0
            }
            if (durSec > 0) {
                "https://hongguoduanju.com/player/$sid/$vid?id=hongguo:v1:$sid:$vid:$durSec"
            } else {
                "https://hongguoduanju.com/player/$sid/$vid"
            }
        } else {
            ""
        }
    }
    val onlineCtx = OnlinePlayContext(
        workTitle = djSess.seriesTitle,
        source = dummySource,
        roadName = "NAS 红果",
        episodes = djSess.episodes.map { e ->
            TvboxEpisode(name = e.title, url = e.streamUrl)
        },
        currentIndex = safeIdx,
        directStreamMode = true,
        preferDirectEngine = true,
        danmakuDirectUrls = danmakuUrls,
        onPrewarmNext = { nextIdx ->
            val nextVid = djSess.episodes.getOrNull(nextIdx)?.vid
            if (!nextVid.isNullOrBlank()) {
                AppBackgroundScope.launchIo {
                    djRepo.prewarmVid(nextVid)
                }
            }
        },
        onEpisodeSwitched = { switchedIdx ->
            val title = djSess.episodes.getOrNull(switchedIdx)?.title.orEmpty()
            djRepo.updateRecentEpisode(djSess.seriesId, switchedIdx, title)
        },
        onProgressUpdate = { epIdx, posSec, durSec ->
            val title = djSess.episodes.getOrNull(epIdx)?.title.orEmpty()
            djRepo.updateRecentProgress(djSess.seriesId, epIdx, title, posSec, durSec)
        },
    )
    val req = PlaybackRequest(
        url = ep.streamUrl,
        title = "${djSess.seriesTitle} ${ep.title}",
        startPositionSec = djSess.startPositionSec,
        initialShader = ShaderPreset.OFF,
        preferDirectEngine = true,
    )
    return AppRoute.Player(
        targetGuid = null,
        directRequest = req,
        onlinePlayContext = onlineCtx,
        backTo = backTo,
    )
}
