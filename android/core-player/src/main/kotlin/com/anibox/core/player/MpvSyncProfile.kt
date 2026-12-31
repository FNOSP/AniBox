package com.anibox.core.player

/**
 * libmpv 音画同步策略配置（纯领域逻辑，供手机端与 TV 端共享并支持独立单测）：
 *
 * 根因防护说明：
 * 1. Android AudioTrack 硬件设备缓冲常为 128ms~200ms，且部分手机/盒子/模拟器 AudioFlinger
 *    缺少内核级硬件时间戳（LOCATION_KERNEL 不可用）；`audio-buffer=0.2` 过小会导致起播首帧
 *    100% 触发 `Audio device underrun detected -> restarting audio after underrun`；
 * 2. 关闭 `autosync=0` 会把音频驱动延迟抖动直接暴露为音画错位，采用 `autosync=30`（非补帧态）
 *    可在 30 帧窗口内平滑吸收 AudioTrack 延迟噪声；开启 `display-resample` 补帧时则置 `0` 避免冲突；
 * 3. `framedrop=decoder+vo` 属 mpv 官方明示不推荐选项，会启发式丢弃解码器内非参考帧破坏 PTS
 *    连续性，统一回归官方推荐的 `framedrop=vo`。
 */
internal data class MpvSyncProfile(
    val audioOutput: String,
    val audioBufferSec: String,
    val autosync: String,
    val videoSync: String,
    val framedrop: String,
    val initialAudioSync: String = "yes",
    val audioStreamSilence: String = "no",
    val hrSeekFramedrop: String = "yes",
    val watchdogPollMs: Long = 3_000L,
    val watchdogDriftThresholdSec: Double = 0.18,
    val watchdogCooldownMs: Long = 8_000L,
) {
    companion object {
        const val DEFAULT_AO = "audiotrack,opensles"
        const val VOD_AUDIO_BUFFER = "0.5"
        const val DUANJU_AUDIO_BUFFER = "0.35"
        const val LIVE_AUDIO_BUFFER = "0.30"
        const val DEFAULT_AUTOSYNC = "30"
        const val RECOMMENDED_FRAMEDROP = "vo"

        fun resolve(
            isLive: Boolean = false,
            isDuanju: Boolean = false,
            frameInterpolationEnabled: Boolean = false,
        ): MpvSyncProfile {
            val useDisplayResample = frameInterpolationEnabled && !isLive && !isDuanju
            val audioBuffer = when {
                isLive -> LIVE_AUDIO_BUFFER
                isDuanju -> DUANJU_AUDIO_BUFFER
                else -> VOD_AUDIO_BUFFER
            }
            val pollMs = if (isDuanju) 2_500L else 3_000L
            val driftThreshold = if (isDuanju) 0.14 else 0.18
            return MpvSyncProfile(
                audioOutput = DEFAULT_AO,
                audioBufferSec = audioBuffer,
                autosync = if (useDisplayResample) "0" else DEFAULT_AUTOSYNC,
                videoSync = if (useDisplayResample) "display-resample" else "audio",
                framedrop = RECOMMENDED_FRAMEDROP,
                watchdogPollMs = pollMs,
                watchdogDriftThresholdSec = driftThreshold,
            )
        }

        /**
         * 仅在延迟 seek（`deferStartSeek=true`，即未传 `start=<sec>`）时，才由 `FILE_LOADED` 补偿 seek；
         * 当已通过 `start=<sec>` 启动时返回 0.0，避免 `FILE_LOADED` 时 `time-pos` 尚未刷新引发双重 seek
         * 打断初始音画对齐并冲刷 AudioTrack。
         */
        fun resolvePendingFileLoadedSeekSec(
            isLive: Boolean,
            deferStartSeek: Boolean,
            startPositionSec: Double,
        ): Double {
            if (isLive || !deferStartSeek) return 0.0
            val clamped = startPositionSec.coerceAtLeast(0.0)
            return if (clamped > 0.5) clamped else 0.0
        }

        /**
         * 判定是否应在硬解（mediacodec / mediacodec-copy）持续音画失步时自动降级为 FFmpeg 软解。
         */
        fun shouldFallbackHwdecToSoftware(
            currentHwdec: String,
            userLockedHwdec: Boolean,
            alreadyFellBack: Boolean,
            resyncCount: Int,
        ): Boolean {
            if (userLockedHwdec || alreadyFellBack || resyncCount < 2) return false
            val hw = currentHwdec.trim().lowercase()
            return hw.isNotEmpty() && hw != "no" && hw.contains("mediacodec")
        }
    }
}
