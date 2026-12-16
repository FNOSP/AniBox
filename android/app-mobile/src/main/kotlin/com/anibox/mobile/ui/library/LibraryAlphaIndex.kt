package com.anibox.mobile.ui.library

import android.icu.text.Transliterator
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors
import java.nio.charset.Charset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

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
 * 无边框悬浮字母快速索引条（带跟手 Spring 波浪放大偏移 + 左侧跟随水滴气泡 + 轻触觉反馈）。
 */
@Composable
fun LibraryAlphaRail(
    selectedLetter: String?, // null 表示全部
    availableLetters: Set<String>,
    onSelectLetter: (String?) -> Unit,
    onDraggingLetterChange: (String?) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val keys = LibraryAlphaIndexer.INDEX_KEYS
    var railHeightPx by remember { mutableIntStateOf(1) }
    var dragging by remember { mutableStateOf(false) }
    var dragIndexFloat by remember { mutableFloatStateOf(-10f) }
    var dragLetter by remember { mutableStateOf<String?>(null) }
    var dragYPx by remember { mutableFloatStateOf(0f) }

    val smoothBubbleY by animateFloatAsState(
        targetValue = dragYPx,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 620f,
        ),
        label = "alphaBubbleY",
    )

    fun updatePointer(yPx: Float, isTap: Boolean = false) {
        val h = railHeightPx.coerceAtLeast(1).toFloat()
        val clampedY = yPx.coerceIn(0f, h)
        val exactIdx = (clampedY / h) * keys.size - 0.5f
        val idx = exactIdx.roundToInt().coerceIn(0, keys.lastIndex)
        val key = keys[idx]
        dragIndexFloat = exactIdx.coerceIn(0f, keys.lastIndex.toFloat())
        dragYPx = clampedY
        if (dragLetter != key) {
            dragLetter = key
            onDraggingLetterChange(key)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            val target = if (key == "全") null else key
            if (isTap && target == selectedLetter && key != "全") {
                onSelectLetter(null)
            } else {
                onSelectLetter(target)
            }
        }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.CenterEnd,
    ) {
        // 无边框跟随气泡：位于手指左侧，随手指 Y 轴平滑移动，轻微 Spring 回弹
        val bubbleHalfPx = with(density) { 26.dp.toPx() }
        val bubbleOffsetXPx = with(density) { (-56).dp.roundToPx() }
        AnimatedVisibility(
            visible = dragging && dragLetter != null,
            enter = fadeIn(tween(140)) + scaleIn(
                initialScale = 0.72f,
                animationSpec = spring(dampingRatio = 0.68f, stiffness = 540f),
            ),
            exit = fadeOut(tween(150)) + scaleOut(
                targetScale = 0.78f,
                animationSpec = tween(150),
            ),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset {
                    IntOffset(
                        x = bubbleOffsetXPx,
                        y = (smoothBubbleY - bubbleHalfPx)
                            .coerceIn(0f, (railHeightPx - bubbleHalfPx * 2).coerceAtLeast(0f))
                            .roundToInt(),
                    )
                },
        ) {
            dragLetter?.let { letter ->
                LibraryAlphaBubble(letter = letter)
            }
        }

        // 无边框、无底板悬浮字母列
        Column(
            modifier = Modifier
                .width(26.dp)
                .padding(vertical = 4.dp)
                .onSizeChanged { railHeightPx = it.height }
                .pointerInput(keys, selectedLetter) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        dragging = true
                        updatePointer(down.position.y, isTap = true)
                        var moved = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                break
                            }
                            if (abs(change.position.y - down.position.y) > 4f) {
                                moved = true
                            }
                            change.consume()
                            if (moved) {
                                updatePointer(change.position.y, isTap = false)
                            }
                        }
                        dragging = false
                        dragIndexFloat = -10f
                        dragLetter = null
                        onDraggingLetterChange(null)
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            keys.forEachIndexed { index, key ->
                val isAll = key == "全"
                val active = if (isAll) selectedLetter == null else selectedLetter == key
                val hasData = isAll || key in availableLetters

                // 余弦波浪物理曲线：手指附近 3 个字母阶梯放大并向左平滑弹出
                val dist = if (dragging) abs(index - dragIndexFloat) else 99f
                val wave = if (dist < 3.2f) ((cos(dist / 3.2f * PI) + 1.0) * 0.5).toFloat() else 0f
                val targetScale = 1f + 0.52f * wave
                val targetShiftDp = -14f * wave

                val animScale by animateFloatAsState(
                    targetValue = targetScale,
                    animationSpec = spring(
                        dampingRatio = 0.66f,
                        stiffness = 560f,
                    ),
                    label = "alphaScale_$key",
                )
                val animShiftPx by animateFloatAsState(
                    targetValue = with(density) { targetShiftDp.dp.toPx() },
                    animationSpec = spring(
                        dampingRatio = 0.66f,
                        stiffness = 560f,
                    ),
                    label = "alphaShift_$key",
                )
                val bgColor by animateColorAsState(
                    targetValue = if (active) palette.primary else Color.Transparent,
                    animationSpec = tween(160),
                    label = "alphaBg_$key",
                )
                val fgColor by animateColorAsState(
                    targetValue = when {
                        active -> palette.primaryOn
                        dragging && wave > 0.55f -> palette.primary
                        hasData -> palette.text1
                        else -> palette.text3.copy(alpha = 0.36f)
                    },
                    animationSpec = tween(140),
                    label = "alphaFg_$key",
                )

                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer {
                            scaleX = animScale
                            scaleY = animScale
                            translationX = animShiftPx
                        }
                        .clip(CircleShape)
                        .background(bgColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = key,
                        fontSize = if (isAll) 9.sp else 9.5.sp,
                        fontWeight = if (active || wave > 0.45f) FontWeight.Bold else FontWeight.Medium,
                        color = fgColor,
                        lineHeight = 10.sp,
                    )
                }
            }
        }
    }
}

/** 无边框水滴形跟随字母气泡（主色柔光实心，零硬边框） */
@Composable
fun LibraryAlphaBubble(
    letter: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val shape = RoundedCornerShape(
        topStart = 26.dp,
        topEnd = 26.dp,
        bottomStart = 26.dp,
        bottomEnd = 6.dp,
    )
    Box(
        modifier = modifier
            .size(52.dp)
            .shadow(
                elevation = 10.dp,
                shape = shape,
                ambientColor = palette.primary.copy(alpha = 0.28f),
                spotColor = palette.primary.copy(alpha = 0.28f),
            )
            .clip(shape)
            .background(palette.primary),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = letter,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = palette.primaryOn,
        )
    }
}
