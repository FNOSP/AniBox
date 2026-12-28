package com.anibox.tv.ui.person

import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.TmdbPersonDetail
import com.anibox.core.model.TmdbPersonWork
import java.time.LocalDate

/**
 * 未入库作品媒体类型筛选。
 */
enum class TvPersonWorkFilter(val label: String) {
    ALL("全部"),
    SERIES("剧集"),
    MOVIE("电影"),
}

/**
 * 单条参演作品视图模型（挂载已入库匹配结果，用于区分「已入库作品」与「未入库作品」）。
 */
data class TvPersonWorkEntry(
    val work: TmdbPersonWork,
    val libraryItem: FnMediaItem? = null,
) {
    val owned: Boolean get() = libraryItem != null
    val stableKey: String get() = "${work.mediaType}_${work.tmdbId}"
}

/**
 * 演职人员首屏氛围横幅来源（代表作高清横图优先，无则回退至肖像柔焦）。
 */
data class TvPersonHeroBackdrop(
    val url: String?,
    val isAvatarFallback: Boolean,
)

/**
 * 飞牛媒体库双维度快速索引：
 * - 第一优先级：TMDB ID 精确匹配（跨越中/英/日译名差异 100% 命中）；
 * - 第二优先级：归一化标题匹配（去除季数后缀、空白与标点后比对中文标题与原名）。
 */
data class TvLibraryMatchIndex(
    val byTmdbId: Map<Int, FnMediaItem> = emptyMap(),
    val byTitle: Map<String, FnMediaItem> = emptyMap(),
) {
    val isEmpty: Boolean get() = byTmdbId.isEmpty() && byTitle.isEmpty()

    fun findMatch(work: TmdbPersonWork): FnMediaItem? {
        if (work.tmdbId > 0) {
            byTmdbId[work.tmdbId]?.let { return it }
        }
        val k1 = TvPersonDomain.normalizeTitle(work.title)
        if (k1.isNotEmpty()) {
            byTitle[k1]?.let { return it }
        }
        val k2 = TvPersonDomain.normalizeTitle(work.originalTitle)
        if (k2.isNotEmpty()) {
            byTitle[k2]?.let { return it }
        }
        val rawLower = work.title.trim().lowercase()
        if (rawLower.isNotEmpty()) {
            byTitle[rawLower]?.let { return it }
        }
        return null
    }
}

/**
 * TV 端演职人员详情页纯函数领域层（无 Android/Compose 副作用，支持独立 JVM 单测）。
 */
object TvPersonDomain {
    private val PUNCT_REGEX = Regex("[\\s\\p{Punct}：:！!？?·・—\\-（）()【】\\[\\]《》<>「」『』]+")
    private val SEASON_SUFFIX_REGEX =
        Regex("(第[一二三四五六七八九十0-9]+[季部篇期]|Season\\s*\\d+|S\\d+)$", RegexOption.IGNORE_CASE)
    private val VOICE_SUFFIX_REGEX = Regex("\\s*\\(voice\\)\\s*$", RegexOption.IGNORE_CASE)

    private val DEPARTMENT_CN = mapOf(
        "Acting" to "演员",
        "Directing" to "导演",
        "Writing" to "编剧",
        "Production" to "制片",
        "Camera" to "摄影",
        "Editing" to "剪辑",
        "Art" to "美术",
        "Sound" to "音效",
        "Costume & Make-Up" to "服装化妆",
        "Visual Effects" to "特效",
        "Lighting" to "灯光",
        "Crew" to "制作",
    )

    private val GENDER_CN = mapOf(
        1 to "女",
        2 to "男",
        3 to "非二元",
    )

    fun normalizeTitle(raw: String): String =
        raw.trim()
            .replace(SEASON_SUFFIX_REGEX, "")
            .replace(PUNCT_REGEX, "")
            .lowercase()

    fun buildLibraryIndex(items: List<FnMediaItem>): TvLibraryMatchIndex {
        if (items.isEmpty()) return TvLibraryMatchIndex()
        val byId = HashMap<Int, FnMediaItem>()
        val byTitle = HashMap<String, FnMediaItem>(items.size * 2)
        for (item in items) {
            if (item.type.equals("Episode", ignoreCase = true) ||
                item.type.equals("LiveChannel", ignoreCase = true)
            ) {
                continue
            }
            if (item.tmdbId > 0 && !byId.containsKey(item.tmdbId)) {
                byId[item.tmdbId] = item
            }
            val norm = normalizeTitle(item.title)
            if (norm.isNotEmpty() && !byTitle.containsKey(norm)) {
                byTitle[norm] = item
            }
            val rawLower = item.title.trim().lowercase()
            if (rawLower.isNotEmpty() && !byTitle.containsKey(rawLower)) {
                byTitle[rawLower] = item
            }
        }
        return TvLibraryMatchIndex(byTmdbId = byId, byTitle = byTitle)
    }

