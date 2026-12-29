package com.anibox.tv.ui.home

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.network.TmdbHeroEnrich
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 放映厅双轴羽化与元信息/续播纯算法模块（1:1 复刻桌面端 `54-spotlight-home.css`、`heroMeta.ts`、`spotlightMeta.ts`、`heroResume.ts`）。
 */
internal object TvSpotlightMetrics {
    /** 自动轮播单张停留时长（ms），对齐桌面端 SpotlightHero.tsx AUTO_MS = 7000 */
    const val AutoCycleMs: Long = 7000L

    /** 弹簧刚度，对齐桌面端 useHeroImmersiveWheel.ts SPRING_STIFFNESS = 250 */
    const val DockSpringStiffness: Float = 250f

    /** 首屏画布底色，与全站浅冷石墨氛围画布 `#1C1F26` 无缝衔接，告别实心死黑 */
    val CinemaCanvas: Color = Color(0xFF1C1F26)
}

/**
 * 解析首页 Hero 全屏横版剧照路径（严格杜绝误用竖版海报铺满 16:9 电视大屏）：
 * 1. 首选 TMDB 官方 16:9 高清横版剧照（[TmdbHeroEnrich.backdropUrl]）；
 * 2. 其次选用独立于竖版封面的横版路径（磁盘缓存的 TMDB 横图或飞牛真实 `backdrops` 字段）；
 * 3. 仅当 TMDB 富化流程已结束（[enrichLoaded] == true）且上述两项皆为空时，才允许最终兜底回退原图。
 */
internal fun resolveHeroBackdropPath(
    item: FnMediaItem,
    enrich: TmdbHeroEnrich?,
    enrichLoaded: Boolean,
): String? {
    val tmdbBackdrop = enrich?.backdropUrl?.trim()?.takeIf { it.isNotEmpty() }
    if (tmdbBackdrop != null) return tmdbBackdrop

    val rawBackdrop = item.backdropPath?.trim()?.takeIf { it.isNotEmpty() }
    val rawPoster = item.posterPath?.trim()?.takeIf { it.isNotEmpty() }
    if (rawBackdrop != null && rawBackdrop != rawPoster) {
        return rawBackdrop
    }

    return if (enrichLoaded) {
        rawBackdrop ?: rawPoster
    } else {
        null
    }
}

/**
 * TV 端首页自动轮播暂停判定（对齐桌面端 SpotlightHero.tsx）：
 * - 全屏沉浸态与展开停泊态（底部展示继续观看、右上缩为羽化小图）均保持自动轮播，
 *   避免屏幕右侧始终展示轮播进度点却静止不动造成「卡死」观感；
 * - 仅当轮播数 ≤ 1 或首屏不可见（滚动进入下方片库 / 启动页覆盖 / 应用退入后台）时暂停。
 */
internal fun shouldPauseHeroAutoCycle(
    itemCount: Int,
    autoPlayActive: Boolean,
): Boolean = itemCount <= 1 || !autoPlayActive

/**
 * 判断首页 Hero 舞台在纵向列表中的主体是否仍处于可见区：
 * - 首项不在可见列表（`firstVisibleItemIndex > 0`）→ 不可见；
 * - 首项滚出顶部超过自身高度的 45%（例如已滑至媒体库/片库区，仅留底部「继续观看」边角）→ 暂停轮播；
 * - 拉回首屏顶部后（无论停在停泊态还是全屏态）立即恢复为 true，驱动轮播点丝滑续走。
 */
internal fun isHeroStageSufficientlyVisible(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    heroItemHeightPx: Int,
): Boolean {
    if (firstVisibleItemIndex != 0) return false
    if (heroItemHeightPx <= 0) return firstVisibleItemScrollOffset <= 120
    return firstVisibleItemScrollOffset < (heroItemHeightPx * 0.45f)
}

/** 计算单源自动轮播在断点续走时的精确剩余毫秒数，确保进度点与切页绝对同源零失步。 */
internal fun computeHeroRemainingCycleMs(
    progress: Float,
    totalMs: Long = TvSpotlightMetrics.AutoCycleMs,
): Int {
    val safeTotal = totalMs.coerceAtLeast(16L)
    val remainingFrac = (1f - progress.coerceIn(0f, 1f))
    return (safeTotal * remainingFrac).roundToInt().coerceAtLeast(16)
}

/**
 * 有限斜率羽化展开曲线（对齐 `useHeroImmersiveWheel.ts:78` `1 - (1 - p)^2.6`）：
 * - 起点 p→0 导数有限，收尾零跳变；
 * - 中途羽化带充分展开，物理边恒定 alpha = 0，全程零方框硬边。
 */
