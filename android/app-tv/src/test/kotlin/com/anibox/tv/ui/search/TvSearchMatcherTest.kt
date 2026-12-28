package com.anibox.tv.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvSearchMatcherTest {

    // 纯 JVM 环境下不依赖 Android Build.VERSION，用精确对照表验证核心匹配逻辑与排序规则
    private val testPinyinMap = mapOf(
        '学' to "x", '生' to "s", '会' to "h", '也' to "y", '有' to "y", '洞' to "d",
        '僵' to "j", '尸' to "s", '搜' to "s", '寻' to "x", '中' to "z",
        '和' to "h", '没' to "m", '信' to "x", '徒' to "t", '的' to "d", '女' to "n",
        '神' to "s", '大' to "d", '人' to "r", '一' to "y", '起' to "q", '攻' to "g",
        '略' to "l", '异' to "y", '世' to "s", '界' to "j",
        '转' to "z", '重' to "zc", '骑' to "q", '士' to "s",
        '从' to "c", '零' to "l", '开' to "k", '始' to "s", '活' to "h",
        '我' to "w", '造' to "z", '洛' to "l", '奇' to "qj",
        '冷' to "l", '淡' to "d", '佐' to "z", '藤' to "t", '同' to "t", '只' to "z",
        '对' to "d", '撒' to "s", '娇' to "j",
        '体' to "t", '育' to "y", '广' to "g", '东' to "d", '湖' to "h", '南' to "n",
        '卫' to "w", '视' to "s", '赛' to "s", '事' to "s", '最' to "z", '经' to "j", '典' to "d",
    )

    private val resolver = TvSearchMatcher.CjkInitialResolver { ch -> testPinyinMap[ch].orEmpty() }

    @Test
    fun matchesChineseInitialPrefixAndRejectsSingleLetterMidMatch() {
        // 单字母 X 仅命中首字为 X 的《学生会也有洞!》，绝不乱命中第 4 字为 X 的《僵尸搜寻中》
        val xshScore = TvSearchMatcher.scoreItem("X", "学生会也有洞!", resolver = resolver)
        val jssxzScore = TvSearchMatcher.scoreItem("X", "僵尸搜寻中", resolver = resolver)
        assertTrue(xshScore >= 1000)
        assertEquals(0, jssxzScore)
    }

    @Test
    fun matchesFullAndPrefixChineseInitialsWithExactPriority() {
        val exact = TvSearchMatcher.scoreItem("XSHYYD", "学生会也有洞!", resolver = resolver)
        val prefix = TvSearchMatcher.scoreItem("XSH", "学生会也有洞!", resolver = resolver)
        val midSubstring = TvSearchMatcher.scoreItem("NSDR", "和没有信徒的女神大人一起攻略异世界", resolver = resolver)
        val nonContiguous = TvSearchMatcher.scoreItem("XSD", "学生会也有洞!", resolver = resolver)

        assertTrue(exact > prefix)
        assertTrue(prefix > midSubstring)
        assertTrue(midSubstring > 0)
        // 严禁跳字凑数（X-S-D 跳过了 H-Y-Y）
        assertEquals(0, nonContiguous)
    }

    @Test
    fun supportsPolyphoneChineseInitials() {
        // 重 同时接受 z 和 c 两种常用读音
        assertTrue(TvSearchMatcher.scoreItem("ZSZQS", "转生重骑士", resolver = resolver) >= 1000)
        assertTrue(TvSearchMatcher.scoreItem("ZSCQS", "转生重骑士", resolver = resolver) >= 1000)
    }

    @Test
    fun supportsMixedEnglishAndChineseTitles() {
        // Re:从零开始的异世界生活：既可用 RCLKS 混合首字母，也可用 CLKS 纯汉字首字母，也可用 RE 英文词
        assertTrue(TvSearchMatcher.scoreItem("RCLKS", "Re:从零开始的异世界生活", resolver = resolver) >= 900)
        assertTrue(TvSearchMatcher.scoreItem("CLKS", "Re:从零开始的异世界生活", resolver = resolver) >= 1000)
        assertTrue(TvSearchMatcher.scoreItem("RE", "Re:从零开始的异世界生活", resolver = resolver) >= 1000)
    }

    @Test
    fun matchesEnglishWordsCamelCaseAcronymsAndRejectsShortNoisySubstrings() {
        // 英文单词前缀、驼峰拆词、多词首字母缩写、带空格多词
        assertTrue(TvSearchMatcher.scoreItem("ROCKY", "I Play Rocky", resolver = resolver) >= 900)
        assertTrue(TvSearchMatcher.scoreItem("IPR", "I Play Rocky", resolver = resolver) >= 900)
        assertTrue(TvSearchMatcher.scoreItem("PLAY ROCK", "I Play Rocky", resolver = resolver) >= 900)
        assertTrue(TvSearchMatcher.scoreItem("FANS", "OnlyFans", resolver = resolver) >= 900)
        assertTrue(TvSearchMatcher.scoreItem("OF", "OnlyFans", resolver = resolver) >= 900)
        assertTrue(TvSearchMatcher.scoreItem("HP", "Harry Potter", resolver = resolver) >= 900)
        assertTrue(TvSearchMatcher.scoreItem("HARRYPOT", "Harry Potter", resolver = resolver) >= 1000)
        assertTrue(TvSearchMatcher.scoreItem("POTTER", "Harry Potter", resolver = resolver) >= 900)

        // 防乱匹配：短子串 AN / CK 不得误命中 OnlyFans / I Play Rocky
        assertEquals(0, TvSearchMatcher.scoreItem("AN", "OnlyFans", resolver = resolver))
        assertEquals(0, TvSearchMatcher.scoreItem("CK", "I Play Rocky", resolver = resolver))
    }

    @Test
    fun gatesTmdbQueriesForShortLatinInputs() {
        assertFalse(TvSearchMatcher.shouldQueryTmdb(""))
        assertFalse(TvSearchMatcher.shouldQueryTmdb("X"))
        assertFalse(TvSearchMatcher.shouldQueryTmdb("XS"))
        assertTrue(TvSearchMatcher.shouldQueryTmdb("学"))
        assertTrue(TvSearchMatcher.shouldQueryTmdb("ROCKY"))
    }

    @Test
    fun matchesLiveChannelsByNameMixedPrefixAndDemotesGroupMatch() {
        // 中英数字混排直播台：CCTV5 / CCTV5TY / C5TY / 5 / 广东体育 GDTY / 湖南卫视 HNWS
        assertTrue(TvSearchMatcher.scoreLiveChannel("CCTV5", "CCTV5体育", "体育", resolver) >= 1000)
        assertTrue(TvSearchMatcher.scoreLiveChannel("CCTV5TY", "CCTV5体育", "体育", resolver) >= 1000)
        assertTrue(TvSearchMatcher.scoreLiveChannel("C5TY", "CCTV5体育", "体育", resolver) >= 900)
        assertTrue(TvSearchMatcher.scoreLiveChannel("5", "CCTV5体育", "体育", resolver) >= 900)
        assertTrue(TvSearchMatcher.scoreLiveChannel("GDTY", "广东体育", "体育", resolver) >= 1000)
        assertTrue(TvSearchMatcher.scoreLiveChannel("HNWS", "湖南卫视", "卫视", resolver) >= 1000)

        // 频道名命中分必须严格高于仅分组命中分（TY 同时命中 广东体育 名与 赛事最经典 体育分组）
        val nameHit = TvSearchMatcher.scoreLiveChannel("TY", "广东体育", "体育", resolver)
        val groupHit = TvSearchMatcher.scoreLiveChannel("TY", "赛事最经典", "体育", resolver)
        assertTrue(nameHit > groupHit)
        assertTrue(groupHit > 0)

        // 单字母绝不触发分组宽泛匹配（输入 T 不得把 赛事最经典 仅因分组为「体育」而乱拉出来）
        assertEquals(0, TvSearchMatcher.scoreLiveChannel("T", "赛事最经典", "体育", resolver))

        // 飞牛媒体库直播类型判定：仅 LiveChannel / IPTV 归类为直播电视源，影视类型绝不误判
        assertTrue(TvSearchMatcher.isFnLiveChannelType("LiveChannel"))
        assertTrue(TvSearchMatcher.isFnLiveChannelType("IPTV"))
        assertFalse(TvSearchMatcher.isFnLiveChannelType("Movie"))
        assertFalse(TvSearchMatcher.isFnLiveChannelType("TV"))
        assertFalse(TvSearchMatcher.isFnLiveChannelType("Directory"))
    }
}
