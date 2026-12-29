package com.anibox.mobile.music.data

import android.content.Context
import com.anibox.core.model.MusicArtistRef
import com.anibox.core.model.MusicAudioSpec
import com.anibox.core.model.MusicLyricsDocument
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.core.network.FnMusicApiClient
import com.anibox.mobile.ui.profile.NasServiceConfig
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class MusicOnlineStatus(
    val ready: Boolean = false,
    val paired: Boolean = false,
    val enabledInApp: Boolean = true,
    val endpointUrl: String = "",
    val provider: String = "",
    val source: String = "",
    val quality: String = "",
    val pluginCount: Int = 0,
    val totalPlugins: Int = 0,
    val nodeReady: Boolean = false,
    val neteaseLoggedIn: Boolean = false,
    val neteaseNickname: String = "",
    val playlistCount: Int = 0,
    val savedCount: Int = 0,
    val saveOnPlay: Boolean = false,
    val message: String = "",
)

/**
 * 服务器端「音乐源引擎」客户端：
 * - 对接 AniBox NAS 服务端 `/api/v1/music-online/...`（LX/MusicFree 插件、网易云日推、多平台歌单、聚合搜歌、边听边存、批量元数据补全）；
 * - 复用 `NasServiceStore` 的 ABK1_ 签名协议，音频流 URL 附带元信息参数以便 NAS 边听边存自动落盘封面与 `.lrc` 歌词。
 */
class MusicOnlineClient(context: Context) {
    private val nasStore = NasServiceStore(context.applicationContext)
    private val detailCache = ConcurrentHashMap<String, MusicTrack>()
    private val coverLookupCache = ConcurrentHashMap<String, String>()

    fun isPaired(): Boolean = nasStore.load().isMusicOnlineReady()

    fun currentEndpointUrl(): String = nasStore.load().effectiveMusicOnlineEndpoint()

    fun buildStreamUrl(track: MusicTrack): String {
        val cfg = nasStore.load()
        if (!cfg.isMusicOnlineReady()) return ""
        val base = cfg.normalizedBaseUrl()
        val id = track.onlineUrlId.ifBlank { track.guid.substringAfterLast(':') }
        val src = track.onlineSourcePlatform.ifBlank { "netease" }
        val tok = urlEncode(cfg.authCode.trim())
        return buildString {
            append(base)
            append("/api/v1/music-online/stream?id=").append(urlEncode(id))
            append("&source=").append(urlEncode(src))
            append("&token=").append(tok)
            if (track.title.isNotBlank()) append("&title=").append(urlEncode(track.title))
            if (track.displayArtist.isNotBlank()) append("&artist=").append(urlEncode(track.displayArtist))
            if (track.album.isNotBlank()) append("&album=").append(urlEncode(track.album))
            if (track.coverUrl.startsWith("http")) append("&coverUrl=").append(urlEncode(track.coverUrl))
        }
    }

    fun buildCoverUrl(cfg: NasServiceConfig, picId: String, source: String, directCover: String): String {
        val cleanDirect = directCover.trim()
        if (cleanDirect.startsWith("http://") || cleanDirect.startsWith("https://")) {
            return normalizeHttpsCoverUrl(cleanDirect)
        }
        val cleanPic = picId.trim()
        if (cleanPic.startsWith("http://") || cleanPic.startsWith("https://")) {
            return normalizeHttpsCoverUrl(cleanPic)
        }
        val lowerSrc = source.trim().lowercase()
        // QQ 音乐专辑 mid 可直接拼出稳定高清官方封面，无需经可能 404 的上游代理
        if ((lowerSrc == "tencent" || lowerSrc == "qq" || lowerSrc == "tx") && cleanPic.isNotBlank()) {
            return "https://y.qq.com/music/photo_new/T002R500x500M000$cleanPic.jpg"
        }
        if (cleanPic.isBlank() || !cfg.isMusicOnlineReady()) return ""
        val base = cfg.normalizedBaseUrl()
        val tok = urlEncode(cfg.authCode.trim())
        return "$base/api/v1/music-online/cover?picId=${urlEncode(cleanPic)}&source=${urlEncode(source)}&size=500&token=$tok"
    }

