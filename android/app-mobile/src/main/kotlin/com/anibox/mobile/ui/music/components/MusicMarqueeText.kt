package com.anibox.mobile.ui.music.components

import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

/**
 * 音乐播放器专用无限平滑跑马灯文本组件：
 * - 解决 Compose 默认 `basicMarquee()` 仅循环 3 次即停死、缺 `softWrap = false` 与固定宽度约束导致边缘被硬裁断的问题；
 * - 通过 `TextMeasurer` 实时测量实际单行宽度：未溢出时保持锐利居中/左对齐；溢出时启用 `Int.MAX_VALUE` 无限平滑滚动并在左右边缘渲染柔和淡出羽化。
 */
@Composable
fun MusicMarqueeText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontFamily: FontFamily? = null,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign = TextAlign.Start,
    resetKey: Any? = null,
    velocity: Dp = 36.dp,
    spacing: Dp = 40.dp,
    initialDelayMillis: Int = 700,
    repeatDelayMillis: Int = 1400,
    edgeFadeWidth: Dp = 18.dp,
) {
    val textMeasurer = rememberTextMeasurer()
    val measureStyle = remember(fontFamily, fontWeight, fontSize) {
        TextStyle(
            fontFamily = fontFamily,
            fontWeight = fontWeight,
            fontSize = fontSize,
        )
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = when (textAlign) {
            TextAlign.Center -> Alignment.Center
            TextAlign.End -> Alignment.CenterEnd
            else -> Alignment.CenterStart
        },
    ) {
        val availableWidthPx = constraints.maxWidth
        val measuredWidthPx = remember(text, measureStyle) {
            if (text.isEmpty()) 0
            else textMeasurer.measure(
                text = text,
                style = measureStyle,
                maxLines = 1,
                softWrap = false,
            ).size.width
        }
        val overflows = availableWidthPx > 0 && measuredWidthPx > availableWidthPx

        if (overflows) {
            key(resetKey, text) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            val fadePx = edgeFadeWidth.toPx().coerceAtMost(size.width * 0.22f)
                            if (fadePx > 1f && size.width > fadePx * 2f) {
                                val edgeFrac = (fadePx / size.width).coerceIn(0.02f, 0.18f)
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        0.0f to Color.Transparent,
                                        (edgeFrac * 0.45f) to Color.Black,
                                        (1f - edgeFrac) to Color.Black,
                                        1.0f to Color.Transparent,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        },
                ) {
                    Text(
                        text = text,
                        fontFamily = fontFamily,
                        fontWeight = fontWeight,
                        fontSize = fontSize,
                        color = color,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                animationMode = MarqueeAnimationMode.Immediately,
                                repeatDelayMillis = repeatDelayMillis,
                                initialDelayMillis = initialDelayMillis,
                                spacing = MarqueeSpacing(spacing),
                                velocity = velocity,
                            ),
                    )
                }
            }
        } else {
            Text(
                text = text,
                fontFamily = fontFamily,
                fontWeight = fontWeight,
                fontSize = fontSize,
                color = color,
                textAlign = textAlign,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
