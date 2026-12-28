package com.anibox.tv.ui.home

import android.os.SystemClock
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 桌面端 `useHeroImmersiveWheel.ts` 同源的 TV 首页「全屏沉浸 ⇄ 停泊展开 ⇄ 片库滚动」双通道状态机：
 * - 通道 1（PointerEventPass.Initial 鼠标滚轮拦截）：在 LazyColumn 消费滚轮之前先行接管，
 *   全屏态滚一下稳稳切入停泊态（0px 误滚）并开启 420ms 防滚飞保护窗；停泊态顶部上滚丝滑弹回全屏；
 *   放行浏览下方片库时，自动钳制模拟器/Windows 多行映射的单步过大滚距并用累加器平滑消化，避免一格滚飞半屏。
 * - 通道 2（NestedScrollConnection 触摸划屏 / 模拟器映射划屏 / Fling 拦截）：
 *   在全屏态、展开防滚飞保护窗、回顶防误冲保护窗内彻底拦住拖动与 Fling 惯性。
 */
@Stable
internal class TvHomeImmersiveScrollController(
    private val listState: LazyListState,
    private val scope: CoroutineScope,
    private val stepPerWheelUnitPx: Float,
    private val maxSingleWheelStepPx: Float,
    private val maxQueuedWheelPx: Float,
    private val onDockedChange: (Boolean) -> Unit,
) {
    var canDock: Boolean = false
    var isDocked: Boolean = false

    private var expandedAtMs: Long = 0L
    private var collapsedAtMs: Long = 0L
    private var reachedTopAtMs: Long = 0L
    private var remainingWheelPx: Float = 0f
    private var wheelScrollJob: Job? = null

    fun isAtTop(): Boolean =
        listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 4

    fun syncDockedState(target: Boolean) {
        val now = SystemClock.uptimeMillis()
        isDocked = target
        if (target) {
            expandedAtMs = now
        } else {
            collapsedAtMs = now
            cancelQueuedWheel()
        }
    }

    fun markReachedTopNow() {
        reachedTopAtMs = SystemClock.uptimeMillis()
    }

    /** 刚切回全屏沉浸态的短暂保护期内，禁止监听逻辑误把残余 offset 重新翻回停泊态。 */
    fun isInCollapseGuard(): Boolean =
        SystemClock.uptimeMillis() - collapsedAtMs < COLLAPSE_GUARD_MS

    private fun isInExpandGuard(now: Long): Boolean =
        now - expandedAtMs < EXPAND_SETTLE_GUARD_MS

    private fun isInReachTopGuard(now: Long): Boolean =
        now - reachedTopAtMs < REACH_TOP_GUARD_MS

    private fun cancelQueuedWheel() {
        wheelScrollJob?.cancel()
        wheelScrollJob = null
        remainingWheelPx = 0f
    }

    private fun triggerExpand(now: Long) {
        cancelQueuedWheel()
        expandedAtMs = now
        isDocked = true
        onDockedChange(true)
    }

    private fun triggerCollapse(now: Long) {
        cancelQueuedWheel()
        collapsedAtMs = now
        isDocked = false
        onDockedChange(false)
    }

    /**
     * 处理鼠标滚轮垂直增量（Compose Android 约定：向下滚 deltaY > 0，向上滚 deltaY < 0）。
     * 返回 true 表示该滚轮事件已由状态机或限幅平滑滚动接管，调用方应 consume 阻止 LazyColumn 直接大步跳跃。
     */
    fun onMouseWheel(deltaY: Float): Boolean {
        if (abs(deltaY) < 0.01f) return false
        val now = SystemClock.uptimeMillis()
        val atTop = isAtTop()

        if (canDock) {
            // 1. 当前全屏沉浸态：向下滚 → 稳稳切入停泊态，0px 误滚；向上滚 → 原地不动
            if (!isDocked) {
                if (deltaY > 0f) {
                    triggerExpand(now)
                }
                return true
            }

            // 2. 停泊态刚落定 420ms 防滚飞保护窗：吞掉同波向下滚轮尾巴；半途反滚向上可立即无缝回全屏
            if (atTop && isInExpandGuard(now)) {
                if (deltaY < 0f) {
                    triggerCollapse(now)
                }
                return true
            }

            // 3. 停泊态处于顶部且向上滚：先过 260ms 回顶防误冲窗，再丝滑弹回全屏沉浸态
            if (atTop && deltaY < 0f) {
                if (!isInReachTopGuard(now)) {
                    triggerCollapse(now)
                }
                return true
            }
        }

        // 4. 放行浏览下方媒体库/海报墙：单次滚轮限幅 + 残余量无缝累加，既不丢快滚又绝不一格飞半屏
        val clampedStep = (deltaY * stepPerWheelUnitPx)
            .coerceIn(-maxSingleWheelStepPx, maxSingleWheelStepPx)
        val sameDirection = remainingWheelPx * clampedStep > 0f
        val targetDelta = ((if (sameDirection) remainingWheelPx else 0f) + clampedStep)
            .coerceIn(-maxQueuedWheelPx, maxQueuedWheelPx)

        // 若从下方滚回顶部且本步将触顶，提前记录回顶保护时间戳，防止紧随其后的滚轮一脚冲回全屏
        if (targetDelta < 0f && listState.firstVisibleItemIndex == 0 &&
            listState.firstVisibleItemScrollOffset <= abs(targetDelta).toInt() + 16
        ) {
            reachedTopAtMs = now
        }

        wheelScrollJob?.cancel()
        remainingWheelPx = targetDelta
        wheelScrollJob = scope.launch {
            var prev = 0f
            try {
                listState.scroll {
                    animate(
                        initialValue = 0f,
                        targetValue = targetDelta,
                        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
                    ) { value, _ ->
                        val step = value - prev
                        prev = value
                        if (abs(step) > 0.01f) {
                            val consumed = scrollBy(step)
                            remainingWheelPx = (remainingWheelPx - step).let { rem ->
                                if (rem * targetDelta <= 0f) 0f else rem
                            }
                            if (targetDelta < 0f && isAtTop() && abs(consumed) < abs(step) * 0.5f) {
                                reachedTopAtMs = SystemClock.uptimeMillis()
                            }
                        }
                    }
                }
            } finally {
                if (abs(prev - targetDelta) < 1f) {
                    remainingWheelPx = 0f
                }
            }
        }
        return true
    }

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (!canDock) return Offset.Zero
            val dy = available.y
            if (abs(dy) < 0.5f) return Offset.Zero
            val now = SystemClock.uptimeMillis()
            val atTop = isAtTop()

            // NestedScroll 坐标系：available.y < 0 代表手指上滑/向下滚动，> 0 代表手指下滑/向上回顶
            if (!isDocked) {
                if (dy < -1.5f) {
                    triggerExpand(now)
                }
                return Offset(0f, dy)
            }

            // 展开保护窗内吞掉同波向下拖尾，稳稳停在「继续观看」
            if (atTop && dy < 0f && isInExpandGuard(now)) {
                return Offset(0f, dy)
            }

            // 停泊态顶部向上滑 → 过 260ms 回顶保护窗后丝滑弹回全屏
            if (atTop && dy > 1.5f) {
                if (!isInReachTopGuard(now)) {
                    triggerCollapse(now)
                }
                return Offset(0f, dy)
            }

            return Offset.Zero
        }

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            if (!canDock) return Offset.Zero
            // 从下方列表滚回撞顶时，记录回顶时刻并吞掉残余量，避免一脚油门冲回全屏
            if (isDocked && available.y > 0.5f && isAtTop()) {
                reachedTopAtMs = SystemClock.uptimeMillis()
                return Offset(0f, available.y)
            }
            return Offset.Zero
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (!canDock) return Velocity.Zero
            val now = SystemClock.uptimeMillis()
            val atTop = isAtTop()
            // 全屏态、展开保护窗内、或停泊顶部的回顶保护窗内：彻底吞掉垂直惯性 Fling
            if (!isDocked || (atTop && (isInExpandGuard(now) || isInReachTopGuard(now)))) {
                return Velocity(0f, available.y)
            }
            return Velocity.Zero
        }
    }

    companion object {
        private const val EXPAND_SETTLE_GUARD_MS = 420L
        private const val REACH_TOP_GUARD_MS = 260L
        private const val COLLAPSE_GUARD_MS = 320L
    }
}

