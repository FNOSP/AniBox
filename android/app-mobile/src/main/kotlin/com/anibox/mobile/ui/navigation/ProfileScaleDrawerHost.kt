package com.anibox.mobile.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.spring
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

/**
 * 开源缩放卡片推送侧边抽屉容器：
 * 严格融合并复用以下成熟开源 Jetpack Compose 实现机制：
 * - Google 官方 `android/compose-samples` (`JetLaggedDrawer.kt`)：draw-phase `graphicsLayer` 零重组
 *   缩放（1f -> 0.84f）、动态圆角（0dp -> 28dp）、立体投影与手势拖拽回弹；
 * - `razaghimahdi/Card-Drawer`：极克制空间 3D 景深倾角（rotationY + cameraDistance）增强立体卡片质感；
 * - `stevdza-san/CustomDrawer_JetpackCompose`：主内容卡片退让至右侧充当可点击返回预览卡片。
 *
 * 特性：
 * - 左侧抽屉区域承载完整「我的页面」；
 * - 当「我的页面」打开任意二级全屏设置页（`drawerCoversFullScreen == true`）时，自动将抽屉层提升至
 *   `zIndex = 2f`，使二级设置页 100% 满屏呈现，关闭二级页后无缝回到缩放抽屉态。
 */
@Composable
fun ProfileScaleDrawerHost(
    isOpen: Boolean,
    drawerCoversFullScreen: Boolean,
    gesturesEnabled: Boolean = true,
    onOpenChange: (Boolean) -> Unit,
    drawerContent: @Composable (drawerWidth: Dp, progress: Float) -> Unit,
    mainContent: @Composable (drawerProgress: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Float>()

    val progressAnim = remember { Animatable(0f) }

    LaunchedEffect(isOpen) {
        val target = if (isOpen) 1f else 0f
        if (progressAnim.targetValue != target) {
            progressAnim.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = 0.84f,
                    stiffness = 340f,
                ),
            )
        }
    }

    BackHandler(enabled = isOpen && !drawerCoversFullScreen) {
        onOpenChange(false)
    }

    val backdropBaseColor = if (palette.isDark) Color(0xFF0E131D) else Color(0xFFEAF0FA)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(backdropBaseColor),
    ) {
        val drawerWidthDp = (maxWidth * 0.82f).coerceIn(272.dp, 348.dp)
        val drawerWidthPx = with(density) { drawerWidthDp.toPx() }.coerceAtLeast(1f)
        val p = progressAnim.value.coerceIn(0f, 1f)

        // 1. 抽屉层（平时在底层 zIndex=0，打开全屏二级设置页时提至 zIndex=2 满屏置顶）
        if (isOpen || p > 0.005f || drawerCoversFullScreen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (drawerCoversFullScreen) 2f else 0f)
                    .graphicsLayer {
                        if (!drawerCoversFullScreen) {
                            translationX = lerp(-34.dp.toPx(), 0f, p)
                            val sc = lerp(0.95f, 1f, p)
                            scaleX = sc
                            scaleY = sc
                            alpha = lerp(0.35f, 1f, p)
                        }
                    },
            ) {
                drawerContent(drawerWidthDp, p)
            }
        }

        // 2. 前景主内容层（展开时优雅右移 + 缩放 + 大圆角 + 立体阴影 + 轻微 3D 空间景深倾角）
        val draggableState = rememberDraggableState { deltaPx ->
            if (!isOpen && deltaPx <= 0f) return@rememberDraggableState
            scope.launch {
                val next = (progressAnim.value + deltaPx / drawerWidthPx).coerceIn(0f, 1f)
                progressAnim.snapTo(next)
            }
        }
        val mainCardCorner = (28f * p).dp
        val cardBorderColor = if (palette.isDark) {
            Color.White.copy(alpha = 0.16f * p)
        } else {
            Color.White.copy(alpha = 0.72f * p)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(1f)
                .graphicsLayer {
                    val curP = progressAnim.value.coerceIn(0f, 1f)
                    if (curP > 0.001f) {
                        val scale = lerp(1f, 0.84f, curP)
                        scaleX = scale
                        scaleY = scale
                        // 缩放后视觉左边缘向右偏移了 (1-scale)/2 * width，补偿后确保抽屉右侧边缘精准衔接
                        val scaleShiftCompensation = (1f - scale) * 0.5f * size.width
                        translationX = drawerWidthPx * curP - scaleShiftCompensation * 0.25f
                        rotationY = lerp(0f, -5.5f, curP)
                        cameraDistance = 14f * density.density
                        val cornerPx = lerp(0f, 28.dp.toPx(), curP)
                        shape = RoundedCornerShape(cornerPx)
                        clip = true
                        shadowElevation = lerp(0f, 26.dp.toPx(), curP)
                    }
                }
                .then(
                    if (p > 0.01f) {
                        Modifier
                            .clip(RoundedCornerShape(mainCardCorner))
                            .border(1.dp, cardBorderColor, RoundedCornerShape(mainCardCorner))
                    } else {
                        Modifier
                    },
                )
                .then(
                    if (gesturesEnabled && isOpen && !drawerCoversFullScreen) {
                        Modifier.draggable(
                            state = draggableState,
                            orientation = Orientation.Horizontal,
                            onDragStopped = { velocity ->
                                scope.launch {
                                    val curPx = progressAnim.value * drawerWidthPx
                                    val predicted = decay.calculateTargetValue(curPx, velocity)
                                    val shouldOpen = predicted > drawerWidthPx * 0.45f
                                    onOpenChange(shouldOpen)
                                    progressAnim.animateTo(
                                        targetValue = if (shouldOpen) 1f else 0f,
                                        initialVelocity = velocity / drawerWidthPx,
                                        animationSpec = spring(
                                            dampingRatio = 0.84f,
                                            stiffness = 340f,
                                        ),
                                    )
                                }
                            },
                        )
                    } else {
                        Modifier
                    },
                ),
        ) {
            mainContent(p)

            // 展开态覆盖在缩小主卡片上的轻雾点击拦截层：轻点主卡片任意处立即弹回关闭抽屉
            if (isOpen && !drawerCoversFullScreen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            (if (palette.isDark) Color.Black else Color(0xFF0F172A))
                                .copy(alpha = 0.10f * p),
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onOpenChange(false) },
                        ),
                )
            }
        }
    }
}
