package com.anibox.mobile.music.data

import android.content.Context
import com.anibox.core.model.MusicArtistRef
import com.anibox.core.model.MusicAudioSpec
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class LocalMusicPlaylistEntry(
    val guid: String,
    val name: String,
    val description: String = "",
    val coverUrl: String = "",
    val isFavorites: Boolean = false,
    val isCustomImported: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val tracks: List<MusicTrack> = emptyList(),
) {
    fun toMusicPlaylist(): MusicPlaylist {
        val cover = coverUrl.ifBlank {
            tracks.firstOrNull()?.let { t ->
                if (t.source == MusicTrackSource.ONLINE_SERVER) {
                    t.coverUrl.ifBlank { t.coverId }
                } else {
                    t.coverId.ifBlank { t.coverUrl }
                }
            }.orEmpty()
        }
        return MusicPlaylist(
            guid = guid,
            name = name,
            coverId = cover,
            coverUrl = cover,
            trackCount = tracks.size,
            description = description.ifBlank {
                when {
                    isFavorites -> "我的红心收藏"
                    isCustomImported -> "自定义导入歌单"
                    else -> "自建歌单"
                }
            },
            isOnlineImported = isCustomImported,
            platform = if (isFavorites) "favorites" else "local",
            preloadedTracks = tracks,
        )
    }
}

data class LocalMusicPlaylistsSnapshot(
    val favorites: LocalMusicPlaylistEntry = defaultFavoritesEntry(),
    val userPlaylists: List<LocalMusicPlaylistEntry> = emptyList(),
) {
    val allLocalPlaylists: List<LocalMusicPlaylistEntry>
        get() = listOf(favorites) + userPlaylists

    fun isFavorite(trackGuid: String): Boolean = favorites.tracks.any { it.guid == trackGuid }

    fun findByGuid(guid: String): LocalMusicPlaylistEntry? =
        allLocalPlaylists.firstOrNull { it.guid == guid }

    fun playlistGuidsContaining(trackGuid: String): Set<String> =
        allLocalPlaylists.filter { pl -> pl.tracks.any { it.guid == trackGuid } }.map { it.guid }.toSet()
}

data class ParsedImportTrackQuery(
    val title: String,
    val artist: String = "",
    val directTrack: MusicTrack? = null,
) {
    val searchKeyword: String
        get() = if (artist.isNotBlank()) "$title $artist" else title
}

private fun defaultFavoritesEntry(): LocalMusicPlaylistEntry = LocalMusicPlaylistEntry(
    guid = LocalMusicPlaylistStore.FAVORITES_GUID,
    name = "我喜欢的",
    description = "红心收藏的歌曲（支持在线源与飞牛曲库）",
    isFavorites = true,
)

/**
 * 手机端本地自建歌单与「我喜欢的」默认歌单持久化存储：
 * - 默认永久内置不可删除的「我喜欢的」（`local_pl:favorites`），同时接纳飞牛曲库与全网在线源曲目；
 * - 支持新建歌单、重命名/修改简介、删除自建歌单、跨源歌曲增删，以及导入歌单落盘；
 * - 采用原子文件写入 + 全局 `StateFlow` 响应式同步，曲库、歌单详情页与双播放器实时联动。
 */
