package com.anibox.mobile.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerGesturePolicyTest {

    @Test
    fun `edge exclusion covers top 10 percent, bottom 10 percent, left 8 percent, right 8 percent`() {
        val w = 2400f
        val h = 1080f

        // 顶部 10% (y < 108)
        assertTrue(PlayerGesturePolicy.isInSystemEdgeExclusionZone(1200f, 0f, w, h))
        assertTrue(PlayerGesturePolicy.isInSystemEdgeExclusionZone(1200f, 107.9f, w, h))
        assertFalse(PlayerGesturePolicy.isInSystemEdgeExclusionZone(1200f, 108f, w, h))

        // 底部 10% (y > 972)
        assertFalse(PlayerGesturePolicy.isInSystemEdgeExclusionZone(1200f, 972f, w, h))
        assertTrue(PlayerGesturePolicy.isInSystemEdgeExclusionZone(1200f, 972.1f, w, h))
        assertTrue(PlayerGesturePolicy.isInSystemEdgeExclusionZone(1200f, 1080f, w, h))

        // 左侧 8% (x < 192)
        assertTrue(PlayerGesturePolicy.isInSystemEdgeExclusionZone(0f, 540f, w, h))
        assertTrue(PlayerGesturePolicy.isInSystemEdgeExclusionZone(191.9f, 540f, w, h))
        assertFalse(PlayerGesturePolicy.isInSystemEdgeExclusionZone(192f, 540f, w, h))

        // 右侧 8% (x > 2208)
        assertFalse(PlayerGesturePolicy.isInSystemEdgeExclusionZone(2208f, 540f, w, h))
        assertTrue(PlayerGesturePolicy.isInSystemEdgeExclusionZone(2208.1f, 540f, w, h))
        assertTrue(PlayerGesturePolicy.isInSystemEdgeExclusionZone(2400f, 540f, w, h))

        // 中央安全区域不拦截
        assertFalse(PlayerGesturePolicy.isInSystemEdgeExclusionZone(1200f, 540f, w, h))
    }

    @Test
    fun `edge exclusion returns false when container size is uninitialized`() {
        assertFalse(PlayerGesturePolicy.isInSystemEdgeExclusionZone(5f, 5f, 0f, 1080f))
        assertFalse(PlayerGesturePolicy.isInSystemEdgeExclusionZone(5f, 5f, 2400f, 0f))
        assertFalse(PlayerGesturePolicy.isInSystemEdgeExclusionZone(5f, 5f, -1f, -1f))
    }

    @Test
    fun `resolveDragMode distinguishes horizontal seek, left brightness, right volume`() {
        val w = 2000f
        assertEquals(PlayerDragGestureMode.SEEK, PlayerGesturePolicy.resolveDragMode(300f, 40f, 10f, w))
        assertEquals(PlayerDragGestureMode.SEEK, PlayerGesturePolicy.resolveDragMode(1700f, -30f, 30f, w))
        assertEquals(PlayerDragGestureMode.BRIGHTNESS, PlayerGesturePolicy.resolveDragMode(999f, 5f, -35f, w))
        assertEquals(PlayerDragGestureMode.VOLUME, PlayerGesturePolicy.resolveDragMode(1000f, 5f, 35f, w))
    }

    @Test
    fun `hasExceededSlop detects diagonal movement beyond threshold`() {
        assertFalse(PlayerGesturePolicy.hasExceededSlop(6f, 8f, 10f)) // hypot = 10 == slop
        assertTrue(PlayerGesturePolicy.hasExceededSlop(6.1f, 8f, 10f))
        assertFalse(PlayerGesturePolicy.hasExceededSlop(0f, 0f, 10f))
    }

    @Test
    fun `resolveDoubleTapAction splits left 25, middle 50, right 25`() {
        val w = 1000f
        assertEquals(PlayerDoubleTapAction.SEEK_BACKWARD, PlayerGesturePolicy.resolveDoubleTapAction(249f, w))
        assertEquals(PlayerDoubleTapAction.TOGGLE_PAUSE, PlayerGesturePolicy.resolveDoubleTapAction(250f, w))
        assertEquals(PlayerDoubleTapAction.TOGGLE_PAUSE, PlayerGesturePolicy.resolveDoubleTapAction(750f, w))
        assertEquals(PlayerDoubleTapAction.SEEK_FORWARD, PlayerGesturePolicy.resolveDoubleTapAction(751f, w))
        assertEquals(PlayerDoubleTapAction.TOGGLE_PAUSE, PlayerGesturePolicy.resolveDoubleTapAction(100f, 0f))
    }
}