    private fun normalizeHttpsCoverUrl(raw: String): String {
        val s = raw.trim()
        return if (s.startsWith("http://") && (s.contains("music.126.net") || s.contains("y.qq.com") || s.contains("gtimg.cn"))) {
            "https://" + s.removePrefix("http://")
        } else {
            s
        }
    }

    suspend fun probeStatus(): MusicOnlineStatus = withContext(Dispatchers.IO) {
        val cfg = nasStore.load()
        val endpoint = cfg.effectiveMusicOnlineEndpoint()
        if (!cfg.isPairedReady()) {
            return@withContext MusicOnlineStatus(
                ready = false,
                paired = false,
                enabledInApp = cfg.useMusicOnline,
                endpointUrl = endpoint,
                message = "请在「我的 → 音乐源引擎」接入 Web 端链接",
            )
        }
        if (!cfg.useMusicOnline) {
            return@withContext MusicOnlineStatus(
                ready = false,
                paired = true,
                enabledInApp = false,
                endpointUrl = endpoint,
                message = "已在手机端暂停音乐源引擎联动",
            )
        }
        nasStore.musicOnlineSignedGet("/api/v1/music-online/status", timeoutMs = 6_000, cfg = cfg).fold(
            onSuccess = { data ->
                val enabled = data.optBoolean("enabled", false)
                val provider = data.optString("provider", "auto")
                val source = data.optString("source", "all")
                val quality = data.optString("quality", "320")
                val pluginCount = data.optInt("pluginCount", 0)
                val totalPlugins = data.optInt("totalPlugins", pluginCount)
                val nodeReady = data.optBoolean("nodeReady", false)
                val neLogged = data.optBoolean("neteaseLoggedIn", false)
                val neNick = data.optString("neteaseNickname", "")
                val playlistCount = data.optInt("playlistCount", 0)
                val savedCount = data.optInt("savedCount", 0)
                val saveOnPlay = data.optBoolean("saveOnPlay", false)
                val summary = if (enabled) {
                    buildList {
                        if (pluginCount > 0) add("$pluginCount 个插件")
                        else add(if (provider == "auto") "多源聚合" else provider)
                        if (neLogged && neNick.isNotBlank()) add("网易云 $neNick")
                        add("${quality}k")
                    }.joinToString(" / ")
                } else {
                    "请在 Web 端「音乐源引擎」开启服务"
                }
                MusicOnlineStatus(
                    ready = enabled,
                    paired = true,
                    enabledInApp = true,
                    endpointUrl = endpoint,
                    provider = provider,
                    source = source,
                    quality = quality,
                    pluginCount = pluginCount,
                    totalPlugins = totalPlugins,
                    nodeReady = nodeReady,
                    neteaseLoggedIn = neLogged,
                    neteaseNickname = neNick,
                    playlistCount = playlistCount,
                    savedCount = savedCount,
                    saveOnPlay = saveOnPlay,
                    message = summary,
                )
            },
            onFailure = { err ->
                val raw = err.message.orEmpty()
                val friendly = when {
                    raw.contains("HTTP 404") || raw.contains("404") ->
                        "NAS 服务端尚未升级至含音乐源引擎的新版 fpk"
                    raw.contains("HTTP 401") || raw.contains("401") ->
                        "NAS 授权码已失效，请在设置中重新配对"
                    raw.contains("timed out", ignoreCase = true) || raw.contains("Timeout", ignoreCase = true) ->
                        "连接 NAS 音乐源引擎超时"
                    else -> raw.ifBlank { "在线音乐源暂不可用" }
                }
                MusicOnlineStatus(
                    ready = false,
                    paired = true,
                    enabledInApp = true,
                    endpointUrl = endpoint,
                    message = friendly,
                )
            },
        )
    }

