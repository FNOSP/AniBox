package com.anibox.mobile.ui.profile

import android.content.Context
import com.anibox.core.model.ShaderPreset

/**
 * 播放器默认偏好持久化（默认超分档位、动漫自动开启超分、默认硬件解码）。
 */
data class PlayerPrefConfig(
    val defaultShader: ShaderPreset = ShaderPreset.OFF,
    val autoAnimeShaderEnabled: Boolean = true,
    val hwdecEnabled: Boolean = true,
)

class PlayerPrefStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): PlayerPrefConfig = PlayerPrefConfig(
        defaultShader = ShaderPreset.fromKey(prefs.getString("default_shader", ShaderPreset.OFF.key)),
        autoAnimeShaderEnabled = prefs.getBoolean("auto_anime_shader_enabled", true),
        hwdecEnabled = prefs.getBoolean("hwdec_enabled", true),
    )

    fun save(config: PlayerPrefConfig) {
        prefs.edit()
            .putString("default_shader", config.defaultShader.key)
            .putBoolean("auto_anime_shader_enabled", config.autoAnimeShaderEnabled)
            .putBoolean("hwdec_enabled", config.hwdecEnabled)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "anibox_player_prefs"
    }
}
