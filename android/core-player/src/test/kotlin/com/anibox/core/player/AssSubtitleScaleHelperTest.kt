package com.anibox.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssSubtitleScaleHelperTest {

    private val bilingualAssHeader = """
        [Script Info]
        ScriptType: v4.00+
        PlayResX: 1920
        PlayResY: 1080

        [V4+ Styles]
        Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
        ; 双语对白样式
        Style: TextCN,Source Han Sans CN,58,&H00FFFFFF,&H000000FF,&H00000000,&H64000000,0,0,0,0,100,100,0,0,1,2,1,2,20,20,52,1
        Style: TextJP,Source Han Sans JP,38,&H00FFFFFF,&H000000FF,&H00000000,&H64000000,0,0,0,0,100,100,0,0,1,1.5,1,2,20,20,10,1
        Style: ED Lyrics,Source Han Sans JP,40,&H00FFFFFF,&H000000FF,&H00000000,&H64000000,0,0,0,0,100,100,0,0,1,1,0,8,0,0,18,1

        [Events]
        Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
        Dialogue: 0,0:00:01.00,0:00:05.00,TextCN,,0,0,0,,你好世界
    """.trimIndent()

    @Test
    fun `scales each style margins proportionally at 130 percent for bilingual ASS`() {
        val overrides = AssSubtitleScaleHelper.buildStyleOverrides(bilingualAssHeader, 1.3f)
        assertEquals(
            "TextCN.MarginL=26,TextCN.MarginR=26,TextCN.MarginV=68," +
                "TextJP.MarginL=26,TextJP.MarginR=26,TextJP.MarginV=13," +
                "ED Lyrics.MarginV=23",
            overrides,
        )
    }

    @Test
    fun `scales down margins proportionally when scale is below 100 percent`() {
        val overrides = AssSubtitleScaleHelper.buildStyleOverrides(bilingualAssHeader, 0.75f)
        assertEquals(
            "TextCN.MarginL=15,TextCN.MarginR=15,TextCN.MarginV=39," +
                "TextJP.MarginL=15,TextJP.MarginR=15,TextJP.MarginV=8," +
                "ED Lyrics.MarginV=14",
            overrides,
        )
    }

    @Test
    fun `returns empty overrides when scale is 100 percent`() {
        assertEquals("", AssSubtitleScaleHelper.buildStyleOverrides(bilingualAssHeader, 1.0f))
        assertEquals("", AssSubtitleScaleHelper.buildStyleOverrides(bilingualAssHeader, 1.002f))
    }

    @Test
    fun `supports legacy V4 SSA styles with different column order`() {
        val ssaHeader = "\uFEFF[Script Info]\r\nScriptType: v4.00\r\n\r\n[V4 Styles]\r\n" +
            "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, TertiaryColour, BackColour, Bold, Italic, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, AlphaLevel, Encoding\r\n" +
            "Style: *Default,Arial,24,16777215,65535,65535,0,-1,0,1,2,0,2,0030,0030,0040,0,1\r\n"

        val overrides = AssSubtitleScaleHelper.buildStyleOverrides(ssaHeader, 1.5f)
        assertEquals("Default.MarginL=45,Default.MarginR=45,Default.MarginV=60", overrides)
    }

    @Test
    fun `deduplicates repeated style names and ignores unsafe names`() {
        val header = """
            [V4+ Styles]
            Format: Name, MarginL, MarginR, MarginV
            Style: 主字幕, 10, 10, 20
            Style: 主字幕, 12, 12, 50
            Style: Bad.Name, 10, 10, 30
            Style: Bad=Name, 10, 10, 30
            Style: ZeroOnly, 0, 0, 0
        """.trimIndent()

        val overrides = AssSubtitleScaleHelper.buildStyleOverrides(header, 2.0f)
        assertEquals("主字幕.MarginL=24,主字幕.MarginR=24,主字幕.MarginV=100", overrides)
    }

    @Test
    fun `returns empty overrides for non ASS content`() {
        val srt = """
            1
            00:00:01,000 --> 00:00:04,000
            Hello SRT
        """.trimIndent()
        assertEquals("", AssSubtitleScaleHelper.buildStyleOverrides(srt, 1.4f))
        assertEquals("", AssSubtitleScaleHelper.buildStyleOverrides("", 1.4f))
        assertEquals("", AssSubtitleScaleHelper.buildStyleOverrides(null, 1.4f))
    }

    @Test
    fun `codec classification separates ASS from plain text and bitmap subtitles`() {
        assertFalse(AssSubtitleScaleHelper.isExplicitlyNonAssCodec("ass"))
        assertFalse(AssSubtitleScaleHelper.isExplicitlyNonAssCodec("SSA"))
        assertFalse(AssSubtitleScaleHelper.isExplicitlyNonAssCodec(""))
        assertFalse(AssSubtitleScaleHelper.isExplicitlyNonAssCodec(null))

        assertTrue(AssSubtitleScaleHelper.isExplicitlyNonAssCodec("subrip"))
        assertTrue(AssSubtitleScaleHelper.isExplicitlyNonAssCodec("webvtt"))
        assertTrue(AssSubtitleScaleHelper.isExplicitlyNonAssCodec("hdmv_pgs_subtitle"))
        assertTrue(AssSubtitleScaleHelper.isExplicitlyNonAssCodec("dvd_subtitle"))
    }
}