internal fun computeSpotlightFeatherProgress(dockProgress: Float): Float {
    val p = dockProgress.coerceIn(0f, 1f)
    return when {
        p <= 0.0004f -> 0f
        p >= 0.9996f -> 1f
        else -> (1.0 - (1.0 - p).pow(2.6)).toFloat().coerceIn(0f, 1f)
    }
}

/**
 * 对照桌面端 `54-spotlight-home.css:202-319` + `izuko-tv/FeatherMask.kt`：
 * 9 段高精度 Smoothstep 左缘（4%..44%）与下缘（52%..95%，底部 5% 纯透安全带）双轴透明羽化。
 * - `fp == 0`（全屏态）时零离屏开销直接跳过；
 * - 遮罩四边外扩 `maskOverhang = 2.dp` 彻底消除小数 scale 下边缘 1px 亚像素灰线。
 */
internal fun Modifier.tvSpotlightFeather(
    featherProgressProvider: () -> Float,
    maskOverhang: Dp = 2.dp,
): Modifier = this
    .graphicsLayer {
        val fp = featherProgressProvider()
        compositingStrategy = if (fp > 0.001f) {
            CompositingStrategy.Offscreen
        } else {
            CompositingStrategy.Auto
        }
    }
    .drawWithContent {
        drawContent()
        val fp = featherProgressProvider().coerceIn(0f, 1f)
        if (fp <= 0.001f) return@drawWithContent

        val overhang = maskOverhang.toPx()
        val maskTopLeft = Offset(-overhang, -overhang)
        val maskSize = Size(size.width + overhang * 2f, size.height + overhang * 2f)

        // 左缘 9 段 Smoothstep（0%..4% 纯透保护带 -> 44% 完全不透明）
        val leftStops = arrayOf(
            0f to Color.Transparent,
            (fp * 0.04f) to Color.Transparent,
            (fp * 0.09f) to Color.Black.copy(alpha = 0.043f),
            (fp * 0.14f) to Color.Black.copy(alpha = 0.156f),
            (fp * 0.19f) to Color.Black.copy(alpha = 0.316f),
            (fp * 0.24f) to Color.Black.copy(alpha = 0.500f),
            (fp * 0.29f) to Color.Black.copy(alpha = 0.684f),
            (fp * 0.34f) to Color.Black.copy(alpha = 0.844f),
            (fp * 0.39f) to Color.Black.copy(alpha = 0.957f),
            (fp * 0.44f) to Color.Black,
            1f to Color.Black,
        )
        drawRect(
            brush = Brush.horizontalGradient(
                colorStops = leftStops,
                startX = 0f,
                endX = size.width,
            ),
            topLeft = maskTopLeft,
            size = maskSize,
            blendMode = BlendMode.DstIn,
        )

        // 下缘 9 段 Smoothstep（52% 完全不透明 -> 95%..100% 纯透安全带）
        val bottomStops = arrayOf(
            0f to Color.Black,
            (1f - fp * 0.48f) to Color.Black,
            (1f - fp * 0.426f) to Color.Black.copy(alpha = 0.957f),
            (1f - fp * 0.372f) to Color.Black.copy(alpha = 0.844f),
            (1f - fp * 0.319f) to Color.Black.copy(alpha = 0.684f),
            (1f - fp * 0.265f) to Color.Black.copy(alpha = 0.500f),
            (1f - fp * 0.211f) to Color.Black.copy(alpha = 0.316f),
            (1f - fp * 0.158f) to Color.Black.copy(alpha = 0.156f),
            (1f - fp * 0.104f) to Color.Black.copy(alpha = 0.043f),
            (1f - fp * 0.05f) to Color.Transparent,
            1f to Color.Transparent,
        )
        drawRect(
            brush = Brush.verticalGradient(
                colorStops = bottomStops,
                startY = 0f,
                endY = size.height,
            ),
            topLeft = maskTopLeft,
            size = maskSize,
            blendMode = BlendMode.DstIn,
        )
    }

internal data class TvSpotlightMeta(
    val rating: String = "",
    val year: String = "",
    val genresLabel: String = "",
    val statusText: String = "",
    val isLiveStatus: Boolean = false,
    val episodesText: String = "",
    val kindLabel: String = "",
)

internal data class TvHeroResumeMatch(
    val targetItem: FnMediaItem,
    val fromHistory: Boolean,
    val hasProgress: Boolean,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val progressPct: Int,
    val remainMin: Int,
)

