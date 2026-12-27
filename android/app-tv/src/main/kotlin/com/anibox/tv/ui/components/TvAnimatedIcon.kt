package com.anibox.tv.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import com.anibox.tv.ui.theme.rememberReducedMotion
import kotlinx.coroutines.launch

enum class TvIconMotion {
    BOUNCE,
    WIGGLE,
    SPIN,
    NUDGE_RIGHT,
    HEARTBEAT,
}

/**
 * 与 pqoqubbw/icons (lucide-animated) 动效语义对齐的 TV 端动态图标组件：
 * - 统一以克制、自然的 Apple 弹簧微动效响应焦点切换与点击；
 * - 严格尊重系统减弱动效设置；
 * - 全端严禁使用 Emoji 充当 UI 图标。
 */
@Composable
fun TvAnimatedIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    triggerKey: Any? = null,
    style: TvIconMotion = remember(imageVector.name) { inferStyle(imageVector.name) },
) {
    val reduced = rememberReducedMotion()
    val scale = remember { Animatable(1f) }
    val rotation = remember { Animatable(0f) }
    val shiftX = remember { Animatable(0f) }

    LaunchedEffect(triggerKey, reduced) {
        if (reduced || triggerKey == null || triggerKey == false) return@LaunchedEffect
        when (style) {
            TvIconMotion.BOUNCE -> {
                scale.snapTo(0.88f)
                scale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = 460f,
                    ),
                )
            }
            TvIconMotion.WIGGLE -> {
                launch {
                    rotation.animateTo(
                        targetValue = 0f,
                        animationSpec = keyframes {
                            durationMillis = 360
                            -9f at 90
                            8f at 180
                            -4f at 260
                            0f at 360
                        },
                    )
                }
            }
            TvIconMotion.SPIN -> {
                rotation.snapTo(0f)
                rotation.animateTo(
                    targetValue = 180f,
                    animationSpec = spring(dampingRatio = 0.74f, stiffness = 340f),
                )
                rotation.snapTo(0f)
            }
            TvIconMotion.NUDGE_RIGHT -> {
                shiftX.animateTo(
                    targetValue = 0f,
                    animationSpec = keyframes {
                        durationMillis = 280
                        4f at 110
                        0f at 280
                    },
                )
            }
            TvIconMotion.HEARTBEAT -> {
                scale.animateTo(
                    targetValue = 1f,
                    animationSpec = keyframes {
                        durationMillis = 360
                        1.18f at 90
                        0.94f at 180
                        1.10f at 260
                        1f at 360
                    },
                )
            }
        }
    }

    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
            rotationZ = rotation.value
            translationX = shiftX.value
        },
    )
}

private fun inferStyle(name: String): TvIconMotion {
    val low = name.lowercase()
    return when {
        "setting" in low || "refresh" in low || "sync" in low || "tune" in low -> TvIconMotion.SPIN
        "search" in low || "explore" in low || "compass" in low || "tv" in low -> TvIconMotion.WIGGLE
        "favorite" in low || "heart" in low -> TvIconMotion.HEARTBEAT
        "chevron" in low || "arrowforward" in low || "next" in low -> TvIconMotion.NUDGE_RIGHT
        else -> TvIconMotion.BOUNCE
    }
}
