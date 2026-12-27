package com.anibox.tv.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Apple TV 风格动效规范：
 * - 页面进入：250ms ease-out；退出：200ms ease-in；
 * - 焦点缩放与指示器：140-180ms 轻微回弹 Spring，追求 tvOS 的自然顺滑感；
 * - 尊重系统无障碍 ANIMATOR_DURATION_SCALE（减弱动效时降级为快速淡入淡出）。
 */
object TvMotion {
    val EaseOutApple = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val EaseInApple = CubicBezierEasing(0.4f, 0f, 1f, 1f)

    fun isReducedMotion(context: Context): Boolean {
        return runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }

    fun focusScaleSpec(reduced: Boolean) = if (reduced) {
        tween<Float>(durationMillis = 80, easing = EaseOutApple)
    } else {
        spring<Float>(
            dampingRatio = 0.78f,
            stiffness = 460f,
        )
    }

    fun colorSpec(reduced: Boolean) = tween<androidx.compose.ui.graphics.Color>(
        durationMillis = if (reduced) 80 else 150,
        easing = EaseOutApple,
    )

    fun pageTransition(reduced: Boolean): ContentTransform {
        return if (reduced) {
            fadeIn(tween(120)) togetherWith fadeOut(tween(100))
        } else {
            (fadeIn(tween(250, easing = EaseOutApple)) +
                scaleIn(initialScale = 0.985f, animationSpec = tween(250, easing = EaseOutApple))) togetherWith
                fadeOut(tween(200, easing = EaseInApple))
        }
    }

    fun heroBackdropFadeSpec(reduced: Boolean) = tween<Float>(
        durationMillis = if (reduced) 120 else 520,
        easing = EaseOutApple,
    )
}

@Composable
fun rememberReducedMotion(): Boolean {
    val ctx = LocalContext.current
    return remember(ctx) { TvMotion.isReducedMotion(ctx) }
}
