package com.anibox.mobile.music.data

import android.content.Context
import com.anibox.core.model.MusicArtistRef
import com.anibox.core.model.MusicAudioSpec
import com.anibox.core.model.MusicLyricsDocument
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.core.network.FnMusicApiClient
import com.anibox.mobile.ui.profile.NasServiceConfig
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class MusicOnlineStatus(
    val ready: Boolean = false,
    val paired: Boolean = false,
    val provider: String = "",
    val source: String = "",
    val quality: String = "",
    val message: String = "",
)

/**
 * 服务器端在线音乐源客户端：
 * - 所有在线搜歌、热榜、封面代理、LRC 歌词与防盗链音频流均经由 AniBox NAS 服务端（`/api/v1/music-online/...`）提供；
 * - 复用 `NasServiceStore` 的 ABK1_ 签名协议，流/封面 URL 附带 `?token=` 供 Media3 与图片缓存直连。
 */
class MusicOnlineClient(context: Context) {
    private val nasStore = NasServiceStore(context.applicationContext)

    fun isPaired(): Boolean = nasStore.load().isPairedReady()

    fun buildStreamUrl(track: MusicTrack): String {
        val cfg = nasStore.load()
        if (!cfg.isPairedReady()) return ""
        val base = cfg.normalizedBaseUrl()
        val id = track.onlineUrlId.ifBlank { track.guid.removePrefix("online:") }
        val src = track.onlineSourcePlatform.ifBlank { "netease" }
        val tok = urlEncode(cfg.authCode.trim())
        return "$base/api/v1/music-online/stream?id=${urlEncode(id)}&source=${urlEncode(src)}&token=$tok"
    }

    fun buildCoverUrl(cfg: NasServiceConfig, picId: String, source: String, directCover: String): String {
        if (directCover.startsWith("http://") || directCover.startsWith("https://")) return directCover
        if (picId.isBlank() || !cfg.isPairedReady()) return ""
        val base = cfg.normalizedBaseUrl()
        val tok = urlEncode(cfg.authCode.trim())
        return "$base/api/v1/music-online/cover?picId=${urlEncode(picId)}&source=${urlEncode(source)}&size=500&token=$tok"
    }

    suspend fun probeStatus(): MusicOnlineStatus = withContext(Dispatchers.IO) {
        val cfg = nasStore.load()
        if (!cfg.isPairedReady()) {
            return@withContext MusicOnlineStatus(
                ready = false,
                paired = false,
                message = "请在「我的 → NAS 增强服务」配对服务端以启用在线音乐源",
            )
        }
        nasStore.musicOnlineSignedGet("/api/v1/music-online/status", timeoutMs = 6_000, cfg = cfg).fold(
            onSuccess = { data ->
                val enabled = data.optBoolean("enabled", false)
                val provider = data.optString("provider", "gdstudio")
                val source = data.optString("source", "netease")
                val quality = data.optString("quality", "320")
                MusicOnlineStatus(
                    ready = enabled,
                    paired = true,
                    provider = provider,
                    source = source,
                    quality = quality,
                    message = if (enabled) "服务端在线源已就绪（$source · ${quality}k）" else "请在 Web 端开启在线音乐源",
                )
            },
            onFailure = { err ->
                val raw = err.message.orEmpty()
                val friendly = when {
                    raw.contains("HTTP 404") || raw.contains("404") ->
                        "NAS 服务端尚未升级至含在线音乐源的新版 fpk"
                    raw.contains("HTTP 401") || raw.contains("401") ->
                        "NAS 授权码已失效，请在设置中重新配对"
                    raw.contains("timed out", ignoreCase = true) || raw.contains("Timeout", ignoreCase = true) ->
                        "连接 NAS 在线音乐源超时"
                    else -> "在线音乐源暂不可用"
                }
                MusicOnlineStatus(
                    ready = false,
                    paired = true,
                    message = friendly,
                )
            },
        )
    }

    suspend fun fetchHotTracks(query: String = "热门华语"): Result<List<MusicTrack>> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = nasStore.load()
            if (!cfg.isPairedReady()) return@runCatching emptyList()
            val data = nasStore.musicOnlineSignedGet(
                path = "/api/v1/music-online/hot",
                query = mapOf("q" to query),
                timeoutMs = 15_000,
                cfg = cfg,
            ).getOrThrow()
            parseTracks(cfg, data.optJSONArray("list"))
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
            if (!cfg.isPairedReady()) error("未配对 AniBox NAS 增强服务")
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
            parseTracks(cfg, data.optJSONArray("list"))
        }
    }

    suspend fun fetchLyrics(track: MusicTrack): Result<MusicLyricsDocument> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = nasStore.load()
            if (!cfg.isPairedReady()) return@runCatching MusicLyricsDocument()
            val id = track.onlineLyricId.ifBlank { track.guid.removePrefix("online:") }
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
            out += MusicTrack(
                guid = "online:$src:$id",
                title = title,
                artist = artistText,
                artists = artistRefs,
                album = o.optString("album", "").trim(),
                coverId = picId,
                coverUrl = buildCoverUrl(cfg, picId, src, directCover),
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

    private fun urlEncode(v: String): String = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
}
