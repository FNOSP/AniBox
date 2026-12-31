package com.anibox.core.player

import android.os.Build

/**
 * 播放内核与系统版本能力判定（单点事实来源）：
 * - 现行 `dev.jdtech.mpv:libmpv:1.0.0` 原生库以 NDK API 26 编译且 32 位链接了 Android 7.0（LIBC_N）符号，
 *   因此仅在 Android 8.0+（API 26+）允许加载 libmpv；
 * - Android 5.0–7.1（API 21–25）电视/盒子自动锁定 Media3 ExoPlayer 硬解直通引擎，
 *   彻底避免触发 `UnsatisfiedLinkError` 闪退。
 */
object PlayerEngineCapabilities {
    const val LIBMPV_MIN_API: Int = Build.VERSION_CODES.O // API 26 (Android 8.0)

    val isLibmpvSupported: Boolean
        get() = Build.VERSION.SDK_INT >= LIBMPV_MIN_API

    val isAfrDisplayModeSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M // API 23 (Android 6.0)

    val availableEngineModes: List<PlaybackEngineMode>
        get() = if (isLibmpvSupported) {
            PlaybackEngineMode.entries
        } else {
            listOf(PlaybackEngineMode.EXOPLAYER)
        }

    fun resolveEffectiveMode(preferred: PlaybackEngineMode): PlaybackEngineMode =
        if (isLibmpvSupported) preferred else PlaybackEngineMode.EXOPLAYER

    fun unavailableReason(): String =
        "当前系统为 Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}），已自动启用 ExoPlayer 兼容硬解内核（libmpv 需 Android 8.0+）"
}