    suspend fun fetchHotTracks(query: String = "热门华语"): Result<List<MusicTrack>> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = nasStore.load()
            if (!cfg.isMusicOnlineReady()) return@runCatching emptyList()
            val data = nasStore.musicOnlineSignedGet(
                path = "/api/v1/music-online/daily",
                query = mapOf("q" to query),
                timeoutMs = 12_000,
                cfg = cfg,
            ).getOrThrow()
            enrichOnlineCovers(parseTracks(cfg, data.optJSONArray("list")))
        }
    }

    /**
     * 按关键词拉取在线源精选频道（供首页「在线音乐源」多榜单切换胶囊使用）。
     */
    suspend fun fetchChannelTracks(keyword: String, count: Int = 18): Result<List<MusicTrack>> =
        searchTracks(query = keyword, count = count)

    suspend fun fetchImportedPlaylists(): Result<List<MusicPlaylist>> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = nasStore.load()
            if (!cfg.isMusicOnlineReady()) return@runCatching emptyList()
            val data = nasStore.musicOnlineSignedGet(
                path = "/api/v1/music-online/playlists",
                timeoutMs = 10_000,
                cfg = cfg,
            ).getOrThrow()
            val arr = data.optJSONArray("list") ?: return@runCatching emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    val title = o.optString("title", "").trim()
                    if (id.isEmpty() || title.isEmpty()) continue
                    val tracks = enrichOnlineCovers(parseTracks(cfg, o.optJSONArray("tracks")))
                    val cover = o.optString("coverUrl", "").trim()
                        .ifBlank { tracks.firstOrNull { it.coverUrl.startsWith("http") }?.coverUrl.orEmpty() }
                    val platform = o.optString("platform", "").trim()
                    val creator = o.optString("creator", "").trim()
                    add(
                        MusicPlaylist(
                            guid = "nas_pl:$id",
                            name = title,
                            coverId = cover,
                            coverUrl = cover,
                            trackCount = o.optInt("trackCount", tracks.size).takeIf { it > 0 } ?: tracks.size,
                            description = listOfNotNull(
                                platform.takeIf { it.isNotBlank() }?.uppercase(),
                                creator.takeIf { it.isNotBlank() }?.let { "创建者 $it" },
                            ).joinToString(" / "),
                            isOnlineImported = true,
                            platform = platform,
                            preloadedTracks = tracks,
                        ),
                    )
                }
            }
        }
    }

    suspend fun searchTracks(
        query: String,
        source: String = "",
        page: Int = 1,
        count: Int = 20,
    ): Result<List<MusicTrack>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = query.trim()
            if (q.isEmpty()) return@runCatching emptyList()
            val cfg = nasStore.load()
            if (!cfg.isPairedReady()) error("未接入 Web 端音乐源引擎")
            if (!cfg.useMusicOnline) error("已在设置中关闭 NAS 音乐源引擎")
            val params = linkedMapOf(
                "q" to q,
                "page" to page.toString(),
                "count" to count.toString(),
            )
            if (source.isNotBlank()) params["source"] = source
            val data = nasStore.musicOnlineSignedGet(
                path = "/api/v1/music-online/search",
                query = params,
                timeoutMs = 15_000,
                cfg = cfg,
            ).getOrThrow()
            enrichOnlineCovers(parseTracks(cfg, data.optJSONArray("list")))
        }
    }

    suspend fun saveTrackToNas(track: MusicTrack): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = nasStore.load()
            if (!cfg.isMusicOnlineReady()) error("未接入 NAS 音乐源引擎")
            val id = track.onlineUrlId.ifBlank { track.guid.substringAfterLast(':') }
            val src = track.onlineSourcePlatform.ifBlank { "netease" }
            val trackJson = JSONObject().apply {
                put("id", id)
                put("title", track.displayTitle)
                put("artist", track.displayArtist)
                put("album", track.album)
                put("source", src)
                put("picId", track.onlinePicId.ifBlank { track.coverId })
                put("urlId", id)
                put("lyricId", track.onlineLyricId.ifBlank { id })
                put("coverUrl", track.coverUrl)
                put("durationMs", track.durationMs)
            }
            val body = JSONObject().apply {
                put("track", trackJson)
            }
            val data = nasStore.musicOnlineSignedPost(
                path = "/api/v1/music-online/save",
                bodyJson = body,
                timeoutMs = 30_000,
                cfg = cfg,
            ).getOrThrow()
            val rec = data.optJSONObject("record")
            rec?.optString("title").orEmpty().ifBlank { track.displayTitle }
        }
    }

    /**
     * 批量补全飞牛播放历史中丢失标题/艺术家的 `online:netease:<id>` / `online:lx:wy:<id>` 曲目元信息：
     * 1. 优先命中内存缓存；
     * 2. 优先经 NAS 服务端 `/api/v1/music-online/detail` 一次批量查询；
     * 3. 未接入 NAS 或旧版 fpk 返回 404 时，自动回落直连网易云公开 song/detail 接口补全。
     */
    suspend fun fetchTrackDetailsBatch(onlineGuids: List<String>): Map<String, MusicTrack> =
        withContext(Dispatchers.IO) {
            val guidToNeteaseId = linkedMapOf<String, String>()
            val result = linkedMapOf<String, MusicTrack>()

            onlineGuids.forEach { guid ->
                val nid = extractNeteaseIdFromGuid(guid) ?: return@forEach
                val cached = detailCache[nid]
                if (cached != null) {
                    result[guid] = cached
                } else {
                    guidToNeteaseId[guid] = nid
                }
            }
            if (guidToNeteaseId.isEmpty()) return@withContext result

            val uniqueIds = guidToNeteaseId.values.distinct().take(40)
            var resolvedById: Map<String, MusicTrack> = emptyMap()

            val cfg = nasStore.load()
            if (cfg.isMusicOnlineReady()) {
                val nasRes = nasStore.musicOnlineSignedGet(
                    path = "/api/v1/music-online/detail",
                    query = mapOf("ids" to uniqueIds.joinToString(",")),
                    timeoutMs = 8_000,
                    cfg = cfg,
                )
                nasRes.onSuccess { data ->
                    val parsed = parseTracks(cfg, data.optJSONArray("list"))
                    if (parsed.isNotEmpty()) {
                        resolvedById = parsed.associateBy { it.onlineUrlId.ifBlank { it.guid.substringAfterLast(':') } }
                    }
                }
            }

            if (resolvedById.isEmpty()) {
                resolvedById = fetchNeteaseDetailsDirectFallback(uniqueIds)
            }

            resolvedById.forEach { (nid, tr) -> detailCache[nid] = tr }
            guidToNeteaseId.forEach { (guid, nid) ->
                resolvedById[nid]?.let { result[guid] = it }
            }
            result
        }

    private fun extractNeteaseIdFromGuid(guid: String): String? {
        val lower = guid.trim().lowercase()
        val raw = when {
            lower.startsWith("online:netease:") -> guid.trim().substring("online:netease:".length)
            lower.startsWith("online:lx:wy:") -> guid.trim().substring("online:lx:wy:".length)
            lower.startsWith("online:wy:") -> guid.trim().substring("online:wy:".length)
            else -> return null
        }.trim()
        return raw.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    private fun fetchNeteaseDetailsDirectFallback(ids: List<String>): Map<String, MusicTrack> {
        if (ids.isEmpty()) return emptyMap()
        return runCatching {
            val idsParam = ids.joinToString(prefix = "[", postfix = "]")
            val urlStr = "https://music.163.com/api/song/detail?ids=${urlEncode(idsParam)}"
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 6_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AniBoxMusic/1.0")
                setRequestProperty("Referer", "https://music.163.com/")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching emptyMap()
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(raw)
                val songs = root.optJSONArray("songs") ?: return@runCatching emptyMap()
                buildMap {
                    for (i in 0 until songs.length()) {
                        val s = songs.optJSONObject(i) ?: continue
                        val id = s.optLong("id", 0L).takeIf { it > 0L }?.toString() ?: continue
                        val name = s.optString("name", "").trim()
                        if (name.isEmpty()) continue
                        val artArr = s.optJSONArray("artists") ?: s.optJSONArray("ar")
                        val refs = buildList {
                            if (artArr != null) {
                                for (j in 0 until artArr.length()) {
                                    val ao = artArr.optJSONObject(j) ?: continue
                                    val an = ao.optString("name", "").trim()
                                    if (an.isNotEmpty()) add(MusicArtistRef(name = an))
                                }
                            }
                        }
                        val albumObj = s.optJSONObject("album") ?: s.optJSONObject("al")
                        val cover = albumObj?.optString("picUrl", "").orEmpty()
                            .replace("http://", "https://")
                        put(
                            id,
                            MusicTrack(
                                guid = "online:netease:$id",
                                title = name,
                                artist = refs.joinToString(" / ") { it.name },
                                artists = refs,
                                album = albumObj?.optString("name", "").orEmpty(),
                                coverId = cover,
                                coverUrl = cover,
                                durationMs = s.optLong("duration", 0L).takeIf { it > 0L } ?: s.optLong("dt", 0L),
                                source = MusicTrackSource.ONLINE_SERVER,
                                onlineSourcePlatform = "netease",
                                onlineUrlId = id,
                                onlineLyricId = id,
                            ),
                        )
                    }
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(emptyMap())
    }

    suspend fun fetchLyrics(track: MusicTrack): Result<MusicLyricsDocument> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = nasStore.load()
            if (!cfg.isMusicOnlineReady()) return@runCatching MusicLyricsDocument()
            val id = track.onlineLyricId.ifBlank { track.guid.substringAfterLast(':') }
            val src = track.onlineSourcePlatform.ifBlank { "netease" }
            val data = nasStore.musicOnlineSignedGet(
                path = "/api/v1/music-online/lyric",
                query = mapOf("id" to id, "source" to src),
                timeoutMs = 12_000,
                cfg = cfg,
            ).getOrThrow()
            val lrc = data.optString("lyric", "")
            val tlrc = data.optString("tlyric", "")
            FnMusicApiClient.parseLrcDocument(lrc, tlrc, source = "online:$src")
        }
    }

    private fun parseTracks(cfg: NasServiceConfig, arr: JSONArray?): List<MusicTrack> {
        if (arr == null) return emptyList()
        val out = mutableListOf<MusicTrack>()
        for (i in 0 until arr.length()) {
            val o: JSONObject = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            val title = o.optString("title", "").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            val src = o.optString("source", "netease").trim().ifBlank { "netease" }
            val picId = o.optString("picId", "").trim()
            val directCover = o.optString("coverUrl", "").trim()
            val artistsArr = o.optJSONArray("artists")
            val artistRefs = buildList {
                if (artistsArr != null) {
                    for (j in 0 until artistsArr.length()) {
                        val n = artistsArr.optString(j, "").trim()
                        if (n.isNotEmpty()) add(MusicArtistRef(name = n))
                    }
                }
            }
            val artistText = o.optString("artist", "").trim()
                .ifBlank { artistRefs.joinToString(" / ") { it.name } }
            val resolvedCover = buildCoverUrl(cfg, picId, src, directCover)
            // 关键修复：在线曲目的 coverId 统一写入已解析的 HTTP(S) 封面直链，
            // 杜绝旧逻辑把网易云/酷狗 picId 当成飞牛本地 coverId 发往 /music/api/v1/static/cover 导致 404 无封面
            out += MusicTrack(
                guid = "online:$src:$id",
                title = title,
                artist = artistText,
                artists = artistRefs,
                album = o.optString("album", "").trim(),
                coverId = resolvedCover,
                coverUrl = resolvedCover,
                durationMs = o.optLong("durationMs", 0L),
                audioSpec = MusicAudioSpec(format = "ONLINE", codec = src.uppercase()),
                source = MusicTrackSource.ONLINE_SERVER,
                onlineSourcePlatform = src,
                onlineUrlId = o.optString("urlId", id).ifBlank { id },
                onlinePicId = picId,
                onlineLyricId = o.optString("lyricId", id).ifBlank { id },
            )
        }
        return out
    }

    /**
     * 四级在线源封面自动补全管线（彻底解决酷狗/酷我/网易云无封面问题）：
     * 1. L1（0ms）：同次结果集中已有高清封面的同名同歌手曲目即时共享；
     * 2. L2（网易云）：纯数字 ID 一次批量调用 `song/detail` 补齐全部高清 `music.126.net` 封面；
     * 3. L3（酷狗）：32 位 hash 并发直调 `m.kugou.com/app/i/getSongInfo.php` 获取原版 400×400 官方专辑封面；
     * 4. L4（通用兜底）：其余缺失曲目按「歌名 + 歌手」查 iTunes / 网易云目录补图并持久化内存缓存。
     */
    suspend fun enrichOnlineCovers(tracks: List<MusicTrack>): List<MusicTrack> = coroutineScope {
        if (tracks.isEmpty()) return@coroutineScope tracks

        fun needsDirectCover(t: MusicTrack): Boolean {
            val u = t.coverUrl.trim()
            if (u.isBlank()) return true
            return u.contains("/api/v1/music-online/cover")
        }

        fun normalizeMetaKey(title: String, artist: String): String {
            val cleanT = title.replace(Regex("""\([^)]*\)|（[^）]*）"""), "").trim().lowercase()
            val cleanA = artist.substringBefore('/').substringBefore(',').trim().lowercase()
            return "$cleanT|$cleanA"
        }

        // L1：先用同批结果中已有真实直链的曲目建立 0ms 交叉映射表
        val siblingCoverByKey = mutableMapOf<String, String>()
        tracks.forEach { t ->
            if (!needsDirectCover(t) && t.coverUrl.startsWith("http")) {
                siblingCoverByKey.putIfAbsent(normalizeMetaKey(t.displayTitle, t.displayArtist), t.coverUrl)
            }
        }

        val candidates = tracks.filter(::needsDirectCover)
        if (candidates.isEmpty()) return@coroutineScope tracks

        // L2：网易云纯数字 ID 批量一次查回
        val neteaseGuids = candidates
            .filter {
                val p = it.onlineSourcePlatform.lowercase()
                (p == "netease" || p == "wy") && it.onlineUrlId.all(Char::isDigit) && it.onlineUrlId.isNotBlank()
            }
            .map { "online:netease:${it.onlineUrlId}" }
            .distinct()
        val neteaseMap = if (neteaseGuids.isNotEmpty()) {
            fetchTrackDetailsBatch(neteaseGuids)
        } else {
            emptyMap()
        }
        neteaseMap.values.forEach { tr ->
            if (tr.coverUrl.startsWith("http")) {
                siblingCoverByKey.putIfAbsent(normalizeMetaKey(tr.displayTitle, tr.displayArtist), tr.coverUrl)
            }
        }

        // L3 + L4：酷狗 hash 直查官方封面 + 其余缺图条目并发检索补全
        val lookupTargets = candidates
            .filter { t ->
                val fromNe = neteaseMap["online:netease:${t.onlineUrlId}"]?.coverUrl.orEmpty()
                val fromSib = siblingCoverByKey[normalizeMetaKey(t.displayTitle, t.displayArtist)].orEmpty()
                fromNe.isBlank() && fromSib.isBlank()
            }
            .take(14)

        val lookupMap = lookupTargets
            .map { t ->
                val metaKey = normalizeMetaKey(t.displayTitle, t.displayArtist)
                val cacheKey = if (t.onlineSourcePlatform.lowercase() in setOf("kugou", "kg") && t.onlinePicId.length == 32) {
                    "kg:${t.onlinePicId}"
                } else {
                    "meta:$metaKey"
                }
                async(Dispatchers.IO) {
                    val cached = coverLookupCache[cacheKey]
                    if (cached != null) {
                        cacheKey to cached
                    } else {
                        val found = when {
                            t.onlineSourcePlatform.lowercase() in setOf("kugou", "kg") && t.onlinePicId.length == 32 ->
                                fetchKugouDirectCover(t.onlinePicId).ifBlank {
                                    lookupItunesCoverByMeta(t.displayTitle, t.displayArtist)
                                }
                            else -> lookupItunesCoverByMeta(t.displayTitle, t.displayArtist)
                        }
                        if (found.startsWith("http")) {
                            coverLookupCache[cacheKey] = found
                        }
                        cacheKey to found
                    }
                }
            }
            .awaitAll()
            .toMap()

        tracks.map { t ->
            if (!needsDirectCover(t)) return@map t
            val metaKey = normalizeMetaKey(t.displayTitle, t.displayArtist)
            val cacheKey = if (t.onlineSourcePlatform.lowercase() in setOf("kugou", "kg") && t.onlinePicId.length == 32) {
                "kg:${t.onlinePicId}"
            } else {
                "meta:$metaKey"
            }
            val fromDetail = neteaseMap["online:netease:${t.onlineUrlId}"]?.coverUrl.orEmpty()
            val fromSibling = siblingCoverByKey[metaKey].orEmpty()
            val fromLookup = lookupMap[cacheKey].orEmpty()
            val best = normalizeHttpsCoverUrl(
                fromDetail.ifBlank { fromSibling }.ifBlank { fromLookup },
            )
            if (best.startsWith("http")) {
                t.copy(coverId = best, coverUrl = best)
            } else {
                t
            }
        }
    }

    private fun fetchKugouDirectCover(hash: String): String {
        val h = hash.trim()
        if (h.length < 16) return ""
        return runCatching {
            val urlStr = "https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=${urlEncode(h)}"
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4_000
                readTimeout = 4_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching ""
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val obj = JSONObject(raw)
                val rawImg = obj.optString("album_img", "").ifBlank { obj.optString("imgUrl", "") }
                    .replace("{size}", "400")
                    .trim()
                if (rawImg.startsWith("http")) rawImg else ""
            } finally {
                conn.disconnect()
            }
        }.getOrDefault("")
    }

    private fun lookupItunesCoverByMeta(title: String, artist: String): String {
        val cleanTitle = title.replace(Regex("""\([^)]*\)|（[^）]*）"""), "").trim()
        val cleanArtist = artist.substringBefore('/').substringBefore(',').trim()
        val keyword = listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ").trim()
        if (keyword.isBlank()) return ""
        return runCatching {
            val urlStr = "https://itunes.apple.com/search?term=${urlEncode(keyword)}&media=music&entity=song&limit=1"
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4_000
                readTimeout = 4_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AniBoxMusic/1.0")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching ""
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val results = JSONObject(raw).optJSONArray("results") ?: return@runCatching ""
                val first = results.optJSONObject(0) ?: return@runCatching ""
                val art = first.optString("artworkUrl100", "").trim()
                if (art.startsWith("http")) art.replace("100x100bb", "500x500bb") else ""
            } finally {
                conn.disconnect()
            }
        }.getOrDefault("")
    }

    private fun urlEncode(v: String): String = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
}
