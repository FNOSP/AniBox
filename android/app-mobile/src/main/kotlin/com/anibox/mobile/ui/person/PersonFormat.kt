package com.anibox.mobile.ui.person

import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.TmdbPersonDetail
import com.anibox.core.model.TmdbPersonWork
import com.anibox.mobile.ui.library.DiscoverMatcher
import java.time.LocalDate

enum class PersonWorkFilter(val label: String) {
    ALL("全部"),
    SERIES("剧集"),
    MOVIE("电影"),
}

data class PersonWorkEntry(
    val work: TmdbPersonWork,
    val libraryItem: FnMediaItem? = null,
) {
    val owned: Boolean get() = libraryItem != null
    val key: String get() = "${work.mediaType}_${work.tmdbId}"
}

data class PersonHeroBackdrop(
    val url: String?,
    val isAvatarFallback: Boolean,
)

object PersonFormat {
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

    fun departmentLabel(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return DEPARTMENT_CN[trimmed] ?: trimmed
    }

    fun genderLabel(gender: Int): String = GENDER_CN[gender].orEmpty()

    /**
     * 按出生/逝世日期计算年龄或享年文案（对齐桌面端 personModel.ts）。
     */
    fun formatLifespan(birthday: String, deathday: String): String {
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
        val now = LocalDate.now()
        var age = now.year - by
        if (now.monthValue < bmo || (now.monthValue == bmo && now.dayOfMonth < bd)) age -= 1
        return if (age in 1..129) "$b（$age 岁）" else b
    }

    /**
     * 优先挑选代表作横图作为首屏横幅；无横图则退回头像柔焦兜底。
     */
    fun pickHeroBackdrop(info: TmdbPersonDetail?, fallbackAvatar: String?): PersonHeroBackdrop {
        val firstBackdrop = info?.works?.firstOrNull { !it.backdropUrl.isNullOrBlank() }?.backdropUrl
        if (!firstBackdrop.isNullOrBlank()) {
            return PersonHeroBackdrop(url = firstBackdrop, isAvatarFallback = false)
        }
        val avatar = info?.profileUrl?.takeIf { it.isNotBlank() }
            ?: fallbackAvatar?.takeIf { it.isNotBlank() }
        return PersonHeroBackdrop(url = avatar, isAvatarFallback = avatar != null)
    }

    fun filterBucketOf(work: TmdbPersonWork): PersonWorkFilter = when (work.mediaType) {
        "movie" -> PersonWorkFilter.MOVIE
        "tv" -> PersonWorkFilter.SERIES
        else -> PersonWorkFilter.ALL
    }

    /**
     * 复用 DiscoverMatcher 标题索引将演员作品拆分为「库内已有」与「更多参演」。
     */
    fun partitionWorks(
        works: List<TmdbPersonWork>,
        libIndex: Map<String, FnMediaItem>,
    ): Pair<List<PersonWorkEntry>, List<PersonWorkEntry>> {
        if (works.isEmpty()) return emptyList<PersonWorkEntry>() to emptyList()
        val inLib = ArrayList<PersonWorkEntry>()
        val more = ArrayList<PersonWorkEntry>(works.size)
        for (w in works) {
            val hit = if (libIndex.isNotEmpty()) {
                val k1 = DiscoverMatcher.normalizeTitle(w.title)
                val k2 = DiscoverMatcher.normalizeTitle(w.originalTitle)
                (if (k1.isNotEmpty()) libIndex[k1] else null)
                    ?: (if (k2.isNotEmpty()) libIndex[k2] else null)
            } else {
                null
            }
            if (hit != null) {
                inLib.add(PersonWorkEntry(work = w, libraryItem = hit))
            } else {
                more.add(PersonWorkEntry(work = w, libraryItem = null))
            }
        }
        return inLib to more
    }

    fun toSeedMediaItem(work: TmdbPersonWork): FnMediaItem = FnMediaItem(
        guid = "discover-${work.tmdbId}",
        title = work.title,
        type = if (work.mediaType == "movie") "Movie" else "TV",
        posterPath = work.posterUrl,
        backdropPath = work.backdropUrl ?: work.posterUrl,
        voteAverage = work.voteAverage,
        releaseYear = work.year,
    )
}
