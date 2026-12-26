package com.anibox.mobile.ui.library

import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem

/**
 * 发现页作品标题归一化与「飞牛媒体库」匹配工具。
 */
object DiscoverMatcher {
    private val PUNCT_REGEX = Regex("[\\s\\p{Punct}：:！!？?·・—\\-]+")
    private val SEASON_SUFFIX_REGEX = Regex("(第[一二三四五六七八九十0-9]+[季部篇期]|Season\\s*\\d+|S\\d+)$", RegexOption.IGNORE_CASE)

    fun normalizeTitle(raw: String): String {
        val cleaned = raw.trim()
            .replace(SEASON_SUFFIX_REGEX, "")
            .replace(PUNCT_REGEX, "")
            .lowercase()
        return cleaned
    }

    fun buildIndex(items: List<FnMediaItem>): Map<String, FnMediaItem> {
        if (items.isEmpty()) return emptyMap()
        val map = HashMap<String, FnMediaItem>(items.size * 2)
        for (item in items) {
            val k1 = normalizeTitle(item.title)
            if (k1.isNotEmpty() && !map.containsKey(k1)) {
                map[k1] = item
            }
            val rawLower = item.title.trim().lowercase()
            if (rawLower.isNotEmpty() && !map.containsKey(rawLower)) {
                map[rawLower] = item
            }
        }
        return map
    }

    fun findInLib(index: Map<String, FnMediaItem>, item: DiscoverMediaItem): FnMediaItem? {
        if (index.isEmpty()) return null
        val t1 = normalizeTitle(item.title)
        if (t1.isNotEmpty()) index[t1]?.let { return it }
        val t2 = normalizeTitle(item.originalTitle)
        if (t2.isNotEmpty()) index[t2]?.let { return it }
        return null
    }

    fun findInLib(index: Map<String, FnMediaItem>, item: BgmCalendarItem): FnMediaItem? {
        if (index.isEmpty()) return null
        val t1 = normalizeTitle(item.nameCn)
        if (t1.isNotEmpty()) index[t1]?.let { return it }
        val t2 = normalizeTitle(item.name)
        if (t2.isNotEmpty()) index[t2]?.let { return it }
        return null
    }
}
