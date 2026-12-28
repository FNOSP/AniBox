package com.anibox.tv.ui.duanju

import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.TvboxEpisode
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource
import com.anibox.core.tvbox.OnlinePlayContext
import com.anibox.tv.data.TvDuanjuPlaySession
import com.anibox.tv.data.TvDuanjuProtocolParser
import com.anibox.tv.data.TvDuanjuRepository
import com.anibox.tv.data.TvNasIptvPrefs
import com.anibox.tv.ui.navigation.TvOnlinePlayRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 将短剧播放会话装配为 TV 播放器直链路由（TvOnlinePlayRoute）：
 * - 启用 directStreamMode + preferDirectEngine（ExoPlayer 零拷贝硬解直通，避免音画不同步）；
 * - 注入原生红果弹幕直链、下一集自动 prewarmVid 预热、切集与定时断点进度回写。
 */
internal object TvDuanjuPlayRouteBuilder {

    fun build(
        session: TvDuanjuPlaySession,
        nasPrefs: TvNasIptvPrefs,
        repository: TvDuanjuRepository,
        backgroundScope: CoroutineScope,
    ): TvOnlinePlayRoute? {
        if (session.episodes.isEmpty()) return null
        val safeIdx = session.initialIndex.coerceIn(0, session.episodes.lastIndex)
        val ep = session.episodes[safeIdx]
        val dummySource = TvboxVodSource(
            id = "nas_hongguo",
            name = "红果短剧",
            kind = TvboxSourceKind.ANI_JSON_API,
            api = "",
        )
        val danmakuUrls = session.episodes.map { e ->
            TvDuanjuProtocolParser.buildDanmakuDirectUrl(session.seriesId, e.vid, e.duration)
        }
        val onlineCtx = OnlinePlayContext(
            workTitle = session.seriesTitle,
            source = dummySource,
            roadName = "NAS 红果",
            episodes = session.episodes.map { e ->
                TvboxEpisode(name = e.title, url = e.streamUrl)
            },
            currentIndex = safeIdx,
            directStreamMode = true,
            preferDirectEngine = true,
            danmakuDirectUrls = danmakuUrls,
            onPrewarmNext = { nextIdx ->
                val nextVid = session.episodes.getOrNull(nextIdx)?.vid
                if (!nextVid.isNullOrBlank()) {
                    backgroundScope.launch(Dispatchers.IO) {
                        repository.prewarmVid(nasPrefs, nextVid)
                    }
                }
            },
            onEpisodeSwitched = { switchedIdx ->
                val title = session.episodes.getOrNull(switchedIdx)?.title.orEmpty()
                repository.updateRecentEpisode(session.seriesId, switchedIdx, title)
            },
            onProgressUpdate = { epIdx, posSec, durSec ->
                val title = session.episodes.getOrNull(epIdx)?.title.orEmpty()
                repository.updateRecentProgress(session.seriesId, epIdx, title, posSec, durSec)
            },
        )
        val initialReq = PlaybackRequest(
            url = ep.streamUrl,
            title = "${session.seriesTitle} ${ep.title}".trim(),
            startPositionSec = session.startPositionSec,
            initialShader = ShaderPreset.OFF,
            preferDirectEngine = true,
        )
        return TvOnlinePlayRoute(
            initialRequest = initialReq,
            context = onlineCtx,
        )
    }
}
