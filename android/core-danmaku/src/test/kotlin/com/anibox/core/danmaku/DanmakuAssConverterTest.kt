package com.anibox.core.danmaku

import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.DanmakuMode
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuAssConverterTest {
    @Test
    fun convertsScrollTopAndBottomDanmaku() {
        val ass = DanmakuAssConverter.convert(
            listOf(
                DanmakuItem(timeSec = 1.5, text = "前排打卡", colorRgb = 0xFF3366, mode = DanmakuMode.SCROLL),
                DanmakuItem(timeSec = 2.0, text = "顶部{去花括号}", colorRgb = 0x00FF00, mode = DanmakuMode.TOP),
                DanmakuItem(timeSec = 3.0, text = "底部提示", colorRgb = 0xFFFFFF, mode = DanmakuMode.BOTTOM),
            )
        )
        assertTrue(ass.contains("[Script Info]"))
        assertTrue(ass.contains("[Events]"))
        assertTrue(ass.contains("前排打卡"))
        assertTrue(ass.contains("顶部(去花括号)"))
        assertTrue(ass.contains("\\c&H6633FF&"))
        assertTrue(ass.contains("\\an8\\pos(960,40)"))
        assertTrue(ass.contains("\\an2\\pos(960,1024)"))
    }
}
