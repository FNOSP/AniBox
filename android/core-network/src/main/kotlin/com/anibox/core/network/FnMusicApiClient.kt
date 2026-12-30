package com.anibox.core.network

import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicArtistRef
import com.anibox.core.model.MusicAudioSpec
import com.anibox.core.model.MusicFolderEntry
import com.anibox.core.model.MusicLyricLine
import com.anibox.core.model.MusicLyricsDocument
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicSession
import com.anibox.core.model.MusicSysConfig
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 飞牛音乐 `/music/api/v1/...` 协议客户端（基于实机抓包与 Web 前端契约对齐）：
 * - 鉴权：Cookie `music-token=<userToken>`（未登录/过期返回 HTTP 401 或 code=99999/120001）；
 * - 兼容内网自签证书与直连绕过系统代理；
 * - 宽松反序列化，规避官方接口字段类型混用（如 play-history/list 整型字段）。
 */
class FnMusicApiClient {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val http: OkHttpClient = buildInsecureDirectClient()
    private val apiHttp: OkHttpClient = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun buildAuthHeaders(token: String): Map<String, String> {
        val headers = linkedMapOf(
            "User-Agent" to USER_AGENT,
        )
        if (token.isNotBlank()) {
            headers["Cookie"] = "music-token=${urlEncode(token)}"
        }
        return headers
    }

    fun buildStreamUrl(server: String, trackGuid: String): String {
        val base = FnServerUrl.normalize(server)
        return "$base/music/api/v1/track/stream?guid=${urlEncode(trackGuid)}"
    }

    fun buildHlsUrl(server: String, trackGuid: String): String {
        val base = FnServerUrl.normalize(server)
        return "$base/music/api/v1/track/hls/${urlEncode(trackGuid)}/preset.m3u8"
    }

    fun buildCoverUrl(server: String, coverId: String, size: Int = 500): String {
        val trimmed = coverId.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        val base = FnServerUrl.normalize(server)
        if (base.isEmpty()) return ""
        return "$base/music/api/v1/static/cover?coverId=${urlEncode(trimmed)}&size=$size"
    }

