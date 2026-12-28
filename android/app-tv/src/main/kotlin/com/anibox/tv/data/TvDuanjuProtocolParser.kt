package com.anibox.tv.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URLEncoder

/**
 * TV 端短剧服务端协议纯函数解析器（零 Android Framework 依赖，可完整跑纯 JVM 单元测试）：
 * 与 Web 端（fpk）`/api/v1/duanju/...` 及手机端 `DuanjuRepository` 保持逐字段一致。
 */
internal object TvDuanjuProtocolParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun parseObject(rawJson: String): JsonObject {
        val text = rawJson.trim()
        if (text.isEmpty()) return JsonObject(emptyMap())
        return runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: JsonObject(emptyMap())
    }

    private fun JsonObject.str(key: String): String {
        val el = this[key] ?: return ""
        if (el is JsonNull) return ""
        return (el as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    }

    private fun JsonObject.intVal(key: String, default: Int = 0): Int {
        val el = this[key] as? JsonPrimitive ?: return default
        return el.intOrNull ?: el.contentOrNull?.trim()?.toIntOrNull() ?: default
    }

    private fun JsonObject.boolVal(key: String, default: Boolean = false): Boolean {
        val el = this[key] as? JsonPrimitive ?: return default
        return el.booleanOrNull ?: default
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

    fun normalizeBaseUrl(rawBase: String): String {
        val clean = rawBase.trim().trimEnd('/')
        if (clean.isEmpty()) return ""
        return if (clean.startsWith("http://") || clean.startsWith("https://")) clean else "http://$clean"
    }

    fun buildImgProxyUrl(rawBase: String, authCode: String, rawCover: String): String {
        val u = rawCover.trim()
        if (u.isEmpty()) return ""
        val base = normalizeBaseUrl(rawBase)
        val tok = URLEncoder.encode(authCode.trim(), "UTF-8")
        if (base.isEmpty() || tok.isEmpty()) return u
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

    fun buildStreamUrl(rawBase: String, authCode: String, vid: String): String {
        val base = normalizeBaseUrl(rawBase)
        val tok = URLEncoder.encode(authCode.trim(), "UTF-8")
        val v = URLEncoder.encode(vid.trim(), "UTF-8")
        return "$base/api/v1/duanju/stream?vid=$v&quality=best&token=$tok"
    }

    fun buildDanmakuDirectUrl(seriesId: String, vid: String, duration: Int): String {
        val sid = seriesId.trim()
        val v = vid.trim()
        if (sid.isEmpty() || v.isEmpty() || !sid.all(Char::isDigit) || !v.all(Char::isDigit)) {
            return ""
        }
        val durSec = when {
            duration > 36_000 -> duration / 1000
            duration > 0 -> duration
            else -> 0
        }
        return if (durSec > 0) {
            "https://hongguoduanju.com/player/$sid/$v?id=hongguo:v1:$sid:$v:$durSec"
        } else {
            "https://hongguoduanju.com/player/$sid/$v"
        }
    }

    fun parseStatus(rawJson: String): TvDuanjuStatusSnapshot {
        val root = parseObject(rawJson)
        val data = root.obj("data") ?: root
        val enabled = data.boolVal("enabled", false)
        val running = data.boolVal("running", false)
        val updating = data.boolVal("updating", false)
        val phase = data.str("updatePhase")
        val ver = data.str("version")
        return when {
            running -> TvDuanjuStatusSnapshot(
                state = TvDuanjuAccessState.READY,
                version = ver,
            )
            updating -> TvDuanjuStatusSnapshot(
                state = TvDuanjuAccessState.INITIALIZING,
                message = phase.ifBlank { "Web 端红果短剧内核更新中，请稍候" },
                version = ver,
                updating = true,
                updatePhase = phase,
            )
            enabled -> TvDuanjuStatusSnapshot(
                state = TvDuanjuAccessState.INITIALIZING,
                message = "Web 端红果短剧引擎启动中，请稍候刷新",
                version = ver,
            )
            else -> TvDuanjuStatusSnapshot(
                state = TvDuanjuAccessState.DISABLED,
                message = "Web 端红果短剧引擎未开启，请在飞牛 Web 设置中开启",
                version = ver,
            )
        }
    }

    private fun parseDramaObject(rawBase: String, authCode: String, o: JsonObject): TvDuanjuItem? {
        val sid = o.str("series_id")
        if (sid.isEmpty()) return null
        val rawCover = listOf(
            o.str("cover"),
            o.str("thumb"),
            o.str("thumb_url"),
            o.str("poster"),
        ).firstOrNull { it.isNotBlank() }.orEmpty()

        val tagsList = mutableListOf<String>()
        o.arr("tags")?.forEach { el ->
            val t = (el as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (t.isNotEmpty()) tagsList.add(t)
        }
        val cat = o.str("category")
        if (tagsList.isEmpty() && cat.isNotEmpty()) {
            cat.split(',', '，', '/', ' ').map { it.trim() }.filter { it.isNotEmpty() }.forEach { tagsList.add(it) }
        }
        val epCount = sequenceOf(
            o.intVal("episode_count", 0),
            o.intVal("total_episodes", 0),
            o.intVal("serial_count", 0),
        ).firstOrNull { it > 0 } ?: 0
        val scoreStr = o.str("score").takeIf { !it.equals("null", ignoreCase = true) }.orEmpty()
        val intro = o.str("intro").ifBlank { o.str("abstract") }
        return TvDuanjuItem(
            seriesId = sid,
            title = o.str("title"),
            coverUrl = buildImgProxyUrl(rawBase, authCode, rawCover),
            intro = intro,
            category = cat,
            tags = tagsList,
            score = scoreStr,
            episodeCount = epCount,
            status = o.str("status"),
            copyright = o.str("copyright"),
        )
    }

    fun parsePageResult(rawBase: String, authCode: String, rawJson: String): TvDuanjuPageResult {
        val root = parseObject(rawJson)
        val arr = root.arr("results") ?: root.arr("items") ?: JsonArray(emptyList())
        val out = mutableListOf<TvDuanjuItem>()
        arr.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            parseDramaObject(rawBase, authCode, obj)?.let { out.add(it) }
        }
        return TvDuanjuPageResult(
            items = out,
            hasMore = root.boolVal("has_more", false),
            nextOffset = root.intVal("next_offset", 0),
        )
    }

    fun parseFilterRows(rawJson: String?): List<TvDuanjuFilterRow> {
        val parsed = mutableListOf<TvDuanjuFilterRow>()
        val root = rawJson?.let(::parseObject)
        val rows = root?.arr("rows")
        if (rows != null) {
            val seenKeys = hashSetOf<String>()
            rows.forEach { el ->
                val r = el as? JsonObject ?: return@forEach
                val rawKey = listOf(
                    r.str("type"),
                    r.str("key"),
                    r.str("field"),
                ).firstOrNull { it.isNotBlank() }.orEmpty()
                val key = mapFilterKey(rawKey)
                if (key.isEmpty() || !seenKeys.add(key)) return@forEach
                val name = listOf(
                    r.str("row_name"),
                    r.str("name"),
                    r.str("label"),
                ).firstOrNull { it.isNotBlank() } ?: defaultFilterName(key)
                val optsArr = r.arr("items") ?: r.arr("options") ?: return@forEach
                val opts = mutableListOf<TvDuanjuFilterOption>()
                val seenVals = hashSetOf<String>()
                optsArr.forEach { raw: JsonElement ->
                    if (raw is JsonPrimitive && raw.isString) {
                        val s = raw.content.trim()
                        if (s.isNotEmpty() && seenVals.add(s)) {
                            opts.add(TvDuanjuFilterOption(s, s))
                        }
                    } else if (raw is JsonObject) {
                        val idStr = raw.str("id").takeIf { !it.equals("null", ignoreCase = true) }.orEmpty()
                        val valStr = raw.str("value")
                        val nameStr = raw.str("name")
                        val labelStr = raw.str("label")
                        val v = listOf(valStr, idStr, nameStr).firstOrNull { it.isNotBlank() }.orEmpty()
                        val l = listOf(labelStr, nameStr, valStr, idStr).firstOrNull { it.isNotBlank() }.orEmpty()
                        if (v.isNotBlank() && l.isNotBlank() && l != "全部" && seenVals.add(v)) {
                            opts.add(TvDuanjuFilterOption(v, l))
                        }
                    }
                }
                if (opts.isNotEmpty()) {
                    parsed.add(TvDuanjuFilterRow(key, name, opts))
                }
            }
        }

        if (parsed.none { it.key == "days" }) {
            parsed.add(
                TvDuanjuFilterRow(
                    key = "days",
                    name = "时间",
                    options = listOf(
                        TvDuanjuFilterOption("7", "7天内"),
                        TvDuanjuFilterOption("14", "14天内"),
                        TvDuanjuFilterOption("30", "30天内"),
                        TvDuanjuFilterOption("90", "90天内"),
                    ),
                ),
            )
        }
        if (parsed.none { it.key == "sort" }) {
            parsed.add(
                TvDuanjuFilterRow(
                    key = "sort",
                    name = "排序",
                    options = listOf(
                        TvDuanjuFilterOption("online_time", "最新"),
                        TvDuanjuFilterOption("hot_score", "最热"),
                    ),
                ),
            )
        }
        return parsed
    }

    fun parseDetailResult(
        rawBase: String,
        authCode: String,
        drama: TvDuanjuItem,
        rawJson: String,
    ): TvDuanjuDetailResult {
        val root = parseObject(rawJson)
        val parsedMeta = root.obj("meta")?.let { parseDramaObject(rawBase, authCode, it) }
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
        val epsArr = root.arr("episodes") ?: JsonArray(emptyList())
        val eps = mutableListOf<TvDuanjuEpisode>()
        epsArr.forEachIndexed { i, el ->
            val e = el as? JsonObject ?: return@forEachIndexed
            val vid = e.str("vid")
            if (vid.isEmpty()) return@forEachIndexed
            val idx = e.intVal("index", i + 1).let { if (it > 0) it else i + 1 }
            val rawTitle = e.str("title")
            val label = if (rawTitle.isEmpty() || Regex("^第?\\s*\\d+\\s*集?$").matches(rawTitle)) {
                "第 $idx 集"
            } else {
                rawTitle
            }
            eps.add(
                TvDuanjuEpisode(
                    index = idx,
                    vid = vid,
                    title = label,
                    duration = e.intVal("duration", 0),
                    streamUrl = buildStreamUrl(rawBase, authCode, vid),
                ),
            )
        }
        return TvDuanjuDetailResult(
            drama = merged.copy(episodeCount = eps.size.coerceAtLeast(merged.episodeCount)),
            episodes = eps,
        )
    }

    fun parseSeasons(
        rawBase: String,
        authCode: String,
        currentSeriesId: String,
        rawJson: String,
    ): List<TvDuanjuSeasonLink> {
        val root = parseObject(rawJson)
        val arr = root.arr("seasons") ?: return emptyList()
        val out = mutableListOf<TvDuanjuSeasonLink>()
        arr.forEach { el ->
            val s = el as? JsonObject ?: return@forEach
            val sid = s.str("series_id")
            if (sid.isEmpty() || sid == currentSeriesId) return@forEach
            out.add(
                TvDuanjuSeasonLink(
                    seriesId = sid,
                    title = s.str("title"),
                    coverUrl = buildImgProxyUrl(rawBase, authCode, s.str("cover")),
                    episodeCount = s.intVal("episode_count", 0),
                    copyright = s.str("copyright"),
                ),
            )
        }
        return out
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
}
