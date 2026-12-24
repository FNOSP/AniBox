package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * TVBox 在线源客户端（对齐桌面端 tvbox.rs / tvbox_xml.rs / tvbox_t4.rs）：
 * - 单链接配置抓取与隐写解码
 * - 苹果CMS JSON / XML / T4 多源并发搜索
 * - 播放线路与选集拉取
 * - 选集播放地址解析（直链透传 + T4 play 接口解析）
 */
class TvboxClient {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val http: OkHttpClient = buildHttpClient(connectSec = 8, readSec = 16, callSec = 20)
    private val searchHttp: OkHttpClient = buildHttpClient(connectSec = 4, readSec = 5, callSec = 6)

    suspend fun fetchAndParseConfig(rawUrl: String): Result<TvboxImportPreview> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = TvboxConfigParser.normalizeUrl(rawUrl)
            val req = Request.Builder()
                .url(normalized)
                .header("User-Agent", TVBOX_UA)
                .get()
                .build()
            val bytes = http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("请求配置失败：HTTP ${resp.code}")
                }
                val body = resp.body?.bytes() ?: ByteArray(0)
                if (body.isEmpty()) throw IllegalStateException("配置返回内容为空")
                if (body.size > MAX_CONFIG_BYTES) {
                    throw IllegalStateException("配置体积超过 8MB 上限")
                }
                body
            }
            TvboxConfigParser.parseConfig(normalized, bytes)
        }
    }

    suspend fun searchSingleSource(
        source: TvboxVodSource,
        keyword: String,
    ): List<TvboxSearchItem> {
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList()
        return searchSingle(source, kw)
    }

    suspend fun searchMulti(
        sources: List<TvboxVodSource>,
        keyword: String,
    ): List<TvboxSourceSearchGroup> = coroutineScope {
        val kw = keyword.trim()
        if (kw.isEmpty() || sources.isEmpty()) return@coroutineScope emptyList()
        val results = mutableListOf<TvboxSourceSearchGroup>()
        for (chunk in sources.chunked(6)) {
            val batch = chunk.map { src ->
                async(Dispatchers.IO) {
                    runCatching { searchSingle(src, kw) }.fold(
                        onSuccess = { items -> TvboxSourceSearchGroup(source = src, items = items) },
                        onFailure = { err ->
                            TvboxSourceSearchGroup(
                                source = src,
                                error = err.message?.take(80) ?: "请求失败",
                            )
                        },
                    )
                }
            }.awaitAll()
            results += batch
        }
        results
    }

    suspend fun fetchRoads(source: TvboxVodSource, vodId: String): Result<List<TvboxRoad>> =
        withContext(Dispatchers.IO) {
            runCatching {
                when (source.kind) {
                    TvboxSourceKind.MACCMS -> fetchMaccmsRoads(source, vodId)
                    TvboxSourceKind.XML -> fetchXmlRoads(source, vodId)
                    TvboxSourceKind.T4 -> fetchT4Roads(source, vodId)
                    TvboxSourceKind.CSP -> throw IllegalStateException("CSP 插件源由 Android 运行时执行")
                    TvboxSourceKind.ANI_SELECTOR,
                    TvboxSourceKind.ANI_JSON_API -> throw IllegalStateException("Animeko 订阅源由 Android 运行时执行")
                }
            }
        }

    suspend fun resolvePlayUrl(
        source: TvboxVodSource,
        episodeUrl: String,
    ): Result<TvboxResolvedPlay> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = episodeUrl.trim()
            require(raw.isNotEmpty()) { "选集地址为空" }

            if (source.kind == TvboxSourceKind.T4 && raw.startsWith(T4_PLAY_PREFIX)) {
                val (flag, playId) = decodeT4PlayRef(raw)
                val url = buildUrl(
                    source.api,
                    listOf("play" to playId, "flag" to flag),
                    extraExt = source.ext,
                )
                val text = httpGetText(url, ua = T4_UA, referer = source.referer)
                val obj = json.parseToJsonElement(text.trimStart('\uFEFF').trim()) as? JsonObject
                    ?: throw IllegalStateException("T4 播放接口返回格式异常")
                val resolvedUrl = obj.strVal("url").orEmpty()
                if (resolvedUrl.isBlank()) {
                    throw IllegalStateException("T4 未返回可播放地址")
                }
                val headerObj = obj["header"] as? JsonObject
                val respUa = obj.strVal("ua")
                    ?: headerObj?.strVal("User-Agent")
                    ?: headerObj?.strVal("user-agent")
                    ?: ""
                val respRef = obj.strVal("referer")
                    ?: headerObj?.strVal("Referer")
                    ?: headerObj?.strVal("referer")
                    ?: source.referer
                return@runCatching TvboxResolvedPlay(
                    url = resolvedUrl,
                    referer = respRef,
                    userAgent = respUa,
                )
            }

            // 苹果CMS JSON / XML 直链透传
            if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                val low = raw.lowercase()
                if (low.contains("/share/") && !isDirectMediaUrl(low)) {
                    throw IllegalStateException("当前线路为网页播放页，请切换到带 m3u8 的直链线路")
                }
                return@runCatching TvboxResolvedPlay(
                    url = raw,
                    referer = source.referer,
                )
            }
            throw IllegalStateException("该选集地址不是可直接播放的流媒体链接")
        }
    }

    // ───────────────────────── 单源搜索 ─────────────────────────

    private suspend fun searchSingle(source: TvboxVodSource, keyword: String): List<TvboxSearchItem> {
        return when (source.kind) {
            TvboxSourceKind.MACCMS -> {
                // 使用轻量 ac=list（较 ac=videolist 快 3~5 倍且不超时），选中影片后再由 fetchRoads 拉详细选集
                val url = buildUrl(source.api, listOf("ac" to "list", "wd" to keyword))
                val body = httpGetText(url, ua = TVBOX_UA, referer = source.referer, client = searchHttp)
                parseVodListJson(body, source)
            }
            TvboxSourceKind.T4 -> {
                val url = buildUrl(
                    source.api,
                    listOf("wd" to keyword, "quick" to "false", "pg" to "1"),
                    extraExt = source.ext,
                )
                val body = httpGetText(url, ua = T4_UA, referer = source.referer, client = searchHttp)
                parseVodListJson(body, source)
            }
            TvboxSourceKind.XML -> {
                val u1 = buildUrl(source.api, listOf("ac" to "list", "wd" to keyword))
                val body1 = httpGetText(u1, ua = TVBOX_UA, referer = source.referer, client = searchHttp)
                val items1 = parseSearchXml(body1, source)
                if (items1.isNotEmpty()) return items1
                val u2 = buildUrl(source.api, listOf("ac" to "videolist", "wd" to keyword))
                val body2 = runCatching { httpGetText(u2, ua = TVBOX_UA, referer = source.referer, client = searchHttp) }.getOrNull()
                if (body2 != null) parseSearchXml(body2, source) else emptyList()
            }
            TvboxSourceKind.CSP,
            TvboxSourceKind.ANI_SELECTOR,
            TvboxSourceKind.ANI_JSON_API -> emptyList()
        }
    }

    private fun parseVodListJson(text: String, source: TvboxVodSource): List<TvboxSearchItem> {
        val root = json.parseToJsonElement(text.trimStart('\uFEFF').trim()) as? JsonObject ?: return emptyList()
        val list = root["list"] as? JsonArray ?: return emptyList()
        return list.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val name = obj.strVal("vod_name").orEmpty()
            val id = obj.strVal("vod_id").orEmpty()
            if (name.isBlank() || id.isBlank()) return@mapNotNull null
            TvboxSearchItem(
                sourceId = source.id,
                sourceName = source.name,
                kind = source.kind,
                vodId = id,
                title = name,
                remarks = obj.strVal("vod_remarks").orEmpty(),
                pic = obj.strVal("vod_pic").orEmpty(),
            )
        }.take(20)
    }

    private fun parseSearchXml(xml: String, source: TvboxVodSource): List<TvboxSearchItem> {
        val out = mutableListOf<TvboxSearchItem>()
        val videoRegex = Regex("<video\\b[^>]*>(.*?)</video>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        for (m in videoRegex.findAll(xml)) {
            val block = m.groupValues[1]
            val id = extractXmlTag(block, "id")
            val name = extractXmlTag(block, "name")
            if (id.isBlank() || name.isBlank()) continue
            out += TvboxSearchItem(
                sourceId = source.id,
                sourceName = source.name,
                kind = source.kind,
                vodId = id,
                title = name,
                remarks = extractXmlTag(block, "note"),
                pic = extractXmlTag(block, "pic"),
            )
            if (out.size >= 20) break
        }
        return out
    }

    // ───────────────────────── 线路与选集 ─────────────────────────

    private suspend fun fetchMaccmsRoads(source: TvboxVodSource, vodId: String): List<TvboxRoad> {
        val url = buildUrl(source.api, listOf("ac" to "detail", "ids" to vodId))
        val text = httpGetText(url, ua = TVBOX_UA, referer = source.referer)
        val root = json.parseToJsonElement(text.trimStart('\uFEFF').trim()) as? JsonObject
            ?: throw IllegalStateException("详情接口返回格式异常")
        val first = (root["list"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw IllegalStateException("未找到该影片详情")
        return parseDelimitedRoads(
            playFrom = first.strVal("vod_play_from").orEmpty(),
            playUrl = first.strVal("vod_play_url").orEmpty(),
            wrapT4 = false,
        )
    }

    private suspend fun fetchT4Roads(source: TvboxVodSource, vodId: String): List<TvboxRoad> {
        val url = buildUrl(source.api, listOf("ac" to "detail", "ids" to vodId), extraExt = source.ext)
        val text = httpGetText(url, ua = T4_UA, referer = source.referer)
        val root = json.parseToJsonElement(text.trimStart('\uFEFF').trim()) as? JsonObject
            ?: throw IllegalStateException("T4 详情接口返回格式异常")
        val first = (root["list"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw IllegalStateException("T4 未返回影片详情")
        return parseDelimitedRoads(
            playFrom = first.strVal("vod_play_from").orEmpty(),
            playUrl = first.strVal("vod_play_url").orEmpty(),
            wrapT4 = true,
        )
    }

    private suspend fun fetchXmlRoads(source: TvboxVodSource, vodId: String): List<TvboxRoad> {
        val u1 = buildUrl(source.api, listOf("ac" to "videolist", "ids" to vodId))
        val body1 = httpGetText(u1, ua = TVBOX_UA, referer = source.referer)
        var roads = parseXmlDetailRoads(body1)
        if (roads.isEmpty()) {
            val u2 = buildUrl(source.api, listOf("ac" to "detail", "ids" to vodId))
            val body2 = runCatching { httpGetText(u2, ua = TVBOX_UA, referer = source.referer) }.getOrNull()
            if (body2 != null) roads = parseXmlDetailRoads(body2)
        }
        if (roads.isEmpty()) throw IllegalStateException("未解析到播放线路")
        return roads
    }

    private fun parseDelimitedRoads(
        playFrom: String,
        playUrl: String,
        wrapT4: Boolean,
    ): List<TvboxRoad> {
        val fromParts = playFrom.split("$$$").map { it.trim() }
        val urlParts = playUrl.split("$$$").map { it.trim() }
        val out = mutableListOf<TvboxRoad>()
        urlParts.forEachIndexed { idx, group ->
            if (group.isBlank()) return@forEachIndexed
            val flag = fromParts.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "线路 ${idx + 1}"
            val eps = parseEpisodeGroup(group, flag, wrapT4)
            if (eps.isNotEmpty()) {
                out += TvboxRoad(name = flag, episodes = eps)
            }
        }
        if (out.isEmpty()) throw IllegalStateException("未解析到有效播放选集")
        if (wrapT4) return out

        // 苹果CMS 采集站常同时给出 m3u8 直链线路（如 ffm3u8/lzm3u8）与网页 share 线路（如 ffyun/lzyun）：
        // 若存在直链线路，则只保留直链线路并置顶，避免默认选中网页分享页导致 mpv 播放失败。
        val directRoads = out.filter { road -> isDirectRoad(road) }
        return if (directRoads.isNotEmpty()) {
            directRoads.sortedByDescending { road ->
                val n = road.name.lowercase()
                when {
                    n.contains("m3u8") -> 3
                    n.contains("mp4") -> 2
                    else -> 1
                }
            }
        } else {
            out
        }
    }

    private fun isDirectMediaUrl(lowUrl: String): Boolean {
        val clean = lowUrl.substringBefore('?').substringBefore('#')
        return clean.endsWith(".m3u8") ||
            clean.endsWith(".mp4") ||
            clean.endsWith(".flv") ||
            clean.endsWith(".mkv") ||
            clean.endsWith(".ts") ||
            lowUrl.contains(".m3u8")
    }

    private fun isDirectRoad(road: TvboxRoad): Boolean {
        val firstUrl = road.episodes.firstOrNull()?.url?.lowercase().orEmpty()
        if (isDirectMediaUrl(firstUrl)) return true
        if (firstUrl.contains("/share/")) return false
        return road.name.lowercase().contains("m3u8")
    }

    private fun parseXmlDetailRoads(xml: String): List<TvboxRoad> {
        val ddRegex = Regex("<dd\\b([^>]*)>(.*?)</dd>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val flagRegex = Regex("flag\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        val out = mutableListOf<TvboxRoad>()
        ddRegex.findAll(xml).forEachIndexed { idx, m ->
            val attrs = m.groupValues[1]
            val body = cleanXmlText(m.groupValues[2])
            if (body.isBlank()) return@forEachIndexed
            val flag = flagRegex.find(attrs)?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.isNotBlank() } ?: "线路 ${idx + 1}"
            val eps = parseEpisodeGroup(body, flag, wrapT4 = false)
            if (eps.isNotEmpty()) {
                out += TvboxRoad(name = flag, episodes = eps)
            }
        }
        return out
    }

    private fun parseEpisodeGroup(group: String, flag: String, wrapT4: Boolean): List<TvboxEpisode> {
        val rawEntries = group.split('#').map { it.trim() }.filter { it.isNotEmpty() }
        return rawEntries.mapIndexedNotNull { idx, entry ->
            val dollarIdx = entry.indexOf('$')
            val (epName, rawUrl) = if (dollarIdx > 0) {
                entry.substring(0, dollarIdx).trim() to entry.substring(dollarIdx + 1).trim()
            } else {
                "第 ${idx + 1} 集" to entry
            }
            if (rawUrl.isBlank()) return@mapIndexedNotNull null
            val finalUrl = if (wrapT4) encodeT4PlayRef(flag, rawUrl) else rawUrl
            TvboxEpisode(name = epName.ifBlank { "第 ${idx + 1} 集" }, url = finalUrl)
        }
    }

    // ───────────────────────── 工具函数 ─────────────────────────

    private fun encodeT4PlayRef(flag: String, id: String): String {
        val encFlag = URLEncoder.encode(flag, "UTF-8")
        return "$T4_PLAY_PREFIX$encFlag/$id"
    }

    private fun decodeT4PlayRef(raw: String): Pair<String, String> {
        val rest = raw.removePrefix(T4_PLAY_PREFIX)
        val slash = rest.indexOf('/')
        if (slash < 0) return "" to raw
        val encFlag = rest.substring(0, slash)
        val playId = rest.substring(slash + 1)
        val flag = runCatching { URLDecoder.decode(encFlag, "UTF-8") }.getOrDefault(encFlag)
        return flag to playId
    }

    private fun buildUrl(
        api: String,
        params: List<Pair<String, String>>,
        extraExt: String = "",
    ): String {
        val parsed = api.trim().toHttpUrlOrNull()
            ?: throw IllegalArgumentException("采集接口地址无效：$api")
        val hasExt = parsed.queryParameterNames.contains("ext")
        val b = parsed.newBuilder()
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        if (extraExt.isNotBlank() && !hasExt) {
            b.addQueryParameter("ext", extraExt.trim())
        }
        return b.build().toString()
    }

    private suspend fun httpGetText(
        url: String,
        ua: String,
        referer: String,
        client: OkHttpClient = http,
    ): String {
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", ua.ifBlank { TVBOX_UA })
            .get()
        if (referer.isNotBlank()) {
            rb.header("Referer", referer.trim())
        }
        val call = client.newCall(rb.build())
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            response.use { resp ->
                                if (!resp.isSuccessful) {
                                    throw IllegalStateException("HTTP ${resp.code}")
                                }
                                val text = resp.body?.string().orEmpty()
                                if (cont.isActive) cont.resume(text)
                            }
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        }
                    }
                },
            )
        }
    }

    private fun extractXmlTag(block: String, tag: String): String {
        val regex = Regex("<$tag\\b[^>]*>(.*?)</$tag>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val raw = regex.find(block)?.groupValues?.getOrNull(1) ?: return ""
        return cleanXmlText(raw)
    }

    private fun cleanXmlText(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
            s = s.removePrefix("<![CDATA[").removeSuffix("]]>")
        } else if (s.contains("<![CDATA[")) {
            s = s.replace("<![CDATA[", "").replace("]]>", "")
        }
        return s
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .trim()
    }

    private fun JsonObject.strVal(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    private fun buildHttpClient(
        connectSec: Long,
        readSec: Long,
        callSec: Long,
    ): OkHttpClient {
        val trustAll = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )
        val ssl = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
        return OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trustAll[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(connectSec, TimeUnit.SECONDS)
            .readTimeout(readSec, TimeUnit.SECONDS)
            .callTimeout(callSec, TimeUnit.SECONDS)
            .build()
    }

    companion object {
        private const val TVBOX_UA = "okhttp/3.12.0"
        private const val T4_UA = "okhttp/3.15"
        private const val T4_PLAY_PREFIX = "t4play://"
        private const val MAX_CONFIG_BYTES = 8 * 1024 * 1024
    }
}