@Composable
internal fun rememberTvHomeImmersiveScrollController(
    listState: LazyListState,
    canDock: Boolean,
    isDocked: Boolean,
    onDockedChange: (Boolean) -> Unit,
): TvHomeImmersiveScrollController {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val stepPerUnitPx = with(density) { 64.dp.toPx() }
    val maxSingleStepPx = with(density) { 128.dp.toPx() }
    val maxQueuedPx = with(density) { 320.dp.toPx() }

    val controller = remember(listState, scope, stepPerUnitPx, maxSingleStepPx, maxQueuedPx) {
        TvHomeImmersiveScrollController(
            listState = listState,
            scope = scope,
            stepPerWheelUnitPx = stepPerUnitPx,
            maxSingleWheelStepPx = maxSingleStepPx,
            maxQueuedWheelPx = maxQueuedPx,
            onDockedChange = onDockedChange,
        )
    }
    controller.canDock = canDock
    controller.isDocked = isDocked
    return controller
}

/**
 * 挂在首页 LazyColumn 的父容器上：
 * - Initial 阶段拦截鼠标滚轮，先于 LazyColumn 完成「全屏 ⇄ 停泊」切态与单格限幅平滑滚动；
 * - NestedScroll 层拦截触摸划屏、模拟器映射划屏与惯性 Fling。
 */
internal fun Modifier.tvHomeImmersiveScroll(
    controller: TvHomeImmersiveScrollController,
): Modifier = this
    .pointerInput(controller) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Scroll) {
                    var deltaY = 0f
                    var deltaX = 0f
                    event.changes.forEach { change ->
                        deltaY += change.scrollDelta.y
                        deltaX += change.scrollDelta.x
                    }
                    // 仅拦截纵向滚轮，横向滚轮交由内部海报行/继续观看行自由使用
                    if (abs(deltaY) > abs(deltaX) * 1.1f && abs(deltaY) >= 0.01f) {
                        if (controller.onMouseWheel(deltaY)) {
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
        }
    }
    .nestedScroll(controller.nestedScrollConnection)
