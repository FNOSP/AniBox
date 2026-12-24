package com.anibox.mobile.ui.novel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.select.Elements
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import kotlin.math.abs

data class ExploreCategory(
    val title: String,
    val url: String,
)

/**
 * 原生轻量级 Legado（阅读 3.0）书源规则执行引擎（零额外依赖，基于 Jsoup + org.json）：
 * - 支持 JSONPath（`$.a.b`、`{{$.field}}` 模板插值）
 * - 支持 Legado 链式 CSS/Jsoup 选择器（`class.x.0@tag.a.0@href`、`id.list.0@tag.a`、`@css:...`、`[0:1]`、`.-1`）
 * - 支持正则替换（`##pattern##replacement`）
 * - 支持 GET / POST 与 GBK / UTF-8 编码自动适配
 */
object LegadoRuleEngine {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    fun parseExploreCategories(rawRuleJson: String): List<ExploreCategory> {
        if (rawRuleJson.isBlank()) return emptyList()
        val obj = runCatching { JSONObject(rawRuleJson) }.getOrNull() ?: return emptyList()
        val raw = obj.optString("exploreUrl", "").trim()
        if (raw.isEmpty() || raw.startsWith("@js:") || raw.startsWith("<js>")) return emptyList()

        // 兼容 JSON 数组格式与 `标题::链接` 换行格式
        if (raw.startsWith("[")) {
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val title = item.optString("title").trim()
                        val url = item.optString("url").trim()
                        if (title.isNotEmpty() && url.isNotEmpty()) {
                            add(ExploreCategory(title, url))
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }

        return raw.lines().mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || !trimmed.contains("::")) return@mapNotNull null
            val parts = trimmed.split("::", limit = 2)
            val title = parts[0].trim()
            val url = parts.getOrNull(1)?.trim().orEmpty()
            if (title.isNotEmpty() && url.isNotEmpty()) ExploreCategory(title, url) else null
        }
    }

    suspend fun fetchExplore(
        source: NovelBookSource,
        categoryUrl: String,
        page: Int = 1,
    ): Result<List<ArchiveNovel>> = withContext(Dispatchers.IO) {
        runCatching {
            val ruleObj = JSONObject(source.rawRuleJson)
            val exploreRule = ruleObj.optJSONObject("ruleExplore")
                ?.takeIf { it.optString("bookList").isNotBlank() }
                ?: ruleObj.optJSONObject("ruleSearch")
                ?: throw IllegalStateException("该书源未定义发现/列表解析规则")

            val reqUrl = resolveTemplateUrl(source.baseUrl, categoryUrl, key = "", page = page)
            val body = executeRequest(reqUrl, source.baseUrl, source.cookie)
            parseBookList(body, exploreRule, source)
        }
    }

    suspend fun search(
        source: NovelBookSource,
        keyword: String,
        page: Int = 1,
    ): Result<List<ArchiveNovel>> = withContext(Dispatchers.IO) {
        runCatching {
            val ruleObj = JSONObject(source.rawRuleJson)
            val searchUrlRaw = ruleObj.optString("searchUrl", "").trim()
            val searchRule = ruleObj.optJSONObject("ruleSearch")
                ?: throw IllegalStateException("该书源不支持搜索")
            if (searchUrlRaw.isEmpty() || searchUrlRaw.startsWith("@js:") || searchUrlRaw.startsWith("<js>")) {
                throw IllegalStateException("该书源搜索规则需要 JS 运行环境")
            }
            val reqUrl = resolveTemplateUrl(source.baseUrl, searchUrlRaw, key = keyword, page = page)
            val body = executeRequest(reqUrl, source.baseUrl, source.cookie)
            parseBookList(body, searchRule, source)
        }
    }

    suspend fun fetchBookDetail(
        source: NovelBookSource,
        book: ArchiveNovel,
    ): Result<ArchiveNovel> = withContext(Dispatchers.IO) {
        runCatching {
            val ruleObj = JSONObject(source.rawRuleJson)
            val infoRule = ruleObj.optJSONObject("ruleBookInfo") ?: return@runCatching book
            val targetUrl = absolutizeUrl(source.baseUrl, book.bookUrl)
            if (targetUrl.isBlank()) return@runCatching book
            val body = executeRequest(targetUrl, source.baseUrl, source.cookie)

            val trimmed = body.trim()
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                val root = JSONTokener(trimmed).nextValue()
                val initPath = infoRule.optString("init", "")
                val node = if (initPath.isNotBlank()) evalJsonNode(root, initPath) ?: root else root
                val title = evalJsonField(node, infoRule.optString("name")).ifBlank { book.title }
                val author = evalJsonField(node, infoRule.optString("author")).ifBlank { book.author }
                val intro = evalJsonField(node, infoRule.optString("intro"))
                    .replace("<br>", "\n", ignoreCase = true)
                    .ifBlank { book.summary }
                val cover = absolutizeUrl(source.baseUrl, evalJsonField(node, infoRule.optString("coverUrl")))
                    .ifBlank { book.coverUrl.orEmpty() }
                val tocUrl = absolutizeUrl(source.baseUrl, evalJsonField(node, infoRule.optString("tocUrl")))
                    .ifBlank { targetUrl }
                val wordCount = evalJsonField(node, infoRule.optString("wordCount")).ifBlank { book.wordCount }
                val kind = evalJsonField(node, infoRule.optString("kind")).ifBlank { book.genre }
                book.copy(
                    title = title,
                    author = author,
                    summary = intro,
                    coverUrl = cover.ifBlank { null },
                    tocUrl = tocUrl,
                    wordCount = wordCount,
                    genre = kind.substringBefore(',').ifBlank { book.genre },
                    isComplete = kind.contains("完结") || kind.contains("完本") || kind.contains("50") || book.isComplete,
                )
            } else {
                val doc = Jsoup.parse(body, targetUrl)
                val title = evalJsoupText(doc, infoRule.optString("name")).ifBlank { book.title }
                val author = evalJsoupText(doc, infoRule.optString("author")).ifBlank { book.author }
                val introRaw = evalJsoupText(doc, infoRule.optString("intro"))
                val intro = Jsoup.parse(introRaw).text().ifBlank { book.summary }
                val cover = absolutizeUrl(source.baseUrl, evalJsoupText(doc, infoRule.optString("coverUrl")))
                    .ifBlank { book.coverUrl.orEmpty() }
                val tocRaw = evalJsoupText(doc, infoRule.optString("tocUrl"))
                val tocUrl = if (tocRaw.isNotBlank()) absolutizeUrl(source.baseUrl, tocRaw) else targetUrl
                val kind = evalJsoupText(doc, infoRule.optString("kind")).ifBlank { book.genre }
                book.copy(
                    title = title,
                    author = author,
                    summary = intro,
                    coverUrl = cover.ifBlank { null },
                    tocUrl = tocUrl,
                    genre = kind.ifBlank { book.genre },
                    isComplete = kind.contains("完结") || kind.contains("完本") || book.isComplete,
                )
            }
        }
    }

    suspend fun fetchToc(
        source: NovelBookSource,
        book: ArchiveNovel,
    ): Result<List<NovelVolume>> = withContext(Dispatchers.IO) {
        runCatching {
            val ruleObj = JSONObject(source.rawRuleJson)
            val tocRule = ruleObj.optJSONObject("ruleToc")
                ?: throw IllegalStateException("该书源未定义目录规则")

            var targetUrl = absolutizeUrl(source.baseUrl, book.tocUrl.ifBlank { book.bookUrl })
            // 若 book.tocUrl 尚未解析且详情规则里有 tocUrl，先补一次详情
            if (book.tocUrl.isBlank() && ruleObj.optJSONObject("ruleBookInfo")?.optString("tocUrl").orEmpty().isNotBlank()) {
                val refreshed = fetchBookDetail(source, book).getOrNull()
                if (refreshed != null && refreshed.tocUrl.isNotBlank()) {
                    targetUrl = absolutizeUrl(source.baseUrl, refreshed.tocUrl)
                }
            }
            require(targetUrl.isNotBlank()) { "缺少目录地址" }

            val body = executeRequest(targetUrl, source.baseUrl, source.cookie)
            val chapters = mutableListOf<NovelChapter>()
            val trimmed = body.trim()
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                val root = JSONTokener(trimmed).nextValue()
                val listNode = evalJsonNode(root, tocRule.optString("chapterList"))
                if (listNode is JSONArray) {
                    for (i in 0 until listNode.length()) {
                        val item = listNode.opt(i) ?: continue
                        val name = evalJsonField(item, tocRule.optString("chapterName")).trim()
                        val url = absolutizeUrl(source.baseUrl, evalJsonField(item, tocRule.optString("chapterUrl")))
                        if (name.isNotEmpty() && url.isNotEmpty()) {
                            chapters.add(
                                NovelChapter(
                                    cid = i.toString(),
                                    title = name,
                                    volumeName = "正文目录",
                                    index = chapters.size,
                                    url = url,
                                ),
                            )
                        }
                    }
                }
            } else {
                val doc = Jsoup.parse(body, targetUrl)
                val elements = evalJsoupElements(doc, tocRule.optString("chapterList"))
                val nameRule = tocRule.optString("chapterName", "text")
                val urlRule = tocRule.optString("chapterUrl", "href")
                for (el in elements) {
                    val name = evalJsoupText(el, nameRule).trim()
                    val href = evalJsoupText(el, urlRule).trim()
                    val url = absolutizeUrl(targetUrl, href)
                    if (name.isNotEmpty() && url.isNotEmpty()) {
                        chapters.add(
                            NovelChapter(
                                cid = chapters.size.toString(),
                                title = name,
                                volumeName = "正文目录",
                                index = chapters.size,
                                url = url,
                            ),
                        )
                    }
                }
            }
            if (chapters.isEmpty()) {
                throw IllegalStateException("未能解析出章节目录")
            }
            listOf(NovelVolume(name = "正文目录", chapters = chapters))
        }
    }

    suspend fun fetchChapterContent(
        source: NovelBookSource,
        chapter: NovelChapter,
    ): Result<NovelChapterContent> = withContext(Dispatchers.IO) {
        runCatching {
            val ruleObj = JSONObject(source.rawRuleJson)
            val contentRule = ruleObj.optJSONObject("ruleContent")
                ?: throw IllegalStateException("该书源未定义正文规则")
            val targetUrl = absolutizeUrl(source.baseUrl, chapter.url)
            require(targetUrl.isNotBlank()) { "缺少章节地址" }

            val body = executeRequest(targetUrl, source.baseUrl, source.cookie)
            val contentExpr = contentRule.optString("content", "")
            val replaceRegex = contentRule.optString("replaceRegex", "")

            var rawText = if (body.trim().startsWith("{") || body.trim().startsWith("[")) {
                val root = JSONTokener(body.trim()).nextValue()
                evalJsonField(root, contentExpr)
            } else {
                val doc = Jsoup.parse(body, targetUrl)
                val htmlOrText = evalJsoupText(doc, contentExpr)
                htmlOrText
                    .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                    .replace(Regex("</p>|</div>", RegexOption.IGNORE_CASE), "\n")
                    .replace(Regex("<[^>]+>"), "")
                    .replace("&nbsp;", " ")
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
            }

            if (replaceRegex.isNotBlank()) {
                rawText = applyRegexReplacements(rawText, replaceRegex)
            }

            val paragraphs = rawText
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .replace("\u3000", " ")
                .split("\n")
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            if (paragraphs.isEmpty()) {
                throw IllegalStateException("章节正文为空")
            }
            NovelChapterContent(title = chapter.title, paragraphs = paragraphs)
        }
    }

    private fun parseBookList(
        body: String,
        rule: JSONObject,
        source: NovelBookSource,
    ): List<ArchiveNovel> {
        val listRule = rule.optString("bookList", "").trim()
        if (listRule.isEmpty()) return emptyList()
        val result = mutableListOf<ArchiveNovel>()
        val trimmed = body.trim()

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val root = JSONTokener(trimmed).nextValue()
            val listNode = evalJsonNode(root, listRule)
            if (listNode is JSONArray) {
                for (i in 0 until listNode.length()) {
                    val item = listNode.opt(i) ?: continue
                    val title = evalJsonField(item, rule.optString("name")).trim()
                    val bookUrl = absolutizeUrl(source.baseUrl, evalJsonField(item, rule.optString("bookUrl")))
                    if (title.isEmpty() || bookUrl.isEmpty()) continue
                    val author = evalJsonField(item, rule.optString("author")).trim()
                    val cover = absolutizeUrl(source.baseUrl, evalJsonField(item, rule.optString("coverUrl")))
                    val intro = evalJsonField(item, rule.optString("intro")).trim()
                    val kind = evalJsonField(item, rule.optString("kind")).trim()
                    val words = evalJsonField(item, rule.optString("wordCount")).trim()
                    val id = stableBookId(source.id, bookUrl)
                    result.add(
                        ArchiveNovel(
                            id = id,
                            title = title,
                            author = author.ifBlank { "未知作者" },
                            genre = kind.substringBefore(',').ifBlank { source.group },
                            summary = intro,
                            coverUrl = cover.ifBlank { null },
                            colors = NovelLibraryStore.paletteForId(id),
                            isComplete = kind.contains("完结") || kind.contains("完本") || kind.contains("50"),
                            wordCount = words,
                            sourceId = source.id,
                            sourceLabel = source.name,
                            bookUrl = bookUrl,
                        ),
                    )
                }
            }
            return result
        }

        val doc = Jsoup.parse(body, source.baseUrl)
        val elements = evalJsoupElements(doc, listRule)
        for (el in elements) {
            val title = evalJsoupText(el, rule.optString("name")).trim()
            val rawUrl = evalJsoupText(el, rule.optString("bookUrl")).trim()
            val bookUrl = absolutizeUrl(source.baseUrl, rawUrl)
            if (title.isEmpty() || bookUrl.isEmpty()) continue
            val author = evalJsoupText(el, rule.optString("author")).trim()
            val rawCover = evalJsoupText(el, rule.optString("coverUrl")).trim()
            val cover = absolutizeUrl(source.baseUrl, rawCover)
            val intro = evalJsoupText(el, rule.optString("intro")).trim()
            val kind = evalJsoupText(el, rule.optString("kind")).trim()
            val id = stableBookId(source.id, bookUrl)
            result.add(
                ArchiveNovel(
                    id = id,
                    title = title,
                    author = author.ifBlank { "未知作者" },
                    genre = kind.ifBlank { source.group },
                    summary = intro,
                    coverUrl = cover.ifBlank { null },
                    colors = NovelLibraryStore.paletteForId(id),
                    isComplete = kind.contains("完结") || kind.contains("完本"),
                    sourceId = source.id,
                    sourceLabel = source.name,
                    bookUrl = bookUrl,
                ),
            )
        }
        return result
    }

    private fun stableBookId(sourceId: String, bookUrl: String): Int =
        100_000 + (abs("$sourceId::$bookUrl".hashCode()) % 799_000)

    // ---- HTTP 请求执行（支持 Legado `url,{method,body,charset}` 语法）----

    private fun resolveTemplateUrl(baseUrl: String, template: String, key: String, page: Int): String {
        val commaIdx = template.indexOf(",{")
        val rawPath = if (commaIdx > 0) template.substring(0, commaIdx) else template
        val opts = if (commaIdx > 0) template.substring(commaIdx + 1) else ""
        val charsetName = Regex("['\"]charset['\"]\\s*:\\s*['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE)
            .find(opts)?.groupValues?.get(1) ?: "UTF-8"
        val encodedKey = runCatching { URLEncoder.encode(key, charsetName) }.getOrDefault(key)

        val resolvedPath = rawPath
            .replace("{{key}}", encodedKey)
            .replace("{{page}}", page.toString())
        val resolvedOpts = opts
            .replace("{{key}}", encodedKey)
            .replace("{{page}}", page.toString())
        val absUrl = absolutizeUrl(baseUrl, resolvedPath)
        return if (resolvedOpts.isNotEmpty()) "$absUrl,$resolvedOpts" else absUrl
    }

    private fun executeRequest(spec: String, referer: String, cookie: String): String {
        val commaIdx = spec.indexOf(",{")
        val rawUrlStr = (if (commaIdx > 0) spec.substring(0, commaIdx) else spec).trim()
        val urlStr = encodeNonAsciiInUrl(rawUrlStr)
        val optsStr = if (commaIdx > 0) spec.substring(commaIdx + 1).trim() else ""

        var method = "GET"
        var bodyStr = ""
        var charsetName = ""
        if (optsStr.isNotEmpty()) {
            val normalizedJson = optsStr.replace('\'', '"')
            runCatching { JSONObject(normalizedJson) }.getOrNull()?.let { o ->
                method = o.optString("method", "GET").uppercase()
                bodyStr = o.optString("body", "")
                charsetName = o.optString("charset", "")
            }
        }

        var lastError: Throwable? = null
        repeat(2) { attempt ->
            try {
                var currentUrl = urlStr
                var currentMethod = method
                var currentReferer = referer
                for (hop in 0 until 6) {
                    val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = currentMethod
                        connectTimeout = 15_000
                        readTimeout = 20_000
                        // 手动处理重定向以兼容 HTTPS <-> HTTP 跨协议跳转
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", UA)
                        setRequestProperty("Referer", currentReferer)
                        setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json,*/*;q=0.8")
                        if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
                        if (currentMethod == "POST") {
                            doOutput = true
                            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                        }
                    }
                    try {
                        if (currentMethod == "POST" && bodyStr.isNotEmpty()) {
                            conn.outputStream.use { it.write(bodyStr.toByteArray(Charsets.UTF_8)) }
                        }
                        val code = conn.responseCode
                        if (code in setOf(301, 302, 303, 307, 308)) {
                            val loc = conn.getHeaderField("Location")?.trim().orEmpty()
                            if (loc.isNotEmpty()) {
                                currentReferer = currentUrl
                                currentUrl = encodeNonAsciiInUrl(URL(URL(currentUrl), loc).toString())
                                if (code == 301 || code == 302 || code == 303) {
                                    currentMethod = "GET"
                                }
                                continue
                            }
                        }
                        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                        if (code !in 200..299) {
                            throw IllegalStateException("HTTP $code")
                        }
                        val detectedCharset = detectCharset(charsetName, conn.contentType, bytes)
                        return String(bytes, detectedCharset)
                    } finally {
                        conn.disconnect()
                    }
                }
                throw IllegalStateException("重定向次数过多")
            } catch (e: Throwable) {
                lastError = e
                // 仅对网络超时/瞬断重试一次；明确的 HTTP 4xx 直接抛出
                if (e is IllegalStateException && e.message?.startsWith("HTTP 4") == true) {
                    throw e
                }
                if (attempt == 0) {
                    runCatching { Thread.sleep(400) }
                }
            }
        }
        throw lastError ?: IllegalStateException("网络请求失败")
    }

    private fun encodeNonAsciiInUrl(url: String): String {
        if (url.all { it.code in 0x21..0x7E }) return url
        val sb = StringBuilder(url.length + 16)
        for (ch in url) {
            if (ch.code in 0x21..0x7E) {
                sb.append(ch)
            } else if (ch == ' ') {
                sb.append("%20")
            } else {
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                for (b in bytes) {
                    sb.append('%')
                    sb.append(((b.toInt() ushr 4) and 0xF).toString(16).uppercase())
                    sb.append((b.toInt() and 0xF).toString(16).uppercase())
                }
            }
        }
        return sb.toString()
    }

    private fun detectCharset(hint: String, contentType: String?, bytes: ByteArray): Charset {
        val h = hint.lowercase()
        if (h.contains("gb")) return Charset.forName("GB18030")
        if (h.contains("utf")) return Charsets.UTF_8
        val ct = contentType.orEmpty().lowercase()
        if (ct.contains("gbk") || ct.contains("gb2312") || ct.contains("gb18030")) {
            return Charset.forName("GB18030")
        }
        val head = String(bytes, 0, bytes.size.coerceAtMost(1024), Charsets.ISO_8859_1).lowercase()
        if (head.contains("charset=gbk") || head.contains("charset=\"gbk\"") || head.contains("charset=gb2312")) {
            return Charset.forName("GB18030")
        }
        return Charsets.UTF_8
    }

    // ---- JSONPath 与模板插值求值 ----

    private fun evalJsonNode(root: Any?, path: String): Any? {
        if (root == null || path.isBlank()) return null
        val trimmed = path.trim()
        // 兼容 `$..key[*]` 递归字段查找
        if (trimmed.startsWith("$..")) {
            val targetKey = trimmed.removePrefix("$..").removeSuffix("[*]").substringBefore('.').trim()
            if (targetKey.isEmpty()) return null
            return findJsonKeyRecursive(root, targetKey)
        }
        val cleaned = trimmed.removePrefix("$.").removePrefix("$").replace("[*]", "")
        if (cleaned.isEmpty()) return root
        var cur: Any? = root
        for (part in cleaned.split('.')) {
            if (part.isEmpty()) continue
            cur = when (cur) {
                is JSONObject -> cur.opt(part)
                is JSONArray -> part.toIntOrNull()?.let { cur.opt(it) }
                else -> null
            }
            if (cur == null || cur == JSONObject.NULL) return null
        }
        return cur
    }

    private fun findJsonKeyRecursive(node: Any?, key: String): Any? {
        when (node) {
            is JSONObject -> {
                if (node.has(key)) return node.opt(key)
                val it = node.keys()
                while (it.hasNext()) {
                    val found = findJsonKeyRecursive(node.opt(it.next()), key)
                    if (found != null) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findJsonKeyRecursive(node.opt(i), key)
                    if (found != null) return found
                }
            }
        }
        return null
    }

    private fun evalJsonField(node: Any?, ruleRaw: String): String {
        if (node == null || ruleRaw.isBlank()) return ""
        val withoutJs = ruleRaw.substringBefore("@js:").substringBefore("<js>").trim()
        val regexSplitIdx = withoutJs.indexOf("##")
        val expr = if (regexSplitIdx >= 0) withoutJs.substring(0, regexSplitIdx).trim() else withoutJs
        val regexPart = if (regexSplitIdx >= 0) withoutJs.substring(regexIdxOrEnd(withoutJs, regexSplitIdx)) else ""

        val rawVal = if (expr.contains("{{")) {
            Regex("\\{\\{([^}]+)\\}\\}").replace(expr) { m ->
                val inner = m.groupValues[1].trim()
                evalJsonNode(node, inner)?.toString().orEmpty()
            }
        } else if (expr.contains("{\$")) {
            Regex("\\{(\\$[^}]+)\\}").replace(expr) { m ->
                val inner = m.groupValues[1].trim()
                evalJsonNode(node, inner)?.toString().orEmpty()
            }
        } else if (expr.startsWith("$")) {
            evalJsonNode(node, expr)?.toString().orEmpty()
        } else {
            expr
        }
        return applyRegexReplacements(rawVal, regexPart).trim()
    }

    private fun regexIdxOrEnd(s: String, idx: Int): Int = idx.coerceIn(0, s.length)

    // ---- Jsoup Legado 链式选择器求值 ----

    private fun evalJsoupElements(root: Element, ruleRaw: String): List<Element> {
        val cleanRule = ruleRaw.substringBefore("@js:").substringBefore("<js>").substringBefore("##").trim()
        if (cleanRule.isEmpty()) return emptyList()
        if (cleanRule.startsWith("@css:")) {
            return root.select(cleanRule.removePrefix("@css:").trim()).toList()
        }
        val segments = cleanRule.split('@').map { it.trim() }.filter { it.isNotEmpty() }
        var current: List<Element> = listOf(root)
        for (seg in segments) {
            current = stepJsoupSegment(current, seg)
            if (current.isEmpty()) break
        }
        return current
    }

    private fun evalJsoupText(root: Element, ruleRaw: String): String {
        if (ruleRaw.isBlank()) return ""
        val withoutJs = ruleRaw.substringBefore("@js:").substringBefore("<js>").trim()
        val regexIdx = withoutJs.indexOf("##")
        val expr = if (regexIdx >= 0) withoutJs.substring(0, regexIdx).trim() else withoutJs
        val regexPart = if (regexIdx >= 0) withoutJs.substring(regexIdx) else ""
        if (expr.isEmpty()) return ""

        val segments = expr.split('@').map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""

        val last = segments.last().lowercase()
        val isAttr = last in setOf("text", "html", "href", "src", "alt", "textnodes", "owntext")
        val selSegments = if (isAttr) segments.dropLast(1) else segments

        val targets = if (selSegments.isEmpty()) {
            listOf(root)
        } else {
            var cur = listOf(root)
            for (seg in selSegments) {
                cur = stepJsoupSegment(cur, seg)
                if (cur.isEmpty()) break
            }
            cur
        }
        if (targets.isEmpty()) return ""

        val extracted = when (last) {
            "html" -> targets.joinToString("\n") { it.html() }
            "href" -> targets.firstNotNullOfOrNull { it.attr("href").takeIf(String::isNotBlank) }.orEmpty()
            "src" -> targets.firstNotNullOfOrNull {
                it.attr("data-src").takeIf(String::isNotBlank)
                    ?: it.attr("src").takeIf(String::isNotBlank)
            }.orEmpty()
            "alt" -> targets.firstNotNullOfOrNull { it.attr("alt").takeIf(String::isNotBlank) }.orEmpty()
            "textnodes", "owntext" -> targets.joinToString("\n") { it.ownText() }
            else -> targets.joinToString("\n") { it.text() }
        }
        return applyRegexReplacements(extracted, regexPart).trim()
    }

    private fun stepJsoupSegment(inputs: List<Element>, seg: String): List<Element> {
        // 支持 Legado 排除语法（如 `tag.tr!0`）
        val exclParts = seg.split('!')
        val cleanSeg = exclParts[0]
        val excludedIndices = exclParts.drop(1).mapNotNull { it.toIntOrNull() }.toSet()

        // 支持 [0:1] 切片
        val sliceMatch = Regex("^(.*?)\\[(\\d+):(\\d+)\\]$").find(cleanSeg)
        val baseSeg = sliceMatch?.groupValues?.get(1) ?: cleanSeg
        val sliceStart = sliceMatch?.groupValues?.get(2)?.toIntOrNull()
        val sliceEnd = sliceMatch?.groupValues?.get(3)?.toIntOrNull()

        val parts = baseSeg.split('.')
        val matched = mutableListOf<Element>()
        val kind = parts.firstOrNull().orEmpty()
        val name = parts.getOrNull(1).orEmpty()
        val idxStr = parts.getOrNull(2)

        for (el in inputs) {
            val found: Elements = when (kind) {
                "class" -> el.getElementsByClass(name)
                "id" -> {
                    val byId = el.getElementById(name)
                    if (byId != null) Elements(byId) else el.select("#$name")
                }
                "tag" -> el.getElementsByTag(name)
                else -> runCatching { el.select(baseSeg) }.getOrElse { Elements() }
            }
            if (idxStr != null) {
                val idx = idxStr.toIntOrNull()
                if (idx != null) {
                    val realIdx = if (idx < 0) found.size + idx else idx
                    if (realIdx in found.indices) matched.add(found[realIdx])
                } else {
                    matched.addAll(found)
                }
            } else {
                matched.addAll(found)
            }
        }
        val filtered = if (excludedIndices.isNotEmpty()) {
            matched.filterIndexed { index, _ ->
                index !in excludedIndices && (index - matched.size) !in excludedIndices
            }
        } else {
            matched
        }
        return if (sliceStart != null && sliceEnd != null) {
            filtered.subList(sliceStart.coerceIn(0, filtered.size), (sliceEnd + 1).coerceIn(0, filtered.size))
        } else {
            filtered
        }
    }

    private fun applyRegexReplacements(input: String, regexPart: String): String {
        if (regexPart.isBlank() || !regexPart.contains("##")) return input
        val tokens = regexPart.split("##")
        val pattern = tokens.getOrNull(1).orEmpty()
        val replacement = tokens.getOrNull(2).orEmpty()
        if (pattern.isEmpty()) return input
        return runCatching {
            Regex(pattern).replace(input, replacement)
        }.getOrDefault(input)
    }

    private fun absolutizeUrl(baseUrl: String, relative: String): String {
        val r = relative.trim()
        if (r.isEmpty()) return ""
        if (r.startsWith("http://") || r.startsWith("https://")) return r
        if (r.startsWith("//")) return "https:$r"
        return runCatching { URL(URL(baseUrl), r).toString() }.getOrDefault(r)
    }
}
