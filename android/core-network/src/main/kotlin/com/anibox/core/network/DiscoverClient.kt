package com.anibox.core.network

import com.anibox.core.model.BgmCalendarDay
import com.anibox.core.model.BgmCalendarItem
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.DiscoverShelfDef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 发现页真实数据客户端（对齐桌面端 polarisDiscover + tmdb_discover + tmdb_search + bgm_calendar）：
 * - TMDB 趋势 / 货架 / 分类筛选 / 全局搜索：走同一套 MirrorSigner 签名镜像；
 * - Bangumi 每日新番放送表：直连官方公开接口 https://api.bgm.tv/calendar。
 */
class DiscoverClient(
    private val tmdbSecret: String = "",
    private val bgmSecret: String = "",
    cacheDir: File? = null,
) {
    private val diskCache = cacheDir?.let { DiscoverDiskCache(it) }
    private val json = Json { ignoreUnknownKeys = true }
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    val isTmdbConfigured: Boolean
        get() = tmdbSecret.isNotBlank()

    suspend fun fetchShelf(
        def: DiscoverShelfDef,
        page: Int = 1,
        force: Boolean = false,
    ): List<DiscoverMediaItem> =
        withContext(Dispatchers.IO) {
            if (!force && page == 1) {
                diskCache?.read<List<DiscoverMediaItem>>("shelf_${def.key}")?.takeIf { it.isNotEmpty() }
                    ?.let { return@withContext it }
            }
            if (!isTmdbConfigured) return@withContext emptyList()
            val fetched = runCatching {
                val path = buildShelfPath(def, page)
                val obj = getTmdbSigned(path) ?: return@runCatching emptyList()
                val arr = obj["results"] as? JsonArray ?: return@runCatching emptyList()
                val raw = arr.mapNotNull { parseTmdbItem(it as? JsonObject, def.mediaType) }
                if (def.animeFilter) {
                    raw.filter { item ->
                        item.mediaType == "tv"
                    }
                } else {
                    raw
                }
            }.getOrDefault(emptyList())
            if (fetched.isNotEmpty() && page == 1) {
                diskCache?.write("shelf_${def.key}", fetched)
            }
            fetched
        }

    suspend fun fetchClassicDiscover(
        mediaType: String,
        subTab: String, // "season" | "popular" | "upcoming"
        sortByRating: Boolean,
        page: Int = 1,
    ): List<DiscoverMediaItem> = withContext(Dispatchers.IO) {
        if (!isTmdbConfigured) return@withContext emptyList()
        runCatching {
            val today = LocalDate.now()
            val fmt = DateTimeFormatter.ISO_LOCAL_DATE
            val params = mutableListOf("language=zh-CN", "page=$page")
            val dateField = if (mediaType == "movie") "primary_release_date" else "first_air_date"

            when (subTab) {
                "season" -> {
                    params += "$dateField.gte=${today.minusDays(90).format(fmt)}"
                    params += "$dateField.lte=${today.plusDays(14).format(fmt)}"
                    params += "sort_by=${if (sortByRating) "vote_average.desc" else "popularity.desc"}"
                    if (sortByRating) params += "vote_count.gte=20"
                }
                "upcoming" -> {
                    params += "$dateField.gte=${today.plusDays(1).format(fmt)}"
                    params += "$dateField.lte=${today.plusDays(180).format(fmt)}"
                    params += "sort_by=${if (sortByRating) "vote_average.desc" else "popularity.desc"}"
                }
                else -> {
                    params += "sort_by=${if (sortByRating) "vote_average.desc" else "popularity.desc"}"
                    if (sortByRating) params += "vote_count.gte=200"
                }
            }
            val path = "/3/discover/$mediaType?${params.joinToString("&")}"
            val obj = getTmdbSigned(path) ?: return@runCatching emptyList()
            val arr = obj["results"] as? JsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { parseTmdbItem(it as? JsonObject, mediaType) }
        }.getOrDefault(emptyList())
    }

    suspend fun searchTmdb(query: String, page: Int = 1): List<DiscoverMediaItem> =
        withContext(Dispatchers.IO) {
            if (!isTmdbConfigured || query.isBlank()) return@withContext emptyList()
            runCatching {
                val encoded = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
                val path = "/3/search/multi?language=zh-CN&query=$encoded&page=$page&include_adult=false"
                val obj = getTmdbSigned(path) ?: return@runCatching emptyList()
                val arr = obj["results"] as? JsonArray ?: return@runCatching emptyList()
                arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val mt = o.str("media_type").orEmpty()
                    if (mt != "tv" && mt != "movie") return@mapNotNull null
                    parseTmdbItem(o, mt)
                }
            }.getOrDefault(emptyList())
        }

    suspend fun fetchBgmCalendar(force: Boolean = false): List<BgmCalendarDay> = withContext(Dispatchers.IO) {
        if (!force) {
            diskCache?.read<List<BgmCalendarDay>>("bgm_calendar_v3")?.takeIf { it.isNotEmpty() }
                ?.let { return@withContext it }
        }
        val days = fetchRawBgmCalendar()
        if (days.isNotEmpty()) {
            diskCache?.write("bgm_calendar_v3", days)
        }
        days
    }

    suspend fun enrichBgmAiringTimes(
        days: List<BgmCalendarDay>,
        force: Boolean = false,
    ): List<BgmCalendarDay> =
        withContext(Dispatchers.IO) {
            if (days.isEmpty()) return@withContext days
            val hasTimesAlready = !force && days.any { d -> d.items.any { it.airTimeLabel.isNotBlank() } }
            if (hasTimesAlready) return@withContext days
            val airMap = fetchWeeklyAiringMap()
            if (airMap.isEmpty()) return@withContext days
            val enriched = days.map { day ->
                day.copy(
                    items = day.items.map { item ->
                        val hit = findAiringMatch(airMap, item.name, item.nameCn)
                        if (hit != null) {
                            item.copy(airTimeLabel = hit.first, nextEpisodeLabel = hit.second)
                        } else {
                            item
                        }
                    }
                )
            }
            if (enriched.isNotEmpty()) {
                diskCache?.write("bgm_calendar_v3", enriched)
            }
            enriched
        }

    private fun fetchRawBgmCalendar(): List<BgmCalendarDay> {
        val endpoints = buildList {
            if (bgmSecret.isNotBlank()) {
                add("https://bgm.690075.xyz/calendar" to true)
                add("https://fntv-bgm-mirror.122983191.workers.dev/calendar" to true)
            }
            add("https://api.bgm.tv/calendar" to false)
        }
        for ((url, useMirror) in endpoints) {
            val parsed = runCatching {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", "application/json")
                if (useMirror) {
                    val ts = System.currentTimeMillis() / 1000L
                    val sig = MirrorSigner.sign(bgmSecret, ts, "GET", "/calendar", "")
                    reqBuilder
                        .header("x-fntv-app", MirrorSigner.APP_ID)
                        .header("x-fntv-ts", ts.toString())
                        .header("x-fntv-sign", sig)
                } else {
                    reqBuilder.header(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                    )
                }
                val text = http.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        System.err.println("AniBoxDiscover: bgm calendar $url HTTP ${resp.code}")
                        return@use ""
                    }
                    resp.body?.string().orEmpty()
                }
                if (text.isBlank()) return@runCatching emptyList()
                parseBgmCalendarArray(text)
            }.onFailure { err ->
                System.err.println("AniBoxDiscover: bgm calendar $url err: ${err.message}")
            }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) return parsed
        }
        return emptyList()
    }

    private fun fetchWeeklyAiringMap(): Map<String, Pair<String, String>> = runCatching {
        val zone = ZoneId.systemDefault()
        val monday = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val startSec = monday.atStartOfDay(zone).toEpochSecond() - 12 * 3600
        val endSec = monday.plusDays(7).atStartOfDay(zone).toEpochSecond() + 12 * 3600

        val query = """
            query (${'$'}a: Int, ${'$'}b: Int, ${'$'}p: Int) {
              Page(page: ${'$'}p, perPage: 50) {
                pageInfo { hasNextPage }
                airingSchedules(airingAt_greater: ${'$'}a, airingAt_lesser: ${'$'}b, sort: TIME) {
                  episode
                  airingAt
                  media { title { native romaji english } }
                }
              }
            }
        """.trimIndent()

        val result = HashMap<String, Pair<String, String>>()
        val timeFmt = SimpleDateFormat("HH:mm", Locale.US)
        val mediaType = "application/json; charset=utf-8".toMediaType()

        val anilistHttp = http.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        for (page in 1..2) {
            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("a", startSec)
                    put("b", endSec)
                    put("p", page)
                }
            }.toString()
            val req = Request.Builder()
                .url("https://graphql.anilist.co")
                .post(payload.toRequestBody(mediaType))
                .header("Accept", "application/json")
                .build()
            val obj = anilistHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val text = resp.body?.string().orEmpty()
                runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            } ?: break

            val pageObj = (obj["data"] as? JsonObject)?.get("Page") as? JsonObject ?: break
            val schedules = (pageObj["airingSchedules"] as? JsonArray).orEmpty()
            for (el in schedules) {
                val o = el as? JsonObject ?: continue
                val ep = o.int("episode") ?: 0
                val airingAt = (o["airingAt"] as? JsonPrimitive)?.longOrNull ?: continue
                val timeStr = timeFmt.format(Date(airingAt * 1000L))
                val epStr = if (ep > 0) "第${ep}集" else "新集"
                val titleObj = (o["media"] as? JsonObject)?.get("title") as? JsonObject ?: continue
                listOfNotNull(titleObj.str("native"), titleObj.str("romaji"), titleObj.str("english")).forEach { t ->
                    val k = normalizeBgmTitle(t)
                    if (k.isNotEmpty() && !result.containsKey(k)) {
                        result[k] = timeStr to epStr
                    }
                }
            }
            val hasNext = ((pageObj["pageInfo"] as? JsonObject)?.get("hasNextPage") as? JsonPrimitive)?.contentOrNull == "true"
            if (!hasNext) break
        }
        result
    }.getOrDefault(emptyMap())

    private fun findAiringMatch(
        map: Map<String, Pair<String, String>>,
        name: String,
        nameCn: String,
    ): Pair<String, String>? {
        val k1 = normalizeBgmTitle(name)
        if (k1.isNotEmpty()) map[k1]?.let { return it }
        val k2 = normalizeBgmTitle(nameCn)
        if (k2.isNotEmpty()) map[k2]?.let { return it }
        return null
    }

    private fun normalizeBgmTitle(raw: String): String =
        raw.trim().replace(Regex("[\\s\\p{Punct}：:！!？?·・—\\-]+"), "").lowercase()

    private fun parseBgmCalendarArray(text: String): List<BgmCalendarDay> {
        val arr = json.parseToJsonElement(text).jsonArray
        return arr.mapNotNull { dayEl ->
            val dayObj = dayEl as? JsonObject ?: return@mapNotNull null
            val weekdayObj = dayObj["weekday"] as? JsonObject ?: return@mapNotNull null
            val wdId = weekdayObj.int("id") ?: return@mapNotNull null
            val wdCn = weekdayObj.str("cn").orEmpty()
            val items = (dayObj["items"] as? JsonArray).orEmpty().mapNotNull { itemEl ->
                val o = itemEl as? JsonObject ?: return@mapNotNull null
                val id = o.int("id") ?: return@mapNotNull null
                val name = o.str("name").orEmpty()
                val nameCn = o.str("name_cn").orEmpty()
                if (name.isBlank() && nameCn.isBlank()) return@mapNotNull null
                val images = o["images"] as? JsonObject
                // 在 16 并发 + 80MB 磁盘缓存下优先取 large 清晰封面，common / medium 兜底
                val rawImg = images?.str("large")
                    ?: images?.str("common")
                    ?: images?.str("medium")
                val finalImg = rawImg?.let { rewriteBgmImageUrl(it) }
                val ratingObj = o["rating"] as? JsonObject
                val score = ratingObj?.double("score") ?: 0.0
                BgmCalendarItem(
                    id = id,
                    name = name,
                    nameCn = nameCn,
                    airDate = o.str("air_date").orEmpty(),
                    score = score,
                    rank = o.int("rank") ?: 0,
                    imageUrl = finalImg,
                )
            }
            BgmCalendarDay(weekdayId = wdId, weekdayCn = wdCn, items = items)
        }.sortedBy { it.weekdayId }
    }

    private fun rewriteBgmImageUrl(raw: String): String {
        val httpsUrl = raw.trim().replace("http://", "https://")
        if (bgmSecret.isBlank()) return httpsUrl
        val marker = "lain.bgm.tv/"
        val idx = httpsUrl.indexOf(marker)
        if (idx < 0) return httpsUrl
        val rest = httpsUrl.substring(idx + marker.length).trimStart('/')
        return "https://bgm.690075.xyz/img/$rest"
    }

    private fun buildShelfPath(def: DiscoverShelfDef, page: Int): String {
        if (def.kind == "trending_day") {
            return "/3/trending/${def.mediaType}/day?language=zh-CN&page=$page"
        }
        if (def.kind == "trending_week") {
            return "/3/trending/${def.mediaType}/week?language=zh-CN&page=$page"
        }
        val params = mutableListOf("language=zh-CN", "page=$page")
        def.sortBy?.let { params += "sort_by=$it" }
        def.voteCountGte?.let { params += "vote_count.gte=$it" }
        def.dateGteDaysAgo?.let { days ->
            val dateField = if (def.mediaType == "movie") "primary_release_date" else "first_air_date"
            val since = LocalDate.now().minusDays(days.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
            params += "$dateField.gte=$since"
        }
        def.withGenres?.let { params += "with_genres=$it" }
        def.withoutGenres?.let { params += "without_genres=$it" }
        def.withNetworks?.let { params += "with_networks=$it" }
        def.withCompanies?.let { params += "with_companies=$it" }
        def.withOriginalLanguage?.let { params += "with_original_language=$it" }
        def.withOriginCountry?.let { params += "with_origin_country=$it" }
        return "/3/discover/${def.mediaType}?${params.joinToString("&")}"
    }

    private fun parseTmdbItem(obj: JsonObject?, fallbackMediaType: String): DiscoverMediaItem? {
        if (obj == null) return null
        val id = obj.int("id") ?: return null
        val title = obj.str("name") ?: obj.str("title") ?: return null
        val original = obj.str("original_name") ?: obj.str("original_title") ?: ""
        val date = obj.str("first_air_date") ?: obj.str("release_date") ?: ""
        return DiscoverMediaItem(
            tmdbId = id,
            mediaType = obj.str("media_type") ?: fallbackMediaType,
            title = title,
            originalTitle = original,
            overview = obj.str("overview").orEmpty(),
            posterUrl = obj.str("poster_path")?.let { "${TmdbLogoClient.TMDB_MIRROR_BASE}/img/t/p/w342$it" },
            backdropUrl = obj.str("backdrop_path")?.let { "${TmdbLogoClient.TMDB_MIRROR_BASE}/img/t/p/w780$it" },
            date = date,
            year = date.take(4),
            voteAverage = obj.double("vote_average") ?: 0.0,
        )
    }

    private fun getTmdbSigned(pathWithQuery: String): JsonObject? {
        val ts = System.currentTimeMillis() / 1000L
        val sig = MirrorSigner.sign(tmdbSecret, ts, "GET", pathWithQuery, "")
        val req = Request.Builder()
            .url("${TmdbLogoClient.TMDB_MIRROR_BASE}$pathWithQuery")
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
        val MARQUEE_SHELF = DiscoverShelfDef(
            key = "marquee_tv_day",
            label = "今日焦点趋势",
            kind = "trending_day",
            mediaType = "tv",
        )

        val RANK_TABS = listOf(
            DiscoverShelfDef(key = "rank_tv_day", label = "今日剧集", kind = "trending_day", mediaType = "tv"),
            DiscoverShelfDef(key = "rank_movie_day", label = "今日电影", kind = "trending_day", mediaType = "movie"),
            DiscoverShelfDef(
                key = "rank_anime_day",
                label = "热门动漫",
                kind = "discover",
                mediaType = "tv",
                sortBy = "popularity.desc",
                withGenres = "16",
                withOriginalLanguage = "ja",
                voteCountGte = 20,
            ),
            DiscoverShelfDef(key = "rank_tv_week", label = "周榜剧集", kind = "trending_week", mediaType = "tv"),
        )

        val AMBIENT_TABS = listOf(
            DiscoverShelfDef(
                key = "amb_us_hot", label = "热播美剧", kind = "discover", mediaType = "tv",
                sortBy = "popularity.desc", dateGteDaysAgo = 730, withOriginCountry = "US",
                withoutGenres = "16,10763,10764,10766,10767", voteCountGte = 20,
            ),
            DiscoverShelfDef(
                key = "amb_us_top", label = "高分美剧", kind = "discover", mediaType = "tv",
                sortBy = "vote_average.desc", withOriginCountry = "US",
                withoutGenres = "16,10763,10764,10766,10767", voteCountGte = 300,
            ),
            DiscoverShelfDef(
                key = "amb_kr_hot", label = "热播韩剧", kind = "discover", mediaType = "tv",
                sortBy = "popularity.desc", dateGteDaysAgo = 730, withOriginCountry = "KR",
                withoutGenres = "16,10763,10764,10766,10767", voteCountGte = 10,
            ),
            DiscoverShelfDef(
                key = "amb_cn_tv", label = "国产剧集", kind = "discover", mediaType = "tv",
                sortBy = "popularity.desc", dateGteDaysAgo = 730, withOriginCountry = "CN",
                withoutGenres = "16,10763,10764,10766,10767", voteCountGte = 5,
            ),
            DiscoverShelfDef(
                key = "amb_cn_movie", label = "国产电影", kind = "discover", mediaType = "movie",
                sortBy = "popularity.desc", dateGteDaysAgo = 730, withOriginCountry = "CN", voteCountGte = 10,
            ),
            DiscoverShelfDef(
                key = "amb_anime_top", label = "高分日漫", kind = "discover", mediaType = "tv",
                sortBy = "vote_average.desc", withGenres = "16", withOriginalLanguage = "ja", voteCountGte = 200,
            ),
        )

        val BRAND_TABS = listOf(
            DiscoverShelfDef(key = "brand_netflix", label = "Netflix", kind = "discover", mediaType = "tv", withNetworks = "213", voteCountGte = 200),
            DiscoverShelfDef(key = "brand_disney", label = "Disney+", kind = "discover", mediaType = "tv", withNetworks = "2739", voteCountGte = 100),
            DiscoverShelfDef(key = "brand_hbo", label = "HBO", kind = "discover", mediaType = "tv", withNetworks = "49", voteCountGte = 150),
            DiscoverShelfDef(key = "brand_apple", label = "Apple TV+", kind = "discover", mediaType = "tv", withNetworks = "2552", voteCountGte = 80),
            DiscoverShelfDef(key = "brand_ghibli", label = "吉卜力", kind = "discover", mediaType = "movie", withCompanies = "10342", voteCountGte = 50),
            DiscoverShelfDef(key = "brand_marvel", label = "漫威", kind = "discover", mediaType = "movie", withCompanies = "420", voteCountGte = 200),
            DiscoverShelfDef(key = "brand_pixar", label = "皮克斯", kind = "discover", mediaType = "movie", withCompanies = "3", voteCountGte = 200),
        )
    }
}
