package com.anibox.core.player

/**
 * 手机端双引擎播放内核模式：
 * - AUTO：自动选择（检测到杜比视界时走 ExoPlayer Surface 零拷贝直通以保留 DOVI RPU / HDR10+，其余走 libmpv）
 * - MPV：始终使用 libmpv（完整支持 Anime4K / FSR 超分着色器与 libass 特效字幕）
 * - EXOPLAYER：始终使用 Media3 ExoPlayer Surface 直通硬解（低功耗、完整保留硬件杜比视界 / HDR10+）
 */
enum class PlaybackEngineMode(
    val key: String,
    val displayName: String,
    val summary: String,
) {
    AUTO("auto", "自动选择", "杜比视界走直通硬解，其余走 libmpv"),
    MPV("mpv", "libmpv", "支持超分着色器与 ASS 特效字幕"),
    EXOPLAYER("exoplayer", "ExoPlayer 直通", "零拷贝硬解，保留杜比视界 / HDR10+");

    companion object {
        fun fromKey(key: String?): PlaybackEngineMode =
            entries.firstOrNull { it.key == key } ?: AUTO
    }
}
