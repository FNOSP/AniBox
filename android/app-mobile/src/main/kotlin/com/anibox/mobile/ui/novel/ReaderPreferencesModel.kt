package com.anibox.mobile.ui.novel

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

const val MINIMUM_READER_FONT_SIZE = 10f
const val MAXIMUM_READER_FONT_SIZE = 27f

/** 1:1 复刻 `reader_preferences.dart:9-18` */
enum class ReaderPaper(val label: String) {
    SYSTEM("跟随外观"),
    MILK("奶白"),
    PARCHMENT("羊皮纸"),
    SAGE("浅苔"),
    NIGHT("夜读"),
}

/** 1:1 复刻 `reader_preferences.dart:20-28` */
enum class ReaderMode(val label: String) {
    SCROLL("上下滚动"),
    PAGED("横排翻页"),
    ;
    val paginated: Boolean get() = this != SCROLL
}

/** 1:1 复刻 `reader_preferences.dart:49-56` */
enum class ReaderTapLayout(val label: String) {
    STANDARD("常规"),
    RIGHT_HAND("右手"),
    LEFT_HAND("左手"),
}

/** 1:1 复刻 `reader_preferences.dart:58-76` */
enum class ReaderPageEffect(val label: String, val durationMs: Int) {
    STAGGERED("段落接续", 620),
    NONE("无动画", 0),
    SLIDE("平移", 300),
    COVER("覆盖", 340),
    PAPER("纸页翻动", 440),
    FADE("渐隐", 300),
}

/** 1:1 复刻 `reader_preferences.dart:78-90` */
enum class ReaderPageSpeed(val label: String, val durationScale: Float) {
    RELAXED("舒缓", 1.35f),
    NORMAL("标准", 1.0f),
    QUICK("利落", 0.7f),
    ;
    fun durationFor(effect: ReaderPageEffect): Int =
        (effect.durationMs * durationScale).toInt().coerceAtLeast(0)
}

/** 1:1 复刻 `reader_preferences.dart:92-100` */
enum class ReaderTextWeight(val label: String, val fontWeight: FontWeight) {
    REGULAR("常规", FontWeight.W400),
    MEDIUM("适中", FontWeight.W500),
    BOLD("加粗", FontWeight.W600),
}

/**
 * 1:1 复刻 `reader_preferences.dart:102-225` (`ReaderPreferences`) 全量参数与配色公式。
 */
data class WenkuReaderPreferences(
    val paper: ReaderPaper = ReaderPaper.SYSTEM,
    val fontSizePt: Float = 18f,
    val lineHeight: Float = 1.75f,
    val marginLeft: Float = 26f,
    val marginRight: Float = 26f,
    val marginTop: Float = 8f,
    val marginBottom: Float = 8f,
    val paragraphGap: Float = 12f,
    val paragraphGapOverride: Boolean = false,
    val catalogueReversed: Boolean = false,
    val indent: Boolean = false,
    val justify: Boolean = false,
    val tapPaging: Boolean = true,
    val tapBothSidesNext: Boolean = false,
    val volumePaging: Boolean = false,
    val autoScrollSpeed: Float = 24f,
    val mode: ReaderMode = ReaderMode.SCROLL,
    val tapLayout: ReaderTapLayout = ReaderTapLayout.STANDARD,
    val pageEffect: ReaderPageEffect = ReaderPageEffect.STAGGERED,
    val pageSpeed: ReaderPageSpeed = ReaderPageSpeed.NORMAL,
    val hideSystemStatus: Boolean = false,
    val showStatusInfo: Boolean = true,
    val nightTextBrightness: Float = 0.82f,
    val letterSpacing: Float = 0.1f,
    val textWeight: ReaderTextWeight = ReaderTextWeight.REGULAR,
) {
    fun isDarkPaper(appDark: Boolean): Boolean =
        paper == ReaderPaper.NIGHT || (paper == ReaderPaper.SYSTEM && appDark)

    /** 1:1 对齐 `reader_preferences.dart:183-190` */
    fun background(appDark: Boolean): Color = when (paper) {
        ReaderPaper.SYSTEM -> if (appDark) Color(0xFF141413) else Color(0xFFF7F7F2)
        ReaderPaper.MILK -> Color(0xFFF6F5EF)
        ReaderPaper.PARCHMENT -> Color(0xFFEDE2CA)
        ReaderPaper.SAGE -> Color(0xFFE4EBDD)
        ReaderPaper.NIGHT -> Color(0xFF141413)
    }

    /** 1:1 对齐 `reader_preferences.dart:191-194` */
    fun controlForeground(appDark: Boolean): Color =
        if (isDarkPaper(appDark)) Color(0xFFEBE8E0) else Color(0xFF30352F)

    /** 1:1 对齐 `reader_preferences.dart:197-203`：仅调暗正文墨色，控件保持高对比度 */
    fun foreground(appDark: Boolean): Color =
        if (isDarkPaper(appDark)) {
            lerp(background(appDark), controlForeground(appDark), nightTextBrightness.coerceIn(0.35f, 1f))
        } else {
            controlForeground(appDark)
        }

    fun raisedSurface(appDark: Boolean, amount: Float): Color =
        lerp(background(appDark), controlForeground(appDark), amount)

    fun glassTint(appDark: Boolean): Color {
        val bg = background(appDark)
        return if (isDarkPaper(appDark)) {
            raisedSurface(appDark, 0.12f).copy(alpha = 0.90f)
        } else {
            lerp(bg, Color.White, 0.36f).copy(alpha = 0.92f)
        }
    }
}

