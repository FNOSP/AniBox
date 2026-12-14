package com.anibox.mobile.ui.library

import android.icu.text.Transliterator
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import java.nio.charset.Charset

/**
 * 媒体库首字母索引与拼音首字母提取工具：
 * - Android 10+ (API 29+) 使用系统 ICU Transliterator("Han-Latin; Latin-Ascii") 精准转拼音；
 * - API 26-28 自动回退 GB2312 首字母区间表，零第三方依赖。
 */
object LibraryAlphaIndexer {
    val INDEX_KEYS: List<String> = listOf("全", "#") + ('A'..'Z').map { it.toString() }

    private val hanToAscii: Transliterator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { Transliterator.getInstance("Han-Latin; Latin-Ascii") }.getOrNull()
        } else {
            null
        }
    }

    private val gbCharset: Charset? by lazy {
        runCatching { Charset.forName("GB2312") }.getOrNull()
    }

    private val gbkSecPos = intArrayOf(
        1601, 1637, 1833, 2078, 2274, 2302, 2433, 2594, 2787,
        3106, 3212, 3472, 3635, 3722, 3730, 3858, 4027, 4086,
        4390, 4558, 4684, 4925, 5249, 5590,
    )
    private val gbkLetters = charArrayOf(
        'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'J',
        'K', 'L', 'M', 'N', 'O', 'P', 'Q', 'R', 'S',
        'T', 'W', 'X', 'Y', 'Z',
    )

    private val initialCache = HashMap<String, String>(512)
    private val acronymCache = HashMap<String, String>(512)

    /** 返回标题对应的索引键："A".."Z" 或 "#" */
    fun initialOf(title: String): String {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return "#"
        initialCache[trimmed]?.let { return it }

        val firstMeaningful = trimmed.firstOrNull { ch ->
            ch.isLetterOrDigit() || isCjk(ch)
        } ?: return "#"

        val key = when {
            firstMeaningful in 'A'..'Z' -> firstMeaningful.toString()
            firstMeaningful in 'a'..'z' -> firstMeaningful.uppercaseChar().toString()
            firstMeaningful.isDigit() -> "#"
            isCjk(firstMeaningful) -> cjkFirstLetter(firstMeaningful)?.toString() ?: "#"
            else -> "#"
        }
        initialCache[trimmed] = key
        return key
    }

    /** 提取标题中各字的拼音/英文首字母串，便于搜索框直接输入首字母缩写（如 "ds" 命中「大叔喜欢...」） */
    fun acronymOf(title: String): String {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return ""
        acronymCache[trimmed]?.let { return it }
        val sb = StringBuilder()
        for (ch in trimmed) {
            when {
                ch in 'A'..'Z' -> sb.append(ch.lowercaseChar())
                ch in 'a'..'z' -> sb.append(ch)
                ch.isDigit() -> sb.append(ch)
                isCjk(ch) -> cjkFirstLetter(ch)?.let { sb.append(it.lowercaseChar()) }
            }
        }
        val res = sb.toString()
        acronymCache[trimmed] = res
        return res
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF
    }

    private fun cjkFirstLetter(ch: Char): Char? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val latin = runCatching { hanToAscii?.transliterate(ch.toString()) }.getOrNull()
            val c = latin?.firstOrNull { it in 'a'..'z' || it in 'A'..'Z' }
            if (c != null) return c.uppercaseChar()
        }
        val cs = gbCharset ?: return null
        val bytes = ch.toString().toByteArray(cs)
        if (bytes.size < 2) return null
        val b0 = (bytes[0].toInt() and 0xFF) - 160
        val b1 = (bytes[1].toInt() and 0xFF) - 160
        val secPos = b0 * 100 + b1
        if (secPos < 1601 || secPos > 5590) return null
        for (i in 0 until gbkLetters.size) {
            if (secPos >= gbkSecPos[i] && secPos < gbkSecPos[i + 1]) {
                return gbkLetters[i]
            }
        }
        return null
    }
}

/**
 * 右侧悬浮字母快速索引条（支持点击与上下滑动快速切换，带当前高亮指示）。
 */
@Composable
fun LibraryAlphaRail(
    selectedLetter: String?, // null 表示全部
    availableLetters: Set<String>,
    onSelectLetter: (String?) -> Unit,
    onDraggingLetterChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val keys = LibraryAlphaIndexer.INDEX_KEYS
    var railHeightPx by remember { mutableIntStateOf(1) }

    fun pickByY(y: Float) {
        val idx = ((y / railHeightPx.coerceAtLeast(1)) * keys.size)
            .toInt()
            .coerceIn(0, keys.lastIndex)
        val key = keys[idx]
        val target = if (key == "全") null else key
        onDraggingLetterChange(key)
        onSelectLetter(target)
    }

    Column(
        modifier = modifier
            .width(24.dp)
            .clip(RoundedCornerShape(999.dp))
            .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark, strong = true)
            .padding(vertical = 6.dp)
            .onSizeChanged { railHeightPx = it.height }
            .pointerInput(keys) {
                detectVerticalDragGestures(
                    onDragStart = { offset -> pickByY(offset.y) },
                    onDragEnd = { onDraggingLetterChange(null) },
                    onDragCancel = { onDraggingLetterChange(null) },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        pickByY(change.position.y)
                    },
                )
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        keys.forEach { key ->
            val isAll = key == "全"
            val active = if (isAll) selectedLetter == null else selectedLetter == key
            val hasData = isAll || key in availableLetters
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(if (active) palette.primary else Color.Transparent)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        onSelectLetter(if (isAll || active) null else key)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = key,
                    fontSize = if (isAll) 9.sp else 9.5.sp,
                    fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = when {
                        active -> palette.primaryOn
                        hasData -> palette.text0
                        else -> palette.text3.copy(alpha = 0.42f)
                    },
                    lineHeight = 10.sp,
                )
            }
        }
    }
}

/** 拖动字母索引条时中央浮现的大号液态玻璃字母气泡 */
@Composable
fun LibraryAlphaBubble(
    letter: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = modifier
            .size(72.dp)
            .clip(RoundedCornerShape(22.dp))
            .liquidGlassSurface(cornerRadius = 22.dp, isDark = palette.isDark, strong = true),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = letter,
            fontSize = 32.sp,
            fontWeight = FontWeight.ExtraBold,
            color = palette.primary,
        )
    }
}
