package com.anibox.core.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuSourceHealthGuardTest {

    @After
    fun tearDown() {
        DanmakuSourceHealthGuard.resetForTest()
    }

    @Test
    fun `custom source enters cooldown on 502 and recovers after ttl`() {
        var now = 10_000L
        DanmakuSourceHealthGuard.clockMs = { now }
        val url = "http://192.168.31.170:9321/87654321/"

        assertFalse(DanmakuSourceHealthGuard.isInCooldown(url))
        DanmakuSourceHealthGuard.markUnhealthy(url, "HTTP 502")
        assertTrue(DanmakuSourceHealthGuard.isInCooldown("http://192.168.31.170:9321/87654321"))
        assertEquals("HTTP 502", DanmakuSourceHealthGuard.lastFailureReason(url))

        now += 59_999L
        assertTrue(DanmakuSourceHealthGuard.isInCooldown(url))

        now += 1L
        assertFalse(DanmakuSourceHealthGuard.isInCooldown(url))
    }

    @Test
    fun `marking healthy clears cooldown immediately`() {
        DanmakuSourceHealthGuard.clockMs = { 50_000L }
        val url = "http://192.168.31.170:22350/danmu-api"
        DanmakuSourceHealthGuard.markUnhealthy(url, "timeout")
        assertTrue(DanmakuSourceHealthGuard.isInCooldown(url))

        DanmakuSourceHealthGuard.markHealthy(url)
        assertFalse(DanmakuSourceHealthGuard.isInCooldown(url))
    }

    @Test
    fun `official dandanplay endpoint is never circuit broken`() {
        DanmakuSourceHealthGuard.clockMs = { 50_000L }
        val url = "https://api.dandanplay.net"
        DanmakuSourceHealthGuard.markUnhealthy(url, "HTTP 502")
        assertFalse(DanmakuSourceHealthGuard.isInCooldown(url))
    }
}
