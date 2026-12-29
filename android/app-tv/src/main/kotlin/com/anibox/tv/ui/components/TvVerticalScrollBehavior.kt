package com.anibox.tv.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * TV 遥控器竖向滚动安全缓冲规范（统一替代默认 0dp 擦边停靠）：
 * - 顶部保留 [topMargin]：聚焦元素回滚时确保上方区块标题 / 返回钮 / 顶栏净空完整露出，绝不钻进顶栏下方；
 * - 底部保留 [bottomMargin]：聚焦元素下滚时确保卡片外标题、简介与底部留白完整托进视口，绝不贴底被截断。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberTvVerticalBringIntoViewSpec(
    topMargin: Dp = 84.dp,
    bottomMargin: Dp = 104.dp,
): BringIntoViewSpec {
    val density = LocalDensity.current
    val topPx = with(density) { topMargin.toPx() }
    val bottomPx = with(density) { bottomMargin.toPx() }
    return remember(topPx, bottomPx) {
        TvVerticalSafeMarginBringIntoViewSpec(
            topMarginPx = topPx,
            bottomMarginPx = bottomPx,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
internal class TvVerticalSafeMarginBringIntoViewSpec(
    private val topMarginPx: Float,
    private val bottomMarginPx: Float,
) : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float {
        if (containerSize <= 0f) return 0f
        // 元素本身高于或接近整个视口时，优先把顶边温和对齐到视口内，避免来回拉扯抖动
        if (size >= containerSize - 8f) {
            return when {
                offset < 0f -> offset
                offset + size > containerSize -> (offset + size) - containerSize
                else -> 0f
            }
        }
        val availableSlack = (containerSize - size).coerceAtLeast(0f)
        val totalRequested = topMarginPx + bottomMarginPx
        val scale = if (totalRequested > availableSlack && totalRequested > 0f) {
            availableSlack / totalRequested
        } else {
            1f
        }
        val safeTop = topMarginPx * scale
        val safeBottom = containerSize - bottomMarginPx * scale
        val trailingEdge = offset + size
        return when {
            offset < safeTop -> offset - safeTop
            trailingEdge > safeBottom -> trailingEdge - safeBottom
            else -> 0f
        }
    }
}

/**
 * 遥控器边缘补滚纯决策结果：
 * - 当容器可滚动且 [focusManager.moveFocus] 已成功完成 1 次移焦时，[consumed] 必须为 true，
 *   严禁返回 false 让 Compose FocusOwner 再次执行第二次 moveFocus 引发「按 1 次跳过 2 行」缺陷。
 */
internal data class TvDpadEdgeScrollDecision(
    val consumed: Boolean,
    val shouldEdgeScroll: Boolean,
)

internal fun resolveDpadEdgeScrollDecision(
    canScrollInDirection: Boolean,
    moveFocusSucceeded: () -> Boolean,
): TvDpadEdgeScrollDecision {
    if (!canScrollInDirection) {
        return TvDpadEdgeScrollDecision(consumed = false, shouldEdgeScroll = false)
    }
    val moved = moveFocusSucceeded()
    return TvDpadEdgeScrollDecision(
        consumed = true,
        shouldEdgeScroll = !moved,
    )
}

/**
 * 遥控器边缘补滚兜底（针对 LazyColumn）：
 * 当焦点已在最顶/最底可聚焦项，无法继续转移焦点但容器顶部或底部仍有留白/不可聚焦内容未露出时，
 * 拦截未被子焦点消费的 Up/Down 键并平滑滚动至绝对顶端或底端，让遥控器与鼠标滚轮一样能看到全部内容。
 */
fun Modifier.tvDpadEdgeScroll(
    listState: LazyListState,
    stepDp: Dp = 200.dp,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val stepPx = with(LocalDensity.current) { stepDp.toPx() }

    onKeyEvent { ev ->
        if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (ev.key) {
            Key.DirectionUp -> {
                val decision = resolveDpadEdgeScrollDecision(
                    canScrollInDirection = listState.canScrollBackward,
                    moveFocusSucceeded = { focusManager.moveFocus(FocusDirection.Up) },
                )
                if (decision.shouldEdgeScroll) {
                    scope.launch {
                        if (listState.firstVisibleItemIndex <= 1 && listState.firstVisibleItemScrollOffset <= stepPx.toInt()) {
                            listState.animateScrollToItem(0, 0)
                        } else {
                            listState.animateScrollBy(-stepPx)
                        }
                    }
                }
                decision.consumed
            }
            Key.DirectionDown -> {
                val decision = resolveDpadEdgeScrollDecision(
                    canScrollInDirection = listState.canScrollForward,
                    moveFocusSucceeded = { focusManager.moveFocus(FocusDirection.Down) },
                )
                if (decision.shouldEdgeScroll) {
                    scope.launch { listState.animateScrollBy(stepPx) }
                }
                decision.consumed
            }
            else -> false
        }
    }
}

/**
 * 遥控器边缘补滚兜底（针对 LazyVerticalGrid）：
 * - 当网格向下滚动导致上方前几排被回收（`firstVisibleItemIndex > 0`）时，若在首排可见项继续按上键，
 *   优先在预览阶段向上滚回前排露出上一排卡片，避免焦点提前逃逸到顶栏或分组栏而永远走不回前几排；
 * - 触顶或触底无法继续移焦但仍有留白时，补滚至绝对顶端或底端。
 */
fun Modifier.tvDpadEdgeScroll(
    gridState: LazyGridState,
    stepDp: Dp = 200.dp,
    focusedItemIndexProvider: (() -> Int)? = null,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val stepPx = with(LocalDensity.current) { stepDp.toPx() }

    this
        .onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown || ev.key != Key.DirectionUp) return@onPreviewKeyEvent false
            if (gridState.firstVisibleItemIndex <= 0) return@onPreviewKeyEvent false
            val focusedIdx = focusedItemIndexProvider?.invoke() ?: return@onPreviewKeyEvent false
            val visible = gridState.layoutInfo.visibleItemsInfo
            if (focusedIdx < 0 || visible.isEmpty()) return@onPreviewKeyEvent false
            val minY = visible.minOf { it.offset.y }
            val inTopVisibleRow = visible.any { it.index == focusedIdx && it.offset.y <= minY + 24 }
            if (!inTopVisibleRow) return@onPreviewKeyEvent false

            // 处于当前视口最顶排且上方仍有被回收的前排：先滚出上一排再自动上移焦点，1键1排丝滑回顶，杜绝提前飞进顶栏！
            val rowHeight = visible.firstOrNull { it.index == focusedIdx }?.size?.height?.toFloat()
                ?.takeIf { it > 40f } ?: stepPx
            scope.launch {
                gridState.animateScrollBy(-(rowHeight + 36f))
                focusManager.moveFocus(FocusDirection.Up)
            }
            true
        }
        .onKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
            when (ev.key) {
                Key.DirectionUp -> {
                    val decision = resolveDpadEdgeScrollDecision(
                        canScrollInDirection = gridState.canScrollBackward,
                        moveFocusSucceeded = { focusManager.moveFocus(FocusDirection.Up) },
                    )
                    if (decision.shouldEdgeScroll) {
                        scope.launch {
                            if (gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset <= stepPx.toInt()) {
                                gridState.animateScrollToItem(0, 0)
                            } else {
                                gridState.animateScrollBy(-stepPx)
                            }
                        }
                    }
                    decision.consumed
                }
                Key.DirectionDown -> {
                    val decision = resolveDpadEdgeScrollDecision(
                        canScrollInDirection = gridState.canScrollForward,
                        moveFocusSucceeded = { focusManager.moveFocus(FocusDirection.Down) },
                    )
                    if (decision.shouldEdgeScroll) {
                        scope.launch { gridState.animateScrollBy(stepPx) }
                    }
                    decision.consumed
                }
                else -> false
            }
        }
}

