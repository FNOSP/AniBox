package com.anibox.tv.data

import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TvPlaybackSyncBusTest {

    @Test
    fun `resolvePreferredMediaGuidForTarget never leaks episode 1 mediaGuid to episode 11`() {
        // 剧集详情页流信息属于第 1 集，点击第 11 集时绝不能透传第 1 集的 mediaGuid
        assertNull(
            resolvePreferredMediaGuidForTarget(
                targetGuid = "ep-11",
                streamOwnerGuid = "ep-1",
                selectedMediaGuid = "media-ep1-4k",
                availableVersionCount = 2,
            ),
        )
        // 单版本媒体无需强制覆盖 preferredMediaGuid
        assertNull(
            resolvePreferredMediaGuidForTarget(
                targetGuid = "ep-1",
                streamOwnerGuid = "ep-1",
                selectedMediaGuid = "media-ep1",
                availableVersionCount = 1,
            ),
        )
        // 同条目且确有多个可选版本时，透传所选版本 mediaGuid
        assertEquals(
            "media-movie-4k",
            resolvePreferredMediaGuidForTarget(
                targetGuid = "movie-1",
                streamOwnerGuid = "movie-1",
                selectedMediaGuid = "media-movie-4k",
                availableVersionCount = 2,
            ),
        )
    }

    @Test
    fun `bus local progress immediately syncs episode 11 to detail rail and resume target`() {
        val bus = TvPlaybackSyncBus()
        val episodes = (1..12).map { n ->
            FnEpisode(
                guid = "ep-$n",
                title = "第 $n 集",
                seasonNumber = 1,
                episodeNumber = n,
                watchedSec = if (n == 1) 420.0 else 0.0,
                durationSec = 1440.0,
                watched = false,
            )
        }

        bus.recordLocalProgress(
            itemGuid = "ep-11",
            seriesTitle = "示例番剧",
            seasonNumber = 1,
            episodeNumber = 11,
            episodeTitle = "决战前夜",
            positionSec = 510.0,
            durationSec = 1440.0,
            nowMs = 1_000L,
        )

        val overrides = bus.progressOverrides.value
        val updatedEpisodes = applyOverridesToEpisodes(episodes, overrides)
        val ep11 = updatedEpisodes.first { it.guid == "ep-11" }
        assertEquals(510.0, ep11.watchedSec, 0.01)
        assertFalse(ep11.watched)

        // 即使第 1 集以前看过 420s，退出第 11 集后详情页续播主按钮仍应优先命中刚播放的第 11 集
        val resume = resolveDetailResumeEpisode(updatedEpisodes, overrides)
        assertEquals("ep-11", resume?.guid)

        // 当第 11 集看到 >= 95% 视为已看完后，自动推进至第 12 集
        bus.recordLocalProgress(
            itemGuid = "ep-11",
            seriesTitle = "示例番剧",
            seasonNumber = 1,
            episodeNumber = 11,
            episodeTitle = "决战前夜",
            positionSec = 1400.0,
            durationSec = 1440.0,
            nowMs = 2_000L,
        )
        val afterFinish = resolveDetailResumeEpisode(episodes, bus.progressOverrides.value)
        assertEquals("ep-12", afterFinish?.guid)
    }

    @Test
    fun `applyOverridesToContinueWatching updates same series from ep 1 to ep 11 and moves to front`() {
        val bus = TvPlaybackSyncBus()
        val initialContinue = listOf(
            FnMediaItem(
                guid = "movie-other",
                title = "沙丘",
                type = "Movie",
                watchedSec = 600.0,
                durationSec = 9000.0,
            ),
            FnMediaItem(
                guid = "ep-1",
                title = "示例番剧",
                type = "Episode",
                seasonNumber = 1,
                episodeNumber = 1,
                episodeTitle = "初遇",
                watchedSec = 300.0,
                durationSec = 1440.0,
            ),
        )

        bus.recordLocalProgress(
            itemGuid = "ep-11",
            seriesTitle = "示例番剧",
            seasonNumber = 1,
            episodeNumber = 11,
            episodeTitle = "决战前夜",
            positionSec = 720.0,
            durationSec = 1440.0,
            nowMs = 3_000L,
        )

        val merged = applyOverridesToContinueWatching(initialContinue, bus.progressOverrides.value)
        assertEquals(2, merged.size)
        assertEquals("ep-11", merged.first().guid)
        assertEquals(11, merged.first().episodeNumber)
        assertEquals("决战前夜", merged.first().episodeTitle)
        assertEquals(720.0, merged.first().watchedSec, 0.01)
    }

    @Test
    fun `source guardrails protect modal Dialog isolation, library non-deadlock, and appScope progress report`() {
        val tvMainRoot = resolveTvMainRoot()

        val librarySrc = File(tvMainRoot, "ui/library/TvLibraryScreen.kt")
            .readLines()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        assertFalse(
            "TvLibraryScreen 禁止在未挂载的 LazyVerticalGrid 上调用 gridState.scrollToItem 引发死锁",
            librarySrc.contains("gridState.scrollToItem("),
        )

        val crashModalSrc = File(tvMainRoot, "ui/diagnostics/TvCrashRecoveryModal.kt").readText()
        assertTrue(
            "TvCrashRecoveryModal 必须使用独立 Dialog 窗口防止底层焦点抢占与按键穿透",
            crashModalSrc.contains("Dialog("),
        )

        val qrModalSrc = File(tvMainRoot, "ui/diagnostics/TvLogReportQrModal.kt").readText()
        assertTrue(
            "TvLogReportQrModal 必须使用独立 Dialog 窗口防止底层按键穿透",
            qrModalSrc.contains("Dialog("),
        )

        val playerSrc = File(tvMainRoot, "ui/player/TvPlayerScreen.kt").readText()
        assertTrue(
            "TvPlayerScreen 进度上报必须走 container.appScope 防止退出组合时被取消",
            playerSrc.contains("container.appScope.launch"),
        )
        assertTrue(
            "TvPlayerScreen 切集必须限制仅首集透传 preferredMediaGuid",
            playerSrc.contains("if (currentGuid == initialTargetGuid) preferredMediaGuid else null"),
        )
    }

    private fun resolveTvMainRoot(): File {
        val candidates = listOf(
            File("src/main/kotlin/com/anibox/tv"),
            File("app-tv/src/main/kotlin/com/anibox/tv"),
            File("android/app-tv/src/main/kotlin/com/anibox/tv"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("无法定位 app-tv 源码目录，当前工作目录=${File(".").absolutePath}")
    }
}
