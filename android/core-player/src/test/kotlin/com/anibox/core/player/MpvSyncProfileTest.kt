package com.anibox.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MpvSyncProfileTest {

    @Test
    fun `vod default uses safe buffer autosync 30 and vo framedrop`() {
        val profile = MpvSyncProfile.resolve(
            isLive = false,
            isDuanju = false,
            frameInterpolationEnabled = false,
        )
        assertEquals("audiotrack,opensles", profile.audioOutput)
        assertEquals("0.5", profile.audioBufferSec)
        assertEquals("30", profile.autosync)
        assertEquals("audio", profile.videoSync)
        assertEquals("vo", profile.framedrop)
        assertEquals(3_000L, profile.watchdogPollMs)
        assertEquals(0.18, profile.watchdogDriftThresholdSec, 0.0001)
    }

    @Test
    fun `duanju and live keep safe headroom above AudioTrack device buffer`() {
        val duanju = MpvSyncProfile.resolve(isDuanju = true)
        assertTrue(duanju.audioBufferSec.toDouble() >= 0.30)
        assertEquals("30", duanju.autosync)
        assertEquals("vo", duanju.framedrop)
        assertEquals(0.14, duanju.watchdogDriftThresholdSec, 0.0001)

        val live = MpvSyncProfile.resolve(isLive = true)
        assertTrue(live.audioBufferSec.toDouble() >= 0.25)
        assertEquals("30", live.autosync)
        assertEquals("vo", live.framedrop)
    }

    @Test
    fun `frame interpolation disables autosync to avoid fighting display-resample`() {
        val interp = MpvSyncProfile.resolve(frameInterpolationEnabled = true)
        assertEquals("display-resample", interp.videoSync)
        assertEquals("0", interp.autosync)
        assertEquals("vo", interp.framedrop)
    }

    @Test
    fun `file loaded seek is suppressed when mpv start property already handles resume`() {
        assertEquals(
            0.0,
            MpvSyncProfile.resolvePendingFileLoadedSeekSec(
                isLive = false,
                deferStartSeek = false,
                startPositionSec = 197.0,
            ),
            0.0001,
        )
        assertEquals(
            197.0,
            MpvSyncProfile.resolvePendingFileLoadedSeekSec(
                isLive = false,
                deferStartSeek = true,
                startPositionSec = 197.0,
            ),
            0.0001,
        )
        assertEquals(
            0.0,
            MpvSyncProfile.resolvePendingFileLoadedSeekSec(
                isLive = true,
                deferStartSeek = true,
                startPositionSec = 197.0,
            ),
            0.0001,
        )
    }

    @Test
    fun `hwdec sync fallback triggers only for unlocked mediacodec after repeated resync`() {
        assertFalse(
            MpvSyncProfile.shouldFallbackHwdecToSoftware(
                currentHwdec = "mediacodec-copy",
                userLockedHwdec = false,
                alreadyFellBack = false,
                resyncCount = 1,
            ),
        )
        assertTrue(
            MpvSyncProfile.shouldFallbackHwdecToSoftware(
                currentHwdec = "mediacodec-copy",
                userLockedHwdec = false,
                alreadyFellBack = false,
                resyncCount = 2,
            ),
        )
        assertFalse(
            MpvSyncProfile.shouldFallbackHwdecToSoftware(
                currentHwdec = "mediacodec-copy",
                userLockedHwdec = true,
                alreadyFellBack = false,
                resyncCount = 3,
            ),
        )
        assertFalse(
            MpvSyncProfile.shouldFallbackHwdecToSoftware(
                currentHwdec = "no",
                userLockedHwdec = false,
                alreadyFellBack = false,
                resyncCount = 3,
            ),
        )
    }

    @Test
    fun `MpvPlayerController source code never reintroduces banned desync options`() {
        val candidates = listOf(
            File("src/main/kotlin/com/anibox/core/player/MpvPlayerController.kt"),
            File("core-player/src/main/kotlin/com/anibox/core/player/MpvPlayerController.kt"),
            File("android/core-player/src/main/kotlin/com/anibox/core/player/MpvPlayerController.kt"),
        )
        val controllerFile = candidates.firstOrNull { it.isFile }
        assertTrue(
            "找不到 MpvPlayerController.kt（cwd=${File(".").absolutePath}），源码防回退护栏无法执行",
            controllerFile != null,
        )

        val codeLines = controllerFile!!.readLines()
            .map { it.trim() }
            .filterNot { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }
        val codeText = codeLines.joinToString("\n")

        assertFalse(
            "严禁在 MpvPlayerController 中使用 framedrop=decoder+vo（会破坏参考/B帧连续性导致音画失步），请统一使用 MpvSyncProfile 的 framedrop=vo",
            codeText.contains("\"decoder+vo\""),
        )
        assertFalse(
            "严禁在 MpvPlayerController 中绕过 MpvSyncProfile 硬编码低 audio-buffer（<0.30s 会触发 AudioTrack underrun 重启）",
            Regex("""set(?:Option|Property)String\s*\(\s*"audio-buffer"\s*,\s*"0\.[012]""").containsMatchIn(codeText),
        )
        assertFalse(
            "严禁在 MpvPlayerController 中绕过 MpvSyncProfile 直接硬编码 autosync=0（请通过 MpvSyncProfile.resolve 管理）",
            Regex("""set(?:Option|Property)String\s*\(\s*"autosync"\s*,\s*"0"\s*\)""").containsMatchIn(codeText),
        )
        assertFalse(
            "严禁使用不带 exact 的裸 seek 0 relative（可能关键帧回跳打乱同步），请改用 relative+exact",
            Regex("""arrayOf\s*\(\s*"seek"\s*,\s*"0"\s*,\s*"relative"\s*\)""").containsMatchIn(codeText),
        )
    }
}