internal data class TvHeroPlayButtonSpec(
    val title: String,
    val subtitle: String,
    val progressPct: Int,
)

private val AIRING_STATUS_SET = setOf("连载中", "更新中", "制作中", "后期制作")

internal fun isSeriesItem(item: FnMediaItem): Boolean {
    val t = item.type.trim().lowercase()
    if (t == "movie" || t == "video" || t == "livechannel") return false
    if (t == "tv" || t == "tvseries" || t == "season" || t == "episode" || t.contains("电视剧")) return true
    return item.localEpisodeCount > 0 || item.totalEpisodeCount > 0 || item.seasonNumber > 0 || item.episodeNumber > 0
}

/**
 * 1:1 复刻桌面端 `heroMeta.ts` + `spotlightMeta.ts`：
 * - 评分：TMDB 优先，飞牛兜底；
 * - 题材：TMDB 中文题材优先（最多 2 个，斜杠 `/` 分隔），过滤飞牛纯数字 ID，缺省回落「电影/剧集」；
 * - 状态与集数：飞牛本体优先，TMDB 补空；严禁中点分隔符。
 */
internal fun resolveSpotlightMeta(
    item: FnMediaItem,
    enrich: TmdbHeroEnrich?,
): TvSpotlightMeta {
    val isMovie = !isSeriesItem(item)
    val kindLabel = if (isMovie) "电影" else "剧集"

    val rawScore = (enrich?.voteAverage?.takeIf { it > 0.0 }) ?: item.voteAverage.takeIf { it > 0.0 }
    val rating = rawScore?.let { String.format(Locale.US, "%.1f", it) }.orEmpty()

    val year = item.releaseYear.trim().take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }.orEmpty()

    val cleanGenres = when {
        enrich != null && enrich.genres.isNotEmpty() -> enrich.genres.take(2)
        else -> item.genres.filter { g -> g.isNotBlank() && !g.all(Char::isDigit) }.take(2)
    }
    val genresLabel = if (cleanGenres.isNotEmpty()) cleanGenres.joinToString(" / ") else kindLabel

    val fnStatus = mapRawStatus(item.status, isMovie)
    val tmdbStatus = enrich?.statusLabel?.let { if (it == "更新中") "连载中" else it }.orEmpty()
    val statusText = fnStatus.ifBlank { tmdbStatus }
    val isLiveStatus = statusText in AIRING_STATUS_SET

    val local = item.localEpisodeCount.coerceAtLeast(0)
    val total = item.totalEpisodeCount.coerceAtLeast(0).takeIf { it > 0 } ?: (enrich?.episodeCount ?: 0)
    val aired = enrich?.airedEpisodeCount ?: 0

    val episodesText = if (isMovie) {
        ""
    } else {
        when {
            statusText == "已完结" -> {
                val n = if (total > 0) total else local
                if (n > 0) "全 $n 集" else ""
            }
            isLiveStatus -> {
                when {
                    local > 0 -> "更新至 $local 集"
                    total > 0 -> "全 $total 集"
                    aired > 0 -> "更新至 $aired 集"
                    else -> ""
                }
            }
            local > 0 && total > local -> "更新至 $local 集"
            total > 0 -> "全 $total 集"
            local > 0 -> "全 $local 集"
            else -> ""
        }
    }

    return TvSpotlightMeta(
        rating = rating,
        year = year,
        genresLabel = genresLabel,
        statusText = statusText,
        isLiveStatus = isLiveStatus,
        episodesText = episodesText,
        kindLabel = kindLabel,
    )
}

private fun mapRawStatus(raw: String, isMovie: Boolean): String {
    val s = raw.trim()
    if (s.isEmpty()) return ""
    if (isMovie) {
        return when (s) {
            "Released", "已上映" -> "已上映"
            "Post Production", "后期制作" -> "后期制作"
            "In Production", "制作中" -> "制作中"
            "Planned", "计划中" -> "计划中"
            else -> ""
        }
    }
    return when (s) {
        "Ended", "Canceled", "已完结" -> "已完结"
        "Returning Series", "In Production", "Planned", "Pilot", "连载中", "更新中" -> "连载中"
        else -> ""
    }
}

/**
 * 1:1 复刻桌面端 `heroResume.ts::findContinueMatch`：零额外网络请求从首页 continueWatching 命中续播进度。
 */
