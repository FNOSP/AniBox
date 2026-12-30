package com.anibox.mobile.app

import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import com.anibox.core.model.FnSession
import com.anibox.core.network.AniBoxAccountClient
import com.anibox.core.network.BgmDetailClient
import com.anibox.core.network.CommunityClient
import com.anibox.core.network.DiscoverClient
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnAuthxCredentials
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MdblistRatingsClient
import com.anibox.core.network.TmdbLogoClient
import com.anibox.core.network.TraktClient
import com.anibox.core.network.TraktCommentsClient
import com.anibox.core.network.UsageStatsClient
import com.anibox.core.network.UsageStatsReporter
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.auth.FnConnectionManager
import com.anibox.mobile.auth.SessionStore
import com.anibox.mobile.data.DetailContentLoader
import com.anibox.mobile.data.HomeFeedRepository
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.library.TraktSessionPrefs
import com.anibox.mobile.ui.theme.ThemePreferenceStore

/**
 * 手机端应用级依赖容器（Composition Root）：
 * - 集中创建并复用无状态/长生命周期的网络 Client、Repository、Store 与播放器内核；
 * - 切断 UI 层 Composable 反复 `remember { XxxClient() }` 导致的重复实例化与隐式耦合；
 * - 统一管理资源释放周期（`release()`）。
 */
class MobileAppContainer(
    context: Context,
    onSessionUpdated: (FnSession) -> Unit,
) {
    private val appContext = context.applicationContext

    val sessionStore: SessionStore = SessionStore(appContext)
    val themeStore: ThemePreferenceStore = ThemePreferenceStore(appContext)

    val apiClient: FnApiClient = FnApiClient(
        FnAuthxCredentials(
            apiKey = BuildConfig.FN_AUTHX_KEY,
            apiSecret = BuildConfig.FN_AUTHX_SECRET,
        ),
    )

    val mediaRepository: FnMediaRepository = FnMediaRepository(
        apiClient = apiClient,
        bgmSecret = BuildConfig.FNTV_BGM_SECRET,
        tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
        cacheDir = appContext.cacheDir,
    )

    val connectionManager: FnConnectionManager = FnConnectionManager(
        context = appContext,
        apiClient = apiClient,
        sessionStore = sessionStore,
        onSessionUpdated = onSessionUpdated,
    )

    val playerController: MpvPlayerController = MpvPlayerController(
        context = appContext,
        isTv = false,
    )

    val tmdbLogoClient: TmdbLogoClient by lazy {
        TmdbLogoClient(BuildConfig.FNTV_TMDB_SECRET)
    }

    val mdblistClient: MdblistRatingsClient by lazy {
        MdblistRatingsClient(BuildConfig.FNTV_BGM_SECRET)
    }

    val bgmDetailClient: BgmDetailClient by lazy {
        BgmDetailClient(BuildConfig.FNTV_BGM_SECRET)
    }

    val traktCommentsClient: TraktCommentsClient by lazy {
        TraktCommentsClient(BuildConfig.FNTV_BGM_SECRET)
    }

    val communityClient: CommunityClient by lazy {
        CommunityClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET)
    }

    val aniBoxAccountClient: AniBoxAccountClient by lazy {
        AniBoxAccountClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET)
    }

    val discoverClient: DiscoverClient by lazy {
        DiscoverClient(
            tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            cacheDir = appContext.cacheDir,
        )
    }

    val traktClient: TraktClient by lazy {
        TraktClient(
            tmdbSecret = BuildConfig.FNTV_TMDB_SECRET,
            bgmSecret = BuildConfig.FNTV_BGM_SECRET,
            sessionStore = TraktSessionPrefs(appContext),
            cacheDir = appContext.cacheDir,
        )
    }

    val homeFeedRepository: HomeFeedRepository by lazy {
        HomeFeedRepository(
            appContext = appContext,
            mediaRepository = mediaRepository,
            tmdbLogoClient = tmdbLogoClient,
            mdblistClient = mdblistClient,
        )
    }

    val detailContentLoader: DetailContentLoader by lazy {
        DetailContentLoader(
            appContext = appContext,
            mediaRepository = mediaRepository,
            tmdbLogoClient = tmdbLogoClient,
            bgmDetailClient = bgmDetailClient,
            mdblistClient = mdblistClient,
            traktCommentsClient = traktCommentsClient,
            communityClient = communityClient,
        )
    }

    val musicRepository: MusicRepository by lazy {
        MusicRepository(context = appContext)
    }

    val musicPlaybackEngine: MusicPlaybackEngine by lazy {
        MusicPlaybackEngine(
            context = appContext,
            repository = musicRepository,
        )
    }

    val usageStatsReporter: UsageStatsReporter = UsageStatsReporter(
        store = AndroidUsageStatsStore(appContext),
        client = UsageStatsClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET),
        appVersion = BuildConfig.VERSION_NAME,
        osLabel = "Android",
    )

    fun release() {
        usageStatsReporter.stop()
        connectionManager.release()
        playerController.destroy()
        musicPlaybackEngine.release()
    }
}

val LocalAppContainer = compositionLocalOf<MobileAppContainer?> { null }
