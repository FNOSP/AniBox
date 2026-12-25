package com.anibox.mobile.ui.duanju

import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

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
                lastEpTitle = o.optString("lastEpTitle", ""),
                lastPositionSec = o.optDouble("lastPositionSec", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                lastDurationSec = o.optDouble("lastDurationSec", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                updatedAt = o.optLong("updatedAt", 0L),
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
    RECENT("观看记录"),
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
    val startPositionSec: Double = 0.0,
)

internal fun formatDuanjuClock(sec: Double): String {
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

internal fun formatDuanjuAgo(ts: Long): String {
    if (ts <= 0L) return ""
    val diffMs = (System.currentTimeMillis() - ts).coerceAtLeast(0L)
    val mins = diffMs / 60_000L
    if (mins < 1L) return "刚刚"
    if (mins < 60L) return "${mins}分钟前"
    val hrs = mins / 60L
    if (hrs < 24L) return "${hrs}小时前"
    val days = hrs / 24L
    if (days == 1L) return "昨天"
    if (days < 30L) return "${days}天前"
    return "${days / 30L}个月前"
}

internal fun duanjuDayBucket(ts: Long): String {
    if (ts <= 0L) return "更早"
    val today = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return when {
        ts >= today -> "今天"
        ts >= today - 86_400_000L -> "昨天"
        else -> "更早"
    }
}
