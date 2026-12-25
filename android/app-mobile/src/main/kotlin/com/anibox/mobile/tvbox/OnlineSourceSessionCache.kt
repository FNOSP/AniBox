package com.anibox.mobile.tvbox

import com.anibox.core.network.TvboxEpisode
import com.anibox.core.network.TvboxRoad
import com.anibox.core.network.TvboxSearchItem
import com.anibox.core.network.TvboxSourceSearchGroup
import com.anibox.core.network.TvboxVodSource
import java.util.concurrent.ConcurrentHashMap

/**
 * 传入播放器的在线源播放上下文：支持播放器内「下一集」与右侧「选集抽屉」无缝切集。
 */
data class OnlinePlayContext(
    val workTitle: String,
    val source: TvboxVodSource,
    val roadName: String,
    val episodes: List<TvboxEpisode>,
    val currentIndex: Int,
    val directStreamMode: Boolean = false,
    val preferDirectEngine: Boolean = false,
    val danmakuDirectUrls: List<String> = emptyList(),
    val onPrewarmNext: ((Int) -> Unit)? = null,
    val onEpisodeSwitched: ((Int) -> Unit)? = null,
    val onProgressUpdate: ((index: Int, positionSec: Double, durationSec: Double) -> Unit)? = null,
) {
    fun danmakuDirectUrlAt(index: Int): String? =
        danmakuDirectUrls.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * 详情页在线源搜索/选集缓存快照（按 workTitle 缓存）：
 * 退出播放器返回详情页时秒回当前搜索结果、选中源、线路与最近播放集号，避免反复重搜。
 */
data class OnlineWorkCacheEntry(
    val groups: List<TvboxSourceSearchGroup> = emptyList(),
    val selectedItem: TvboxSearchItem? = null,
    val roads: List<TvboxRoad> = emptyList(),
    val selectedRoadIdx: Int = 0,
    val lastPlayedEpUrl: String? = null,
)

object OnlineSourceSessionCache {
    private val cache = ConcurrentHashMap<String, OnlineWorkCacheEntry>()

    fun get(workTitle: String): OnlineWorkCacheEntry? {
        val key = workTitle.trim()
        if (key.isEmpty()) return null
        return cache[key]
    }

    fun put(workTitle: String, entry: OnlineWorkCacheEntry) {
        val key = workTitle.trim()
        if (key.isEmpty()) return
        cache[key] = entry
    }

    fun updateLastPlayed(workTitle: String, epUrl: String) {
        val key = workTitle.trim()
        if (key.isEmpty()) return
        val cur = cache[key] ?: return
        cache[key] = cur.copy(lastPlayedEpUrl = epUrl)
    }

    fun clear(workTitle: String) {
        val key = workTitle.trim()
        if (key.isNotEmpty()) cache.remove(key)
    }

    fun clearAll() {
        cache.clear()
    }
}
