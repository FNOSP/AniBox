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
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 统一音乐数据仓库（单向依赖下层客户端，供音乐各页面与播放器消费）：
 * - 核心曲库/歌单/专辑/歌手/文件夹/收藏/历史/私人漫游 100% 走飞牛音乐 `/music/api/v1/...`；
 * - 在线日推/热歌、Web 端导入歌单、全网聚合搜歌与边听边存走服务器端 `/api/v1/music-online/...`；
 * - 内置缺失元数据自动补全管线：优先关联曲库/每日歌单、其次批量查 `/api/v1/music-online/detail`（及网易云回落），
 *   彻底消除飞牛播放历史中 `online:*` 空壳记录导致的「未知歌曲 / 未知艺术家」。
 */
class MusicRepository(
    context: Context,
    val apiClient: FnMusicApiClient = FnMusicApiClient(),
    val sessionStore: MusicSessionStore = MusicSessionStore(context),
    val onlineClient: MusicOnlineClient = MusicOnlineClient(context),
    val localPlaylists: LocalMusicPlaylistStore = LocalMusicPlaylistStore(context),
) {
    private val appContext = context.applicationContext
    private val knownMetaByGuid = ConcurrentHashMap<String, MusicTrack>()

    fun currentSession(): MusicSession? = sessionStore.load()

    fun isOnlineModeConfiguredLocally(): Boolean {
        MusicUiPreferences.ensureLoaded(appContext)
        return MusicUiPreferences.settings.value.onlineModeTermsAccepted && onlineClient.isPaired()
    }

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
        knownMetaByGuid.clear()
        MusicCoverCache.clearAll()
    }

    private fun indexKnownTracks(tracks: List<MusicTrack>) {
        tracks.forEach { t ->
            if (t.hasResolvedTitle) {
                knownMetaByGuid[t.guid] = t
            }
        }
    }

    private suspend fun enrichTracks(
        session: MusicSession?,
        tracks: List<MusicTrack>,
        playlists: List<MusicPlaylist> = emptyList(),
        dropUnresolvableEmpty: Boolean = false,
    ): List<MusicTrack> {
        if (tracks.isEmpty()) return emptyList()
        val hasMissing = tracks.any { !it.hasResolvedTitle || it.artist.isBlank() }
        if (!hasMissing) {
            indexKnownTracks(tracks)
            return tracks
        }

        // 若有空壳 online:* 记录，且飞牛存在每日推荐歌单，先顺手拉取其曲目入池（如 online:lx:wy:2082329068）
        if (session != null && session.isValid && tracks.any { !it.hasResolvedTitle && it.guid.startsWith("online:") }) {
            val dailyPl = playlists.firstOrNull { it.guid.startsWith("online:playlist:daily:", ignoreCase = true) }
            if (dailyPl != null) {
                apiClient.fetchPlaylistTracks(session, dailyPl.guid).onSuccess { (_, dailyList) ->
                    indexKnownTracks(dailyList)
                }
            }
        }

        val stillMissingGuids = tracks
            .filter { (!it.hasResolvedTitle || it.artist.isBlank()) && !knownMetaByGuid.containsKey(it.guid) }
            .map { it.guid }
            .distinct()

        val remoteDetails = if (stillMissingGuids.isNotEmpty()) {
            onlineClient.fetchTrackDetailsBatch(stillMissingGuids)
        } else {
            emptyMap()
        }

        val enriched = tracks.mapNotNull { orig ->
            if (orig.hasResolvedTitle && orig.artist.isNotBlank()) {
                return@mapNotNull orig
            }
            val ref = knownMetaByGuid[orig.guid] ?: remoteDetails[orig.guid]
            if (ref != null && ref.hasResolvedTitle) {
                orig.copy(
                    title = orig.title.ifBlank { ref.title },
                    artist = orig.artist.ifBlank { ref.artist },
                    artists = orig.artists.ifEmpty { ref.artists },
                    album = orig.album.ifBlank { ref.album },
                    coverId = orig.coverId.ifBlank { ref.coverId },
                    coverUrl = if (orig.coverId.isBlank() && orig.coverUrl.isBlank()) ref.coverUrl else orig.coverUrl,
                    durationMs = if (orig.durationMs > 0L) orig.durationMs else ref.durationMs,
                )
            } else if (dropUnresolvableEmpty && !orig.hasResolvedTitle) {
                null
            } else {
                orig
            }
        }
        indexKnownTracks(enriched)
        return enriched
    }

    suspend fun loadHomeSnapshot(): MusicHomeSnapshot = coroutineScope {
        val session = sessionStore.load()
        val allowOnline = isOnlineModeConfiguredLocally()
        val onlineStatusDef = async {
            if (allowOnline) onlineClient.probeStatus() else MusicOnlineStatus(ready = false, message = "未开启在线音乐模式")
        }
        val onlineHotDef = async {
            if (allowOnline) onlineClient.fetchHotTracks("热门华语").getOrDefault(emptyList()) else emptyList()
        }
        val onlinePlsDef = async {
            if (allowOnline) onlineClient.fetchImportedPlaylists().getOrDefault(emptyList()) else emptyList()
        }

        if (session == null || !session.isValid) {
            val st = onlineStatusDef.await()
            val hot = onlineHotDef.await()
            val onlinePls = onlinePlsDef.await()
            return@coroutineScope MusicHomeSnapshot(
                onlinePlaylists = onlinePls,
                onlineHotTracks = hot,
                onlineSourceReady = st.ready,
                onlineSourceLabel = st.message,
                onlinePluginCount = st.pluginCount,
                onlineNeteaseNickname = st.neteaseNickname,
                onlineEndpointUrl = st.endpointUrl,
            )
        }

        val roamDef = async { apiClient.roamStart(session).getOrNull()?.first }
        val recentDef = async { apiClient.fetchPlayHistory(session, page = 1, size = 30).getOrDefault(emptyList()) }
        val favDef = async { apiClient.fetchFavoriteTracks(session, page = 1, size = 40).getOrNull() }
        val albumsDef = async {
            apiClient.fetchAlbums(session, page = 1, size = 24, sort = "newTrackAddedAt,desc").getOrNull()
        }
        val playlistsDef = async { apiClient.fetchPlaylists(session).getOrDefault(emptyList()) }
        val artistsDef = async { apiClient.fetchArtists(session, page = 1, size = 24).getOrNull() }
        val tracksDef = async {
            apiClient.fetchTracks(session, page = 1, size = 40, sort = "createdAt,desc").getOrNull()
        }

        val favPair = favDef.await()
        val albumPair = albumsDef.await()
        val artistPair = artistsDef.await()
        val trackPair = tracksDef.await()
        val playlists = playlistsDef.await()
        val onlineSt = onlineStatusDef.await()
        val onlineHot = onlineHotDef.await()
        val onlinePls = onlinePlsDef.await()

        indexKnownTracks(favPair?.first.orEmpty())
        indexKnownTracks(trackPair?.first.orEmpty())
        indexKnownTracks(onlineHot)
        onlinePls.forEach { indexKnownTracks(it.preloadedTracks) }

        val rawRecent = recentDef.await()
        val cleanRecent = enrichTracks(
            session = session,
            tracks = rawRecent,
            playlists = playlists,
            dropUnresolvableEmpty = true,
        )
        val rawRoam = roamDef.await()
        val cleanRoam = rawRoam?.let {
            enrichTracks(session, listOf(it), playlists, dropUnresolvableEmpty = false).firstOrNull()
        }

        MusicHomeSnapshot(
            roamTrack = cleanRoam,
            recentTracks = cleanRecent,
            favoriteTracks = favPair?.first.orEmpty(),
            recentAlbums = albumPair?.first.orEmpty(),
            playlists = playlists,
            onlinePlaylists = onlinePls,
            artists = artistPair?.first.orEmpty(),
            allTracksPreview = trackPair?.first.orEmpty(),
            totalTracks = trackPair?.second ?: 0,
            totalAlbums = albumPair?.second ?: 0,
            totalArtists = artistPair?.second ?: 0,
            totalFavorites = favPair?.second ?: 0,
            onlineHotTracks = onlineHot,
            onlineSourceReady = onlineSt.ready,
            onlineSourceLabel = onlineSt.message,
            onlinePluginCount = onlineSt.pluginCount,
            onlineNeteaseNickname = onlineSt.neteaseNickname,
            onlineEndpointUrl = onlineSt.endpointUrl,
        )
    }

    suspend fun loadAllTracks(page: Int = 1, size: Int = 80): Result<Pair<List<MusicTrack>, Int>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchTracks(s, page = page, size = size).map { (list, total) ->
            indexKnownTracks(list)
            list to total
        }
    }

    suspend fun loadFavorites(): Result<List<MusicTrack>> {
        val localFavs = localPlaylists.snapshot().favorites.tracks
        val s = sessionStore.load()
        if (s == null || !s.isValid) {
            return Result.success(localFavs)
        }
        val remoteFavs = apiClient.fetchFavoriteTracks(s, page = 1, size = 200)
            .map { (list, _) -> enrichTracks(s, list, dropUnresolvableEmpty = false) }
            .getOrDefault(emptyList())
        val merged = (localFavs + remoteFavs).distinctBy { it.guid }
        return Result.success(merged)
    }

    suspend fun loadHistory(): Result<List<MusicTrack>> {
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        val playlists = apiClient.fetchPlaylists(s).getOrDefault(emptyList())
        return apiClient.fetchPlayHistory(s, page = 1, size = 80).map { list ->
            enrichTracks(s, list, playlists = playlists, dropUnresolvableEmpty = true)
        }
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

    suspend fun loadPlaylistDetail(playlist: MusicPlaylist): Result<Pair<MusicPlaylist?, List<MusicTrack>>> {
        if (playlist.guid == LocalMusicPlaylistStore.FAVORITES_GUID) {
            val favs = loadFavorites().getOrDefault(emptyList())
            return Result.success(playlist.copy(trackCount = favs.size) to favs)
        }
        if (LocalMusicPlaylistStore.isLocalPlaylistGuid(playlist.guid)) {
            val entry = localPlaylists.snapshot().findByGuid(playlist.guid)
            val resolved = entry?.toMusicPlaylist() ?: playlist
            return Result.success(resolved to (entry?.tracks ?: playlist.preloadedTracks))
        }
        if (playlist.guid.startsWith("rec_pl:")) {
            return onlineClient.fetchRecommendedPlaylistTracks(playlist.guid)
        }
        if (playlist.isOnlineImported) {
            return Result.success(playlist to playlist.preloadedTracks)
        }
        val s = sessionStore.load() ?: return Result.failure(IllegalStateException("请先登录飞牛音乐"))
        return apiClient.fetchPlaylistTracks(s, playlist.guid).map { (pl, list) ->
            pl to enrichTracks(s, list, dropUnresolvableEmpty = false)
        }
    }

    suspend fun loadRecommendedPlaylists(limit: Int = 18): Result<List<MusicPlaylist>> =
        onlineClient.fetchRecommendedPlaylists(limit)

    suspend fun importRemotePlaylistToLocal(input: String, customName: String = ""): Result<LocalMusicPlaylistEntry> {
        return onlineClient.importRemotePlaylist(input).map { remote ->
            val title = customName.trim().ifBlank { remote.name }
            localPlaylists.createPlaylist(
                name = title,
                description = remote.description.ifBlank { "外部链接导入歌单" },
                initialTracks = remote.preloadedTracks,
                coverUrl = remote.coverUrl.ifBlank { remote.coverId },
                isCustomImported = true,
            )
        }
    }

    suspend fun importCustomTextPlaylist(
        playlistName: String,
        rawText: String,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): Result<Pair<LocalMusicPlaylistEntry, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            val (suggested, queries) = LocalMusicPlaylistStore.parseCustomImportText(rawText)
            if (queries.isEmpty()) error("未识别到可导入的歌曲条目，请每行填写「歌名 - 歌手」或提供 M3U / JSON 文件")
            val total = queries.size.coerceAtMost(80)
            val capped = queries.take(total)
            val matched = mutableListOf<MusicTrack>()
            val session = sessionStore.load()
            for ((idx, item) in capped.withIndex()) {
                val direct = item.directTrack
                if (direct != null) {
                    matched.add(direct)
                    onProgress?.invoke(idx + 1, total)
                    continue
                }
                var pick: MusicTrack? = null
                if (session != null && session.isValid) {
                    val fnList = apiClient.searchAll(session, item.searchKeyword).getOrNull()?.first.orEmpty()
                    pick = fnList.firstOrNull {
                        it.displayTitle.contains(item.title, ignoreCase = true) ||
                            item.title.contains(it.displayTitle, ignoreCase = true)
                    } ?: fnList.firstOrNull()
                }
                if (pick == null && onlineClient.isPaired()) {
                    val onlineList = onlineClient.searchTracks(item.searchKeyword, count = 4).getOrDefault(emptyList())
                    pick = onlineList.firstOrNull {
                        it.displayTitle.contains(item.title, ignoreCase = true) ||
                            item.title.contains(it.displayTitle, ignoreCase = true)
                    } ?: onlineList.firstOrNull()
                }
                if (pick != null) matched.add(pick)
                onProgress?.invoke(idx + 1, total)
            }
            if (matched.isEmpty()) error("未能从飞牛曲库或在线音乐源匹配到任何歌曲，请确认连接状态")
            val finalName = playlistName.trim().ifBlank { suggested ?: "导入歌单" }
            val created = localPlaylists.createPlaylist(
                name = finalName,
                description = "自定义导入（匹配 ${matched.size}/$total 首）",
                initialTracks = matched,
                isCustomImported = true,
            )
            created to total
        }
    }

    suspend fun findFullVersionForTrial(track: MusicTrack): MusicTrack? =
        onlineClient.findFullTrackReplacement(track)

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
        val onlineDef = async {
            if (isOnlineModeConfiguredLocally()) {
                onlineClient.searchTracks(q)
            } else {
                Result.success(emptyList())
            }
        }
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

    suspend fun loadOnlineChannel(
        keyword: String,
        source: String = "",
        count: Int = 18,
    ): Result<List<MusicTrack>> = onlineClient.fetchChannelTracks(keyword, source, count)

    suspend fun loadOnlineDailyBySource(
        source: String = "netease",
        count: Int = 18,
    ): Result<List<MusicTrack>> = onlineClient.fetchDailyBySource(source, count)

    suspend fun saveOnlineTrackToNas(track: MusicTrack): Result<String> =
        onlineClient.saveTrackToNas(track)

    fun isTrackFavorite(track: MusicTrack?): Boolean {
        if (track == null) return false
        return track.isFavorite || localPlaylists.isFavorite(track.guid)
    }

    suspend fun toggleFavorite(track: MusicTrack): Result<Boolean> {
        val currentFav = isTrackFavorite(track)
        val next = !currentFav
        if (track.source != MusicTrackSource.FN_NAS) {
            localPlaylists.syncFavoriteState(track, next)
            return Result.success(next)
        }
        val s = sessionStore.load()
        if (s != null && s.isValid) {
            apiClient.setTrackFavorite(s, track.guid, next)
        }
        localPlaylists.syncFavoriteState(track, next)
        return Result.success(next)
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
        val track = if (relativeRoamId.isBlank()) {
            apiClient.roamStart(s).getOrNull()?.first
        } else {
            apiClient.roamNext(s, relativeRoamId).getOrNull()?.let { it.second ?: it.first }
        }
        return track?.let { enrichTracks(s, listOf(it), dropUnresolvableEmpty = false).firstOrNull() }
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
