package com.anibox.mobile.ui.duanju

import org.json.JSONObject

data class DuanjuDramaItem(
    val seriesId: String,
    val title: String,
    val coverUrl: String = "",
    val intro: String = "",
    val category: String = "",
    val tags: List<String> = emptyList(),
    val score: String = "",
    val episodeCount: Int = 0,
    val status: String = "",
    val copyright: String = "",
    val lastEpIndex: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("seriesId", seriesId)
        put("title", title)
        put("coverUrl", coverUrl)
        put("intro", intro)
        put("category", category)
        put("score", score)
        put("episodeCount", episodeCount)
        put("status", status)
        put("copyright", copyright)
        if (lastEpIndex != null) put("lastEpIndex", lastEpIndex)
    }

    companion object {
        fun fromStoredJson(o: JSONObject): DuanjuDramaItem? {
            val sid = o.optString("seriesId", "").trim()
            if (sid.isEmpty()) return null
            return DuanjuDramaItem(
                seriesId = sid,
                title = o.optString("title", ""),
                coverUrl = o.optString("coverUrl", ""),
                intro = o.optString("intro", ""),
                category = o.optString("category", ""),
                score = o.optString("score", ""),
                episodeCount = o.optInt("episodeCount", 0),
                status = o.optString("status", ""),
                copyright = o.optString("copyright", ""),
                lastEpIndex = if (o.has("lastEpIndex")) o.optInt("lastEpIndex") else null,
            )
        }
    }
}

data class DuanjuEpisodeItem(
    val index: Int,
    val vid: String,
    val title: String,
    val duration: Int = 0,
    val streamUrl: String,
)

data class DuanjuSeasonLink(
    val seriesId: String,
    val title: String,
    val coverUrl: String = "",
    val episodeCount: Int = 0,
    val copyright: String = "",
)

data class DuanjuFilterOption(
    val value: String,
    val label: String,
)

data class DuanjuFilterRow(
    val key: String,
    val name: String,
    val options: List<DuanjuFilterOption>,
)

data class DuanjuPageResult(
    val items: List<DuanjuDramaItem>,
    val hasMore: Boolean = false,
    val nextOffset: Int = 0,
)

data class DuanjuDetailResult(
    val drama: DuanjuDramaItem,
    val episodes: List<DuanjuEpisodeItem>,
)

enum class DuanjuAccessState {
    UNPAIRED,
    DISABLED,
    INITIALIZING,
    READY,
    ERROR,
}

data class DuanjuStatusSnapshot(
    val state: DuanjuAccessState,
    val message: String = "",
    val version: String = "",
    val updating: Boolean = false,
    val updatePhase: String = "",
    val localFlagDisabled: Boolean = false,
)

enum class DuanjuFeedMode(val label: String) {
    RECOMMEND("推荐"),
    HOT("热榜"),
    NEW("新剧"),
    LATEST("今日上新"),
    BROWSE("分类库"),
    FAV("收藏"),
    RECENT("最近看"),
}

enum class DuanjuGenre(val apiValue: String, val label: String) {
    SHORT_PLAY("short_play", "短剧"),
    COMIC_SERIES("comic_series", "漫剧"),
    AI_SERIES("ai_series", "AI 剧"),
}

data class DuanjuPlaySession(
    val seriesId: String,
    val seriesTitle: String,
    val episodes: List<DuanjuEpisodeItem>,
    val initialIndex: Int,
)