/**
 * 遥控器边缘补滚兜底（针对 ScrollState，如「我的」设置右侧面板）。
 */
fun Modifier.tvDpadEdgeScroll(
    scrollState: ScrollState,
    stepDp: Dp = 200.dp,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val stepPx = with(LocalDensity.current) { stepDp.toPx() }

    onKeyEvent { ev ->
        if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (ev.key) {
            Key.DirectionUp -> {
                val decision = resolveDpadEdgeScrollDecision(
                    canScrollInDirection = scrollState.value > 0,
                    moveFocusSucceeded = { focusManager.moveFocus(FocusDirection.Up) },
                )
                if (decision.shouldEdgeScroll) {
                    scope.launch {
                        scrollState.animateScrollTo((scrollState.value - stepPx.toInt()).coerceAtLeast(0))
                    }
                }
                decision.consumed
            }
            Key.DirectionDown -> {
                val decision = resolveDpadEdgeScrollDecision(
                    canScrollInDirection = scrollState.value < scrollState.maxValue,
                    moveFocusSucceeded = { focusManager.moveFocus(FocusDirection.Down) },
                )
                if (decision.shouldEdgeScroll) {
                    scope.launch {
                        scrollState.animateScrollTo(
                            (scrollState.value + stepPx.toInt()).coerceAtMost(scrollState.maxValue),
                        )
                    }
                }
                decision.consumed
            }
            else -> false
        }
    }
}
