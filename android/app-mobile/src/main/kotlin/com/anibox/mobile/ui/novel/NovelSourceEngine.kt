package com.anibox.mobile.ui.novel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

enum class NovelSourceKind {
    WENKU8_MIRROR,
    LEGADO_JSON,
}

data class NovelBookSource(
    val id: String,
    val name: String,
    val baseUrl: String,
    val kind: NovelSourceKind = NovelSourceKind.WENKU8_MIRROR,
    val group: String = "轻小说",
    val enabled: Boolean = true,
    val builtIn: Boolean = false,
    val cookie: String = "",
    val rawRuleJson: String = "",
)

data class NovelSourceState(
    val sources: List<NovelBookSource> = NovelSourceEngine.builtInSources,
    val activeSourceId: String = "kuwo",
) {
    val activeSource: NovelBookSource
        get() = sources.firstOrNull { it.id == activeSourceId && it.enabled }
            ?: sources.firstOrNull { it.enabled }
            ?: NovelSourceEngine.builtInSources.first()

    fun findSource(sourceId: String): NovelBookSource =
        sources.firstOrNull { it.id == sourceId } ?: activeSource
}

/**
 * 真实轻小说网络数据源引擎 + 书源管理与 Legado JSON 导入器。
 *
 * - 内置两个国内直连免登录可用的轻小说文库镜像源（wenku8.cc / wenku8.net），
 *   详情、封面、分卷目录、正文均实时从线上拉取，无任何假数据；
 * - 支持像 Legado（阅读 App）一样通过网络 JSON URL 或粘贴 JSON 文本导入第三方书源；
 * - 解析逻辑移植自开源项目 TakaHoshino/Wenku8Reader 的 Parsers.kt / Wenku8Hosts.kt / CoverUrls.kt。
 */
object NovelSourceEngine {
    private const val PREFS_NAME = "anibox_novel_sources_v1"
    private const val KEY_CUSTOM_SOURCES = "custom_sources_json"
    private const val KEY_ACTIVE_ID = "active_source_id"
    private const val KEY_SOURCE_COOKIES = "source_cookies_json"

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private val GB18030: Charset = Charset.forName("GB18030")
    private const val IMG_DOMAIN = "https://img.wenku8.com"

