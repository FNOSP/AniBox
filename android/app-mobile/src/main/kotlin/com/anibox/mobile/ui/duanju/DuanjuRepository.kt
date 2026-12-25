package com.anibox.mobile.ui.duanju

import android.content.Context
import com.anibox.mobile.ui.profile.NasServiceConfig
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 手机端红果短剧数据仓库（经 ABK1_ 签名链路直连 NAS `/api/v1/duanju/...`）。
 */
class DuanjuRepository(private val context: Context) {
    private val nasStore = NasServiceStore(context)
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun buildImgProxyUrl(cfg: NasServiceConfig, raw: String): String {
        val u = raw.trim()
        if (u.isEmpty()) return ""
        val base = cfg.normalizedBaseUrl()
        val tok = URLEncoder.encode(cfg.authCode.trim(), "UTF-8")
        return when {
            u.startsWith("/api/v1/duanju/img?") -> "$base$u&token=$tok"
            u.startsWith("/img?") -> "$base/api/v1/duanju$u&token=$tok"
            u.startsWith("http://") || u.startsWith("https://") -> {
                if (u.startsWith("$base/api/v1/duanju/img")) u
                else "$base/api/v1/duanju/img?url=${URLEncoder.encode(u, "UTF-8")}&token=$tok"
            }
            else -> u
        }
    }

    fun buildStreamUrl(cfg: NasServiceConfig, vid: String): String {
        val base = cfg.normalizedBaseUrl()
        val tok = URLEncoder.encode(cfg.authCode.trim(), "UTF-8")
        val v = URLEncoder.encode(vid.trim(), "UTF-8")
        return "$base/api/v1/duanju/stream?vid=$v&quality=best&token=$tok"
    }

    private fun parseDramaItem(cfg: NasServiceConfig, o: JSONObject): DuanjuDramaItem? {
        val sid = o.optString("series_id", "").trim()
        if (sid.isEmpty()) return null
        val rawCover = listOf(
            o.optString("cover", ""),
            o.optString("thumb", ""),
            o.optString("thumb_url", ""),
            o.optString("poster", ""),
        ).firstOrNull { it.isNotBlank() }.orEmpty()
        val tagsList = mutableListOf<String>()
        val tagsArr = o.optJSONArray("tags")
        if (tagsArr != null) {
            for (i in 0 until tagsArr.length()) {
                val t = tagsArr.optString(i, "").trim()
                if (t.isNotEmpty()) tagsList.add(t)
            }
        }
        val cat = o.optString("category", "").trim()
        if (tagsList.isEmpty() && cat.isNotEmpty()) {
            cat.split(',', '，', '/', ' ').map { it.trim() }.filter { it.isNotEmpty() }.forEach { tagsList.add(it) }
        }
        val epCount = sequenceOf(
            o.optInt("episode_count", 0),
            o.optInt("total_episodes", 0),
            o.optInt("serial_count", 0),
        ).firstOrNull { it > 0 } ?: 0
        val scoreStr = o.opt("score")?.toString()?.trim()?.takeIf { it != "null" && it.isNotEmpty() }.orEmpty()
        val intro = o.optString("intro", "").ifBlank { o.optString("abstract", "") }.trim()
        return DuanjuDramaItem(
            seriesId = sid,
            title = o.optString("title", "").trim(),
            coverUrl = buildImgProxyUrl(cfg, rawCover),
            intro = intro,
            category = cat,
            tags = tagsList,
            score = scoreStr,
            episodeCount = epCount,
            status = o.optString("status", "").trim(),
            copyright = o.optString("copyright", "").trim(),
        )
    }

