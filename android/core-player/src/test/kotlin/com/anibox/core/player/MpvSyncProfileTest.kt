package com.anibox.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