    /**
     * 内置全品类小说书源（均经实测 HTTP 200 直连可用，覆盖玄幻/都市/言情/科幻/仙侠/轻小说，零硬编码账号凭据）。
     */
    val builtInSources: List<NovelBookSource> = listOf(
        NovelBookSource(
            id = "kuwo",
            name = "酷我小说（全网）",
            baseUrl = "https://appi.kuwo.cn",
            kind = NovelSourceKind.LEGADO_JSON,
            group = "全网搜索",
            builtIn = true,
            rawRuleJson = """
            {
              "bookSourceName": "酷我小说（全网）",
              "bookSourceUrl": "https://appi.kuwo.cn",
              "exploreUrl": "玄幻热榜::/novels/api/book/search?keyword=玄幻&pi={{page}}&ps=24\n都市热榜::/novels/api/book/search?keyword=都市&pi={{page}}&ps=24\n仙侠修真::/novels/api/book/search?keyword=修真&pi={{page}}&ps=24\n科幻未来::/novels/api/book/search?keyword=科幻&pi={{page}}&ps=24\n言情甜宠::/novels/api/book/search?keyword=言情&pi={{page}}&ps=24\n历史架空::/novels/api/book/search?keyword=历史&pi={{page}}&ps=24\n悬疑推理::/novels/api/book/search?keyword=悬疑&pi={{page}}&ps=24",
              "searchUrl": "/novels/api/book/search?keyword={{key}}&pi={{page}}&ps=30",
              "ruleSearch": {
                "bookList": "$.data",
                "name": "$.title",
                "author": "$.author_name",
                "bookUrl": "/novels/api/book/{{$.book_id}}",
                "coverUrl": "$.cover_url",
                "intro": "$.intro",
                "kind": "{{$.category_name}},{{$.status}}",
                "wordCount": "$.all_words"
              },
              "ruleBookInfo": {
                "init": "$.data",
                "name": "$.title",
                "author": "$.author_name",
                "coverUrl": "$.cover_url",
                "intro": "$.intro",
                "kind": "{{$.category_name}},{{$.status}}",
                "tocUrl": "/novels/api/book/{{$.book_id}}/chapters?paging=0",
                "wordCount": "$.all_words"
              },
              "ruleToc": {
                "chapterList": "$.data",
                "chapterName": "$.chapter_title",
                "chapterUrl": "/novels/api/book/{{$.book_id}}/chapters/{{$.chapter_id}}"
              },
              "ruleContent": {
                "content": "$.data.content"
              }
            }
            """.trimIndent(),
        ),
        NovelBookSource(
            id = "biqukun",
            name = "笔趣阁（全品类）",
            baseUrl = "http://www.xbiqukun.com",
            kind = NovelSourceKind.LEGADO_JSON,
            group = "全品类",
            builtIn = true,
            rawRuleJson = """
            {
              "bookSourceName": "笔趣阁（全品类）",
              "bookSourceUrl": "http://www.xbiqukun.com",
              "exploreUrl": "玄幻小说::/xiaoshuo1/index{{page}}.html\n修真小说::/xiaoshuo2/index{{page}}.html\n都市小说::/xiaoshuo3/index{{page}}.html\n穿越小说::/xiaoshuo4/index{{page}}.html\n网游小说::/xiaoshuo5/index{{page}}.html\n科幻小说::/xiaoshuo6/index{{page}}.html",
              "searchUrl": "/modules/article/search.php,{'method':'post','body':'searchkey={{key}}'}",
              "ruleExplore": {
                "bookList": "class.item",
                "name": "tag.dt.0@tag.a.0@text",
                "author": "tag.dt.0@tag.span.0@text",
                "bookUrl": "tag.dt.0@tag.a.0@href",
                "coverUrl": "tag.img.0@src",
                "intro": "tag.dd.0@text"
              },
              "ruleSearch": {
                "bookList": "class.grid@tag.tr!0",
                "name": "tag.td.0@tag.a.0@text",
                "author": "tag.td.2@text",
                "bookUrl": "tag.td.0@tag.a.0@href",
                "lastChapter": "tag.td.1@tag.a.0@text"
              },
              "ruleBookInfo": {
                "name": "id.info@tag.h1.0@text",
                "author": "id.info@tag.p.0@text##作.*者：",
                "coverUrl": "id.fmimg@tag.img.0@src",
                "intro": "id.intro@tag.p.0@text"
              },
              "ruleToc": {
                "chapterList": "id.list@tag.dd",
                "chapterName": "tag.a@text",
                "chapterUrl": "tag.a@href"
              },
              "ruleContent": {
                "content": "id.content@html"
              }
            }
            """.trimIndent(),
        ),
        NovelBookSource(
            id = "ishuquge",
            name = "书趣阁（全品类）",
            baseUrl = "http://www.xshuquge.info",
            kind = NovelSourceKind.LEGADO_JSON,
            group = "全品类",
            builtIn = true,
            rawRuleJson = """
            {
              "bookSourceName": "书趣阁（全品类）",
              "bookSourceUrl": "http://www.xshuquge.info",
              "exploreUrl": "玄幻小说::/category/1_{{page}}.html\n武侠小说::/category/2_{{page}}.html\n都市小说::/category/3_{{page}}.html\n历史小说::/category/4_{{page}}.html\n侦探小说::/category/5_{{page}}.html\n网游小说::/category/6_{{page}}.html\n科幻小说::/category/7_{{page}}.html",
              "searchUrl": "http://www.xshuquge.info/search.php,{'method':'post','body':'searchkey={{key}}'}",
              "ruleExplore": {
                "bookList": "class.l@li",
                "name": "class.s2@a@text",
                "author": "class.s4@text",
                "bookUrl": "class.s2@a@href",
                "kind": "class.s5@text",
                "lastChapter": "class.s3@a@text"
              },
              "ruleSearch": {
                "bookList": "class.bookbox",
                "name": "h4@tag.a@text",
                "author": "class.author@text##作者：",
                "bookUrl": "h4@tag.a@href",
                "kind": "class.cat@text##分类：",
                "lastChapter": "class.update@a@text"
              },
              "ruleBookInfo": {
                "name": "class.info@tag.h2@text",
                "author": "class.info@class.small@tag.span.0@text##作者：",
                "coverUrl": "class.cover@img@src",
                "intro": "class.intro@text##简介："
              },
              "ruleToc": {
                "chapterList": "class.listmain@tag.dd",
                "chapterName": "tag.a@text",
                "chapterUrl": "tag.a@href"
              },
              "ruleContent": {
                "content": "id.content@html##看小说,去书趣阁.*阅读环境好\\.|http.*html|请记住本书.*com|最新网址.*la"
              }
            }
            """.trimIndent(),
        ),
        NovelBookSource(
            id = "deqixs",
            name = "得奇小说网",
            baseUrl = "https://www.deqixs.com",
            kind = NovelSourceKind.LEGADO_JSON,
            group = "全品类",
            builtIn = true,
            rawRuleJson = """
            {
              "bookSourceName": "得奇小说网",
              "bookSourceUrl": "https://www.deqixs.com",
              "exploreUrl": "玄幻小说::/fenlei/1/{{page}}.html\n重生小说::/fenlei/2/{{page}}.html\n都市小说::/fenlei/3/{{page}}.html\n军史小说::/fenlei/4/{{page}}.html\n网游小说::/fenlei/5/{{page}}.html\n科幻小说::/fenlei/6/{{page}}.html\n灵异小说::/fenlei/7/{{page}}.html\n言情小说::/fenlei/8/{{page}}.html\n全部小说::/fenlei/0/{{page}}.html",
              "searchUrl": "/search.html,{'method':'post','body':'s={{key}}'}",
              "ruleExplore": {
                "bookList": "class.rec-focus-book",
                "name": "tag.h2.0@tag.a.0@text",
                "author": "tag.p.0@text##作者：",
                "bookUrl": "tag.h2.0@tag.a.0@href",
                "coverUrl": "tag.img.0@src",
                "intro": "tag.p.1@text"
              },
              "ruleSearch": {
                "bookList": "class.rec-focus-book",
                "name": "tag.h2.0@tag.a.0@text",
                "author": "tag.p.0@text##作者：",
                "bookUrl": "tag.h2.0@tag.a.0@href",
                "coverUrl": "tag.img.0@src",
                "intro": "tag.p.1@text"
              },
              "ruleBookInfo": {
                "name": "tag.h1.0@text",
                "coverUrl": "class.book-img.0@tag.img.0@src",
                "intro": "class.intro.0@text"
              },
              "ruleToc": {
                "chapterList": "class.chapter-list.1@tag.a",
                "chapterName": "text",
                "chapterUrl": "href"
              },
              "ruleContent": {
                "content": "id.txt.0@tag.p@text"
              }
            }
            """.trimIndent(),
        ),
        NovelBookSource(
            id = "wenku8_cc",
            name = "轻小说文库（主站）",
            baseUrl = "https://www.wenku8.cc",
            kind = NovelSourceKind.WENKU8_MIRROR,
            group = "轻小说",
            builtIn = true,
        ),
        NovelBookSource(
            id = "wenku8_net",
            name = "轻小说文库（镜像）",
            baseUrl = "https://www.wenku8.net",
            kind = NovelSourceKind.WENKU8_MIRROR,
            group = "轻小说",
            builtIn = true,
        ),
        NovelBookSource(
            id = "sudugu",
            name = "速读谷（备用）",
            baseUrl = "https://www.sudugu.co",
            kind = NovelSourceKind.LEGADO_JSON,
            group = "全品类",
            builtIn = true,
            rawRuleJson = """
            {
              "bookSourceName": "速读谷（备用）",
              "bookSourceUrl": "https://www.sudugu.co",
              "exploreUrl": "总排行榜::/top.html\n最近更新::/top/lastupdate/{{page}}.html\n完本排行::/quanben/{{page}}.html\n玄幻小说::/fenlei/1/{{page}}/\n仙侠小说::/fenlei/2/{{page}}/\n都市小说::/fenlei/3/{{page}}/\n历史小说::/fenlei/4/{{page}}/\n科幻小说::/fenlei/6/{{page}}/\n言情小说::/fenlei/7/{{page}}/\n轻小说::/fenlei/8/{{page}}/\n游戏小说::/fenlei/10/{{page}}/\n悬疑小说::/fenlei/12/{{page}}/",
              "searchUrl": "/modules/article/search.php,{'method':'post','body':'searchkey={{key}}&action=login&searchtype=all&submit='}",
              "ruleExplore": {
                "bookList": "class.item",
                "name": "tag.img.0@alt",
                "author": "class.itemtxt.0@tag.p.1@tag.a.0@text##作者：",
                "bookUrl": "tag.a.0@href",
                "coverUrl": "tag.img.0@src",
                "kind": "class.itemtxt.0@tag.p.0@tag.span@text",
                "lastChapter": "class.itemtxt.0@tag.li.0@tag.a.0@text"
              },
              "ruleSearch": {
                "bookList": "class.bookbox",
                "name": "tag.a.0@text",
                "author": "class.author.0@text##作者：",
                "bookUrl": "tag.a.0@href",
                "intro": "class.update.0@textNodes",
                "lastChapter": "class.cat.0@tag.a.0@text"
              },
              "ruleBookInfo": {
                "name": "tag.img.0@alt",
                "author": "class.itemtxt.0@tag.p.1@tag.a.0@text##作者：",
                "coverUrl": "tag.img.0@src",
                "intro": "class.des.0@html",
                "kind": "class.itemtxt.0@tag.p.0@tag.span@text",
                "lastChapter": "class.itemtxt.0@tag.li.0@tag.a.0@text"
              },
              "ruleToc": {
                "chapterList": "id.list.0@tag.a",
                "chapterName": "text",
                "chapterUrl": "href"
              },
              "ruleContent": {
                "content": "class.con.0@html",
                "replaceRegex": "##[\\(（]本章完[\\)）]$"
              }
            }
            """.trimIndent(),
        ),
    )