    suspend fun fetchCoverBytes(
        server: String,
        token: String,
        coverIdOrUrl: String,
        size: Int = 500,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val rawTarget = buildCoverUrl(server, coverIdOrUrl, size)
        if (rawTarget.isBlank()) return@withContext null
        val isExternal = coverIdOrUrl.startsWith("http://") || coverIdOrUrl.startsWith("https://")
        // 网易云/QQ 外链图片优先走 HTTPS 并附带合规 Referer，防止防盗链返回 403/空字节
        val target = if (isExternal && rawTarget.startsWith("http://") &&
            (rawTarget.contains("music.126.net") || rawTarget.contains("y.qq.com") || rawTarget.contains("gtimg.cn"))
        ) {
            "https://" + rawTarget.removePrefix("http://")
        } else {
            rawTarget
        }
        val builder = Request.Builder()
            .url(target)
            .get()
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        if (!isExternal && token.isNotBlank()) {
            builder.header("Cookie", "music-token=${urlEncode(token)}")
        } else if (isExternal) {
            when {
                target.contains("music.126.net") -> builder.header("Referer", "https://music.163.com/")
                target.contains("y.qq.com") || target.contains("gtimg.cn") -> builder.header("Referer", "https://y.qq.com/")
                target.contains("kugou.com") -> builder.header("Referer", "https://www.kugou.com/")
                target.contains("kuwo.cn") -> builder.header("Referer", "https://www.kuwo.cn/")
            }
        }
        runCatching {
            http.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.bytes()?.takeIf { it.size >= 64 }
            }
        }.getOrNull()
    }

    suspend fun fetchSysConfig(rawServer: String): Result<MusicSysConfig> = withContext(Dispatchers.IO) {
        runCatching {
            val base = FnServerUrl.normalize(rawServer)
            require(base.isNotEmpty()) { "请输入服务器地址" }
            val initData = callJson(base, "/music/api/v1/initialization/state", "GET", "").getOrNull()
            val initialized = initData?.obj("data")?.bool("initialized") ?: true
            val cfgObj = callJson(base, "/music/api/v1/sys/config", "GET", "").getOrThrow()
            val data = cfgObj.obj("data") ?: cfgObj
            val oauth = data.obj("nasOAuth") ?: data.obj("nas_oauth")
            val caps = data.obj("capabilities")
            MusicSysConfig(
                initialized = initialized,
                serverName = data.str("serverName").ifBlank { data.str("server_name") },
                serverGuid = data.str("serverGUID").ifBlank { data.str("server_guid") },
                serverVersion = data.str("serverVersion").ifBlank { data.str("server_version") },
                oauthClientId = oauth?.str("clientId").orEmpty().ifBlank { oauth?.str("client_id").orEmpty() },
                folderViewSupported = caps?.bool("folderView") ?: true,
            )
        }
    }

    suspend fun loginPassword(
        rawServer: String,
        username: String,
        password: String,
        deviceId: String,
    ): Result<MusicSession> = withContext(Dispatchers.IO) {
        runCatching {
            val base = FnServerUrl.normalize(rawServer)
            require(base.isNotEmpty()) { "请输入飞牛服务器地址" }
            val safeUser = username.trim()
            require(safeUser.isNotEmpty()) { "请输入飞牛音乐账号" }
            require(password.isNotEmpty()) { "请输入密码" }
            val safeDeviceId = normalizeDeviceId(deviceId)
            val cfg = fetchSysConfig(base).getOrNull()
            val body = buildJsonObject {
                put("username", JsonPrimitive(safeUser))
                put("password", JsonPrimitive(hashPasswordForLogin(password)))
                put("deviceId", JsonPrimitive(safeDeviceId))
            }
            val callRes = callJsonDetailed(
                base = base,
                path = "/music/api/v1/user/password-login",
                method = "POST",
                token = "",
                body = body,
                authErrorMode = AuthErrorMode.PASSWORD_LOGIN,
            ).getOrThrow()
            parseLoginSession(
                base = callRes.finalBase,
                fallbackUser = safeUser,
                deviceId = safeDeviceId,
                serverName = cfg?.serverName.orEmpty(),
                res = callRes.json,
                cookieToken = callRes.cookieMusicToken,
            )
        }
    }

    suspend fun loginOAuthCode(
        rawServer: String,
        code: String,
        deviceId: String,
    ): Result<MusicSession> = withContext(Dispatchers.IO) {
        runCatching {
            val base = FnServerUrl.normalize(rawServer)
            require(base.isNotEmpty()) { "请输入飞牛服务器地址" }
            val safeDeviceId = normalizeDeviceId(deviceId)
            val cfg = fetchSysConfig(base).getOrNull()
            val body = buildJsonObject {
                put("code", JsonPrimitive(code))
                put("deviceId", JsonPrimitive(safeDeviceId))
            }
            val callRes = callJsonDetailed(
                base = base,
                path = "/music/api/v1/user/auth-login",
                method = "POST",
                token = "",
                body = body,
                authErrorMode = AuthErrorMode.OAUTH_LOGIN,
            ).getOrThrow()
            parseLoginSession(
                base = callRes.finalBase,
                fallbackUser = "",
                deviceId = safeDeviceId,
                serverName = cfg?.serverName.orEmpty(),
                res = callRes.json,
                cookieToken = callRes.cookieMusicToken,
            )
        }
    }

    suspend fun fetchMe(session: MusicSession): Result<MusicSession> = withContext(Dispatchers.IO) {
        runCatching {
            val res = callJson(session.normalizedServer, "/music/api/v1/user/me", "GET", session.musicToken).getOrThrow()
            val data = res.obj("data") ?: res
            val userObj = data.obj("user") ?: data
            session.copy(
                username = userObj.str("username").ifBlank { userObj.str("name").ifBlank { session.username } },
                userGuid = userObj.str("guid").ifBlank { session.userGuid },
                isAdmin = userObj.bool("isAdmin") ?: session.isAdmin,
            )
        }
    }

    suspend fun fetchTracks(
        session: MusicSession,
        page: Int = 1,
        size: Int = 60,
        sort: String? = null,
    ): Result<Pair<List<MusicTrack>, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = linkedMapOf("page" to page.toString(), "size" to size.toString())
            if (!sort.isNullOrBlank()) q["sort"] = sort
            val firstTry = callJson(session.normalizedServer, "/music/api/v1/track/list", "GET", session.musicToken, q)
            val res = if (firstTry.isSuccess || sort.isNullOrBlank()) {
                firstTry.getOrThrow()
            } else {
                callJson(
                    session.normalizedServer,
                    "/music/api/v1/track/list",
                    "GET",
                    session.musicToken,
                    linkedMapOf("page" to page.toString(), "size" to size.toString()),
                ).getOrThrow()
            }
            parseTrackListEnvelope(session.normalizedServer, res)
        }
    }

    suspend fun fetchPlayHistory(
        session: MusicSession,
        page: Int = 1,
        size: Int = 30,
    ): Result<List<MusicTrack>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = linkedMapOf("page" to page.toString(), "size" to size.toString())
            val res = callJson(session.normalizedServer, "/music/api/v1/play-history/list", "GET", session.musicToken, q).getOrThrow()
            val data = res.obj("data") ?: res
            val arr = data.arr("list") ?: data.arr("tracks") ?: JsonArray(emptyList())
            arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val trackObj = obj.obj("track") ?: obj.obj("file") ?: obj
                parseTrack(session.normalizedServer, trackObj)
            }
        }
    }

    suspend fun fetchFavoriteTracks(
        session: MusicSession,
        page: Int = 1,
        size: Int = 100,
    ): Result<Pair<List<MusicTrack>, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = linkedMapOf("page" to page.toString(), "size" to size.toString())
            val res = callJson(session.normalizedServer, "/music/api/v1/favorite-track/list", "GET", session.musicToken, q).getOrThrow()
            val (list, total) = parseTrackListEnvelope(session.normalizedServer, res)
            list.map { it.copy(isFavorite = true) } to total
        }
    }

    suspend fun setTrackFavorite(
        session: MusicSession,
        trackGuid: String,
        favorite: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val path = if (favorite) "/music/api/v1/favorite-track/create" else "/music/api/v1/favorite-track/delete"
            val body = buildJsonObject {
                put("trackGUID", JsonPrimitive(trackGuid))
                put("guid", JsonPrimitive(trackGuid))
            }
            callJson(session.normalizedServer, path, "POST", session.musicToken, body = body).getOrThrow()
            Unit
        }
    }

    suspend fun fetchAlbums(
        session: MusicSession,
        page: Int = 1,
        size: Int = 50,
        sort: String? = null,
    ): Result<Pair<List<MusicAlbum>, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = linkedMapOf("page" to page.toString(), "size" to size.toString())
            if (!sort.isNullOrBlank()) q["sort"] = sort
            val firstTry = callJson(session.normalizedServer, "/music/api/v1/album/list", "GET", session.musicToken, q)
            val res = if (firstTry.isSuccess || sort.isNullOrBlank()) {
                firstTry.getOrThrow()
            } else {
                callJson(
                    session.normalizedServer,
                    "/music/api/v1/album/list",
                    "GET",
                    session.musicToken,
                    linkedMapOf("page" to page.toString(), "size" to size.toString()),
                ).getOrThrow()
            }
            val data = res.obj("data") ?: res
            val arr = data.arr("list") ?: JsonArray(emptyList())
            val list = arr.mapNotNull { (it as? JsonObject)?.let { o -> parseAlbum(session.normalizedServer, o) } }
            val total = data.int("total").takeIf { it > 0 } ?: list.size
            list to total
        }
    }

    suspend fun fetchAlbumTracks(
        session: MusicSession,
        albumGuid: String,
        page: Int = 1,
        size: Int = 200,
    ): Result<Pair<MusicAlbum?, List<MusicTrack>>> = withContext(Dispatchers.IO) {
        runCatching {
            val detailRes = callJson(
                session.normalizedServer,
                "/music/api/v1/album/detail",
                "GET",
                session.musicToken,
                mapOf("guid" to albumGuid),
            ).getOrNull()
            val detailData = detailRes?.obj("data")
            val albumObj = detailData?.obj("album") ?: detailData
            val album = albumObj?.let { parseAlbum(session.normalizedServer, it) }

            val tracksRes = callJson(
                session.normalizedServer,
                "/music/api/v1/track/album-detail/list",
                "GET",
                session.musicToken,
                mapOf("albumGUID" to albumGuid, "page" to page.toString(), "size" to size.toString()),
            ).getOrThrow()
            val (tracks, _) = parseTrackListEnvelope(session.normalizedServer, tracksRes)
            album to tracks
        }
    }

    suspend fun fetchArtists(
        session: MusicSession,
        page: Int = 1,
        size: Int = 60,
    ): Result<Pair<List<MusicArtist>, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = linkedMapOf("page" to page.toString(), "size" to size.toString())
            val res = callJson(session.normalizedServer, "/music/api/v1/artist/list", "GET", session.musicToken, q).getOrThrow()
            val data = res.obj("data") ?: res
            val arr = data.arr("list") ?: JsonArray(emptyList())
            val list = arr.mapNotNull { (it as? JsonObject)?.let { o -> parseArtist(session.normalizedServer, o) } }
            val total = data.int("total").takeIf { it > 0 } ?: list.size
            list to total
        }
    }

    suspend fun fetchArtistDetail(
        session: MusicSession,
        artistGuid: String,
    ): Result<Triple<MusicArtist?, List<MusicAlbum>, List<MusicTrack>>> = withContext(Dispatchers.IO) {
        runCatching {
            val dRes = callJson(
                session.normalizedServer,
                "/music/api/v1/artist/detail",
                "GET",
                session.musicToken,
                mapOf("guid" to artistGuid),
            ).getOrNull()
            val dObj = dRes?.obj("data")?.let { it.obj("artist") ?: it }
            val artist = dObj?.let { parseArtist(session.normalizedServer, it) }

            val aRes = callJson(
                session.normalizedServer,
                "/music/api/v1/album/artist-detail/list",
                "GET",
                session.musicToken,
                mapOf("artistGUID" to artistGuid, "page" to "1", "size" to "50"),
            ).getOrNull()
            val albums = aRes?.obj("data")?.arr("list")
                ?.mapNotNull { (it as? JsonObject)?.let { o -> parseAlbum(session.normalizedServer, o) } }
                .orEmpty()

            val tRes = callJson(
                session.normalizedServer,
                "/music/api/v1/track/artist-detail/list",
                "GET",
                session.musicToken,
                mapOf("artistGUID" to artistGuid, "page" to "1", "size" to "100"),
            ).getOrThrow()
            val (tracks, _) = parseTrackListEnvelope(session.normalizedServer, tRes)
            Triple(artist, albums, tracks)
        }
    }

    suspend fun fetchPlaylists(session: MusicSession): Result<List<MusicPlaylist>> = withContext(Dispatchers.IO) {
        runCatching {
            val res = callJson(session.normalizedServer, "/music/api/v1/playlist/list", "GET", session.musicToken).getOrThrow()
            val data = res.obj("data") ?: res
            val arr = data.arr("list") ?: JsonArray(emptyList())
            arr.mapNotNull { (it as? JsonObject)?.let { o -> parsePlaylist(session.normalizedServer, o) } }
        }
    }

    suspend fun fetchPlaylistTracks(
        session: MusicSession,
        playlistGuid: String,
    ): Result<Pair<MusicPlaylist?, List<MusicTrack>>> = withContext(Dispatchers.IO) {
        runCatching {
            val dRes = callJson(
                session.normalizedServer,
                "/music/api/v1/playlist/detail",
                "GET",
                session.musicToken,
                mapOf("guid" to playlistGuid),
            ).getOrNull()
            val pl = dRes?.obj("data")?.let { parsePlaylist(session.normalizedServer, it) }

            val tRes = callJson(
                session.normalizedServer,
                "/music/api/v1/track/playlist-detail/list",
                "GET",
                session.musicToken,
                mapOf("playlistGUID" to playlistGuid, "page" to "1", "size" to "200"),
            ).getOrThrow()
            val (tracks, _) = parseTrackListEnvelope(session.normalizedServer, tRes)
            pl to tracks
        }
    }

    suspend fun fetchFolderView(
        session: MusicSession,
        parentPath: String = "",
    ): Result<List<MusicFolderEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = if (parentPath.isBlank()) mapOf("parentPath" to "/") else mapOf("parentPath" to parentPath)
            val apiRes = callJson(session.normalizedServer, "/music/api/v1/folder-view/list", "GET", session.musicToken, q)
            if (apiRes.isSuccess) {
                val res = apiRes.getOrThrow()
                val data = res.obj("data") ?: res
                val folderNode = data.obj("folder") ?: data
                val out = mutableListOf<MusicFolderEntry>()
                val folders = folderNode.arr("folders") ?: folderNode.arr("dirs") ?: JsonArray(emptyList())
                folders.forEach { el ->
                    val o = el as? JsonObject ?: return@forEach
                    val p = o.str("path").ifBlank { o.str("folderPath") }
                    val n = o.str("name").ifBlank { p.substringAfterLast('/') }
                    if (n.isNotBlank()) {
                        out += MusicFolderEntry(
                            name = n,
                            path = p,
                            isDir = true,
                            trackCount = o.int("itemCount").takeIf { it > 0 } ?: o.int("trackCount"),
                        )
                    }
                }
                val tracks = folderNode.arr("tracks") ?: folderNode.arr("list") ?: JsonArray(emptyList())
                tracks.forEach { el ->
                    val o = el as? JsonObject ?: return@forEach
                    if (o.bool("isDir") == true || o.str("type").equals("folder", true)) {
                        val p = o.str("path")
                        val n = o.str("name").ifBlank { p.substringAfterLast('/') }
                        if (n.isNotBlank()) {
                            out += MusicFolderEntry(
                                name = n,
                                path = p,
                                isDir = true,
                                trackCount = o.int("itemCount").takeIf { it > 0 } ?: o.int("trackCount"),
                            )
                        }
                    } else {
                        val t = parseTrack(session.normalizedServer, o.obj("track") ?: o)
                        if (t != null) {
                            out += MusicFolderEntry(
                                name = t.displayTitle,
                                path = t.audioSpec.path,
                                isDir = false,
                                track = t,
                            )
                        }
                    }
                }
                return@runCatching out
            }
            // 飞牛部分版本根路径传空或 `/` 报 invalid arguments，使用全部歌曲路径动态聚合虚拟目录树作为无缝兜底
            val (allTracks, _) = fetchTracks(session, page = 1, size = 300).getOrDefault(emptyList<MusicTrack>() to 0)
            buildVirtualFolderEntries(allTracks, parentPath)
        }
    }

    private fun buildVirtualFolderEntries(
        tracks: List<MusicTrack>,
        parentPath: String,
    ): List<MusicFolderEntry> {
        val localTracks = tracks.filter {
            val p = it.audioSpec.path.trim()
            p.isNotEmpty() && !p.startsWith("online/", ignoreCase = true)
        }
        if (parentPath.isBlank()) {
            val byDir = linkedMapOf<String, MutableList<MusicTrack>>()
            localTracks.forEach { t ->
                val dir = t.audioSpec.path.substringBeforeLast('/', "").ifBlank { "/" }
                byDir.getOrPut(dir) { mutableListOf() }.add(t)
            }
            return byDir.entries.sortedByDescending { it.value.size }.map { (dir, list) ->
                MusicFolderEntry(
                    name = dir.substringAfterLast('/').ifBlank { dir },
                    path = dir,
                    isDir = true,
                    trackCount = list.size,
                )
            }
        }
        return localTracks
            .filter { it.audioSpec.path.substringBeforeLast('/', "") == parentPath }
            .map { t ->
                MusicFolderEntry(
                    name = t.displayTitle,
                    path = t.audioSpec.path,
                    isDir = false,
                    track = t,
                )
            }
    }

    suspend fun roamStart(session: MusicSession): Result<Pair<MusicTrack?, MusicTrack?>> = withContext(Dispatchers.IO) {
        runCatching {
            val res = callJson(
                session.normalizedServer,
                "/music/api/v1/track/roam-start",
                "GET",
                session.musicToken,
                mapOf("deviceId" to session.deviceId.ifBlank { "anibox-mobile" }),
            ).getOrThrow()
            val data = res.obj("data") ?: res
            val cur = parseRoamSlot(session.normalizedServer, data.obj("current"))
            val next = parseRoamSlot(session.normalizedServer, data.obj("next"))
            cur to next
        }
    }

    suspend fun roamNext(session: MusicSession, relativeRoamId: String): Result<Pair<MusicTrack?, MusicTrack?>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = callJson(
                    session.normalizedServer,
                    "/music/api/v1/track/roam-next",
                    "GET",
                    session.musicToken,
                    mapOf(
                        "deviceId" to session.deviceId.ifBlank { "anibox-mobile" },
                        "relativeRoamId" to relativeRoamId,
                    ),
                ).getOrThrow()
                val data = res.obj("data") ?: res
                parseRoamSlot(session.normalizedServer, data.obj("current")) to
                    parseRoamSlot(session.normalizedServer, data.obj("next"))
            }
        }

    suspend fun searchAll(
        session: MusicSession,
        query: String,
    ): Result<Triple<List<MusicTrack>, List<MusicAlbum>, Pair<List<MusicArtist>, List<MusicPlaylist>>>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val q = query.trim()
                if (q.isEmpty()) {
                    return@runCatching Triple(emptyList(), emptyList(), emptyList<MusicArtist>() to emptyList())
                }
                val tRes = callJson(session.normalizedServer, "/music/api/v1/search/track", "GET", session.musicToken, mapOf("q" to q)).getOrNull()
                val aRes = callJson(session.normalizedServer, "/music/api/v1/search/album", "GET", session.musicToken, mapOf("q" to q, "page" to "1", "size" to "20")).getOrNull()
                val arRes = callJson(session.normalizedServer, "/music/api/v1/search/artist", "GET", session.musicToken, mapOf("q" to q, "page" to "1", "size" to "20")).getOrNull()
                val plRes = callJson(session.normalizedServer, "/music/api/v1/search/playlist", "GET", session.musicToken, mapOf("q" to q)).getOrNull()

                val tracks = tRes?.let { parseTrackListEnvelope(session.normalizedServer, it).first }.orEmpty()
                val albums = aRes?.obj("data")?.arr("list")?.mapNotNull { (it as? JsonObject)?.let { o -> parseAlbum(session.normalizedServer, o) } }.orEmpty()
                val artists = arRes?.obj("data")?.arr("list")?.mapNotNull { (it as? JsonObject)?.let { o -> parseArtist(session.normalizedServer, o) } }.orEmpty()
                val playlists = plRes?.obj("data")?.arr("list")?.mapNotNull { (it as? JsonObject)?.let { o -> parsePlaylist(session.normalizedServer, o) } }.orEmpty()
                Triple(tracks, albums, artists to playlists)
            }
        }

    suspend fun fetchLyrics(session: MusicSession, trackGuid: String): Result<MusicLyricsDocument> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = callJson(
                    session.normalizedServer,
                    "/music/api/v1/lyric/list",
                    "GET",
                    session.musicToken,
                    mapOf("trackGUID" to trackGuid),
                ).getOrThrow()
                val data = res.obj("data") ?: res
                val preferred = data.str("preferred")
                val list = data.arr("list") ?: JsonArray(emptyList())
                val items = list.mapNotNull { it as? JsonObject }
                val picked = items.firstOrNull { it.str("guid") == preferred && preferred.isNotBlank() }
                    ?: items.firstOrNull { it.str("content").isNotBlank() || it.str("lyric").isNotBlank() }
                if (picked == null) {
                    MusicLyricsDocument()
                } else {
                    val raw = picked.str("content").ifBlank { picked.str("lyric") }
                    val tRaw = picked.str("translation").ifBlank { picked.str("tlyric") }
                    val offsetMs = picked.long("offset")
                    parseLrcDocument(raw, tRaw, offsetMs, picked.str("source"))
                }
            }
        }

    suspend fun reportTrackPlay(session: MusicSession, trackGuid: String) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject {
                put("trackGUID", JsonPrimitive(trackGuid))
                put("guid", JsonPrimitive(trackGuid))
            }
            val ev = buildJsonObject {
                put("eventType", JsonPrimitive("track_play"))
                put("occurredAt", JsonPrimitive(System.currentTimeMillis()))
                put("payload", payload)
            }
            val body = buildJsonObject {
                put("events", JsonArray(listOf(ev)))
            }
            callJson(session.normalizedServer, "/music/api/v1/event/report", "POST", session.musicToken, body = body)
        }
    }

    // ───────────────────────── HTTP 核心与解析器 ─────────────────────────

    internal enum class AuthErrorMode {
        SESSION,
        PASSWORD_LOGIN,
        OAUTH_LOGIN,
    }

    private data class JsonCallResponse(
        val json: JsonObject,
        val finalBase: String,
        val cookieMusicToken: String,
    )

    private fun callJson(
        base: String,
        path: String,
        method: String,
        token: String,
        query: Map<String, String> = emptyMap(),
        body: JsonObject? = null,
        authErrorMode: AuthErrorMode = AuthErrorMode.SESSION,
    ): Result<JsonObject> = callJsonDetailed(
        base = base,
        path = path,
        method = method,
        token = token,
        query = query,
        body = body,
        authErrorMode = authErrorMode,
    ).map { it.json }

    private fun callJsonDetailed(
        base: String,
        path: String,
        method: String,
        token: String,
        query: Map<String, String> = emptyMap(),
        body: JsonObject? = null,
        authErrorMode: AuthErrorMode = AuthErrorMode.SESSION,
    ): Result<JsonCallResponse> = runCatching {
        var currentBase = FnServerUrl.normalize(base)
        var currentPath = path
        val upperMethod = method.uppercase()
        val jsonStr = if (upperMethod == "POST") body?.toString() ?: "{}" else ""

        repeat(4) { hop ->
            val url = buildString {
                append(currentBase.trimEnd('/'))
                append(currentPath)
                if (query.isNotEmpty() && !currentPath.contains('?')) {
                    append('?')
                    append(query.entries.joinToString("&") { (k, v) -> "${urlEncode(k)}=${urlEncode(v)}" })
                }
            }
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
            if (token.isNotBlank()) {
                builder.header("Cookie", "music-token=${urlEncode(token)}")
            }
            if (upperMethod == "POST") {
                builder.post(jsonStr.toRequestBody(jsonMediaType))
            } else {
                builder.get()
            }
            apiHttp.newCall(builder.build()).execute().use { resp ->
                if (resp.code in listOf(301, 302, 307, 308) && hop < 3) {
                    val loc = resp.header("Location").orEmpty()
                    if (loc.isNotBlank()) {
                        val (nextBase, nextPath) = FnServerUrl.splitRedirect(currentBase, loc)
                        currentBase = nextBase
                        currentPath = nextPath
                        return@repeat
                    }
                }
                val cookieToken = extractMusicTokenFromCookies(resp.headers("Set-Cookie"))
                val raw = resp.body?.string().orEmpty().trim()
                if (resp.code == 401) {
                    error(mapAuthFailureMessage(code = 120001, rawMsg = "", mode = authErrorMode))
                }
                if (raw.isEmpty()) {
                    if (resp.isSuccessful) {
                        return@runCatching JsonCallResponse(JsonObject(emptyMap()), currentBase, cookieToken)
                    }
                    error("HTTP ${resp.code}")
                }
                val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrElse {
                    error("HTTP ${resp.code}: 响应非 JSON")
                }
                val code = parsed.int("code")
                if (code != 0 && code != 200) {
                    error(mapAuthFailureMessage(code = code, rawMsg = parsed.str("msg"), mode = authErrorMode))
                }
                return@runCatching JsonCallResponse(parsed, currentBase, cookieToken)
            }
        }
        error("请求重定向次数过多")
    }

    private fun parseLoginSession(
        base: String,
        fallbackUser: String,
        deviceId: String,
        serverName: String,
        res: JsonObject,
        cookieToken: String = "",
    ): MusicSession {
        val data = res.obj("data") ?: res
        val token = data.str("userToken")
            .ifBlank { data.str("token") }
            .ifBlank { cookieToken }
        require(token.isNotBlank()) { "登录成功但响应缺少 userToken" }
        val user = data.obj("user")
        val uname = user?.str("username").orEmpty()
            .ifBlank { user?.str("name").orEmpty() }
            .ifBlank { fallbackUser }
        return MusicSession(
            server = base,
            username = uname,
            musicToken = token,
            serverName = serverName,
            deviceId = deviceId,
            userGuid = user?.str("guid").orEmpty(),
            isAdmin = user?.bool("isAdmin") ?: false,
        )
    }

    private fun parseRoamSlot(server: String, slot: JsonObject?): MusicTrack? {
        if (slot == null) return null
        val roamId = slot.str("roamId")
        val fileObj = slot.obj("file") ?: slot.obj("track") ?: slot
        return parseTrack(server, fileObj)?.copy(roamId = roamId)
    }

    private fun parseTrackListEnvelope(server: String, res: JsonObject): Pair<List<MusicTrack>, Int> {
        val data = res.obj("data") ?: res
        val arr = data.arr("list") ?: data.arr("tracks") ?: JsonArray(emptyList())
        val list = arr.mapNotNull { (it as? JsonObject)?.let { o -> parseTrack(server, o.obj("track") ?: o) } }
        val total = data.int("total").takeIf { it > 0 } ?: list.size
        return list to total
    }

    private fun parseArtistsArray(arr: JsonArray?): List<MusicArtistRef> =
        arr?.mapNotNull { el ->
            when (el) {
                is JsonObject -> {
                    val name = el.str("name").ifBlank { el.str("artistName") }
                    if (name.isBlank()) null else MusicArtistRef(
                        guid = el.str("guid").ifBlank { el.str("id") },
                        name = name,
                        coverId = el.str("coverId"),
                    )
                }
                is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf(String::isNotBlank)?.let { MusicArtistRef(name = it) }
                else -> null
            }
        }.orEmpty()

    private fun parseTrack(server: String, o: JsonObject): MusicTrack? {
        val guid = o.str("guid").ifBlank { o.str("id") }
        if (guid.isBlank()) return null
        val albumObj = o.obj("album")
        val specObj = o.obj("audioSpec")

        // 1. 优先读取 track.artists，为空时回退 album.artists 与顶层 artist/artistName
        var artists = parseArtistsArray(o.arr("artists"))
        if (artists.isEmpty()) {
            artists = parseArtistsArray(albumObj?.arr("artists"))
        }
        var artistText = artists.joinToString(" / ") { it.name }
            .ifBlank { o.str("artist").ifBlank { o.str("artistName") } }

        // 2. 读取标题；若为空则仅从本地真实文件名提取（绝不把 online/.../online:...mp3 占位路径当歌名）
        val rawPath = specObj?.str("path").orEmpty().ifBlank { o.str("path") }
        val isOnlinePlaceholderPath = rawPath.startsWith("online/", ignoreCase = true) ||
            rawPath.contains("online:", ignoreCase = true)
        val localFileStem = if (!isOnlinePlaceholderPath && rawPath.isNotBlank()) {
            rawPath.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.').trim()
        } else {
            ""
        }
        var rawTitle = o.str("title")
            .ifBlank { o.str("name") }
            .ifBlank { o.str("filename").takeUnless { it.startsWith("online:", ignoreCase = true) }.orEmpty() }
            .ifBlank { localFileStem }
            .trim()

        // 3. 若歌手缺失且标题/文件名呈「歌手 - 歌名」格式（如 "周杰伦 - 七里香 (DJ Bo版)"），自动拆分出歌手与干净歌名
        if (artistText.isBlank() && rawTitle.isNotBlank()) {
            val sep = listOf(" - ", " – ", " — ").firstOrNull { rawTitle.contains(it) }
            if (sep != null) {
                val left = rawTitle.substringBefore(sep).trim()
                val right = rawTitle.substringAfter(sep).trim()
                if (left.isNotBlank() && right.isNotBlank() && !left.equals("unknown", ignoreCase = true)) {
                    artistText = left
                    rawTitle = right
                    if (artists.isEmpty()) {
                        artists = listOf(MusicArtistRef(name = left))
                    }
                }
            }
        }

        val rawCoverId = o.str("coverId").ifBlank { albumObj?.str("coverId").orEmpty() }
        val durationRaw = o.long("duration").takeIf { it > 0 } ?: specObj?.long("duration") ?: 0L
        val durationMs = if (durationRaw in 1..10_000L) durationRaw * 1000L else durationRaw
        val startSec = o.double("cueStartTime") ?: o.double("startTime") ?: 0.0
        val endSec = o.double("cueEndTime") ?: o.double("endTime") ?: 0.0
        return MusicTrack(
            guid = guid,
            title = rawTitle,
            artist = artistText,
            artists = artists,
            album = albumObj?.str("name").orEmpty().ifBlank { o.str("albumName") },
            albumGuid = albumObj?.str("guid").orEmpty().ifBlank { o.str("albumGUID") },
            coverId = rawCoverId,
            coverUrl = buildCoverUrl(server, rawCoverId, 500),
            durationMs = durationMs,
            trackNo = o.int("trackNo"),
            discNo = o.int("discNo"),
            year = albumObj?.str("originalReleaseYear").orEmpty().ifBlank { o.str("year") },
            isFavorite = o.bool("isFavorite") ?: false,
            isCue = o.bool("isCue") ?: false,
            cueStartMs = (startSec * 1000.0).toLong().coerceAtLeast(0L),
            cueEndMs = (endSec * 1000.0).toLong().coerceAtLeast(0L),
            audioSpec = MusicAudioSpec(
                format = specObj?.str("format").orEmpty().ifBlank { o.str("format") },
                codec = specObj?.str("codec").orEmpty(),
                bitrate = specObj?.int("bitrate") ?: 0,
                sampleRate = specObj?.int("sampleRate") ?: 0,
                bitDepth = specObj?.int("bitDepth") ?: 0,
                channels = specObj?.int("channels") ?: 0,
                sizeBytes = specObj?.long("size") ?: 0L,
                path = rawPath,
            ),
            source = MusicTrackSource.FN_NAS,
        )
    }

    private fun parseAlbum(server: String, o: JsonObject): MusicAlbum? {
        val guid = o.str("guid").ifBlank { o.str("id") }
        if (guid.isBlank()) return null
        val artists = o.arr("artists")?.mapNotNull { el ->
            (el as? JsonObject)?.let { ao ->
                val n = ao.str("name")
                if (n.isBlank()) null else MusicArtistRef(guid = ao.str("guid"), name = n, coverId = ao.str("coverId"))
            }
        }.orEmpty()
        val coverId = o.str("coverId")
        return MusicAlbum(
            guid = guid,
            name = o.str("name").ifBlank { o.str("title").ifBlank { "未知专辑" } },
            artist = artists.joinToString(" / ") { it.name }.ifBlank { o.str("artist") },
            artists = artists,
            coverId = coverId,
            coverUrl = buildCoverUrl(server, coverId, 500),
            trackCount = o.int("trackCount"),
            year = o.str("originalReleaseYear").ifBlank { o.str("year") },
        )
    }

    private fun parseArtist(server: String, o: JsonObject): MusicArtist? {
        val guid = o.str("guid").ifBlank { o.str("id") }
        if (guid.isBlank()) return null
        val coverId = o.str("coverId")
        return MusicArtist(
            guid = guid,
            name = o.str("name").ifBlank { "未知艺术家" },
            coverId = coverId,
            coverUrl = buildCoverUrl(server, coverId, 400),
            albumCount = o.int("albumCount"),
            trackCount = o.int("trackCount"),
        )
    }

    private fun parsePlaylist(server: String, o: JsonObject): MusicPlaylist? {
        val guid = o.str("guid").ifBlank { o.str("id") }
        if (guid.isBlank()) return null
        val coverId = o.str("coverId")
        return MusicPlaylist(
            guid = guid,
            name = o.str("name").ifBlank { o.str("title").ifBlank { "未命名歌单" } },
            coverId = coverId,
            coverUrl = buildCoverUrl(server, coverId, 500),
            trackCount = o.int("trackCount"),
            description = o.str("description"),
        )
    }

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android) AniBoxMusic/1.0"

        private val LRC_TAG_REGEX = Regex("""(?:\[|［)(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?(?:\]|］)""")
        private val LRC_OFFSET_REGEX = Regex("""(?:\[|［)offset\s*:\s*(-?\d+)(?:\]|］)""", RegexOption.IGNORE_CASE)

        fun parseLrcDocument(
            raw: String,
            translationRaw: String = "",
            explicitOffsetMs: Long = 0L,
            source: String = "",
        ): MusicLyricsDocument {
            if (raw.isBlank()) return MusicLyricsDocument()
            val headerOffset = LRC_OFFSET_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            val totalOffset = explicitOffsetMs + headerOffset
            val mainLines = extractTimedLines(raw, totalOffset)
            if (mainLines.isEmpty()) {
                return MusicLyricsDocument(
                    synced = false,
                    plainText = raw.trim(),
                    offsetMs = totalOffset,
                    source = source,
                )
            }
            val transMap = extractTimedLines(translationRaw, totalOffset).associateBy { it.first }
            val merged = mainLines.sortedBy { it.first }.map { (ts, txt) ->
                val tr = transMap[ts]?.second
                    ?: transMap.entries.minByOrNull { kotlin.math.abs(it.key - ts) }
                        ?.takeIf { kotlin.math.abs(it.key - ts) <= 350L }?.value?.second
                    ?: ""
                MusicLyricLine(timeMs = ts, text = txt, translation = tr)
            }
            return MusicLyricsDocument(
                synced = true,
                lines = merged,
                offsetMs = totalOffset,
                source = source,
            )
        }

        private fun extractTimedLines(raw: String, offsetMs: Long): List<Pair<Long, String>> {
            if (raw.isBlank()) return emptyList()
            val out = mutableListOf<Pair<Long, String>>()
            raw.lineSequence().forEach { line ->
                val matches = LRC_TAG_REGEX.findAll(line).toList()
                if (matches.isEmpty()) return@forEach
                val text = LRC_TAG_REGEX.replace(line, "").trim()
                if (text.isEmpty()) return@forEach
                matches.forEach { m ->
                    val min = m.groupValues[1].toLongOrNull() ?: 0L
                    val sec = m.groupValues[2].toLongOrNull() ?: 0L
                    val fracStr = m.groupValues.getOrNull(3).orEmpty()
                    val ms = when (fracStr.length) {
                        0 -> 0L
                        1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                        2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                        else -> fracStr.take(3).toLongOrNull() ?: 0L
                    }
                    val ts = (min * 60_000L + sec * 1000L + ms + offsetMs).coerceAtLeast(0L)
                    out += ts to text
                }
            }
            return out
        }

        private fun urlEncode(v: String): String = URLEncoder.encode(v, "UTF-8").replace("+", "%20")

        /**
         * 飞牛音乐 `/music/api/v1/user/password-login` 密码哈希规范（对齐官方 Web/App 前端 `sha256(password)`）：
         * 原样按 UTF-8 做 SHA-256 并输出 64 位小写十六进制字符串（密码不做 trim）。
         */
        internal fun hashPasswordForLogin(rawPassword: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(rawPassword.toByteArray(Charsets.UTF_8))
            return buildString(digest.size * 2) {
                for (b in digest) {
                    val v = b.toInt() and 0xFF
                    append("0123456789abcdef"[v ushr 4])
                    append("0123456789abcdef"[v and 0x0F])
                }
            }
        }

        internal fun normalizeDeviceId(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.length in 16..64) return trimmed
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return buildString(32) {
                for (b in bytes) {
                    val v = b.toInt() and 0xFF
                    append("0123456789abcdef"[v ushr 4])
                    append("0123456789abcdef"[v and 0x0F])
                }
            }
        }

        internal fun extractMusicTokenFromCookies(setCookieHeaders: List<String>): String {
            for (header in setCookieHeaders) {
                val part = header.substringBefore(';').trim()
                if (part.startsWith("music-token=")) {
                    val encoded = part.removePrefix("music-token=").trim()
                    if (encoded.isNotEmpty()) {
                        return runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
                    }
                }
            }
            return ""
        }

        internal fun mapAuthFailureMessage(
            code: Int,
            rawMsg: String,
            mode: AuthErrorMode,
        ): String = when (code) {
            120001 -> when (mode) {
                AuthErrorMode.PASSWORD_LOGIN ->
                    "用户名或密码错误（若未设置飞牛音乐独立密码，请使用一键授权登录）"
                AuthErrorMode.OAUTH_LOGIN ->
                    "飞牛 NAS 授权已失效或无效，请重新一键授权"
                AuthErrorMode.SESSION ->
                    "飞牛音乐登录已过期，请重新登录"
            }
            99999 -> when (mode) {
                AuthErrorMode.SESSION -> "飞牛音乐登录已过期，请重新登录"
                else -> rawMsg.ifBlank { "鉴权失败，请重试" }
            }
            120002 -> "该飞牛音乐账号已被禁用"
            120005 -> "用户名格式不正确"
            120006 -> "请输入密码"
            110002 -> "飞牛音乐尚未初始化，请先在网页端完成初始化"
            100002 -> "请求参数不完整或格式不正确"
            else -> rawMsg.ifBlank { "请求失败 (code=$code)" }
        }

        private fun buildInsecureDirectClient(): OkHttpClient {
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslCtx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
            }
            return OkHttpClient.Builder()
                .sslSocketFactory(sslCtx.socketFactory, trustAll)
                .hostnameVerifier { _, _ -> true }
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.str(key: String): String {
    val el: JsonElement = this[key] ?: return ""
    val prim = el as? JsonPrimitive ?: return ""
    return prim.contentOrNull?.takeUnless { it == "null" }?.trim().orEmpty()
}
private fun JsonObject.int(key: String): Int {
    val prim = this[key] as? JsonPrimitive ?: return 0
    return prim.intOrNull ?: prim.longOrNull?.toInt() ?: prim.contentOrNull?.toIntOrNull() ?: 0
}
private fun JsonObject.long(key: String): Long {
    val prim = this[key] as? JsonPrimitive ?: return 0L
    return prim.longOrNull ?: prim.doubleOrNull?.toLong() ?: prim.contentOrNull?.toLongOrNull() ?: 0L
}
private fun JsonObject.double(key: String): Double? {
    val prim = this[key] as? JsonPrimitive ?: return null
    return prim.doubleOrNull ?: prim.contentOrNull?.toDoubleOrNull()
}
private fun JsonObject.bool(key: String): Boolean? {
    val prim = this[key] as? JsonPrimitive ?: return null
    return prim.booleanOrNull ?: prim.contentOrNull?.let {
        when (it.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }
}
