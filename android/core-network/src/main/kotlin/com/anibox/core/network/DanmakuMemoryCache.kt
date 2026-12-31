package com.anibox.core.network

import com.anibox.core.model.DanmakuItem
import kotlinx.serialization.json.JsonArray
import java.util.LinkedHashMap

/**
 * 弹幕检索与单集结果轻量级进程内缓存（纯领域模块，独立可测）：
 * - 搜索结果缓存（`search/episodes`）：同一部剧连播切集（E12 -> E13）直接 0ms 跳过首跳搜索，
 *   只发单次 `comment/{epId}` 请求，耗时直接砍半；
 * - 单集弹幕缓存（`comment/{epId}`）：退出重进、切换版本/码率/内核时 0ms 秒开弹幕；
 * - 严格限制条数上限（LRU 淘汰）与 TTL，用户手动点「自动重匹配」时可绕过缓存回源。
 */
internal object DanmakuMemoryCache {
    const val SEARCH_TTL_MS: Long = 30 * 60_000L
    const val COMMENT_TTL_MS: Long = 15 * 60_000L
    private const val MAX_SEARCH_ENTRIES = 32
    private const val MAX_COMMENT_ENTRIES = 8

    private data class TimedValue<T>(
        val value: T,
        val cachedAtMs: Long,
    )

    private val lock = Any()

    private val searchCache = object : LinkedHashMap<String, TimedValue<JsonArray>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TimedValue<JsonArray>>?): Boolean =
            size > MAX_SEARCH_ENTRIES
    }

    private val commentCache = object : LinkedHashMap<String, TimedValue<List<DanmakuItem>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TimedValue<List<DanmakuItem>>>?): Boolean =
            size > MAX_COMMENT_ENTRIES
    }

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    private fun searchKey(baseUrl: String, query: String): String =
        "${baseUrl.trim().trimEnd('/').lowercase()}|${query.trim().lowercase()}"

    private fun commentKey(baseUrl: String, episodeId: Long): String =
        "${baseUrl.trim().trimEnd('/').lowercase()}|$episodeId"

    fun getSearchAnimes(baseUrl: String, query: String): JsonArray? = synchronized(lock) {
        val key = searchKey(baseUrl, query)
        val entry = searchCache[key] ?: return null
        val age = clockMs() - entry.cachedAtMs
        if (age < 0L || age >= SEARCH_TTL_MS) {
            searchCache.remove(key)
            return null
        }
        entry.value
    }

    fun putSearchAnimes(baseUrl: String, query: String, animes: JsonArray) = synchronized(lock) {
        if (animes.isEmpty()) return
        searchCache[searchKey(baseUrl, query)] = TimedValue(animes, clockMs())
    }

    fun getEpisodeComments(baseUrl: String, episodeId: Long): List<DanmakuItem>? = synchronized(lock) {
        if (episodeId <= 0L) return null
        val key = commentKey(baseUrl, episodeId)
        val entry = commentCache[key] ?: return null
        val age = clockMs() - entry.cachedAtMs
        if (age < 0L || age >= COMMENT_TTL_MS) {
            commentCache.remove(key)
            return null
        }
        entry.value
    }

    fun putEpisodeComments(baseUrl: String, episodeId: Long, items: List<DanmakuItem>) = synchronized(lock) {
        if (episodeId <= 0L || items.isEmpty()) return
        commentCache[commentKey(baseUrl, episodeId)] = TimedValue(items, clockMs())
    }

    fun clearAll() = synchronized(lock) {
        searchCache.clear()
        commentCache.clear()
    }

    fun resetForTest() {
        clearAll()
        clockMs = { System.currentTimeMillis() }
    }
}
