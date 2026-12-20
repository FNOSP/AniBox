package com.anibox.mobile.ui.home.styles

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 首页轮播进度指示点（对齐桌面端 src/styles/54-spotlight-home.css:941-990 与 54-polaris-hero.css:656-680）：
 * - 未激活态：半透明圆点（#FFFFFF @ 0.38）；
 * - 激活态：平滑伸展为胶囊槽（底槽 #FFFFFF @ 0.24 + 极细内描边 0.16），
 *   内部白色进度条（#FFFFFF @ 0.96）按 cycleDurationMs 从左到右线性填满，与自动轮播节奏完全同步；
 * - 暂停态（手指拖拽 / 切离首页 / 退后台）暂停填充，恢复后归零重新计时；
 * - 支持点击任意指示点直达对应轮播页。
 */
@Composable
internal fun HeroProgressDots(
    count: Int,
    currentPage: Int,
    cycleDurationMs: Int = 8000,
    paused: Boolean = false,
    dotSize: Dp = 4.dp,
    activeWidth: Dp = 22.dp,
    onSelectPage: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (count <= 1) return

    val progress = remember { Animatable(0f) }
    LaunchedEffect(currentPage, count, paused, cycleDurationMs) {
        progress.snapTo(0f)
        if (!paused && cycleDurationMs > 0) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = cycleDurationMs,
                    easing = LinearEasing,
                ),
            )
        }
    }

    val shape = RoundedCornerShape(999.dp)
    val stretchEasing = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val active = currentPage == i
            val width by animateDpAsState(
                targetValue = if (active) activeWidth else dotSize,
                animationSpec = tween(durationMillis = 380, easing = stretchEasing),
                label = "heroDotW",
            )
            val trackColor by animateColorAsState(
                targetValue = Color.White.copy(alpha = if (active) 0.26f else 0.38f),
                animationSpec = tween(durationMillis = 200),
                label = "heroDotBg",
            )

            Box(
                modifier = Modifier
                    .height(dotSize + 10.dp)
                    .padding(vertical = 5.dp)
                    .clickable(
                        enabled = onSelectPage != null,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onSelectPage?.invoke(i) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(width)
                        .height(dotSize)
                        .clip(shape)
                        .background(trackColor)
                        .then(
                            if (active) {
                                Modifier.border(0.6.dp, Color.White.copy(alpha = 0.18f), shape)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    if (active) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = progress.value.coerceIn(0f, 1f)
                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                }
                                .background(Color.White.copy(alpha = 0.96f)),
                        )
                    }
                }
            }
        }
    }
}
