package com.anibox.mobile.ui.components

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.anibox.mobile.device.AppContentMode
import com.anibox.mobile.device.ModeSwitchAnimation
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

class ModeTransitionController internal constructor(
    private val onRequestSwitch: (targetMode: AppContentMode?, origin: Offset?) -> Unit,
) {
    fun switchMode(origin: Offset? = null) {
        onRequestSwitch(null, origin)
    }

    fun switchToMode(targetMode: AppContentMode, origin: Offset? = null) {
        onRequestSwitch(targetMode, origin)
    }
}

val LocalModeTransitionController = staticCompositionLocalOf<ModeTransitionController?> { null }

private val ModeRevealEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * 影视 ↔ 轻小说全局空间切换过渡宿主：
 * - 平时零离屏开销，仅在切换瞬间按需抓取单帧旧画面快照；
 * - 支持两种在设置页可选的切换动效：
 *   1) CIRCULAR_REVEAL：以底部切换球为圆心，圆形波纹平滑揭示新模式；
 *   2) DEPTH_CROSSFADE：旧画面微缩淡出，新模式轻景深浮现。
 */
@Composable
fun ModeTransitionHost(
    animationStyle: ModeSwitchAnimation,
    motionEnabled: Boolean = true,
    onCommitModeChange: (AppContentMode?) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val captureLayer = rememberGraphicsLayer()

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var overlayBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var revealOrigin by remember { mutableStateOf(Offset.Zero) }
    var activeStyle by remember { mutableStateOf(animationStyle) }
    var isAnimating by remember { mutableStateOf(false) }
    var capturingSnapshot by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }

    val latestStyle by rememberUpdatedState(animationStyle)
    val latestMotionEnabled by rememberUpdatedState(motionEnabled)
    val latestCommit by rememberUpdatedState(onCommitModeChange)

    val controller = remember(context) {
        ModeTransitionController { targetMode, explicitOrigin ->
            if (isAnimating) return@ModeTransitionController
            val animatorScale = runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                )
            }.getOrDefault(1f)

            if (!latestMotionEnabled || animatorScale <= 0f || containerSize.width <= 0 || containerSize.height <= 0) {
                latestCommit(targetMode)
                return@ModeTransitionController
            }

            isAnimating = true
            activeStyle = latestStyle
            val anchor = explicitOrigin ?: Offset(
                x = containerSize.width * 0.08f,
                y = containerSize.height * 0.08f,
            )
            revealOrigin = Offset(
                x = anchor.x.coerceIn(0f, containerSize.width.toFloat()),
                y = anchor.y.coerceIn(0f, containerSize.height.toFloat()),
            )

            scope.launch {
                capturingSnapshot = true
                withFrameNanos { }
                val snapshot = runCatching { captureLayer.toImageBitmap() }.getOrNull()
                capturingSnapshot = false
                if (snapshot == null) {
                    isAnimating = false
                    latestCommit(targetMode)
                    return@launch
                }

                try {
                    progress.snapTo(0f)
                    overlayBitmap = snapshot
                    latestCommit(targetMode)
                    withFrameNanos { }
                    val duration = when (activeStyle) {
                        ModeSwitchAnimation.CIRCULAR_REVEAL -> 380
                        ModeSwitchAnimation.DEPTH_CROSSFADE -> 260
                    }
                    progress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = duration,
                            easing = ModeRevealEasing,
                        ),
                    )
                } finally {
                    overlayBitmap = null
                    isAnimating = false
                }
            }
        }
    }

    CompositionLocalProvider(LocalModeTransitionController provides controller) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onSizeChanged { containerSize = it },
        ) {
            val contentModifier = when {
                capturingSnapshot -> Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        captureLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(captureLayer)
                    }
                isAnimating && overlayBitmap != null && activeStyle == ModeSwitchAnimation.DEPTH_CROSSFADE -> {
                    val p = progress.value
                    val incomingScale = 1.022f - 0.022f * p
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = incomingScale
                            scaleY = incomingScale
                            alpha = (0.35f + 0.65f * p).coerceIn(0f, 1f)
                        }
                }
                else -> Modifier.fillMaxSize()
            }

            Box(modifier = contentModifier) {
                content()
            }

            val bmp = overlayBitmap
            if (bmp != null) {
                when (activeStyle) {
                    ModeSwitchAnimation.CIRCULAR_REVEAL -> {
                        val p = progress.value
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val maxRadius = max(
                                max(
                                    hypot(revealOrigin.x, revealOrigin.y),
                                    hypot(size.width - revealOrigin.x, revealOrigin.y),
                                ),
                                max(
                                    hypot(revealOrigin.x, size.height - revealOrigin.y),
                                    hypot(size.width - revealOrigin.x, size.height - revealOrigin.y),
                                ),
                            )
                            val currentRadius = maxRadius * p
                            val holePath = Path().apply {
                                addOval(
                                    Rect(
                                        left = revealOrigin.x - currentRadius,
                                        top = revealOrigin.y - currentRadius,
                                        right = revealOrigin.x + currentRadius,
                                        bottom = revealOrigin.y + currentRadius,
                                    ),
                                )
                            }
                            clipPath(path = holePath, clipOp = ClipOp.Difference) {
                                drawImage(
                                    image = bmp,
                                    dstOffset = IntOffset.Zero,
                                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                                )
                            }
                            if (p in 0.02f..0.96f) {
                                val ringAlpha = (1f - p) * 0.42f
                                drawCircle(
                                    color = Color.White.copy(alpha = ringAlpha),
                                    radius = currentRadius,
                                    center = revealOrigin,
                                    style = Stroke(width = 2.dp.toPx()),
                                )
                            }
                        }
                    }

                    ModeSwitchAnimation.DEPTH_CROSSFADE -> {
                        val p = progress.value
                        val outScale = 1f - 0.032f * p
                        Image(
                            bitmap = bmp,
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = outScale
                                    scaleY = outScale
                                    alpha = (1f - p * 1.25f).coerceIn(0f, 1f)
                                },
                        )
                    }
                }
            }
        }
    }
}
