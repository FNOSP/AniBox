package com.anibox.core.network

import com.anibox.core.model.TmdbCastMember
import com.anibox.core.model.TmdbDetailExtras
import com.anibox.core.model.TmdbEpisodeMeta
import com.anibox.core.model.TmdbPersonDetail
import com.anibox.core.model.TmdbPersonWork
import com.anibox.core.model.TmdbRecommendation
import com.anibox.core.model.TmdbReviewItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class TmdbHeroEnrich(
    val tmdbId: Int? = null,
    val logoUrl: String? = null,
    val posterUrl: String? = null,
    val tagline: String = "",
    val statusLabel: String = "",
    val isOngoing: Boolean = false,
    val episodeCount: Int = 0,
    val airedEpisodeCount: Int = 0,
    val runtimeMin: Int = 0,
    val voteAverage: Double = 0.0,
    val genres: List<String> = emptyList(),
    val backdropUrl: String? = null,
)

/**
 * TMDB 元数据客户端（对齐 src-tauri/src/tmdb.rs + mirror_sign.rs）：
 * 负责拉取透明底中文片名 Logo、演职员/声优表、评分与评论、相关推荐。
 */
class TmdbLogoClient(
    private val secret: String = "",
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    val isConfigured: Boolean
        get() = secret.isNotBlank()

    suspend fun findTitleLogoUrl(
        title: String,
        isMovie: Boolean = false,
        year: String = "",
    ): String? = fetchHeroEnrich(title = title, isMovie = isMovie, year = year).logoUrl

    /**
     * 一次搜索同时返回 (tmdbId, logoUrl)，供首页横幅复用 tmdbId 拉取 MDBList 多平台评分。
     */
    suspend fun findTitleLogoAndId(
        title: String,
        isMovie: Boolean = false,
        year: String = "",
    ): Pair<Int?, String?> {
        val enrich = fetchHeroEnrich(title = title, isMovie = isMovie, year = year)
        return enrich.tmdbId to enrich.logoUrl
    }

    /**
     * 一次 TMDB 详情请求拉齐首页轮播所需全部增强字段：
     * tmdbId / 透明 Logo / 竖版封面兜底 / 连载状态（更新中/已完结/已上映）/ 总集数或片长 / TMDB 评分。
     */
    suspend fun fetchHeroEnrich(
        title: String,
        isMovie: Boolean = false,
        year: String = "",
        tmdbIdHint: Int = 0,
    ): TmdbHeroEnrich = withContext(Dispatchers.IO) {
        if (!isConfigured || (title.isBlank() && tmdbIdHint <= 0)) return@withContext TmdbHeroEnrich()
        runCatching {
            val mt = if (isMovie) "movie" else "tv"
            val id = if (tmdbIdHint > 0) tmdbIdHint else searchTmdbId(title, mt, year) ?: return@runCatching TmdbHeroEnrich()
            val detailPath = "/3/$mt/$id?language=zh-CN&append_to_response=images&include_image_language=zh-CN,zh,en,ja,ko,null"
            val detail = getSigned(detailPath) ?: return@runCatching TmdbHeroEnrich(tmdbId = id)
            val logos = (detail["images"] as? JsonObject)?.get("logos") as? JsonArray
            val bestLogo = logos?.let { pickBestLogo(it) }
            val logoUrl = bestLogo?.let { "$TMDB_MIRROR_BASE/img/t/p/w500$it" }
            val posterUrl = detail.str("poster_path")?.let { "$TMDB_MIRROR_BASE/img/t/p/w500$it" }
            val backdropUrl = pickBestBackdropPath(detail)?.let { "$TMDB_MIRROR_BASE/img/t/p/w1280$it" }

            val rawStatus = detail.str("status").orEmpty()
            val isOngoing = rawStatus == "Returning Series" || rawStatus == "In Production" ||
                rawStatus == "Planned" || rawStatus == "Pilot"
            val statusLabel = when (rawStatus) {
                "Returning Series", "In Production", "Planned", "Pilot" -> "连载中"
                "Ended", "Canceled" -> "已完结"
                "Released" -> "已上映"
                "Post Production" -> "后期制作"
                else -> ""
            }
            val episodeCount = detail.int("number_of_episodes") ?: 0
            val lastEpObj = detail["last_episode_to_air"] as? JsonObject
            val airedEpisodeCount = lastEpObj?.int("episode_number") ?: 0
            val runtimeMin = detail.int("runtime") ?: 0
            val voteAverage = detail.double("vote_average") ?: 0.0
            val tagline = detail.str("tagline")?.trim().orEmpty()
            val genres = (detail["genres"] as? JsonArray).orEmpty().mapNotNull { el ->
                (el as? JsonObject)?.str("name")
            }.take(2)

            TmdbHeroEnrich(
                tmdbId = id,
                logoUrl = logoUrl,
                posterUrl = posterUrl,
                tagline = tagline,
                statusLabel = statusLabel,
                isOngoing = isOngoing,
                episodeCount = episodeCount,
                airedEpisodeCount = airedEpisodeCount,
                runtimeMin = runtimeMin,
                voteAverage = voteAverage,
                genres = genres,
                backdropUrl = backdropUrl,
            )
        }.getOrDefault(TmdbHeroEnrich())
    }

    /**
     * 一次详情请求拉齐：透明 Logo + 演职员/声优 + 评分/题材/评论 + 相关推荐。
     */
    suspend fun fetchDetailExtras(
        title: String,
        isMovie: Boolean = false,
        year: String = "",
    ): TmdbDetailExtras? = withContext(Dispatchers.IO) {
        if (!isConfigured || title.isBlank()) return@withContext null
        runCatching {
            val mt = if (isMovie) "movie" else "tv"
            val id = searchTmdbId(title, mt) ?: return@runCatching null
            val append = if (isMovie) {
                "images,credits,recommendations,similar,reviews"
            } else {
                "images,aggregate_credits,credits,recommendations,similar,reviews"
            }
            val detailPath = "/3/$mt/$id?language=zh-CN&append_to_response=$append&include_image_language=zh-CN,zh,en,ja,ko,null"
            val detail = getSigned(detailPath) ?: return@runCatching null

            val imagesObj = detail["images"] as? JsonObject
            val logosArr = imagesObj?.get("logos") as? JsonArray
            val logoUrl = logosArr?.let { pickBestLogo(it) }?.let { "$TMDB_MIRROR_BASE/img/t/p/w500$it" }
            val backdrops = parseImagePool(imagesObj?.get("backdrops") as? JsonArray, "w780", 24)
            val posters = parseImagePool(imagesObj?.get("posters") as? JsonArray, "w500", 24)
            val logos = parseImagePool(logosArr, "w500", 12)

            val genres = (detail["genres"] as? JsonArray).orEmpty().mapNotNull { el ->
                (el as? JsonObject)?.str("name")
            }

            val cast = parseCast(detail, isMovie)
            val recs = parseRecommendations(detail)
            var reviews = parseReviews(detail["reviews"] as? JsonObject)
            if (reviews.isEmpty()) {
                val allReviews = getSigned("/3/$mt/$id/reviews?page=1")
                reviews = parseReviews(allReviews)
            }

            val rawStatus = detail.str("status").orEmpty()
            val cnStatus = when (rawStatus) {
                "Returning Series" -> "连载中"
                "Ended" -> "已完结"
                "Released" -> "已上映"
                "In Production" -> "制作中"
                else -> rawStatus
            }

            TmdbDetailExtras(
                tmdbId = id,
                logoUrl = logoUrl,
                voteAverage = detail.double("vote_average") ?: 0.0,
                voteCount = detail.int("vote_count") ?: 0,
                status = cnStatus,
                genres = genres,
                cast = cast,
                reviews = reviews,
                recommendations = recs,
                backdrops = backdrops,
                posters = posters,
                logos = logos,
            )
        }.getOrNull()
    }

    /**
     * 对齐桌面端 tmdb_season_stills：拉取整季单集真实中文集标题、单集简介与高清剧照。
     */
    suspend fun fetchSeasonEpisodes(
        tmdbId: Int,
        seasonNumber: Int,
    ): Map<Int, TmdbEpisodeMeta> = withContext(Dispatchers.IO) {
        if (!isConfigured || tmdbId <= 0 || seasonNumber < 0) return@withContext emptyMap()
        runCatching {
            val path = "/3/tv/$tmdbId/season/$seasonNumber?language=zh-CN"
            val obj = getSigned(path) ?: return@runCatching emptyMap()
            val eps = (obj["episodes"] as? JsonArray).orEmpty()
            eps.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val num = o.int("episode_number") ?: return@mapNotNull null
                val still = o.str("still_path")?.let { "$TMDB_MIRROR_BASE/img/t/p/w500$it" }
                num to TmdbEpisodeMeta(
                    episodeNumber = num,
                    name = o.str("name").orEmpty(),
                    overview = o.str("overview").orEmpty(),
                    stillUrl = still,
                )
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    /**
     * 对齐桌面端 tmdb_person：拉取演员/演职人员详细资料与全部参演/制作作品（movie + tv 合并去重）。
     * 若缺少 id 则按姓名先走 /3/search/person 精确匹配 -> popularity 降序兜底。
     */
    suspend fun fetchPersonDetail(
        id: Int = 0,
        name: String = "",
    ): Result<TmdbPersonDetail> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.failure(IllegalStateException("TMDB 镜像未配置"))
        runCatching {
            val resolvedId = if (id > 0) {
                id
            } else {
                val trimmed = name.trim()
                if (trimmed.isEmpty()) error("缺少合法的演职人员 id 或姓名")
                val cacheKey = trimmed.lowercase()
                personIdCache[cacheKey] ?: run {
                    val q = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
                    val sr = getSigned("/3/search/person?query=$q&language=zh-CN&page=1")
                        ?: error("未获取到演职人员搜索结果")
                    val picked = pickSearchPersonId(sr, trimmed)
                        ?: error("未在 TMDB 找到「$trimmed」")
                    personIdCache[cacheKey] = picked
                    picked
                }
            }
            personCache[resolvedId]?.let { return@runCatching it }
            val path = "/3/person/$resolvedId?language=zh-CN&append_to_response=combined_credits,external_ids"
            val d = getSigned(path) ?: error("拉取演职人员详情失败")
            val detail = parsePersonDetail(d, resolvedId)
            personCache[resolvedId] = detail
            detail
        }
    }

    private fun pickSearchPersonId(searchObj: JsonObject, name: String): Int? {
        val arr = searchObj["results"] as? JsonArray ?: return null
        val needle = name.trim().lowercase()
        var bestExact = false
        var bestPop = -1.0
        var bestId: Int? = null
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val pid = o.int("id")?.takeIf { it > 0 } ?: continue
            val nm = o.str("name").orEmpty().trim().lowercase()
            val orig = o.str("original_name").orEmpty().trim().lowercase()
            val exact = needle.isNotEmpty() && (nm == needle || orig == needle)
            val pop = o.double("popularity") ?: 0.0
            if (bestId == null || (exact && !bestExact) || (exact == bestExact && pop > bestPop)) {
                bestId = pid
                bestExact = exact
                bestPop = pop
            }
        }
        return bestId
    }

    private fun parsePersonDetail(d: JsonObject, fallbackId: Int): TmdbPersonDetail {
        val credits = d["combined_credits"] as? JsonObject
        val workMap = LinkedHashMap<Pair<String, Int>, TmdbPersonWork>()

        // cast 优先：保留角色名
        ((credits?.get("cast") as? JsonArray).orEmpty()).forEach { el ->
            val o = el as? JsonObject ?: return@forEach
            val work = parsePersonWork(o) ?: return@forEach
            val key = work.mediaType to work.tmdbId
            if (!workMap.containsKey(key)) {
                workMap[key] = work
            }
        }
        // crew 补齐：同一作品合并 job 与缺失字段
        ((credits?.get("crew") as? JsonArray).orEmpty()).forEach { el ->
            val o = el as? JsonObject ?: return@forEach
            val work = parsePersonWork(o) ?: return@forEach
            val key = work.mediaType to work.tmdbId
            val existing = workMap[key]
            if (existing == null) {
                workMap[key] = work
            } else {
                workMap[key] = existing.copy(
                    job = existing.job.ifBlank { work.job },
                    posterUrl = existing.posterUrl ?: work.posterUrl,
                    backdropUrl = existing.backdropUrl ?: work.backdropUrl,
                    year = existing.year.ifBlank { work.year },
                    episodeCount = if (existing.episodeCount > 0) existing.episodeCount else work.episodeCount,
                )
            }
        }

        val works = workMap.values.sortedWith(
            compareByDescending<TmdbPersonWork> { it.voteCount }
                .thenByDescending { it.year.toIntOrNull() ?: 0 },
        )
        val aka = ((d["also_known_as"] as? JsonArray).orEmpty())
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .distinct()
            .take(4)

        return TmdbPersonDetail(
            tmdbId = d.int("id") ?: fallbackId,
            name = d.str("name").orEmpty(),
            originalName = d.str("original_name").orEmpty(),
            profileUrl = d.str("profile_path")?.let { "$TMDB_MIRROR_BASE/img/t/p/w500$it" },
            biography = d.str("biography").orEmpty().trim(),
            birthday = d.str("birthday").orEmpty(),
            deathday = d.str("deathday").orEmpty(),
            placeOfBirth = d.str("place_of_birth").orEmpty(),
            knownFor = d.str("known_for_department").orEmpty(),
            gender = d.int("gender") ?: 0,
            alsoKnownAs = aka,
            works = works,
        )
    }

    private fun parsePersonWork(o: JsonObject): TmdbPersonWork? {
        val mt = o.str("media_type") ?: return null
        if (mt != "movie" && mt != "tv") return null
        val id = o.int("id")?.takeIf { it > 0 } ?: return null
        val title = if (mt == "movie") {
            o.str("title") ?: o.str("original_title")
        } else {
            o.str("name") ?: o.str("original_name")
        } ?: return null
        val origTitle = if (mt == "movie") o.str("original_title") else o.str("original_name")
        val dateStr = if (mt == "movie") o.str("release_date") else o.str("first_air_date")
        return TmdbPersonWork(
            tmdbId = id,
            mediaType = mt,
            title = title,
            originalTitle = origTitle.orEmpty(),
            posterUrl = o.str("poster_path")?.let { "$TMDB_MIRROR_BASE/img/t/p/w342$it" },
            backdropUrl = o.str("backdrop_path")?.let { "$TMDB_MIRROR_BASE/img/t/p/w1280$it" },
            year = dateStr.orEmpty().take(4),
            voteAverage = o.double("vote_average") ?: 0.0,
            voteCount = o.int("vote_count") ?: 0,
            character = o.str("character").orEmpty(),
            job = o.str("job").orEmpty(),
            episodeCount = o.int("episode_count") ?: 0,
        )
    }

    private fun searchTmdbId(title: String, mt: String, year: String = ""): Int? {
        val q = URLEncoder.encode(title.trim(), "UTF-8").replace("+", "%20")
        val targetYear = year.trim().take(4).toIntOrNull()
        val yearParam = when {
            targetYear == null -> ""
            mt == "movie" -> "&year=$targetYear"
            else -> "&first_air_date_year=$targetYear"
        }
        val searchRes = getSigned("/3/search/$mt?query=$q&language=zh-CN$yearParam")
            ?: return null
        var results = searchRes["results"] as? JsonArray ?: return null
        if (results.isEmpty() && yearParam.isNotEmpty()) {
            // 年份精确过滤为空时，回退无年份搜索但仍校验年份差 <= 1 防止错配同名老片
            val fallbackRes = getSigned("/3/search/$mt?query=$q&language=zh-CN") ?: return null
            results = fallbackRes["results"] as? JsonArray ?: return null
        }
        if (results.isEmpty()) return null
        val picked = if (targetYear != null) {
            results.firstOrNull { el ->
                val obj = el as? JsonObject ?: return@firstOrNull false
                val dateStr = obj.str("first_air_date") ?: obj.str("release_date") ?: ""
                val y = dateStr.take(4).toIntOrNull() ?: return@firstOrNull false
                kotlin.math.abs(y - targetYear) <= 1
            } as? JsonObject
        } else {
            results.firstOrNull() as? JsonObject
        } ?: return null
        return (picked["id"] as? JsonPrimitive)?.intOrNull
    }

    private fun parseCast(detail: JsonObject, isMovie: Boolean): List<TmdbCastMember> {
        val rawList = if (!isMovie) {
            ((detail["aggregate_credits"] as? JsonObject)?.get("cast") as? JsonArray)
                ?.takeIf { it.isNotEmpty() }
                ?: ((detail["credits"] as? JsonObject)?.get("cast") as? JsonArray)
        } else {
            (detail["credits"] as? JsonObject)?.get("cast") as? JsonArray
        }.orEmpty()

        return rawList.take(14).mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val name = o.str("name") ?: o.str("original_name") ?: return@mapNotNull null
            val character = o.str("character") ?: run {
                val roles = o["roles"] as? JsonArray
                (roles?.firstOrNull() as? JsonObject)?.str("character").orEmpty()
            }
            val profile = o.str("profile_path")?.let { "$TMDB_MIRROR_BASE/img/t/p/w185$it" }
            TmdbCastMember(
                id = o.int("id") ?: 0,
                name = name,
                character = character,
                profileUrl = profile,
            )
        }
    }

    private fun parseReviews(reviewsObj: JsonObject?): List<TmdbReviewItem> {
        val list = (reviewsObj?.get("results") as? JsonArray).orEmpty()
        return list.take(6).mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val content = o.str("content")?.trim().orEmpty()
            if (content.isEmpty()) return@mapNotNull null
            val author = o.str("author") ?: "匿名用户"
            val rating = (o["author_details"] as? JsonObject)?.double("rating")
            val date = o.str("created_at")?.take(10).orEmpty()
            TmdbReviewItem(author = author, rating = rating, content = content, createdAt = date)
        }
    }

    private fun parseRecommendations(detail: JsonObject): List<TmdbRecommendation> {
        val primary = ((detail["recommendations"] as? JsonObject)?.get("results") as? JsonArray).orEmpty()
        val fallback = ((detail["similar"] as? JsonObject)?.get("results") as? JsonArray).orEmpty()
        val source = if (primary.isNotEmpty()) primary else fallback
        return source.take(12).mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o.int("id") ?: return@mapNotNull null
            val title = o.str("name") ?: o.str("title") ?: return@mapNotNull null
            val poster = o.str("poster_path")?.let { "$TMDB_MIRROR_BASE/img/t/p/w342$it" }
            val date = o.str("first_air_date") ?: o.str("release_date") ?: ""
            TmdbRecommendation(
                id = id,
                title = title,
                posterUrl = poster,
                year = date.take(4),
                voteAverage = o.double("vote_average") ?: 0.0,
            )
        }
    }

    private fun parseImagePool(arr: JsonArray?, size: String, limit: Int): List<String> {
        if (arr == null) return emptyList()
        return arr.mapNotNull { el ->
            (el as? JsonObject)?.str("file_path")
        }.distinct().take(limit).map { "$TMDB_MIRROR_BASE/img/t/p/$size$it" }
    }

    private fun pickBestLogo(logos: JsonArray): String? {
        val items = logos.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val path = obj.str("file_path") ?: return@mapNotNull null
            val lang = obj.str("iso_639_1").orEmpty()
            lang to path
        }
        return items.firstOrNull { it.first == "zh" }?.second
            ?: items.firstOrNull { it.first == "ja" }?.second
            ?: items.firstOrNull { it.first == "en" }?.second
            ?: items.firstOrNull()?.second
    }

    /**
     * 对齐桌面端 `src-tauri/src/tmdb/normalize.rs::pick_hero_path`：
     * 1. 优先取顶层主图 `backdrop_path`（TMDB 官方 16:9 横版默认剧照）；
     * 2. 若顶层为空，再从 `images.backdrops` 中优先选横版（width > height）且分辨率最高的有效路径；
     * 3. 均为空返回 null，交由上游回退飞牛横版剧照。
     */
    internal fun pickBestBackdropPath(detail: JsonObject): String? {
        detail.str("backdrop_path")?.let { return it }
        val arr = (detail["images"] as? JsonObject)?.get("backdrops") as? JsonArray ?: return null
        var bestLandscapePath: String? = null
        var bestLandscapeArea = -1L
        var fallbackPath: String? = null
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val path = obj.str("file_path") ?: continue
            if (fallbackPath == null) fallbackPath = path
            val w = obj.int("width") ?: 0
            val h = obj.int("height") ?: 0
            val ratio = obj.double("aspect_ratio") ?: if (w > 0 && h > 0) w.toDouble() / h.toDouble() else 0.0
            val isLandscape = (w > 0 && h > 0 && w > h) || ratio >= 1.2
            if (isLandscape) {
                val area = if (w > 0 && h > 0) w.toLong() * h.toLong() else 0L
                if (bestLandscapePath == null || area > bestLandscapeArea) {
                    bestLandscapePath = path
                    bestLandscapeArea = area
                }
            }
        }
        return bestLandscapePath ?: fallbackPath
    }

    private fun getSigned(pathWithQuery: String): JsonObject? {
        val ts = System.currentTimeMillis() / 1000L
        val sig = MirrorSigner.sign(secret, ts, "GET", pathWithQuery, "")
        val req = Request.Builder()
            .url("$TMDB_MIRROR_BASE$pathWithQuery")
            .get()
            .header("x-fntv-app", MirrorSigner.APP_ID)
            .header("x-fntv-ts", ts.toString())
            .header("x-fntv-sign", sig)
            .build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val text = resp.body?.string().orEmpty()
            runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.double(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    companion object {
        const val TMDB_MIRROR_BASE = "https://tmdb.690075.xyz"
        private val personCache = java.util.concurrent.ConcurrentHashMap<Int, TmdbPersonDetail>()
        private val personIdCache = java.util.concurrent.ConcurrentHashMap<String, Int>()
    }
}
