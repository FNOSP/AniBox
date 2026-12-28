package com.anibox.tv.ui.person

import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.TmdbPersonDetail
import com.anibox.core.model.TmdbPersonWork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TvPersonDomainTest {

    @Test
    fun `partitionWorks matches by tmdbId first then normalized title and originalTitle`() {
        val libItems = listOf(
            FnMediaItem(guid = "g-id", title = "完全不同的本地命名", type = "TV", tmdbId = 9901),
            FnMediaItem(guid = "g-title", title = "葬送的芙莉莲 第一季", type = "TV", tmdbId = 0),
            FnMediaItem(guid = "g-orig", title = "Frieren: Beyond Journey's End", type = "TV", tmdbId = 0),
            FnMediaItem(guid = "g-ep", title = "单集不应参与匹配", type = "Episode", tmdbId = 8888),
        )
        val works = listOf(
            TmdbPersonWork(tmdbId = 9901, mediaType = "tv", title = "异世界番剧", voteCount = 500),
            TmdbPersonWork(tmdbId = 2001, mediaType = "tv", title = "葬送的芙莉莲", voteCount = 400),
            TmdbPersonWork(tmdbId = 2002, mediaType = "movie", title = "某剧场版", originalTitle = "Frieren Beyond Journey's End", voteCount = 300),
            TmdbPersonWork(tmdbId = 8888, mediaType = "movie", title = "未入库电影", voteCount = 200),
        )

        val index = TvPersonDomain.buildLibraryIndex(libItems)
        val (inLib, notInLib) = TvPersonDomain.partitionWorks(works, index)

        assertEquals(3, inLib.size)
        assertEquals(listOf("g-id", "g-title", "g-orig"), inLib.map { it.libraryItem?.guid })
        assertTrue(inLib.all { it.owned })

        assertEquals(1, notInLib.size)
        assertEquals(8888, notInLib.first().work.tmdbId)
        assertFalse(notInLib.first().owned)
    }

    @Test
    fun `formatLifespan handles living and deceased dates accurately`() {
        val fixedToday = LocalDate.of(2026, 12, 28)
        assertEquals("1995-03-14（31 岁）", TvPersonDomain.formatLifespan("1995-03-14", "", fixedToday))
        assertEquals("1995-12-30（30 岁）", TvPersonDomain.formatLifespan("1995-12-30", "", fixedToday))
        assertEquals("1950-05-01 - 2020-04-30（享年 69 岁）", TvPersonDomain.formatLifespan("1950-05-01", "2020-04-30", fixedToday))
    }

    @Test
    fun `pickHeroBackdrop prefers first work backdrop and falls back to avatar`() {
        val withBackdrop = TmdbPersonDetail(
            tmdbId = 1,
            name = "测试声优",
            profileUrl = "https://img/avatar.jpg",
            works = listOf(
                TmdbPersonWork(tmdbId = 10, mediaType = "tv", title = "A", backdropUrl = null),
                TmdbPersonWork(tmdbId = 11, mediaType = "movie", title = "B", backdropUrl = "https://img/bd.jpg"),
            ),
        )
        val picked1 = TvPersonDomain.pickHeroBackdrop(withBackdrop, null)
        assertEquals("https://img/bd.jpg", picked1.url)
        assertFalse(picked1.isAvatarFallback)

        val withoutBackdrop = withBackdrop.copy(works = emptyList())
        val picked2 = TvPersonDomain.pickHeroBackdrop(withoutBackdrop, "https://img/fallback.jpg")
        assertEquals("https://img/avatar.jpg", picked2.url)
        assertTrue(picked2.isAvatarFallback)
    }

    @Test
    fun `toDiscoverSeedItem preserves tmdbId and mediaType for detail enrichment`() {
        val work = TmdbPersonWork(
            tmdbId = 12345,
            mediaType = "movie",
            title = "剧场版测试",
            posterUrl = "https://img/p.jpg",
            backdropUrl = "https://img/b.jpg",
            year = "2025",
            voteAverage = 8.4,
            character = "主角 (voice)",
        )
        val seed = TvPersonDomain.toDiscoverSeedItem(work)
        assertEquals("discover-tmdb-movie-12345", seed.guid)
        assertEquals("Movie", seed.type)
        assertEquals(12345, seed.tmdbId)
        assertNotNull(seed.backdropPath)
        assertEquals("主角", TvPersonDomain.cleanRoleLabel(work))
    }
}