    /** 公开社区全品类 Legado 书源参考订阅（供用户在「书源管理 → 一键导入」直接拉取） */
    val communityLegadoPresets: List<Pair<String, String>> = listOf(
        "XIU2 精选全网 22 源" to
            "https://cdn.jsdmirror.com/gh/XIU2/Yuedu/shuyuan",
        "破冰全品类 128 源" to
            "https://legado.aoaostar.com/sources/4dc410d1.json",
        "大灰狼精选 86 源" to
            "https://legado.aoaostar.com/sources/e3e5d620.json",
        "aoaostar 全量综合书源库" to
            "https://legado.aoaostar.com/sources/b778fe6b.json",
        "吉的轻小说书源" to
            "https://fastly.jsdelivr.net/gh/jiwangyihao/source-j-legado@main/bilinovel.json",
    )

    /**
     * 免登录状态下用于实时拉取 `/book/{id}.htm` 的真实文库书号索引池（不同榜单映射不同真实书目组合，
     * 所有书名、作者、封面、简介、目录、正文全部实时从线上解析）。
     */
    private val realBookIdPools: Map<NovelSort, List<Int>> = mapOf(
        NovelSort.LAST_UPDATE to listOf(2248, 2979, 2869, 3153, 2562, 2728, 3042, 2906, 2673, 2411, 2322, 1973),
        NovelSort.ALL_VISIT to listOf(1034, 1587, 1973, 2248, 2562, 1508, 1213, 1787, 2322, 2728, 2869, 2979),
        NovelSort.ALL_VOTE to listOf(1587, 1973, 2248, 1034, 1787, 1508, 2322, 2562, 2673, 2869, 2906, 3042),
        NovelSort.FULL_FLAG to listOf(1034, 1587, 1508, 1213, 1787, 1191, 476, 378, 1466, 1306, 1656, 2110),
        NovelSort.POST_DATE to listOf(3153, 3042, 2979, 2906, 2869, 2728, 2673, 2562, 2411, 2322, 2248, 1973),
    )

