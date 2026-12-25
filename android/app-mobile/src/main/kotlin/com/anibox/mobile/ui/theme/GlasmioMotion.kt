package com.anibox.mobile.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.exp

/**
 * 全局动效系统（参数对齐 NEORUAA/Glasmio — iOS 27 UIKitCore 真实临界阻尼物理曲线）：
 * - IosNavigation: response=0.30s, damping=1.0, parallax=0.30, duration=350ms
 * - IosSheet: response=0.3441442326s, damping=1.0
 * - IosAlert: duration=404ms, angularFrequency=22.854984
 */
object GlasmioMotion {
    const val NavigationParallax = 0.30f
    const val NavigationDurationMs = 350
    const val TabSwitchDurationMs = 220
    const val SheetDurationMs = 344

    private const val NavAngularFrequency = (2.0 * PI / 0.30)
    private const val AlertAngularFrequency = 22.854984466344746

    /** Glasmio IosNavigation 临界阻尼解析缓动：1 - (1 + ωt) * e^(-ωt) */
    val NavigationEasing = Easing { fraction ->
        when {
            fraction <= 0f -> 0f
            fraction >= 1f -> 1f
            else -> {
                val pos = NavAngularFrequency * (NavigationDurationMs / 1000.0) * fraction
                (1.0 - (1.0 + pos) * exp(-pos)).toFloat().coerceIn(0f, 1f)
            }
        }
    }

    /** Glasmio IosAlert 临界阻尼缓动（用于弹层/浮层微缩放淡入） */
    val AlertEasing = Easing { fraction ->
        when {
            fraction <= 0f -> 0f
            fraction >= 1f -> 1f
            else -> {
                val pos = AlertAngularFrequency * (404 / 1000.0) * fraction
                (1.0 - (1.0 + pos) * exp(-pos)).toFloat().coerceIn(0f, 1f)
            }
        }
    }

    fun navIntOffsetSpec() = tween<IntOffset>(
        durationMillis = NavigationDurationMs,
        easing = NavigationEasing,
    )

    fun navFloatSpec() = tween<Float>(
        durationMillis = NavigationDurationMs,
        easing = NavigationEasing,
    )

    /** iOS 27 Push 进场：从右侧 100% 临界阻尼滑入 + 轻微透明衔接 */
    fun pushEnter(): EnterTransition =
        slideInHorizontally(
            animationSpec = navIntOffsetSpec(),
            initialOffsetX = { fullWidth -> fullWidth },
        ) + fadeIn(tween(durationMillis = 180, easing = NavigationEasing))

    /** iOS 27 Pop 退场：向右侧 100% 临界阻尼滑出 */
    fun popExit(): ExitTransition =
        slideOutHorizontally(
            animationSpec = navIntOffsetSpec(),
            targetOffsetX = { fullWidth -> fullWidth },
        ) + fadeOut(tween(durationMillis = 240, easing = NavigationEasing))

    /** 文件夹/同级页面前进后退双页视差转场（被覆盖页 30% 视差位移） */
    fun levelTransition(forward: Boolean): ContentTransform {
        return if (forward) {
            (slideInHorizontally(navIntOffsetSpec()) { it } +
                fadeIn(tween(180, easing = NavigationEasing)))
                .togetherWith(
                    slideOutHorizontally(navIntOffsetSpec()) { -(it * NavigationParallax).toInt() } +
                        fadeOut(tween(220, easing = NavigationEasing))
                )
        } else {
            (slideInHorizontally(navIntOffsetSpec()) { -(it * NavigationParallax).toInt() } +
                fadeIn(tween(200, easing = NavigationEasing)))
                .togetherWith(
                    slideOutHorizontally(navIntOffsetSpec()) { it } +
                        fadeOut(tween(220, easing = NavigationEasing))
                )
        }
    }

    /** 底部主 Tab 与媒体库 Tab 切换的轻盈微缩放淡入过渡 */
    fun tabSwitchTransition(): ContentTransform =
        (fadeIn(tween(TabSwitchDurationMs, easing = NavigationEasing)) +
            scaleIn(initialScale = 0.985f, animationSpec = tween(TabSwitchDurationMs, easing = NavigationEasing)))
            .togetherWith(
                fadeOut(tween(150, easing = NavigationEasing)) +
                    scaleOut(targetScale = 0.99f, animationSpec = tween(150, easing = NavigationEasing))
            )

    /** 底部悬浮胶囊导航栏进出场（临界阻尼垂直滑入/滑出） */
    fun bottomBarEnter(): EnterTransition =
        slideInVertically(tween(280, easing = NavigationEasing)) { it } +
            fadeIn(tween(200, easing = NavigationEasing))

    fun bottomBarExit(): ExitTransition =
        slideOutVertically(tween(220, easing = NavigationEasing)) { it } +
            fadeOut(tween(160, easing = NavigationEasing))
}

/**
 * Glasmio 风格弹性按压微缩放交互（不拦截 click，仅监听手指按下/抬起驱动物理缩放）。
 */
fun Modifier.glasmioPressScale(
    pressedScale: Float = 0.965f,
): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 620f,
        ),
        label = "glasmioPressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    waitForUpOrCancellation()
                    pressed = false
                }
            }
        }
}

/**
 * 纯图标无底板下拉刷新指示器（去掉白色圆形背景与阴影，仅保留流畅旋转的刷新图标）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransparentRefreshIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    tint: Color = AniBoxColors.palette.text0,
    modifier: Modifier = Modifier,
) {
    val progress = state.distanceFraction.coerceIn(0f, 1.35f)
    val visible = isRefreshing || progress > 0.04f
    if (!visible) return

    // 仅在真正处于刷新态时才启用无限旋转，且在 graphicsLayer 延迟读取，拉动与刷新过程零重组
    val spinAngleState = if (isRefreshing) {
        rememberInfiniteTransition(label = "transparentRefreshSpin").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 820, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "refreshSpinDeg",
        )
    } else {
        null
    }

    val alpha = if (isRefreshing) 1f else (progress / 0.85f).coerceIn(0f, 1f)
    val scale = if (isRefreshing) 1f else (0.55f + 0.45f * progress.coerceAtMost(1f))
    val offsetYPx = if (isRefreshing) 28f else (progress.coerceAtMost(1.25f) * 44f)

    Box(
        modifier = modifier
            .size(36.dp)
            .graphicsLayer {
                translationY = offsetYPx
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = "刷新中",
            tint = tint,
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer {
                    rotationZ = spinAngleState?.value ?: (progress * 260f)
                },
        )
    }
}
