package com.anibox.mobile.tvbox

import com.anibox.core.network.TvboxEpisode
import com.anibox.core.network.TvboxResolvedPlay
import com.anibox.core.network.TvboxRoad
import com.anibox.core.network.TvboxSearchItem
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Animeko `json-api` 三阶段接口数据源执行引擎（Android 端）：
 * 1. 搜索（`search`）：按 `{keyword}` / `{page}` / `{pageSize}` 请求模板 + JSONPath 抽取条目；
 * 2. 剧集（`subject`）：按 `{id}` 抽取线路与剧集列表；
 * 3. 起播签发（`play`）：延迟在播放前签发短时效直链（带 60s 响应缓存），API 头与视频 CDN 头严格隔离。
 */
internal class AnimekoJsonApiRuntime {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val httpClient = com.anibox.core.network.SharedHttpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private data class CachedPlay(val fetchedAtMs: Long, val root: JsonElement)
    private val playCache = ConcurrentHashMap<String, CachedPlay>()

    suspend fun search(source: TvboxVodSource, keyword: String): List<TvboxSearchItem> = withContext(Dispatchers.IO) {
        val cfg = parseSearchConfig(source)
        val stage = cfg.obj("search")
        val pageSize = stage.int("pageSize") ?: 20
        val vars = mapOf(
            "keyword" to keyword,
            "page" to "1",
            "pageSize" to pageSize.toString(),
        )
        val root = executeStageRequest(cfg, stage.obj("request"), vars)
        val items = AnimekoJsonPath.selectElements(root, stage.str("selectItems").ifBlank { "$[*]" })
        val nameExpr = stage.str("selectName").ifBlank { "$.title" }
        val idExpr = stage.str("selectId").ifBlank { "$.id" }

        items.mapNotNull { el ->
            val title = AnimekoJsonPath.selectFirstString(el, nameExpr)
            val id = AnimekoJsonPath.selectFirstString(el, idExpr)
            if (title.isBlank() || id.isBlank()) null else {
                TvboxSearchItem(
                    sourceId = source.id,
                    sourceName = source.name,
                    kind = TvboxSourceKind.ANI_JSON_API,
                    vodId = id,
                    title = title,
                )
            }
        }.distinctBy { it.vodId }.take(20)
    }

    suspend fun fetchRoads(source: TvboxVodSource, subjectId: String): Result<List<TvboxRoad>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cfg = parseSearchConfig(source)
                val stage = cfg.obj("subject")
                val vars = mapOf("id" to subjectId)
                val root = executeStageRequest(cfg, stage.obj("request"), vars)

                val epCfg = stage.obj("episodes")
                val epItemsExpr = epCfg.str("selectItems").ifBlank { "$.episodes[*]" }
                val epNameExpr = epCfg.str("selectName").ifBlank { "$.name" }
                val epIdExpr = epCfg.str("selectId").ifBlank { "$.id" }
                val epVideoExpr = epCfg.str("selectVideoUrl")

                val chMode = stage.str("channelFormat").ifBlank { "none" }
                val roads: List<TvboxRoad> = when (chMode) {
                    "grouped" -> {
                        val grpCfg = stage.obj("groupedChannels")
                        val chItems = AnimekoJsonPath.selectElements(root, grpCfg.str("selectChannels").ifBlank { "$[*]" })
                        val chNameExpr = grpCfg.str("selectChannelName").ifBlank { "$.name" }
                        chItems.mapIndexedNotNull { idx, chEl ->
                            val chName = AnimekoJsonPath.selectFirstString(chEl, chNameExpr).ifBlank { "线路 ${idx + 1}" }
                            val eps = extractEpisodes(chEl, epItemsExpr, epNameExpr, epIdExpr, epVideoExpr, subjectId, chName)
                            if (eps.isEmpty()) null else TvboxRoad(name = chName, episodes = eps)
                        }
                    }

                    "declared" -> {
                        val declLines = stage.obj("declaredChannels").str("channels")
                            .lines()
                            .mapNotNull { line ->
                                val trimmed = line.trim()
                                if (trimmed.isEmpty()) null else {
                                    val eq = trimmed.indexOf('=')
                                    if (eq > 0) trimmed.substring(0, eq).trim() to trimmed.substring(eq + 1).trim()
                                    else trimmed to trimmed
                                }
                            }
                        val baseEps = extractEpisodes(root, epItemsExpr, epNameExpr, epIdExpr, epVideoExpr, subjectId, "")
                        if (declLines.isEmpty()) {
                            if (baseEps.isEmpty()) emptyList() else listOf(TvboxRoad(name = source.name, episodes = baseEps))
                        } else {
                            declLines.mapNotNull { (chName, chKey) ->
                                val eps = baseEps.map { ep ->
                                    ep.copy(url = encodeEpisodePayload(subjectId, ep.url, chKey))
                                }
                                if (eps.isEmpty()) null else TvboxRoad(name = chName, episodes = eps)
                            }
                        }
                    }

                    else -> {
                        val eps = extractEpisodes(root, epItemsExpr, epNameExpr, epIdExpr, epVideoExpr, subjectId, "")
                        if (eps.isEmpty()) emptyList() else listOf(TvboxRoad(name = source.name, episodes = eps))
                    }
                }

