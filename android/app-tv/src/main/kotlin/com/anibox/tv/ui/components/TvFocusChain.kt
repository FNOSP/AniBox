package com.anibox.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

/**
 * TV 遥控器纵向逻辑行显式焦点路由纯算法（零 Compose 依赖，可独立 JVM 单元测试）：
 * - 彻底解决 Compose 2D 射线算法（beamBeats）在「长按钮行 -> 短按钮行 -> 全宽卡片」混排时
 *   越行跳空、单按钮/末行残缺项永远走不到的问题。
 */
internal object TvFocusChainMath {
    /**
     * 解析相邻逻辑行 Key（[delta] = -1 表示上一行，+1 表示下一行；越界返回 null 放行外层容器处理）。
     */
    fun resolveVerticalNeighborKey(
        rowKeys: List<String>,
        currentKey: String,
        delta: Int,
    ): String? {
        if (rowKeys.isEmpty() || delta == 0) return null
        val idx = rowKeys.indexOf(currentKey)
        if (idx < 0) return null
        val target = idx + delta
        return rowKeys.getOrNull(target)
    }

    /**
     * 解析跨行进入目标逻辑行时的目标项索引：
     * - 优先保留目标行上次聚焦记忆（[lastFocusedIndex]），无记忆或越界时按来源列号 [preferColumn] 钳制对齐；
     * - 当来源行较宽而目标行较短（例如 3 按钮行 -> 2 按钮行、或全宽卡片 -> 单按钮行）时，
     *   自动钳制到目标行末项（`targetCount - 1`），保证 100% 命中绝不越行跳空。
     */
    fun resolveTargetItemIndex(
        preferColumn: Int,
        targetCount: Int,
        lastFocusedIndex: Int? = null,
    ): Int {
        if (targetCount <= 0) return -1
        if (lastFocusedIndex != null && lastFocusedIndex in 0 until targetCount) {
            return lastFocusedIndex
        }
        return preferColumn.coerceIn(0, targetCount - 1)
    }

    /**
     * 解析同一逻辑行内的水平相邻项索引（越界返回 null，交给外层处理边界返回或拦截）。
     */
    fun resolveHorizontalNeighborIndex(
        currentIndex: Int,
        itemCount: Int,
        delta: Int,
    ): Int? {
        if (itemCount <= 0 || currentIndex !in 0 until itemCount || delta == 0) return null
        val next = currentIndex + delta
        return if (next in 0 until itemCount) next else null
    }
}

/**
 * TV 端纵向多行显式焦点链状态器：
 * - 为每个逻辑行（`rowKey`）及其列下标（`itemIndex`）稳定维护叶子级 [FocusRequester]；
 * - 任一行任意按钮按 Up / Down 均按声明顺序严格跳转至相邻逻辑行的真实叶子控件，
 *   根治宽窄行交错与全宽卡片抢焦点导致的按钮不可达问题；
 * - 同步记住各行最近聚焦列位，上下往返自然还原，并支持首/末行及左右边缘策略配置。
 */
@Stable
class TvVerticalFocusChain internal constructor() {
    private var orderedKeys: List<String> = emptyList()
    private var rowCounts: Map<String, Int> = emptyMap()
    private val itemRequesters = HashMap<String, FocusRequester>()
    private val lastFocusedCol = HashMap<String, Int>()

    internal fun updateLayout(rows: List<Pair<String, Int>>) {
        orderedKeys = rows.map { it.first }
        rowCounts = rows.toMap()
        val validKeys = orderedKeys.toHashSet()
        lastFocusedCol.keys.retainAll(validKeys)
    }

    fun requesterOf(rowKey: String, itemIndex: Int): FocusRequester =
        itemRequesters.getOrPut("$rowKey#$itemIndex") { FocusRequester() }

