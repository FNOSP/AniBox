package com.anibox.core.danmaku

import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.DanmakuMode
import java.util.Locale
import kotlin.math.max

/**
 * 将弹幕列表转换为 libass 可直接渲染的 ASS 脚本。
 * 一期方案：零额外渲染层，与 libmpv Anime4K 画面、进度拖动、倍速播放天然同步。
 */
object DanmakuAssConverter {
    private const val PLAY_RES_X = 1920
    private const val PLAY_RES_Y = 1080
    private const val DEFAULT_FONT_SIZE = 44
    private const val SCROLL_DURATION_SEC = 8.0
    private const val FIXED_DURATION_SEC = 4.0
    private const val TRACK_HEIGHT = 54
    private const val MAX_SCROLL_TRACKS = 14

    fun convert(
        items: List<DanmakuItem>,
        opacityAlpha: Int = 0x26,
        fontName: String = "sans-serif",
    ): String {
        val clampedAlpha = opacityAlpha.coerceIn(0, 255)
        val alphaHex = String.format(Locale.US, "%02X", clampedAlpha)
        val sorted = items.sortedBy { it.timeSec }

        val sb = StringBuilder(sorted.size * 96 + 512)
        sb.appendLine("[Script Info]")
        sb.appendLine("ScriptType: v4.00+")
        sb.appendLine("PlayResX: $PLAY_RES_X")
        sb.appendLine("PlayResY: $PLAY_RES_Y")
        sb.appendLine("WrapStyle: 2")
        sb.appendLine("ScaledBorderAndShadow: yes")
        sb.appendLine()
        sb.appendLine("[V4+ Styles]")
        sb.appendLine("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding")
        sb.appendLine("Style: Danmaku,$fontName,$DEFAULT_FONT_SIZE,&H${alphaHex}FFFFFF,&H${alphaHex}FFFFFF,&H${alphaHex}000000,&H00000000,0,0,0,0,100,100,0,0,1,2.6,0,7,0,0,0,1")
        sb.appendLine()
        sb.appendLine("[Events]")
        sb.appendLine("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text")

        val trackEndTime = DoubleArray(MAX_SCROLL_TRACKS) { -100.0 }
        for (item in sorted) {
            val cleanText = escapeAssText(item.text)
            if (cleanText.isEmpty()) continue

            val start = max(0.0, item.timeSec)
            val colorBgr = rgbToAssBgr(item.colorRgb)
            when (item.mode) {
                DanmakuMode.SCROLL -> {
                    val track = pickTrack(trackEndTime, start)
                    val end = start + SCROLL_DURATION_SEC
                    val estWidth = cleanText.length * DEFAULT_FONT_SIZE * 0.65
                    val y = 24 + track * TRACK_HEIGHT
                    trackEndTime[track] = start + (estWidth / (PLAY_RES_X + estWidth)) * SCROLL_DURATION_SEC + 0.35
                    val endX = (-estWidth).toInt()
                    sb.appendLine(
                        "Dialogue: 0,${formatTime(start)},${formatTime(end)},Danmaku,,0,0,0,," +
                            "{\\move($PLAY_RES_X,$y,$endX,$y)\\c&H$colorBgr&}$cleanText"
                    )
                }

                DanmakuMode.TOP -> {
                    val end = start + FIXED_DURATION_SEC
                    sb.appendLine(
                        "Dialogue: 1,${formatTime(start)},${formatTime(end)},Danmaku,,0,0,0,," +
                            "{\\an8\\pos(${PLAY_RES_X / 2},40)\\c&H$colorBgr&}$cleanText"
                    )
                }

                DanmakuMode.BOTTOM -> {
                    val end = start + FIXED_DURATION_SEC
                    sb.appendLine(
                        "Dialogue: 1,${formatTime(start)},${formatTime(end)},Danmaku,,0,0,0,," +
                            "{\\an2\\pos(${PLAY_RES_X / 2},${PLAY_RES_Y - 56})\\c&H$colorBgr&}$cleanText"
                    )
                }
            }
        }
        return sb.toString()
    }

    private fun pickTrack(trackEndTime: DoubleArray, start: Double): Int {
        for (i in trackEndTime.indices) {
            if (start >= trackEndTime[i]) return i
        }
        return trackEndTime.indices.minBy { trackEndTime[it] }
    }

    private fun rgbToAssBgr(rgb: Int): String {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return String.format(Locale.US, "%02X%02X%02X", b, g, r)
    }

    private fun escapeAssText(text: String): String =
        text.trim()
            .replace("\r", "")
            .replace("\n", " ")
            .replace("{", "(")
            .replace("}", ")")

    private fun formatTime(sec: Double): String {
        val totalCentis = (max(0.0, sec) * 100).toLong()
        val cs = totalCentis % 100
        val totalSec = totalCentis / 100
        val s = totalSec % 60
        val m = (totalSec / 60) % 60
        val h = totalSec / 3600
        return String.format(Locale.US, "%d:%02d:%02d.%02d", h, m, s, cs)
    }
}