class LocalMusicPlaylistStore(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val storeFile: File
        get() = File(appContext.filesDir, FILE_NAME)

    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<LocalMusicPlaylistsSnapshot> = _state.asStateFlow()

    fun snapshot(): LocalMusicPlaylistsSnapshot = _state.value

    fun isFavorite(trackGuid: String): Boolean = _state.value.isFavorite(trackGuid)

    fun toggleFavorite(track: MusicTrack): Boolean {
        var added = false
        mutate { cur ->
            val exists = cur.favorites.tracks.any { it.guid == track.guid }
            val nextTracks = if (exists) {
                added = false
                cur.favorites.tracks.filterNot { it.guid == track.guid }
            } else {
                added = true
                listOf(track.copy(isFavorite = true)) + cur.favorites.tracks.filterNot { it.guid == track.guid }
            }
            cur.copy(
                favorites = cur.favorites.copy(
                    tracks = nextTracks,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        }
        return added
    }

    fun syncFavoriteState(track: MusicTrack, favorite: Boolean) {
        mutate { cur ->
            val nextTracks = if (favorite) {
                listOf(track.copy(isFavorite = true)) + cur.favorites.tracks.filterNot { it.guid == track.guid }
            } else {
                cur.favorites.tracks.filterNot { it.guid == track.guid }
            }
            cur.copy(
                favorites = cur.favorites.copy(
                    tracks = nextTracks,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    fun createPlaylist(
        name: String,
        description: String = "",
        initialTracks: List<MusicTrack> = emptyList(),
        coverUrl: String = "",
        isCustomImported: Boolean = false,
    ): LocalMusicPlaylistEntry {
        val cleanName = name.trim().ifBlank { "未命名歌单" }
        val now = System.currentTimeMillis()
        val dedup = initialTracks.distinctBy { it.guid }
        val created = LocalMusicPlaylistEntry(
            guid = USER_PREFIX + UUID.randomUUID().toString().replace("-", "").take(12),
            name = cleanName,
            description = description.trim(),
            coverUrl = coverUrl.trim(),
            isFavorites = false,
            isCustomImported = isCustomImported,
            createdAtMs = now,
            updatedAtMs = now,
            tracks = dedup,
        )
        mutate { cur ->
            cur.copy(userPlaylists = listOf(created) + cur.userPlaylists)
        }
        return created
    }

    fun renamePlaylist(guid: String, newName: String, newDescription: String? = null): Boolean {
        if (guid == FAVORITES_GUID) return false
        val cleanName = newName.trim()
        if (cleanName.isEmpty()) return false
        var updated = false
        mutate { cur ->
            val next = cur.userPlaylists.map { pl ->
                if (pl.guid == guid) {
                    updated = true
                    pl.copy(
                        name = cleanName,
                        description = newDescription?.trim() ?: pl.description,
                        updatedAtMs = System.currentTimeMillis(),
                    )
                } else pl
            }
            cur.copy(userPlaylists = next)
        }
        return updated
    }

    fun deletePlaylist(guid: String): Boolean {
        if (guid == FAVORITES_GUID) return false
        var removed = false
        mutate { cur ->
            val next = cur.userPlaylists.filterNot {
                val match = it.guid == guid
                if (match) removed = true
                match
            }
            cur.copy(userPlaylists = next)
        }
        return removed
    }

    fun addTrackToPlaylist(playlistGuid: String, track: MusicTrack): Boolean {
        if (playlistGuid == FAVORITES_GUID) {
            if (isFavorite(track.guid)) return false
            syncFavoriteState(track, true)
            return true
        }
        var added = false
        mutate { cur ->
            val next = cur.userPlaylists.map { pl ->
                if (pl.guid == playlistGuid) {
                    if (pl.tracks.any { it.guid == track.guid }) {
                        pl
                    } else {
                        added = true
                        pl.copy(
                            tracks = listOf(track) + pl.tracks,
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    }
                } else pl
            }
            cur.copy(userPlaylists = next)
        }
        return added
    }

    fun toggleTrackInPlaylist(playlistGuid: String, track: MusicTrack): Boolean {
        if (playlistGuid == FAVORITES_GUID) {
            return toggleFavorite(track)
        }
        var nowInPlaylist = false
        mutate { cur ->
            val next = cur.userPlaylists.map { pl ->
                if (pl.guid == playlistGuid) {
                    val exists = pl.tracks.any { it.guid == track.guid }
                    nowInPlaylist = !exists
                    val nextTracks = if (exists) {
                        pl.tracks.filterNot { it.guid == track.guid }
                    } else {
                        listOf(track) + pl.tracks
                    }
                    pl.copy(tracks = nextTracks, updatedAtMs = System.currentTimeMillis())
                } else pl
            }
            cur.copy(userPlaylists = next)
        }
        return nowInPlaylist
    }

    fun removeTrackFromPlaylist(playlistGuid: String, trackGuid: String): Boolean {
        var removed = false
        mutate { cur ->
            if (playlistGuid == FAVORITES_GUID) {
                val nextTracks = cur.favorites.tracks.filterNot {
                    val m = it.guid == trackGuid
                    if (m) removed = true
                    m
                }
                cur.copy(
                    favorites = cur.favorites.copy(
                        tracks = nextTracks,
                        updatedAtMs = System.currentTimeMillis(),
                    ),
                )
            } else {
                val next = cur.userPlaylists.map { pl ->
                    if (pl.guid == playlistGuid) {
                        val nextTracks = pl.tracks.filterNot {
                            val m = it.guid == trackGuid
                            if (m) removed = true
                            m
                        }
                        pl.copy(tracks = nextTracks, updatedAtMs = System.currentTimeMillis())
                    } else pl
                }
                cur.copy(userPlaylists = next)
            }
        }
        return removed
    }

    private fun mutate(transform: (LocalMusicPlaylistsSnapshot) -> LocalMusicPlaylistsSnapshot) {
        synchronized(lock) {
            val next = transform(_state.value)
            _state.value = next
            saveToDisk(next)
        }
    }

    private fun loadFromDisk(): LocalMusicPlaylistsSnapshot {
        return runCatching {
            val f = storeFile
            if (!f.exists() || f.length() <= 0L) return LocalMusicPlaylistsSnapshot()
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val favObj = root.optJSONObject("favorites")
            val fav = if (favObj != null) {
                parsePlaylistJson(favObj, forceFav = true)
            } else {
                defaultFavoritesEntry()
            }
            val arr = root.optJSONArray("userPlaylists")
            val users = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val pl = parsePlaylistJson(obj, forceFav = false)
                        if (pl.guid.isNotBlank() && pl.guid != FAVORITES_GUID) {
                            add(pl)
                        }
                    }
                }
            }
            LocalMusicPlaylistsSnapshot(favorites = fav, userPlaylists = users)
        }.getOrElse { LocalMusicPlaylistsSnapshot() }
    }

    private fun saveToDisk(snapshot: LocalMusicPlaylistsSnapshot) {
        runCatching {
            val root = JSONObject().apply {
                put("version", 1)
                put("favorites", serializePlaylistJson(snapshot.favorites))
                put(
                    "userPlaylists",
                    JSONArray().apply {
                        snapshot.userPlaylists.forEach { put(serializePlaylistJson(it)) }
                    },
                )
            }
            val target = storeFile
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun serializePlaylistJson(pl: LocalMusicPlaylistEntry): JSONObject = JSONObject().apply {
        put("guid", pl.guid)
        put("name", pl.name)
        put("description", pl.description)
        put("coverUrl", pl.coverUrl)
        put("isFavorites", pl.isFavorites)
        put("isCustomImported", pl.isCustomImported)
        put("createdAtMs", pl.createdAtMs)
        put("updatedAtMs", pl.updatedAtMs)
        put(
            "tracks",
            JSONArray().apply {
                pl.tracks.forEach { put(serializeTrackJson(it)) }
            },
        )
    }

    private fun parsePlaylistJson(obj: JSONObject, forceFav: Boolean): LocalMusicPlaylistEntry {
        val tracksArr = obj.optJSONArray("tracks")
        val tracks = buildList {
            if (tracksArr != null) {
                for (i in 0 until tracksArr.length()) {
                    val t = tracksArr.optJSONObject(i)?.let { parseTrackJson(it) } ?: continue
                    if (t.guid.isNotBlank()) add(t)
                }
            }
        }
        return LocalMusicPlaylistEntry(
            guid = if (forceFav) FAVORITES_GUID else obj.optString("guid", ""),
            name = if (forceFav) "我喜欢的" else obj.optString("name", "未命名歌单"),
            description = obj.optString("description", ""),
            coverUrl = obj.optString("coverUrl", ""),
            isFavorites = forceFav || obj.optBoolean("isFavorites", false),
            isCustomImported = obj.optBoolean("isCustomImported", false),
            createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
            updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis()),
            tracks = tracks,
        )
    }

    private fun serializeTrackJson(t: MusicTrack): JSONObject = JSONObject().apply {
        put("guid", t.guid)
        put("title", t.title)
        put("artist", t.artist)
        put("album", t.album)
        put("albumGuid", t.albumGuid)
        put("coverId", t.coverId)
        put("coverUrl", t.coverUrl)
        put("durationMs", t.durationMs)
        put("isFavorite", t.isFavorite)
        put("source", t.source.name)
        put("onlineSourcePlatform", t.onlineSourcePlatform)
        put("onlinePicId", t.onlinePicId)
        put("onlineUrlId", t.onlineUrlId)
        put("onlineLyricId", t.onlineLyricId)
        put("format", t.audioSpec.format)
        put("bitrate", t.audioSpec.bitrate)
        put("sampleRate", t.audioSpec.sampleRate)
        put("bitDepth", t.audioSpec.bitDepth)
    }

    private fun parseTrackJson(o: JSONObject): MusicTrack {
        val artist = o.optString("artist", "")
        val src = runCatching { MusicTrackSource.valueOf(o.optString("source", MusicTrackSource.FN_NAS.name)) }
            .getOrDefault(MusicTrackSource.FN_NAS)
        val artists = artist.split(" / ", "/", "、", ",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { MusicArtistRef(name = it) }
        return MusicTrack(
            guid = o.optString("guid", ""),
            title = o.optString("title", ""),
            artist = artist,
            artists = artists,
            album = o.optString("album", ""),
            albumGuid = o.optString("albumGuid", ""),
            coverId = o.optString("coverId", ""),
            coverUrl = o.optString("coverUrl", ""),
            durationMs = o.optLong("durationMs", 0L),
            isFavorite = o.optBoolean("isFavorite", false),
            source = src,
            onlineSourcePlatform = o.optString("onlineSourcePlatform", ""),
            onlinePicId = o.optString("onlinePicId", ""),
            onlineUrlId = o.optString("onlineUrlId", ""),
            onlineLyricId = o.optString("onlineLyricId", ""),
            audioSpec = MusicAudioSpec(
                format = o.optString("format", ""),
                bitrate = o.optInt("bitrate", 0),
                sampleRate = o.optInt("sampleRate", 0),
                bitDepth = o.optInt("bitDepth", 0),
            ),
        )
    }

    companion object {
        const val FAVORITES_GUID = "local_pl:favorites"
        const val USER_PREFIX = "local_pl:user:"
        private const val FILE_NAME = "anibox_local_playlists_v1.json"

        fun isLocalPlaylistGuid(guid: String): Boolean =
            guid == FAVORITES_GUID || guid.startsWith(USER_PREFIX)

        /**
         * 判断用户输入是否为网易云 / QQ音乐 / 酷狗歌单链接或纯数字歌单 ID。
         */
        fun looksLikeRemotePlaylistLink(raw: String): Boolean {
            val s = raw.trim()
            if (s.isEmpty() || s.contains('\n')) return false
            if (s.matches(Regex("^\\d{6,16}$"))) return true
            val low = s.lowercase()
            return low.contains("music.163.com") ||
                low.contains("163cn.tv") ||
                low.contains("y.qq.com") ||
                low.contains("qq.com") && low.contains("playlist") ||
                low.contains("kugou.com") ||
                low.contains("kuwo.cn") ||
                low.startsWith("http://") ||
                low.startsWith("https://")
        }

        /**
         * 解析自定义导入文本（支持 JSON 歌单、M3U/M3U8 歌单、以及纯文本 `歌名 - 歌手` 清单）。
         * 返回 Pair(解析出的建议歌单名, 曲目查询列表)。
         */
        fun parseCustomImportText(raw: String): Pair<String?, List<ParsedImportTrackQuery>> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null to emptyList()

            // 1. JSON 歌单（支持 MusicFree / AniBox JSON 对象或数组）
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                val parsedJson = runCatching {
                    var suggestedName: String? = null
                    val arr = if (trimmed.startsWith("{")) {
                        val obj = JSONObject(trimmed)
                        suggestedName = obj.optString("name", "").ifBlank { obj.optString("title", "") }.ifBlank { null }
                        obj.optJSONArray("tracks")
                            ?: obj.optJSONArray("musicList")
                            ?: obj.optJSONArray("list")
                            ?: JSONArray()
                    } else {
                        JSONArray(trimmed)
                    }
                    val queries = buildList {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val title = item.optString("title", "").ifBlank { item.optString("name", "") }.trim()
                            if (title.isEmpty()) continue
                            val artist = item.optString("artist", "").ifBlank { item.optString("singer", "") }.trim()
                            val guid = item.optString("guid", "").trim()
                            val id = item.optString("id", "").trim()
                            val src = item.optString("source", "").trim().ifBlank { item.optString("platform", "").trim() }
                            val coverUrl = item.optString("coverUrl", "").ifBlank { item.optString("artwork", "") }.trim()
                            val direct = if (guid.isNotBlank() && item.has("source")) {
                                val resolvedSrc = runCatching { MusicTrackSource.valueOf(src) }.getOrNull()
                                if (resolvedSrc != null) {
                                    MusicTrack(
                                        guid = guid,
                                        title = title,
                                        artist = artist,
                                        album = item.optString("album", ""),
                                        coverId = item.optString("coverId", "").ifBlank { coverUrl },
                                        coverUrl = coverUrl,
                                        durationMs = item.optLong("durationMs", 0L),
                                        source = resolvedSrc,
                                        onlineSourcePlatform = item.optString("onlineSourcePlatform", ""),
                                        onlinePicId = item.optString("onlinePicId", ""),
                                        onlineUrlId = item.optString("onlineUrlId", id),
                                        onlineLyricId = item.optString("onlineLyricId", id),
                                    )
                                } else null
                            } else null
                            add(ParsedImportTrackQuery(title = title, artist = artist, directTrack = direct))
                        }
                    }
                    suggestedName to queries
                }.getOrNull()
                if (parsedJson != null && parsedJson.second.isNotEmpty()) {
                    return parsedJson
                }
            }

            // 2. M3U / M3U8 歌单格式（解析 #EXTINF:-1,歌手 - 歌名）
            val lines = trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.any { it.startsWith("#EXTM3U", ignoreCase = true) || it.startsWith("#EXTINF:", ignoreCase = true) }) {
                var playlistTitle: String? = null
                val out = mutableListOf<ParsedImportTrackQuery>()
                for (line in lines) {
                    if (line.startsWith("#PLAYLIST:", ignoreCase = true)) {
                        playlistTitle = line.substringAfter(":").trim().ifBlank { null }
                        continue
                    }
                    if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                        val meta = line.substringAfter(",", "").trim()
                        if (meta.isNotEmpty()) {
                            parseTextLine(meta, preferArtistFirst = true)?.let { out.add(it) }
                        }
                    }
                }
                if (out.isNotEmpty()) return playlistTitle to out
            }

            // 3. 纯文本每行一首（兼容 `1. 晴天 - 周杰伦`、`晴天 / 周杰伦`、`晴天`）
            val queries = lines
                .filterNot { it.startsWith("#") || it.startsWith("//") }
                .mapNotNull { parseTextLine(it, preferArtistFirst = false) }
            return null to queries
        }

        private fun parseTextLine(rawLine: String, preferArtistFirst: Boolean): ParsedImportTrackQuery? {
            // 去除常见行首序号（如 "1. "、"01、"、"- "）
            val cleaned = rawLine
                .replace(Regex("^\\s*(?:\\d+[.、)）]\\s*|[-*•]\\s+)"), "")
                .trim()
            if (cleaned.isEmpty()) return null
            val separators = listOf(" - ", " — ", " – ", " / ", "\t", " -", "- ")
            for (sep in separators) {
                val idx = cleaned.indexOf(sep)
                if (idx > 0 && idx < cleaned.length - sep.length) {
                    val left = cleaned.substring(0, idx).trim()
                    val right = cleaned.substring(idx + sep.length).trim()
                    if (left.isNotEmpty() && right.isNotEmpty()) {
                        return if (preferArtistFirst) {
                            ParsedImportTrackQuery(title = right, artist = left)
                        } else {
                            ParsedImportTrackQuery(title = left, artist = right)
                        }
                    }
                }
            }
            return ParsedImportTrackQuery(title = cleaned)
        }
    }
}
