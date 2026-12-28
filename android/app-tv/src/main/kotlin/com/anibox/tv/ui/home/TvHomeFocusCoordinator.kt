package com.anibox.tv.ui.home

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.anibox.tv.ui.theme.TvMetrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 首页遥控器行级焦点与滚动协调器（彻底解决「拉到底后往上走不回去」「继续观看按 Down 卡死」「斜飞全部按钮/顶栏截胡」）：
 * - 为首页每一逻辑行（Hero 操作区 / 继续观看方框 / 媒体库快捷入口 / 各片库海报行）分配稳定的 [FocusRequester]；
 * - 严格按真实焦点回执（[focusedRowKey]）与可视区域检查（[isRowComfortablyVisible]）决定是否先滚动再落焦，
 *   彻底消灭 LazyColumn prefetch 节点导致的 `requestFocus()` 假阳性卡死；
 * - 目标行滚入视口时统一预留顶栏安全负偏移（`-topSafeOffsetPx`），保证标题与卡片完整露在悬浮顶栏之下；
 * - 当手势/滚轮将原本聚焦项滑出视口回收后，通过 [focusCurrentVisibleRow] 自动把焦点恢复到当前视口最完整可见的行。
 */
@Stable
internal class TvHomeFocusCoordinator(
    private val listState: LazyListState,
    private val scope: CoroutineScope,
    private val topSafeOffsetPx: Int,
    val topNavFocusRequester: FocusRequester?,
    val heroPlayFocusRequester: FocusRequester,
    val continueRowFocusRequester: FocusRequester,
    val libraryRowFocusRequester: FocusRequester,
) {
    private val shelfFocusMap = HashMap<String, FocusRequester>()
    private val lastFocusedIndexMap = HashMap<String, Int>()
    private var navJob: Job? = null

    var hasHero: Boolean = false
    var hasContinue: Boolean = false
    var hasLibraryRow: Boolean = false
    var shelfGuids: List<String> = emptyList()
    var isHeroDocked: Boolean = false
    var onDockedChange: (Boolean) -> Unit = {}
    var onPrepareLeaveHeroStage: () -> Unit = {}

    /** 当前实际持有焦点的逻辑行标识（由各行叶子节点 onFocusChanged 真实回传，杜绝假阳性）。 */
    var focusedRowKey: String? = null
        private set

    val isNavigating: Boolean
        get() = navJob?.isActive == true

    fun isScrolledBelowTop(): Boolean =
        listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 12

    fun reportRowFocused(rowKey: String, focused: Boolean) {
        if (focused) {
            focusedRowKey = rowKey
        } else if (focusedRowKey == rowKey) {
            focusedRowKey = null
        }
    }

    fun shelfFocusRequester(libGuid: String): FocusRequester =
        shelfFocusMap.getOrPut(libGuid) { FocusRequester() }

    /** 记录某行最近一次聚焦的卡片索引（跨越 LazyColumn 回收保留，回来时精准还原）。 */
    fun rememberRowFocusIndex(rowKey: String, index: Int) {
        if (index >= 0) {
            lastFocusedIndexMap[rowKey] = index
        }
    }

    fun lastRowFocusIndex(rowKey: String): Int = lastFocusedIndexMap[rowKey] ?: 0

    /** 计算某逻辑行在 LazyColumn 中的真实 itemIndex。 */
    private fun heroItemIndex(): Int = 0
    private fun libraryItemIndex(): Int = when {
        hasHero -> 1
        hasContinue -> 2 // spacer(0) + continue(1) + lib(2)
        else -> 1        // spacer(0) + lib(1)
    }

    private fun shelfItemIndex(shelfPos: Int): Int {
        val base = if (hasLibraryRow) libraryItemIndex() + 1 else libraryItemIndex()
        return base + shelfPos
    }

    private fun scrollOffsetForItem(itemIndex: Int): Int =
        if (itemIndex <= 0) 0 else -topSafeOffsetPx

    /** 判断目标 LazyColumn 项是否已完整处于顶栏下方与底边之上的安全可视区内。 */
    private fun isRowComfortablyVisible(itemIndex: Int): Boolean {
        if (itemIndex <= 0) {
            return listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 6
        }
        val layoutInfo = listState.layoutInfo
        val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == itemIndex } ?: return false
        val viewportHeight = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
        if (viewportHeight <= 0) return false
        val topOk = info.offset >= topSafeOffsetPx - 28
        val bottomOk = info.offset + info.size <= viewportHeight - 12
        return topOk && bottomOk
    }

    /**
     * 安全把焦点移至目标 LazyColumn 项对应的 [FocusRequester]：
     * 1. 若目标行不在安全可视区（例如尚未进入视口、被 LazyColumn 回收、被 prefetch 但未 place、或被顶栏遮挡），
     *    先平滑滚动到安全位置；
     * 2. 随后循环请求焦点，并以真实焦点回执 `focusedRowKey == targetRowKey` 作为成功判据，最多重试 10 帧，
     *    中途必要时强制 `scrollToItem` 校正，确保 100% 命中高亮。
     */
    private fun focusListTarget(
        itemIndex: Int,
        targetRowKey: String,
        requester: FocusRequester,
        forceScrollFirst: Boolean = false,
        beforeScroll: (() -> Unit)? = null,
    ) {
        navJob?.cancel()
        navJob = scope.launch {
            beforeScroll?.invoke()
            val safeIndex = itemIndex.coerceAtLeast(0)
            val targetOffset = scrollOffsetForItem(safeIndex)

            if (forceScrollFirst || !isRowComfortablyVisible(safeIndex)) {
                runCatching { listState.animateScrollToItem(safeIndex, targetOffset) }
                // 防止动画偶发被打断停在半山腰：回顶目标强制校验并锁死到绝对顶部 (0, 0)
                if (safeIndex == 0 && (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 2)) {
                    runCatching { listState.scrollToItem(0, 0) }
                }
            }

            for (attempt in 0 until 10) {
                tryRequest(requester)
                delay(if (attempt == 0) 24L else 34L)
                if (focusedRowKey == targetRowKey) {
                    if (safeIndex == 0 && (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 2)) {
                        runCatching { listState.scrollToItem(0, 0) }
                    }
                    return@launch
                }
                if (attempt == 2 || attempt == 5) {
                    runCatching { listState.scrollToItem(safeIndex, targetOffset) }
                }
            }
        }
    }

    private fun tryRequest(requester: FocusRequester): Boolean =
        runCatching {
            requester.requestFocus()
            true
        }.getOrDefault(false)

    /** Hero 操作区按 Up → 稳达顶部悬浮导航栏当前标签。 */
    fun moveFromHeroUp(): Boolean {
        val nav = topNavFocusRequester ?: return false
        navJob?.cancel()
        return tryRequest(nav)
    }

    /**
     * 顶部悬浮导航栏按 Down 进入首页内容区：
     * - 首页位于顶部时：精准落焦全屏 Hero「继续播放」按钮（绝不误展开停泊态）；
     * - 首页已被手势/滚轮滚在下方时：直接聚焦当前视口最完整可见的行，让用户接着当前画面继续操作。
     */
    fun enterHomeFromTopNav(): Boolean {
        if (isScrolledBelowTop()) {
            val focused = focusCurrentVisibleRow(forceAnimate = false)
            if (focused) return true
        }
        if (hasHero) {
            focusListTarget(
                itemIndex = heroItemIndex(),
                targetRowKey = ROW_HERO,
                requester = heroPlayFocusRequester,
                forceScrollFirst = isScrolledBelowTop(),
                beforeScroll = {
                    if (isScrolledBelowTop()) {
                        onDockedChange(false)
                    }
                },
            )
            return true
        }
        if (hasContinue) {
            focusListTarget(
                itemIndex = 1,
                targetRowKey = ROW_CONTINUE,
                requester = continueRowFocusRequester,
            )
            return true
        }
        if (hasLibraryRow) {
            focusListTarget(
                itemIndex = libraryItemIndex(),
                targetRowKey = ROW_LIBRARY,
                requester = libraryRowFocusRequester,
            )
            return true
        }
        val firstGuid = shelfGuids.firstOrNull() ?: return false
        focusListTarget(
            itemIndex = shelfItemIndex(0),
            targetRowKey = shelfRowKey(firstGuid),
            requester = shelfFocusRequester(firstGuid),
        )
        return true
    }

    /**
     * 当用户用鼠标/手势把首页拉到下方后，若系统退出触控模式将焦点误交给顶部导航栏「首页」，
     * 此时用户按遥控器 Up 期待的是顺着画面往上走回顶部而非死锁在顶栏：
     * 依据当前视口最上方完整可见行，向上迈进一步（片库→上一片库/媒体库→继续观看→全屏 Hero）。
     */
    fun stepUpFromCurrentViewport(): Boolean {
        if (!isScrolledBelowTop()) return false
        val visible = listState.layoutInfo.visibleItemsInfo
        val preferred = visible.firstOrNull { info ->
            info.index > 0 && info.offset >= topSafeOffsetPx - 48
        } ?: visible.firstOrNull { it.index > 0 }

        if (preferred == null) {
            return collapseBackToTopHero()
        }

        val idx = preferred.index
        val libIdx = libraryItemIndex()
        val shelfStart = if (hasLibraryRow) libIdx + 1 else libIdx
        return when {
            hasLibraryRow && idx == libIdx -> moveFromLibraryRowUp()
            idx >= shelfStart -> moveFromShelfUp((idx - shelfStart).coerceAtLeast(0))
            else -> collapseBackToTopHero()
        }
    }

    /** Hero 操作区按 Down（无继续观看数据时）→ 直达媒体库或首个片库。 */
    fun moveFromHeroDownWithoutContinue(): Boolean {
        if (hasLibraryRow) {
            focusListTarget(
                itemIndex = libraryItemIndex(),
                targetRowKey = ROW_LIBRARY,
                requester = libraryRowFocusRequester,
                beforeScroll = { onPrepareLeaveHeroStage() },
            )
            return true
        }
        val firstGuid = shelfGuids.firstOrNull() ?: return false
        focusListTarget(
            itemIndex = shelfItemIndex(0),
            targetRowKey = shelfRowKey(firstGuid),
            requester = shelfFocusRequester(firstGuid),
            beforeScroll = { onPrepareLeaveHeroStage() },
        )
        return true
    }

    /** 继续观看方框按 Up → 回到顶部 `(0, 0)`、收起至全屏沉浸态并精准落焦 Hero「继续播放」按钮。 */
    fun moveFromContinueUpToHero(): Boolean {
        if (!hasHero) {
            return moveFromHeroUp()
        }
        focusListTarget(
            itemIndex = heroItemIndex(),
            targetRowKey = ROW_HERO,
            requester = heroPlayFocusRequester,
            forceScrollFirst = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 4,
            beforeScroll = { onDockedChange(false) },
        )
        return true
    }

    /** 继续观看方框按 Down → 先解除首屏锁并滚入安全视区，再稳稳落焦「媒体库」或首个片库海报行。 */
    fun moveFromContinueDown(): Boolean {
        if (hasLibraryRow) {
            focusListTarget(
                itemIndex = libraryItemIndex(),
                targetRowKey = ROW_LIBRARY,
                requester = libraryRowFocusRequester,
                beforeScroll = { onPrepareLeaveHeroStage() },
            )
            return true
        }
        val firstGuid = shelfGuids.firstOrNull() ?: return false
        focusListTarget(
            itemIndex = shelfItemIndex(0),
            targetRowKey = shelfRowKey(firstGuid),
            requester = shelfFocusRequester(firstGuid),
            beforeScroll = { onPrepareLeaveHeroStage() },
        )
        return true
    }

    /**
     * 「媒体库」快捷入口行按 Up：
     * - 有 Hero + 继续观看时：先保持停泊展开态并平滑滚回绝对顶部 `(0, 0)`，再把焦点精准交回「继续观看」记忆卡片；
     * - 有 Hero 但无继续观看时：平滑滚回顶部 `(0, 0)` 并交回 Hero 播放按钮；
     * - 无 Hero 但有继续观看时：回滚并落焦继续观看行；
     * - 均无时交回顶栏。
     */
    fun moveFromLibraryRowUp(): Boolean {
        return when {
            hasHero && hasContinue -> {
                focusListTarget(
                    itemIndex = heroItemIndex(),
                    targetRowKey = ROW_CONTINUE,
                    requester = continueRowFocusRequester,
                    forceScrollFirst = true,
                    beforeScroll = { onDockedChange(true) },
                )
                true
            }
            hasHero -> {
                focusListTarget(
                    itemIndex = heroItemIndex(),
                    targetRowKey = ROW_HERO,
                    requester = heroPlayFocusRequester,
                    forceScrollFirst = true,
                    beforeScroll = { onDockedChange(false) },
                )
                true
            }
            hasContinue -> {
                focusListTarget(
                    itemIndex = 1,
                    targetRowKey = ROW_CONTINUE,
                    requester = continueRowFocusRequester,
                    forceScrollFirst = true,
                )
                true
            }
            else -> moveFromHeroUp()
        }
    }

    /** 「媒体库」快捷入口行按 Down → 精准落焦至第 1 个片库海报行（绝不跳飞至「全部 >」按钮）。 */
    fun moveFromLibraryRowDown(): Boolean {
        val firstGuid = shelfGuids.firstOrNull() ?: return false
        focusListTarget(
            itemIndex = shelfItemIndex(0),
            targetRowKey = shelfRowKey(firstGuid),
            requester = shelfFocusRequester(firstGuid),
        )
        return true
    }

    /** 第 `shelfPos` 个片库海报行（或其「全部 >」按钮）按 Up → 严格回到上一片库海报行，或第 0 行回到「媒体库」。 */
    fun moveFromShelfUp(shelfPos: Int): Boolean {
        if (shelfPos > 0) {
            val prevGuid = shelfGuids.getOrNull(shelfPos - 1) ?: return false
            focusListTarget(
                itemIndex = shelfItemIndex(shelfPos - 1),
                targetRowKey = shelfRowKey(prevGuid),
                requester = shelfFocusRequester(prevGuid),
            )
            return true
        }
        if (hasLibraryRow) {
            focusListTarget(
                itemIndex = libraryItemIndex(),
                targetRowKey = ROW_LIBRARY,
                requester = libraryRowFocusRequester,
            )
            return true
        }
        return moveFromLibraryRowUp()
    }

    /** 第 `shelfPos` 个片库海报行按 Down → 严格下移至下一片库海报行（末行不再无意义跑焦）。 */
    fun moveFromShelfDown(shelfPos: Int): Boolean {
        val nextGuid = shelfGuids.getOrNull(shelfPos + 1) ?: return false
        focusListTarget(
            itemIndex = shelfItemIndex(shelfPos + 1),
            targetRowKey = shelfRowKey(nextGuid),
            requester = shelfFocusRequester(nextGuid),
        )
        return true
    }

    /** 首页按返回键一键丝滑滚回顶部全屏 Hero 并落焦「继续播放」按钮。 */
    fun collapseBackToTopHero(): Boolean {
        if (!hasHero) return false
        focusListTarget(
            itemIndex = heroItemIndex(),
            targetRowKey = ROW_HERO,
            requester = heroPlayFocusRequester,
            forceScrollFirst = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 4,
            beforeScroll = { onDockedChange(false) },
        )
        return true
    }

    /** 当焦点进入首屏底部「继续观看」方框且当前列表还停在半截时，自动温和回顶露出完整 Hero + 继续观看。 */
    fun ensureHeroStageFullyVisible() {
        if (isNavigating) return
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 6) {
            scope.launch {
                runCatching { listState.animateScrollToItem(0, 0) }
            }
        }
    }

    /**
     * 失焦自动接管（解决冷启动挂载、鼠标滚轮或触控滑动将焦点项回收后，再按遥控器方向键没反应的问题）：
     * 根据当前 LazyColumn 真实可见行，把焦点精准落到视口中最完整可见的逻辑行。
     */
    fun focusCurrentVisibleRow(forceAnimate: Boolean = false): Boolean {
        if (isNavigating) return false
        val visible = listState.layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) return false

        // 位于顶部首屏时：停泊态落「继续观看」，全屏态落 Hero「继续播放」
        if (hasHero && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 48) {
            if (isHeroDocked && hasContinue) {
                focusListTarget(
                    itemIndex = heroItemIndex(),
                    targetRowKey = ROW_CONTINUE,
                    requester = continueRowFocusRequester,
                    forceScrollFirst = forceAnimate,
                )
            } else {
                focusListTarget(
                    itemIndex = heroItemIndex(),
                    targetRowKey = ROW_HERO,
                    requester = heroPlayFocusRequester,
                    forceScrollFirst = forceAnimate,
                )
            }
            return true
        }

        // 在下方片库区域时：优先挑选顶边处于顶栏下方（未被顶栏半遮）的第一行，否则取第一可见非 Hero 项
        val preferred = visible.firstOrNull { info ->
            info.index > 0 && info.offset >= topSafeOffsetPx - 48
        } ?: visible.firstOrNull { it.index > 0 } ?: visible.first()

        val idx = preferred.index
        when {
            hasHero && idx == heroItemIndex() -> {
                if (isHeroDocked && hasContinue) {
                    focusListTarget(heroItemIndex(), ROW_CONTINUE, continueRowFocusRequester, forceScrollFirst = forceAnimate)
                } else {
                    focusListTarget(heroItemIndex(), ROW_HERO, heroPlayFocusRequester, forceScrollFirst = forceAnimate)
                }
                return true
            }
            !hasHero && hasContinue && idx == 1 -> {
                focusListTarget(1, ROW_CONTINUE, continueRowFocusRequester, forceScrollFirst = forceAnimate)
                return true
            }
            hasLibraryRow && idx == libraryItemIndex() -> {
                focusListTarget(libraryItemIndex(), ROW_LIBRARY, libraryRowFocusRequester, forceScrollFirst = forceAnimate)
                return true
            }
            else -> {
                val shelfStart = if (hasLibraryRow) libraryItemIndex() + 1 else libraryItemIndex()
                val shelfPos = idx - shelfStart
                val guid = shelfGuids.getOrNull(shelfPos) ?: shelfGuids.firstOrNull() ?: return false
                focusListTarget(
                    itemIndex = shelfItemIndex(shelfPos.coerceIn(0, (shelfGuids.lastIndex).coerceAtLeast(0))),
                    targetRowKey = shelfRowKey(guid),
                    requester = shelfFocusRequester(guid),
                    forceScrollFirst = forceAnimate,
                )
                return true
            }
        }
    }

    companion object {
        const val ROW_HERO = "home_hero"
        const val ROW_CONTINUE = "home_continue"
        const val ROW_LIBRARY = "home_lib_shortcuts"
        fun shelfRowKey(guid: String): String = "shelf_$guid"
    }
}

@Composable
internal fun rememberTvHomeFocusCoordinator(
    listState: LazyListState,
    topNavFocusRequester: FocusRequester?,
    heroPlayFocusRequester: FocusRequester,
): TvHomeFocusCoordinator {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val topSafeOffsetPx = with(density) { (TvMetrics.TopBarClearance + 22.dp).roundToPx() }
    val continueRowFocus = remember { FocusRequester() }
    val libraryRowFocus = remember { FocusRequester() }
    return remember(listState, scope, topSafeOffsetPx, topNavFocusRequester, heroPlayFocusRequester) {
        TvHomeFocusCoordinator(
            listState = listState,
            scope = scope,
            topSafeOffsetPx = topSafeOffsetPx,
            topNavFocusRequester = topNavFocusRequester,
            heroPlayFocusRequester = heroPlayFocusRequester,
            continueRowFocusRequester = continueRowFocus,
            libraryRowFocusRequester = libraryRowFocus,
        )
    }
}
