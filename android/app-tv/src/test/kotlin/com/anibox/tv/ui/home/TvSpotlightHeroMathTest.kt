package com.anibox.tv.ui.home

import com.anibox.core.model.FnMediaItem
import com.anibox.core.network.TmdbHeroEnrich
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvSpotlightHeroMathTest {
    private fun sampleItem(
        posterPath: String? = "/fn/poster_portrait.jpg",
        backdropPath: String? = "/fn/poster_portrait.jpg",
    ) = FnMediaItem(
        guid = "item-1",
        title = "和没有信徒的女神大人一起攻略异世界",
        type = "TV",
        posterPath = posterPath,
        backdropPath = backdropPath,
    )

    @Test
    fun resolveHeroBackdropPrefersTmdbLandscapeOverFnFallbackPoster() {
        val item = sampleItem()
        val enrich = TmdbHeroEnrich(
            tmdbId = 12345,
            posterUrl = "https://tmdb.690075.xyz/img/t/p/w500/poster.jpg",
            backdropUrl = "https://tmdb.690075.xyz/img/t/p/w1280/backdrop_16x9.jpg",
        )

        assertEquals(
            "https://tmdb.690075.xyz/img/t/p/w1280/backdrop_16x9.jpg",
            resolveHeroBackdropPath(item, enrich, enrichLoaded = true),
        )
    }

    @Test
    fun resolveHeroBackdropSuppressesPortraitPosterBeforeEnrichCompletes() {
        val item = sampleItem(
            posterPath = "/fn/same_portrait.jpg",
            backdropPath = "/fn/same_portrait.jpg",
        )

        // 等待 TMDB 富化期间绝不把竖版封面拉伸铺满横屏
        assertNull(resolveHeroBackdropPath(item, enrich = null, enrichLoaded = false))
        // 富化确认无横图后才允许最终兜底
        assertEquals("/fn/same_portrait.jpg", resolveHeroBackdropPath(item, enrich = null, enrichLoaded = true))
    }

    @Test
    fun resolveHeroBackdropUsesDistinctFnLandscapeImmediately() {
        val item = sampleItem(
            posterPath = "/fn/poster.jpg",
            backdropPath = "/fn/true_backdrop.jpg",
        )

        assertEquals("/fn/true_backdrop.jpg", resolveHeroBackdropPath(item, enrich = null, enrichLoaded = false))
    }

    @Test
    fun autoCycleRunsInBothFullscreenAndDockedWhenVisible() {
        assertFalse(shouldPauseHeroAutoCycle(itemCount = 8, autoPlayActive = true))
    }

    @Test
    fun autoCyclePausesOnlyWhenInactiveOrSingleItem() {
        assertTrue(shouldPauseHeroAutoCycle(itemCount = 8, autoPlayActive = false))
        assertTrue(shouldPauseHeroAutoCycle(itemCount = 1, autoPlayActive = true))
        assertTrue(shouldPauseHeroAutoCycle(itemCount = 0, autoPlayActive = true))
    }

    @Test
    fun heroStageVisibilityTracksScrollOffsetAcrossPullDownAndReturn() {
        // 顶部完全可见（全屏态或停泊态）
        assertTrue(isHeroStageSufficientlyVisible(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0, heroItemHeightPx = 720))
        assertTrue(isHeroStageSufficientlyVisible(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 200, heroItemHeightPx = 720))
        // 下拉超过 45% 露出下方媒体库/片库区 → 视为不可见并暂停
        assertFalse(isHeroStageSufficientlyVisible(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 400, heroItemHeightPx = 720))
        // 完全滚入下方片库区 → 不可见
        assertFalse(isHeroStageSufficientlyVisible(firstVisibleItemIndex = 2, firstVisibleItemScrollOffset = 0, heroItemHeightPx = 720))
    }

    @Test
    fun remainingCycleMsCalculatesExactResumeDuration() {
        assertEquals(7000, computeHeroRemainingCycleMs(0f, 7000L))
        assertEquals(3500, computeHeroRemainingCycleMs(0.5f, 7000L))
        assertEquals(16, computeHeroRemainingCycleMs(1f, 7000L))
        assertEquals(7000, computeHeroRemainingCycleMs(-0.3f, 7000L))
    }
}
