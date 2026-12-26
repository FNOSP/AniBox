package com.anibox.mobile.ui.novel

import android.content.Context
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 轻小说统一数据模型（全部来自真实线上书源或本地导入，无任何硬编码假数据）。
 */
data class ArchiveNovel(
    val id: Int,
    val title: String,
    val author: String = "",
    val genre: String = "",
    val summary: String = "",
    val coverUrl: String? = null,
    val colors: Pair<Color, Color> = Color(0xFF4F78B8) to Color(0xFF2B4675),
    val isComplete: Boolean = false,
    val lastUpdate: String = "",
    val wordCount: String = "",
    val tags: List<String> = emptyList(),
    val gid: Int = id / 1000,
    val sourceId: String = "sudugu",
    val sourceLabel: String = "速读谷",
    val bookUrl: String = "",
    val tocUrl: String = "",
    val isLocal: Boolean = false,
    val localPath: String? = null,
    val chapterCount: Int = 0,
    val progressFraction: Float = 0f,
    val currentChapterIndex: Int = 0,
    val currentChapterTitle: String = "",
    val lastReadAt: Long = 0L,
    val addedAt: Long = 0L,
)

data class NovelChapter(
    val cid: String,
    val title: String,
    val volumeName: String = "",
    val index: Int = 0,
    val url: String = "",
)

data class NovelVolume(
    val name: String,
    val chapters: List<NovelChapter>,
)

data class NovelChapterContent(
    val title: String,
    val paragraphs: List<String>,
    val images: List<String> = emptyList(),
)

enum class NovelSort(val label: String, val apiKey: String) {
    LAST_UPDATE("最近更新", "lastupdate"),
    POST_DATE("最新入库", "postdate"),
    ALL_VISIT("总人气", "allvisit"),
    ALL_VOTE("总推荐", "allvote"),
    MONTH_VISIT("月人气", "monthvisit"),
    MONTH_VOTE("月推荐", "monthvote"),
    WEEK_VISIT("周人气", "weekvisit"),
    WEEK_VOTE("周推荐", "weekvote"),
    DAY_VISIT("日人气", "dayvisit"),
    DAY_VOTE("日推荐", "dayvote"),
    GOOD_NUM("收藏榜", "goodnum"),
    SIZE("字数榜", "size"),
    FULL_FLAG("完结作品", "fullflag"),
}

enum class ShelfSort(val label: String) {
    RECENT_READ("最近阅读"),
    RECENT_ADDED("最近加入"),
    TITLE("书名排序"),
}

enum class ShelfReadingFilter(val label: String) {
    ALL("全部"),
    UNREAD("未读"),
    READING("在读"),
    FINISHED("读完"),
}

enum class BookCollectionViewMode(val label: String, val hasShelf: Boolean, val isGrid: Boolean) {
    SHELF_AND_LIST("立体书架 + 列表", true, false),
    SHELF_AND_GRID("立体书架 + 宫格", true, true),
    LIST_ONLY("仅图书列表", false, false),
    GRID_ONLY("仅图书宫格", false, true),
}

enum class ReaderPaperTheme(
    val label: String,
    val bgColor: Color,
    val textColor: Color,
    val mutedColor: Color,
) {
    SYSTEM("跟随主题", Color.Unspecified, Color.Unspecified, Color.Unspecified),
    PAPER("柔白纸页", Color(0xFFF6F8FC), Color(0xFF1A2233), Color(0xFF5D6B82)),
    SEPIA("暖纸护眼", Color(0xFFF4EFE4), Color(0xFF2B241A), Color(0xFF756A58)),
    GREEN("豆沙护眼", Color(0xFFE6F0E8), Color(0xFF1C2B20), Color(0xFF536B59)),
    NIGHT("深海夜间", Color(0xFF121926), Color(0xFFDCE3F0), Color(0xFF7E8CA6)),
}

data class ReaderPrefs(
    val fontSizeSp: Float = 18f,
    val lineHeightMultiplier: Float = 1.75f,
    val paperTheme: ReaderPaperTheme = ReaderPaperTheme.SYSTEM,
)