data class WenkuReaderBookmark(
    val id: String,
    val bookId: Int,
    val chapterIndex: Int,
    val chapterTitle: String,
    val excerpt: String,
    val createdAtMs: Long,
)

/**
 * 阅读器独立偏好与书签持久化（不污染 App 全局主题）。
 */
object WenkuReaderStore {
    private const val PREFS_NAME = "anibox_wenku_reader_prefs"
    private const val KEY_PREFS = "reader_prefs_json"
    private const val KEY_BOOKMARKS = "reader_bookmarks_json"

    private val _prefs = MutableStateFlow(WenkuReaderPreferences())
    val prefs: StateFlow<WenkuReaderPreferences> = _prefs.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<WenkuReaderBookmark>>(emptyList())
    val bookmarks: StateFlow<List<WenkuReaderBookmark>> = _bookmarks.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            sp.getString(KEY_PREFS, null)?.let { raw ->
                runCatching { decodePrefs(JSONObject(raw)) }.getOrNull()?.let { _prefs.value = it }
            }
            sp.getString(KEY_BOOKMARKS, null)?.let { raw ->
                runCatching { decodeBookmarks(JSONArray(raw)) }.getOrNull()?.let { _bookmarks.value = it }
            }
            loaded = true
        }
    }

    fun updatePrefs(context: Context, transform: (WenkuReaderPreferences) -> WenkuReaderPreferences) {
        ensureLoaded(context)
        val next = transform(_prefs.value)
        _prefs.value = next
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFS, encodePrefs(next).toString())
            .apply()
    }

    fun addBookmark(
        context: Context,
        bookId: Int,
        chapterIndex: Int,
        chapterTitle: String,
        excerpt: String,
    ): WenkuReaderBookmark {
        ensureLoaded(context)
        val mark = WenkuReaderBookmark(
            id = "${bookId}_${chapterIndex}_${System.currentTimeMillis()}",
            bookId = bookId,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            excerpt = excerpt.take(120),
            createdAtMs = System.currentTimeMillis(),
        )
        val next = listOf(mark) + _bookmarks.value.filterNot {
            it.bookId == bookId && it.chapterIndex == chapterIndex && it.excerpt == mark.excerpt
        }
        _bookmarks.value = next
        saveBookmarks(context, next)
        return mark
    }

    fun removeBookmark(context: Context, bookmarkId: String) {
        ensureLoaded(context)
        val next = _bookmarks.value.filterNot { it.id == bookmarkId }
        _bookmarks.value = next
        saveBookmarks(context, next)
    }

    private fun saveBookmarks(context: Context, list: List<WenkuReaderBookmark>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(
                JSONObject().apply {
                    put("id", b.id)
                    put("bookId", b.bookId)
                    put("chapterIndex", b.chapterIndex)
                    put("chapterTitle", b.chapterTitle)
                    put("excerpt", b.excerpt)
                    put("createdAtMs", b.createdAtMs)
                },
            )
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BOOKMARKS, arr.toString())
            .apply()
    }

    private fun encodePrefs(p: WenkuReaderPreferences): JSONObject = JSONObject().apply {
        put("paper", p.paper.name)
        put("fontSizePt", p.fontSizePt.toDouble())
        put("lineHeight", p.lineHeight.toDouble())
        put("marginLeft", p.marginLeft.toDouble())
        put("marginRight", p.marginRight.toDouble())
        put("marginTop", p.marginTop.toDouble())
        put("marginBottom", p.marginBottom.toDouble())
        put("paragraphGap", p.paragraphGap.toDouble())
        put("paragraphGapOverride", p.paragraphGapOverride)
        put("catalogueReversed", p.catalogueReversed)
        put("indent", p.indent)
        put("justify", p.justify)
        put("tapPaging", p.tapPaging)
        put("tapBothSidesNext", p.tapBothSidesNext)
        put("volumePaging", p.volumePaging)
        put("autoScrollSpeed", p.autoScrollSpeed.toDouble())
        put("mode", p.mode.name)
        put("tapLayout", p.tapLayout.name)
        put("pageEffect", p.pageEffect.name)
        put("pageSpeed", p.pageSpeed.name)
        put("hideSystemStatus", p.hideSystemStatus)
        put("showStatusInfo", p.showStatusInfo)
        put("nightTextBrightness", p.nightTextBrightness.toDouble())
        put("letterSpacing", p.letterSpacing.toDouble())
        put("textWeight", p.textWeight.name)
    }

    private fun decodePrefs(o: JSONObject): WenkuReaderPreferences = WenkuReaderPreferences(
        paper = ReaderPaper.entries.firstOrNull { it.name == o.optString("paper") } ?: ReaderPaper.SYSTEM,
        fontSizePt = o.optDouble("fontSizePt", 18.0).toFloat().coerceIn(MINIMUM_READER_FONT_SIZE, MAXIMUM_READER_FONT_SIZE),
        lineHeight = o.optDouble("lineHeight", 1.75).toFloat().coerceIn(1.3f, 2.2f),
        marginLeft = o.optDouble("marginLeft", 26.0).toFloat().coerceIn(0f, 80f),
        marginRight = o.optDouble("marginRight", 26.0).toFloat().coerceIn(0f, 80f),
        marginTop = o.optDouble("marginTop", 8.0).toFloat().coerceIn(0f, 80f),
        marginBottom = o.optDouble("marginBottom", 8.0).toFloat().coerceIn(0f, 80f),
        paragraphGap = o.optDouble("paragraphGap", 12.0).toFloat().coerceIn(0f, 32f),
        paragraphGapOverride = o.optBoolean("paragraphGapOverride", false),
        catalogueReversed = o.optBoolean("catalogueReversed", false),
        indent = o.optBoolean("indent", false),
        justify = o.optBoolean("justify", false),
        tapPaging = o.optBoolean("tapPaging", true),
        tapBothSidesNext = o.optBoolean("tapBothSidesNext", false),
        volumePaging = o.optBoolean("volumePaging", false),
        autoScrollSpeed = o.optDouble("autoScrollSpeed", 24.0).toFloat().coerceIn(8f, 96f),
        mode = ReaderMode.entries.firstOrNull { it.name == o.optString("mode") } ?: ReaderMode.SCROLL,
        tapLayout = ReaderTapLayout.entries.firstOrNull { it.name == o.optString("tapLayout") } ?: ReaderTapLayout.STANDARD,
        pageEffect = ReaderPageEffect.entries.firstOrNull { it.name == o.optString("pageEffect") } ?: ReaderPageEffect.STAGGERED,
        pageSpeed = ReaderPageSpeed.entries.firstOrNull { it.name == o.optString("pageSpeed") } ?: ReaderPageSpeed.NORMAL,
        hideSystemStatus = o.optBoolean("hideSystemStatus", false),
        showStatusInfo = o.optBoolean("showStatusInfo", true),
        nightTextBrightness = o.optDouble("nightTextBrightness", 0.82).toFloat().coerceIn(0.35f, 1f),
        letterSpacing = o.optDouble("letterSpacing", 0.1).toFloat().coerceIn(0f, 3f),
        textWeight = ReaderTextWeight.entries.firstOrNull { it.name == o.optString("textWeight") } ?: ReaderTextWeight.REGULAR,
    )

    private fun decodeBookmarks(arr: JSONArray): List<WenkuReaderBookmark> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(
                WenkuReaderBookmark(
                    id = o.optString("id"),
                    bookId = o.optInt("bookId"),
                    chapterIndex = o.optInt("chapterIndex"),
                    chapterTitle = o.optString("chapterTitle"),
                    excerpt = o.optString("excerpt"),
                    createdAtMs = o.optLong("createdAtMs"),
                ),
            )
        }
    }
}