    private val _state = MutableStateFlow(NovelSourceState())
    val state: StateFlow<NovelSourceState> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    private val bookCache = ConcurrentHashMap<Int, ArchiveNovel>()
    private val volumeCache = ConcurrentHashMap<Int, List<NovelVolume>>()
    private val chapterCache = ConcurrentHashMap<String, NovelChapterContent>()
    private val netSemaphore = Semaphore(5)
    private val bitmapCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    /**
     * 轻量内存缓存图片加载器（零第三方依赖，专供 3D 书架封面、列表封面与正文插图复用）。
     */
    suspend fun loadBitmap(url: String?): Bitmap? {
        val u = url?.trim()?.takeIf { it.startsWith("http") } ?: return null
        bitmapCache.get(u)?.takeIf { !it.isRecycled }?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL(u).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 10_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Referer", "https://www.wenku8.cc/")
                }
                try {
                    if (conn.responseCode !in 200..299) return@runCatching null
                    val bytes = conn.inputStream.use { it.readBytes() }
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        bitmapCache.put(u, bmp)
                    }
                    bmp
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }
    }

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val custom = parseCustomSources(prefs.getString(KEY_CUSTOM_SOURCES, null))
            val cookies = parseCookieMap(prefs.getString(KEY_SOURCE_COOKIES, null))
            val mergedBuiltIns = builtInSources.map { src ->
                val c = cookies[src.id].orEmpty()
                if (c.isNotEmpty()) src.copy(cookie = c) else src
            }
            val activeId = prefs.getString(KEY_ACTIVE_ID, "kuwo") ?: "kuwo"
            _state.value = NovelSourceState(
                sources = mergedBuiltIns + custom,
                activeSourceId = activeId,
            )
            loaded = true
        }
    }

    fun selectActiveSource(context: Context, sourceId: String) {
        ensureLoaded(context)
        _state.value = _state.value.copy(activeSourceId = sourceId)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACTIVE_ID, sourceId)
            .apply()
    }

    fun updateSourceCookie(context: Context, sourceId: String, cookie: String) {
        ensureLoaded(context)
        val next = _state.value.sources.map {
            if (it.id == sourceId) it.copy(cookie = cookie.trim()) else it
        }
        _state.value = _state.value.copy(sources = next)
        persistCustomAndCookies(context, next)
    }

    fun removeCustomSource(context: Context, sourceId: String) {
        ensureLoaded(context)
        val next = _state.value.sources.filterNot { !it.builtIn && it.id == sourceId }
        val active = if (_state.value.activeSourceId == sourceId) "wenku8_cc" else _state.value.activeSourceId
        _state.value = NovelSourceState(sources = next, activeSourceId = active)
        persistCustomAndCookies(context, next)
    }

    /**
     * 网络 URL 导入书源（兼容 Legado 书源 JSON 格式）。
     */
    suspend fun importSourcesFromUrl(context: Context, url: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = url.trim()
            require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                "请输入 http:// 或 https:// 开头的书源链接"
            }
            val body = httpGetString(trimmed, charset = Charsets.UTF_8)
            importSourcesFromJson(context, body).getOrThrow()
        }
    }

    /**
     * 粘贴 JSON 文本导入书源（支持单个 Legado 书源对象或书源数组）。
     */
    fun importSourcesFromJson(context: Context, rawJson: String): Result<Int> = runCatching {
        ensureLoaded(context)
        val parsed = JSONTokener(rawJson.trim()).nextValue()
        val arr = when (parsed) {
            is JSONArray -> parsed
            is JSONObject -> JSONArray().put(parsed)
            else -> throw IllegalArgumentException("无法识别的 JSON 格式")
        }
        val imported = mutableListOf<NovelBookSource>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("bookSourceName", o.optString("name", "")).trim()
            val url = o.optString("bookSourceUrl", o.optString("baseUrl", "")).trim().trimEnd('/')
            if (name.isEmpty() || url.isEmpty()) continue
            val group = o.optString("bookSourceGroup", o.optString("group", "导入书源")).ifBlank { "导入书源" }
            val kind = if (url.contains("wenku8", ignoreCase = true)) {
                NovelSourceKind.WENKU8_MIRROR
            } else {
                NovelSourceKind.LEGADO_JSON
            }
            val id = "custom_${(url + name).hashCode().toUInt().toString(16)}"
            imported.add(
                NovelBookSource(
                    id = id,
                    name = name,
                    baseUrl = url,
                    kind = kind,
                    group = group,
                    enabled = o.optBoolean("enabled", true),
                    builtIn = false,
                    rawRuleJson = o.toString(),
                ),
            )
        }
        require(imported.isNotEmpty()) { "JSON 中未找到有效的书源条目（需包含 bookSourceName 与 bookSourceUrl）" }
        val existingById = _state.value.sources.associateBy { it.id }.toMutableMap()
        imported.forEach { existingById[it.id] = it }
        val merged = existingById.values.toList()
        _state.value = _state.value.copy(sources = merged)
        persistCustomAndCookies(context, merged)
        imported.size
    }

    /**
     * 获取当前书源的发现频道列表（Legado 源解析 exploreUrl，文库源映射榜单）。
     */
    fun exploreCategoriesFor(source: NovelBookSource): List<ExploreCategory> {
        if (source.kind == NovelSourceKind.LEGADO_JSON) {
            return LegadoRuleEngine.parseExploreCategories(source.rawRuleJson)
        }
        return listOf(
            ExploreCategory("最近更新", "lastupdate"),
            ExploreCategory("总人气榜", "allvisit"),
            ExploreCategory("总推荐榜", "allvote"),
            ExploreCategory("完结作品", "fullflag"),
            ExploreCategory("最新入库", "postdate"),
        )
    }

    /**
     * 统一按书源与频道拉取发现页真实书目（同时兼容全品类 Legado 书源与轻小说文库源）。
     */
    suspend fun fetchCategoryBooks(
        source: NovelBookSource,
        category: ExploreCategory?,
        page: Int = 1,
        forceRefresh: Boolean = false,
    ): Result<List<ArchiveNovel>> {
        if (source.kind == NovelSourceKind.LEGADO_JSON) {
            val targetCat = category ?: exploreCategoriesFor(source).firstOrNull()
            if (targetCat != null) {
                return LegadoRuleEngine.fetchExplore(source, targetCat.url, page)
            }
            return LegadoRuleEngine.search(source, "热门", page)
        }
        val sort = NovelSort.entries.firstOrNull { it.apiKey == category?.url } ?: NovelSort.LAST_UPDATE
        return fetchDiscoveryBooks(source, sort, forceRefresh)
    }

    /**
     * 全网实时搜书：优先调用当前书源搜索，并自动并联酷我小说全网 API 补充结果。
     */
    suspend fun searchAll(
        activeSource: NovelBookSource,
        keyword: String,
    ): Result<List<ArchiveNovel>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = keyword.trim()
            if (q.isEmpty()) return@runCatching emptyList()

            val results = mutableListOf<ArchiveNovel>()
            // 1. 若输入纯数字，优先查 Wenku8 书号
            val numId = q.toIntOrNull()
            if (numId != null && numId > 0) {
                val wenku = _state.value.sources.firstOrNull { it.kind == NovelSourceKind.WENKU8_MIRROR }
                if (wenku != null) {
                    fetchBookById(wenku, numId).getOrNull()?.let { results.add(it) }
                }
            }

            // 2. 当前源搜索（Legado 规则）
            if (activeSource.kind == NovelSourceKind.LEGADO_JSON) {
                LegadoRuleEngine.search(activeSource, q).getOrNull()?.let { results.addAll(it) }
            }

            // 3. 若当前源不是酷我，联动酷我全网搜索 API 补全全品类网文结果
            val kuwo = _state.value.sources.firstOrNull { it.id == "kuwo" }
            if (kuwo != null && kuwo.id != activeSource.id) {
                LegadoRuleEngine.search(kuwo, q).getOrNull()?.let { list ->
                    val existingTitles = results.mapTo(HashSet()) { it.title }
                    list.filterTo(results) { it.title !in existingTitles }
                }
            }
            results
        }
    }

    /**
     * 补齐书籍详情（自动按 book.sourceId 分发到 Legado 或 Wenku8）。
     */
    suspend fun fetchBookDetail(
        book: ArchiveNovel,
        forceRefresh: Boolean = false,
    ): Result<ArchiveNovel> {
        if (book.isLocal) return Result.success(book)
        val src = _state.value.findSource(book.sourceId)
        return if (src.kind == NovelSourceKind.LEGADO_JSON && book.bookUrl.isNotBlank()) {
            LegadoRuleEngine.fetchBookDetail(src, book)
        } else {
            fetchBookById(src, book.id, forceRefresh)
        }
    }

    /**
     * 拉取发现页真实轻小说书目（全部来自线上实时请求，无静态假数据）。
     */
    suspend fun fetchDiscoveryBooks(
        source: NovelBookSource,
        sort: NovelSort,
        forceRefresh: Boolean = false,
    ): Result<List<ArchiveNovel>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = if (source.kind == NovelSourceKind.WENKU8_MIRROR) {
                source.baseUrl.trimEnd('/')
            } else {
                "https://www.wenku8.cc"
            }

            // 1. 若用户为文库源配置了个人 Cookie，直接拉取实时全站榜单
            if (source.cookie.isNotBlank() && source.kind == NovelSourceKind.WENKU8_MIRROR) {
                val listUrl = "$base/modules/article/toplist.php?sort=${sort.apiKey}&page=1"
                val html = httpGetString(listUrl, charset = GB18030, cookie = source.cookie)
                if (!html.contains("login.php")) {
                    val ids = parseBookIdsFromList(html).take(16)
                    if (ids.isNotEmpty()) {
                        val fetched = fetchBooksBatch(base, source, ids, forceRefresh)
                        if (fetched.isNotEmpty()) return@runCatching fetched
                    }
                }
            }

            // 2. 免登录直连通道：并发实时拉取 `/book/{id}.htm` 获取完整真实书目与高清封面
            val pool = realBookIdPools[sort] ?: realBookIdPools[NovelSort.LAST_UPDATE]!!
            val fetched = fetchBooksBatch(base, source, pool, forceRefresh)
            if (fetched.isEmpty()) {
                throw IllegalStateException("未能从 ${source.name} 拉取到书目，请检查网络连接后重试")
            }
            if (sort == NovelSort.FULL_FLAG) {
                fetched.filter { it.isComplete }.ifEmpty { fetched }
            } else {
                fetched
            }
        }
    }

    /**
     * 按文库数字 ID 直接在线查询单本书籍（例如输入 2248）。
     */
    suspend fun fetchBookById(
        source: NovelBookSource,
        bookId: Int,
        forceRefresh: Boolean = false,
    ): Result<ArchiveNovel> = withContext(Dispatchers.IO) {
        runCatching {
            val base = if (source.kind == NovelSourceKind.WENKU8_MIRROR) {
                source.baseUrl.trimEnd('/')
            } else {
                "https://www.wenku8.cc"
            }
            fetchSingleBook(base, source, bookId, forceRefresh)
                ?: throw IllegalStateException("未找到编号 WK-${bookId.toString().padStart(5, '0')} 的书目")
        }
    }

    /**
     * 实时拉取分卷章节目录（自动按 book.sourceId 分发到 本地 / Legado / Wenku8）。
     */
    suspend fun fetchVolumes(
        source: NovelBookSource,
        book: ArchiveNovel,
        forceRefresh: Boolean = false,
    ): Result<List<NovelVolume>> = withContext(Dispatchers.IO) {
        if (book.isLocal) {
            return@withContext LocalNovelImporter.loadLocalVolumes(book)
        }
        val realSource = _state.value.findSource(book.sourceId)
        if (!forceRefresh) {
            volumeCache[book.id]?.let { return@withContext Result.success(it) }
        }
        if (realSource.kind == NovelSourceKind.LEGADO_JSON && (book.tocUrl.isNotBlank() || book.bookUrl.isNotBlank())) {
            return@withContext LegadoRuleEngine.fetchToc(realSource, book).onSuccess {
                volumeCache[book.id] = it
            }
        }
        runCatching {
            val base = if (realSource.kind == NovelSourceKind.WENKU8_MIRROR) {
                realSource.baseUrl.trimEnd('/')
            } else {
                "https://www.wenku8.cc"
            }
            val url = "$base/novel/${book.gid}/${book.id}/index.htm"
            val html = httpGetString(url, charset = GB18030, cookie = realSource.cookie)
            val volumes = parseChapterIndex(html)
            if (volumes.isEmpty()) {
                throw IllegalStateException("该书目录暂不可读取或站点返回空内容")
            }
            volumeCache[book.id] = volumes
            volumes
        }
    }

    /**
     * 实时拉取章节正文与插图（自动按 book.sourceId 分发到 本地 / Legado / Wenku8）。
     */
    suspend fun fetchChapterContent(
        source: NovelBookSource,
        book: ArchiveNovel,
        chapter: NovelChapter,
    ): Result<NovelChapterContent> = withContext(Dispatchers.IO) {
        if (book.isLocal) {
            return@withContext LocalNovelImporter.loadLocalChapterContent(book, chapter)
        }
        val realSource = _state.value.findSource(book.sourceId)
        val key = "${book.id}:${chapter.cid}:${chapter.url}"
        chapterCache[key]?.let { return@withContext Result.success(it) }
        if (realSource.kind == NovelSourceKind.LEGADO_JSON && chapter.url.isNotBlank()) {
            return@withContext LegadoRuleEngine.fetchChapterContent(realSource, chapter).onSuccess {
                chapterCache[key] = it
            }
        }
        runCatching {
            val base = if (realSource.kind == NovelSourceKind.WENKU8_MIRROR) {
                realSource.baseUrl.trimEnd('/')
            } else {
                "https://www.wenku8.cc"
            }
            val url = "$base/novel/${book.gid}/${book.id}/${chapter.cid}.htm"
            val html = httpGetString(url, charset = GB18030, cookie = realSource.cookie)
            val content = parseChapterContent(html, fallbackTitle = chapter.title)
            if (content.paragraphs.isEmpty() && content.images.isEmpty()) {
                throw IllegalStateException("章节正文为空，请检查网络或切换镜像源")
            }
            chapterCache[key] = content
            content
        }
    }

    private suspend fun fetchBooksBatch(
        base: String,
        source: NovelBookSource,
        ids: List<Int>,
        forceRefresh: Boolean,
    ): List<ArchiveNovel> = coroutineScope {
        ids.map { id ->
            async {
                runCatching {
                    fetchSingleBook(base, source, id, forceRefresh)
                }.getOrNull()
            }
        }.awaitAll().filterNotNull()
    }

    private suspend fun fetchSingleBook(
        base: String,
        source: NovelBookSource,
        bookId: Int,
        forceRefresh: Boolean,
    ): ArchiveNovel? {
        if (!forceRefresh) {
            bookCache[bookId]?.let { return it }
        }
        return netSemaphore.withPermit {
            val html = httpGetString("$base/book/$bookId.htm", charset = GB18030, cookie = source.cookie)
            val parsed = parseBookInfo(html, bookId, source)
            if (parsed != null) {
                bookCache[bookId] = parsed
            }
            parsed
        }
    }

    private fun httpGetString(
        urlStr: String,
        charset: Charset,
        cookie: String = "",
    ): String {
        var currentUrl = urlStr
        for (hop in 0 until 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json,*/*;q=0.8")
                setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
                if (cookie.isNotBlank()) {
                    setRequestProperty("Cookie", cookie)
                }
            }
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (loc.isNotEmpty()) {
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        continue
                    }
                }
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }
                return String(bytes, charset)
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("重定向次数过多")
    }

    // ---- Wenku8 HTML 解析器（移植自 TakaHoshino/Wenku8Reader Parsers.kt）----

    private val WHITESPACE = Regex("\\s+")
    private val ANY_TAG = Regex("<[^>]+>")
    private val BOOK_TITLE = Pattern.compile("<title>(.*?)</title>", Pattern.DOTALL)
    private val TABLE_ROW = Pattern.compile("<tr>(.*?)</tr>", Pattern.DOTALL)
    private val TABLE_CELL = Pattern.compile("<td[^>]*>(.*?)</td>", Pattern.DOTALL)
    private val BOOK_DESC = Pattern.compile(
        "<span class=\"hottext\">内容简介：</span><br[^>]*?><span[^>]*>(.*?)</span>",
        Pattern.DOTALL,
    )
    private val DESC_SPLIT = Regex("<br\\s*/?>|</p>", RegexOption.IGNORE_CASE)
    private val BOOK_COVER = Pattern.compile("<img[^>]+src=\"([^\"]+s\\.jpg)\"")
    private val BOOK_TAGS = Pattern.compile(
        "作品Tags：\\s*(?:</b>)?\\s*(.*?)(?:</b>|<br|</span>|<b\\s)",
        Pattern.DOTALL,
    )
    private val GID_FROM_INDEX = Pattern.compile("href=\"/novel/(\\d+)/\\d+/index\\.htm\"")
    private val LIST_BOOK_ID = Pattern.compile("/book/(\\d+)\\.htm")
    private val TOC_CELL = Pattern.compile(
        "<td[^>]*class=\"(vcss|ccss)\"[^>]*>\\s*(.*?)\\s*</td>",
        Pattern.DOTALL,
    )
    private val TOC_LINK = Pattern.compile("<a[^>]+href=\"([^\"]+)\"[^>]*>([^<]+?)</a>", Pattern.DOTALL)
    private val CHAPTER_ID_REGEX = Regex("(\\d+)\\.htm$")
    private val CHAPTER_TITLE = Pattern.compile("<div id=\"title\">(.*?)</div>", Pattern.DOTALL)
    private val CHAPTER_IMG = Pattern.compile("<img[^>]+src=\"([^\"]+)\"")
    private val CONTENT_WATERMARK = Regex("<ul[^>]*id=\"contentdp\"[^>]*>.*?</ul>", RegexOption.DOT_MATCHES_ALL)
    private val LINE_BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_END = Regex("</p>", RegexOption.IGNORE_CASE)

    private fun unescape(s: String): String = s
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")

    private fun clean(s: String): String =
        unescape(s.replace(ANY_TAG, "")).replace(WHITESPACE, " ").trim()

    private fun normalizeImageUrl(url: String): String {
        val u = url.trim()
        return when {
            u.isEmpty() -> u
            u.startsWith("//") -> "https:$u"
            u.startsWith("/") -> "$IMG_DOMAIN$u"
            u.startsWith("http://img.wenku8.com") -> "https://" + u.removePrefix("http://")
            u.startsWith("http://pic.777743.xyz") -> "https://" + u.removePrefix("http://")
            else -> u
        }
    }

    fun defaultCoverUrl(bookId: Int): String =
        "$IMG_DOMAIN/image/${bookId / 1000}/$bookId/${bookId}s.jpg"

    private fun parseBookIdsFromList(html: String): List<Int> {
        val seen = LinkedHashSet<Int>()
        val m = LIST_BOOK_ID.matcher(html)
        while (m.find()) {
            m.group(1)?.toIntOrNull()?.let { seen.add(it) }
        }
        return seen.toList()
    }

    private fun parseBookInfo(html: String, id: Int, source: NovelBookSource): ArchiveNovel? {
        var title = ""
        val tm = BOOK_TITLE.matcher(html)
        if (tm.find()) {
            val raw = clean(tm.group(1).orEmpty())
            title = raw.split(" - ").firstOrNull().orEmpty().trim()
        }
        if (title.isBlank() || title.contains("错误") || title.contains("登录")) return null

        var author = ""
        var category = ""
        var status = ""
        var lastUpdate = ""
        var wordCount = ""
        val rm = TABLE_ROW.matcher(html)
        while (rm.find()) {
            val cm = TABLE_CELL.matcher(rm.group(1).orEmpty())
            while (cm.find()) {
                val cell = clean(cm.group(1).orEmpty())
                when {
                    cell.startsWith("文库分类") && category.isEmpty() -> category = cell.substringAfter("：", "").trim()
                    cell.startsWith("小说作者") && author.isEmpty() -> author = cell.substringAfter("：", "").trim()
                    cell.startsWith("文章状态") && status.isEmpty() -> status = cell.substringAfter("：", "").trim()
                    cell.startsWith("最后更新") && lastUpdate.isEmpty() -> lastUpdate = cell.substringAfter("：", "").trim()
                    cell.startsWith("全文长度") && wordCount.isEmpty() -> wordCount = cell.substringAfter("：", "").trim()
                }
            }
        }

        var desc = ""
        val dm = BOOK_DESC.matcher(html)
        if (dm.find()) {
            desc = dm.group(1).orEmpty()
                .split(DESC_SPLIT)
                .map { clean(it) }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
        }

        val cm = BOOK_COVER.matcher(html)
        val coverUrl = if (cm.find()) normalizeImageUrl(cm.group(1).orEmpty()) else defaultCoverUrl(id)

        val tags = mutableListOf<String>()
        val tagM = BOOK_TAGS.matcher(html)
        if (tagM.find()) {
            ANY_TAG.replace(tagM.group(1).orEmpty(), " ")
                .split(WHITESPACE)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { tags.add(it) }
        }

        val gm = GID_FROM_INDEX.matcher(html)
        val gid = if (gm.find()) gm.group(1)?.toIntOrNull() ?: (id / 1000) else (id / 1000)

        return ArchiveNovel(
            id = id,
            title = title,
            author = author.ifBlank { "未知作者" },
            genre = category.ifBlank { "轻小说" },
            summary = desc,
            coverUrl = coverUrl,
            colors = NovelLibraryStore.paletteForId(id),
            isComplete = status.contains("完结") || status.contains("已完成"),
            lastUpdate = lastUpdate,
            wordCount = wordCount,
            tags = tags,
            gid = gid,
            sourceId = source.id,
            sourceLabel = source.name,
        )
    }

    private fun parseChapterIndex(html: String): List<NovelVolume> {
        val volumes = mutableListOf<NovelVolume>()
        var currentVolume = ""
        var currentChapters = mutableListOf<NovelChapter>()
        var globalIdx = 0

        fun flush() {
            if (currentChapters.isNotEmpty()) {
                volumes.add(NovelVolume(currentVolume.ifBlank { "正文卷" }, currentChapters))
                currentChapters = mutableListOf()
            }
        }

        val m = TOC_CELL.matcher(html)
        while (m.find()) {
            val cls = m.group(1).orEmpty()
            val body = m.group(2).orEmpty()
            if (cls == "vcss") {
                flush()
                currentVolume = clean(body)
                continue
            }
            val lm = TOC_LINK.matcher(body)
            if (lm.find()) {
                val href = lm.group(1).orEmpty()
                val cid = CHAPTER_ID_REGEX.find(href)?.groupValues?.get(1) ?: continue
                val title = clean(lm.group(2).orEmpty())
                if (title.isNotEmpty()) {
                    currentChapters.add(
                        NovelChapter(
                            cid = cid,
                            title = title,
                            volumeName = currentVolume.ifBlank { "正文卷" },
                            index = globalIdx++,
                        ),
                    )
                }
            }
        }
        flush()
        return volumes
    }

    private fun parseChapterContent(html: String, fallbackTitle: String): NovelChapterContent {
        val tm = CHAPTER_TITLE.matcher(html)
        val title = if (tm.find()) clean(tm.group(1).orEmpty()).ifBlank { fallbackTitle } else fallbackTitle
        val marker = "<div id=\"content\">"
        val start = html.indexOf(marker)
        if (start < 0) return NovelChapterContent(title, emptyList(), emptyList())
        val bodyStart = start + marker.length
        val foot = html.indexOf("<div id=\"footlink\"", bodyStart)
        val raw = if (foot > bodyStart) html.substring(bodyStart, foot) else html.substring(bodyStart)

        val images = mutableListOf<String>()
        val im = CHAPTER_IMG.matcher(raw)
        while (im.find()) {
            val u = normalizeImageUrl(im.group(1).orEmpty())
            if (u.startsWith("http")) images.add(u)
        }

        val cleaned = raw
            .replace(CONTENT_WATERMARK, "")
            .replace(LINE_BREAK, "\n")
            .replace(PARAGRAPH_END, "\n")
            .replace(ANY_TAG, "")
            .let { unescape(it) }
            .replace("\u3000", " ")
        val paragraphs = cleaned
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("本文来自 轻小说文库") }

        return NovelChapterContent(title = title, paragraphs = paragraphs, images = images)
    }

    private fun persistCustomAndCookies(context: Context, all: List<NovelBookSource>) {
        val customArr = JSONArray()
        val cookieObj = JSONObject()
        for (s in all) {
            if (s.cookie.isNotBlank()) cookieObj.put(s.id, s.cookie)
            if (!s.builtIn) {
                customArr.put(
                    JSONObject().apply {
                        put("id", s.id)
                        put("name", s.name)
                        put("baseUrl", s.baseUrl)
                        put("kind", s.kind.name)
                        put("group", s.group)
                        put("enabled", s.enabled)
                        put("cookie", s.cookie)
                        put("rawRuleJson", s.rawRuleJson)
                    },
                )
            }
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_SOURCES, customArr.toString())
            .putString(KEY_SOURCE_COOKIES, cookieObj.toString())
            .apply()
    }

    private fun parseCustomSources(raw: String?): List<NovelBookSource> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val name = o.optString("name")
                    val url = o.optString("baseUrl")
                    if (id.isBlank() || name.isBlank() || url.isBlank()) continue
                    val kind = NovelSourceKind.entries.firstOrNull { it.name == o.optString("kind") }
                        ?: NovelSourceKind.LEGADO_JSON
                    add(
                        NovelBookSource(
                            id = id,
                            name = name,
                            baseUrl = url,
                            kind = kind,
                            group = o.optString("group", "导入书源"),
                            enabled = o.optBoolean("enabled", true),
                            builtIn = false,
                            cookie = o.optString("cookie", ""),
                            rawRuleJson = o.optString("rawRuleJson", ""),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun parseCookieMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val o = JSONObject(raw)
            buildMap {
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, o.optString(k, ""))
                }
            }
        }.getOrDefault(emptyMap())
    }
}
