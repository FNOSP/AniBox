package com.anibox.core.network

import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnEpisodeEditFields
import com.anibox.core.model.FnHomeData
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnMediaFileItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnMediaVersion
import com.anibox.core.model.FnPagedItems
import com.anibox.core.model.FnPlayInfo
import com.anibox.core.model.FnQualityBundle
import com.anibox.core.model.FnQualityOption
import com.anibox.core.model.FnScrapHit
import com.anibox.core.model.FnSeason
import com.anibox.core.model.FnSession
import com.anibox.core.model.FnStreamInfo
import com.anibox.core.model.FnTrackItem
import com.anibox.core.model.FnTranscodeStream
import com.anibox.core.model.MobilePlayTracer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.UUID
import java.security.MessageDigest
import kotlin.math.roundToLong
import okhttp3.Cache
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 飞牛影视媒体数据仓库（媒体库、继续观看、媒体项列表、详情 Logo 补齐、鉴权海报字节）。
 */
class FnMediaRepository(
    private val apiClient: FnApiClient,
    private val bgmSecret: String = "",
    private val tmdbSecret: String = "",
    cacheDir: File? = null,
) {
    private val imgDiskDir: File? = cacheDir?.let { File(it, "img_disk_7d").apply { mkdirs() } }
    private val dataDiskCache: DiscoverDiskCache? = cacheDir?.let { DiscoverDiskCache(it) }
    private val imageHttp: OkHttpClient = buildImageClient(cacheDir)
    private val seasonEnrichCache = ConcurrentHashMap<String, SeasonEnrichMeta>()

    private data class SeasonEnrichMeta(
        val seriesGuid: String = "",
        val posterPath: String? = null,
    )

    suspend fun loadHomeData(session: FnSession): Result<FnHomeData> = runCatching {
        supervisorScope {
            val libsDeferred = async { fetchLibraries(session) }
            val continueDeferred = async { runCatching { fetchContinueWatching(session) }.getOrDefault(emptyList()) }
            // 对齐桌面端 src-tauri/src/lib.rs::get_carousel_items：
            // 全局 POST /v/api/v1/item/list（不限库、type:['Movie','TV']、create_time DESC、exclude_grouped_video=1、page_size=24）
            val carouselDeferred = async { runCatching { fetchCarouselItems(session) }.getOrDefault(emptyList()) }

            val libraries = libsDeferred.await()
            // 并发拉取全部媒体库的首页预览与真实总条目数（total），避免卡片被 pageSize=18 误显为「18 部作品」
            val pagePairs = libraries.map { lib ->
                async {
                    val pageRes = runCatching { fetchLibraryPage(session, lib.guid, page = 1, pageSize = 18) }
                        .getOrElse { FnPagedItems(emptyList(), total = lib.itemCount, page = 1, hasMore = false) }
                    lib.guid to pageRes
                }
            }.awaitAll()
            val itemsMap = linkedMapOf<String, List<FnMediaItem>>()
            val totalMap = hashMapOf<String, Int>()
            pagePairs.forEach { (guid, pageRes) ->
                itemsMap[guid] = pageRes.items
                if (pageRes.total > 0) totalMap[guid] = pageRes.total
            }
            val librariesWithTotals = libraries.map { lib ->
                val realTotal = totalMap[lib.guid] ?: lib.itemCount
                if (realTotal > 0 && realTotal != lib.itemCount) lib.copy(itemCount = realTotal) else lib
            }

            // 轮播图优先采用全局最近更新前 8 部（对齐桌面端 src/App.tsx:852 .slice(0, 8)）；
            // 若全局接口为空或失败，再回退各媒体库条目，确保不白屏
            val globalCarousel = carouselDeferred.await()
            val rawCandidates = if (globalCarousel.isNotEmpty()) globalCarousel else itemsMap.values.flatten()
            val heroCandidates = rawCandidates
                .distinctBy { it.guid }
                .filter {
                    it.guid.isNotBlank() &&
                        it.title.isNotBlank() &&
                        it.type in setOf("Movie", "TV") &&
                        (!it.backdropPath.isNullOrBlank() || !it.posterPath.isNullOrBlank())
                }
                .take(8)

            // 并发拉取前 8 张轮播图的详情，补齐清晰的 backdrops 与透明底 logo
            val enrichedHeroes = heroCandidates.map { candidate ->
                async { enrichHeroDetail(session, candidate) }
            }.awaitAll()

            val continueList = continueDeferred.await().filter { it.type != "LiveChannel" }

            FnHomeData(
                libraries = librariesWithTotals,
                continueWatching = continueList,
                itemsByLibrary = itemsMap,
                heroItems = enrichedHeroes,
            )
        }
    }

    /**
     * 对齐桌面端 src-tauri/src/lib.rs::get_carousel_items：
     * 全局白名单查询（type: ['Movie', 'TV']、最近入库/更新在前、排除未识别/直播/个人视频），不限定媒体库。
     */
    suspend fun fetchCarouselItems(session: FnSession, pageSize: Int = 24): List<FnMediaItem> {
        val body = buildJsonObject {
            put(
                "tags",
                buildJsonObject {
                    put(
                        "type",
                        JsonArray(listOf(JsonPrimitive("Movie"), JsonPrimitive("TV"))),
                    )
                },
            )
            put("sort_type", JsonPrimitive("DESC"))
            put("sort_column", JsonPrimitive("create_time"))
            put("exclude_grouped_video", JsonPrimitive(1))
            put("page", JsonPrimitive(1))
            put("page_size", JsonPrimitive(pageSize))
        }
        val resp = apiClient.call(session.server, "/v/api/v1/item/list", "POST", session.token, body)
        return extractArray(resp).mapNotNull { parseMediaItem(it) }
    }

    private suspend fun enrichHeroDetail(session: FnSession, item: FnMediaItem): FnMediaItem {
        val resp = runCatching {
            apiClient.call(session.server, "/v/api/v1/item/${item.guid}", "GET", session.token, null)
        }.getOrNull() ?: return item
        val data = resp["data"] as? JsonObject ?: resp
        val backdrop = extractImagePath(
            data,
            listOf("backdrops", "backdrop", "backdrop_path"),
            preferLandscape = true,
        ) ?: item.backdropPath
        val poster = extractImagePath(data, listOf("poster", "posters")) ?: item.posterPath
        val logo = extractImagePath(data, listOf("logo", "logo_path", "clearlogo")) ?: item.logoPath
        val overview = data.str("overview") ?: item.overview
        val score = data.double("vote_average") ?: item.voteAverage
        val tmdbId = data.int("tmdb_id")
            ?: data.str("tmdb_id")?.toIntOrNull()
            ?: item.tmdbId
        val localEps = data.int("local_number_of_episodes")
            ?: data.int("child_count")
            ?: item.localEpisodeCount
        val totalEps = data.int("number_of_episodes")
            ?: data.int("episode_count")
            ?: item.totalEpisodeCount
        val status = data.str("status") ?: item.status
        return item.copy(
            backdropPath = backdrop,
            posterPath = poster,
            logoPath = logo,
            overview = overview,
            voteAverage = score,
            tmdbId = tmdbId,
            localEpisodeCount = localEps,
            totalEpisodeCount = totalEps,
            status = status,
        )
    }

    suspend fun fetchLibraries(session: FnSession): List<FnLibrary> {
        val resp = apiClient.call(session.server, "/v/api/v1/mediadb/list", "GET", session.token, null)
        val arr = extractArray(resp)
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val guid = obj.str("guid") ?: obj.str("id") ?: return@mapNotNull null
            val name = obj.str("name") ?: obj.str("title") ?: "媒体库"
            val itemCount = obj.int("item_count")
                ?: obj.int("count")
                ?: obj.int("total")
                ?: 0
            FnLibrary(
                guid = guid,
                name = name,
                category = obj.str("category").orEmpty(),
                itemCount = itemCount,
            )
        }
    }

    suspend fun fetchContinueWatching(session: FnSession): List<FnMediaItem> {
        val resp = apiClient.call(session.server, "/v/api/v1/play/list", "GET", session.token, null)
        val arr = extractArray(resp)
        return arr.mapNotNull { parseMediaItem(it) }
    }

    /**
     * 对齐桌面端 src-tauri/src/history.rs::enrich_series：
     * 飞牛 /v/api/v1/play/list 返回的是单集条目（poster 为 16:9 横版剧照、parent_guid 为季 guid）。
     * 这里过滤直播与无封面个人视频，并并发查询季条目（/v/api/v1/item/{seasonGuid}）换取：
     * 1. 2:3 竖版剧集海报（posters / poster），修复 2:3 网格封面被单集横图裁切的问题；
     * 2. 剧 guid（seriesGuid），按作品级去重聚合（一剧一卡）且点击直达剧集详情。
     */
    suspend fun fetchWatchHistory(session: FnSession): List<FnMediaItem> = coroutineScope {
        val raw = fetchContinueWatching(session).filter { item ->
            val t = item.type
            when {
                t.contains("Live", ignoreCase = true) || t.equals("IPTV", ignoreCase = true) -> false
                (t.equals("Video", ignoreCase = true) || t.equals("Directory", ignoreCase = true)) &&
                    item.posterPath.isNullOrBlank() -> false
                else -> true
            }
        }
        if (raw.isEmpty()) return@coroutineScope emptyList()

        // 收集需要通过季条目富化的剧集（按季 guid 去重，分批并发最多 6 路，避免压垮 NAS）
        val seasonGuids = raw
            .filter { item ->
                val t = item.type
                item.parentGuid.isNotBlank() && (
                    t.contains("Episode", ignoreCase = true) ||
                        t.equals("TV", ignoreCase = true) ||
                        t.equals("Season", ignoreCase = true)
                    )
            }
            .map { it.parentGuid }
            .distinct()
            .filter { !seasonEnrichCache.containsKey(it) }
            .take(60)

        for (chunk in seasonGuids.chunked(6)) {
            chunk.map { seasonGuid ->
                async(Dispatchers.IO) {
                    val meta = runCatching {
                        val resp = apiClient.call(
                            session.server,
                            "/v/api/v1/item/$seasonGuid",
                            "GET",
                            session.token,
                            null,
                        )
                        val data = resp["data"] as? JsonObject ?: resp
                        val seriesGuid = data.str("parent_guid") ?: data.str("parentGuid").orEmpty()
                        var poster = extractImagePath(data, listOf("posters", "poster", "cover"))
                        // 若季条目本身缺少竖版海报但拿到了剧 guid，再向剧条目兜底一次
                        if (poster.isNullOrBlank() && seriesGuid.isNotBlank()) {
                            val seriesResp = runCatching {
                                apiClient.call(
                                    session.server,
                                    "/v/api/v1/item/$seriesGuid",
                                    "GET",
                                    session.token,
                                    null,
                                )
                            }.getOrNull()
                            val seriesData = seriesResp?.get("data") as? JsonObject ?: seriesResp
                            if (seriesData != null) {
                                poster = extractImagePath(seriesData, listOf("posters", "poster", "cover"))
                            }
                        }
                        SeasonEnrichMeta(seriesGuid = seriesGuid, posterPath = poster)
                    }.getOrNull()
                    if (meta != null) {
                        seasonEnrichCache[seasonGuid] = meta
                    }
                }
            }.awaitAll()
        }

        // 同样为电影条目（play/list 里返回的往往是 16:9 横图）查询 /v/api/v1/item/{movieGuid} 换取真正 2:3 竖版海报
        val movieGuids = raw
            .filter { item ->
                item.type.equals("Movie", ignoreCase = true) &&
                    item.guid.isNotBlank() &&
                    !seasonEnrichCache.containsKey("movie:${item.guid}")
            }
            .map { it.guid }
            .distinct()
            .take(60)

        for (chunk in movieGuids.chunked(6)) {
            chunk.map { movieGuid ->
                async(Dispatchers.IO) {
                    val poster = runCatching {
                        val resp = apiClient.call(
                            session.server,
                            "/v/api/v1/item/$movieGuid",
                            "GET",
                            session.token,
                            null,
                        )
                        val data = resp["data"] as? JsonObject ?: resp
                        extractImagePath(data, listOf("posters", "poster", "cover"))
                    }.getOrNull()
                    if (!poster.isNullOrBlank()) {
                        seasonEnrichCache["movie:$movieGuid"] = SeasonEnrichMeta(
                            seriesGuid = movieGuid,
                            posterPath = poster,
                        )
                    }
                }
            }.awaitAll()
        }

        // 应用竖版海报与剧 guid，并按作品去重（同一部剧多集只保留最新一条）
        val seenKeys = LinkedHashSet<String>()
        buildList {
            for (item in raw) {
                val meta = when {
                    item.type.equals("Movie", ignoreCase = true) -> seasonEnrichCache["movie:${item.guid}"]
                    item.parentGuid.isNotBlank() -> seasonEnrichCache[item.parentGuid]
                    else -> null
                }
                val enriched = if (meta != null) {
                    item.copy(
                        posterPath = meta.posterPath?.takeIf { it.isNotBlank() } ?: item.posterPath,
                        parentGuid = if (item.type.equals("Movie", ignoreCase = true)) {
                            item.parentGuid
                        } else {
                            meta.seriesGuid.ifBlank { item.parentGuid }
                        },
                    )
                } else {
                    item
                }
                val isEpisodic = enriched.type.contains("Episode", ignoreCase = true) ||
                    enriched.type.equals("TV", ignoreCase = true) ||
                    enriched.type.equals("Season", ignoreCase = true)
                val seriesKey = when {
                    isEpisodic && enriched.parentGuid.isNotBlank() -> "series:${enriched.parentGuid}"
                    else -> "guid:${enriched.guid}"
                }
                if (seenKeys.add(seriesKey)) {
                    add(enriched)
                }
            }
        }
    }

    suspend fun fetchLibraryItems(
        session: FnSession,
        ancestorGuid: String,
        page: Int = 1,
        pageSize: Int = 18,
        parentGuid: String? = null,
    ): List<FnMediaItem> = fetchLibraryPage(session, ancestorGuid, page, pageSize, parentGuid).items

    suspend fun fetchLibraryPage(
        session: FnSession,
        ancestorGuid: String,
        page: Int = 1,
        pageSize: Int = 24,
        parentGuid: String? = null,
    ): FnPagedItems {
        val browseTypes = JsonArray(
            listOf(
                JsonPrimitive("Movie"),
                JsonPrimitive("TV"),
                JsonPrimitive("Directory"),
                JsonPrimitive("Video"),
                JsonPrimitive("LiveChannel"),
            )
        )
        // 对齐桌面端 src-tauri/src/lib.rs get_items：
        // - 文件夹钻取：只传 parent_guid，exclude_grouped_video=0（传 1 会让原始视频文件夹返回空），sort_title ASC
        // - 库根浏览：只传 ancestor_guid，exclude_grouped_video=1，create_time DESC
        val trimmedParent = parentGuid?.trim().orEmpty()
        val body = if (trimmedParent.isNotEmpty()) {
            buildJsonObject {
                put("parent_guid", JsonPrimitive(trimmedParent))
                put("exclude_grouped_video", JsonPrimitive(0))
                put("sort_type", JsonPrimitive("ASC"))
                put("sort_column", JsonPrimitive("sort_title"))
                put("page", JsonPrimitive(page))
                put("page_size", JsonPrimitive(pageSize))
                put("tags", buildJsonObject { put("type", browseTypes) })
            }
        } else {
            buildJsonObject {
                put("ancestor_guid", JsonPrimitive(ancestorGuid))
                put("exclude_grouped_video", JsonPrimitive(1))
                put("sort_type", JsonPrimitive("DESC"))
                put("sort_column", JsonPrimitive("create_time"))
                put("page", JsonPrimitive(page))
                put("page_size", JsonPrimitive(pageSize))
                put("tags", buildJsonObject { put("type", browseTypes) })
            }
        }
        val resp = apiClient.call(session.server, "/v/api/v1/item/list", "POST", session.token, body)
        val items = extractArray(resp).mapNotNull { parseMediaItem(it) }
        val dataObj = resp["data"] as? JsonObject
        val rawTotal = dataObj?.int("total") ?: 0
        val total = if (rawTotal > 0) rawTotal else items.size
        // 与桌面端 library.rs::should_load_more 保持一致：服务端给了 total 用 (page*pageSize) < total，
        // 若未返回 total 则凭本页满页（items.size >= pageSize）判定是否仍有下一页。
        val hasMore = if (rawTotal > 0) {
            (page * pageSize) < rawTotal && items.isNotEmpty()
        } else {
            items.size >= pageSize
        }
        return FnPagedItems(items = items, total = total, page = page, hasMore = hasMore)
    }

    /**
     * 拉取个人视频所属文件夹内的全部可播放视频（自动翻页拉满，按文件名正序排列），
     * 供播放器直接作为选集列表与自动连播队列使用。
     */
    suspend fun fetchFolderVideos(
        session: FnSession,
        folderGuid: String,
        maxPages: Int = 10,
    ): List<FnEpisode> {
        val cleanFolder = folderGuid.trim()
        if (cleanFolder.isEmpty()) return emptyList()
        val collected = mutableListOf<FnMediaItem>()
        val seen = hashSetOf<String>()

        suspend fun loadAll(useParent: Boolean) {
            var page = 1
            while (page <= maxPages) {
                val res = runCatching {
                    fetchLibraryPage(
                        session = session,
                        ancestorGuid = cleanFolder,
                        page = page,
                        pageSize = 100,
                        parentGuid = if (useParent) cleanFolder else null,
                    )
                }.getOrNull() ?: break
                res.items.forEach { item ->
                    if (item.type == "Video" && seen.add(item.guid)) {
                        collected += item
                    }
                }
                if (!res.hasMore || res.items.isEmpty()) break
                page++
            }
        }

        // 优先按当前文件夹 parent_guid 拉取（sort_title ASC）；若为空则兜底按库根 ancestor_guid 拉取
        loadAll(useParent = true)
        if (collected.isEmpty()) {
            loadAll(useParent = false)
        }

        return collected.mapIndexed { idx, item ->
            FnEpisode(
                guid = item.guid,
                title = item.title,
                seasonNumber = 0,
                episodeNumber = idx + 1,
                overview = item.overview,
                stillPath = item.posterPath ?: item.backdropPath,
                watchedSec = item.watchedSec,
                durationSec = item.durationSec,
                watched = item.watched,
            )
        }
    }

    suspend fun fetchItemDetail(session: FnSession, guid: String): FnMediaItem? {
        val resp = apiClient.call(session.server, "/v/api/v1/item/$guid", "GET", session.token, null)
        val data = resp["data"] as? JsonObject ?: return null
        return parseMediaItem(data)
    }

    /**
     * 检测指定媒体条目是否为动漫/动画（对齐桌面端 bgmMeta.ts::detectIsAnime）：
     * 1. 先检查文件路径线索（如 /动漫/、/番剧/、/Anime/ 等）；
     * 2. 再检查条目自身元数据（bgm_id、genres/tags、路径/分类）；
     * 3. 单集或季级条目自身缺少题材标签时，最多向上查 2 层父级（Season -> TV）获取剧集 genres。
     */
    suspend fun detectIsAnimeItem(
        session: FnSession,
        itemGuid: String,
        filePathHint: String = "",
    ): Boolean {
        if (isAnimePathHint(filePathHint)) return true
        var cursorGuid = itemGuid.trim()
        repeat(3) {
            if (cursorGuid.isEmpty()) return false
            val item = runCatching { fetchItemDetail(session, cursorGuid) }.getOrNull() ?: return false
            if (item.isAnimeHint || isAnimePathHint(item.folderPath)) return true
            if (item.genres.isNotEmpty()) {
                return item.genres.any(::isAnimeGenreLabel)
            }
            val nextParent = item.parentGuid.trim()
            if (nextParent.isEmpty() || nextParent == cursorGuid) return false
            cursorGuid = nextParent
        }
        return false
    }

    suspend fun fetchSeasons(session: FnSession, seriesGuid: String): List<FnSeason> {
        val resp = apiClient.call(session.server, "/v/api/v1/season/list/$seriesGuid", "GET", session.token, null)
        return extractArray(resp).mapIndexedNotNull { idx, el ->
            val obj = el as? JsonObject ?: return@mapIndexedNotNull null
            val guid = obj.str("guid") ?: return@mapIndexedNotNull null
            val num = obj.int("season_number") ?: obj.int("seasonNumber") ?: (idx + 1)
            val rawTitle = obj.str("title").orEmpty()
            val title = rawTitle.ifBlank { "第 $num 季" }
            val epCount = obj.int("episode_count") ?: obj.int("child_count") ?: obj.int("number_of_episodes") ?: 0
            FnSeason(
                guid = guid,
                title = title,
                seasonNumber = num,
                episodeCount = epCount,
                posterPath = extractImagePath(obj, listOf("poster", "cover")),
            )
        }
    }

    suspend fun fetchEpisodes(session: FnSession, seasonGuid: String): List<FnEpisode> {
        val resp = apiClient.call(session.server, "/v/api/v1/episode/list/$seasonGuid", "GET", session.token, null)
        return extractArray(resp).mapIndexedNotNull { idx, el ->
            val obj = el as? JsonObject ?: return@mapIndexedNotNull null
            val guid = obj.str("guid") ?: return@mapIndexedNotNull null
            val seasonNum = obj.int("season_number") ?: obj.int("seasonNumber") ?: 1
            val epNum = obj.int("episode_number") ?: obj.int("episodeNumber") ?: (idx + 1)
            val title = obj.str("title") ?: obj.str("name") ?: "第 $epNum 集"
            FnEpisode(
                guid = guid,
                title = title,
                seasonNumber = seasonNum,
                episodeNumber = epNum,
                overview = obj.str("overview").orEmpty(),
                stillPath = extractImagePath(obj, listOf("poster", "still_path", "cover", "backdrops")),
                watchedSec = obj.double("ts") ?: obj.double("watched_time") ?: 0.0,
                durationSec = obj.double("duration") ?: 0.0,
                watched = (obj["watched"] as? JsonPrimitive)?.booleanOrNull == true ||
                    (obj.int("watched") == 1),
                isFavorite = (obj["is_favorite"] as? JsonPrimitive)?.booleanOrNull == true ||
                    (obj.int("is_favorite") == 1),
                trimId = obj.str("trim_id").orEmpty(),
                airDate = obj.str("air_date").orEmpty(),
            )
        }
    }

    suspend fun fetchStreamInfo(session: FnSession, itemGuid: String): FnStreamInfo? {
        val resp = runCatching {
            apiClient.call(session.server, "/v/api/v1/stream/list/$itemGuid", "GET", session.token, null)
        }.getOrNull() ?: return null
        val data = (resp["data"] as? JsonObject) ?: resp

        val files = (data["files"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val firstFile = files.firstOrNull()
        val filePath = firstFile?.str("path").orEmpty()
        val fileName = filePath.substringAfterLast('/').substringAfterLast('\\')
            .ifBlank { firstFile?.str("name").orEmpty() }
        val fileSize = (firstFile?.get("size") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
        val container = firstFile?.str("format").orEmpty()
            .ifBlank { fileName.substringAfterLast('.', "") }
            .uppercase()
        val fileDuration = (firstFile?.get("duration") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
        val fileBitrate = (firstFile?.get("bitrate") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L

        val videoArr = (data["video_streams"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val firstVideo = videoArr.firstOrNull()
        val vw = (firstVideo?.get("width") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        val vh = (firstVideo?.get("height") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        val resolutionPx = if (vw > 0 && vh > 0) "${vw}×${vh}" else ""
        val fpsLabel = formatFps(
            firstVideo?.str("avg_frame_rate").orEmpty()
                .ifBlank { firstVideo?.str("r_frame_rate").orEmpty() }
        )
        val rawBits = (firstVideo?.get("bits_per_raw_sample") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        val bitDepth = if (rawBits > 0) "${rawBits}-bit" else ""
        val aspectRatio = firstVideo?.str("display_aspect_ratio").orEmpty()
        val videoBps = (firstVideo?.get("bps") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L

        val videos = videoArr.map { o ->
            val res = o.str("resolution_type") ?: o.str("resolution").orEmpty()
            val codec = o.str("codec_name") ?: o.str("codec").orEmpty()
            val hdr = o.str("color_range_type").orEmpty()
            val mg = o.str("media_guid") ?: o.str("guid").orEmpty()
            FnTrackItem(
                guid = mg,
                title = listOf(res, codec.uppercase(), hdr).filter { it.isNotBlank() }.joinToString("  "),
                codec = codec,
                detail = o.str("display_aspect_ratio").orEmpty(),
                mediaGuid = mg,
            )
        }
        val audios = (data["audio_streams"] as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val lang = o.str("language").orEmpty()
            val codec = o.str("codec_name") ?: o.str("codec").orEmpty()
            val ch = o.str("channel_layout").orEmpty()
            FnTrackItem(
                guid = o.str("guid").orEmpty(),
                title = o.str("title").orEmpty().ifBlank {
                    listOf(lang.uppercase(), codec.uppercase(), ch).filter { it.isNotBlank() }.joinToString("  ")
                },
                language = lang,
                codec = codec,
                mediaGuid = o.str("media_guid").orEmpty(),
            )
        }
        val fileHintsByMediaGuid = files.mapNotNull { fObj ->
            val mg = fObj.str("guid") ?: fObj.str("media_guid").orEmpty()
            val fp = fObj.str("path").orEmpty()
            val fn = fp.substringAfterLast('/').substringAfterLast('\\')
                .ifBlank { fObj.str("name").orEmpty() }
            val hints = com.anibox.core.model.NasSubtitleMatcher.hintsFromPath(fp, fn)
            if (mg.isNotBlank() && hints.isNotEmpty()) mg to hints else null
        }.toMap()
        val defaultFileHints = com.anibox.core.model.NasSubtitleMatcher.hintsFromPath(filePath, fileName)

        val extSubSuffixes = listOf(".srt", ".ass", ".ssa", ".vtt", ".sub", ".sup")
        val subs = (data["subtitle_streams"] as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val lang = o.str("language").orEmpty()
            val codec = o.str("codec_name") ?: o.str("format").orEmpty()
            val rawTitle = o.str("title").orEmpty()
            val mediaGuid = o.str("media_guid").orEmpty()
            val isExtFlag = (o["extra_file"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() == 1 ||
                (o["extra_file"] as? JsonPrimitive)?.booleanOrNull == true ||
                (o["is_external"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() == 1 ||
                (o["is_external"] as? JsonPrimitive)?.booleanOrNull == true ||
                !o.str("url").isNullOrBlank() ||
                extSubSuffixes.any { rawTitle.trim().endsWith(it, ignoreCase = true) }
            // 过滤飞牛服务端元数据错配的异剧外挂字幕（如《借出去的魔力》S1E10 返回《佐罗 - S01E10》）
            if (isExtFlag && rawTitle.isNotBlank()) {
                val hints = fileHintsByMediaGuid[mediaGuid] ?: defaultFileHints
                if (com.anibox.core.model.NasSubtitleMatcher.isDefinitelyMismatchedExternal(rawTitle, hints)) {
                    return@mapNotNull null
                }
            }
            FnTrackItem(
                guid = o.str("guid").orEmpty(),
                title = rawTitle.ifBlank {
                    listOf(lang.uppercase(), codec.uppercase()).filter { it.isNotBlank() }.joinToString("  ")
                },
                language = lang,
                codec = codec,
                mediaGuid = mediaGuid,
                isExternal = isExtFlag,
            )
        }

        // 汇总该条目的全部可选版本（files[] 与 video_streams[] 按 media_guid 关联，支持 4K/1080P/STRM 多版本切换）
        val videoByMediaGuid = videoArr.associateBy { it.str("media_guid") ?: it.str("guid").orEmpty() }
        val versionList = buildList {
            val seen = mutableSetOf<String>()
            files.forEachIndexed { idx, fObj ->
                val mg = fObj.str("guid") ?: fObj.str("media_guid").orEmpty()
                if (mg.isBlank() || !seen.add(mg)) return@forEachIndexed
                val fp = fObj.str("path").orEmpty()
                val fn = fp.substringAfterLast('/').substringAfterLast('\\')
                    .ifBlank { fObj.str("name").orEmpty() }
                val fSize = (fObj["size"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
                val fFormat = fObj.str("format").orEmpty()
                    .ifBlank { fn.substringAfterLast('.', "") }
                    .uppercase()
                val fDuration = (fObj["duration"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
                val fBitrate = (fObj["bitrate"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
                val isStrm = fn.endsWith(".strm", ignoreCase = true) || fp.endsWith(".strm", ignoreCase = true)
                val vObj = videoByMediaGuid[mg] ?: videoArr.getOrNull(idx)
                val res = vObj?.str("resolution_type") ?: vObj?.str("resolution").orEmpty()
                val codec = (vObj?.str("codec_name") ?: vObj?.str("codec").orEmpty()).uppercase()
                val hdr = vObj?.str("color_range_type").orEmpty()
                val vW = (vObj?.get("width") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                val vH = (vObj?.get("height") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                val vResPx = if (vW > 0 && vH > 0) "${vW}×${vH}" else ""
                val vFps = formatFps(
                    vObj?.str("avg_frame_rate").orEmpty()
                        .ifBlank { vObj?.str("r_frame_rate").orEmpty() },
                )
                val vBits = (vObj?.get("bits_per_raw_sample") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                val vBitDepth = if (vBits > 0) "${vBits}-bit" else ""
                val vAspect = vObj?.str("display_aspect_ratio").orEmpty()
                val vBps = (vObj?.get("bps") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
                val cleanName = fn.substringBeforeLast('.').ifBlank { fn }
                val specLabel = listOf(res, hdr, codec).filter { it.isNotBlank() }.joinToString(" ")
                val displayLabel = when {
                    specLabel.isNotBlank() && isStrm -> "$specLabel STRM"
                    specLabel.isNotBlank() -> specLabel
                    cleanName.isNotBlank() -> cleanName.take(24)
                    else -> "版本 ${idx + 1}"
                }
                add(
                    FnMediaVersion(
                        mediaGuid = mg,
                        label = displayLabel,
                        fileName = fn,
                        filePath = fp,
                        resolution = res,
                        codec = codec,
                        hdr = hdr,
                        sizeBytes = fSize,
                        isStrm = isStrm,
                        containerFormat = fFormat,
                        bitrateBps = if (fBitrate > 0L) fBitrate else vBps,
                        resolutionPx = vResPx,
                        fpsLabel = vFps,
                        bitDepth = vBitDepth,
                        aspectRatio = vAspect,
                        durationSec = fDuration,
                    ),
                )
            }
            // 若 files 为空或少于 video_streams，补充其余独立 media_guid 的视频流作为可选版本
            videoArr.forEachIndexed { idx, vObj ->
                val mg = vObj.str("media_guid") ?: vObj.str("guid").orEmpty()
                if (mg.isBlank() || !seen.add(mg)) return@forEachIndexed
                val res = vObj.str("resolution_type") ?: vObj.str("resolution").orEmpty()
                val codec = (vObj.str("codec_name") ?: vObj.str("codec").orEmpty()).uppercase()
                val hdr = vObj.str("color_range_type").orEmpty()
                val vW = (vObj["width"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                val vH = (vObj["height"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                val vResPx = if (vW > 0 && vH > 0) "${vW}×${vH}" else ""
                val vFps = formatFps(
                    vObj.str("avg_frame_rate").orEmpty()
                        .ifBlank { vObj.str("r_frame_rate").orEmpty() },
                )
                val vBits = (vObj["bits_per_raw_sample"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                val vBitDepth = if (vBits > 0) "${vBits}-bit" else ""
                val vAspect = vObj.str("display_aspect_ratio").orEmpty()
                val vBps = (vObj["bps"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
                val label = listOf(res, hdr, codec).filter { it.isNotBlank() }.joinToString(" ")
                    .ifBlank { "版本 ${size + 1}" }
                add(
                    FnMediaVersion(
                        mediaGuid = mg,
                        label = label,
                        resolution = res,
                        codec = codec,
                        hdr = hdr,
                        bitrateBps = vBps,
                        resolutionPx = vResPx,
                        fpsLabel = vFps,
                        bitDepth = vBitDepth,
                        aspectRatio = vAspect,
                    ),
                )
            }
        }

        return FnStreamInfo(
            fileName = fileName,
            filePath = filePath,
            fileSizeBytes = fileSize,
            containerFormat = container,
            bitrateBps = if (fileBitrate > 0L) fileBitrate else videoBps,
            resolutionPx = resolutionPx,
            fpsLabel = fpsLabel,
            bitDepth = bitDepth,
            aspectRatio = aspectRatio,
            durationSec = fileDuration,
            videoTracks = videos,
            audioTracks = audios,
            subtitleTracks = subs,
            mediaVersions = versionList,
        )
    }

    private fun formatFps(raw: String): String {
        val text = raw.trim()
        if (text.isBlank() || text == "0/0") return ""
        val fps = if (text.contains('/')) {
            val parts = text.split('/')
            val num = parts.getOrNull(0)?.toDoubleOrNull() ?: 0.0
            val den = parts.getOrNull(1)?.toDoubleOrNull() ?: 1.0
            if (den > 0.0) num / den else 0.0
        } else {
            text.toDoubleOrNull() ?: 0.0
        }
        if (fps <= 0.0) return ""
        return if (kotlin.math.abs(fps - fps.roundToLong()) < 0.05) {
            "${fps.roundToLong()} fps"
        } else {
            String.format(java.util.Locale.US, "%.2f fps", fps)
        }
    }

    /**
     * 真实播放取链：POST /v/api/v1/play/info
     * - 直播频道（live_channels[].path）：对齐桌面端 pick_live_channel，直接返回直播直链，不走 media/range；
     * - 常规视频/个人视频：构造无损直链 /v/api/v1/media/range/{media_guid} + 鉴权头；
     * - 若传入的是剧级 guid（TV），自动降钻取第 1 季第 1 集再取链。
     */
    suspend fun fetchPlayInfo(
        session: FnSession,
        targetGuid: String,
        preferredMediaGuid: String? = null,
    ): Result<FnPlayInfo> = runCatching {
        var resolvedGuid = targetGuid.trim()
        var infoObj = callPlayInfoRaw(session, resolvedGuid)

        // 直播频道优先判定：飞牛直播的 play/info 顶层返回 live_channels[]，无 media_guid
        val liveCandidates = infoObj?.let { collectLiveChannels(it) }.orEmpty()
        if (infoObj != null && liveCandidates.isNotEmpty()) {
            val (liveUrl, channelLineName) = selectWorkingLiveChannel(liveCandidates)
            val itemObj = infoObj["item"] as? JsonObject
            val liveTitle = itemObj?.str("title")
                ?: itemObj?.str("name")
                ?: infoObj.str("title")
                ?: infoObj.str("name")
                ?: channelLineName
                ?: "电视直播"
            return@runCatching FnPlayInfo(
                itemGuid = infoObj.str("guid") ?: resolvedGuid,
                mediaGuid = "",
                title = liveTitle,
                streamUrl = liveUrl,
                headers = emptyMap(),
                resumeSec = 0.0,
                durationSec = 0.0,
                isLive = true,
            )
        }

        var mediaGuid = preferredMediaGuid?.trim()?.takeIf { it.isNotEmpty() }
            ?: infoObj?.str("media_guid").orEmpty()

        // 剧级 / 季级 guid 直接调 play/info 可能没有 media_guid -> 自动查第一季第一集
        if (mediaGuid.isEmpty()) {
            val itemType = infoObj?.str("type").orEmpty()
            if (itemType in setOf("Directory", "Folder")) {
                error("该条目是文件夹，请进入文件夹后选择具体视频播放")
            }
            val seasons = runCatching { fetchSeasons(session, resolvedGuid) }.getOrDefault(emptyList())
            val firstSeasonGuid = seasons.firstOrNull()?.guid ?: resolvedGuid
            val episodes = runCatching { fetchEpisodes(session, firstSeasonGuid) }.getOrDefault(emptyList())
            val firstEp = episodes.firstOrNull()
                ?: error("该条目下暂无可播放的视频")
            resolvedGuid = firstEp.guid
            infoObj = callPlayInfoRaw(session, resolvedGuid)
            mediaGuid = infoObj?.str("media_guid").orEmpty()
        }

        if (infoObj == null || mediaGuid.isEmpty()) {
            error("飞牛 play/info 未返回可播放的 media_guid")
        }

        val finalItemGuid = infoObj.str("guid") ?: resolvedGuid
        val itemObj = infoObj["item"] as? JsonObject
        val tvTitle = itemObj?.str("tv_title") ?: itemObj?.str("parent_title").orEmpty()
        val epTitle = itemObj?.str("title") ?: infoObj.str("title").orEmpty()
        val epNum = itemObj?.int("episode_number") ?: 0
        val displayTitle = when {
            tvTitle.isNotBlank() && epNum > 0 -> "$tvTitle 第${epNum}集"
            tvTitle.isNotBlank() && epTitle.isNotBlank() && tvTitle != epTitle -> "$tvTitle · $epTitle"
            epTitle.isNotBlank() -> epTitle
            else -> tvTitle.ifBlank { "AniBox 播放" }
        }

        val streamPath = "/v/api/v1/media/range/$mediaGuid"
        val defaultStreamUrl = FnStreamRoutingPolicy.buildMediaRangeUrl(session.server, mediaGuid)
        val defaultHeaders = apiClient.buildDirectStreamHeaders(session.token, streamPath)

        // STRM / 网盘外链直链适配（统一融合 Zerk-Play-2.0 路由矩阵与 AniBox 已有增强）：
        // 1) 调用 POST /v/api/v1/stream 获取 cloud_storage_type、direct_link_qualities（夸克非 VIP 跳原画并记索引）、
        //    qualities[].url 兜底与原始 header（用于直连与 NAS 回退 X-Wp-Header）；
        // 2) 115 m3u8 走飞牛 /v/api/v1/wp/m3u8?originalUrl=...（强制 HLS MIME）；夸克滑窗代理增加前 16 字节容器魔数自检；
        // 3) 失败优先回退 NAS /media/range/{mediaGuid}?direct_link_quality_index=<idx> + X-Wp-Header（含 64 字节 #EXTM3U 嗅探）；
        // 4) 极端场景（直连与 NAS 中转均不可达）再自动回退 play/play 兜底，并采集 32 字节头诊断详情。
        val fetchStartMs = System.currentTimeMillis()
        MobilePlayTracer.log("FnPlay", "fetchPlayInfo start guid=$resolvedGuid preferredMedia=${preferredMediaGuid.orEmpty()}")
        val streamDirect = callStreamDirectLink(session, mediaGuid)
        val isDefaultMedia = preferredMediaGuid.isNullOrBlank() || mediaGuid == infoObj.str("media_guid").orEmpty()
        val rawDirectExternalUrl = streamDirect?.url
            ?: if (isDefaultMedia) extractDirectLinkFromPlayInfo(infoObj) else null
        val directExternalUrl = rawDirectExternalUrl?.let(StrmUrlSanitizer::sanitizeUrl)?.takeIf { it.isNotBlank() }

        val effectiveFileGuid = streamDirect?.fileGuid.orEmpty().ifBlank { mediaGuid }
        val effectiveVideoGuid = streamDirect?.videoGuid.orEmpty().ifBlank { infoObj.str("video_guid").orEmpty() }
        val effectiveAudioGuid = streamDirect?.audioGuid.orEmpty().ifBlank { infoObj.str("audio_guid").orEmpty() }
        val fallbackRes = streamDirect?.fallbackResolution.orEmpty()
        val fallbackBitrate = streamDirect?.fallbackBitrateBps ?: 0L
        val videoCodec = streamDirect?.videoCodec.orEmpty()
        val cloudType = streamDirect?.cloudStorageType ?: FnStreamRoutingPolicy.CLOUD_TYPE_LOCAL
        val directQualityIndex = streamDirect?.qualityIndex?.coerceAtLeast(0) ?: 0
        val wpHeaderJson = streamDirect?.wpHeaderJson.orEmpty()
        val nasFallbackUrl = if (cloudType != FnStreamRoutingPolicy.CLOUD_TYPE_LOCAL) {
            FnStreamRoutingPolicy.buildMediaRangeUrl(session.server, mediaGuid, directQualityIndex)
        } else {
            defaultStreamUrl
        }
        val nasFallbackHeaders = if (cloudType != FnStreamRoutingPolicy.CLOUD_TYPE_LOCAL) {
            FnStreamRoutingPolicy.buildNasProxyFallbackHeaders(defaultHeaders, wpHeaderJson)
        } else {
            defaultHeaders
        }

        val resolution = if (!directExternalUrl.isNullOrBlank()) {
            val baseDirectHeaders = buildDirectStreamLinkHeaders(
                streamDirect = streamDirect,
                defaultStreamUrl = defaultStreamUrl,
                directExternalUrl = directExternalUrl,
                defaultHeaders = defaultHeaders,
            )
            val isQuarkLike = cloudType == FnStreamRoutingPolicy.CLOUD_TYPE_QUARK ||
                StrmUrlSanitizer.looksLikeQuarkUrl(directExternalUrl)
            val is115Like = cloudType == FnStreamRoutingPolicy.CLOUD_TYPE_115 ||
                StrmUrlSanitizer.looksLike115Url(directExternalUrl)
            val is115M3u8 = cloudType == FnStreamRoutingPolicy.CLOUD_TYPE_115 && streamDirect?.isM3u8 == true
            val isStrmOrLocalLike = cloudType == FnStreamRoutingPolicy.CLOUD_TYPE_STRM ||
                StrmResolver.looksLikeStrmUrl(directExternalUrl) ||
                StrmUrlSanitizer.isPrivateUrl(directExternalUrl) ||
                StrmUrlSanitizer.looksLikeAlistOrOpenListUrl(directExternalUrl)
            MobilePlayTracer.log(
                "FnPlay",
                "direct hit cloudType=$cloudType qIdx=$directQualityIndex isQuark=$isQuarkLike is115M3u8=$is115M3u8 isStrmOrLocal=$isStrmOrLocalLike isM3u8=${streamDirect?.isM3u8} url=${MobilePlayTracer.briefUrl(directExternalUrl)} hdrKeys=${baseDirectHeaders.keys}",
            )
            when {
                is115M3u8 -> {
                    // 对齐 Zerk-Play：115 m3u8 通过飞牛 /v/api/v1/wp/m3u8?originalUrl=<encoded> 重写切片地址
                    val wpUrl = FnStreamRoutingPolicy.buildWpM3u8Url(session.server, directExternalUrl)
                    val wpBaseHeaders = apiClient.buildDirectStreamHeaders(session.token, "/v/api/v1/wp/m3u8")
                    val mergedHeaders = buildMap {
                        putAll(FnStreamRoutingPolicy.buildNasProxyFallbackHeaders(wpBaseHeaders, wpHeaderJson))
                        baseDirectHeaders.forEach { (k, v) ->
                            if (!k.equals("Authorization", true) && !k.equals("Cookie", true) && v.isNotBlank()) {
                                put(k, v)
                            }
                        }
                    }
                    ResolvedPlayEndpoint(
                        url = wpUrl,
                        headers = mergedHeaders,
                        isDirectExternal = true,
                        mimeType = FnStreamRoutingPolicy.MIME_HLS,
                        transportTag = "nas-m3u8",
                    )
                }
                (isQuarkLike || isStrmOrLocalLike) && !is115Like -> {
                    resolveExternalDirectOrFallback(
                        session = session,
                        mediaGuid = mediaGuid,
                        infoObj = infoObj,
                        initialUrl = directExternalUrl,
                        initial = streamDirect,
                        initialHeaders = baseDirectHeaders,
                        defaultStreamUrl = defaultStreamUrl,
                        defaultHeaders = defaultHeaders,
                        nasFallbackUrl = nasFallbackUrl,
                        nasFallbackHeaders = nasFallbackHeaders,
                        isQuarkLike = isQuarkLike,
                    )
                }
                else -> {
                    // 115 非 m3u8 / 阿里 / 123 公网直链：不额外发重型探测请求，按 isM3u8 设 HLS MIME，保留 NAS+转码运行时兜底
                    val explicitMime = if (streamDirect?.isM3u8 == true || directExternalUrl.contains(".m3u8", ignoreCase = true)) {
                        FnStreamRoutingPolicy.MIME_HLS
                    } else {
                        null
                    }
                    ResolvedPlayEndpoint(
                        url = directExternalUrl,
                        headers = baseDirectHeaders,
                        isDirectExternal = StrmResolver.isDifferentHost(defaultStreamUrl, directExternalUrl),
                        mimeType = explicitMime,
                        transportTag = "cdn",
                    )
                }
            }
        } else {
            MobilePlayTracer.log("FnPlay", "no direct_link_qualities -> StrmResolver.resolve ${MobilePlayTracer.briefUrl(defaultStreamUrl)}")
            val trace = withTimeoutOrNull(8_000L) {
                StrmResolver.resolve(
                    inputUrl = defaultStreamUrl,
                    headers = defaultHeaders,
                    originHostUrl = defaultStreamUrl,
                    preserveExternalHeaders = false,
                    fastTimeoutForDifferentPrivateHost = true,
                )
            }
            MobilePlayTracer.log(
                "FnPlay",
                "StrmResolver done ok=${trace?.isReachableMedia} code=${trace?.statusCode} ext=${trace?.isExternalRedirect} strm=${trace?.isStrmText} m3u8=${trace?.isM3u8} err=${trace?.error} final=${MobilePlayTracer.briefUrl(trace?.finalUrl.orEmpty())}",
            )
            when {
                trace != null && trace.isReachableMedia && (trace.isStrmText || trace.isExternalRedirect) -> {
                    val target = trace.finalUrl.ifBlank { defaultStreamUrl }
                    val external = StrmResolver.isDifferentHost(defaultStreamUrl, target)
                    val hdrs = if (external) trace.resolvedHeaders else defaultHeaders
                    val sniffedMime = if (trace.isM3u8) FnStreamRoutingPolicy.MIME_HLS else null
                    val quarkLocal = if (external &&
                        !trace.isM3u8 &&
                        trace.totalSize > 0L &&
                        StrmUrlSanitizer.looksLikeQuarkUrl(target)
                    ) {
                        val registered = QuarkRangeProxyServer.register(
                            targetUrl = target,
                            headers = hdrs,
                            totalSize = trace.totalSize,
                            contentType = trace.contentType,
                        )
                        if (registered != null) {
                            val check = QuarkRangeProxyServer.selfCheck(registered)
                            MobilePlayTracer.log("QuarkProxy", "selfCheck $check")
                            if (check.startsWith("ok")) {
                                registered
                            } else {
                                QuarkRangeProxyServer.unregister(registered)
                                null
                            }
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                    if (quarkLocal != null) {
                        ResolvedPlayEndpoint(
                            url = quarkLocal,
                            headers = emptyMap(),
                            isDirectExternal = true,
                            transportTag = "cdn+proxy",
                        )
                    } else {
                        ResolvedPlayEndpoint(
                            url = target,
                            headers = hdrs,
                            isDirectExternal = external,
                            mimeType = sniffedMime,
                            transportTag = if (external) "cdn" else "nas",
                        )
                    }
                }
                trace != null && !trace.isReachableMedia && (trace.isStrmText || trace.isExternalRedirect) -> {
                    // 飞牛 /media/range 解析出的 STRM/302 外部目标在当前网络不可达 → 极端场景自动兜底飞牛转码
                    val tc = requestFallbackTranscodeStream(
                        session = session,
                        fileGuid = effectiveFileGuid,
                        videoGuid = effectiveVideoGuid,
                        audioGuid = effectiveAudioGuid,
                        preferredResolution = fallbackRes,
                        preferredBitrateBps = fallbackBitrate,
                        videoCodec = videoCodec,
                        startSec = 0.0,
                    )
                    if (tc != null) {
                        MobilePlayTracer.log("FnPlay", "StrmResolver unreachable -> play/play HLS ok ${MobilePlayTracer.briefUrl(tc.url)}")
                        ResolvedPlayEndpoint(
                            url = tc.url,
                            headers = tc.headers,
                            isDirectExternal = false,
                            transcodePlayLink = tc.playLinkPath,
                            fallbackNotice = "直链当前不可达，已自动回退飞牛服务端转码",
                            mimeType = FnStreamRoutingPolicy.MIME_HLS,
                            transportTag = "transcode",
                        )
                    } else {
                        val diag = FnStreamRoutingPolicy.formatHeadDiagnostic(
                            transportTag = "nas",
                            reason = trace.error ?: "STRM 外部目标不可达且服务端转码回退失败",
                            statusCode = trace.statusCode,
                            contentType = trace.contentType,
                            mimeHint = null,
                            head = trace.headBytes,
                        )
                        ResolvedPlayEndpoint(
                            url = nasFallbackUrl,
                            headers = nasFallbackHeaders,
                            isDirectExternal = false,
                            transportTag = "nas",
                            diagnosticDetail = diag,
                        )
                    }
                }
                else -> {
                    val sniffedMime = if (trace?.isM3u8 == true) FnStreamRoutingPolicy.MIME_HLS else null
                    ResolvedPlayEndpoint(
                        url = defaultStreamUrl,
                        headers = defaultHeaders,
                        isDirectExternal = false,
                        mimeType = sniffedMime,
                        transportTag = "nas",
                    )
                }
            }
        }
        MobilePlayTracer.log(
            "FnPlay",
            "fetchPlayInfo resolved in ${System.currentTimeMillis() - fetchStartMs}ms -> [${resolution.transportTag}] ${MobilePlayTracer.briefUrl(resolution.url)} mime=${resolution.mimeType} ext=${resolution.isDirectExternal} tc=${resolution.transcodePlayLink.isNotEmpty()} hdrKeys=${resolution.headers.keys}",
        )

        FnPlayInfo(
            itemGuid = finalItemGuid,
            mediaGuid = mediaGuid,
            videoGuid = effectiveVideoGuid,
            audioGuid = effectiveAudioGuid,
            subtitleGuid = infoObj.str("subtitle_guid").orEmpty(),
            title = displayTitle,
            streamUrl = resolution.url,
            headers = resolution.headers,
            resumeSec = infoObj.double("ts") ?: itemObj?.double("ts") ?: 0.0,
            durationSec = infoObj.double("duration") ?: itemObj?.double("duration") ?: 0.0,
            isDirectExternal = resolution.isDirectExternal,
            fallbackStreamUrl = nasFallbackUrl,
            fallbackHeaders = nasFallbackHeaders,
            transcodePlayLink = resolution.transcodePlayLink,
            fileGuid = effectiveFileGuid,
            fallbackTranscodeResolution = fallbackRes,
            fallbackTranscodeBitrateBps = fallbackBitrate,
            videoCodec = videoCodec,
            fallbackNotice = resolution.fallbackNotice,
            mimeType = resolution.mimeType,
            transportTag = resolution.transportTag,
            cloudStorageType = cloudType,
            directQualityIndex = directQualityIndex,
            wpHeaderJson = wpHeaderJson,
            diagnosticDetail = resolution.diagnosticDetail,
        )
    }.onFailure { err ->
        if (err is kotlinx.coroutines.CancellationException) throw err
    }

    private fun collectLiveChannels(infoObj: JsonObject): List<Pair<String, String?>> {
        val arr = infoObj["live_channels"] as? JsonArray ?: return emptyList()
        val raw = arr.mapNotNull { it as? JsonObject }
        val playable = raw.filter { (it.int("can_play") ?: 1) != 0 }
        val fallback = raw.filter { (it.int("can_play") ?: 1) == 0 }
        return (playable + fallback).mapNotNull { ch ->
            val path = ch.str("path")?.trim().orEmpty()
            if (path.isEmpty()) return@mapNotNull null
            val name = ch.str("file_name")?.trim()?.takeIf { it.isNotEmpty() }
            path to name
        }.distinctBy { it.first }
    }

    /**
     * 对直播多线路做轻量前置探测：跳过返回 application/json、text/html 或 4xx/5xx 的失效源，
     * 若全部失效则返回明确的上游原因，避免播放器静默黑屏。
     */
    private suspend fun selectWorkingLiveChannel(
        candidates: List<Pair<String, String?>>,
    ): Pair<String, String?> = withContext(Dispatchers.IO) {
        var lastErrorMsg: String? = null
        val probeClient = imageHttp.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()

        for (candidate in candidates.take(5)) {
            val url = candidate.first
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                return@withContext candidate
            }
            val probeOutcome = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android) AniBox/1.0")
                    .build()
                probeClient.newCall(req).execute().use { resp ->
                    val code = resp.code
                    val ct = resp.header("Content-Type").orEmpty().lowercase()
                    when {
                        // 3xx 重定向通常是网关跳往 CDN 直播流，直接放行交给 mpv
                        code in 300..399 -> true to null
                        code >= 400 -> false to "HTTP $code"
                        ct.contains("application/json") || ct.contains("text/html") -> {
                            val snippet = runCatching {
                                resp.body?.source()?.let { src ->
                                    src.request(256)
                                    src.buffer.clone().readUtf8().trim()
                                }
                            }.getOrNull().orEmpty().replace(Regex("\\s+"), " ").take(64)
                            false to snippet.ifBlank { "上游返回非视频内容 ($ct)" }
                        }
                        else -> true to null
                    }
                }
            }.getOrElse { err ->
                false to (err.message ?: "连接超时")
            }

            if (probeOutcome.first) {
                return@withContext candidate
            }
            lastErrorMsg = probeOutcome.second
        }

        val reason = lastErrorMsg?.takeIf { it.isNotBlank() } ?: "所有直播线路均不可用"
        error("直播源暂不可用：$reason")
    }

    private data class PickedDirectLink(
        val url: String,
        val qualityIndex: Int = 0,
        val isM3u8: Boolean = false,
    )

    /**
     * 从 /v/api/v1/stream 响应中挑选最优直链并记录在 direct_link_qualities 中的真实下标：
     * 1) 优先读取 direct_link_qualities[]；夸克非 VIP（cloudType=4 && isVip=false）跳过被硬限速的原画（dl-pc-*），
     *    优先选用在线播放流（video-play-* / 流畅），同步记录下标供 NAS 回退传 direct_link_quality_index；
     * 2) 兜底检查 qualities[].url（对齐 Web 端 webapp_stream_strm_sub.go：部分 STRM 源不填 direct_link_qualities）；
     * 3) 最后回落常规直链字段并统一做 URL 清洗编码。
     */
    private fun pickPreferredDirectLink(
        data: JsonObject,
        cloudType: Int,
        isVip: Boolean,
    ): PickedDirectLink? {
        val qualities = data["direct_link_qualities"] as? JsonArray
        if (qualities != null && qualities.isNotEmpty()) {
            val valid = qualities.mapIndexedNotNull { idx, el ->
                val obj = el as? JsonObject ?: return@mapIndexedNotNull null
                val raw = (obj.str("url") ?: obj.str("play_url"))?.trim().orEmpty()
                val u = StrmUrlSanitizer.sanitizeUrl(raw)
                if (u.startsWith("http://", true) || u.startsWith("https://", true)) {
                    val m3u8 = (obj["is_m3u8"] as? JsonPrimitive)?.booleanOrNull
                        ?: u.contains(".m3u8", ignoreCase = true)
                    Triple(idx, obj, PickedDirectLink(url = u, qualityIndex = idx, isM3u8 = m3u8))
                } else {
                    null
                }
            }
            if (valid.isNotEmpty()) {
                if (cloudType == FnStreamRoutingPolicy.CLOUD_TYPE_QUARK && !isVip && valid.size > 1) {
                    val fast = valid.firstOrNull { (_, obj, picked) ->
                        val res = obj.str("resolution")?.trim().orEmpty()
                        val host = StrmUrlSanitizer.hostOf(picked.url)
                        val isThrottledOrig = res == "原画" || res.equals("original", ignoreCase = true) ||
                            host.startsWith("dl-pc-") || host.startsWith("dl-")
                        !isThrottledOrig
                    }
                    if (fast != null) return fast.third
                }
                return valid.first().third
            }
        }
        val streamQualities = data["qualities"] as? JsonArray
        if (streamQualities != null && streamQualities.isNotEmpty()) {
            for (el in streamQualities) {
                val obj = el as? JsonObject ?: continue
                val raw = (obj.str("url") ?: obj.str("play_url"))?.trim().orEmpty()
                val u = StrmUrlSanitizer.sanitizeUrl(raw)
                if (u.startsWith("http://", true) || u.startsWith("https://", true)) {
                    val m3u8 = (obj["is_m3u8"] as? JsonPrimitive)?.booleanOrNull
                        ?: u.contains(".m3u8", ignoreCase = true)
                    return PickedDirectLink(url = u, qualityIndex = 0, isM3u8 = m3u8)
                }
            }
        }
        return extractDirectLinkFromPlayInfo(data)
            ?.let(StrmUrlSanitizer::sanitizeUrl)
            ?.takeIf { it.isNotBlank() }
            ?.let { u -> PickedDirectLink(url = u, qualityIndex = 0, isM3u8 = u.contains(".m3u8", ignoreCase = true)) }
    }

    private fun extractDirectLinkFromPlayInfo(infoObj: JsonObject): String? {
        listOf("direct_url", "play_url", "stream_url", "url").forEach { key ->
            val u = infoObj.str(key)?.let(StrmUrlSanitizer::sanitizeUrl)
            if (!u.isNullOrBlank() && (u.startsWith("http://", true) || u.startsWith("https://", true))) {
                return u
            }
        }
        val qualities = infoObj["direct_link_qualities"] as? JsonArray ?: return null
        for (el in qualities) {
            val obj = el as? JsonObject ?: continue
            val u = (obj.str("url") ?: obj.str("play_url"))?.let(StrmUrlSanitizer::sanitizeUrl)
            if (!u.isNullOrBlank() && (u.startsWith("http://", true) || u.startsWith("https://", true))) {
                return u
            }
        }
        return null
    }

    private data class ResolvedPlayEndpoint(
        val url: String,
        val headers: Map<String, String>,
        val isDirectExternal: Boolean = false,
        val transcodePlayLink: String = "",
        val fallbackNotice: String = "",
        val mimeType: String? = null,
        val transportTag: String = "nas",
        val diagnosticDetail: String = "",
    )

    private data class FnStreamDirectLink(
        val url: String,
        val cookie: String = "",
        val userAgent: String = "",
        val referer: String = "",
        val origin: String = "",
        val rawHeaders: Map<String, String> = emptyMap(),
        val cloudStorageType: Int = 0,
        val isM3u8: Boolean = false,
        val qualityIndex: Int = 0,
        val wpHeaderJson: String = "",
        val fileGuid: String = "",
        val videoGuid: String = "",
        val audioGuid: String = "",
        val fallbackResolution: String = "",
        val fallbackBitrateBps: Long = 0L,
        val videoCodec: String = "",
    )

    private fun looksLikeQuarkUrl(rawUrl: String): Boolean =
        StrmUrlSanitizer.looksLikeQuarkUrl(rawUrl)

    private fun buildDirectStreamLinkHeaders(
        streamDirect: FnStreamDirectLink?,
        defaultStreamUrl: String,
        directExternalUrl: String,
        defaultHeaders: Map<String, String>,
    ): Map<String, String> = buildMap {
        if (streamDirect != null) {
            // 先完整保留飞牛 /v/api/v1/stream 下发的全部 header（对齐 FlyNarwhal normalizeCdnRequestHeaders）
            streamDirect.rawHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
            }
            if (streamDirect.cookie.isNotBlank()) put("Cookie", streamDirect.cookie)
            val rawUa = streamDirect.userAgent.trim()
            val resolvedUa = if (rawUa.isNotBlank() && !rawUa.equals("trim_player", ignoreCase = true)) {
                rawUa
            } else {
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"
            }
            put("User-Agent", resolvedUa)
            val referer = streamDirect.referer.ifBlank {
                if (streamDirect.cloudStorageType == FN_CLOUD_TYPE_QUARK || looksLikeQuarkUrl(directExternalUrl)) {
                    "https://pan.quark.cn/"
                } else {
                    ""
                }
            }
            if (referer.isNotBlank()) put("Referer", referer)
            if (streamDirect.origin.isNotBlank()) put("Origin", streamDirect.origin)
        } else if (!StrmResolver.isDifferentHost(defaultStreamUrl, directExternalUrl)) {
            putAll(defaultHeaders)
        } else {
            put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36")
            if (looksLikeQuarkUrl(directExternalUrl)) {
                put("Referer", "https://pan.quark.cn/")
            }
        }
    }

    /**
     * STRM / OpenList / 夸克等外部直链短超时预检与统一三级回退（对齐 Zerk-Play-2.0 + 保留 AniBox 增强）：
     * 1) StrmResolver 轻探前 2KB：支持自签 HTTPS、.strm 嵌套解析、跨主机剥离私密头、假 200 JSON/HTML 拦截、私网快失败；
     * 2) 夸克 CDN 命中时启动 10MiB×3 滑窗代理并执行前 16 字节容器魔数 selfCheck，自检不通过立即切 NAS 代理；
     * 3) 401/403/410/412 或假 200 错误体自动重签一次 /v/api/v1/stream；
     * 4) 二级回退：飞牛 NAS /media/range/{mediaGuid}?direct_link_quality_index=<idx> + X-Wp-Header（附带 #EXTM3U 嗅探）；
     * 5) 三级极端兜底：仅当直连与 NAS media/range 均不可达时，自动调用 play/play 服务端转码；若仍失败输出 32 字节头诊断。
     */
    private suspend fun resolveExternalDirectOrFallback(
        session: FnSession,
        mediaGuid: String,
        infoObj: JsonObject,
        initialUrl: String,
        initial: FnStreamDirectLink?,
        initialHeaders: Map<String, String>,
        defaultStreamUrl: String,
        defaultHeaders: Map<String, String>,
        nasFallbackUrl: String,
        nasFallbackHeaders: Map<String, String>,
        isQuarkLike: Boolean,
    ): ResolvedPlayEndpoint = withContext(Dispatchers.IO) {
        fun wrapReachableTrace(
            entryUrl: String,
            trace: StrmResolveTrace,
            knownM3u8: Boolean,
            knownQuark: Boolean,
        ): ResolvedPlayEndpoint? {
            val target = trace.finalUrl.ifBlank { entryUrl }
            val external = StrmResolver.isDifferentHost(defaultStreamUrl, target)
            val hdrs = if (external) trace.resolvedHeaders else nasFallbackHeaders
            val isM3u8 = knownM3u8 || trace.isM3u8 || FnStreamRoutingPolicy.sniffHlsPrefix(trace.headBytes)
            val mime = if (isM3u8) FnStreamRoutingPolicy.MIME_HLS else null
            val landedQuark = knownQuark || StrmUrlSanitizer.looksLikeQuarkUrl(target)
            if (landedQuark && !isM3u8 && trace.totalSize > 0L) {
                val proxyTarget = target
                val refreshOrigin = if (entryUrl != proxyTarget) entryUrl else null
                val localUrl = QuarkRangeProxyServer.register(
                    targetUrl = proxyTarget,
                    headers = hdrs,
                    totalSize = trace.totalSize,
                    contentType = trace.contentType,
                    refreshUrl = refreshOrigin,
                )
                if (localUrl != null) {
                    val check = QuarkRangeProxyServer.selfCheck(localUrl)
                    MobilePlayTracer.log("QuarkProxy", "selfCheck $check")
                    if (check.startsWith("ok")) {
                        return ResolvedPlayEndpoint(
                            url = localUrl,
                            headers = emptyMap(),
                            isDirectExternal = true,
                            mimeType = null,
                            transportTag = "cdn+proxy",
                        )
                    }
                    // 对齐 Zerk-Play：自检未通过说明 CDN 实际没有返回合法容器字节，注销代理并交由 NAS 中转接管
                    QuarkRangeProxyServer.unregister(localUrl)
                    return null
                }
            }
            return ResolvedPlayEndpoint(
                url = target,
                headers = hdrs,
                isDirectExternal = external,
                mimeType = mime,
                transportTag = if (external) "cdn" else "nas",
            )
        }

        val firstTrace = withTimeoutOrNull(8_000L) {
            StrmResolver.resolve(
                inputUrl = initialUrl,
                headers = initialHeaders,
                originHostUrl = defaultStreamUrl,
                preserveExternalHeaders = true,
                fastTimeoutForDifferentPrivateHost = true,
            )
        }
        MobilePlayTracer.log(
            "FnPlay",
            "direct probe#1 ok=${firstTrace?.isReachableMedia} code=${firstTrace?.statusCode} size=${firstTrace?.totalSize} m3u8=${firstTrace?.isM3u8} err=${firstTrace?.error} final=${MobilePlayTracer.briefUrl(firstTrace?.finalUrl.orEmpty())}",
        )
        if (firstTrace != null && firstTrace.isReachableMedia) {
            wrapReachableTrace(
                entryUrl = initialUrl,
                trace = firstTrace,
                knownM3u8 = initial?.isM3u8 == true,
                knownQuark = isQuarkLike,
            )?.let { return@withContext it }
        }

        val shouldRefreshStream = firstTrace != null && (
            firstTrace.statusCode in setOf(401, 403, 410, 412) ||
                (firstTrace.statusCode in 200..299 && !firstTrace.isReachableMedia)
            )
        if (shouldRefreshStream) {
            val refreshed = callStreamDirectLink(session, mediaGuid)
            val refreshedUrl = refreshed?.url?.let(StrmUrlSanitizer::sanitizeUrl).orEmpty()
            if (refreshed != null && refreshedUrl.isNotBlank()) {
                val refreshedHeaders = buildDirectStreamLinkHeaders(
                    streamDirect = refreshed,
                    defaultStreamUrl = defaultStreamUrl,
                    directExternalUrl = refreshedUrl,
                    defaultHeaders = defaultHeaders,
                )
                val secondTrace = withTimeoutOrNull(6_000L) {
                    StrmResolver.resolve(
                        inputUrl = refreshedUrl,
                        headers = refreshedHeaders,
                        originHostUrl = defaultStreamUrl,
                        preserveExternalHeaders = true,
                        fastTimeoutForDifferentPrivateHost = true,
                    )
                }
                MobilePlayTracer.log(
                    "FnPlay",
                    "direct probe#2 ok=${secondTrace?.isReachableMedia} code=${secondTrace?.statusCode} err=${secondTrace?.error} final=${MobilePlayTracer.briefUrl(secondTrace?.finalUrl.orEmpty())}",
                )
                if (secondTrace != null && secondTrace.isReachableMedia) {
                    val refreshedQuark = refreshed.cloudStorageType == FnStreamRoutingPolicy.CLOUD_TYPE_QUARK ||
                        StrmUrlSanitizer.looksLikeQuarkUrl(refreshedUrl)
                    wrapReachableTrace(
                        entryUrl = refreshedUrl,
                        trace = secondTrace,
                        knownM3u8 = refreshed.isM3u8,
                        knownQuark = refreshedQuark,
                    )?.let { return@withContext it }
                }
            }
        }

        // 二级回退（对齐 Zerk-Play）：探活飞牛 NAS /media/range?direct_link_quality_index=<idx> + X-Wp-Header（含 #EXTM3U 嗅探）
        val nasTrace = withTimeoutOrNull(6_000L) {
            StrmResolver.resolve(
                inputUrl = nasFallbackUrl,
                headers = nasFallbackHeaders,
                originHostUrl = defaultStreamUrl,
                preserveExternalHeaders = false,
                fastTimeoutForDifferentPrivateHost = true,
            )
        }
        MobilePlayTracer.log(
            "FnPlay",
            "direct fallback NAS /media/range ok=${nasTrace?.isReachableMedia} code=${nasTrace?.statusCode} m3u8=${nasTrace?.isM3u8} ext=${nasTrace?.isExternalRedirect} err=${nasTrace?.error}",
        )
        if (nasTrace != null && nasTrace.isReachableMedia) {
            if (nasTrace.isExternalRedirect || nasTrace.isStrmText) {
                wrapReachableTrace(
                    entryUrl = nasFallbackUrl,
                    trace = nasTrace,
                    knownM3u8 = nasTrace.isM3u8,
                    knownQuark = false,
                )?.let { return@withContext it.copy(fallbackNotice = "直链不可用，已自动切换飞牛中转播放") }
            }
            val nasMime = if (nasTrace.isM3u8 || FnStreamRoutingPolicy.sniffHlsPrefix(nasTrace.headBytes)) {
                FnStreamRoutingPolicy.MIME_HLS
            } else {
                null
            }
            return@withContext ResolvedPlayEndpoint(
                url = nasFallbackUrl,
                headers = nasFallbackHeaders,
                isDirectExternal = false,
                fallbackNotice = "直链不可用，已自动切换飞牛中转播放",
                mimeType = nasMime,
                transportTag = "nas",
            )
        }

        // 三级极端兜底：直连与 NAS media/range(X-Wp-Header) 均不可达时，最后尝试飞牛服务端转码 HLS
        val fGuid = initial?.fileGuid.orEmpty().ifBlank { mediaGuid }
        val vGuid = initial?.videoGuid.orEmpty().ifBlank { infoObj.str("video_guid").orEmpty() }
        val aGuid = initial?.audioGuid.orEmpty().ifBlank { infoObj.str("audio_guid").orEmpty() }
        val tc = requestFallbackTranscodeStream(
            session = session,
            fileGuid = fGuid,
            videoGuid = vGuid,
            audioGuid = aGuid,
            preferredResolution = initial?.fallbackResolution.orEmpty(),
            preferredBitrateBps = initial?.fallbackBitrateBps ?: 0L,
            videoCodec = initial?.videoCodec.orEmpty(),
            startSec = 0.0,
        )
        if (tc != null && tc.url.isNotBlank()) {
            MobilePlayTracer.log("FnPlay", "direct fallback play/play HLS ok -> ${MobilePlayTracer.briefUrl(tc.url)}")
            return@withContext ResolvedPlayEndpoint(
                url = tc.url,
                headers = tc.headers,
                isDirectExternal = false,
                transcodePlayLink = tc.playLinkPath,
                fallbackNotice = "直链与飞牛中转均不可达，已自动回退服务端转码",
                mimeType = FnStreamRoutingPolicy.MIME_HLS,
                transportTag = "transcode",
            )
        }

        val diag = FnStreamRoutingPolicy.formatHeadDiagnostic(
            transportTag = if (nasTrace != null) "nas" else "cdn",
            reason = nasTrace?.error ?: firstTrace?.error ?: "直链、飞牛中转与转码均不可用",
            statusCode = nasTrace?.statusCode ?: firstTrace?.statusCode ?: 0,
            contentType = nasTrace?.contentType ?: firstTrace?.contentType.orEmpty(),
            mimeHint = null,
            head = nasTrace?.headBytes ?: firstTrace?.headBytes ?: ByteArray(0),
        )
        MobilePlayTracer.log("FnPlay", "all fallbacks failed -> diag=$diag")
        ResolvedPlayEndpoint(
            url = nasFallbackUrl,
            headers = nasFallbackHeaders,
            isDirectExternal = false,
            transportTag = "nas",
            diagnosticDetail = diag,
        )
    }

    /**
     * 运行时阶梯兜底（对齐 Zerk-Play + 极端场景 play/play 最后兜底）：
     * - 阶段 1（当前为 cdn / cdn+proxy / nas-m3u8）：优先切换飞牛 NAS media/range?direct_link_quality_index=<idx> + X-Wp-Header
     *   并执行 64 字节 #EXTM3U 嗅探；若 NAS media/range 本身探活不通，直接顺延至阶段 2；
     * - 阶段 2（当前已是 nas 中转或阶段 1 探活失败，且尚未进入 transcode）：自动回退调用一次飞牛服务端 play/play 转码；
     * - 阶段 3（已在 transcode 仍失败）：返回 null，由调用方触发 32 字节头诊断并向用户展示完整原因。
     */
    suspend fun resolveRuntimeFallbackPlayInfo(
        session: FnSession,
        failedInfo: FnPlayInfo,
        resumeSec: Double,
    ): FnPlayInfo? = withContext(Dispatchers.IO) {
        if (failedInfo.transcodePlayLink.isNotBlank() || failedInfo.transportTag == "transcode") {
            return@withContext null
        }
        val nasUrl = failedInfo.fallbackStreamUrl.trim()
        val nasHeaders = failedInfo.fallbackHeaders
        val canTryNas = failedInfo.transportTag != "nas" && nasUrl.isNotBlank() && nasUrl != failedInfo.streamUrl
        if (canTryNas) {
            val nasTrace = withTimeoutOrNull(6_000L) {
                StrmResolver.resolve(
                    inputUrl = nasUrl,
                    headers = nasHeaders,
                    originHostUrl = nasUrl,
                    preserveExternalHeaders = false,
                    fastTimeoutForDifferentPrivateHost = true,
                )
            }
            MobilePlayTracer.log(
                "FnPlay",
                "runtime fallback NAS ok=${nasTrace?.isReachableMedia} code=${nasTrace?.statusCode} m3u8=${nasTrace?.isM3u8} ext=${nasTrace?.isExternalRedirect} err=${nasTrace?.error}",
            )
            if (nasTrace != null && nasTrace.isReachableMedia && !nasTrace.isExternalRedirect && !nasTrace.isStrmText) {
                val nasMime = if (nasTrace.isM3u8 || FnStreamRoutingPolicy.sniffHlsPrefix(nasTrace.headBytes)) {
                    FnStreamRoutingPolicy.MIME_HLS
                } else {
                    null
                }
                return@withContext failedInfo.copy(
                    streamUrl = nasUrl,
                    headers = nasHeaders,
                    resumeSec = resumeSec.coerceAtLeast(0.0),
                    isDirectExternal = false,
                    mimeType = nasMime,
                    transportTag = "nas",
                    fallbackNotice = "直链播放异常，已自动切换飞牛中转播放",
                )
            }
        }
        val fGuid = failedInfo.fileGuid.ifBlank { failedInfo.mediaGuid }
        val vGuid = failedInfo.videoGuid
        val aGuid = failedInfo.audioGuid
        val tc = requestFallbackTranscodeStream(
            session = session,
            fileGuid = fGuid,
            videoGuid = vGuid,
            audioGuid = aGuid,
            preferredResolution = failedInfo.fallbackTranscodeResolution,
            preferredBitrateBps = failedInfo.fallbackTranscodeBitrateBps,
            videoCodec = failedInfo.videoCodec,
            startSec = resumeSec.coerceAtLeast(0.0),
        ) ?: return@withContext null
        MobilePlayTracer.log("FnPlay", "runtime fallback play/play HLS ok -> ${MobilePlayTracer.briefUrl(tc.url)}")
        failedInfo.copy(
            streamUrl = tc.url,
            headers = tc.headers,
            resumeSec = resumeSec.coerceAtLeast(0.0),
            isDirectExternal = false,
            transcodePlayLink = tc.playLinkPath,
            mimeType = FnStreamRoutingPolicy.MIME_HLS,
            transportTag = "transcode",
            fallbackNotice = "中转仍无法播放，已自动回退飞牛服务端转码",
        )
    }

    /** 极端场景：由用户在错误浮层手动触发一次飞牛服务端转码（play/play）兜底。 */
    suspend fun requestManualTranscodePlayInfo(
        session: FnSession,
        currentInfo: FnPlayInfo,
        resumeSec: Double,
    ): Result<FnPlayInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val fGuid = currentInfo.fileGuid.ifBlank { currentInfo.mediaGuid }
            val tc = requestFallbackTranscodeStream(
                session = session,
                fileGuid = fGuid,
                videoGuid = currentInfo.videoGuid,
                audioGuid = currentInfo.audioGuid,
                preferredResolution = currentInfo.fallbackTranscodeResolution,
                preferredBitrateBps = currentInfo.fallbackTranscodeBitrateBps,
                videoCodec = currentInfo.videoCodec,
                startSec = resumeSec.coerceAtLeast(0.0),
            ) ?: error("飞牛服务端转码会话创建失败（play/play 不可用）")
            currentInfo.copy(
                streamUrl = tc.url,
                headers = tc.headers,
                resumeSec = resumeSec.coerceAtLeast(0.0),
                isDirectExternal = false,
                transcodePlayLink = tc.playLinkPath,
                mimeType = FnStreamRoutingPolicy.MIME_HLS,
                transportTag = "transcode",
                fallbackNotice = "已手动切换飞牛服务端转码",
            )
        }
    }

    /** 当全部回退仍失败时采集前 32 字节头诊断信息（对齐 Zerk-Play FnOsPlayback._fail / _inspectHead）。 */
    suspend fun diagnosePlaybackFailure(
        info: FnPlayInfo,
        rawError: String,
    ): String = withContext(Dispatchers.IO) {
        val probed = withTimeoutOrNull(6_000L) {
            StrmResolver.inspectHeadDiagnostic(
                url = info.streamUrl,
                headers = info.headers,
                transportTag = info.transportTag,
                mimeHint = info.mimeType,
                reason = rawError,
            )
        }
        probed ?: info.diagnosticDetail.ifBlank { "[${info.transportTag}] $rawError" }
    }

    /**
     * 使用飞牛 /v/api/v1/stream 真实档位请求回退转码流；若指定档位或编码器被 NAS 拒绝，自动降级尝试通用档位。
     */
    private suspend fun requestFallbackTranscodeStream(
        session: FnSession,
        fileGuid: String,
        videoGuid: String,
        audioGuid: String,
        preferredResolution: String,
        preferredBitrateBps: Long,
        videoCodec: String,
        startSec: Double,
    ): FnTranscodeStream? {
        if (fileGuid.isBlank() || videoGuid.isBlank()) return null
        val candidates = buildList {
            if (preferredResolution.isNotBlank()) {
                val br = if (preferredBitrateBps > 0L) preferredBitrateBps else 6_000_000L
                add(Triple(preferredResolution, br, "h264"))
                val codecLower = videoCodec.lowercase()
                if (codecLower in setOf("hevc", "h265", "av1", "vp9")) {
                    add(Triple(preferredResolution, br, "hevc"))
                }
            }
            add(Triple("1080", 6_000_000L, "h264"))
            add(Triple("1080p", 6_000_000L, "h264"))
        }.distinct()

        for ((res, br, enc) in candidates) {
            val tc = withTimeoutOrNull(8_000L) {
                requestTranscodeStream(
                    session = session,
                    fileGuid = fileGuid,
                    videoGuid = videoGuid,
                    audioGuid = audioGuid,
                    resolution = res,
                    bitrateBps = br,
                    startSec = startSec,
                    videoEncoder = enc,
                ).getOrNull()
            }
            if (tc != null && tc.url.isNotBlank()) {
                return tc
            }
        }
        return null
    }

    /**
     * 获取当前媒体版本的可选码率/清晰度档位（对齐 Web 端 webapp_stream.go）：
     * - 调用 POST /v/api/v1/stream 读取 qualities[]、file_stream、video_stream、audio_streams；
     * - 第 0 项固定为「原画（直连）」，其余按分辨率与码率降序去重展示。
     */
    suspend fun fetchQualityOptions(
        session: FnSession,
        mediaGuid: String,
        sourceBitrateBps: Long = 0L,
    ): FnQualityBundle {
        val originalLabel = if (sourceBitrateBps > 0L) {
            "原画  ${formatBitrateMbps(sourceBitrateBps)}"
        } else {
            "原画"
        }
        val originalOpt = FnQualityOption(
            id = "original",
            label = originalLabel,
            shortLabel = "原画",
            bitrateBps = sourceBitrateBps,
            isOriginal = true,
        )
        if (mediaGuid.isBlank()) {
            return FnQualityBundle(mediaGuid = mediaGuid, options = listOf(originalOpt))
        }
        val ipUuid = UUID.nameUUIDFromBytes(
            session.username.ifBlank { "anibox" }.toByteArray(Charsets.UTF_8),
        ).toString()
        val body = buildJsonObject {
            put(
                "header",
                buildJsonObject {
                    put(
                        "User-Agent",
                        buildJsonArray {
                            add(
                                JsonPrimitive(
                                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36",
                                ),
                            )
                        },
                    )
                },
            )
            put("level", JsonPrimitive(1))
            put("media_guid", JsonPrimitive(mediaGuid))
            put("ip", JsonPrimitive(ipUuid))
        }
        val resp = runCatching {
            apiClient.call(session.server, "/v/api/v1/stream", "POST", session.token, body)
        }.getOrNull() ?: return FnQualityBundle(mediaGuid = mediaGuid, options = listOf(originalOpt))
        val data = (resp["data"] as? JsonObject) ?: resp

        val fileObj = data["file_stream"] as? JsonObject
        val fileGuid = fileObj?.str("guid").orEmpty().ifBlank { mediaGuid }
        val videoObj = data["video_stream"] as? JsonObject
        val videoGuid = videoObj?.str("guid").orEmpty()
        val audioArr = (data["audio_streams"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val audioGuid = audioArr.firstOrNull { (it.int("is_default") ?: 0) == 1 }?.str("guid")
            ?: audioArr.firstOrNull()?.str("guid").orEmpty()

        val rawQualities = (data["qualities"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val transcodeOpts = mutableListOf<FnQualityOption>()
        val seenKeys = hashSetOf<String>()
        rawQualities.forEachIndexed { idx, qm ->
            val rawRes = qm.str("resolution").orEmpty().trim()
            val br = (qm["bitrate"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
            // 第 0 项通常是原画 remux，直接由原画直连项承接；若缺少 resolution 则跳过
            if (idx == 0 || rawRes.isBlank()) return@forEachIndexed
            val resLabel = normalizeResolutionLabel(rawRes)
            val dedupKey = "${resLabel.uppercase()}_$br"
            if (!seenKeys.add(dedupKey)) return@forEachIndexed
            val brLabel = formatBitrateMbps(br)
            val fullLabel = if (brLabel.isNotBlank()) "$resLabel  $brLabel" else resLabel
            transcodeOpts += FnQualityOption(
                id = "${rawRes}_$br",
                label = fullLabel,
                shortLabel = resLabel,
                resolution = rawRes,
                bitrateBps = br,
                isOriginal = false,
            )
        }
        val sortedTranscodes = transcodeOpts.sortedWith(
            compareByDescending<FnQualityOption> { parseResolutionHeight(it.resolution) }
                .thenByDescending { it.bitrateBps }
        )

        val finalOriginal = if (sourceBitrateBps <= 0L) {
            val remuxBr = (rawQualities.firstOrNull()?.get("bitrate") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
            if (remuxBr > 0L) {
                originalOpt.copy(label = "原画  ${formatBitrateMbps(remuxBr)}", bitrateBps = remuxBr)
            } else {
                originalOpt
            }
        } else {
            originalOpt
        }

        return FnQualityBundle(
            mediaGuid = mediaGuid,
            fileGuid = fileGuid,
            videoGuid = videoGuid,
            audioGuid = audioGuid,
            options = listOf(finalOriginal) + sortedTranscodes,
        )
    }

    /** 请求飞牛 NAS 实时转码 HLS 流（POST /v/api/v1/play/play） */
    suspend fun requestTranscodeStream(
        session: FnSession,
        fileGuid: String,
        videoGuid: String,
        audioGuid: String,
        resolution: String,
        bitrateBps: Long,
        startSec: Double,
        oldPlayLinkPath: String? = null,
        videoEncoder: String = "h264",
    ): Result<FnTranscodeStream> = runCatching {
        if (!oldPlayLinkPath.isNullOrBlank()) {
            quitTranscodeSession(session, oldPlayLinkPath)
        }
        val safeBitrate = if (bitrateBps in 1L..99_999L) bitrateBps * 1000L else bitrateBps
        val safeEncoder = videoEncoder.lowercase().takeIf { it == "h264" || it == "hevc" } ?: "h264"
        val payload = buildJsonObject {
            put("media_guid", JsonPrimitive(fileGuid))
            put("video_guid", JsonPrimitive(videoGuid))
            put("video_encoder", JsonPrimitive(safeEncoder))
            put("resolution", JsonPrimitive(resolution))
            put("bitrate", JsonPrimitive(safeBitrate))
            put("startTimestamp", JsonPrimitive(startSec.toLong().coerceAtLeast(0L)))
            put("audio_encoder", JsonPrimitive("aac"))
            put("audio_guid", JsonPrimitive(audioGuid))
            put("subtitle_guid", JsonPrimitive(""))
            put("channels", JsonPrimitive(2))
            put("forced_sdr", JsonPrimitive(0))
        }
        val resp = apiClient.call(session.server, "/v/api/v1/play/play", "POST", session.token, payload)
        val data = (resp["data"] as? JsonObject) ?: resp
        val rawLink = data.str("play_link")?.trim()
            ?: data.str("playLink")?.trim()
            ?: error(resp.str("msg")?.takeIf { it.isNotBlank() } ?: "飞牛转码未返回播放地址")
        val normalizedPath = if (rawLink.startsWith("http://", true) || rawLink.startsWith("https://", true)) {
            runCatching { URI(rawLink).rawPath.orEmpty() }.getOrDefault(rawLink)
        } else {
            if (rawLink.startsWith("/")) rawLink else "/$rawLink"
        }
        val fullUrl = if (rawLink.startsWith("http://", true) || rawLink.startsWith("https://", true)) {
            rawLink
        } else {
            "${FnServerUrl.normalize(session.server)}$normalizedPath"
        }
        val headers = apiClient.buildDirectStreamHeaders(session.token, normalizedPath)
        FnTranscodeStream(
            url = fullUrl,
            playLinkPath = normalizedPath,
            headers = headers,
        )
    }

    /** 释放飞牛转码会话，避免 NAS 端残留转码进程 */
    suspend fun quitTranscodeSession(session: FnSession, playLinkPath: String) {
        if (playLinkPath.isBlank()) return
        runCatching {
            val body = buildJsonObject {
                put("req", JsonPrimitive("media.quit"))
                put("reqid", JsonPrimitive("mobile-q-${System.nanoTime()}"))
                put("playLink", JsonPrimitive(playLinkPath))
            }
            apiClient.call(session.server, "/v/api/v1/media/p", "POST", session.token, body)
        }
    }

    private fun normalizeResolutionLabel(raw: String): String {
        val clean = raw.trim()
        val lower = clean.lowercase()
        return when {
            lower == "4k" || lower == "2160" || lower == "2160p" -> "4K"
            lower == "8k" || lower == "4320" || lower == "4320p" -> "8K"
            lower.matches(Regex("^\\d{3,4}$")) -> "${lower}P"
            lower.endsWith("p") -> clean.uppercase()
            else -> clean.uppercase()
        }
    }

    private fun parseResolutionHeight(raw: String): Int {
        val lower = raw.trim().lowercase()
        return when {
            lower.contains("8k") || lower.contains("4320") -> 4320
            lower.contains("4k") || lower.contains("2160") -> 2160
            else -> Regex("(\\d{3,4})").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }
    }

    private fun formatBitrateMbps(bps: Long): String {
        if (bps <= 0L) return ""
        val mbps = bps / 1_000_000.0
        return if (mbps >= 1.0) {
            String.format("%.1f Mbps", mbps)
        } else {
            "${(bps / 1000L).coerceAtLeast(1L)} Kbps"
        }
    }

    /**
     * 调用飞牛 POST /v/api/v1/stream（1:1 对齐 proxy/pkg/fnapi/api.go::GetStream）：
     * 获取 STRM（cloud_storage_type=9001）与各网盘（百度/115/夸克/阿里）的真实直链及配套 Cookie / UA。
     */
    private suspend fun callStreamDirectLink(
        session: FnSession,
        mediaGuid: String,
    ): FnStreamDirectLink? {
        val ipUuid = UUID.nameUUIDFromBytes(
            session.username.ifBlank { "anibox" }.toByteArray(Charsets.UTF_8),
        ).toString()
        val body = buildJsonObject {
            put(
                "header",
                buildJsonObject {
                    put(
                        "User-Agent",
                        buildJsonArray {
                            add(
                                JsonPrimitive(
                                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36",
                                ),
                            )
                        },
                    )
                },
            )
            put("level", JsonPrimitive(1))
            put("media_guid", JsonPrimitive(mediaGuid))
            put("ip", JsonPrimitive(ipUuid))
        }
        val resp = runCatching {
            apiClient.call(session.server, "/v/api/v1/stream", "POST", session.token, body)
        }.onFailure { e ->
            MobilePlayTracer.log("FnPlay", "POST /v/api/v1/stream err=${e.message}")
        }.getOrNull() ?: return null
        val data = (resp["data"] as? JsonObject) ?: resp
        val cloudObj = data["cloud_storage_info"] as? JsonObject
        val cloudDisabled = (cloudObj?.get("disabled") as? JsonPrimitive)?.content?.equals("true", ignoreCase = true) == true
        val cloudType = cloudObj?.int("cloud_storage_type") ?: 0
        val cloudIsVip = (cloudObj?.get("is_vip") as? JsonPrimitive)?.booleanOrNull ?: true
        val dlArr = data["direct_link_qualities"] as? JsonArray
        MobilePlayTracer.log(
            "FnPlay",
            "/v/api/v1/stream cloudType=$cloudType vip=$cloudIsVip disabled=$cloudDisabled dlCount=${dlArr?.size ?: 0} hdrKeys=${(data["header"] as? JsonObject)?.keys}",
        )
        if (cloudDisabled) return null
        val picked = pickPreferredDirectLink(data, cloudType, cloudIsVip) ?: return null
        val url = picked.url
        val isM3u8 = picked.isM3u8
        val wpHeaderJson = (data["header"] as? JsonObject)?.toString()?.takeIf { it != "{}" }.orEmpty()
        val fileGuid = (data["file_stream"] as? JsonObject)?.str("guid").orEmpty()
        val videoObj = data["video_stream"] as? JsonObject
        val videoGuid = videoObj?.str("guid").orEmpty()
        val videoCodec = videoObj?.str("codec_name") ?: videoObj?.str("codec").orEmpty()
        val audioGuid = (data["audio_streams"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.let { list -> list.firstOrNull { (it.int("is_default") ?: 0) == 1 } ?: list.firstOrNull() }
            ?.str("guid")
            .orEmpty()
        val rawQualities = (data["qualities"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val preferredFallbackQuality = rawQualities.firstOrNull { qm ->
            val r = qm.str("resolution").orEmpty().lowercase()
            r == "1080" || r == "1080p"
        } ?: rawQualities.drop(1).firstOrNull { !it.str("resolution").isNullOrBlank() }
            ?: rawQualities.firstOrNull { !it.str("resolution").isNullOrBlank() }
        val fallbackResolution = preferredFallbackQuality?.str("resolution").orEmpty().trim()
        val fallbackBitrateBps = (preferredFallbackQuality?.get("bitrate") as? JsonPrimitive)
            ?.contentOrNull?.toLongOrNull() ?: 0L
        val hdrObj = data["header"] as? JsonObject
        val rawHeaders = buildMap<String, String> {
            hdrObj?.forEach { (k, v) ->
                val name = k.trim()
                if (name.isEmpty()) return@forEach
                val sep = if (name.equals("cookie", ignoreCase = true)) "; " else ", "
                val joined = when (v) {
                    is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        .joinToString(sep)
                    is JsonPrimitive -> v.content.trim()
                    else -> ""
                }
                if (joined.isNotEmpty()) put(name, joined)
            }
        }
        val cookie = rawHeaders.entries.firstOrNull { it.key.equals("cookie", ignoreCase = true) }?.value.orEmpty()
        val ua = rawHeaders.entries.firstOrNull { it.key.equals("user-agent", ignoreCase = true) }?.value.orEmpty()
        val referer = rawHeaders.entries.firstOrNull { it.key.equals("referer", ignoreCase = true) }?.value.orEmpty()
        val origin = rawHeaders.entries.firstOrNull { it.key.equals("origin", ignoreCase = true) }?.value.orEmpty()
        return FnStreamDirectLink(
            url = url,
            cookie = cookie,
            userAgent = ua,
            referer = referer,
            origin = origin,
            rawHeaders = rawHeaders,
            cloudStorageType = cloudType,
            isM3u8 = isM3u8,
            qualityIndex = picked.qualityIndex,
            wpHeaderJson = wpHeaderJson,
            fileGuid = fileGuid,
            videoGuid = videoGuid,
            audioGuid = audioGuid,
            fallbackResolution = fallbackResolution,
            fallbackBitrateBps = fallbackBitrateBps,
            videoCodec = videoCodec,
        )
    }

    private suspend fun callPlayInfoRaw(session: FnSession, itemGuid: String): JsonObject? {
        val body = buildJsonObject { put("item_guid", JsonPrimitive(itemGuid)) }
        val resp = runCatching {
            apiClient.call(session.server, "/v/api/v1/play/info", "POST", session.token, body)
        }.getOrNull() ?: return null
        return (resp["data"] as? JsonObject) ?: resp
    }

    /**
     * 播放进度回传飞牛（对齐 src-tauri/src/fnos_progress.rs:128-154）。
     */
    suspend fun reportPlayProgress(
        session: FnSession,
        playInfo: FnPlayInfo,
        positionSec: Double,
        durationSec: Double,
    ): Result<Unit> = runCatching {
        if (playInfo.itemGuid.isBlank() || playInfo.mediaGuid.isBlank()) return@runCatching
        val host = runCatching { URI(FnServerUrl.normalize(session.server)).host.orEmpty() }
            .getOrDefault("")
            .ifBlank {
                session.server.substringAfter("://").substringBefore("/").substringBefore(":")
            }
        val body = buildJsonObject {
            put("item_guid", JsonPrimitive(playInfo.itemGuid))
            put("media_guid", JsonPrimitive(playInfo.mediaGuid))
            put("video_guid", JsonPrimitive(playInfo.videoGuid))
            put("audio_guid", JsonPrimitive(playInfo.audioGuid))
            put("subtitle_guid", JsonPrimitive(playInfo.subtitleGuid))
            put("play_link", JsonPrimitive(host))
            put("ts", JsonPrimitive(positionSec.coerceAtLeast(0.0).roundToLong()))
            put("duration", JsonPrimitive(durationSec.coerceAtLeast(0.0).roundToLong()))
        }
        apiClient.call(session.server, "/v/api/v1/play/record", "POST", session.token, body)
    }

    /**
     * 下载飞牛 NAS 外挂/内嵌字幕（对齐 webapp_stream.go:1130 GET /v/api/v1/subtitle/dl/{guid}）。
     * 跨主机 302 重定向自动剥离飞牛私密头，落盘到 targetFile 供 libmpv/libass 原生渲染。
     */
    suspend fun downloadSubtitle(
        session: FnSession,
        subtitleGuid: String,
        targetFile: File,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val base = FnServerUrl.normalize(session.server)
            val baseHost = runCatching { URI(base).host.orEmpty() }.getOrDefault("")
            val noRedirectHttp = imageHttp.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .readTimeout(25, TimeUnit.SECONDS)
                .build()

            var curUrl = "$base/v/api/v1/subtitle/dl/${URLEncoder.encode(subtitleGuid, "UTF-8")}"
            var sameUpstream = true
            var bytes: ByteArray? = null

            for (hop in 0 until 6) {
                val reqBuilder = Request.Builder().url(curUrl).get()
                if (sameUpstream) {
                    val path = runCatching { URI(curUrl).rawPath }.getOrDefault("/v/api/v1/subtitle/dl/$subtitleGuid")
                    val headers = apiClient.buildDirectStreamHeaders(session.token, path)
                    headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                } else {
                    reqBuilder.header("User-Agent", "Mozilla/5.0 (Linux; Android) AniBoxAndroid/0.1")
                }
                noRedirectHttp.newCall(reqBuilder.build()).execute().use { resp ->
                    val code = resp.code
                    if (code in listOf(301, 302, 307, 308)) {
                        val loc = resp.header("Location")?.trim().orEmpty()
                        if (loc.isBlank()) error("字幕重定向地址为空")
                        curUrl = if (loc.startsWith("http://") || loc.startsWith("https://")) loc else "$base$loc"
                        val nextHost = runCatching { URI(curUrl).host.orEmpty() }.getOrDefault("")
                        sameUpstream = nextHost.equals(baseHost, ignoreCase = true)
                    } else if (resp.isSuccessful) {
                        val body = resp.body?.bytes() ?: ByteArray(0)
                        if (body.isEmpty()) error("字幕文件为空")
                        bytes = body
                    } else {
                        error("字幕下载失败 HTTP $code")
                    }
                }
                if (bytes != null) break
            }

            val data = bytes ?: error("字幕重定向次数超限")
            targetFile.parentFile?.mkdirs()
            targetFile.writeBytes(data)
            targetFile
        }
    }

    /** 标记已看 / 未看：POST 或 DELETE /v/api/v1/item/watched {item_guid} */
    suspend fun setItemWatched(
        session: FnSession,
        itemGuid: String,
        watched: Boolean,
    ): Result<Unit> = runCatching {
        val method = if (watched) "POST" else "DELETE"
        apiClient.call(
            base = session.server,
            path = "/v/api/v1/item/watched",
            method = method,
            token = session.token,
            body = buildJsonObject { put("item_guid", itemGuid) },
        )
        Unit
    }

    /** 收藏 / 取消收藏：PUT 或 DELETE /v/api/v1/item/favorite {item_guid} */
    suspend fun setItemFavorite(
        session: FnSession,
        itemGuid: String,
        favorite: Boolean,
    ): Result<Unit> = runCatching {
        val method = if (favorite) "PUT" else "DELETE"
        apiClient.call(
            base = session.server,
            path = "/v/api/v1/item/favorite",
            method = method,
            token = session.token,
            body = buildJsonObject { put("item_guid", itemGuid) },
        )
        Unit
    }

    /** 从「继续观看」中移除：DELETE /v/api/v1/play/record {item_guid} */
    suspend fun deletePlayRecord(
        session: FnSession,
        itemGuid: String,
    ): Result<Unit> = runCatching {
        apiClient.call(
            base = session.server,
            path = "/v/api/v1/play/record",
            method = "DELETE",
            token = session.token,
            body = buildJsonObject { put("item_guid", itemGuid) },
        )
        Unit
    }

    /** 重置播放进度为 0（用于「从头开始播放」）：POST /v/api/v1/play/record {item_guid, media_guid, ts: 0} */
    suspend fun resetPlayRecord(
        session: FnSession,
        itemGuid: String,
        mediaGuid: String = "",
    ): Result<Unit> = runCatching {
        apiClient.call(
            base = session.server,
            path = "/v/api/v1/play/record",
            method = "POST",
            token = session.token,
            body = buildJsonObject {
                put("media_guid", mediaGuid)
                put("item_guid", itemGuid)
                put("ts", 0)
            },
        )
        Unit
    }

    /** 刷新元数据：POST /v/api/v1/item/refresh {item_guid, refresh_mode: 0|1} */
    suspend fun refreshItemMetadata(
        session: FnSession,
        itemGuid: String,
        refreshMode: Int = 0,
    ): Result<Unit> = runCatching {
        apiClient.call(
            base = session.server,
            path = "/v/api/v1/item/refresh",
            method = "POST",
            token = session.token,
            body = buildJsonObject {
                put("item_guid", itemGuid)
                put("refresh_mode", refreshMode)
            },
        )
        Unit
    }

    /** 解除匹配影片：DELETE /v/api/v1/scrap/{guid} {media_guids: []} */
    suspend fun unscrapItem(
        session: FnSession,
        itemGuid: String,
        mediaGuids: List<String> = emptyList(),
    ): Result<Unit> = runCatching {
        apiClient.call(
            base = session.server,
            path = "/v/api/v1/scrap/$itemGuid",
            method = "DELETE",
            token = session.token,
            body = buildJsonObject {
                putJsonArray("media_guids") {
                    mediaGuids.forEach { add(JsonPrimitive(it)) }
                }
            },
        )
        Unit
    }

    /** 查询条目关联的视频文件列表：GET /v/api/v1/media/itemfile/{guid} */
    suspend fun fetchItemFiles(
        session: FnSession,
        itemGuid: String,
    ): Result<List<Pair<String, Long>>> = runCatching {
        val resp = apiClient.call(
            base = session.server,
            path = "/v/api/v1/media/itemfile/$itemGuid",
            method = "GET",
            token = session.token,
        )
        val arr = (resp["data"] as? JsonArray)
            ?: (resp["data"] as? JsonObject)?.get("list") as? JsonArray
            ?: (resp["list"] as? JsonArray)
            ?: emptyList()
        arr.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNull?.takeIf { it.isNotBlank() }?.let { it to 0L }
                is JsonObject -> {
                    val path = el.str("path") ?: el.str("file_path") ?: el.str("filePath")
                        ?: el.str("name") ?: el.str("file_name") ?: return@mapNotNull null
                    val size = (el["size"] as? JsonPrimitive)?.longOrNull
                        ?: (el["file_size"] as? JsonPrimitive)?.longOrNull ?: 0L
                    path to size
                }
                else -> null
            }
        }
    }

    /** 删除媒体条目：DELETE /v/api/v1/item/{guid} {delete_file: 0|1, media_guids: []} */
    suspend fun deleteMediaItem(
        session: FnSession,
        itemGuid: String,
        deleteFile: Boolean,
        mediaGuids: List<String> = emptyList(),
    ): Result<Unit> = runCatching {
        apiClient.call(
            base = session.server,
            path = "/v/api/v1/item/$itemGuid",
            method = "DELETE",
            token = session.token,
            body = buildJsonObject {
                put("delete_file", if (deleteFile) 1 else 0)
                putJsonArray("media_guids") {
                    mediaGuids.forEach { add(JsonPrimitive(it)) }
                }
            },
        )
        Unit
    }

    /**
     * 拉取条目关联版本的详细信息（`GET /v/api/v1/media/itemfile/:guid`），用于「管理版本」弹窗。
     */
    suspend fun fetchItemFileDetails(
        session: FnSession,
        itemGuid: String,
    ): Result<List<FnMediaFileItem>> = runCatching {
        val resp = apiClient.call(
            base = session.server,
            path = "/v/api/v1/media/itemfile/$itemGuid",
            method = "GET",
            token = session.token,
        )
        val arr = (resp["data"] as? JsonArray)
            ?: (resp["data"] as? JsonObject)?.get("list") as? JsonArray
            ?: (resp["list"] as? JsonArray)
            ?: emptyList()
        arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val mediaGuid = obj.str("media_guid") ?: obj.str("mediaGuid") ?: ""
            val filePath = obj.str("file_path") ?: obj.str("filePath") ?: obj.str("path") ?: ""
            val filename = obj.str("filename") ?: obj.str("file_name") ?: obj.str("name")
                ?: filePath.substringAfterLast('/').substringAfterLast('\\').ifBlank { "未知文件" }
            val durationSec = obj.double("duration") ?: 0.0
            val createTimeMs = (obj["create_time"] as? JsonPrimitive)?.longOrNull ?: 0L
            val stream = obj["media_stream"] as? JsonObject
            val badges = buildList {
                listOf("resolutions", "color_range_type", "audio_type").forEach { key ->
                    (stream?.get(key) as? JsonArray)?.forEach { item ->
                        val t = (item as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                        if (t.isNotEmpty() && !contains(t)) add(t)
                    }
                }
            }
            FnMediaFileItem(
                mediaGuid = mediaGuid,
                filename = filename,
                filePath = filePath.ifBlank { filename },
                durationSec = durationSec,
                createTimeMs = createTimeMs,
                badges = badges,
            )
        }
    }

    /**
     * 拉取可编辑元数据基础字段（`POST /v/api/v1/item/getEditDetail`）。
     */
    suspend fun fetchEpisodeEditFields(
        session: FnSession,
        itemGuid: String,
    ): Result<FnEpisodeEditFields> = runCatching {
        val resp = apiClient.call(
            base = session.server,
            path = "/v/api/v1/item/getEditDetail",
            method = "POST",
            token = session.token,
            body = buildJsonObject { put("item_guid", itemGuid) },
        )
        val obj = (resp["data"] as? JsonObject) ?: resp
        FnEpisodeEditFields(
            title = obj.str("title").orEmpty(),
            airDate = obj.str("air_date").orEmpty().take(10),
            overview = obj.str("overview").orEmpty(),
        )
    }

    /**
     * 保存编辑后的单集元数据（先拉全量 `getEditDetail` 再覆写修改字段，防止未传字段被飞牛清空）。
     */
    suspend fun saveEpisodeEditFields(
        session: FnSession,
        itemGuid: String,
        title: String,
        airDate: String,
        overview: String,
    ): Result<Unit> = runCatching {
        val resp = apiClient.call(
            base = session.server,
            path = "/v/api/v1/item/getEditDetail",
            method = "POST",
            token = session.token,
            body = buildJsonObject { put("item_guid", itemGuid) },
        )
        val baseObj = (resp["data"] as? JsonObject) ?: resp
        val payload = buildJsonObject {
            baseObj.forEach { (k, v) -> put(k, v) }
            put("title", title.trim())
            put("title_locked", true)
            put("air_date", airDate.trim())
            put("air_date_locked", true)
            put("overview", overview)
            put("overview_locked", true)
        }
        apiClient.call(
            base = session.server,
            path = "/v/api/v1/item/saveEditDetail",
            method = "POST",
            token = session.token,
            body = payload,
        )
        Unit
    }

    /**
     * 手动匹配影片搜索（`POST /v/api/v1/scrap/search`）。
     */
    suspend fun scrapSearch(
        session: FnSession,
        keyword: String,
        itemGuid: String,
        source: String = "title",
    ): Result<List<FnScrapHit>> = runCatching {
        val resp = apiClient.call(
            base = session.server,
            path = "/v/api/v1/scrap/search",
            method = "POST",
            token = session.token,
            body = buildJsonObject {
                put("source", source)
                put("source_keyword", keyword)
                put("lan", "zh-CN")
                put("item_guid", itemGuid)
            },
        )
        val arr = (resp["data"] as? JsonArray)
            ?: (resp["data"] as? JsonObject)?.get("list") as? JsonArray
            ?: (resp["list"] as? JsonArray)
            ?: emptyList()
        arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val sourceId = obj.str("source_id") ?: obj.str("id") ?: return@mapNotNull null
            val title = obj.str("title") ?: obj.str("name") ?: sourceId
            FnScrapHit(
                title = title,
                sourceId = sourceId,
                source = obj.str("source") ?: "trim_id",
                type = obj.str("type") ?: "TV",
                releaseDate = obj.str("release_date") ?: obj.str("first_air_date") ?: "",
                overview = obj.str("overview") ?: "",
                numberOfSeasons = obj.int("number_of_seasons") ?: 0,
            )
        }
    }

    /**
     * 应用手动匹配影片（`POST /v/api/v1/scrap/rescrap`）。
     */
    suspend fun scrapRescrap(
        session: FnSession,
        itemGuid: String,
        hit: FnScrapHit,
        mediaGuids: List<String> = emptyList(),
        seasonNumber: Int = -1,
        episodeNumber: Int = -1,
    ): Result<Unit> = runCatching {
        val isTv = hit.type.equals("TV", ignoreCase = true) ||
            hit.type.equals("Season", ignoreCase = true) ||
            hit.type.equals("Episode", ignoreCase = true) ||
            seasonNumber >= 0 || episodeNumber >= 0
        apiClient.call(
            base = session.server,
            path = "/v/api/v1/scrap/rescrap",
            method = "POST",
            token = session.token,
            body = buildJsonObject {
                put("item_guid", itemGuid)
                put("source_id", hit.sourceId)
                put("source", hit.source)
                put("type", hit.type.ifBlank { "TV" })
                putJsonArray("media_guids") {
                    mediaGuids.forEach { add(JsonPrimitive(it)) }
                }
                if (isTv) {
                    put("season_number", seasonNumber)
                    put("episode_number", episodeNumber)
                    put("scrap_tv_type", "SingleEpisode")
                }
            },
        )
        Unit
    }

    /**
     * 拉取用户飞牛所有媒体库下的全量条目（用于发现页「已在库」标注与库内关键词搜索）。
     */
    suspend fun fetchAllLibraryItems(session: FnSession, force: Boolean = false): List<FnMediaItem> = coroutineScope {
        val cacheKey = "fn_lib_v2_${session.accountCacheKey}"
        if (!force) {
            dataDiskCache?.read<List<FnMediaItem>>(cacheKey)?.takeIf { it.isNotEmpty() }
                ?.let { return@coroutineScope it }
        }
        val fetched = runCatching {
            val libs = fetchLibraries(session)
            libs.take(10).map { lib ->
                async {
                    val acc = mutableListOf<FnMediaItem>()
                    var page = 1
                    while (page <= 6) {
                        val res = runCatching {
                            fetchLibraryPage(session, lib.guid, page = page, pageSize = 120)
                        }.getOrNull() ?: break
                        if (res.items.isEmpty()) break
                        acc += res.items
                        if (!res.hasMore) break
                        page++
                    }
                    acc
                }
            }.awaitAll()
                .flatten()
                .filter { it.type != "Episode" && it.title.isNotBlank() }
                .distinctBy { it.guid }
        }.getOrDefault(emptyList())
        if (fetched.isNotEmpty()) {
            dataDiskCache?.write(cacheKey, fetched)
        }
        fetched
    }

    suspend fun fetchImageBytes(
        session: FnSession?,
        rawPath: String,
        width: Int = 500,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val path = rawPath.trim()
        if (path.isEmpty()) return@withContext null
        val isExternal = path.startsWith("http://") || path.startsWith("https://")
        val url = if (isExternal) {
            path
        } else {
            val activeSession = session ?: return@withContext null
            val normalized = if (path.startsWith("/")) path else "/$path"
            "${FnServerUrl.normalize(activeSession.server)}/v/api/v1/sys/img$normalized?w=$width"
        }

        val diskFile = imgDiskDir?.let { dir ->
            val stableKey = if (isExternal || session == null) {
                "$url|$width"
            } else {
                val normalized = if (path.startsWith("/")) path else "/$path"
                "fnimg|${session.accountCacheKey}|$normalized|$width"
            }
            val key = MessageDigest.getInstance("SHA-256")
                .digest(stableKey.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(32)
            File(dir, "$key.bin")
        }
        if (diskFile != null && diskFile.isFile &&
            (System.currentTimeMillis() - diskFile.lastModified()) < 7L * 24L * 3600L * 1000L
        ) {
            val cached = runCatching { diskFile.readBytes() }.getOrNull()
            if (cached != null && cached.isNotEmpty()) return@withContext cached
        }

        runCatching {
            val plan = if (isExternal) {
                MirrorSigner.resolveMirrorImageRequest(
                    rawUrl = url,
                    tmdbSecret = tmdbSecret,
                    bgmSecret = bgmSecret,
                ) ?: return@withContext null
            } else {
                null
            }
            val finalUrl = plan?.url ?: url
            val builder = Request.Builder()
                .url(finalUrl)
                .get()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android) AniBoxAndroid/0.1")
            if (!isExternal && session != null) {
                builder
                    .header("Authorization", session.token)
                    .header("Cookie", "mode=relay; Trim-MC-token=${session.token}")
            } else if (plan != null && !plan.signSecret.isNullOrBlank()) {
                MirrorSigner.applyOwnPathAuth(
                    builder = builder,
                    secret = plan.signSecret,
                    method = "GET",
                    pathWithQuery = plan.signPath,
                )
            }
            val req = builder.build()
            imageHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.contains("json") || ct.contains("html")) return@use null
                val bytes = resp.body?.bytes()
                if (bytes != null && bytes.isNotEmpty() && diskFile != null) {
                    runCatching { diskFile.writeBytes(bytes) }
                }
                bytes
            }
        }.getOrNull()
    }

    private fun extractArray(resp: JsonObject): JsonArray {
        val data = resp["data"]
        return when (data) {
            is JsonArray -> data
            is JsonObject -> (data["list"] as? JsonArray)
                ?: (data["items"] as? JsonArray)
                ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
    }

    private fun extractImagePath(
        obj: JsonObject,
        keys: List<String>,
        preferLandscape: Boolean = false,
    ): String? {
        for (k in keys) {
            val el = obj[k] ?: continue
            val picked = pickImagePathFromElement(el, preferLandscape = preferLandscape)
            if (!picked.isNullOrBlank()) return picked
        }
        return null
    }

    /**
     * 对齐桌面端 `src/lib/images.ts::pickLargestImg`：
     * 飞牛 `backdrops` 数组首项常见为竖版小缩略图，大横版排在后面；
     * 当 [preferLandscape] 为 true 时优先挑选 `width > height` 中面积最大的图片，无尺寸信息时回落首项。
     */
    internal fun pickImagePathFromElement(
        el: JsonElement,
        preferLandscape: Boolean = false,
    ): String? {
        fun extractFromObject(o: JsonObject): String? =
            o.str("file_path") ?: o.str("url") ?: o.str("path") ?: o.str("image") ?: o.str("src")

        return when (el) {
            is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
            is JsonObject -> extractFromObject(el)
            is JsonArray -> {
                var firstValid: String? = null
                var bestAnyPath: String? = null
                var bestAnyArea = -1L
                var bestLandscapePath: String? = null
                var bestLandscapeArea = -1L
                for (item in el) {
                    when (item) {
                        is JsonPrimitive -> {
                            val s = item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
                            if (s != null && firstValid == null) firstValid = s
                        }
                        is JsonObject -> {
                            val s = extractFromObject(item) ?: continue
                            if (firstValid == null) firstValid = s
                            val w = item.int("width") ?: item.int("w") ?: 0
                            val h = item.int("height") ?: item.int("h") ?: 0
                            val area = if (w > 0 && h > 0) w.toLong() * h.toLong() else 0L
                            if (area > bestAnyArea) {
                                bestAnyArea = area
                                bestAnyPath = s
                            }
                            if (preferLandscape && w > 0 && h > 0 && w > h && area > bestLandscapeArea) {
                                bestLandscapeArea = area
                                bestLandscapePath = s
                            }
                        }
                        else -> Unit
                    }
                }
                when {
                    preferLandscape && bestLandscapePath != null -> bestLandscapePath
                    bestAnyArea > 0L && bestAnyPath != null -> bestAnyPath
                    else -> firstValid
                }
            }
        }
    }

    private fun parseMediaItem(el: JsonElement): FnMediaItem? {
        val obj = el as? JsonObject ?: return null
        val guid = obj.str("guid") ?: obj.str("item_guid") ?: return null
        val type = obj.str("type").orEmpty()
        // 仅剧集单集/季才用 tv_title / parent_title 作为主标题；
        // 个人视频文件夹（Directory/Folder）、个人视频（Video）、直播（LiveChannel）、电影优先取自身 title/name，
        // 否则子文件夹会错误显示父文件夹名（parent_title）。
        val rawTitle = obj.str("title") ?: obj.str("name") ?: obj.str("file_name").orEmpty()
        val tvTitle = if (type in setOf("Episode", "Season")) {
            obj.str("tv_title") ?: obj.str("tvTitle") ?: obj.str("parent_title").orEmpty()
        } else {
            obj.str("tv_title") ?: obj.str("tvTitle").orEmpty()
        }
        val mainTitle = tvTitle.ifBlank { rawTitle.ifBlank { "未命名" } }
        val episodeTitle = if (type == "Episode" && rawTitle != mainTitle) rawTitle else ""

        val poster = extractImagePath(obj, listOf("poster", "still_path", "cover"))
        val backdrop = extractImagePath(
            obj,
            listOf("backdrops", "backdrop", "backdrop_path"),
            preferLandscape = true,
        ) ?: poster
        val logo = extractImagePath(obj, listOf("logo", "logo_path", "clearlogo"))
        val airDate = obj.str("air_date") ?: obj.str("release_date") ?: ""
        val year = airDate.take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }.orEmpty()
        val parsedGenres = extractGenres(obj)
        val folderPath = listOfNotNull(
            obj.str("path"),
            obj.str("folder_path"),
            obj.str("folderPath"),
            obj.str("category"),
            obj.str("library_name"),
            obj.str("libraryName"),
        ).joinToString(" / ")
        val bgmId = obj.int("bgm_id") ?: obj.int("bgmId") ?: 0
        val trimId = obj.str("trim_id") ?: obj.str("trimId").orEmpty()
        val matchSource = obj.str("_match_source").orEmpty().lowercase()
        val isAnime = bgmId > 0 ||
            Regex("^(?:bg|bgm)\\d+$", RegexOption.IGNORE_CASE).matches(trimId) ||
            matchSource == "bgm" ||
            isAnimePathHint(folderPath) ||
            parsedGenres.any(::isAnimeGenreLabel)

        return FnMediaItem(
            guid = guid,
            title = mainTitle,
            episodeTitle = episodeTitle,
            type = type,
            parentGuid = obj.str("parent_guid") ?: obj.str("parentGuid").orEmpty(),
            posterPath = poster,
            backdropPath = backdrop,
            logoPath = logo,
            overview = obj.str("overview").orEmpty(),
            voteAverage = obj.double("vote_average") ?: 0.0,
            releaseYear = year,
            resolution = obj.str("resolution").orEmpty(),
            seasonNumber = obj.int("season_number") ?: obj.int("seasonNumber") ?: 0,
            episodeNumber = obj.int("episode_number") ?: obj.int("episodeNumber") ?: 0,
            watchedSec = obj.double("ts") ?: obj.double("watched_time") ?: 0.0,
            durationSec = obj.double("duration") ?: 0.0,
            tmdbId = obj.int("tmdb_id") ?: obj.str("tmdb_id")?.toIntOrNull() ?: 0,
            localEpisodeCount = obj.int("local_number_of_episodes") ?: obj.int("child_count") ?: 0,
            totalEpisodeCount = obj.int("number_of_episodes") ?: obj.int("episode_count") ?: 0,
            status = obj.str("status").orEmpty(),
            isFavorite = (obj.int("is_favorite") ?: obj.int("isFavorite") ?: 0) == 1,
            watched = (obj.int("watched") ?: 0) == 1,
            genres = parsedGenres,
            folderPath = folderPath,
            isAnimeHint = isAnime,
        )
    }

    private fun extractGenres(obj: JsonObject): List<String> {
        val result = mutableListOf<String>()
        listOf("genres", "genre", "tags", "tag_names").forEach { key ->
            when (val el = obj[key]) {
                is JsonArray -> el.forEach { item ->
                    when (item) {
                        is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(result::add)
                        is JsonObject -> (item.str("name") ?: item.str("title"))?.trim()?.takeIf { it.isNotEmpty() }?.let(result::add)
                        else -> Unit
                    }
                }
                is JsonPrimitive -> el.contentOrNull
                    ?.split(',', '，', '/', '、', '|')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.let(result::addAll)
                else -> Unit
            }
        }
        return result.distinct()
    }

    private fun isAnimeGenreLabel(label: String): Boolean {
        val s = label.trim().lowercase()
        if (s.isEmpty()) return false
        return s.contains("动画") ||
            s.contains("动漫") ||
            s.contains("番剧") ||
            s == "animation" ||
            s == "anime"
    }

    private fun isAnimePathHint(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return false
        val cnKeywords = listOf("动漫", "动画", "番剧", "国漫", "日漫", "新番", "追番", "二次元", "里番")
        val asciiKeywords = setOf("anime", "bangumi", "animation", "cartoon", "donghua", "acg")
        for (seg in text.split('/', '\\')) {
            val s = seg.trim().lowercase()
            if (s.isEmpty()) continue
            if (cnKeywords.any { s.contains(it) }) return true
            val tokens = s.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            if (tokens.any { it in asciiKeywords }) return true
        }
        return false
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.double(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun buildImageClient(cacheDir: File?): OkHttpClient {
        val builder = SharedHttpClient.newInsecureBuilder()
            .followRedirects(true)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
        if (cacheDir != null) {
            val imgCacheDir = File(cacheDir, "img_http_cache").apply { mkdirs() }
            builder.cache(Cache(imgCacheDir, 80L * 1024L * 1024L))
        }
        return builder.build()
    }

    companion object {
        private const val FN_CLOUD_TYPE_115 = 3
        private const val FN_CLOUD_TYPE_QUARK = 4
        private const val FN_CLOUD_TYPE_STRM = 9001
        private const val QUARK_DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch"
    }
}
