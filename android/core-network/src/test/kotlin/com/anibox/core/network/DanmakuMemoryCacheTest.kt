package com.anibox.core.network

import com.anibox.core.model.DanmakuItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DanmakuMemoryCacheTest {

    @After
    fun tearDown() {
        DanmakuMemoryCache.resetForTest()
    }

    @Test
    fun `search cache hits within ttl and expires cleanly`() {
        var now = 1_000L
        DanmakuMemoryCache.clockMs = { now }
        val base = "https://api.dandanplay.net"
        val arr = JsonArray(listOf(JsonPrimitive("hit")))

        DanmakuMemoryCache.putSearchAnimes(base, "异世界", arr)
        assertNotNull(DanmakuMemoryCache.getSearchAnimes("https://api.dandanplay.net/", "异世界"))

        now += DanmakuMemoryCache.SEARCH_TTL_MS - 1L
        assertNotNull(DanmakuMemoryCache.getSearchAnimes(base, "异世界"))

        now += 1L
        assertNull(DanmakuMemoryCache.getSearchAnimes(base, "异世界"))
    }

    @Test
    fun `comment cache keeps lru bound and ignores empty lists`() {
        DanmakuMemoryCache.clockMs = { 5_000L }
        val base = "https://api.dandanplay.net"
        DanmakuMemoryCache.putEpisodeComments(base, 100L, emptyList())
        assertNull(DanmakuMemoryCache.getEpisodeComments(base, 100L))

        val sample = listOf(DanmakuItem(timeSec = 1.0, text = "hello"))
        for (id in 1L..10L) {
            DanmakuMemoryCache.putEpisodeComments(base, id, sample)
        }
        // MAX_COMMENT_ENTRIES = 8 -> oldest 1 & 2 evicted, 3..10 kept
        assertNull(DanmakuMemoryCache.getEpisodeComments(base, 1L))
        assertNull(DanmakuMemoryCache.getEpisodeComments(base, 2L))
        assertEquals(1, DanmakuMemoryCache.getEpisodeComments(base, 10L)?.size)
    }
}
