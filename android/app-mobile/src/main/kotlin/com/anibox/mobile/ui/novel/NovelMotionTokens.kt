package com.anibox.mobile.ui.novel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * 1:1 复刻 Wenku8_Flutter `motion_ui.dart:16-39` (`NovelMotion`) 与 `archive_motion.dart` 全套动效常数。
 */
object NovelMotion {
    const val CONTACT_MS = 120
    const val ENTER_MS = 420
    const val EXIT_MS = 320
    const val COVER_FLIGHT_MS = 1000
    const val COVER_RETURN_MS = 840
    const val REVEAL_MS = ENTER_MS
    const val TURN_DURATION_MS = 620
    const val CATEGORY_EXPAND_MS = 320

    /** Curves.easeOutCubic */
    val Ease = CubicBezierEasing(0.33f, 1.0f, 0.68f, 1.0f)

    /** Curves.easeInCubic */
    val Retract = CubicBezierEasing(0.32f, 0.0f, 0.67f, 0.0f)

    /** Curves.easeInOutSine */
    val EaseInOutSine = CubicBezierEasing(0.37f, 0.0f, 0.63f, 1.0f)

    /** Cubic(.2, 1.08, .34, 1) — 轻微过冲回弹落位 */
    val Settle = CubicBezierEasing(0.20f, 1.08f, 0.34f, 1.0f)

    /** SpringDescription(mass: 0.64, stiffness: 270, damping: 19) -> dampingRatio ≈ 0.72 */
    fun <T> settleSpring() = spring<T>(
        dampingRatio = 0.72f,
        stiffness = 420f, // 270 / 0.64 ≈ 421.8
    )

    fun <T> contactSpec() = tween<T>(durationMillis = CONTACT_MS, easing = Ease)
    fun <T> enterSpec() = tween<T>(durationMillis = ENTER_MS, easing = Ease)
    fun <T> exitSpec() = tween<T>(durationMillis = EXIT_MS, easing = Retract)

    /** motion_ui.dart:32-33: sin(t * pi * 3) * (1 - t)^2 */
    fun jelly(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        val rem = 1f - x
        return (sin(x * PI * 3.0) * rem * rem).toFloat()
    }
}

enum class ArchiveRevealAxis { HORIZONTAL, VERTICAL }

/**
 * 1:1 复刻 Wenku8_Flutter `archive_motion.dart:28-64` (`ArchivePart` + `ArchiveReveal`)：
 * - 单次有限时钟驱动的硬裁切 + 轻微位移动效，不重复起 ticker。
 */
@Composable
fun ArchiveRevealBox(
    visible: Boolean = true,
    startFraction: Float = 0.08f,
    endFraction: Float = 0.72f,
    axis: ArchiveRevealAxis = ArchiveRevealAxis.VERTICAL,
    travelX: Dp = 0.dp,
    travelY: Dp = (-6).dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val clock = remember { Animatable(if (visible) 0f else 1f) }
    LaunchedEffect(visible) {
        if (visible) {
            clock.animateTo(1f, tween(NovelMotion.REVEAL_MS, easing = NovelMotion.Ease))
        } else {
            clock.animateTo(0f, tween(NovelMotion.EXIT_MS, easing = NovelMotion.Retract))
        }
    }
    val span = (endFraction - startFraction).coerceAtLeast(0.01f)
    val raw = ((clock.value - startFraction) / span).coerceIn(0f, 1f)
    val progress = NovelMotion.Ease.transform(raw)

    Box(
        modifier = modifier
            .clipToBounds()
            .graphicsLayer {
                alpha = (0.25f + 0.75f * progress).coerceIn(0f, 1f)
                translationX = travelX.toPx() * (1f - progress)
                translationY = travelY.toPx() * (1f - progress)
                if (axis == ArchiveRevealAxis.HORIZONTAL) {
                    scaleX = (0.94f + 0.06f * progress)
                } else {
                    scaleY = (0.96f + 0.04f * progress)
                }
            },
    ) {
        content()
    }
}

/**
 * 1:1 复刻 Wenku8_Flutter `JellyTapSurface`（`reader_tools.dart:1110` 分类卡片与按钮按压果冻弹性）。
 */
@Composable
fun JellyTapSurface(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    pressedScale: Float = 0.96f,
    content: @Composable () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (pressed) {
            tween(NovelMotion.CONTACT_MS, easing = NovelMotion.Ease)
        } else {
            spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 420f)
        },
        label = "jellyTapScale",
    )
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .pointerInput(onClick != null) {
                if (onClick == null) return@pointerInput
                while (true) {
                    awaitPointerEventScope {
                        awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        waitForUpOrCancellation()
                        pressed = false
                    }
                }
            }
            .clickable(
                enabled = onClick != null,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { onClick?.invoke() },
            ),
    ) {
        content()
    }
}

/**
 * 1:1 复刻 Wenku8_Flutter `reader_chrome.dart:102-177` (`ReaderChromeLayer`)：
 * - 用 `NovelMotion.Settle` / `Retract` 驱动位移 + 微缩放，避免对活玻璃层叠多余透明度离屏层。
 */
@Composable
fun ReaderChromeLayer(
    visible: Boolean,
    slideFractionY: Float = 1f,
    scaleFrom: Float = 0.96f,
    paintPadding: PaddingValues = PaddingValues(0.dp),
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (visible) {
            tween(durationMillis = NovelMotion.ENTER_MS, easing = NovelMotion.Settle)
        } else {
            tween(durationMillis = NovelMotion.EXIT_MS, easing = NovelMotion.Retract)
        },
        label = "readerChromeLayer",
    )
    if (progress <= 0.005f && !visible) return
    val clamped = progress.coerceIn(0f, 1.12f)
    val visAlpha = (progress / 0.35f).coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .graphicsLayer {
                alpha = visAlpha
                translationY = size.height * slideFractionY * (1f - clamped)
                val sc = scaleFrom + (1f - scaleFrom) * progress.coerceIn(0f, 1f)
                scaleX = sc
                scaleY = sc
            }
            .padding(paintPadding),
    ) {
        content()
    }
}
