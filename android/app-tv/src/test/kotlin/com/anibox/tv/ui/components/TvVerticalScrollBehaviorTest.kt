package com.anibox.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvVerticalScrollBehaviorTest {

    @Test
    fun whenCanScrollAndMoveFocusSucceedsMustConsumeEventToPreventDoubleJump() {
        var moveCalls = 0
        val decision = resolveDpadEdgeScrollDecision(
            canScrollInDirection = true,
            moveFocusSucceeded = {
                moveCalls++
                true
            },
        )
        assertEquals(1, moveCalls)
        assertTrue("移焦成功后必须消费按键，防止 Compose 系统再执行第二次 moveFocus 导致跳两行", decision.consumed)
        assertFalse(decision.shouldEdgeScroll)
    }

    @Test
    fun whenCanScrollAndMoveFocusFailsMustConsumeAndEdgeScroll() {
        val decision = resolveDpadEdgeScrollDecision(
            canScrollInDirection = true,
            moveFocusSucceeded = { false },
        )
        assertTrue(decision.consumed)
        assertTrue(decision.shouldEdgeScroll)
    }

    @Test
    fun whenCannotScrollMustNotInterceptOrInvokeMoveFocus() {
        var moveCalls = 0
        val decision = resolveDpadEdgeScrollDecision(
            canScrollInDirection = false,
            moveFocusSucceeded = {
                moveCalls++
                true
            },
        )
        assertEquals(0, moveCalls)
        assertFalse(decision.consumed)
        assertFalse(decision.shouldEdgeScroll)
    }
}
