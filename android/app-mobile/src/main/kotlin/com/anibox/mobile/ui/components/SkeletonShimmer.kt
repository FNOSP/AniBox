package com.anibox.mobile.ui.components

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max

/**
 * 全局统一扫光相位源（0f..1f），避免每张海报骨架屏各自创建 InfiniteTransition。
 * 由外部节点按帧写入 FloatState，子骨架仅在 draw 阶段读取，实现零每帧重组与全屏同步扫光。
 */
private val LocalShimmerPhase = compositionLocalOf<MutableFloatState?> { null }

private const val SHIMMER_PERIOD_MS = 1200f

@Composable
fun ProvideGlobalShimmerClock(content: @Composable () -> Unit) {
    val isAppStarted = rememberAppStarted()
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isAppStarted) {
        if (!isAppStarted) return@LaunchedEffect
        val start = SystemClock.uptimeMillis()
        while (true) {
            withFrameNanos {
                val elapsed = (SystemClock.uptimeMillis() - start) % SHIMMER_PERIOD_MS.toLong()
                phase.floatValue = elapsed / SHIMMER_PERIOD_MS
            }
        }
    }
    CompositionLocalProvider(LocalShimmerPhase provides phase, content = content)
}

/**
 * 无独立时钟时，按系统单调时钟取模实时计算相位：
 * - 同屏任意数量的骨架屏天然 100% 同步扫光；
 * - 无骨架屏挂载或退至后台时零协程、零帧回调，杜绝空转耗电。
 */
@Composable
private fun rememberLocalShimmerPhase(): MutableFloatState {
    val shared = LocalShimmerPhase.current
    if (shared != null) return shared
    val isAppStarted = rememberAppStarted()
    val local = remember {
        val ms = SystemClock.uptimeMillis() % SHIMMER_PERIOD_MS.toLong()
        mutableFloatStateOf(ms / SHIMMER_PERIOD_MS)
    }
    LaunchedEffect(isAppStarted) {
        if (!isAppStarted) return@LaunchedEffect
        while (true) {
            withFrameNanos {
                val ms = SystemClock.uptimeMillis() % SHIMMER_PERIOD_MS.toLong()
                local.floatValue = ms / SHIMMER_PERIOD_MS
            }
        }
    }
    return local
}

/**
 * 零每帧重组的深浅自适应扫光骨架屏修饰符。
 * 通过平移预构建的斜向高光带实现 60/120fps 流畅扫光。
 */
@Composable
fun Modifier.skeletonShimmer(isDark: Boolean): Modifier {
    val phaseState = rememberLocalShimmerPhase()
    val baseColor = if (isDark) Color(0xFF1E293B) else Color(0xFFDDE4F0)
    val highlightSoft = if (isDark) Color(0xFF33445E) else Color(0xFFEEF2F9)
    val highlightPeak = if (isDark) Color(0xFF425675) else Color(0xFFFBFCFF)
    val shimmerBrush = remember(isDark) {
        Brush.linearGradient(
            colorStops = arrayOf(
                0f to Color.Transparent,
                0.28f to highlightSoft,
                0.5f to highlightPeak,
                0.72f to highlightSoft,
                1f to Color.Transparent,
            ),
            start = Offset(0f, 0f),
            end = Offset(220f, 70f),
        )
    }
    return this.drawBehind {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@drawBehind
        // 底色
        drawRect(color = baseColor)
        // 扫光带：宽度取容器宽度的 0.65 倍，从左侧完全移出到右侧完全移出
        val bandWidth = max(w * 0.68f, 120f)
        val travel = w + bandWidth * 2f
        val left = -bandWidth + travel * phaseState.floatValue
        val scaleX = bandWidth / 220f
        val scaleY = (h / 70f).coerceAtLeast(1f)
        withTransform({
            translate(left = left, top = 0f)
            scale(scaleX = scaleX, scaleY = scaleY, pivot = Offset.Zero)
        }) {
            drawRect(
                brush = shimmerBrush,
                topLeft = Offset.Zero,
                size = Size(220f, 70f),
            )
        }
    }
}

@Composable
fun SkeletonBox(
    isDark: Boolean,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    shape: Shape = RoundedCornerShape(cornerRadius),
) {
    Box(
        modifier = modifier
            .clip(shape)
            .skeletonShimmer(isDark = isDark),
    )
}