    /**
     * 将演员参演作品按飞牛媒体库索引拆分为「已入库作品」与「未入库作品」。
     */
    fun partitionWorks(
        works: List<TmdbPersonWork>,
        index: TvLibraryMatchIndex,
    ): Pair<List<TvPersonWorkEntry>, List<TvPersonWorkEntry>> {
        if (works.isEmpty()) return emptyList<TvPersonWorkEntry>() to emptyList()
        val inLibrary = ArrayList<TvPersonWorkEntry>()
        val notInLibrary = ArrayList<TvPersonWorkEntry>(works.size)
        for (w in works) {
            val hit = if (!index.isEmpty) index.findMatch(w) else null
            if (hit != null) {
                inLibrary.add(TvPersonWorkEntry(work = w, libraryItem = hit))
            } else {
                notInLibrary.add(TvPersonWorkEntry(work = w, libraryItem = null))
            }
        }
        return inLibrary to notInLibrary
    }

    fun filterBucketOf(work: TmdbPersonWork): TvPersonWorkFilter = when (work.mediaType) {
        "movie" -> TvPersonWorkFilter.MOVIE
        "tv" -> TvPersonWorkFilter.SERIES
        else -> TvPersonWorkFilter.ALL
    }

    fun departmentLabel(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return DEPARTMENT_CN[trimmed] ?: trimmed
    }

    fun genderLabel(gender: Int): String = GENDER_CN[gender].orEmpty()

    fun cleanRoleLabel(work: TmdbPersonWork): String =
        work.character.ifBlank { work.job }
            .replace(VOICE_SUFFIX_REGEX, "")
            .trim()

    fun formatWorkMeta(work: TmdbPersonWork): String = buildList {
        if (work.year.isNotBlank()) add(work.year)
        if (work.mediaType == "movie") {
            add("电影")
        } else if (work.episodeCount > 0) {
            add("${work.episodeCount} 集")
        } else {
            add("剧集")
        }
    }.joinToString(" / ")

    /**
     * 按出生/逝世日期计算年龄或享年文案（对齐桌面端 personModel.ts）。
     */
    fun formatLifespan(
        birthday: String,
        deathday: String,
        today: LocalDate = LocalDate.now(),
    ): String {
        val b = birthday.trim()
        val d = deathday.trim()
        if (b.isEmpty()) return ""
        val bm = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})").find(b)
            ?: return if (d.isNotEmpty()) "$b - $d" else b
        val by = bm.groupValues[1].toIntOrNull() ?: return b
        val bmo = bm.groupValues[2].toIntOrNull() ?: return b
        val bd = bm.groupValues[3].toIntOrNull() ?: return b
        if (d.isNotEmpty()) {
            val dm = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})").find(d)
            if (dm != null) {
                val dy = dm.groupValues[1].toIntOrNull() ?: return "$b - $d"
                val dmo = dm.groupValues[2].toIntOrNull() ?: return "$b - $d"
                val dd = dm.groupValues[3].toIntOrNull() ?: return "$b - $d"
                var age = dy - by
                if (dmo < bmo || (dmo == bmo && dd < bd)) age -= 1
                return if (age in 1..129) "$b - $d（享年 $age 岁）" else "$b - $d"
            }
            return "$b - $d"
        }
        var age = today.year - by
        if (today.monthValue < bmo || (today.monthValue == bmo && today.dayOfMonth < bd)) age -= 1
        return if (age in 1..129) "$b（$age 岁）" else b
    }

    /**
     * 优先挑选代表作高清横图作为首屏氛围横幅；无横图则降级至演员肖像。
     */
    fun pickHeroBackdrop(info: TmdbPersonDetail?, fallbackAvatar: String?): TvPersonHeroBackdrop {
        val firstBackdrop = info?.works?.firstOrNull { !it.backdropUrl.isNullOrBlank() }?.backdropUrl
        if (!firstBackdrop.isNullOrBlank()) {
            return TvPersonHeroBackdrop(url = firstBackdrop, isAvatarFallback = false)
        }
        val avatar = info?.profileUrl?.takeIf { it.isNotBlank() }
            ?: fallbackAvatar?.takeIf { it.isNotBlank() }
        return TvPersonHeroBackdrop(url = avatar, isAvatarFallback = avatar != null)
    }

    /**
     * 将未入库参演作品封装为发现页种子条目，直达详情页触发 TMDB 富化与在线源搜源播放。
     */
    fun toDiscoverSeedItem(work: TmdbPersonWork): FnMediaItem = FnMediaItem(
        guid = "discover-tmdb-${work.mediaType}-${work.tmdbId}",
        title = work.title,
        type = if (work.mediaType == "movie") "Movie" else "TV",
        posterPath = work.posterUrl,
        backdropPath = work.backdropUrl ?: work.posterUrl,
        voteAverage = work.voteAverage,
        releaseYear = work.year,
        tmdbId = work.tmdbId,
    )
}
