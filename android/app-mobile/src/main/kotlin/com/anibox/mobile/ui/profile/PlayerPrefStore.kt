package com.anibox.mobile.ui.profile

import android.content.Context
import com.anibox.core.model.ShaderPreset

/**
 * 播放器默认偏好持久化（默认超分档位、动漫自动开启超分、默认硬件解码、字幕缩放字号、长按倍速、后台纯音频播放）。
 */
data class PlayerPrefConfig(
    val defaultShader: ShaderPreset = ShaderPreset.OFF,
    val autoAnimeShaderEnabled: Boolean = true,
    val hwdecEnabled: Boolean = true,
    val subtitleScale: Float = DEFAULT_SUBTITLE_SCALE,
    val longPressSpeed: Float = DEFAULT_LONG_PRESS_SPEED,
    val backgroundAudioEnabled: Boolean = false,
) {
    companion object {
        const val DEFAULT_SUBTITLE_SCALE = 1.18f
        const val DEFAULT_LONG_PRESS_SPEED = 2.0f
    }
}

class PlayerPrefStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): PlayerPrefConfig = PlayerPrefConfig(
        defaultShader = ShaderPreset.fromKey(prefs.getString("default_shader", ShaderPreset.OFF.key)),
        autoAnimeShaderEnabled = prefs.getBoolean("auto_anime_shader_enabled", true),
        hwdecEnabled = prefs.getBoolean("hwdec_enabled", true),
        subtitleScale = prefs.getFloat("subtitle_scale", PlayerPrefConfig.DEFAULT_SUBTITLE_SCALE)
            .coerceIn(0.5f, 2.5f),
        longPressSpeed = prefs.getFloat("long_press_speed", PlayerPrefConfig.DEFAULT_LONG_PRESS_SPEED)
            .coerceIn(1.5f, 4.0f),
        backgroundAudioEnabled = prefs.getBoolean("background_audio_enabled", false),
    )

    fun save(config: PlayerPrefConfig) {
        prefs.edit()
            .putString("default_shader", config.defaultShader.key)
            .putBoolean("auto_anime_shader_enabled", config.autoAnimeShaderEnabled)
            .putBoolean("hwdec_enabled", config.hwdecEnabled)
            .putFloat("subtitle_scale", config.subtitleScale.coerceIn(0.5f, 2.5f))
            .putFloat("long_press_speed", config.longPressSpeed.coerceIn(1.5f, 4.0f))
            .putBoolean("background_audio_enabled", config.backgroundAudioEnabled)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "anibox_player_prefs"
    }
}
