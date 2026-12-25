package com.anibox.core.network

import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.TraktCalendarItem
import com.anibox.core.model.TraktDeviceCode
import com.anibox.core.model.TraktHistoryTopTitle
import com.anibox.core.model.TraktPollResult
import com.anibox.core.model.TraktStatus
import com.anibox.core.model.TraktSyncProgress
import com.anibox.core.model.TraktUserStats
import com.anibox.core.model.TraktWatchHistorySummary
import com.anibox.core.model.TraktWatchlistItem
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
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
import java.util.concurrent.TimeUnit

@Serializable
data class TraktSessionRecord(
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtMs: Long = 0L,
    val username: String = "",
    val userSlug: String = "",
    val customClientId: String = "",
    val customClientSecret: String = "",
)

interface TraktSessionStore {
    fun load(): TraktSessionRecord
    fun save(record: TraktSessionRecord)
}

@Serializable
private data class TmdbEnrichMeta(
    val title: String = "",
    val originalTitle: String = "",
    val overview: String = "",
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val voteAverage: Double = 0.0,
)

/**
 * 手机端 Trakt 完整客户端（1:1 对齐 src-tauri/src/trakt.rs + trakt_sync.rs）：
 * - 优先走自建 Trakt 镜像（带 MirrorSigner 准入三件套），镜像异常自动降级直连官方域；
 * - 公开榜单：热门剧集 / 热门电影 Top 10（自动并发走 TMDB 镜像补齐中文标题与海报）；
 * - OAuth 设备授权流 + 401 自动 refresh_token 刷新；
 * - 个人追剧周历、想看清单增删、用户统计与观看历史摘要。
 */
