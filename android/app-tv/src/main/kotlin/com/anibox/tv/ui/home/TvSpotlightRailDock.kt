package com.anibox.tv.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.anibox.tv.ui.theme.rememberReducedMotion

/**
 * 首页右侧竖排轮播进度指示条（纯视觉展示，彻底禁用遥控器聚焦，绝不抢占方向键焦点）：
 * - 默认 `9×9.dp` 圆点 `rgba(255,255,255,0.38)`；
 * - 激活项物理弹簧拉长为 `9×36.dp` 竖向胶囊，内部自上而下按自动轮播周期填充纯白进度条。
 */
@Composable
internal fun TvSpotlightRailDock(
    count: Int,
    activeIndex: Int,
    cycleKey: Int,
    paused: Boolean,
    modifier: Modifier = Modifier,
) {
    if (count <= 1) return
    val reduced = rememberReducedMotion()

    val progressAnim = remember(cycleKey) { Animatable(0f) }
    LaunchedEffect(cycleKey, paused, reduced) {
        if (reduced) {
            progressAnim.snapTo(1f)
            return@LaunchedEffect
        }
        if (paused) {
            progressAnim.stop()
        } else {
            val remainingFrac = (1f - progressAnim.value).coerceIn(0f, 1f)
            val remainMs = (TvSpotlightMetrics.AutoCycleMs * remainingFrac).toInt().coerceAtLeast(16)
            progressAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = remainMs, easing = LinearEasing),
            )
        }
    }

    Column(
        modifier = modifier
            .focusProperties { canFocus = false }
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        for (i in 0 until count) {
            val active = i == activeIndex
            val dotHeight by animateDpAsState(
                targetValue = if (active) 36.dp else 9.dp,
                animationSpec = if (reduced) {
                    tween(1)
                } else {
                    spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)
                },
                label = "sphot_dot_h_$i",
            )
            val dotShape = RoundedCornerShape(999.dp)
            Box(
                modifier = Modifier
                    .width(9.dp)
                    .height(dotHeight)
                    .clip(dotShape)
                    .background(
                        if (active) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.38f),
                    )
                    .then(
                        if (active) {
                            Modifier.border(0.8.dp, Color.White.copy(alpha = 0.18f), dotShape)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                if (active) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .fillMaxHeight(progressAnim.value.coerceIn(0f, 1f))
                            .clip(dotShape)
                            .background(Color.White.copy(alpha = 0.96f)),
                    )
                }
            }
        }
    }
}