                if (roads.isEmpty()) error("未解析到可用剧集列表")
                roads
            }
        }

    suspend fun resolvePlayUrl(source: TvboxVodSource, episodeToken: String): Result<TvboxResolvedPlay> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cfg = parseSearchConfig(source)
                val playStage = cfg.obj("play")
                val ua = cfg.str("userAgent").ifBlank { DEFAULT_UA }
                val referer = playStage.str("referer")

                // 若剧集阶段已直接给出可播放直链
                if (episodeToken.startsWith("direct:")) {
                    return@runCatching TvboxResolvedPlay(
                        url = episodeToken.removePrefix("direct:"),
                        referer = referer,
                        userAgent = ua,
                    )
                }

                val (subjectId, episodeId, channelKey) = decodeEpisodePayload(episodeToken)
                val playReq = playStage.obj("request")
                if (playReq.str("url").isBlank()) {
                    error("该 JSON API 源未配置播放签发接口且剧集未提供直链")
                }

                val cacheKey = "${source.id}|$subjectId|$episodeId"
                val now = System.currentTimeMillis()
                val cached = playCache[cacheKey]?.takeIf { now - it.fetchedAtMs < 60_000L }
                val root = cached?.root ?: executeStageRequest(
                    cfg,
                    playReq,
                    mapOf("id" to episodeId, "episodeId" to episodeId, "subjectId" to subjectId),
                ).also { playCache[cacheKey] = CachedPlay(now, it) }

                val urlExpr = playStage.str("selectVideoUrl").ifBlank { "$.url" }
                val candidatesExpr = playStage.str("selectCandidates")
                val channelKeyExpr = playStage.str("selectCandidateChannel")

                val resolvedUrl = if (candidatesExpr.isNotBlank()) {
                    val candidates = AnimekoJsonPath.selectElements(root, candidatesExpr)
                    val matched = if (channelKey.isNotBlank() && channelKeyExpr.isNotBlank()) {
                        candidates.firstOrNull {
                            AnimekoJsonPath.selectFirstString(it, channelKeyExpr).equals(channelKey, ignoreCase = true)
                        }
                    } else null
                    val picked = matched ?: candidates.firstOrNull()
                    picked?.let { AnimekoJsonPath.selectFirstString(it, urlExpr) }.orEmpty()
                } else {
                    AnimekoJsonPath.selectFirstString(root, urlExpr)
                }

                if (resolvedUrl.isBlank()) error("接口未返回有效视频播放地址")
                TvboxResolvedPlay(url = resolvedUrl, referer = referer, userAgent = ua)
            }
        }

    private fun extractEpisodes(
        root: JsonElement,
        itemsExpr: String,
        nameExpr: String,
        idExpr: String,
        videoUrlExpr: String,
        subjectId: String,
        channelKey: String,
    ): List<TvboxEpisode> {
        val els = AnimekoJsonPath.selectElements(root, itemsExpr)
        return els.mapIndexedNotNull { idx, el ->
            val name = AnimekoJsonPath.selectFirstString(el, nameExpr).ifBlank { "第 ${idx + 1} 集" }
            val direct = if (videoUrlExpr.isNotBlank()) AnimekoJsonPath.selectFirstString(el, videoUrlExpr) else ""
            if (direct.startsWith("http://") || direct.startsWith("https://")) {
                TvboxEpisode(name = name, url = "direct:$direct")
            } else {
                val epId = AnimekoJsonPath.selectFirstString(el, idExpr)
                if (epId.isBlank()) null else {
                    TvboxEpisode(name = name, url = encodeEpisodePayload(subjectId, epId, channelKey))
                }
            }
        }
    }

    private fun executeStageRequest(
        cfg: JsonObject,
        reqCfg: JsonObject,
        vars: Map<String, String>,
    ): JsonElement {
        val baseUrl = cfg.str("baseUrl")
        val rawUrl = substituteTemplate(reqCfg.str("url"), vars, urlEncode = true)
        val fullUrl = resolveUrl(baseUrl, rawUrl)
        require(fullUrl.isNotBlank()) { "请求地址为空" }

        val method = reqCfg.str("method").uppercase().ifBlank { "GET" }
        val ua = cfg.str("userAgent").ifBlank { DEFAULT_UA }
        val headers = linkedMapOf<String, String>()
        parseHeaderLines(cfg.str("headers")).forEach { (k, v) -> headers[k] = v }
        parseHeaderLines(reqCfg.str("headers")).forEach { (k, v) ->
            headers[k] = substituteTemplate(v, vars, urlEncode = false)
        }

        val builder = Request.Builder().url(fullUrl).header("User-Agent", ua)
        headers.forEach { (k, v) -> builder.header(k, v) }

        if (method == "POST") {
            val bodyStr = substituteTemplate(reqCfg.str("body"), vars, jsonEscape = true)
            builder.post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
        } else {
            builder.get()
        }

        httpClient.newCall(builder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}: ${text.take(120)}")
            }
            return json.parseToJsonElement(text)
        }
    }

    private fun substituteTemplate(
        template: String,
        vars: Map<String, String>,
        urlEncode: Boolean = false,
        jsonEscape: Boolean = false,
    ): String {
        var out = template
        vars.forEach { (k, v) ->
            val replacement = when {
                urlEncode -> URLEncoder.encode(v, "UTF-8")
                jsonEscape -> v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                else -> v
            }
            out = out.replace("{$k}", replacement)
        }
        return out
    }

    private fun parseHeaderLines(raw: String): List<Pair<String, String>> =
        raw.lineSequence().mapNotNull { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) null else {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isEmpty()) null else k to v
            }
        }.toList()

    private fun resolveUrl(baseUrl: String, raw: String): String {
        val s = raw.trim()
        if (s.startsWith("http://") || s.startsWith("https://")) return s
        if (baseUrl.isBlank()) return s
        return runCatching { URI("${baseUrl.trimEnd('/')}/").resolve(s.trimStart('/')).toString() }
            .getOrDefault("${baseUrl.trimEnd('/')}/${s.trimStart('/')}")
    }

    private fun encodeEpisodePayload(subjectId: String, epId: String, channelKey: String): String =
        if (epId.startsWith("aniapi|")) epId else "aniapi|$subjectId|$epId|$channelKey"

    private fun decodeEpisodePayload(token: String): Triple<String, String, String> {
        if (!token.startsWith("aniapi|")) return Triple("", token, "")
        val parts = token.split('|')
        return Triple(
            parts.getOrNull(1).orEmpty(),
            parts.getOrNull(2).orEmpty(),
            parts.getOrNull(3).orEmpty(),
        )
    }

    private fun parseSearchConfig(source: TvboxVodSource): JsonObject {
        val args = runCatching { json.parseToJsonElement(source.ext) as? JsonObject }.getOrNull()
        return (args?.get("searchConfig") as? JsonObject) ?: JsonObject(emptyMap())
    }

    private fun JsonObject.obj(key: String): JsonObject = (this[key] as? JsonObject) ?: JsonObject(emptyMap())
    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    private companion object {
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }
}