data class NovelArchiveState(
    val discoverySort: NovelSort = NovelSort.LAST_UPDATE,
    val discoveryViewMode: BookCollectionViewMode = BookCollectionViewMode.SHELF_AND_LIST,
    val shelfViewMode: BookCollectionViewMode = BookCollectionViewMode.SHELF_AND_LIST,
    val shelfSort: ShelfSort = ShelfSort.RECENT_READ,
    val shelfFilter: ShelfReadingFilter = ShelfReadingFilter.ALL,
    /** 书架默认严格为空，仅存放用户真实收藏或本地导入的书籍 */
    val savedBooks: List<ArchiveNovel> = emptyList(),
    val readerPrefs: ReaderPrefs = ReaderPrefs(),
) {
    val savedIds: Set<Int> get() = savedBooks.mapTo(HashSet()) { it.id }
}

/**
 * 轻小说书架、阅读进度与阅读偏好持久化仓库（零假数据）。
 */
object NovelLibraryStore {
    private const val PREFS_NAME = "anibox_novel_archive_v2"
    private const val KEY_SAVED_BOOKS = "saved_books_json"
    private const val KEY_FONT_SIZE = "reader_font_size"
    private const val KEY_LINE_HEIGHT = "reader_line_height"
    private const val KEY_PAPER_THEME = "reader_paper_theme"

    private val _state = MutableStateFlow(NovelArchiveState())
    val state: StateFlow<NovelArchiveState> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    private val palettePairs = listOf(
        Color(0xFF4F78B8) to Color(0xFF2B4675),
        Color(0xFF5D8A7B) to Color(0xFF34564B),
        Color(0xFF6B5B95) to Color(0xFF3E315E),
        Color(0xFF3C8DAD) to Color(0xFF215A72),
        Color(0xFF4B5C6B) to Color(0xFF28333D),
        Color(0xFFB56E4B) to Color(0xFF7D452D),
        Color(0xFFA84E5A) to Color(0xFF692B34),
    )

