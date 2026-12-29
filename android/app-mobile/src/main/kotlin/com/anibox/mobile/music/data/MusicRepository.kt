package com.anibox.mobile.music.data

import android.content.Context
import android.graphics.Bitmap
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicFolderEntry
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicLyricsDocument
import com.anibox.core.model.MusicPlaylist
import com.anibox.core.model.MusicSearchResult
import com.anibox.core.model.MusicSession
import com.anibox.core.model.MusicSysConfig
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.core.network.FnMusicApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * 统一音乐数据仓库（单向依赖下层客户端，供音乐各页面与播放器消费）：
 * - 核心曲库/歌单/专辑/歌手/文件夹/收藏/历史/私人漫游 100% 走飞牛音乐 `/music/api/v1/...`；
 * - 在线热歌与全网在线搜歌走服务器端 `/api/v1/music-online/...`（`MusicOnlineClient`）。
 */
class MusicRepository(
    context: Context,
    val apiClient: FnMusicApiClient = FnMusicApiClient(),
    val sessionStore: MusicSessionStore = MusicSessionStore(context),
    val onlineClient: MusicOnlineClient = MusicOnlineClient(context),
) {
    fun currentSession(): MusicSession? = sessionStore.load()

    suspend fun probeSysConfig(rawServer: String): Result<MusicSysConfig> =
        apiClient.fetchSysConfig(rawServer)

    suspend fun loginPassword(rawServer: String, username: String, password: String): Result<MusicSession> {
        val res = apiClient.loginPassword(rawServer, username, password, sessionStore.deviceId())
        res.onSuccess { sessionStore.save(it) }
        return res
    }

    suspend fun loginOAuthCode(rawServer: String, code: String): Result<MusicSession> {
        val res = apiClient.loginOAuthCode(rawServer, code, sessionStore.deviceId())
        res.onSuccess { sessionStore.save(it) }
        return res
    }

    fun logout() {
        sessionStore.clear()
        MusicCoverCache.clearAll()
    }

    suspend fun loadHomeSnapshot(): MusicHomeSnapshot = coroutineScope {
        val session = sessionStore.load()
        val onlineStatusDef = async { onlineClient.probeStatus() }
        val onlineHotDef = async { onlineClient.fetchHotTracks("热门华语").getOrDefault(emptyList()) }

        if (session == null || !session.isValid) {
            val st = onlineStatusDef.await()
            val hot = onlineHotDef.await()
            return@coroutineScope MusicHomeSnapshot(
                onlineHotTracks = hot,
                onlineSourceReady = st.ready,
                onlineSourceLabel = st.message,
            )
        }

        val roamDef = async { apiClient.roamStart(session).getOrNull()?.first }
        val recentDef = async { apiClient.fetchPlayHistory(session, page = 1, size = 24).getOrDefault(emptyList()) }
        val favDef = async { apiClient.fetchFavoriteTracks(session, page = 1, size = 40).getOrNull() }
        val albumsDef = async { apiClient.fetchAlbums(session, page = 1, size = 24).getOrNull() }
        val playlistsDef = async { apiClient.fetchPlaylists(session).getOrDefault(emptyList()) }
        val artistsDef = async { apiClient.fetchArtists(session, page = 1, size = 24).getOrNull() }
        val tracksDef = async { apiClient.fetchTracks(session, page = 1, size = 40).getOrNull() }

        val favPair = favDef.await()
        val albumPair = albumsDef.await()
        val artistPair = artistsDef.await()
        val trackPair = tracksDef.await()
        val onlineSt = onlineStatusDef.await()
        val onlineHot = onlineHotDef.await()

        MusicHomeSnapshot(
            roamTrack = roamDef.await(),
            recentTracks = recentDef.await(),
            favoriteTracks = favPair?.first.orEmpty(),
            recentAlbums = albumPair?.first.orEmpty(),
            playlists = playlistsDef.await(),
            artists = artistPair?.first.orEmpty(),
            allTracksPreview = trackPair?.first.orEmpty(),
            totalTracks = trackPair?.second ?: 0,
            totalAlbums = albumPair?.second ?: 0,
            totalArtists = artistPair?.second ?: 0,
            totalFavorites = favPair?.second ?: 0,
            onlineHotTracks = onlineHot,
            onlineSourceReady = onlineSt.ready,
            onlineSourceLabel = onlineSt.message,
        )
    }

    suspend fun loadAllTracks(page: Int = 1, size: Int = 80): Result<Pair<List<MusicTrack>, Int>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchTracks(s, page = page, size = size)
    }

    suspend fun loadFavorites(): Result<List<MusicTrack>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchFavoriteTracks(s, page = 1, size = 200).map { it.first }
    }

    suspend fun loadHistory(): Result<List<MusicTrack>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchPlayHistory(s, page = 1, size = 80)
    }

    suspend fun loadAlbums(): Result<List<MusicAlbum>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchAlbums(s, page = 1, size = 100).map { it.first }
    }

    suspend fun loadArtists(): Result<List<MusicArtist>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchArtists(s, page = 1, size = 100).map { it.first }
    }

    suspend fun loadPlaylists(): Result<List<MusicPlaylist>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchPlaylists(s)
    }

    suspend fun loadAlbumDetail(albumGuid: String): Result<Pair<MusicAlbum?, List<MusicTrack>>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchAlbumTracks(s, albumGuid)
    }

    suspend fun loadArtistDetail(artistGuid: String): Result<Triple<MusicArtist?, List<MusicAlbum>, List<MusicTrack>>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchArtistDetail(s, artistGuid)
    }

    suspend fun loadPlaylistDetail(playlistGuid: String): Result<Pair<MusicPlaylist?, List<MusicTrack>>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchPlaylistTracks(s, playlistGuid)
    }

    suspend fun loadFolderEntries(parentPath: String = ""): Result<List<MusicFolderEntry>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchFolderView(s, parentPath)
    }

    suspend fun search(query: String): MusicSearchResult = coroutineScope {
        val q = query.trim()
        if (q.isEmpty()) return@coroutineScope MusicSearchResult()
        val session = sessionStore.load()
        val fnDef = async {
            if (session != null && session.isValid) {
                apiClient.searchAll(session, q).getOrNull()
            } else {
                null
            }
        }
        val onlineDef = async { onlineClient.searchTracks(q) }
        val fn = fnDef.await()
        val onlineRes = onlineDef.await()
        MusicSearchResult(
            fnTracks = fn?.first.orEmpty(),
            fnAlbums = fn?.second.orEmpty(),
            fnArtists = fn?.third?.first.orEmpty(),
            fnPlaylists = fn?.third?.second.orEmpty(),
            onlineTracks = onlineRes.getOrDefault(emptyList()),
            onlineError = onlineRes.exceptionOrNull()?.message,
        )
    }

    suspend fun toggleFavorite(track: MusicTrack): Result<Boolean> {
        if (track.source != MusicTrackSource.FN_NAS) {
            return Result.failure(IllegalStateException("仅飞牛音乐曲库支持云端红心收藏"))
        }
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        val next = !track.isFavorite
        return apiClient.setTrackFavorite(s, track.guid, next).map { next }
    }

    suspend fun loadLyrics(track: MusicTrack): MusicLyricsDocument {
        return when (track.source) {
            MusicTrackSource.FN_NAS -> {
                val s = sessionStore.load() ?: return MusicLyricsDocument()
                apiClient.fetchLyrics(s, track.guid).getOrDefault(MusicLyricsDocument())
            }
            MusicTrackSource.ONLINE_SERVER -> {
                onlineClient.fetchLyrics(track).getOrDefault(MusicLyricsDocument())
            }
        }
    }

    suspend fun nextRoamTrack(relativeRoamId: String): MusicTrack? {
        val s = sessionStore.load() ?: return null
        return if (relativeRoamId.isBlank()) {
            apiClient.roamStart(s).getOrNull()?.first
        } else {
            apiClient.roamNext(s, relativeRoamId).getOrNull()?.let { it.second ?: it.first }
        }
    }

    suspend fun reportTrackPlay(track: MusicTrack) {
        if (track.source != MusicTrackSource.FN_NAS) return
        val s = sessionStore.load() ?: return
        apiClient.reportTrackPlay(s, track.guid)
    }

    fun resolvePlayableUrl(track: MusicTrack): Pair<String, Map<String, String>> {
        return when (track.source) {
            MusicTrackSource.FN_NAS -> {
                val s = sessionStore.load()
                if (s == null || !s.isValid) "" to emptyMap()
                else apiClient.buildStreamUrl(s.normalizedServer, track.guid) to apiClient.buildAuthHeaders(s.musicToken)
            }
            MusicTrackSource.ONLINE_SERVER -> {
                onlineClient.buildStreamUrl(track) to mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android) AniBoxMusic/1.0")
            }
        }
    }

    suspend fun loadCoverBitmap(coverIdOrUrl: String, sizePx: Int = 500): Pair<Bitmap?, MusicCoverPalette> =
        withContext(Dispatchers.IO) {
            val trimmed = coverIdOrUrl.trim()
            if (trimmed.isEmpty()) return@withContext null to MusicCoverPalette()
            val s = sessionStore.load()
            val cacheKey = "${s?.normalizedServer.orEmpty()}|$trimmed|$sizePx"
            val cachedBmp = MusicCoverCache.getBitmap(cacheKey)
            if (cachedBmp != null) {
                return@withContext cachedBmp to MusicCoverCache.extractPalette(cacheKey, cachedBmp)
            }
            val bytes = apiClient.fetchCoverBytes(
                server = s?.normalizedServer.orEmpty(),
                token = s?.musicToken.orEmpty(),
                coverIdOrUrl = trimmed,
                size = sizePx,
            ) ?: return@withContext null to MusicCoverPalette()
            val bmp = MusicCoverCache.decodeSampled(bytes, sizePx)
                ?: return@withContext null to MusicCoverPalette()
            MusicCoverCache.putBitmap(cacheKey, bmp)
            val palette = MusicCoverCache.extractPalette(cacheKey, bmp)
            bmp to palette
        }
}
