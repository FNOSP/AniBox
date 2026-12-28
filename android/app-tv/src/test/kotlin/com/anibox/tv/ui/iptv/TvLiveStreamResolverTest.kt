package com.anibox.tv.ui.iptv

import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.data.TvIptvSourceLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvLiveStreamResolverTest {

    @Test
    fun detectsAndRewritesMissingIptvPrefixForYspCastMasterPlaylist() {
        val relayUrl = "http://192.168.31.170:22350/iptv/relay/ysp-cctv1.m3u8"
        assertTrue(TvLiveStreamResolver.needsYspRelayProbe(relayUrl))
        assertFalse(TvLiveStreamResolver.needsYspRelayProbe("http://192.168.31.170:22350/iptv/608807420"))

        val masterBody = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=15000000
            /ysp-cast/cast/ysp-cctv1.m3u8
        """.trimIndent()

        val targets = TvLiveStreamResolver.extractYspCastTargets(relayUrl, masterBody)
        assertNotNull(targets)
        assertEquals("http://192.168.31.170:22350/iptv/ysp-cast/cast/ysp-cctv1.m3u8", targets!!.first)
        assertEquals("http://192.168.31.170:22350/iptv/ysp-cast/main/ysp-cctv1.m3u8", targets.second)

        // 兼容带网关前缀 /app/anibox/iptv/relay/ 的地址
        val gwUrl = "https://nas.example.com/app/anibox/iptv/relay/ysp-cctv5.m3u8"
        val gwTargets = TvLiveStreamResolver.extractYspCastTargets(gwUrl, masterBody.replace("ysp-cctv1", "ysp-cctv5"))
        assertNotNull(gwTargets)
        assertEquals("https://nas.example.com/app/anibox/iptv/ysp-cast/cast/ysp-cctv5.m3u8", gwTargets!!.first)
        assertEquals("https://nas.example.com/app/anibox/iptv/ysp-cast/main/ysp-cctv5.m3u8", gwTargets.second)

        // 已经是实际分片媒体清单时原样返回 null
        val mediaBody = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:5.960,
            https://live-dtocnc-cdn.ysp.cctv.cn/seg1.ts
        """.trimIndent()
        assertNull(TvLiveStreamResolver.extractYspCastTargets(relayUrl, mediaBody))
    }

    @Test
    fun aggregatesSameNameFallbackLinesAcrossGroupsWithoutDuplicates() {
        val yspCctv1 = TvIptvChannel(
            id = "央视频|cctv1综合",
            name = "CCTV1综合",
            group = "央视频",
            sources = listOf(TvIptvSourceLine("http://nas/iptv/relay/ysp-cctv1.m3u8", "线路 1")),
        )
        val miguCctv1 = TvIptvChannel(
            id = "央视|cctv1综合",
            name = "CCTV-1 综合",
            group = "央视",
            sources = listOf(
                TvIptvSourceLine("http://nas/iptv/608807420", "线路 1"),
                TvIptvSourceLine("http://nas/iptv/relay/ysp-cctv1.m3u8", "线路 2"),
            ),
        )
        val other = TvIptvChannel(
            id = "央视|cctv2财经",
            name = "CCTV2财经",
            group = "央视",
            sources = listOf(TvIptvSourceLine("http://nas/iptv/608807421", "线路 1")),
        )

        val merged = TvLiveStreamResolver.buildEffectiveLines(yspCctv1, listOf(yspCctv1, miguCctv1, other))
        assertEquals(2, merged.size)
        assertEquals("http://nas/iptv/relay/ysp-cctv1.m3u8", merged[0].url)
        assertEquals("http://nas/iptv/608807420", merged[1].url)
        assertEquals("备用(央视)", merged[1].label)
    }
}
