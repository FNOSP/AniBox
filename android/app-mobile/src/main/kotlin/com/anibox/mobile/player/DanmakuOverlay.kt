package com.anibox.mobile.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.DanmakuItem
import com.anibox.mobile.ui.player.DanmakuConfig

/**
 * 弹幕覆盖层 Compose 挂载壳（底层由原生 Android DanmakuView 0 帧延迟 Vsync 独立驱动）。
 */
@Composable
fun DanmakuOverlay(
    items: List<DanmakuItem>,
    positionSec: Double,
    isPlaying: Boolean,
    config: DanmakuConfig,
    modifier: Modifier = Modifier,
    playbackSpeed: Double = 1.0,
    isInPipMode: Boolean = false,
    onViewReady: (DanmakuView?) -> Unit = {},
) {
    if (!config.enabled || items.isEmpty()) {
        androidx.compose.runtime.SideEffect { onViewReady(null) }
        return
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { ctx ->
            DanmakuView(ctx).apply {
                setPipRenderMode(isInPipMode)
                onViewReady(this)
            }
        },
        update = { view ->
            onViewReady(view)
            view.setPipRenderMode(isInPipMode)
            view.updateData(
                items = items,
                positionSec = positionSec,
                playing = isPlaying,
                speed = playbackSpeed,
                enabled = config.enabled,
                opacity = config.opacity,
                fontSizeSp = config.fontSizeSp,
                scrollDurationSec = config.scrollDurationSec,
                areaRatio = config.areaRatio,
                strokeWidthFactor = config.strokeWidthFactor,
                showScroll = config.showScroll,
                showTop = config.showTop,
                showBottom = config.showBottom,
                dedupEnabled = config.dedupEnabled,
                followSpeed = config.followSpeed,
                timeOffsetSec = config.timeOffsetSec,
                massiveMode = config.massiveMode,
                blockColor = config.blockColor,
            )
        },
    )
}
