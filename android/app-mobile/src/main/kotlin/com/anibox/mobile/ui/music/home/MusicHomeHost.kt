package com.anibox.mobile.ui.music.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicPlaylist
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.theme.MusicHomeMode
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.profile.NasServiceStore

/**
 * 音乐首页双模式宿主（严格按 Web 端在线音乐引擎是否开启自动切换）：
 * - 当 Web 端在线音乐模式已开启且连通（`onlineSourceReady == true`）时，呈现 Namida 多源在线首页；
 * - 当 Web 端未开启在线音乐模式（未配对、手机端暂停联动、或 Web 端关闭音乐源引擎）时，
 *   自动切换为 1:1 复刻飞牛音乐官方 APP 的纯本地主页（[FnMusicNativeHomeScreen]）。
 */
@Composable
fun MusicHomeHost(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    colors: NamidaColorScheme,
    scrollToTopSignal: Int = 0,
    refreshSignal: Int = 0,
    onOpenLogin: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onOpenAllTracks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenLibraryAlbums: () -> Unit,
    onOpenLibraryPlaylists: () -> Unit,
    onOpenNasSettings: () -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val musicSession by repository.sessionStore.session.collectAsState()
    val nasRev by NasServiceStore.configRevision.collectAsState()
    val uiSettings by MusicUiPreferences.settings.collectAsState()

    var localRefresh by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf(MusicHomeSnapshot()) }
    var loading by remember { mutableStateOf(true) }
    // 本地未配置或关闭开关时首帧零闪烁直接落入飞牛纯本地主页；已配置时先按探测结果收敛
    var probedOnlineReady by remember(nasRev) {
        mutableStateOf(repository.isOnlineModeConfiguredLocally())
    }

    LaunchedEffect(musicSession?.musicToken, musicSession?.server, refreshSignal, localRefresh, nasRev) {
        loading = true
        val loaded = repository.loadHomeSnapshot()
        snapshot = loaded
        probedOnlineReady = loaded.onlineSourceReady
        loading = false
    }

    val showOnlineHome = when (uiSettings.homeMode) {
        MusicHomeMode.ONLINE -> true
        MusicHomeMode.FN_NATIVE -> false
        MusicHomeMode.AUTO -> probedOnlineReady
    }

    val onSwitchHomeMode: () -> Unit = {
        val target = MusicUiPreferences.toggleHomeMode(context, currentlyShowingOnline = showOnlineHome)
        AniBoxToast.show(
            if (target == MusicHomeMode.FN_NATIVE) "已切换至飞牛原版音乐界面" else "已切换至在线源音乐界面",
        )
    }

    AnimatedContent(
        targetState = showOnlineHome,
        transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(180)) },
        label = "music_home_mode_host",
        modifier = modifier,
    ) { onlineEnabled ->
        if (onlineEnabled) {
            NamidaMusicHomeScreen(
                repository = repository,
                engine = engine,
                colors = colors,
                scrollToTopSignal = scrollToTopSignal,
                refreshSignal = refreshSignal + localRefresh,
                onSwitchToFnNativeHome = onSwitchHomeMode,
                onOpenLogin = onOpenLogin,
                onOpenAlbum = onOpenAlbum,
                onOpenArtist = onOpenArtist,
                onOpenPlaylist = onOpenPlaylist,
                onOpenAllTracks = onOpenAllTracks,
                onOpenHistory = onOpenHistory,
                onOpenNasSettings = onOpenNasSettings,
                onExpandPlayer = onExpandPlayer,
            )
        } else {
            FnMusicNativeHomeScreen(
                snapshot = snapshot,
                loading = loading,
                repository = repository,
                engine = engine,
                colors = colors,
                scrollToTopSignal = scrollToTopSignal,
                onSwitchToOnlineHome = onSwitchHomeMode,
                onRefresh = { localRefresh++ },
                onOpenLogin = onOpenLogin,
                onOpenFavorites = onOpenFavorites,
                onOpenAlbum = onOpenAlbum,
                onOpenArtist = onOpenArtist,
                onOpenPlaylist = onOpenPlaylist,
                onOpenAllTracks = onOpenAllTracks,
                onOpenHistory = onOpenHistory,
                onOpenLibraryAlbums = onOpenLibraryAlbums,
                onOpenLibraryPlaylists = onOpenLibraryPlaylists,
                onOpenNasSettings = onOpenNasSettings,
                onExpandPlayer = onExpandPlayer,
            )
        }
    }
}