    suspend fun probeStatus(): DuanjuStatusSnapshot = withContext(Dispatchers.IO) {
        val cfg = nasStore.load()
        if (!cfg.isPairedReady()) {
            return@withContext DuanjuStatusSnapshot(
                state = DuanjuAccessState.UNPAIRED,
                message = "连接 AniBox NAS 增强服务即可浏览和播放红果短剧",
            )
        }
        if (!cfg.useDuanju) {
            return@withContext DuanjuStatusSnapshot(
                state = DuanjuAccessState.DISABLED,
                message = "已在 NAS 增强服务中关闭短剧接入",
                localFlagDisabled = true,
            )
        }
        nasStore.duanjuSignedGet("/api/v1/duanju/status", timeoutMs = 8_000).fold(
            onSuccess = { root ->
                val data = root.optJSONObject("data") ?: root
                val enabled = data.optBoolean("enabled", false)
                val running = data.optBoolean("running", false)
                val updating = data.optBoolean("updating", false)
                val phase = data.optString("updatePhase", "")
                val ver = data.optString("version", "")
                when {
                    running -> DuanjuStatusSnapshot(
                        state = DuanjuAccessState.READY,
                        version = ver,
                    )
                    updating -> DuanjuStatusSnapshot(
                        state = DuanjuAccessState.INITIALIZING,
                        message = phase.ifBlank { "NAS 红果内核更新中，请稍候" },
                        version = ver,
                        updating = true,
                        updatePhase = phase,
                    )
                    enabled -> DuanjuStatusSnapshot(
                        state = DuanjuAccessState.INITIALIZING,
                        message = "NAS 红果引擎启动中，请稍候刷新",
                        version = ver,
                    )
                    else -> DuanjuStatusSnapshot(
                        state = DuanjuAccessState.DISABLED,
                        message = "NAS 端红果引擎未开启，请在飞牛 Web 设置开启",
                        version = ver,
                    )
                }
            },
            onFailure = { e ->
                DuanjuStatusSnapshot(
                    state = DuanjuAccessState.ERROR,
                    message = e.message ?: "无法连接 NAS 红果引擎",
                )
            },
        )
    }

    suspend fun fetchFeed(
        mode: DuanjuFeedMode,
        genre: DuanjuGenre,
        filters: Map<String, String>,
        query: String,
        offset: Int = 0,
    ): Result<DuanjuPageResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = nasStore.load()
            val q = linkedMapOf<String, String>()
            val path: String
            if (query.isNotBlank()) {
                path = "/api/v1/duanju/search"
                q["q"] = query.trim()
                q["limit"] = "30"
            } else {
                when (mode) {
                    DuanjuFeedMode.RECOMMEND -> {
                        path = "/api/v1/duanju/rank"
                        q["board"] = "recommend"
                        q["limit"] = "36"
                    }
                    DuanjuFeedMode.HOT -> {
                        path = "/api/v1/duanju/rank"
                        q["board"] = "hot"
                        q["limit"] = "36"
                    }
                    DuanjuFeedMode.NEW -> {
                        path = "/api/v1/duanju/rank"
                        q["board"] = "new"
                        q["limit"] = "36"
                    }
                    DuanjuFeedMode.LATEST -> {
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

            val root = nasStore.duanjuSignedGet(path, query = q, timeoutMs = 20_000).getOrThrow()
            val arr = root.optJSONArray("results") ?: root.optJSONArray("items") ?: JSONArray()
            val out = mutableListOf<DuanjuDramaItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                parseDramaItem(cfg, obj)?.let { out.add(it) }
            }
            DuanjuPageResult(
                items = out,
                hasMore = root.optBoolean("has_more", false),
                nextOffset = root.optInt("next_offset", 0),
            )
        }
    }

    private fun mapFilterKey(raw: String): String = when (raw.trim().lowercase()) {
        "theme", "category_dim_theme" -> "theme"
        "setting", "role", "category_dim_role" -> "setting"
        "background", "epoch", "category_dim_epoch" -> "background"
        "sort" -> "sort"
        "gender" -> "gender"
        "days", "online_time" -> "days"
        "status", "creation_status" -> "status"
        else -> raw.trim()
    }

