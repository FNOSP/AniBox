package com.anibox.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvDuanjuProtocolParserTest {

    @Test
    fun buildsProxyCoverAndStreamUrlsCorrectly() {
        val base = "192.168.31.170:22350/"
        val code = "ABK1_test+token"
        val rel = TvDuanjuProtocolParser.buildImgProxyUrl(base, code, "/api/v1/duanju/img?url=abc")
        assertTrue(rel.startsWith("http://192.168.31.170:22350/api/v1/duanju/img?url=abc&token="))

        val shortRel = TvDuanjuProtocolParser.buildImgProxyUrl(base, code, "/img?url=xyz")
        assertTrue(shortRel.startsWith("http://192.168.31.170:22350/api/v1/duanju/img?url=xyz&token="))

        val ext = TvDuanjuProtocolParser.buildImgProxyUrl(base, code, "https://cdn.example.com/a.jpg")
        assertTrue(ext.startsWith("http://192.168.31.170:22350/api/v1/duanju/img?url="))
        assertTrue(ext.contains("cdn.example.com"))

        // 已经是本机代理地址时不再二次包裹
        val alreadyProxied = TvDuanjuProtocolParser.buildImgProxyUrl(base, code, ext)
        assertEquals(ext, alreadyProxied)

        val stream = TvDuanjuProtocolParser.buildStreamUrl(base, code, "74123456")
        assertTrue(stream.startsWith("http://192.168.31.170:22350/api/v1/duanju/stream?vid=74123456&quality=best&token="))
    }

    @Test
    fun buildsHongguoDanmakuUrlAndParsesStatusStates() {
        assertEquals(
            "https://hongguoduanju.com/player/1001/2002?id=hongguo:v1:1001:2002:95",
            TvDuanjuProtocolParser.buildDanmakuDirectUrl("1001", "2002", 95_000),
        )
        assertEquals(
            "https://hongguoduanju.com/player/1001/2002",
            TvDuanjuProtocolParser.buildDanmakuDirectUrl("1001", "2002", 0),
        )
        assertEquals("", TvDuanjuProtocolParser.buildDanmakuDirectUrl("abc", "2002", 60))

        val ready = TvDuanjuProtocolParser.parseStatus(
            """{"data":{"enabled":true,"running":true,"version":"1.4.2"}}""",
        )
        assertEquals(TvDuanjuAccessState.READY, ready.state)
        assertEquals("1.4.2", ready.version)

        val disabled = TvDuanjuProtocolParser.parseStatus(
            """{"data":{"enabled":false,"running":false}}""",
        )
        assertEquals(TvDuanjuAccessState.DISABLED, disabled.state)
    }

    @Test
    fun parsesPageDetailAndDefaultFilterFallbackRows() {
        val pageJson = """
            {
              "has_more": true,
              "next_offset": 36,
              "results": [
                {
                  "series_id": "889900",
                  "title": "逆袭归来",
                  "cover": "/img?url=cover1",
                  "category": "都市/逆袭",
                  "episode_count": 80,
                  "score": "9.1"
                }
              ]
            }
        """.trimIndent()
        val page = TvDuanjuProtocolParser.parsePageResult("http://192.168.1.2:22350", "ABK1_demo", pageJson)
        assertEquals(1, page.items.size)
        assertTrue(page.hasMore)
        assertEquals(36, page.nextOffset)
        val item = page.items.first()
        assertEquals("889900", item.seriesId)
        assertEquals(listOf("都市", "逆袭"), item.tags)

        val detailJson = """
            {
              "meta": {
                "series_id": "889900",
                "intro": "精彩爽剧"
              },
              "episodes": [
                {"index": 1, "vid": "101", "title": "第1集", "duration": 90},
                {"index": 2, "vid": "102", "title": "高能反转", "duration": 105}
              ]
            }
        """.trimIndent()
        val detail = TvDuanjuProtocolParser.parseDetailResult("http://192.168.1.2:22350", "ABK1_demo", item, detailJson)
        assertEquals("精彩爽剧", detail.drama.intro)
        assertEquals(2, detail.episodes.size)
        assertEquals("第 1 集", detail.episodes[0].title)
        assertEquals("高能反转", detail.episodes[1].title)

        val fallbackFilters = TvDuanjuProtocolParser.parseFilterRows(null)
        assertNotNull(fallbackFilters.firstOrNull { it.key == "days" })
        assertNotNull(fallbackFilters.firstOrNull { it.key == "sort" })
        assertFalse(fallbackFilters.isEmpty())
    }
}
