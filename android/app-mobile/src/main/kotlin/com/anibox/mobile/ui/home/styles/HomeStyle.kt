package com.anibox.mobile.ui.home.styles

import androidx.compose.ui.graphics.Color
import com.anibox.core.model.FnHomeData
import com.anibox.core.model.FnMediaItem
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.network.TmdbHeroEnrich

enum class HomeStyle(val label: String) {
    POSTER_GALLERY("方案A"),
    WIDE_BANNER("方案B"),
    PORTRAIT_FULL("方案C"),
}

data class ShowcaseSlide(
    val id: String,
    val title: String,
    val subtitle: String,
    val meta: String,
    val badge: String,
    val dominant: Color,
    val secondary: Color,
    val deep: Color,
    val imagePath: String? = null,
    val posterPath: String? = null,
    val logoPath: String? = null,
    val overview: String = "",
    val tagline: String = "",
    val voteAverage: Double = 0.0,
    val ratings: List<MultiRatingItem> = emptyList(),
    val releaseYear: String = "",
    val statusLabel: String = "",
    val isOngoing: Boolean = false,
    val episodeCount: Int = 0,
    val runtimeMin: Int = 0,
)

data class ShowcaseContinue(
    val id: String,
    val title: String,
    val episode: String,
    val remain: String,
    val progress: Float,
    val colorA: Color,
    val colorB: Color,
    val imagePath: String? = null,
    val isFavorite: Boolean = false,
    val watched: Boolean = false,
)

data class ShowcasePoster(
    val id: String,
    val title: String,
    val tag: String,
    val colorA: Color,
    val colorB: Color,
    val imagePath: String? = null,
    val type: String = "",
    val rawItem: FnMediaItem? = null,
)

data class ResolvedHomeFeed(
    val slides: List<ShowcaseSlide>,
    val continues: List<ShowcaseContinue>,
    val libraries: List<String>,
    val libraryGuidByName: Map<String, String> = emptyMap(),
    val libraryCategoryByName: Map<String, String> = emptyMap(),
    val postersByLibrary: Map<String, List<ShowcasePoster>>,
    val isRealData: Boolean,
)

private val ACCENT_PALETTES = listOf(
    Triple(Color(0xFF3E6FE0), Color(0xFF7B9CFF), Color(0xFF101B38)),
    Triple(Color(0xFFD97236), Color(0xFFFFB26B), Color(0xFF2B170C)),
    Triple(Color(0xFF8B47C7), Color(0xFFD08BFF), Color(0xFF1E102E)),
    Triple(Color(0xFF2F6E7D), Color(0xFF76C2D4), Color(0xFF13262C)),
    Triple(Color(0xFF8F3E56), Color(0xFFFF8DAA), Color(0xFF2C141C)),
    Triple(Color(0xFF3E6385), Color(0xFF82B3E0), Color(0xFF172433)),
)

object HomeShowcaseData {
    val todaySchedule = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    val previewFeed = ResolvedHomeFeed(
        slides = listOf(
            ShowcaseSlide("s1", "主推预览 1", "预览", "待登录飞牛加载真实海报", "预览", Color(0xFF3E6FE0), Color(0xFF7B9CFF), Color(0xFF101B38)),
            ShowcaseSlide("s2", "主推预览 2", "预览", "4K  Anime4K  特效字幕", "预览", Color(0xFFD97236), Color(0xFFFFB26B), Color(0xFF2B170C)),
            ShowcaseSlide("s3", "主推预览 3", "预览", "STRM  杜比视界", "预览", Color(0xFF8B47C7), Color(0xFFD08BFF), Color(0xFF1E102E)),
        ),
        continues = listOf(
            ShowcaseContinue("c1", "继续观看 1", "待接飞牛", "预览", 0.58f, Color(0xFF2F5296), Color(0xFF16223C)),
            ShowcaseContinue("c2", "继续观看 2", "待接飞牛", "预览", 0.28f, Color(0xFF8F4E29), Color(0xFF2E1A11)),
            ShowcaseContinue("c3", "继续观看 3", "待接飞牛", "预览", 0.65f, Color(0xFF5D3485), Color(0xFF21132E)),
        ),
        libraries = listOf("动漫", "电影", "剧集", "网盘", "STRM"),
        postersByLibrary = mapOf(
            "动漫" to listOf(
                ShowcasePoster("p1", "预览 1", "4K", Color(0xFF2F5296), Color(0xFF121C30)),
                ShowcasePoster("p2", "预览 2", "1080P", Color(0xFF94502A), Color(0xFF2B180E)),
                ShowcasePoster("p3", "预览 3", "HDR", Color(0xFF5F3588), Color(0xFF1F122B)),
                ShowcasePoster("p4", "预览 4", "ASS", Color(0xFF2F6E7D), Color(0xFF13262C)),
                ShowcasePoster("p5", "预览 5", "1080P", Color(0xFF8F3E56), Color(0xFF2C141C)),
                ShowcasePoster("p6", "预览 6", "完结", Color(0xFF3E6385), Color(0xFF172433)),
            )
        ),
        isRealData = false,
    )

