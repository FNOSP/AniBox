package com.anibox.tv.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import com.anibox.tv.ui.theme.rememberReducedMotion

/**
 * 桌面端放映厅同款右侧竖排进度点（1:1 复刻 `SpotlightDock.tsx` + `54-spotlight-home.css:1182-1279`）：
 * - 默认 `7×7.dp` 圆点 `rgba(255,255,255,0.38)`；
 * - 激活项物理弹簧拉长为 `7×28.dp` 竖向胶囊，底 `rgba(255,255,255,0.24)` + 细白描边，
 *   内部自上而下 `7000ms` 线性填充纯白进度条 `rgba(255,255,255,0.96)`；
 * - TV 端遥控器向右进入进度点栏后，上下键直接步进切换上一部 / 下一部，左键回到操作按钮。
 */
@Composable
internal fun TvSpotlightRailDock(
    count: Int,
    activeIndex: Int,
    cycleKey: Int,
    paused: Boolean,
    onSelect: (Int) -> Unit,
    onStep: (Int) -> Unit,
    onMoveLeft: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (count <= 1) return
    val reduced = rememberReducedMotion()
    var railFocused by remember { mutableStateOf(false) }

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

    val railShape = RoundedCornerShape(999.dp)
    Column(
        modifier = modifier
            .clip(railShape)
            .background(if (railFocused) Color(0x6E6C7382) else Color.Transparent)
            .border(
                width = if (railFocused) 1.2.dp else 0.dp,
                color = if (railFocused) Color.White.copy(alpha = 0.72f) else Color.Transparent,
                shape = railShape,
            )
            .padding(horizontal = 6.dp, vertical = 8.dp)
            .onFocusChanged {
                if (railFocused != it.isFocused) {
                    railFocused = it.isFocused
                    onFocusChange(it.isFocused)
                }
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> {
                        onStep(-1)
                        true
                    }
                    Key.DirectionDown -> {
                        onStep(1)
                        true
                    }
                    Key.DirectionLeft -> {
                        onMoveLeft()
                        true
                    }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        onStep(1)
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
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
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onSelect(i) },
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
