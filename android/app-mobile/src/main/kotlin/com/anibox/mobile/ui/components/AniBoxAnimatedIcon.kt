package com.anibox.mobile.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.launch

/**
 * 与 pqoqubbw/icons (lucide-animated) 动效语义对齐的 Android Compose 图标动效预设。
 *
 * 规则：
 * - 统一以克制、自然的 Apple / pqoqubbw 弹簧微动效为主，避免夸张弹跳；
 * - 当 triggerKey 变化（如 Tab 选中、按钮点击、状态切换、刷新触发）时自动播放一次完整微动效。
 */
enum class IconMotionStyle {
    /** 轻微缩放回弹（Home / Play / Plus / Star / 通用图标） */
    BOUNCE,

    /** 轻微左右摇晃与位移（Search / Bell / Compass / Explore） */
    WIGGLE,

    /** 平滑旋转（Settings / Refresh / Sync） */
    SPIN,

    /** 向上轻跃（Upload / ArrowUp / Expand） */
    NUDGE_UP,

    /** 向右轻推（Send / ArrowRight / ChevronRight） */
    NUDGE_RIGHT,

    /** 双跳脉冲（Heart / Favorite / Like） */
    HEARTBEAT,
}

/**
 * AniBox 手机端统一动态图标组件（对齐 pqoqubbw/icons 动效语义）。
 *
 * @param imageVector 矢量图标（Material Rounded / Lucide 同源矢量）
 * @param contentDescription 无障碍描述
 * @param modifier 修饰符
 * @param tint 图标着色
 * @param triggerKey 动效触发键：值变化且不为 false / null 时触发一次动效
 * @param style 动效风格（默认按图标名称自动推断，也可显式指定）
 */
@Composable
fun AniBoxAnimatedIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    triggerKey: Any? = null,
    style: IconMotionStyle = remember(imageVector.name) { inferIconMotionStyle(imageVector.name) },
) {
    val scale = remember { Animatable(1f) }
    val rotation = remember { Animatable(0f) }
    val translationX = remember { Animatable(0f) }
    val translationY = remember { Animatable(0f) }

    LaunchedEffect(triggerKey) {
        if (triggerKey == null || triggerKey == false) return@LaunchedEffect
        when (style) {
            IconMotionStyle.BOUNCE -> {
                scale.snapTo(0.86f)
                scale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = 460f,
                    ),
                )
            }

            IconMotionStyle.WIGGLE -> {
                launch {
                    rotation.animateTo(
                        targetValue = 0f,
                        animationSpec = keyframes {
                            durationMillis = 420
                            -10f at 90
                            9f at 190
                            -5f at 290
                            0f at 420
                        },
                    )
                }
                launch {
                    translationY.animateTo(
                        targetValue = 0f,
                        animationSpec = keyframes {
                            durationMillis = 420
                            -4f at 120
                            0f at 420
                        },
                    )
                }
            }

            IconMotionStyle.SPIN -> {
                rotation.snapTo(0f)
                rotation.animateTo(
                    targetValue = 180f,
                    animationSpec = spring(
                        dampingRatio = 0.72f,
                        stiffness = 320f,
                    ),
                )
                rotation.snapTo(0f)
            }

            IconMotionStyle.NUDGE_UP -> {
                translationY.animateTo(
                    targetValue = 0f,
                    animationSpec = keyframes {
                        durationMillis = 320
                        -6f at 110
                        0f at 320
                    },
                )
            }

            IconMotionStyle.NUDGE_RIGHT -> {
                translationX.animateTo(
                    targetValue = 0f,
                    animationSpec = keyframes {
                        durationMillis = 320
                        5f at 110
                        0f at 320
                    },
                )
            }

            IconMotionStyle.HEARTBEAT -> {
                scale.animateTo(
                    targetValue = 1f,
                    animationSpec = keyframes {
                        durationMillis = 460
                        1.18f at 110
                        0.96f at 220
                        1.12f at 330
                        1f at 460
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
            this.translationX = translationX.value
            this.translationY = translationY.value
        },
    )
}

/**
 * 根据 ImageVector 名称自动匹配 pqoqubbw/icons 对应动效语义。
 */
fun inferIconMotionStyle(iconName: String): IconMotionStyle {
    val lower = iconName.lowercase()
    return when {
        "search" in lower || "bell" in lower || "notifications" in lower || "explore" in lower ->
            IconMotionStyle.WIGGLE
        "settings" in lower || "refresh" in lower || "sync" in lower || "autorenew" in lower ->
            IconMotionStyle.SPIN
        "favorite" in lower || "heart" in lower ->
            IconMotionStyle.HEARTBEAT
        "upload" in lower || "arrowup" in lower || "expandless" in lower ->
            IconMotionStyle.NUDGE_UP
        "send" in lower || "arrowforward" in lower || "chevronright" in lower ->
            IconMotionStyle.NUDGE_RIGHT
        else -> IconMotionStyle.BOUNCE
    }
}
