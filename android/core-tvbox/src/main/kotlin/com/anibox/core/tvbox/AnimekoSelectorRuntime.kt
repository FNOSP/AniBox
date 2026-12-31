package com.anibox.core.tvbox

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.anibox.core.network.TvboxEpisode
import com.anibox.core.network.TvboxResolvedPlay
import com.anibox.core.network.TvboxRoad
import com.anibox.core.network.TvboxSearchItem
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Animeko `web-selector` 在线源执行引擎（Android 端）：
 * - 搜索条目支持 `a` / `indexed` / `json-path-indexed` 三种格式与 `linkTemplate`；
 * - 线路剧集支持 `no-channel` / `index-grouped` 两种格式；
 * - 播放直链优先走纯 HTTP 源码正则提取（秒开），未命中则调起离屏 WebView 拦截请求按 `matchVideoUrl` 嗅探。
 */
internal class AnimekoSelectorRuntime(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val httpClient = com.anibox.core.network.SharedHttpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun search(source: TvboxVodSource, keyword: String): List<TvboxSearchItem> = withContext(Dispatchers.IO) {
        val cfg = parseSearchConfig(source)
        val searchUrl = buildSearchUrl(cfg.str("searchUrl"), keyword)
        require(searchUrl.isNotBlank()) { "缺少 searchUrl 配置" }
        val baseUrl = resolveBaseUrl(cfg.str("rawBaseUrl"), searchUrl)
        val ua = resolveUserAgent(cfg)
        val body = httpGet(searchUrl, ua, baseUrl)

        val formatId = cfg.str("subjectFormatId").ifBlank { "a" }
        val pairs: List<Pair<String, String>> = when (formatId) {
            "json-path-indexed" -> {
                val subCfg = cfg.obj("selectorSubjectFormatJsonPathIndexed")
                val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
                    ?: return@withContext emptyList()
                val names = AnimekoJsonPath.selectStrings(root, subCfg.str("selectNames").ifBlank { "$[*]['title','name']" })
                val links = AnimekoJsonPath.selectStrings(root, subCfg.str("selectLinks").ifBlank { "$[*]['url','link']" })
                val tmpl = subCfg.str("linkTemplate")
                names.zip(links).mapNotNull { (n, l) ->
                    val resolved = applyLinkTemplate(l, baseUrl, tmpl)
                    if (n.isNotBlank() && resolved.isNotBlank()) n to resolved else null
                }
            }

            "indexed" -> {
                val subCfg = cfg.obj("selectorSubjectFormatIndexed")
                val doc = Jsoup.parse(body, baseUrl)
                val selectNames = subCfg.str("selectNames").ifBlank { ".search-box .thumb-content > .thumb-txt" }
                val selectLinks = subCfg.str("selectLinks").ifBlank { ".search-box .thumb-menu > a" }
                val tmpl = subCfg.str("linkTemplate")
                val names = doc.select(selectNames).mapNotNull { it.text().trim().takeIf { s -> s.isNotEmpty() } }
                val links = doc.select(selectLinks).mapNotNull { it.attr("href").trim().takeIf { s -> s.isNotEmpty() } }
                names.zip(links).mapNotNull { (n, l) ->
                    val resolved = applyLinkTemplate(l, baseUrl, tmpl)
                    if (n.isNotBlank() && resolved.isNotBlank()) n to resolved else null
                }
            }

            else -> {
                val subCfg = cfg.obj("selectorSubjectFormatA")
                val doc = Jsoup.parse(body, baseUrl)
                val selectLists = subCfg.str("selectLists").ifBlank { "div.video-info-header > a" }
                val tmpl = subCfg.str("linkTemplate")
                doc.select(selectLists).mapNotNull { a ->
                    val name = a.attr("title").trim().ifBlank { a.text().trim() }
                    val href = a.attr("href").trim()
                    val resolved = applyLinkTemplate(href, baseUrl, tmpl)
                    if (name.isNotBlank() && resolved.isNotBlank()) name to resolved else null
                }
            }
        }

        pairs.distinctBy { it.second }.take(20).map { (title, url) ->
            TvboxSearchItem(
                sourceId = source.id,
                sourceName = source.name,
                kind = TvboxSourceKind.ANI_SELECTOR,
                vodId = url,
                title = title,
            )
        }
    }

    suspend fun fetchRoads(source: TvboxVodSource, subjectUrl: String): Result<List<TvboxRoad>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cfg = parseSearchConfig(source)
                val baseUrl = resolveBaseUrl(cfg.str("rawBaseUrl"), subjectUrl.ifBlank { cfg.str("searchUrl") })
                val ua = resolveUserAgent(cfg)
                val html = httpGet(subjectUrl, ua, baseUrl)
                val doc = Jsoup.parse(html, baseUrl)
                val formatId = cfg.str("channelFormatId").ifBlank { "no-channel" }

                val roads = if (formatId == "index-grouped") {
                    val chCfg = cfg.obj("selectorChannelFormatFlattened")
                    val chNameSel = chCfg.str("selectChannelNames").ifBlank { ".anthology-tab > .swiper-wrapper a" }
                    val chRegexRaw = chCfg.str("matchChannelName")
                    val chRegex = chRegexRaw.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it) }.getOrNull() }
                    val listSel = chCfg.str("selectEpisodeLists").ifBlank { ".anthology-list-box" }
                    val epSel = chCfg.str("selectEpisodesFromList").ifBlank { "a" }
                    val epLinkSel = chCfg.str("selectEpisodeLinksFromList")

                    val rawChNames = doc.select(chNameSel).mapNotNull { el ->
                        val t = el.text().trim()
                        if (t.isEmpty()) null else extractChannelName(t, chRegex)
                    }
                    val listEls = doc.select(listSel)
                    listEls.mapIndexedNotNull { idx, container ->
                        val eps = extractEpisodesFromElement(container, epSel, epLinkSel, baseUrl)
                        if (eps.isEmpty()) null else {
                            val chName = rawChNames.getOrNull(idx).orEmpty().ifBlank { "线路 ${idx + 1}" }
                            TvboxRoad(name = chName, episodes = eps)
                        }
                    }
                } else {
                    val noChCfg = cfg.obj("selectorChannelFormatNoChannel")
                    val epSel = noChCfg.str("selectEpisodes").ifBlank {
                        noChCfg.str("selectEpisodesFromList").ifBlank { "a" }
                    }
                    val epLinkSel = noChCfg.str("selectEpisodeLinks")
                    val eps = extractEpisodesFromElement(doc, epSel, epLinkSel, baseUrl)
                    if (eps.isEmpty()) emptyList() else listOf(TvboxRoad(name = source.name, episodes = eps))
                }

                if (roads.isEmpty()) error("未解析到可用剧集列表")
                roads
            }
        }

    suspend fun resolvePlayUrl(source: TvboxVodSource, episodeUrl: String): Result<TvboxResolvedPlay> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cfg = parseSearchConfig(source)
                val matchVideo = cfg.obj("matchVideo")
                val videoHeaders = matchVideo.obj("addHeadersToVideo")
                val videoRegex = runCatching {
                    Regex(matchVideo.str("matchVideoUrl").ifBlank { DEFAULT_MATCH_VIDEO_REGEX })
                }.getOrElse { Regex(DEFAULT_MATCH_VIDEO_REGEX) }
                val ua = resolveUserAgent(cfg)
                val referer = videoHeaders.str("referer").ifBlank { episodeUrl }
                val cookies = matchVideo.str("cookies")

                if (videoRegex.containsMatchIn(episodeUrl)) {
                    return@runCatching TvboxResolvedPlay(url = episodeUrl, referer = referer, userAgent = ua)
                }

                // 1) 纯 HTTP 源码直提（多数站把 m3u8/mp4 写在播放器 JSON 中，0.5s 秒开）
                val directFromHtml = runCatching {
                    val html = httpGet(episodeUrl, ua, referer)
                    extractDirectVideoFromHtml(html, videoRegex)
                }.getOrNull()
                if (!directFromHtml.isNullOrBlank()) {
                    return@runCatching TvboxResolvedPlay(url = directFromHtml, referer = referer, userAgent = ua)
                }

                // 2) 兜底：离屏 WebView 拦截网络请求按 matchVideoUrl 嗅探
                val sniffed = sniffWithHiddenWebView(
                    pageUrl = episodeUrl,
                    userAgent = ua,
                    cookies = cookies,
                    videoRegex = videoRegex,
                ) ?: error("未嗅探到可播放的视频直链")
                TvboxResolvedPlay(url = sniffed, referer = referer, userAgent = ua)
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun sniffWithHiddenWebView(
        pageUrl: String,
        userAgent: String,
        cookies: String,
        videoRegex: Regex,
        timeoutMs: Long = 14_000L,
    ): String? {
        val result = CompletableDeferred<String?>()
        var holderWebView: WebView? = null

        mainHandler.post {
            runCatching {
                if (cookies.isNotBlank()) {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cookies.lines().map { it.trim() }.filter { it.contains('=') }.forEach { line ->
                        cm.setCookie(pageUrl, line)
                    }
                }
                val wv = WebView(appContext)
                holderWebView = wv
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    blockNetworkImage = true
                    if (userAgent.isNotBlank()) userAgentString = userAgent
                }
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val url = request?.url?.toString().orEmpty()
                        if (url.startsWith("http") && videoRegex.containsMatchIn(url) && !isIgnoredAsset(url)) {
                            result.complete(url)
                        }
                        return super.shouldInterceptRequest(view, request)
                    }
                }
                wv.loadUrl(pageUrl)
            }.onFailure {
                result.complete(null)
            }
        }

        return try {
            withTimeoutOrNull(timeoutMs) { result.await() }
        } finally {
            mainHandler.post {
                runCatching {
                    holderWebView?.stopLoading()
                    holderWebView?.loadUrl("about:blank")
                    holderWebView?.destroy()
                }
            }
        }
    }

    private fun extractDirectVideoFromHtml(html: String, videoRegex: Regex): String? {
        val unescaped = html.replace("\\/", "/")
        val urlFinder = Regex("""https?://[^\s"'<>\\]+""")
        for (m in urlFinder.findAll(unescaped)) {
            val candidate = m.value.trimEnd(',', ';', ')', ']')
            if (videoRegex.containsMatchIn(candidate) && !isIgnoredAsset(candidate)) {
                return candidate
            }
        }
        return null
    }

    private fun isIgnoredAsset(url: String): Boolean {
        val lower = url.lowercase()
        return lower.endsWith(".js") || lower.endsWith(".css") || lower.endsWith(".png") ||
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") ||
            lower.endsWith(".svg") || lower.endsWith(".woff2")
    }

    private fun extractEpisodesFromElement(
        root: org.jsoup.nodes.Element,
        epSel: String,
        epLinkSel: String,
        baseUrl: String,
    ): List<TvboxEpisode> {
        val nameEls = root.select(epSel)
        if (epLinkSel.isBlank()) {
            return nameEls.mapNotNull { el ->
                val name = el.text().trim()
                val href = el.attr("href").trim().ifBlank { el.selectFirst("a")?.attr("href")?.trim().orEmpty() }
                val abs = resolveAbsUrl(baseUrl, href)
                if (name.isNotBlank() && abs.isNotBlank()) TvboxEpisode(name = name, url = abs) else null
            }
        }
        val linkEls = root.select(epLinkSel)
        return nameEls.zip(linkEls).mapNotNull { (nEl, lEl) ->
            val name = nEl.text().trim()
            val href = lEl.attr("href").trim()
            val abs = resolveAbsUrl(baseUrl, href)
            if (name.isNotBlank() && abs.isNotBlank()) TvboxEpisode(name = name, url = abs) else null
        }
    }

    private fun extractChannelName(raw: String, regex: Regex?): String {
        if (regex == null) return raw
        val m = regex.find(raw) ?: return raw
        val named = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { m.groups["ch"]?.value }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        return named
            ?: m.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?: raw
    }

    private fun httpGet(url: String, userAgent: String, referer: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .apply { if (referer.isNotBlank()) header("Referer", referer) }
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}: ${text.take(120)}")
            }
            return text
        }
    }

    private fun parseSearchConfig(source: TvboxVodSource): JsonObject {
        val args = runCatching { json.parseToJsonElement(source.ext) as? JsonObject }.getOrNull()
        return (args?.get("searchConfig") as? JsonObject) ?: JsonObject(emptyMap())
    }

    private fun buildSearchUrl(template: String, keyword: String): String {
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        return template
            .replace("{keyword}", encoded)
            .replace("@keyword", encoded)
            .replace("%s", encoded)
    }

    private fun resolveUserAgent(cfg: JsonObject): String {
        val topUa = cfg.str("userAgent")
        if (topUa.isNotBlank()) return topUa
        val videoUa = cfg.obj("matchVideo").obj("addHeadersToVideo").str("userAgent")
        return videoUa.ifBlank { DEFAULT_UA }
    }

    private fun resolveBaseUrl(rawBase: String, fallbackUrl: String): String {
        if (rawBase.isNotBlank()) return rawBase.trimEnd('/')
        return runCatching {
            val u = URI(fallbackUrl)
            val portPart = if (u.port > 0) ":${u.port}" else ""
            "${u.scheme}://${u.host}$portPart"
        }.getOrDefault(fallbackUrl.trimEnd('/'))
    }

    private fun applyLinkTemplate(href: String, baseUrl: String, template: String): String {
        if (href.isBlank()) return ""
        val raw = if (template.isNotBlank()) template.replace("{value}", href) else href
        return resolveAbsUrl(baseUrl, raw)
    }

    private fun resolveAbsUrl(baseUrl: String, raw: String): String {
        val s = raw.trim()
        if (s.isBlank()) return ""
        if (s.startsWith("http://") || s.startsWith("https://")) return s
        if (s.startsWith("//")) return "https:$s"
        return runCatching { URI("$baseUrl/").resolve(s).toString() }.getOrDefault("$baseUrl/${s.trimStart('/')}")
    }

    private fun JsonObject.obj(key: String): JsonObject = (this[key] as? JsonObject) ?: JsonObject(emptyMap())
    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private companion object {
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        const val DEFAULT_MATCH_VIDEO_REGEX =
            """(^https?://(?!.*https?://).+((\.mp4)|(\.mkv)|(m3u8)).*(\?.+)?)|(akamaized)|(bilivideo\.com)"""
    }
}
