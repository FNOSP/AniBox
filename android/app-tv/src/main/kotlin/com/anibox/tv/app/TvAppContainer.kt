package com.anibox.tv.app

import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import com.anibox.core.network.AniBoxAccountClient
import com.anibox.core.network.BgmDetailClient
import com.anibox.core.network.DandanplayClient
import com.anibox.core.network.DiscoverClient
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnAuthxCredentials
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.TmdbLogoClient
import com.anibox.core.network.UsageStatsClient
import com.anibox.core.network.UsageStatsReporter
import com.anibox.core.player.MpvPlayerController
import com.anibox.core.tvbox.TvboxRuntimeEngine
import com.anibox.tv.BuildConfig
import com.anibox.tv.data.TvDetailRepository
import com.anibox.tv.data.TvDuanjuRepository
import com.anibox.tv.data.TvHomeRepository
import com.anibox.tv.data.TvIptvRepository
import com.anibox.tv.data.TvLanPushServer
import com.anibox.tv.data.TvNasServiceClient
import com.anibox.tv.data.TvOnlineSourceStore
import com.anibox.tv.data.TvPlaybackSyncBus
import com.anibox.tv.data.TvPrefStore
import com.anibox.tv.data.TvSessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * TV 端应用级依赖容器（Composition Root）：
 * 统一复用 core-network 与 core-player，管理单实例网络客户端、播放器内核、数据仓库与局域网推送服务。
 */
class TvAppContainer(context: Context) {
    private val appContext = context.applicationContext

    /** 应用级独立 IO 协程域：用于播放退出进度上报等绝不可随界面销毁而取消的后台任务。 */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val playbackSyncBus = TvPlaybackSyncBus()

    val sessionStore = TvSessionStore(appContext)
    val prefStore = TvPrefStore(appContext)
    val onlineSourceStore = TvOnlineSourceStore(appContext)
    val tvboxEngine by lazy { TvboxRuntimeEngine.get(appContext) }

    val apiClient = FnApiClient(
        FnAuthxCredentials(
            apiKey = BuildConfig.FN_AUTHX_KEY,
            apiSecret = BuildConfig.FN_AUTHX_SECRET,
        ),
    )

    val mediaRepository = FnMediaRepository(
        apiClient = apiClient,
        bgmSecret = BuildConfig.FNTV_BGM_SECRET,
        tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
        cacheDir = appContext.cacheDir,
    )

    val playerController = MpvPlayerController(
        context = appContext,
        isTv = true,
    )

    val tmdbLogoClient by lazy { TmdbLogoClient(BuildConfig.FNTV_TMDB_SECRET) }
    val mdblistClient by lazy { MdblistRatingsClient(BuildConfig.FNTV_BGM_SECRET) }
    val bgmDetailClient by lazy { BgmDetailClient(BuildConfig.FNTV_BGM_SECRET) }
    val aniBoxAccountClient by lazy { AniBoxAccountClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET) }

    val discoverClient by lazy {
        DiscoverClient(
            tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            cacheDir = appContext.cacheDir,
        )
    }

    val dandanplayClient by lazy {
        DandanplayClient(
            appId = BuildConfig.DANDANPLAY_APP_ID,
            appSecret = BuildConfig.DANDANPLAY_APP_SECRET,
        )
    }

    val homeRepository by lazy {
        TvHomeRepository(
            appContext = appContext,
            mediaRepository = mediaRepository,
            tmdbLogoClient = tmdbLogoClient,
            mdblistClient = mdblistClient,
        )
    }

    val detailRepository by lazy {
        TvDetailRepository(
            appContext = appContext,
            mediaRepository = mediaRepository,
            tmdbLogoClient = tmdbLogoClient,
            bgmDetailClient = bgmDetailClient,
            mdblistClient = mdblistClient,
        )
    }

    val nasServiceClient by lazy { TvNasServiceClient(appContext) }
    val iptvRepository by lazy { TvIptvRepository(appContext, nasServiceClient) }
    val duanjuRepository by lazy { TvDuanjuRepository(appContext, nasServiceClient) }
    val lanPushServer by lazy { TvLanPushServer(bgmSecret = BuildConfig.FNTV_BGM_SECRET) }

    val usageStatsReporter: UsageStatsReporter = UsageStatsReporter(
        store = TvUsageStatsStore(appContext),
        client = UsageStatsClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET),
        appVersion = BuildConfig.VERSION_NAME,
        osLabel = "Android TV",
    )

    fun release() {
        usageStatsReporter.stop()
        lanPushServer.stop()
        playerController.destroy()
        appScope.cancel()
    }
}

val LocalTvContainer = compositionLocalOf<TvAppContainer> {
    error("LocalTvContainer 尚未提供")
}
