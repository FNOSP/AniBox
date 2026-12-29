package com.anibox.mobile.ui.music.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.player.namida.NamidaFullPlayerSheet
import com.anibox.mobile.ui.music.player.yuma.YumaCompletePlayerSheet
import com.anibox.mobile.ui.music.theme.MusicPlayerStyle
import com.anibox.mobile.ui.music.theme.MusicUiPreferences

/**
 * 统一音乐全屏播放器宿主：
 * - 无缝承载两套完整复刻的开源播放器皮肤（`Namida` 与 `YumaPlayer`）；
 * - 任一播放器内均可随时一键互切并持久化保存，播放进度/队列/歌词/音效零中断。
 */
@Composable
fun MusicFullPlayerHost(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    isDark: Boolean,
    onCollapse: () -> Unit,
    onOpenAudioOutput: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { MusicUiPreferences.ensureLoaded(context) }
    val uiSettings by MusicUiPreferences.settings.collectAsState()

    AnimatedContent(
        targetState = uiSettings.playerStyle,
        transitionSpec = {
            (fadeIn(tween(250)) + scaleIn(initialScale = 0.96f, animationSpec = tween(250))) togetherWith
                (fadeOut(tween(180)) + scaleOut(targetScale = 1.02f, animationSpec = tween(180)))
        },
        label = "musicPlayerStyleSwitch",
        modifier = modifier,
    ) { style ->
        when (style) {
            MusicPlayerStyle.NAMIDA -> NamidaFullPlayerSheet(
                repository = repository,
                engine = engine,
                isDark = isDark,
                onCollapse = onCollapse,
                onOpenAudioOutput = onOpenAudioOutput,
                onSwitchToYuma = {
                    MusicUiPreferences.setPlayerStyle(context, MusicPlayerStyle.YUMA)
                    AniBoxToast.show("已切换至 YumaPlayer 播放器")
                },
            )

            MusicPlayerStyle.YUMA -> YumaCompletePlayerSheet(
                repository = repository,
                engine = engine,
                onCollapse = onCollapse,
                onOpenAudioOutput = onOpenAudioOutput,
                onSwitchToNamida = {
                    MusicUiPreferences.setPlayerStyle(context, MusicPlayerStyle.NAMIDA)
                    AniBoxToast.show("已切换至 Namida 播放器")
                },
            )
        }
    }
}