class TraktClient(
    private val tmdbSecret: String = "",
    private val bgmSecret: String = "",
    private val sessionStore: TraktSessionStore,
    cacheDir: File? = null,
) {
    private val diskCache = cacheDir?.let { DiscoverDiskCache(it) }
    private val json = Json { ignoreUnknownKeys = true }
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(22, TimeUnit.SECONDS)
        .build()

    fun getStatus(): TraktStatus = sessionStore.load().toPublicStatus()

    fun setCustomCredentials(clientId: String, clientSecret: String?): TraktStatus {
        val prev = sessionStore.load()
        val updated = prev.copy(
            customClientId = clientId.trim(),
            customClientSecret = clientSecret?.trim().orEmpty(),
        )
        sessionStore.save(updated)
        return updated.toPublicStatus()
    }

    fun clearCustomCredentials(): TraktStatus {
        val prev = sessionStore.load()
        val updated = prev.copy(customClientId = "", customClientSecret = "")
        sessionStore.save(updated)
        return updated.toPublicStatus()
    }

    // ───────────────────────── 公开发现榜单（无需登录） ─────────────────────────

    suspend fun fetchDiscover(
        mediaType: String, // "tv" | "movie"
        mode: String = "trending",
        limit: Int = 12,
        force: Boolean = false,
    ): List<DiscoverMediaItem> = withContext(Dispatchers.IO) {
        val isMovie = mediaType == "movie"
        val traktType = if (isMovie) "movies" else "shows"
        val cacheKey = "trakt_disc_${traktType}_${mode}_$limit"
        if (!force) {
            diskCache?.read<List<DiscoverMediaItem>>(cacheKey)?.takeIf { it.isNotEmpty() }
                ?.let { return@withContext it }
        }

        val path = "/$traktType/$mode?extended=full&page=1&limit=$limit"
        val (code, text) = sendRaw(
            isAuth = false,
            method = "GET",
            path = path,
            clientId = effectiveClientId(sessionStore.load()),
            bearer = null,
            bodyJson = null,
        )
        if (code !in 200..299 || text.isBlank()) return@withContext emptyList()

        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull()
            ?: return@withContext emptyList()

        val seeds = arr.mapNotNull { el ->
            val entry = el as? JsonObject ?: return@mapNotNull null
            val obj = if (mode == "popular") entry else (entry[if (isMovie) "movie" else "show"] as? JsonObject ?: entry)
            val ids = obj["ids"] as? JsonObject
            val tmdbId = ids?.int("tmdb")?.takeIf { it > 0 } ?: return@mapNotNull null
            val title = obj.str("title").orEmpty()
            val year = obj.int("year")?.toString().orEmpty()
            val date = (obj.str(if (isMovie) "released" else "first_aired") ?: "").take(10)
            val rating = obj.double("rating") ?: 0.0
            val overview = obj.str("overview").orEmpty()
            DiscoverMediaItem(
                tmdbId = tmdbId,
                mediaType = if (isMovie) "movie" else "tv",
                title = title,
                originalTitle = title,
                overview = overview,
                date = date,
                year = year.ifBlank { date.take(4) },
                voteAverage = rating,
            )
        }

        val enriched = enrichDiscoverItems(seeds)
        if (enriched.isNotEmpty()) {
            diskCache?.write(cacheKey, enriched)
        }
        enriched
    }

    // ───────────────────────── OAuth 设备授权流 ─────────────────────────

    suspend fun startDeviceAuth(): Result<TraktDeviceCode> = withContext(Dispatchers.IO) {
        runCatching {
            val cid = effectiveClientId(sessionStore.load())
            val body = buildJsonObject { put("client_id", cid) }.toString()
            val (code, text) = sendRaw(
                isAuth = true,
                method = "POST",
                path = "/oauth/device/code",
                clientId = null,
                bearer = null,
                bodyJson = body,
            )
            if (code !in 200..299) error("获取 Trakt 授权码失败（HTTP $code）")
            val obj = json.parseToJsonElement(text).jsonObject
            TraktDeviceCode(
                deviceCode = obj.str("device_code") ?: error("响应缺少 device_code"),
                userCode = obj.str("user_code") ?: error("响应缺少 user_code"),
                verificationUrl = obj.str("verification_url") ?: "https://trakt.tv/activate",
                expiresIn = obj.int("expires_in") ?: 600,
                interval = obj.int("interval") ?: 5,
            )
        }
    }

    suspend fun pollDeviceAuth(deviceCode: String): TraktPollResult = withContext(Dispatchers.IO) {
        val rec = sessionStore.load()
        val cid = effectiveClientId(rec)
        val body = buildJsonObject {
            put("code", deviceCode.trim())
            put("client_id", cid)
            if (rec.customClientSecret.isNotBlank()) {
                put("client_secret", rec.customClientSecret)
            }
        }.toString()

        val (code, text) = sendRaw(
            isAuth = true,
            method = "POST",
            path = "/oauth/device/token",
            clientId = null,
            bearer = null,
            bodyJson = body,
        )
        when (code) {
            200 -> {
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    ?: return@withContext TraktPollResult("denied", error = "解析授权令牌失败")
                val at = obj.str("access_token").orEmpty()
                if (at.isBlank()) return@withContext TraktPollResult("denied", error = "未返回 access_token")
                val rt = obj.str("refresh_token").orEmpty()
                val ei = obj.long("expires_in") ?: 7776000L
                val updated = rec.copy(
                    accessToken = at,
                    refreshToken = rt.ifBlank { rec.refreshToken },
                    expiresAtMs = System.currentTimeMillis() + ei * 1000L,
                )
                sessionStore.save(updated)
                fetchAndSaveProfile()
                TraktPollResult("ok", session = sessionStore.load().toPublicStatus())
            }
            400 -> TraktPollResult("pending")
            429 -> TraktPollResult("slow_down")
            410, 404 -> TraktPollResult("expired")
            418 -> TraktPollResult("denied")
            else -> TraktPollResult("pending", error = "HTTP $code")
        }
    }

    suspend fun disconnect(): TraktStatus = withContext(Dispatchers.IO) {
        val rec = sessionStore.load()
        if (rec.accessToken.isNotBlank()) {
            val body = buildJsonObject {
                put("token", rec.accessToken)
                put("client_id", effectiveClientId(rec))
                if (rec.customClientSecret.isNotBlank()) {
                    put("client_secret", rec.customClientSecret)
                }
            }.toString()
            runCatching {
                sendRaw(true, "POST", "/oauth/revoke", null, null, body)
            }
        }
        val cleared = rec.copy(
            accessToken = "",
            refreshToken = "",
            expiresAtMs = 0L,
            username = "",
            userSlug = "",
        )
        sessionStore.save(cleared)
        cleared.toPublicStatus()
    }

    // ───────────────────────── 个人追剧与统计接口 ─────────────────────────

    suspend fun fetchUserStats(): TraktUserStats? = withContext(Dispatchers.IO) {
        if (sessionStore.load().accessToken.isBlank()) return@withContext null
        val (code, text) = authedRequest("GET", "/users/me/stats", null)
        if (code !in 200..299 || text.isBlank()) return@withContext null
        runCatching {
            val root = json.parseToJsonElement(text).jsonObject
            val movies = root["movies"] as? JsonObject
            val shows = root["shows"] as? JsonObject
            val episodes = root["episodes"] as? JsonObject
            val ratings = root["ratings"] as? JsonObject
            val watchedMovies = movies?.int("watched") ?: 0
            val watchedShows = shows?.int("watched") ?: 0
            val watchedEpisodes = episodes?.int("watched") ?: 0
            val moviePlays = movies?.int("plays") ?: 0
            val epPlays = episodes?.int("plays") ?: 0
            val totalMinutes = (movies?.int("minutes") ?: 0) + (episodes?.int("minutes") ?: 0)
            val comments = (movies?.int("comments") ?: 0) + (shows?.int("comments") ?: 0) + (episodes?.int("comments") ?: 0)
            TraktUserStats(
                watchedMovies = watchedMovies,
                watchedShows = watchedShows,
                watchedEpisodes = watchedEpisodes,
                totalPlays = moviePlays + epPlays,
                totalMinutes = totalMinutes,
                ratingsCount = ratings?.int("total") ?: 0,
                commentsCount = comments,
            )
        }.getOrNull()
    }

    suspend fun fetchCalendarWeek(startYmd: String, days: Int = 9): List<TraktCalendarItem> =
        withContext(Dispatchers.IO) {
            if (sessionStore.load().accessToken.isBlank()) return@withContext emptyList()
            val (code, text) = authedRequest("GET", "/calendars/my/shows/$startYmd/$days?extended=full", null)
            if (code !in 200..299 || text.isBlank()) return@withContext emptyList()
            val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull()
                ?: return@withContext emptyList()
            val raw = arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val show = obj["show"] as? JsonObject ?: return@mapNotNull null
                val ep = obj["episode"] as? JsonObject ?: return@mapNotNull null
                val ids = show["ids"] as? JsonObject
                val tmdbId = ids?.int("tmdb")?.takeIf { it > 0 } ?: 0
                val title = show.str("title").orEmpty()
                if (title.isBlank()) return@mapNotNull null
                TraktCalendarItem(
                    tmdbId = tmdbId,
                    mediaType = "tv",
                    title = title,
                    originalTitle = title,
                    firstAired = obj.str("first_aired").orEmpty(),
                    season = ep.int("season") ?: 0,
                    episode = ep.int("number") ?: 0,
                    episodeTitle = ep.str("title").orEmpty(),
                )
            }
            enrichCalendarItems(raw)
        }

    suspend fun fetchWatchlist(): List<TraktWatchlistItem> = withContext(Dispatchers.IO) {
        if (sessionStore.load().accessToken.isBlank()) return@withContext emptyList()
        coroutineScope {
            val showsDef = async { authedRequest("GET", "/sync/watchlist/shows/added/asc?limit=40", null) }
            val moviesDef = async { authedRequest("GET", "/sync/watchlist/movies/added/asc?limit=40", null) }
            val out = mutableListOf<TraktWatchlistItem>()

            fun collect(resp: Pair<Int, String>, mediaType: String) {
                if (resp.first !in 200..299 || resp.second.isBlank()) return
                val arr = runCatching { json.parseToJsonElement(resp.second).jsonArray }.getOrNull() ?: return
                val key = if (mediaType == "movie") "movie" else "show"
                for (el in arr) {
                    val obj = el as? JsonObject ?: continue
                    val media = obj[key] as? JsonObject ?: continue
                    val tmdbId = (media["ids"] as? JsonObject)?.int("tmdb")?.takeIf { it > 0 } ?: continue
                    val title = media.str("title").orEmpty()
                    if (title.isBlank()) continue
                    out += TraktWatchlistItem(
                        tmdbId = tmdbId,
                        mediaType = mediaType,
                        title = title,
                        year = media.int("year")?.toString().orEmpty(),
                        listedAt = obj.str("listed_at").orEmpty(),
                    )
                }
            }

            collect(showsDef.await(), "tv")
            collect(moviesDef.await(), "movie")
            enrichWatchlistItems(out)
        }
    }

    suspend fun toggleWatchlist(mediaType: String, tmdbId: Int, follow: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (sessionStore.load().accessToken.isBlank() || tmdbId <= 0) return@withContext false
            val key = if (mediaType == "movie") "movies" else "shows"
            val payload = buildJsonObject {
                put(
                    key,
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                putJsonObject("ids") { put("tmdb", tmdbId) }
                            }
                        )
                    }
                )
            }.toString()
            val path = if (follow) "/sync/watchlist" else "/sync/watchlist/remove"
            val (code, _) = authedRequest("POST", path, payload)
            code in 200..299
        }

    suspend fun fetchWatchHistory(): TraktWatchHistorySummary? = withContext(Dispatchers.IO) {
        if (sessionStore.load().accessToken.isBlank()) return@withContext null
        val (code, text) = authedRequest("GET", "/users/me/history?extended=full&limit=100", null)
        if (code !in 200..299 || text.isBlank()) return@withContext null
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull()
            ?: return@withContext null

        var totalMinutes = 0
        var movies = 0
        var episodes = 0
        val days = mutableSetOf<String>()
        val tally = mutableMapOf<String, Triple<String, Int, Int>>() // key -> (type, plays, minutes)

        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val watchedAt = obj.str("watched_at").orEmpty()
            if (watchedAt.length >= 10) days += watchedAt.take(10)
            val type = obj.str("type").orEmpty()
            if (type == "movie") {
                val m = obj["movie"] as? JsonObject ?: continue
                val title = m.str("title").orEmpty()
                val runtime = (m.int("runtime") ?: 100).coerceIn(20, 300)
                movies++
                totalMinutes += runtime
                if (title.isNotBlank()) {
                    val prev = tally[title]
                    tally[title] = Triple("movie", (prev?.second ?: 0) + 1, (prev?.third ?: 0) + runtime)
                }
            } else {
                val s = obj["show"] as? JsonObject
                val e = obj["episode"] as? JsonObject
                val title = s?.str("title").orEmpty()
                val runtime = (e?.int("runtime") ?: s?.int("runtime") ?: 35).coerceIn(10, 180)
                episodes++
                totalMinutes += runtime
                if (title.isNotBlank()) {
                    val prev = tally[title]
                    tally[title] = Triple("show", (prev?.second ?: 0) + 1, (prev?.third ?: 0) + runtime)
                }
            }
        }

        val topTitles = tally.entries
            .sortedByDescending { it.value.third }
            .take(10)
            .map { (title, v) ->
                TraktHistoryTopTitle(title = title, type = v.first, plays = v.second, minutes = v.third)
            }

        TraktWatchHistorySummary(
            entries = arr.size,
            totalMinutes = totalMinutes,
            movies = movies,
            episodes = episodes,
            activeDays = days.size,
            topTitles = topTitles,
        )
    }

    /**
     * 扫描飞牛媒体库中已观看的作品并同步到 Trakt（POST /sync/history），支持实时阶段进度回调。
     */
    suspend fun syncLibraryHistory(
        libItems: List<FnMediaItem>,
        onProgress: (TraktSyncProgress) -> Unit = {},
    ): TraktSyncProgress = withContext(Dispatchers.IO) {
        if (sessionStore.load().accessToken.isBlank()) {
            return@withContext TraktSyncProgress("error", "请先连接 Trakt 账号", 0).also(onProgress)
        }
        onProgress(TraktSyncProgress("scanning", "正在扫描媒体库已观看作品…", 5))
        val watched = libItems.filter { it.watchedSec > 5.0 && it.title.isNotBlank() }.distinctBy { it.guid }
        if (watched.isEmpty()) {
            return@withContext TraktSyncProgress("done", "媒体库暂无可同步的已看记录", 100).also(onProgress)
        }

        val movieIds = mutableListOf<Int>()
        val showIds = mutableListOf<Int>()
        val sem = Semaphore(5)
        var doneScan = 0

        coroutineScope {
            watched.take(80).map { item ->
                async {
                    val isMovie = item.type.equals("Movie", ignoreCase = true)
                    val mt = if (isMovie) "movie" else "tv"
                    val tmdbId = sem.withPermit { searchTmdbIdByTitle(item.title, item.releaseYear, mt) }
                    synchronized(movieIds) {
                        doneScan++
                        val pct = 5 + (doneScan * 55) / watched.take(80).size.coerceAtLeast(1)
                        onProgress(TraktSyncProgress("scanning", "匹配作品 $doneScan / ${watched.take(80).size}", pct))
                        if (tmdbId != null && tmdbId > 0) {
                            if (isMovie) movieIds += tmdbId else showIds += tmdbId
                        }
                    }
                }
            }.awaitAll()
        }

        val uniqMovies = movieIds.distinct()
        val uniqShows = showIds.distinct()
        if (uniqMovies.isEmpty() && uniqShows.isEmpty()) {
            return@withContext TraktSyncProgress("done", "未匹配到可同步的 TMDB 作品 ID", 100).also(onProgress)
        }

        onProgress(
            TraktSyncProgress(
                stage = "uploading",
                message = "正在上传 ${uniqMovies.size} 部电影与 ${uniqShows.size} 部剧集到 Trakt…",
                percent = 72,
            )
        )

        val payload = buildJsonObject {
            if (uniqMovies.isNotEmpty()) {
                put(
                    "movies",
                    buildJsonArray {
                        uniqMovies.forEach { id ->
                            add(buildJsonObject { putJsonObject("ids") { put("tmdb", id) } })
                        }
                    }
                )
            }
            if (uniqShows.isNotEmpty()) {
                put(
                    "shows",
                    buildJsonArray {
                        uniqShows.forEach { id ->
                            add(buildJsonObject { putJsonObject("ids") { put("tmdb", id) } })
                        }
                    }
                )
            }
        }.toString()

        val (code, text) = authedRequest("POST", "/sync/history", payload)
        if (code !in 200..299) {
            return@withContext TraktSyncProgress("error", "同步到 Trakt 失败（HTTP $code）", 0).also(onProgress)
        }
        val respObj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        val added = respObj?.get("added") as? JsonObject
        val notFoundObj = respObj?.get("not_found") as? JsonObject
        val addedMovies = added?.int("movies") ?: 0
        val addedEpisodes = added?.int("episodes") ?: 0
        val nfCount = ((notFoundObj?.get("movies") as? JsonArray)?.size ?: 0) +
            ((notFoundObj?.get("shows") as? JsonArray)?.size ?: 0)

        val msg = "已同步电影 $addedMovies 部 / 剧集 $addedEpisodes 集" +
            if (nfCount > 0) "（未匹配 $nfCount）" else ""
        TraktSyncProgress(
            stage = "done",
            message = msg,
            percent = 100,
            addedMovies = addedMovies,
            addedEpisodes = addedEpisodes,
            notFound = nfCount,
        ).also(onProgress)
    }

    private fun searchTmdbIdByTitle(title: String, year: String, mediaType: String): Int? {
        if (tmdbSecret.isBlank() || title.isBlank()) return null
        val enc = URLEncoder.encode(title.trim(), "UTF-8")
        val yearParam = if (year.length == 4) {
            if (mediaType == "movie") "&year=$year" else "&first_air_date_year=$year"
        } else ""
        val path = "/3/search/$mediaType?language=zh-CN&query=$enc$yearParam"
        val ts = System.currentTimeMillis() / 1000L
        val sig = MirrorSigner.sign(tmdbSecret, ts, "GET", path, "")
        val req = Request.Builder()
            .url("${TmdbLogoClient.TMDB_MIRROR_BASE}$path")
            .get()
            .header("x-fntv-app", MirrorSigner.APP_ID)
            .header("x-fntv-ts", ts.toString())
            .header("x-fntv-sign", sig)
            .build()
        val obj = runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            }
        }.getOrNull() ?: return null
        val first = (obj["results"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        return first.int("id")
    }

    // ───────────────────────── 内部认证与刷新 ─────────────────────────

    private fun fetchAndSaveProfile() {
        val (code, text) = authedRequest("GET", "/users/settings", null)
        if (code !in 200..299 || text.isBlank()) return
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val user = obj["user"] as? JsonObject ?: return
        val username = user.str("username").orEmpty()
        val slug = (user["ids"] as? JsonObject)?.str("slug").orEmpty()
        if (username.isNotBlank() || slug.isNotBlank()) {
            val prev = sessionStore.load()
            sessionStore.save(prev.copy(username = username, userSlug = slug))
        }
    }

    private fun authedRequest(method: String, path: String, bodyJson: String?): Pair<Int, String> {
        var rec = sessionStore.load()
        if (rec.accessToken.isBlank()) return 401 to ""
        val cid = effectiveClientId(rec)
        var res = sendRaw(false, method, path, cid, rec.accessToken, bodyJson)
        if (res.first == 401 && rec.refreshToken.isNotBlank()) {
            if (tryRefreshToken()) {
                rec = sessionStore.load()
                res = sendRaw(false, method, path, cid, rec.accessToken, bodyJson)
            }
        }
        return res
    }

    private fun tryRefreshToken(): Boolean {
        val rec = sessionStore.load()
        if (rec.refreshToken.isBlank()) return false
        val body = buildJsonObject {
            put("refresh_token", rec.refreshToken)
            put("client_id", effectiveClientId(rec))
            if (rec.customClientSecret.isNotBlank()) {
                put("client_secret", rec.customClientSecret)
            }
            put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
            put("grant_type", "refresh_token")
        }.toString()
        val (code, text) = sendRaw(true, "POST", "/oauth/token", null, null, body)
        if (code != 200 || text.isBlank()) return false
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return false
        val at = obj.str("access_token").orEmpty()
        if (at.isBlank()) return false
        val rt = obj.str("refresh_token").orEmpty()
        val ei = obj.long("expires_in") ?: 7776000L
        sessionStore.save(
            rec.copy(
                accessToken = at,
                refreshToken = rt.ifBlank { rec.refreshToken },
                expiresAtMs = System.currentTimeMillis() + ei * 1000L,
            )
        )
        return true
    }

    // ───────────────────────── 底层发送（镜像优先 + 官方直连降级） ─────────────────────────

    private fun sendRaw(
        isAuth: Boolean,
        method: String,
        path: String,
        clientId: String?,
        bearer: String?,
        bodyJson: String?,
    ): Pair<Int, String> {
        val bodyStr = bodyJson.orEmpty()
        val reqBody = if (method == "POST" || method == "PUT") {
            bodyStr.toRequestBody(JSON_MEDIA)
        } else null

        // 1. 优先走自建 Trakt 镜像（国内免代理直连）
        if (bgmSecret.isNotBlank()) {
            val mirrorPath = if (isAuth) "/auth$path" else path
            for (ep in MIRROR_ENDPOINTS) {
                val ts = System.currentTimeMillis() / 1000L
                val sig = MirrorSigner.sign(bgmSecret, ts, method, mirrorPath, bodyStr)
                val rb = Request.Builder()
                    .url("$ep$mirrorPath")
                    .method(method, reqBody)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "AniBox-Mobile/0.1 (trakt)")
                    .header("x-fntv-app", MirrorSigner.APP_ID)
                    .header("x-fntv-ts", ts.toString())
                    .header("x-fntv-sign", sig)
                if (!clientId.isNullOrBlank()) {
                    rb.header("trakt-api-version", "2")
                    rb.header("trakt-api-key", clientId)
                }
                if (!bearer.isNullOrBlank()) {
                    rb.header("Authorization", "Bearer $bearer")
                }
                val result = runCatching {
                    http.newCall(rb.build()).execute().use { resp ->
                        resp.code to resp.body?.string().orEmpty()
                    }
                }.getOrNull()
                if (result != null) {
                    val (code, text) = result
                    val gateErr = (code == 401 && (text.contains("bad_signature") || text.contains("bad_app") || text.contains("stale_signature"))) ||
                        (code == 500 && text.contains("mirror_misconfigured"))
                    if (!gateErr && code < 500) {
                        return code to text
                    }
                }
            }
        }

        // 2. 降级直连官方域
        val directBase = if (isAuth) TRAKT_AUTH else TRAKT_API
        val rb = Request.Builder()
            .url("$directBase$path")
            .method(method, reqBody)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("User-Agent", "AniBox-Mobile/0.1 (trakt)")
        if (!clientId.isNullOrBlank()) {
            rb.header("trakt-api-version", "2")
            rb.header("trakt-api-key", clientId)
        }
        if (!bearer.isNullOrBlank()) {
            rb.header("Authorization", "Bearer $bearer")
        }
        return runCatching {
            http.newCall(rb.build()).execute().use { resp ->
                resp.code to resp.body?.string().orEmpty()
            }
        }.getOrDefault(0 to "")
    }

    // ───────────────────────── TMDB 中文片名与海报并发补齐 ─────────────────────────

    private suspend fun fetchTmdbMeta(mediaType: String, tmdbId: Int): TmdbEnrichMeta? {
        if (tmdbSecret.isBlank() || tmdbId <= 0) return null
        val key = "trakt_tmdb_${mediaType}_$tmdbId"
        diskCache?.read<TmdbEnrichMeta>(key)?.let { return it }

        val path = "/3/$mediaType/$tmdbId?language=zh-CN"
        val ts = System.currentTimeMillis() / 1000L
        val sig = MirrorSigner.sign(tmdbSecret, ts, "GET", path, "")
        val req = Request.Builder()
            .url("${TmdbLogoClient.TMDB_MIRROR_BASE}$path")
            .get()
            .header("x-fntv-app", MirrorSigner.APP_ID)
            .header("x-fntv-ts", ts.toString())
            .header("x-fntv-sign", sig)
            .build()
        val obj = runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            }
        }.getOrNull() ?: return null

        val meta = TmdbEnrichMeta(
            title = obj.str("name") ?: obj.str("title").orEmpty(),
            originalTitle = obj.str("original_name") ?: obj.str("original_title").orEmpty(),
            overview = obj.str("overview").orEmpty(),
            posterUrl = obj.str("poster_path")?.let { "${TmdbLogoClient.TMDB_MIRROR_BASE}/img/t/p/w342$it" },
            backdropUrl = obj.str("backdrop_path")?.let { "${TmdbLogoClient.TMDB_MIRROR_BASE}/img/t/p/w780$it" },
            voteAverage = obj.double("vote_average") ?: 0.0,
        )
        diskCache?.write(key, meta)
        return meta
    }

    private suspend fun enrichDiscoverItems(items: List<DiscoverMediaItem>): List<DiscoverMediaItem> =
        coroutineScope {
            val sem = Semaphore(6)
            items.map { item ->
                async {
                    val meta = sem.withPermit { fetchTmdbMeta(item.mediaType, item.tmdbId) }
                    if (meta == null) item else item.copy(
                        title = meta.title.ifBlank { item.title },
                        originalTitle = meta.originalTitle.ifBlank { item.originalTitle },
                        overview = meta.overview.ifBlank { item.overview },
                        posterUrl = meta.posterUrl ?: item.posterUrl,
                        backdropUrl = meta.backdropUrl ?: item.backdropUrl,
                        voteAverage = if (meta.voteAverage > 0.1) meta.voteAverage else item.voteAverage,
                    )
                }
            }.awaitAll()
        }

    private suspend fun enrichCalendarItems(items: List<TraktCalendarItem>): List<TraktCalendarItem> =
        coroutineScope {
            val sem = Semaphore(6)
            val uniqueIds = items.map { it.tmdbId }.filter { it > 0 }.distinct()
            val metaMap = uniqueIds.map { id ->
                async { id to sem.withPermit { fetchTmdbMeta("tv", id) } }
            }.awaitAll().toMap()
            items.map { item ->
                val meta = metaMap[item.tmdbId]
                if (meta == null) item else item.copy(
                    title = meta.title.ifBlank { item.title },
                    originalTitle = meta.originalTitle.ifBlank { item.originalTitle },
                    posterUrl = meta.posterUrl ?: item.posterUrl,
                    backdropUrl = meta.backdropUrl ?: item.backdropUrl,
                )
            }
        }

    private suspend fun enrichWatchlistItems(items: List<TraktWatchlistItem>): List<TraktWatchlistItem> =
        coroutineScope {
            val sem = Semaphore(6)
            items.map { item ->
                async {
                    val meta = sem.withPermit { fetchTmdbMeta(item.mediaType, item.tmdbId) }
                    if (meta == null) item else item.copy(
                        title = meta.title.ifBlank { item.title },
                        posterUrl = meta.posterUrl ?: item.posterUrl,
                        backdropUrl = meta.backdropUrl ?: item.backdropUrl,
                    )
                }
            }.awaitAll()
        }

    private fun effectiveClientId(rec: TraktSessionRecord): String =
        rec.customClientId.ifBlank { BUILTIN_CLIENT_ID }

    private fun TraktSessionRecord.toPublicStatus(): TraktStatus = TraktStatus(
        connected = accessToken.isNotBlank(),
        username = username,
        userSlug = userSlug,
        clientSource = if (customClientId.isNotBlank()) "custom" else "builtin",
        customClientId = customClientId,
        expiresAtMs = expiresAtMs,
    )

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.double(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    companion object {
        const val BUILTIN_CLIENT_ID = "T6sdwAyHzJGBOZNMiyfrb_7sTy2bRCuXhQdl1YMA-wE"
        private const val TRAKT_API = "https://api.trakt.tv"
        private const val TRAKT_AUTH = "https://auth.trakt.tv"
        private val MIRROR_ENDPOINTS = listOf(
            "https://trakt.690075.xyz",
            "https://anibox-trakt-mirror.122983191.workers.dev",
        )
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
