package com.anibox.mobile.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 主题切换动画控制器：触发 Telegram 风格圆形揭示（Circular Reveal）过渡。
 */
class ThemeTransitionController internal constructor(
    private val onRequestToggle: (origin: Offset?) -> Unit,
) {
    /**
     * 触发主题切换。
     * @param origin 扩散圆心（相对根容器坐标）；传 null 时自动使用最近一次触摸点或屏幕默认锚点。
     */
    fun toggle(origin: Offset? = null) {
        onRequestToggle(origin)
    }
}

val LocalThemeTransitionController = staticCompositionLocalOf<ThemeTransitionController?> { null }

private val ThemeRevealEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private const val ThemeRevealDurationMs = 460

/**
 * 基于 Compose GraphicsLayer 快照的全屏主题切换容器：
 * 1. 切换前截取当前旧主题画面为 ImageBitmap，单棵 UI 树零重复组合、零状态丢失；
 * 2. 立即切换底层为新主题，顶层以手指点击点为圆心通过 ClipOp.Difference 圆形镂空扩散揭示新主题；
 * 3. 自动遵循系统无障碍「移除动画」(ANIMATOR_DURATION_SCALE == 0) 设置。
 */
@Composable
fun ThemeTransitionHost(
    isDark: Boolean,
    onCommitThemeToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val captureLayer = rememberGraphicsLayer()

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var lastPointerOrigin by remember { mutableStateOf<Offset?>(null) }
    var overlayBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var revealOrigin by remember { mutableStateOf(Offset.Zero) }
    var targetWillBeDark by remember { mutableStateOf(isDark) }
    var isAnimating by remember { mutableStateOf(false) }
    var capturingSnapshot by remember { mutableStateOf(false) }
    val revealProgress = remember { Animatable(0f) }

    val currentIsDark by rememberUpdatedState(isDark)
    val currentCommitToggle by rememberUpdatedState(onCommitThemeToggle)

    val controller = remember(context) {
        ThemeTransitionController { explicitOrigin ->
            if (isAnimating) return@ThemeTransitionController

            val animatorScale = runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                )
            }.getOrDefault(1f)

            if (animatorScale <= 0f || containerSize.width <= 0 || containerSize.height <= 0) {
                currentCommitToggle()
                return@ThemeTransitionController
            }

            isAnimating = true
            val anchor = explicitOrigin
                ?: lastPointerOrigin
                ?: Offset(containerSize.width * 0.5f, containerSize.height * 0.35f)
            revealOrigin = Offset(
                x = anchor.x.coerceIn(0f, containerSize.width.toFloat()),
                y = anchor.y.coerceIn(0f, containerSize.height.toFloat()),
            )
            targetWillBeDark = !currentIsDark

            scope.launch {
                // 按需开启单帧录制，平时完全不走 captureLayer 离屏渲染，消除常驻每帧开销
                capturingSnapshot = true
                withFrameNanos { }
                val snapshot = runCatching { captureLayer.toImageBitmap() }.getOrNull()
                capturingSnapshot = false
                if (snapshot == null) {
                    isAnimating = false
                    currentCommitToggle()
                    return@launch
                }

                try {
                    revealProgress.snapTo(0f)
                    overlayBitmap = snapshot
                    currentCommitToggle()
                    // 等待新主题完成首帧布局与绘制后再开始扩散，避免首帧闪烁
                    withFrameNanos { }
                    revealProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = ThemeRevealDurationMs,
                            easing = ThemeRevealEasing,
                        ),
                    )
                } finally {
                    overlayBitmap = null
                    isAnimating = false
                }
            }
        }
    }

    CompositionLocalProvider(LocalThemeTransitionController provides controller) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onSizeChanged { containerSize = it }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                            val down = event.changes.firstOrNull { it.pressed }
                            if (down != null) {
                                lastPointerOrigin = down.position
                            }
                        }
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (capturingSnapshot) {
                            Modifier.drawWithContent {
                                captureLayer.record {
                                    this@drawWithContent.drawContent()
                                }
                                drawLayer(captureLayer)
                            }
                        } else {
                            Modifier
                        }
                    ),
            ) {
                content()
            }

            val snapshot = overlayBitmap
            if (snapshot != null) {
                val progress = revealProgress.value.coerceIn(0f, 1f)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val ox = revealOrigin.x
                    val oy = revealOrigin.y
                    val maxRadius = max(
                        max(hypot(ox, oy), hypot(w - ox, oy)),
                        max(hypot(ox, h - oy), hypot(w - ox, h - oy)),
                    )
                    val radius = maxRadius * progress
                    val dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1))

                    if (radius <= 0.5f) {
                        drawImage(image = snapshot, dstSize = dstSize)
                    } else {
                        val revealPath = Path().apply {
                            addOval(
                                Rect(
                                    left = ox - radius,
                                    top = oy - radius,
                                    right = ox + radius,
                                    bottom = oy + radius,
                                ),
                            )
                        }
                        clipPath(path = revealPath, clipOp = ClipOp.Difference) {
                            drawImage(image = snapshot, dstSize = dstSize)
                        }

                        // 克制的边缘柔光轮廓，平滑明暗交界过渡
                        val ringAlpha = ((1f - progress) * 0.14f).coerceIn(0f, 0.14f)
                        if (ringAlpha > 0.005f) {
                            drawCircle(
                                color = if (targetWillBeDark) {
                                    Color(0xFF6B8FFF).copy(alpha = ringAlpha)
                                } else {
                                    Color.White.copy(alpha = ringAlpha * 1.4f)
                                },
                                radius = radius,
                                center = Offset(ox, oy),
                                style = Stroke(width = 1.5.dp.toPx()),
                            )
                        }
                    }
                }
            }
        }
    }
}