    fun fromFnHomeData(
        data: FnHomeData?,
        heroRatingsByGuid: Map<String, List<MultiRatingItem>> = emptyMap(),
        heroEnrichByGuid: Map<String, TmdbHeroEnrich> = emptyMap(),
    ): ResolvedHomeFeed {
        if (data == null || (data.libraries.isEmpty() && data.continueWatching.isEmpty())) {
            return previewFeed
        }

        val slides = data.heroItems.mapIndexed { idx, item ->
            val (dom, sec, deep) = ACCENT_PALETTES[idx % ACCENT_PALETTES.size]
            val ratings = heroRatingsByGuid[item.guid].orEmpty()
            val enrich = heroEnrichByGuid[item.guid]
            val effectiveVote = item.voteAverage.takeIf { it > 0.0 }
                ?: enrich?.voteAverage?.takeIf { it > 0.0 }
                ?: 0.0
            val metaParts = buildList {
                if (item.releaseYear.isNotBlank()) add(item.releaseYear)
                if (effectiveVote > 0.0) add(String.format("%.1f 分", effectiveVote))
                val badge = item.badgeLabel
                if (badge.isNotBlank() && badge != item.releaseYear) add(badge)
            }
            val fnStatusRaw = item.status.trim()
            val (resolvedStatusLabel, resolvedOngoing) = when (fnStatusRaw) {
                "Returning Series", "On Air" -> "更新中" to true
                "Ended", "Canceled" -> "已完结" to false
                "Released" -> "已上映" to false
                else -> (enrich?.statusLabel.orEmpty()) to (enrich?.isOngoing == true)
            }
            // 集数只取飞牛真实入库/元数据，绝不用 TMDB 跨季总集数瞎填
            val realEpCount = when {
                item.localEpisodeCount > 0 -> item.localEpisodeCount
                item.totalEpisodeCount > 0 -> item.totalEpisodeCount
                else -> 0
            }
            ShowcaseSlide(
                id = item.guid,
                title = item.title,
                subtitle = item.type,
                meta = metaParts.joinToString("  ").ifBlank { "飞牛影视" },
                badge = item.badgeLabel.ifBlank { "推荐" },
                dominant = dom,
                secondary = sec,
                deep = deep,
                imagePath = item.backdropPath ?: item.posterPath ?: enrich?.posterUrl,
                posterPath = item.posterPath ?: enrich?.posterUrl ?: item.backdropPath,
                logoPath = item.logoPath ?: enrich?.logoUrl,
                overview = item.overview.replace("\n", " ").trim(),
                tagline = enrich?.tagline.orEmpty(),
                voteAverage = effectiveVote,
                ratings = ratings,
                releaseYear = item.releaseYear,
                statusLabel = resolvedStatusLabel,
                isOngoing = resolvedOngoing,
                episodeCount = realEpCount,
                runtimeMin = enrich?.runtimeMin ?: 0,
            )
        }.ifEmpty { previewFeed.slides }

        val continues = data.continueWatching.take(12).mapIndexed { idx, item ->
            val (dom, _, deep) = ACCENT_PALETTES[idx % ACCENT_PALETTES.size]
            val epText = if (item.episodeNumber > 0) "第 ${item.episodeNumber} 集" else "正片"
            val remainMin = ((item.durationSec - item.watchedSec).coerceAtLeast(0.0) / 60.0).toInt()
            val remainText = if (remainMin > 0) "剩 $remainMin 分钟" else ""
            ShowcaseContinue(
                id = item.guid,
                title = item.title,
                episode = epText,
                remain = remainText,
                progress = item.progress,
                colorA = dom,
                colorB = deep,
                imagePath = item.backdropPath ?: item.posterPath,
                isFavorite = item.isFavorite,
                watched = item.watched,
            )
        }

        val libNames = data.libraries.map { it.name }.ifEmpty { listOf("媒体库") }
        val libGuidByName = data.libraries.associate { it.name to it.guid }
        val libCategoryByName = data.libraries.associate { it.name to it.category }
        val posterMap = linkedMapOf<String, List<ShowcasePoster>>()
        data.libraries.forEach { lib ->
            val list = data.itemsByLibrary[lib.guid].orEmpty().mapIndexed { idx, item ->
                val (dom, _, deep) = ACCENT_PALETTES[idx % ACCENT_PALETTES.size]
                ShowcasePoster(
                    id = item.guid,
                    title = item.title,
                    tag = item.badgeLabel.ifBlank { item.releaseYear },
                    colorA = dom,
                    colorB = deep,
                    imagePath = item.posterPath ?: item.backdropPath,
                    type = item.type,
                    rawItem = item,
                )
            }
            posterMap[lib.name] = list
        }

        return ResolvedHomeFeed(
            slides = slides,
            continues = continues,
            libraries = libNames,
            libraryGuidByName = libGuidByName,
            libraryCategoryByName = libCategoryByName,
            postersByLibrary = posterMap,
            isRealData = true,
        )
    }
}