    fun paletteForId(id: Int): Pair<Color, Color> {
        val idx = (id and 0x7FFFFFFF) % palettePairs.size
        return palettePairs[idx]
    }

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedJson = prefs.getString(KEY_SAVED_BOOKS, null)
            val books = parseBooksJson(savedJson)
            val fontSize = prefs.getFloat(KEY_FONT_SIZE, 18f).coerceIn(14f, 26f)
            val lineHeight = prefs.getFloat(KEY_LINE_HEIGHT, 1.75f).coerceIn(1.35f, 2.2f)
            val themeName = prefs.getString(KEY_PAPER_THEME, ReaderPaperTheme.SYSTEM.name)
            val theme = ReaderPaperTheme.entries.firstOrNull { it.name == themeName } ?: ReaderPaperTheme.SYSTEM
            _state.value = _state.value.copy(
                savedBooks = books,
                readerPrefs = ReaderPrefs(fontSize, lineHeight, theme),
            )
            loaded = true
        }
    }

    fun update(context: Context, transform: (NovelArchiveState) -> NovelArchiveState) {
        ensureLoaded(context)
        val next = transform(_state.value)
        _state.value = next
        persist(context, next)
    }

    fun isSaved(bookId: Int): Boolean = _state.value.savedBooks.any { it.id == bookId }

    fun toggleSaved(context: Context, book: ArchiveNovel): Boolean {
        ensureLoaded(context)
        val cur = _state.value.savedBooks
        val exists = cur.any { it.id == book.id }
        val next = if (exists) {
            cur.filterNot { it.id == book.id }
        } else {
            listOf(book.copy(addedAt = System.currentTimeMillis())) + cur
        }
        update(context) { it.copy(savedBooks = next) }
        return !exists
    }

    fun upsertSavedBook(context: Context, book: ArchiveNovel) {
        ensureLoaded(context)
        val cur = _state.value.savedBooks
        val idx = cur.indexOfFirst { it.id == book.id }
        val next = if (idx >= 0) {
            cur.toMutableList().apply { this[idx] = book }
        } else {
            listOf(book.copy(addedAt = System.currentTimeMillis())) + cur
        }
        update(context) { it.copy(savedBooks = next) }
    }

    fun updateReadingProgress(
        context: Context,
        book: ArchiveNovel,
        chapterIndex: Int,
        chapterTitle: String,
        totalChapters: Int,
    ) {
        ensureLoaded(context)
        val cur = _state.value.savedBooks
        val idx = cur.indexOfFirst { it.id == book.id }
        if (idx < 0) return
        val fraction = if (totalChapters > 0) {
            ((chapterIndex + 1).toFloat() / totalChapters.toFloat()).coerceIn(0f, 1f)
        } else {
            cur[idx].progressFraction
        }
        val updated = cur[idx].copy(
            chapterCount = totalChapters.coerceAtLeast(cur[idx].chapterCount),
            currentChapterIndex = chapterIndex,
            currentChapterTitle = chapterTitle,
            progressFraction = fraction,
            lastReadAt = System.currentTimeMillis(),
        )
        val next = cur.toMutableList().apply { this[idx] = updated }
        update(context) { it.copy(savedBooks = next) }
    }

    fun updateReaderPrefs(context: Context, transform: (ReaderPrefs) -> ReaderPrefs) {
        update(context) { it.copy(readerPrefs = transform(it.readerPrefs)) }
    }

    private fun persist(context: Context, state: NovelArchiveState) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_SAVED_BOOKS, serializeBooksJson(state.savedBooks))
            .putFloat(KEY_FONT_SIZE, state.readerPrefs.fontSizeSp)
            .putFloat(KEY_LINE_HEIGHT, state.readerPrefs.lineHeightMultiplier)
            .putString(KEY_PAPER_THEME, state.readerPrefs.paperTheme.name)
            .apply()
    }

    private fun serializeBooksJson(books: List<ArchiveNovel>): String {
        val arr = JSONArray()
        for (b in books) {
            val obj = JSONObject()
            obj.put("id", b.id)
            obj.put("title", b.title)
            obj.put("author", b.author)
            obj.put("genre", b.genre)
            obj.put("summary", b.summary)
            obj.put("coverUrl", b.coverUrl ?: "")
            obj.put("isComplete", b.isComplete)
            obj.put("lastUpdate", b.lastUpdate)
            obj.put("wordCount", b.wordCount)
            obj.put("tags", JSONArray(b.tags))
            obj.put("gid", b.gid)
            obj.put("sourceId", b.sourceId)
            obj.put("sourceLabel", b.sourceLabel)
            obj.put("bookUrl", b.bookUrl)
            obj.put("tocUrl", b.tocUrl)
            obj.put("isLocal", b.isLocal)
            obj.put("localPath", b.localPath ?: "")
            obj.put("chapterCount", b.chapterCount)
            obj.put("progressFraction", b.progressFraction.toDouble())
            obj.put("currentChapterIndex", b.currentChapterIndex)
            obj.put("currentChapterTitle", b.currentChapterTitle)
            obj.put("lastReadAt", b.lastReadAt)
            obj.put("addedAt", b.addedAt)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun parseBooksJson(raw: String?): List<ArchiveNovel> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optInt("id", 0)
                    val title = o.optString("title", "").trim()
                    if (id == 0 || title.isEmpty()) continue
                    val tagsArr = o.optJSONArray("tags")
                    val tags = buildList {
                        if (tagsArr != null) {
                            for (t in 0 until tagsArr.length()) {
                                val s = tagsArr.optString(t).trim()
                                if (s.isNotEmpty()) add(s)
                            }
                        }
                    }
                    add(
                        ArchiveNovel(
                            id = id,
                            title = title,
                            author = o.optString("author", ""),
                            genre = o.optString("genre", ""),
                            summary = o.optString("summary", ""),
                            coverUrl = o.optString("coverUrl", "").ifBlank { null },
                            colors = paletteForId(id),
                            isComplete = o.optBoolean("isComplete", false),
                            lastUpdate = o.optString("lastUpdate", ""),
                            wordCount = o.optString("wordCount", ""),
                            tags = tags,
                            gid = o.optInt("gid", id / 1000),
                            sourceId = o.optString("sourceId", "wenku8_cc"),
                            sourceLabel = o.optString("sourceLabel", "轻小说文库"),
                            bookUrl = o.optString("bookUrl", ""),
                            tocUrl = o.optString("tocUrl", ""),
                            isLocal = o.optBoolean("isLocal", false),
                            localPath = o.optString("localPath", "").ifBlank { null },
                            chapterCount = o.optInt("chapterCount", 0),
                            progressFraction = o.optDouble("progressFraction", 0.0).toFloat(),
                            currentChapterIndex = o.optInt("currentChapterIndex", 0),
                            currentChapterTitle = o.optString("currentChapterTitle", ""),
                            lastReadAt = o.optLong("lastReadAt", 0L),
                            addedAt = o.optLong("addedAt", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