    private fun defaultFilterName(key: String): String = when (key) {
        "theme" -> "题材"
        "setting" -> "设定"
        "background" -> "背景"
        "sort" -> "排序"
        "gender" -> "频道"
        "days" -> "上线时间"
        "status" -> "状态"
        else -> key
    }

    suspend fun fetchFilters(genre: DuanjuGenre): List<DuanjuFilterRow> = withContext(Dispatchers.IO) {
        val parsed = nasStore.duanjuSignedGet(
            "/api/v1/duanju/filters",
            query = mapOf("genre" to genre.apiValue),
            timeoutMs = 15_000,
        ).fold(
            onSuccess = { root ->
                val rows = root.optJSONArray("rows") ?: return@fold emptyList()
                val out = mutableListOf<DuanjuFilterRow>()
                val seenKeys = hashSetOf<String>()
                for (i in 0 until rows.length()) {
                    val r = rows.optJSONObject(i) ?: continue
                    val rawKey = listOf(
                        r.optString("type", ""),
                        r.optString("key", ""),
                        r.optString("field", ""),
                    ).firstOrNull { it.isNotBlank() }.orEmpty()
                    val key = mapFilterKey(rawKey)
                    if (key.isEmpty() || !seenKeys.add(key)) continue
                    val name = listOf(
                        r.optString("row_name", ""),
                        r.optString("name", ""),
                        r.optString("label", ""),
                    ).firstOrNull { it.isNotBlank() } ?: defaultFilterName(key)
                    val optsArr = r.optJSONArray("items") ?: r.optJSONArray("options") ?: continue
                    val opts = mutableListOf<DuanjuFilterOption>()
                    val seenVals = hashSetOf<String>()
                    for (j in 0 until optsArr.length()) {
                        val raw = optsArr.opt(j)
                        if (raw is String && raw.isNotBlank()) {
                            if (seenVals.add(raw)) opts.add(DuanjuFilterOption(raw, raw))
                        } else if (raw is JSONObject) {
                            val idStr = raw.opt("id")?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }.orEmpty()
                            val valStr = raw.optString("value", "").trim()
                            val nameStr = raw.optString("name", "").trim()
                            val labelStr = raw.optString("label", "").trim()
                            val v = listOf(valStr, idStr, nameStr).firstOrNull { it.isNotBlank() }.orEmpty()
                            val l = listOf(labelStr, nameStr, valStr, idStr).firstOrNull { it.isNotBlank() }.orEmpty()
                            if (v.isNotBlank() && l.isNotBlank() && l != "全部" && seenVals.add(v)) {
                                opts.add(DuanjuFilterOption(v, l))
                            }
                        }
                    }
                    if (opts.isNotEmpty()) {
                        out.add(DuanjuFilterRow(key, name, opts))
                    }
                }
                out
            },
            onFailure = { emptyList() },
        ).toMutableList()

