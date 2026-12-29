package com.anibox.mobile.ui.music.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.player.yuma.YumaCompletePlayerSheet
import com.anibox.mobile.ui.music.theme.MusicPlayerStyle
import com.anibox.mobile.ui.music.theme.MusicUiPreferences

/**
 * 兼容委托入口：内部全部由分层完整的 `ui/music/player/yuma/` 套件提供。
 */
@Composable
fun YumaFullPlayerSheet(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    YumaCompletePlayerSheet(
        repository = repository,
        engine = engine,
        onCollapse = onCollapse,
        onSwitchToNamida = {
            MusicUiPreferences.setPlayerStyle(context, MusicPlayerStyle.NAMIDA)
            AniBoxToast.show("已切换至 Namida 播放器")
        },
        modifier = modifier,
    )
}
