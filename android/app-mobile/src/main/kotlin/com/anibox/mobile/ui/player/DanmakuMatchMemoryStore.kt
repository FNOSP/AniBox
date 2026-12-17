package com.anibox.mobile.ui.player

import android.content.Context
import org.json.JSONObject

/**
 * 单集/单影片手动匹配弹幕的持久化记忆记录。
 */
data class SavedDanmakuMatch(
    val episodeId: Long,
    val animeTitle: String,
    val episodeTitle: String,
    val sourceBaseUrl: String = "",
    val sourceToken: String = "",
    val sourceName: String = "",
    val savedAtMs: Long = System.currentTimeMillis(),
)

/**
 * 手动匹配弹幕记忆存储（按媒体 guid / 直链键持久化，跨退出、跨重启自动恢复）。
 */
class DanmakuMatchMemoryStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(mediaKey: String): SavedDanmakuMatch? {
        val key = mediaKey.trim()
        if (key.isEmpty()) return null
        val root = readRoot()
        val obj = root.optJSONObject(key) ?: return null
        val epId = obj.optLong("episodeId", 0L)
        if (epId <= 0L) return null
        return SavedDanmakuMatch(
            episodeId = epId,
            animeTitle = obj.optString("animeTitle", ""),
            episodeTitle = obj.optString("episodeTitle", ""),
            sourceBaseUrl = obj.optString("sourceBaseUrl", ""),
            sourceToken = obj.optString("sourceToken", ""),
            sourceName = obj.optString("sourceName", ""),
            savedAtMs = obj.optLong("savedAtMs", 0L),
        )
    }

    fun save(mediaKey: String, match: SavedDanmakuMatch) {
        val key = mediaKey.trim()
        if (key.isEmpty() || match.episodeId <= 0L) return
        val root = readRoot()
        val obj = JSONObject().apply {
            put("episodeId", match.episodeId)
            put("animeTitle", match.animeTitle)
            put("episodeTitle", match.episodeTitle)
            put("sourceBaseUrl", match.sourceBaseUrl)
            put("sourceToken", match.sourceToken)
            put("sourceName", match.sourceName)
            put("savedAtMs", System.currentTimeMillis())
        }
        root.put(key, obj)
        trimIfNeeded(root)
        prefs.edit().putString(KEY_RECORDS, root.toString()).apply()
    }

    fun remove(mediaKey: String) {
        val key = mediaKey.trim()
        if (key.isEmpty()) return
        val root = readRoot()
        if (root.has(key)) {
            root.remove(key)
            prefs.edit().putString(KEY_RECORDS, root.toString()).apply()
        }
    }

    private fun readRoot(): JSONObject {
        val raw = prefs.getString(KEY_RECORDS, null).orEmpty()
        if (raw.isBlank()) return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    private fun trimIfNeeded(root: JSONObject) {
        if (root.length() <= MAX_RECORDS) return
        val entries = mutableListOf<Pair<String, Long>>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val ts = root.optJSONObject(k)?.optLong("savedAtMs", 0L) ?: 0L
            entries += k to ts
        }
        entries.sortBy { it.second }
        val removeCount = entries.size - MAX_RECORDS
        for (i in 0 until removeCount) {
            root.remove(entries[i].first)
        }
    }

    private companion object {
        const val PREFS_NAME = "anibox_danmaku_match_memory"
        const val KEY_RECORDS = "records_json"
        const val MAX_RECORDS = 200
    }
}
