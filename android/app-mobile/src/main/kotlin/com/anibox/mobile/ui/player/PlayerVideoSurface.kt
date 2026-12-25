package com.anibox.mobile.ui.player

import android.graphics.Rect
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.player.MpvPlayerController
import com.anibox.core.player.PlaybackEngineMode

/**
 * 播放器底层视频 Surface 容器（从 PlayerScreen 拆出）：
 * - 独立处理 ExoPlayer 直通模式下的精准画面比例（适应/铺满/16:9/4:3/拉伸）布局；
 * - 采集非 PiP 态的窗口渲染边界供系统画中画平滑缩放使用；
 * - 完全隔离高频播放状态，仅在引擎/比例/视频尺寸变更时才重排。
 */
@Composable
internal fun PlayerVideoSurface(
    controller: MpvPlayerController,
    activeEngine: PlaybackEngineMode,
    aspectMode: VideoAspectMode,
    videoWidth: Int,
    videoHeight: Int,
    isInPipMode: Boolean,
    onSurfaceRef: (SurfaceView) -> Unit,
    onVideoBoundsChanged: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onGloballyPositioned { coords ->
                if (isInPipMode) return@onGloballyPositioned
                val b = coords.boundsInWindow()
                val rect = Rect(
                    b.left.toInt(),
                    b.top.toInt(),
                    b.right.toInt(),
                    b.bottom.toInt(),
                )
                if (!rect.isEmpty) {
                    onVideoBoundsChanged(rect)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val surfaceModifier = if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            val cW = maxWidth.value.coerceAtLeast(1f)
            val cH = maxHeight.value.coerceAtLeast(1f)
            val containerRatio = cW / cH
            val videoRatio = if (videoWidth > 0 && videoHeight > 0) {
                videoWidth.toFloat() / videoHeight.toFloat()
            } else {
                16f / 9f
            }
            when (aspectMode) {
                VideoAspectMode.STRETCH -> Modifier.fillMaxSize()
                VideoAspectMode.FIT -> {
                    if (videoRatio > containerRatio) {
                        Modifier.requiredSize(width = maxWidth, height = (cW / videoRatio).dp)
                    } else {
                        Modifier.requiredSize(width = (cH * videoRatio).dp, height = maxHeight)
                    }
                }
                VideoAspectMode.FILL -> {
                    if (videoRatio > containerRatio) {
                        Modifier.requiredSize(width = (cH * videoRatio).dp, height = maxHeight)
                    } else {
                        Modifier.requiredSize(width = maxWidth, height = (cW / videoRatio).dp)
                    }
                }
                VideoAspectMode.RATIO_16_9 -> {
                    val r169 = 16f / 9f
                    if (r169 > containerRatio) {
                        Modifier.requiredSize(width = maxWidth, height = (cW / r169).dp)
                    } else {
                        Modifier.requiredSize(width = (cH * r169).dp, height = maxHeight)
                    }
                }
                VideoAspectMode.RATIO_4_3 -> {
                    val r43 = 4f / 3f
                    if (r43 > containerRatio) {
                        Modifier.requiredSize(width = maxWidth, height = (cW / r43).dp)
                    } else {
                        Modifier.requiredSize(width = (cH * r43).dp, height = maxHeight)
                    }
                }
            }
        } else {
            Modifier.fillMaxSize()
        }

        AndroidView(
            modifier = surfaceModifier,
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    isClickable = false
                    isFocusable = false
                    onSurfaceRef(this)
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            controller.attachSurface(holder.surface, width, height)
                        }

                        override fun surfaceChanged(
                            holder: SurfaceHolder,
                            format: Int,
                            width: Int,
                            height: Int,
                        ) {
                            controller.setSurfaceSize(width, height)
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            controller.detachSurface()
                        }
                    })
                }
            },
        )
    }
}