    /** 获取指定逻辑行的入口叶子控件 [FocusRequester]（优先返回该行上次停驻项，其次按列号对齐钳制）。 */
    fun entryRequester(rowKey: String, preferColumn: Int = 0): FocusRequester {
        val count = rowCounts[rowKey] ?: 0
        if (count <= 0) return FocusRequester.Default
        val targetIdx = TvFocusChainMath.resolveTargetItemIndex(
            preferColumn = preferColumn,
            targetCount = count,
            lastFocusedIndex = lastFocusedCol[rowKey],
        )
        return if (targetIdx >= 0) requesterOf(rowKey, targetIdx) else FocusRequester.Default
    }

    /** 获取整条焦点链首个可用项的 [FocusRequester]（用于页面或面板自动落焦）。 */
    fun firstAvailableRequester(): FocusRequester {
        val firstKey = orderedKeys.firstOrNull { (rowCounts[it] ?: 0) > 0 } ?: return FocusRequester.Default
        return entryRequester(firstKey, preferColumn = 0)
    }

    /**
     * 为指定逻辑行的单个叶子控件绑定四向显式焦点路由：
     * - [rowKey]：所属逻辑行唯一键；
     * - [itemIndex]：本行内从左到右的下标（0-based）；
     * - [blockLeftEdge]：行首按左键是否拦截（默认 false，允许设置页右侧面板按左键返回左侧导航栏）；
     * - [blockRightEdge]：行尾按右键是否拦截（默认 true，防止面板内按右键跑焦飞出）；
     * - [leftOverride] / [rightOverride] / [upOverride] / [downOverride]：可选显式外联目标。
     */
    @OptIn(ExperimentalComposeUiApi::class)
    fun itemModifier(
        rowKey: String,
        itemIndex: Int,
        blockLeftEdge: Boolean = false,
        blockRightEdge: Boolean = true,
        leftOverride: FocusRequester? = null,
        rightOverride: FocusRequester? = null,
        upOverride: FocusRequester? = null,
        downOverride: FocusRequester? = null,
    ): Modifier {
        val selfReq = requesterOf(rowKey, itemIndex)
        val count = (rowCounts[rowKey] ?: 1).coerceAtLeast(1)
        val prevRowKey = TvFocusChainMath.resolveVerticalNeighborKey(orderedKeys, rowKey, -1)
        val nextRowKey = TvFocusChainMath.resolveVerticalNeighborKey(orderedKeys, rowKey, +1)
        val leftIdx = TvFocusChainMath.resolveHorizontalNeighborIndex(itemIndex, count, -1)
        val rightIdx = TvFocusChainMath.resolveHorizontalNeighborIndex(itemIndex, count, +1)

        return Modifier
            .focusRequester(selfReq)
            .onFocusChanged { state ->
                if (state.isFocused) {
                    lastFocusedCol[rowKey] = itemIndex
                }
            }
            .focusProperties {
                up = when {
                    upOverride != null -> upOverride
                    prevRowKey != null -> entryRequester(prevRowKey, preferColumn = itemIndex)
                    else -> FocusRequester.Default
                }
                down = when {
                    downOverride != null -> downOverride
                    nextRowKey != null -> entryRequester(nextRowKey, preferColumn = itemIndex)
                    else -> FocusRequester.Default
                }
                left = when {
                    leftIdx != null -> requesterOf(rowKey, leftIdx)
                    leftOverride != null -> leftOverride
                    blockLeftEdge -> FocusRequester.Cancel
                    else -> FocusRequester.Default
                }
                right = when {
                    rightIdx != null -> requesterOf(rowKey, rightIdx)
                    rightOverride != null -> rightOverride
                    blockRightEdge -> FocusRequester.Cancel
                    else -> FocusRequester.Default
                }
            }
    }
}

/**
 * 记住并同步一份纵向逻辑行焦点链：[rows] 为按屏幕自上而下顺序排列的 `(rowKey, itemCount)` 列表，
 * 自动过滤空行（`itemCount <= 0`）。
 */
@Composable
fun rememberTvVerticalFocusChain(
    rows: List<Pair<String, Int>>,
): TvVerticalFocusChain {
    val chain = remember { TvVerticalFocusChain() }
    val activeRows = rows.filter { it.second > 0 }
    chain.updateLayout(activeRows)
    return chain
}
