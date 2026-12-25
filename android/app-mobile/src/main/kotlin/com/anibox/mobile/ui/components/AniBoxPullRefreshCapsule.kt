package com.anibox.mobile.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.delay

enum class PullRefreshFeedback {
    NONE,
    SUCCESS,
    ERROR,
}

/**
 * 自定义下拉刷新液态玻璃胶囊：
 * - 实时绘制圆形进度环；
 * - 拉过阈值时触发轻触觉提示并切换为「松手刷新」；
 * - 刷新中平滑旋转，结束后短暂展示成功打勾或错误状态后淡出。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AniBoxPullRefreshCapsule(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    feedback: PullRefreshFeedback = PullRefreshFeedback.NONE,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val palette = AniBoxColors.palette
    val fraction = state.distanceFraction.coerceIn(0f, 1.25f)
    val armed = !isRefreshing && fraction >= 1f
    var wasArmed by remember { mutableStateOf(false) }
    var visibleFeedback by remember { mutableStateOf(PullRefreshFeedback.NONE) }

    LaunchedEffect(armed) {
        if (armed && !wasArmed) {
            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
        }
        wasArmed = armed
    }

    LaunchedEffect(feedback) {
        if (feedback != PullRefreshFeedback.NONE) {
            visibleFeedback = feedback
            AniBoxHaptics.trigger(
                context,
                if (feedback == PullRefreshFeedback.SUCCESS) HapticEvent.SUCCESS else HapticEvent.ERROR,
                view,
            )
            delay(950)
            visibleFeedback = PullRefreshFeedback.NONE
        }
    }

    val show = isRefreshing || fraction > 0.08f || visibleFeedback != PullRefreshFeedback.NONE

    val label = when {
        isRefreshing -> "正在刷新"
        visibleFeedback == PullRefreshFeedback.SUCCESS -> "已刷新"
        visibleFeedback == PullRefreshFeedback.ERROR -> "刷新失败"
        armed -> "松手刷新"
        else -> "下拉刷新"
    }

    val ringColor = when (visibleFeedback) {
        PullRefreshFeedback.SUCCESS -> Color(0xFF30D158)
        PullRefreshFeedback.ERROR -> Color(0xFFFF453A)
        PullRefreshFeedback.NONE -> palette.accent
    }

    AnimatedVisibility(
        visible = show,
        enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { -it / 2 },
        exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 2 },
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 10.dp),
    ) {
        // 仅在胶囊可见且真正处于刷新态时才启动无限旋转，并延迟在绘制/图层阶段读取，静止零重组、零 VSync 唤醒
        val spinAngleState = if (isRefreshing) {
            rememberInfiniteTransition(label = "pull_refresh_spin").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 850, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "pull_refresh_angle",
            )
        } else {
            null
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .liquidGlassSurface(
                    cornerRadius = 999.dp,
                    isDark = palette.isDark,
                    strong = true,
                )
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier.size(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(24.dp)) {
                    val stroke = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(
                        color = ringColor.copy(alpha = 0.2f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = stroke,
                    )
                    val sweep = when {
                        visibleFeedback != PullRefreshFeedback.NONE -> 360f
                        isRefreshing -> 250f
                        else -> (fraction.coerceAtMost(1f) * 360f)
                    }
                    val spin = spinAngleState?.value ?: 0f
                    val start = if (isRefreshing) spin - 90f else -90f
                    drawArc(
                        color = ringColor,
                        startAngle = start,
                        sweepAngle = sweep,
                        useCenter = false,
                        style = stroke,
                    )
                }
                when (visibleFeedback) {
                    PullRefreshFeedback.SUCCESS -> Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = ringColor,
                        modifier = Modifier.size(14.dp),
                    )
                    PullRefreshFeedback.ERROR -> Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = ringColor,
                        modifier = Modifier.size(14.dp),
                    )
                    PullRefreshFeedback.NONE -> Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = ringColor,
                        modifier = Modifier
                            .size(13.dp)
                            .graphicsLayer {
                                rotationZ = if (isRefreshing) (spinAngleState?.value ?: 0f) else fraction.coerceAtMost(1f) * 180f
                            },
                    )
                }
            }
            Text(
                text = label,
                color = palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