        // 对齐上游 hongguo-web：若服务端未返回上线时间/排序维度，补充常用快选行
        if (parsed.none { it.key == "days" }) {
            parsed.add(
                DuanjuFilterRow(
                    key = "days",
                    name = "时间",
                    options = listOf(
                        DuanjuFilterOption("7", "7天内"),
                        DuanjuFilterOption("14", "14天内"),
                        DuanjuFilterOption("30", "30天内"),
                        DuanjuFilterOption("90", "90天内"),
                    ),
                ),
            )
        }
        if (parsed.none { it.key == "sort" }) {
            parsed.add(
                DuanjuFilterRow(
                    key = "sort",
                    name = "排序",
                    options = listOf(
                        DuanjuFilterOption("online_time", "最新"),
                        DuanjuFilterOption("hot_score", "最热"),
                    ),
                ),
            )
        }
        parsed
    }

    suspend fun fetchDetail(drama: DuanjuDramaItem): Result<DuanjuDetailResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = nasStore.load()
            val root = nasStore.duanjuSignedGet(
                "/api/v1/duanju/episodes",
                query = mapOf("series_id" to drama.seriesId),
                timeoutMs = 20_000,
            ).getOrThrow()
            val metaObj = root.optJSONObject("meta")
            val parsedMeta = metaObj?.let { parseDramaItem(cfg, it) }
            val merged = if (parsedMeta != null) {
                drama.copy(
                    title = parsedMeta.title.ifBlank { drama.title },
                    coverUrl = parsedMeta.coverUrl.ifBlank { drama.coverUrl },
                    intro = parsedMeta.intro.ifBlank { drama.intro },
                    category = parsedMeta.category.ifBlank { drama.category },
                    tags = parsedMeta.tags.ifEmpty { drama.tags },
                    score = parsedMeta.score.ifBlank { drama.score },
                    status = parsedMeta.status.ifBlank { drama.status },
                    copyright = parsedMeta.copyright.ifBlank { drama.copyright },
                )
            } else {
                drama
            }
            val epsArr = root.optJSONArray("episodes") ?: JSONArray()
            val eps = mutableListOf<DuanjuEpisodeItem>()
            for (i in 0 until epsArr.length()) {
                val e = epsArr.optJSONObject(i) ?: continue
                val vid = e.optString("vid", "").trim()
                if (vid.isEmpty()) continue
                val idx = e.optInt("index", i + 1).let { if (it > 0) it else i + 1 }
                val rawTitle = e.optString("title", "").trim()
                val label = if (rawTitle.isEmpty() || Regex("^第?\\s*\\d+\\s*集?$").matches(rawTitle)) {
                    "第 $idx 集"
                } else {
                    rawTitle
                }
                eps.add(
                    DuanjuEpisodeItem(
                        index = idx,
                        vid = vid,
                        title = label,
                        duration = e.optInt("duration", 0),
                        streamUrl = buildStreamUrl(cfg, vid),
                    ),
                )
            }
            DuanjuDetailResult(
                drama = merged.copy(episodeCount = eps.size.coerceAtLeast(merged.episodeCount)),
                episodes = eps,
            )
        }
    }

    suspend fun fetchSeasons(seriesId: String, title: String, copyright: String): List<DuanjuSeasonLink> =
        withContext(Dispatchers.IO) {
            val cfg = nasStore.load()
            val q = linkedMapOf("series_id" to seriesId)
            if (title.isNotBlank()) q["title"] = title
            if (copyright.isNotBlank()) q["copyright"] = copyright
            nasStore.duanjuSignedGet("/api/v1/duanju/seasons", query = q, timeoutMs = 15_000).fold(
                onSuccess = { root ->
                    val arr = root.optJSONArray("seasons") ?: return@fold emptyList()
                    val out = mutableListOf<DuanjuSeasonLink>()
                    for (i in 0 until arr.length()) {
                        val s = arr.optJSONObject(i) ?: continue
                        val sid = s.optString("series_id", "").trim()
                        if (sid.isEmpty() || sid == seriesId) continue
                        out.add(
                            DuanjuSeasonLink(
                                seriesId = sid,
                                title = s.optString("title", ""),
                                coverUrl = buildImgProxyUrl(cfg, s.optString("cover", "")),
                                episodeCount = s.optInt("episode_count", 0),
                                copyright = s.optString("copyright", ""),
                            ),
                        )
                    }
                    out
                },
                onFailure = { emptyList() },
            )
        }

    suspend fun resolveShare(text: String): Result<DuanjuDramaItem> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("text", text.trim())
            val root = nasStore.duanjuSignedPost("/api/v1/duanju/share/resolve", body, timeoutMs = 18_000).getOrThrow()
            val sid = root.optString("series_id", "").trim()
            if (sid.isEmpty()) error("未能从分享内容中解析到剧集")
            DuanjuDramaItem(
                seriesId = sid,
                title = root.optString("title", "红果短剧"),
            )
        }
    }

    suspend fun prewarmVid(vid: String) = withContext(Dispatchers.IO) {
        if (vid.isBlank()) return@withContext
        runCatching {
            nasStore.duanjuSignedGet(
                "/api/v1/duanju/prewarm",
                query = mapOf("vid" to vid),
                timeoutMs = 15_000,
            )
        }
    }

    // ───────────────────────── 本地收藏与观看历史记录 ─────────────────────────

    fun loadFavorites(): List<DuanjuDramaItem> = readList(KEY_FAVS)

    fun toggleFavorite(drama: DuanjuDramaItem): List<DuanjuDramaItem> {
        val prev = loadFavorites()
        val next = if (prev.any { it.seriesId == drama.seriesId }) {
            prev.filterNot { it.seriesId == drama.seriesId }
        } else {
            listOf(drama.copy(updatedAt = System.currentTimeMillis())) + prev
        }
        saveList(KEY_FAVS, next)
        bumpRevision()
        return next
    }

    fun loadRecents(): List<DuanjuDramaItem> = readList(KEY_RECENTS)

    fun recordRecent(
        drama: DuanjuDramaItem,
        epIndex: Int,
        epTitle: String = "",
        positionSec: Double = 0.0,
        durationSec: Double = 0.0,
    ): List<DuanjuDramaItem> {
        val prev = loadRecents()
        val existing = prev.firstOrNull { it.seriesId == drama.seriesId }
        val sameEp = existing?.lastEpIndex == epIndex
        val keepPos = when {
            positionSec > 1.0 -> positionSec
            sameEp && existing != null -> existing.lastPositionSec
            else -> 0.0
        }
        val keepDur = when {
            durationSec > 1.0 -> durationSec
            sameEp && existing != null -> existing.lastDurationSec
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
        bumpRevision()
        return next
    }

    fun updateRecentEpisode(seriesId: String, epIndex: Int, epTitle: String = ""): List<DuanjuDramaItem> {
        val prev = loadRecents()
        val target = prev.firstOrNull { it.seriesId == seriesId } ?: return prev
        val updated = target.copy(
            lastEpIndex = epIndex,
            lastEpTitle = epTitle.ifBlank { "第 ${epIndex + 1} 集" },
            lastPositionSec = 0.0,
            lastDurationSec = 0.0,
            updatedAt = System.currentTimeMillis(),
        )
        val next = (listOf(updated) + prev.filterNot { it.seriesId == seriesId }).take(MAX_RECENTS)
        saveList(KEY_RECENTS, next)
        bumpRevision()
        return next
    }

    fun updateRecentProgress(
        seriesId: String,
        epIndex: Int,
        epTitle: String,
        positionSec: Double,
        durationSec: Double,
    ): List<DuanjuDramaItem> {
        val prev = loadRecents()
        val target = prev.firstOrNull { it.seriesId == seriesId } ?: return prev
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
        bumpRevision()
        return next
    }

    fun removeRecent(seriesId: String): List<DuanjuDramaItem> {
        val next = loadRecents().filterNot { it.seriesId == seriesId }
        saveList(KEY_RECENTS, next)
        bumpRevision()
        return next
    }

    fun clearRecents(): List<DuanjuDramaItem> {
        saveList(KEY_RECENTS, emptyList())
        bumpRevision()
        return emptyList()
    }

    private fun readList(key: String): List<DuanjuDramaItem> {
        val raw = prefs.getString(key, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { DuanjuDramaItem.fromStoredJson(it) }?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveList(key: String, list: List<DuanjuDramaItem>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "anibox_nas_duanju"
        private const val KEY_FAVS = "favs_v1"
        private const val KEY_RECENTS = "recents_v1"
        private const val MAX_RECENTS = 60

        private val _historyRevision = MutableStateFlow(0)
        val historyRevision: StateFlow<Int> = _historyRevision.asStateFlow()

        private fun bumpRevision() {
            _historyRevision.value = _historyRevision.value + 1
        }
    }
}
