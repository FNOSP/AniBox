package com.anibox.mobile.ui.novel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * 1:1 复刻 Wenku8_Flutter `reader_sheet_motion.dart` + `reader_turn_motion.dart`：
 * 支持全部 6 种翻页动效（段落接续 / 纸页翻动 / 覆盖 / 平移 / 渐隐 / 无动画），
 * 纸页翻动完整还原贝塞尔弯折折痕 `bend = min(24dp, w*0.045)*sin(pi*t)` 与折痕阴影。
 */
@Composable
fun ReaderPageTurnHost(
    pageIndex: Int,
    direction: Int, // +1 下一页, -1 上一页
    effect: ReaderPageEffect,
    speed: ReaderPageSpeed,
    paperColor: Color,
    modifier: Modifier = Modifier,
    pageContent: @Composable (index: Int, staggerProgress: Float, isOutgoing: Boolean) -> Unit,
) {
    var displayedIndex by remember { mutableIntStateOf(pageIndex) }
    var previousIndex by remember { mutableStateOf<Int?>(null) }
    var activeDir by remember { mutableIntStateOf(direction) }
    val progress = remember { Animatable(1f) }

    LaunchedEffect(pageIndex, effect, speed) {
        if (pageIndex == displayedIndex) return@LaunchedEffect
        val dur = speed.durationFor(effect)
        if (effect == ReaderPageEffect.NONE || dur <= 0) {
            previousIndex = null
            displayedIndex = pageIndex
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        previousIndex = displayedIndex
        displayedIndex = pageIndex
        activeDir = if (direction == 0) 1 else direction
        progress.snapTo(0f)
        val easing = when (effect) {
            ReaderPageEffect.STAGGERED -> NovelMotion.EaseInOutSine
            ReaderPageEffect.PAPER -> NovelMotion.Ease
            else -> NovelMotion.Ease
        }
        progress.animateTo(1f, tween(durationMillis = dur, easing = easing))
        previousIndex = null
    }

    val t = progress.value.coerceIn(0f, 1f)
    val prev = previousIndex
    val sign = if (activeDir < 0) -1f else 1f
    val isDark = paperColor.luminance() < 0.15f

    Box(modifier = modifier.fillMaxSize().background(paperColor)) {
        if (prev == null || t >= 0.999f) {
            pageContent(displayedIndex, 1f, false)
        } else {
            when (effect) {
                ReaderPageEffect.NONE -> {
                    pageContent(displayedIndex, 1f, false)
                }

                ReaderPageEffect.FADE -> {
                    // 底层旧页 + 顶层带纸底新页渐显（对齐 reader_sheet_motion.dart:132-149）
                    Box(Modifier.fillMaxSize()) {
                        pageContent(prev, 1f, true)
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = t }
                            .background(paperColor),
                    ) {
                        pageContent(displayedIndex, 1f, false)
                    }
                }

                ReaderPageEffect.SLIDE -> {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { translationX = -sign * size.width * t },
                    ) {
                        pageContent(prev, 1f, true)
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { translationX = sign * size.width * (1f - t) }
                            .background(paperColor),
                    ) {
                        pageContent(displayedIndex, 1f, false)
                    }
                }

                ReaderPageEffect.COVER -> {
                    // 翻下一页：旧页向左滑出覆盖露出新页；翻上一页：新页从左滑入覆盖旧页
                    if (sign > 0f) {
                        Box(Modifier.fillMaxSize()) {
                            pageContent(displayedIndex, 1f, false)
                        }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { translationX = -size.width * t }
                                .background(paperColor)
                                .drawWithContent {
                                    drawContent()
                                    val edgeW = min(24f, size.width * 0.06f) * sin(t * PI).toFloat()
                                    if (edgeW > 0.5f) {
                                        drawRect(
                                            brush = Brush.horizontalGradient(
                                                colors = listOf(
                                                    Color.Black.copy(alpha = if (isDark) 0.45f else 0.18f),
                                                    Color.Transparent,
                                                ),
                                                startX = size.width,
                                                endX = size.width + edgeW,
                                            ),
                                            topLeft = Offset(size.width, 0f),
                                            size = Size(edgeW, size.height),
                                        )
                                    }
                                },
                        ) {
                            pageContent(prev, 1f, true)
                        }
                    } else {
                        Box(Modifier.fillMaxSize()) {
                            pageContent(prev, 1f, true)
                        }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { translationX = -size.width * (1f - t) }
                                .background(paperColor),
                        ) {
                            pageContent(displayedIndex, 1f, false)
                        }
                    }
                }

                ReaderPageEffect.PAPER -> {
                    // 1:1 复刻 reader_sheet_motion.dart:44-80 & 160-198 贝塞尔弯折折痕 + 折痕渐变阴影
                    Box(Modifier.fillMaxSize()) {
                        pageContent(displayedIndex, 1f, false)
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .drawWithContent {
                                val env = sin(t * PI).toFloat()
                                val edge = size.width * (if (sign > 0f) 1f - t else t)
                                val bend = sign * min(24.dp.toPx(), size.width * 0.045f) * env
                                val fold = sign * min(28.dp.toPx(), size.width * 0.065f) * env
                                val clipLeft = sign > 0f
                                val path = Path().apply {
                                    moveTo(if (clipLeft) 0f else size.width, 0f)
                                    lineTo(edge, 0f)
                                    cubicTo(
                                        edge + bend, size.height * 0.25f,
                                        edge + bend, size.height * 0.75f,
                                        edge, size.height,
                                    )
                                    lineTo(if (clipLeft) 0f else size.width, size.height)
                                    close()
                                }
                                clipPath(path) {
                                    drawRect(paperColor)
                                    this@drawWithContent.drawContent()
                                }
                                val spread = min(26.dp.toPx(), size.width * 0.07f) * env
                                val shadowLeft = edge + min(0f, fold) - spread
                                val shadowWidth = kotlin.math.abs(fold) + spread * 2f
                                if (shadowWidth > 1f) {
                                    val shadowAlpha = if (isDark) 0.42f else 0.16f
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            colors = listOf(
                                                Color.Transparent,
                                                Color.Black.copy(alpha = shadowAlpha),
                                                Color.Transparent,
                                            ),
                                            startX = shadowLeft,
                                            endX = shadowLeft + shadowWidth,
                                        ),
                                        topLeft = Offset(shadowLeft, 0f),
                                        size = Size(shadowWidth, size.height),
                                    )
                                }
                            },
                    ) {
                        pageContent(prev, 1f, true)
                    }
                }

                ReaderPageEffect.STAGGERED -> {
                    // 1:1 复刻 reader_turn_motion.dart:33-92：旧页段落先退，新页段落按序错峰滑入
                    Box(Modifier.fillMaxSize()) {
                        pageContent(prev, t, true)
                    }
                    Box(Modifier.fillMaxSize()) {
                        pageContent(displayedIndex, t, false)
                    }
                }
            }
        }
    }
}

/**
 * 1:1 复刻 `reader_turn_motion.dart:33-92` 的段落接续（relay）单段进度与水平位移。
 */
fun staggeredParagraphShiftFraction(
    index: Int,
    count: Int,
    progress: Float,
    outgoing: Boolean,
    direction: Int,
): Float {
    if (progress >= 0.999f && !outgoing) return 0f
    val rank = if (count < 2) 0f else index.toFloat() / (count - 1).toFloat()
    val start = 0.02f + 0.18f * rank.coerceIn(0f, 1f)
    val local = ((progress - start) / 0.80f).coerceIn(0f, 1f)
    val eased = NovelMotion.EaseInOutSine.transform(local)
    val dist = if (outgoing) -eased else (1f - eased)
    val sign = if (direction < 0) -1f else 1f
    return sign * dist
}
