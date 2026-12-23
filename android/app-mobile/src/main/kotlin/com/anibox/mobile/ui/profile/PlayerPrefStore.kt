package com.anibox.mobile.ui.profile

import android.content.Context
import com.anibox.core.model.ShaderPreset
import com.anibox.core.player.PlaybackEngineMode

enum class HwdecMode(
    val key: String,
    val mpvValue: String,
    val displayName: String,
    val summary: String,
) {
    AUTO("auto", "auto-safe", "自动", "由 libmpv 自动匹配硬件解码器"),
    MEDIACODEC_COPY("mediacodec-copy", "mediacodec-copy", "硬解兼容", "支持 Anime4K 着色器与 16bit HDR FBO"),
    MEDIACODEC("mediacodec", "mediacodec", "硬解直通", "零拷贝低功耗，不支持部分着色器"),
    SOFTWARE("software", "no", "软件解码", "纯 CPU 解码，兼容性最高");

    companion object {
        fun fromKey(key: String?): HwdecMode = entries.firstOrNull { it.key == key } ?: MEDIACODEC_COPY
    }
}

/**
 * 播放器默认偏好持久化（默认超分档位、动漫自动开启超分、硬件解码模式、字幕缩放、长按倍速、快进退步进、连播、手势与后台音频）。
 */
data class PlayerPrefConfig(
    val defaultShader: ShaderPreset = ShaderPreset.OFF,
    val autoAnimeShaderEnabled: Boolean = true,
    val engineMode: PlaybackEngineMode = PlaybackEngineMode.AUTO,
    val hwdecEnabled: Boolean = true,
    val hwdecMode: HwdecMode = HwdecMode.MEDIACODEC_COPY,
    val subtitleScale: Float = DEFAULT_SUBTITLE_SCALE,
    val longPressSpeed: Float = DEFAULT_LONG_PRESS_SPEED,
    val backgroundAudioEnabled: Boolean = false,
    val seekStepSeconds: Int = DEFAULT_SEEK_STEP_SECONDS,
    val autoPlayNext: Boolean = true,
    val gesturesEnabled: Boolean = true,
) {
    val effectiveMpvHwdec: String
        get() = if (!hwdecEnabled) HwdecMode.SOFTWARE.mpvValue else hwdecMode.mpvValue

    companion object {
        const val DEFAULT_SUBTITLE_SCALE = 1.18f
        const val DEFAULT_LONG_PRESS_SPEED = 2.0f
        const val DEFAULT_SEEK_STEP_SECONDS = 10
        val SEEK_STEP_OPTIONS = listOf(5, 10, 15, 30)
        val LONG_PRESS_SPEED_OPTIONS = listOf(1.5f, 2.0f, 2.5f, 3.0f)
    }
}

class PlayerPrefStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): PlayerPrefConfig {
        val legacyHwdec = prefs.getBoolean("hwdec_enabled", true)
        val storedMode = prefs.getString("hwdec_mode", null)
        val mode = if (storedMode != null) {
            HwdecMode.fromKey(storedMode)
        } else {
            if (legacyHwdec) HwdecMode.MEDIACODEC_COPY else HwdecMode.SOFTWARE
        }
        return PlayerPrefConfig(
            defaultShader = ShaderPreset.fromKey(prefs.getString("default_shader", ShaderPreset.OFF.key)),
            autoAnimeShaderEnabled = prefs.getBoolean("auto_anime_shader_enabled", true),
            engineMode = PlaybackEngineMode.fromKey(prefs.getString("engine_mode", PlaybackEngineMode.AUTO.key)),
            hwdecEnabled = mode != HwdecMode.SOFTWARE,
            hwdecMode = mode,
            subtitleScale = prefs.getFloat("subtitle_scale", PlayerPrefConfig.DEFAULT_SUBTITLE_SCALE)
                .coerceIn(0.5f, 2.5f),
            longPressSpeed = prefs.getFloat("long_press_speed", PlayerPrefConfig.DEFAULT_LONG_PRESS_SPEED)
                .coerceIn(1.2f, 4.0f),
            backgroundAudioEnabled = prefs.getBoolean("background_audio_enabled", false),
            seekStepSeconds = prefs.getInt("seek_step_seconds", PlayerPrefConfig.DEFAULT_SEEK_STEP_SECONDS)
                .coerceIn(5, 60),
            autoPlayNext = prefs.getBoolean("auto_play_next", true),
            gesturesEnabled = prefs.getBoolean("gestures_enabled", true),
        )
    }

    fun save(config: PlayerPrefConfig) {
        val syncedMode = if (!config.hwdecEnabled && config.hwdecMode != HwdecMode.SOFTWARE) {
            HwdecMode.SOFTWARE
        } else {
            config.hwdecMode
        }
        prefs.edit()
            .putString("default_shader", config.defaultShader.key)
            .putBoolean("auto_anime_shader_enabled", config.autoAnimeShaderEnabled)
            .putString("engine_mode", config.engineMode.key)
            .putBoolean("hwdec_enabled", syncedMode != HwdecMode.SOFTWARE)
            .putString("hwdec_mode", syncedMode.key)
            .putFloat("subtitle_scale", config.subtitleScale.coerceIn(0.5f, 2.5f))
            .putFloat("long_press_speed", config.longPressSpeed.coerceIn(1.2f, 4.0f))
            .putBoolean("background_audio_enabled", config.backgroundAudioEnabled)
            .putInt("seek_step_seconds", config.seekStepSeconds.coerceIn(5, 60))
            .putBoolean("auto_play_next", config.autoPlayNext)
            .putBoolean("gestures_enabled", config.gesturesEnabled)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "anibox_player_prefs"
    }
}
