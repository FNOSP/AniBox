package com.anibox.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvPlayerTitleFormatterTest {

    @Test
    fun formatsSeasonEpisodeWithDetailedTitle() {
        val subtitle = TvPlayerTitleFormatter.formatTopSubtitle(
            seriesTitle = "和没有信徒的女神大人一起攻略异世界",
            seasonNumber = 1,
            episodeNumber = 10,
            rawEpisodeTitle = "高月诚人，奉命前往王都",
        )
        assertEquals("第 1 季 第 10 集  高月诚人，奉命前往王都", subtitle)
    }

    @Test
    fun stripsRedundantEpisodePrefixFromEpisodeTitle() {
        val subtitle = TvPlayerTitleFormatter.formatTopSubtitle(
            seriesTitle = "学生会也有洞!",
            seasonNumber = 2,
            episodeNumber = 4,
            rawEpisodeTitle = "第4集 文化祭准备",
        )
        assertEquals("第 2 季 第 4 集  文化祭准备", subtitle)
    }

    @Test
    fun omitsPlaceholderEpisodeTitleWhenNoDetailTitleExists() {
        val subtitle = TvPlayerTitleFormatter.formatTopSubtitle(
            seriesTitle = "乱世千金倪亚",
            seasonNumber = 1,
            episodeNumber = 12,
            rawEpisodeTitle = "第 12 集",
        )
        assertEquals("第 1 季 第 12 集", subtitle)
    }

    @Test
    fun handlesPersonalVideoWithoutZeroSeasonPrefix() {
        val subtitle = TvPlayerTitleFormatter.formatTopSubtitle(
            seriesTitle = "个人视频",
            seasonNumber = 0,
            episodeNumber = 3,
            rawEpisodeTitle = "家庭聚会剪辑",
            isPersonalVideo = true,
        )
        assertEquals("第 3 集  家庭聚会剪辑", subtitle)
    }

    @Test
    fun extractsSeasonAndEpisodeNumbersFromOnlineLabels() {
        assertEquals(2, TvPlayerTitleFormatter.extractSeasonNumber("鬼灭之刃 第2季"))
        assertEquals(14, TvPlayerTitleFormatter.extractEpisodeNumber("第014集 决战"))
        assertEquals(7, TvPlayerTitleFormatter.extractEpisodeNumber("S01E07"))
        assertNull(TvPlayerTitleFormatter.extractEpisodeNumber("HD高清正片"))
    }
}