internal fun matchHeroContinue(
    hero: FnMediaItem,
    continueWatching: List<FnMediaItem>,
): TvHeroResumeMatch? {
    if (continueWatching.isEmpty()) return null
    val heroIsSeries = isSeriesItem(hero)
    val normHero = normalizeHeroTitle(hero.title)

    val hit = continueWatching.firstOrNull { c ->
        c.type != "LiveChannel" && (c.guid == hero.guid || (c.parentGuid.isNotBlank() && c.parentGuid == hero.guid))
    } ?: continueWatching.firstOrNull { c ->
        if (c.type == "LiveChannel") return@firstOrNull false
        val cIsMovie = c.type.equals("Movie", ignoreCase = true) || c.type.equals("Video", ignoreCase = true)
        if (heroIsSeries && cIsMovie) return@firstOrNull false
        if (!heroIsSeries && !cIsMovie) return@firstOrNull false
        normHero.isNotEmpty() && normalizeHeroTitle(c.title) == normHero
    } ?: return null

    val ts = hit.watchedSec.coerceAtLeast(0.0)
    val dur = hit.durationSec.coerceAtLeast(0.0)
    val finished = hit.watched || (dur > 0.0 && ts >= dur)
    val hasProgress = !finished && ts > 0.0
    val pct = if (hasProgress && dur > 0.0) {
        ((ts / dur) * 100.0).roundToInt().coerceIn(1, 99)
    } else {
        0
    }
    val remainMin = if (hasProgress && dur > ts) {
        ((dur - ts) / 60.0).roundToInt().coerceAtLeast(1)
    } else {
        0
    }
    return TvHeroResumeMatch(
        targetItem = hit,
        fromHistory = true,
        hasProgress = hasProgress,
        seasonNumber = hit.seasonNumber.coerceAtLeast(0),
        episodeNumber = hit.episodeNumber.coerceAtLeast(0),
        progressPct = pct,
        remainMin = remainMin,
    )
}

/**
 * 1:1 复刻桌面端 `heroResume.ts::formatHeroPlayButton`（严守无中点分隔符）。
 */
internal fun formatSpotlightPlayButton(
    item: FnMediaItem,
    meta: TvSpotlightMeta,
    resume: TvHeroResumeMatch?,
): TvHeroPlayButtonSpec {
    val isSeries = isSeriesItem(item)
    if (resume?.fromHistory == true) {
        if (isSeries && resume.episodeNumber > 0) {
            val epTag = if (resume.seasonNumber > 1) {
                "S${resume.seasonNumber}E${resume.episodeNumber}"
            } else {
                "第 ${resume.episodeNumber} 集"
            }
            val tail = when {
                resume.progressPct > 0 -> "${resume.progressPct}%"
                resume.remainMin > 0 -> "剩余 ${resume.remainMin} 分钟"
                else -> ""
            }
            return TvHeroPlayButtonSpec(
                title = "继续播放",
                subtitle = if (tail.isNotEmpty()) "$epTag $tail" else epTag,
                progressPct = if (resume.hasProgress) resume.progressPct else 0,
            )
        }
        val movieSub = when {
            resume.progressPct > 0 -> "已看 ${resume.progressPct}%"
            resume.remainMin > 0 -> "剩余 ${resume.remainMin} 分钟"
            else -> listOf(meta.year, meta.kindLabel).filter { it.isNotBlank() }.joinToString(" ")
        }
        return TvHeroPlayButtonSpec(
            title = "继续播放",
            subtitle = movieSub,
            progressPct = if (resume.hasProgress) resume.progressPct else 0,
        )
    }

    if (item.watchedSec > 10.0) {
        val pct = if (item.durationSec > 1.0) {
            ((item.watchedSec / item.durationSec) * 100.0).roundToInt().coerceIn(1, 99)
        } else {
            0
        }
        val sub = if (isSeries && item.episodeNumber > 0) {
            if (pct > 0) "第 ${item.episodeNumber} 集 $pct%" else "第 ${item.episodeNumber} 集"
        } else if (pct > 0) {
            "已看 $pct%"
        } else {
            listOf(meta.year, meta.kindLabel).filter { it.isNotBlank() }.joinToString(" ")
        }
        return TvHeroPlayButtonSpec(title = "继续播放", subtitle = sub, progressPct = pct)
    }

    if (isSeries) {
        return TvHeroPlayButtonSpec(
            title = "播放",
            subtitle = "第 1 集",
            progressPct = 0,
        )
    }

    return TvHeroPlayButtonSpec(
        title = "播放",
        subtitle = listOf(meta.year, meta.kindLabel).filter { it.isNotBlank() }.joinToString(" "),
        progressPct = 0,
    )
}

private fun normalizeHeroTitle(raw: String): String =
    raw.trim().lowercase().replace(Regex("\\s+"), " ")
