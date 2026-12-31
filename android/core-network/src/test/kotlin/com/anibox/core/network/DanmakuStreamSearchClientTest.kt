package com.anibox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DanmakuStreamSearchClientTest {

    @Before
    fun setUp() {
        DanmakuStreamSearchClient.resetForTest()
    }

    @Test
    fun `buildMatchFileName formats standard SxxExx file name`() {
        assertEquals(
            "葬送的芙莉莲 S01E01.mkv",
            DanmakuStreamSearchClient.buildMatchFileName("葬送的芙莉莲", 1, 1),
        )
        assertEquals(
            "鬼灭之刃 S02E12.mkv",
            DanmakuStreamSearchClient.buildMatchFileName(" 鬼灭之刃 ", 2, 12),
        )
    }

    @Test
    fun `scoreStreamMatch gives high confidence to exact title and penalizes short drama and wrong season`() {
        val exactBili = StreamMatchHit(
            episodeId = 15956,
            animeId = 5030852,
            animeTitle = "葬送的芙莉莲(2023)【日番】from bilibili",
            episodeTitle = "【bilibili1】 第1话 冒险的结束",
            type = "日番",
            typeDescription = "日番",
            source = "bilibili",
        )
        val exactTencentS1 = StreamMatchHit(
            episodeId = 16012,
            animeId = 5147930,
            animeTitle = "葬送的芙莉莲 第1季（日语版）(2023)【2D动漫】from tencent",
            episodeTitle = "【qq】 葬送的芙莉莲 第1季[日语版] 第1话",
            type = "2D动漫",
            typeDescription = "2D动漫",
            source = "tencent",
        )
        val wrongSeasonS2 = StreamMatchHit(
            episodeId = 20001,
            animeId = 5275,
            animeTitle = "葬送的芙莉莲 第二季(2026)【日漫】from lanerc",
            episodeTitle = "【lanerc】 第1集",
            type = "日漫",
            typeDescription = "日漫",
            source = "lanerc",
        )
        val shortDrama = StreamMatchHit(
            episodeId = 30001,
            animeId = 7642517,
            animeTitle = "穿越葬送的芙莉莲(2026)【短剧】from hongguo",
            episodeTitle = "【hongguo】 第1集",
            type = "短剧",
            typeDescription = "短剧",
            source = "hongguo",
        )

        val biliScore = DanmakuStreamSearchClient.scoreStreamMatch(exactBili, "葬送的芙莉莲", 1, 1)
        val qqScore = DanmakuStreamSearchClient.scoreStreamMatch(exactTencentS1, "葬送的芙莉莲", 1, 1)
        val s2Score = DanmakuStreamSearchClient.scoreStreamMatch(wrongSeasonS2, "葬送的芙莉莲", 1, 1)
        val hgScore = DanmakuStreamSearchClient.scoreStreamMatch(shortDrama, "葬送的芙莉莲", 1, 1)

        assertTrue("Exact Bilibili match should trigger early stop (got $biliScore)", biliScore >= DanmakuStreamSearchClient.HIGH_CONFIDENCE_SCORE)
        assertTrue("Exact Tencent S1 match should trigger early stop (got $qqScore)", qqScore >= DanmakuStreamSearchClient.HIGH_CONFIDENCE_SCORE)
        assertTrue("Season 2 must not trigger early stop when querying S1 (got $s2Score)", s2Score < DanmakuStreamSearchClient.HIGH_CONFIDENCE_SCORE)
        assertTrue("Short drama must be heavily penalized for regular anime (got $hgScore)", hgScore < DanmakuStreamSearchClient.MIN_ACCEPTABLE_SCORE)
    }

    @Test
    fun `scoreStreamMatch prefers main series over subtitle spinoff arc`() {
        val spinoff = StreamMatchHit(
            episodeId = 17889,
            animeId = 1001,
            animeTitle = "鬼灭之刃 柱训练篇(2024)【动漫】from bilibili",
            episodeTitle = "【bilibili1】 第1话 为了消灭鬼舞辻无惨",
            type = "动漫",
            typeDescription = "动漫",
            source = "bilibili",
        )
        val mainSeries = StreamMatchHit(
            episodeId = 17801,
            animeId = 1002,
            animeTitle = "鬼灭之刃(2019)【动漫】from bilibili",
            episodeTitle = "【bilibili1】 第1话 残酷",
            type = "动漫",
            typeDescription = "动漫",
            source = "bilibili",
        )
        val spinoffScore = DanmakuStreamSearchClient.scoreStreamMatch(spinoff, "鬼灭之刃", 1, 1)
        val mainScore = DanmakuStreamSearchClient.scoreStreamMatch(mainSeries, "鬼灭之刃", 1, 1)

        assertTrue("Spinoff arc ($spinoffScore) must stay below early-stop threshold", spinoffScore < DanmakuStreamSearchClient.HIGH_CONFIDENCE_SCORE)
        assertTrue("Main series ($mainScore) must beat spinoff ($spinoffScore) and trigger early stop", mainScore >= DanmakuStreamSearchClient.HIGH_CONFIDENCE_SCORE && mainScore > spinoffScore)
    }

    @Test
    fun `parseMatchEventPayload sorts highest scored hit first`() {
        val payload = """
            {
              "source": "bilibili",
              "status": "hit",
              "matches": [
                {
                  "episodeId": 17889,
                  "animeId": 1001,
                  "animeTitle": "鬼灭之刃 柱训练篇(2024)【动漫】from bilibili",
                  "episodeTitle": "【bilibili1】 第1话",
                  "type": "动漫",
                  "typeDescription": "动漫",
                  "source": "bilibili"
                },
                {
                  "episodeId": 17801,
                  "animeId": 1002,
                  "animeTitle": "鬼灭之刃(2019)【动漫】from bilibili",
                  "episodeTitle": "【bilibili1】 第1话 残酷",
                  "type": "动漫",
                  "typeDescription": "动漫",
                  "source": "bilibili"
                }
              ]
            }
        """.trimIndent()
        val hits = DanmakuStreamSearchClient.parseMatchEventPayload(payload, "鬼灭之刃", 1, 1)
        assertEquals(2, hits.size)
        assertEquals(17801L, hits.first().episodeId)
    }

    @Test
    fun `parseSearchBatchPayload maps SSE animes with episodeCount for lazy expansion`() {
        val payload = """
            {
              "source": "bilibili",
              "label": "哔哩哔哩",
              "status": "hit",
              "animes": [
                {
                  "animeId": 5030852,
                  "animeTitle": "葬送的芙莉莲(2023)【动漫】from bilibili",
                  "typeDescription": "动漫",
                  "episodeCount": 28
                }
              ]
            }
        """.trimIndent()
        val list = DanmakuStreamSearchClient.parseSearchBatchPayload(
            dataJson = payload,
            sourceBaseUrl = "http://192.168.31.170:22350/danmu-api",
            sourceToken = "",
            sourceName = "NAS弹幕",
        )
        assertEquals(1, list.size)
        assertEquals(5030852L, list[0].animeId)
        assertEquals(28, list[0].episodeCount)
        assertTrue(list[0].episodes.isEmpty())
        assertTrue(list[0].sourceName.contains("哔哩哔哩"))
    }

    @Test
    fun `unsupported host cache expires after ttl`() {
        var now = 10_000L
        DanmakuStreamSearchClient.clockMs = { now }
        val url = "http://example.local:8080/danmu/"
        assertFalse(DanmakuStreamSearchClient.isMarkedUnsupported(url))
        DanmakuStreamSearchClient.markUnsupported(url)
        assertTrue(DanmakuStreamSearchClient.isMarkedUnsupported("http://example.local:8080/danmu"))
        now += 10 * 60_000L
        assertFalse(DanmakuStreamSearchClient.isMarkedUnsupported(url))
    }
}
