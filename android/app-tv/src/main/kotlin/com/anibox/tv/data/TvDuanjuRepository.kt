package com.anibox.tv.data

import android.content.Context
import com.anibox.core.model.AppErrorReporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * TV 端短剧数据仓库：
 * - 复用 TvNasServiceClient（手机端扫码同步的 NAS 地址与 ABK1 授权码），直连 Web 端 `/api/v1/duanju/...`；
 * - 完整支持状态探测、推荐/热榜/新剧/今日上新/分类库、多维筛选、搜索、选集、关联季与下一集预热；
 * - 本地持久化收藏与观看历史（含精确断点续播秒数），通过 StateFlow 驱动大屏界面实时同步。
 */
class TvDuanjuRepository(
    context: Context,
    private val nasClient: TvNasServiceClient = TvNasServiceClient(context),
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _status = MutableStateFlow<TvDuanjuStatusSnapshot?>(null)
    val status: StateFlow<TvDuanjuStatusSnapshot?> = _status.asStateFlow()

    private val _favorites = MutableStateFlow(readList(KEY_FAVS))
    val favorites: StateFlow<List<TvDuanjuItem>> = _favorites.asStateFlow()

    private val _recents = MutableStateFlow(readList(KEY_RECENTS))
    val recents: StateFlow<List<TvDuanjuItem>> = _recents.asStateFlow()

    private fun hasNasCredentials(config: TvNasIptvPrefs): Boolean =
        config.nasBaseUrl.isNotBlank() && config.nasAuthCode.isNotBlank()

    suspend fun probeStatus(config: TvNasIptvPrefs): TvDuanjuStatusSnapshot = withContext(Dispatchers.IO) {
        if (!hasNasCredentials(config)) {
            val snap = TvDuanjuStatusSnapshot(
                state = TvDuanjuAccessState.UNPAIRED,
                message = "请使用 AniBox 手机端扫一扫，同步 NAS 增强服务后即可直连 Web 端短剧",
            )
            _status.value = snap
            return@withContext snap
        }
        val snap = runCatching {
            val root = nasClient.duanjuSignedRequest(
                rawBase = config.nasBaseUrl,
                authCode = config.nasAuthCode,
                method = "GET",
                path = "/api/v1/duanju/status",
                timeoutMs = 8_000L,
            )
            TvDuanjuProtocolParser.parseStatus(root.toString())
        }.getOrElse { err ->
            val msg = err.message.orEmpty().ifBlank { "无法连接 Web 端红果短剧服务" }
            AppErrorReporter.reportThrowable("TV短剧网络", msg, err)
            TvDuanjuStatusSnapshot(
                state = TvDuanjuAccessState.ERROR,
                message = msg,
            )
        }
        _status.value = snap
        snap
    }

    suspend fun fetchFeed(
        config: TvNasIptvPrefs,
        mode: TvDuanjuFeedMode,
        genre: TvDuanjuGenre,
        filters: Map<String, String>,
        query: String,
        offset: Int = 0,
    ): Result<TvDuanjuPageResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(hasNasCredentials(config)) { "尚未同步 AniBox NAS 服务配置" }
            val q = linkedMapOf<String, String>()
            val path: String
            if (query.isNotBlank()) {
                path = "/api/v1/duanju/search"
                q["q"] = query.trim()
                q["limit"] = "30"
            } else {
                when (mode) {
                    TvDuanjuFeedMode.RECOMMEND -> {
                        path = "/api/v1/duanju/rank"
                        q["board"] = "recommend"
                        q["limit"] = "36"
                    }
                    TvDuanjuFeedMode.HOT -> {
                        path = "/api/v1/duanju/rank"
                        q["board"] = "hot"
                        q["limit"] = "36"
                    }
                    TvDuanjuFeedMode.NEW -> {
                        path = "/api/v1/duanju/rank"
                        q["board"] = "new"
                        q["limit"] = "36"
                    }
                    TvDuanjuFeedMode.LATEST -> {
                        path = "/api/v1/duanju/latest"
                        q["genre"] = genre.apiValue
                        q["only_today"] = "true"
                        q["limit"] = "36"
                    }
                    else -> {
                        path = "/api/v1/duanju/browse"
                        q["genre"] = genre.apiValue
                        q["limit"] = "36"
                        filters.forEach { (k, v) -> if (v.isNotBlank()) q[k] = v }
                    }
                }
            }
            if (offset > 0) q["offset"] = offset.toString()

            val root = nasClient.duanjuSignedRequest(
                rawBase = config.nasBaseUrl,
                authCode = config.nasAuthCode,
                method = "GET",
                path = path,
                query = q,
                timeoutMs = 20_000L,
            )
            TvDuanjuProtocolParser.parsePageResult(config.nasBaseUrl, config.nasAuthCode, root.toString())
        }
    }

    suspend fun fetchFilters(
        config: TvNasIptvPrefs,
        genre: TvDuanjuGenre,
    ): List<TvDuanjuFilterRow> = withContext(Dispatchers.IO) {
        if (!hasNasCredentials(config)) return@withContext TvDuanjuProtocolParser.parseFilterRows(null)
        val root = runCatching {
            nasClient.duanjuSignedRequest(
                rawBase = config.nasBaseUrl,
                authCode = config.nasAuthCode,
                method = "GET",
                path = "/api/v1/duanju/filters",
                query = mapOf("genre" to genre.apiValue),
                timeoutMs = 15_000L,
            )
        }.getOrNull()
        TvDuanjuProtocolParser.parseFilterRows(root?.toString())
    }

    suspend fun fetchDetail(
        config: TvNasIptvPrefs,
        drama: TvDuanjuItem,
    ): Result<TvDuanjuDetailResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(hasNasCredentials(config)) { "尚未同步 AniBox NAS 服务配置" }
            val root = nasClient.duanjuSignedRequest(
                rawBase = config.nasBaseUrl,
                authCode = config.nasAuthCode,
                method = "GET",
                path = "/api/v1/duanju/episodes",
                query = mapOf("series_id" to drama.seriesId),
                timeoutMs = 20_000L,
            )
            TvDuanjuProtocolParser.parseDetailResult(config.nasBaseUrl, config.nasAuthCode, drama, root.toString())
        }
    }

    suspend fun fetchSeasons(
        config: TvNasIptvPrefs,
        seriesId: String,
        title: String,
        copyright: String,
    ): List<TvDuanjuSeasonLink> = withContext(Dispatchers.IO) {
        if (!hasNasCredentials(config)) return@withContext emptyList()
        runCatching {
            val q = linkedMapOf("series_id" to seriesId)
            if (title.isNotBlank()) q["title"] = title
            if (copyright.isNotBlank()) q["copyright"] = copyright
            val root = nasClient.duanjuSignedRequest(
                rawBase = config.nasBaseUrl,
                authCode = config.nasAuthCode,
                method = "GET",
                path = "/api/v1/duanju/seasons",
                query = q,
                timeoutMs = 15_000L,
            )
            TvDuanjuProtocolParser.parseSeasons(config.nasBaseUrl, config.nasAuthCode, seriesId, root.toString())
        }.getOrDefault(emptyList())
    }

    suspend fun prewarmVid(config: TvNasIptvPrefs, vid: String) = withContext(Dispatchers.IO) {
        if (!hasNasCredentials(config) || vid.isBlank()) return@withContext
        runCatching {
            nasClient.duanjuSignedRequest(
                rawBase = config.nasBaseUrl,
                authCode = config.nasAuthCode,
                method = "GET",
                path = "/api/v1/duanju/prewarm",
                query = mapOf("vid" to vid.trim()),
                timeoutMs = 15_000L,
            )
        }
    }

    // ───────────────────────── 本地收藏与精准断点观看记录 ─────────────────────────

    fun toggleFavorite(drama: TvDuanjuItem): Boolean {
        val prev = _favorites.value
        val added: Boolean
        val next = if (prev.any { it.seriesId == drama.seriesId }) {
            added = false
            prev.filterNot { it.seriesId == drama.seriesId }
        } else {
            added = true
            listOf(drama.copy(updatedAt = System.currentTimeMillis())) + prev
        }
        saveList(KEY_FAVS, next)
        _favorites.value = next
        return added
    }

    fun recordRecent(
        drama: TvDuanjuItem,
        epIndex: Int,
        epTitle: String = "",
        positionSec: Double = 0.0,
        durationSec: Double = 0.0,
    ) {
        val prev = _recents.value
        val existing = prev.firstOrNull { it.seriesId == drama.seriesId }
        val sameEp = existing != null && existing.lastEpIndex == epIndex
        val keepPos = when {
            positionSec > 1.0 -> positionSec
            sameEp -> existing.lastPositionSec
            else -> 0.0
        }
        val keepDur = when {
            durationSec > 1.0 -> durationSec
            sameEp -> existing.lastDurationSec
            else -> 0.0
        }
        val updated = drama.copy(
            coverUrl = drama.coverUrl.ifBlank { existing?.coverUrl.orEmpty() },
            title = drama.title.ifBlank { existing?.title.orEmpty() },
            category = drama.category.ifBlank { existing?.category.orEmpty() },
            episodeCount = drama.episodeCount.coerceAtLeast(existing?.episodeCount ?: 0),
            lastEpIndex = epIndex,
            lastEpTitle = epTitle.ifBlank { "第 ${epIndex + 1} 集" },
            lastPositionSec = keepPos,
            lastDurationSec = keepDur,
            updatedAt = System.currentTimeMillis(),
        )
        val next = (listOf(updated) + prev.filterNot { it.seriesId == drama.seriesId }).take(MAX_RECENTS)
        saveList(KEY_RECENTS, next)
        _recents.value = next
    }

    fun updateRecentEpisode(seriesId: String, epIndex: Int, epTitle: String = "") {
        val prev = _recents.value
        val target = prev.firstOrNull { it.seriesId == seriesId } ?: return
        val updated = target.copy(
            lastEpIndex = epIndex,
            lastEpTitle = epTitle.ifBlank { "第 ${epIndex + 1} 集" },
            lastPositionSec = 0.0,
            lastDurationSec = 0.0,
            updatedAt = System.currentTimeMillis(),
        )
        val next = (listOf(updated) + prev.filterNot { it.seriesId == seriesId }).take(MAX_RECENTS)
        saveList(KEY_RECENTS, next)
        _recents.value = next
    }

    fun updateRecentProgress(
        seriesId: String,
        epIndex: Int,
        epTitle: String,
        positionSec: Double,
        durationSec: Double,
    ) {
        val prev = _recents.value
        val target = prev.firstOrNull { it.seriesId == seriesId } ?: return
        val safePos = positionSec.takeIf { it.isFinite() && it >= 0.0 } ?: target.lastPositionSec
        val safeDur = durationSec.takeIf { it.isFinite() && it > 0.0 } ?: target.lastDurationSec
        val updated = target.copy(
            lastEpIndex = epIndex,
            lastEpTitle = epTitle.ifBlank { target.lastEpTitle.ifBlank { "第 ${epIndex + 1} 集" } },
            lastPositionSec = safePos,
            lastDurationSec = safeDur,
            updatedAt = System.currentTimeMillis(),
        )
        val next = (listOf(updated) + prev.filterNot { it.seriesId == seriesId }).take(MAX_RECENTS)
        saveList(KEY_RECENTS, next)
        _recents.value = next
    }

    fun clearRecents() {
        saveList(KEY_RECENTS, emptyList())
        _recents.value = emptyList()
    }

    private fun readList(key: String): List<TvDuanjuItem> {
        val raw = prefs.getString(key, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { TvDuanjuItem.fromStoredJson(it) }?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveList(key: String, list: List<TvDuanjuItem>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    private companion object {
        const val PREFS_NAME = "anibox_tv_duanju_v1"
        const val KEY_FAVS = "favs_v1"
        const val KEY_RECENTS = "recents_v1"
        const val MAX_RECENTS = 60
    }
}
