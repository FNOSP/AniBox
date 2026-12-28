package com.anibox.tv.data

import org.json.JSONObject
import java.util.Locale

data class TvDuanjuItem(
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
    val lastEpTitle: String = "",
    val lastPositionSec: Double = 0.0,
    val lastDurationSec: Double = 0.0,
    val updatedAt: Long = 0L,
) {
    val progressRatio: Float
        get() = if (lastDurationSec > 1.0 && lastPositionSec > 0.0) {
            (lastPositionSec / lastDurationSec).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }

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
        if (lastEpTitle.isNotBlank()) put("lastEpTitle", lastEpTitle)
        if (lastPositionSec > 0.0) put("lastPositionSec", lastPositionSec)
        if (lastDurationSec > 0.0) put("lastDurationSec", lastDurationSec)
        if (updatedAt > 0L) put("updatedAt", updatedAt)
    }

    companion object {
        fun fromStoredJson(o: JSONObject): TvDuanjuItem? {
            val sid = o.optString("seriesId", "").trim()
            if (sid.isEmpty()) return null
            return TvDuanjuItem(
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
                lastEpTitle = o.optString("lastEpTitle", ""),
                lastPositionSec = o.optDouble("lastPositionSec", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                lastDurationSec = o.optDouble("lastDurationSec", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                updatedAt = o.optLong("updatedAt", 0L),
            )
        }
    }
}

data class TvDuanjuEpisode(
    val index: Int,
    val vid: String,
    val title: String,
    val duration: Int = 0,
    val streamUrl: String,
)

data class TvDuanjuSeasonLink(
    val seriesId: String,
    val title: String,
    val coverUrl: String = "",
    val episodeCount: Int = 0,
    val copyright: String = "",
)

data class TvDuanjuFilterOption(
    val value: String,
    val label: String,
)

data class TvDuanjuFilterRow(
    val key: String,
    val name: String,
    val options: List<TvDuanjuFilterOption>,
)

data class TvDuanjuPageResult(
    val items: List<TvDuanjuItem>,
    val hasMore: Boolean = false,
    val nextOffset: Int = 0,
)

data class TvDuanjuDetailResult(
    val drama: TvDuanjuItem,
    val episodes: List<TvDuanjuEpisode>,
)

enum class TvDuanjuAccessState {
    UNPAIRED,
    DISABLED,
    INITIALIZING,
    READY,
    ERROR,
}

data class TvDuanjuStatusSnapshot(
    val state: TvDuanjuAccessState,
    val message: String = "",
    val version: String = "",
    val updating: Boolean = false,
    val updatePhase: String = "",
)

enum class TvDuanjuFeedMode(val label: String) {
    RECOMMEND("推荐"),
    HOT("热榜"),
    NEW("新剧"),
    LATEST("今日上新"),
    BROWSE("分类库"),
    FAV("收藏"),
    RECENT("观看记录"),
}

enum class TvDuanjuGenre(val apiValue: String, val label: String) {
    SHORT_PLAY("short_play", "短剧"),
    COMIC_SERIES("comic_series", "漫剧"),
    AI_SERIES("ai_series", "AI 剧"),
}

data class TvDuanjuPlaySession(
    val seriesId: String,
    val seriesTitle: String,
    val coverUrl: String = "",
    val episodes: List<TvDuanjuEpisode>,
    val initialIndex: Int,
    val startPositionSec: Double = 0.0,
)

internal fun formatTvDuanjuClock(sec: Double): String {
    if (!sec.isFinite() || sec <= 0.0) return "00:00"
    val total = sec.toInt()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
