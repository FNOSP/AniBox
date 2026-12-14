package com.anibox.mobile.ui.profile

import android.content.Context
import org.json.JSONObject

data class WatchRatingEntry(
    val score: Int = 0,
    val review: String = "",
)

/**
 * 本地观影个人评分与评语持久化存储（按作品 guid 键存储，1–5 星）。
 */
class WatchHistoryStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadAllRatings(): Map<String, WatchRatingEntry> {
        val raw = prefs.getString(KEY_RATINGS, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optJSONObject(k) ?: continue
                    put(
                        k,
                        WatchRatingEntry(
                            score = v.optInt("score", 0).coerceIn(0, 5),
                            review = v.optString("review", ""),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun saveRating(guid: String, entry: WatchRatingEntry) {
        val all = loadAllRatings().toMutableMap()
        if (entry.score <= 0 && entry.review.isBlank()) {
            all.remove(guid)
        } else {
            all[guid] = entry.copy(score = entry.score.coerceIn(0, 5))
        }
        val obj = JSONObject()
        all.forEach { (k, v) ->
            obj.put(
                k,
                JSONObject().apply {
                    put("score", v.score)
                    put("review", v.review)
                },
            )
        }
        prefs.edit().putString(KEY_RATINGS, obj.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "anibox_watch_history_v1"
        private const val KEY_RATINGS = "ratings_json"
    }
}
