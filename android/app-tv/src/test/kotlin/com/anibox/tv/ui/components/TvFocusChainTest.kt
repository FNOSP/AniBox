package com.anibox.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvFocusChainTest {

    @Test
    fun resolveVerticalNeighborMovesStrictlyByDeclaredOrder() {
        val rows = listOf("route", "account_actions", "history_0", "history_1", "clear_history")
        assertNull(TvFocusChainMath.resolveVerticalNeighborKey(rows, "route", -1))
        assertEquals("account_actions", TvFocusChainMath.resolveVerticalNeighborKey(rows, "route", +1))
        assertEquals("route", TvFocusChainMath.resolveVerticalNeighborKey(rows, "account_actions", -1))
        assertEquals("history_0", TvFocusChainMath.resolveVerticalNeighborKey(rows, "account_actions", +1))
        assertEquals("clear_history", TvFocusChainMath.resolveVerticalNeighborKey(rows, "history_1", +1))
        assertNull(TvFocusChainMath.resolveVerticalNeighborKey(rows, "clear_history", +1))
    }

    @Test
    fun resolveTargetItemClampsWideRowIntoShortRowWithoutSkipping() {
        // 典型复现场景：「优先外网」(col=2) -> 「切换服务器 / 退出登录」(count=2)
        // 无记忆时自动钳制落到 col=1（「退出登录」），绝不会跳过该行！
        assertEquals(1, TvFocusChainMath.resolveTargetItemIndex(preferColumn = 2, targetCount = 2, lastFocusedIndex = null))

        // 从 4 按钮行末项 (col=3) 落到单按钮行（如「HDMI 透传」或「清空本地记录」count=1）
        assertEquals(0, TvFocusChainMath.resolveTargetItemIndex(preferColumn = 3, targetCount = 1, lastFocusedIndex = null))

        // 目标行有记忆项且有效时优先还原记忆项
        assertEquals(0, TvFocusChainMath.resolveTargetItemIndex(preferColumn = 2, targetCount = 2, lastFocusedIndex = 0))

        // 目标行记忆越界时自动回落列号钳制
        assertEquals(1, TvFocusChainMath.resolveTargetItemIndex(preferColumn = 2, targetCount = 2, lastFocusedIndex = 5))
    }

    @Test
    fun resolveHorizontalNeighborRespectsRowBounds() {
        assertNull(TvFocusChainMath.resolveHorizontalNeighborIndex(0, 3, -1))
        assertEquals(1, TvFocusChainMath.resolveHorizontalNeighborIndex(0, 3, +1))
        assertEquals(0, TvFocusChainMath.resolveHorizontalNeighborIndex(1, 3, -1))
        assertEquals(2, TvFocusChainMath.resolveHorizontalNeighborIndex(1, 3, +1))
        assertNull(TvFocusChainMath.resolveHorizontalNeighborIndex(2, 3, +1))
    }
}
