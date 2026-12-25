package com.anibox.mobile.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.DanmakuItem
import com.anibox.mobile.ui.player.DanmakuConfig
import kotlinx.coroutines.flow.StateFlow

/**
 * 弹幕覆盖层 Compose 挂载壳（底层由原生 Android DanmakuView 0 帧延迟 Vsync 独立驱动）：
 * - 当传入 `positionFlow` 时，直接通过协程将播放进度推送给 `DanmakuView.syncPosition`，
 *   完全绕过 Compose 重组管线，实现播放期 0 弹幕层重组！
 */
@Composable
fun DanmakuOverlay(
    items: List<DanmakuItem>,
    positionSec: Double = 0.0,
    positionFlow: StateFlow<Double>? = null,
    isPlaying: Boolean,
    config: DanmakuConfig,
    modifier: Modifier = Modifier,
    playbackSpeed: Double = 1.0,
    isInPipMode: Boolean = false,
    onViewReady: (DanmakuView?) -> Unit = {},
) {
    if (!config.enabled || items.isEmpty()) {
        SideEffect { onViewReady(null) }
        return
    }

    var viewRef by remember { mutableStateOf<DanmakuView?>(null) }

    LaunchedEffect(viewRef, positionFlow) {
        val v = viewRef ?: return@LaunchedEffect
        val flow = positionFlow ?: return@LaunchedEffect
        flow.collect { pos ->
            v.syncPosition(pos)
        }
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { ctx ->
            DanmakuView(ctx).apply {
                setPipRenderMode(isInPipMode)
                viewRef = this
                onViewReady(this)
            }
        },
        update = { view ->
            if (viewRef !== view) viewRef = view
            onViewReady(view)
            view.setPipRenderMode(isInPipMode)
            val initPos = positionFlow?.value ?: positionSec
            view.updateData(
                items = items,
                positionSec = initPos,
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
