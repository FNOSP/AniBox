package com.anibox.tv.data

import android.content.Context
import com.anibox.core.model.ShaderPreset
import com.anibox.core.player.PlaybackEngineMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class TvPlayerPrefs(
    val engineMode: PlaybackEngineMode = PlaybackEngineMode.AUTO,
    val hwdecMode: String = "mediacodec-copy", // auto-copy | mediacodec-copy | mediacodec | no
    val defaultShader: ShaderPreset = ShaderPreset.OFF,
    val autoAnimeShader: Boolean = false,
    val seekStepSec: Int = 10,
    val autoPlayNext: Boolean = true,
    val subtitleScale: Float = 1.15f,
    val skipIntroSec: Int = 0,
    val skipOutroSec: Int = 0,
)

data class TvDanmakuPrefs(
    val enabled: Boolean = true,
    val opacity: Float = 0.88f,
    val fontSizeSp: Float = 20f,
    val areaRatio: Float = 0.65f,
    val speedFactor: Float = 1.0f,
    val customApiUrl: String = "",
    val customApiToken: String = "",
)

data class TvNasIptvPrefs(
    val nasBaseUrl: String = "",
    val nasAuthCode: String = "",
    val customM3uUrl: String = "",
    val hiddenLibraryGuids: Set<String> = emptySet(),
)

data class TvWatchRecord(
    val guid: String,
    val title: String,
    val subtitle: String = "",
    val posterPath: String? = null,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * TV 端统一偏好存储（播放引擎/弹幕/跳过片头片尾/NAS 与 M3U 直播源/隐藏媒体库/本地观看历史）。
 */
class TvPrefStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _playerPrefs = MutableStateFlow(loadPlayerPrefs())
    val playerPrefs: StateFlow<TvPlayerPrefs> = _playerPrefs.asStateFlow()

    private val _danmakuPrefs = MutableStateFlow(loadDanmakuPrefs())
    val danmakuPrefs: StateFlow<TvDanmakuPrefs> = _danmakuPrefs.asStateFlow()

    private val _nasIptvPrefs = MutableStateFlow(loadNasIptvPrefs())
    val nasIptvPrefs: StateFlow<TvNasIptvPrefs> = _nasIptvPrefs.asStateFlow()

    private val _watchHistory = MutableStateFlow(loadWatchHistory())
    val watchHistory: StateFlow<List<TvWatchRecord>> = _watchHistory.asStateFlow()

    fun updatePlayerPrefs(transform: (TvPlayerPrefs) -> TvPlayerPrefs) {
        val next = transform(_playerPrefs.value)
        _playerPrefs.value = next
        prefs.edit()
            .putString("engine_mode", next.engineMode.key)
            .putString("hwdec_mode", next.hwdecMode)
            .putString("default_shader", next.defaultShader.key)
            .putBoolean("auto_anime_shader", next.autoAnimeShader)
            .putInt("seek_step_sec", next.seekStepSec.coerceIn(5, 60))
            .putBoolean("auto_play_next", next.autoPlayNext)
            .putFloat("subtitle_scale", next.subtitleScale.coerceIn(0.6f, 2.2f))
            .putInt("skip_intro_sec", next.skipIntroSec.coerceIn(0, 600))
            .putInt("skip_outro_sec", next.skipOutroSec.coerceIn(0, 600))
            .apply()
    }

    fun updateDanmakuPrefs(transform: (TvDanmakuPrefs) -> TvDanmakuPrefs) {
        val next = transform(_danmakuPrefs.value)
        _danmakuPrefs.value = next
        prefs.edit()
            .putBoolean("dm_enabled", next.enabled)
            .putFloat("dm_opacity", next.opacity.coerceIn(0.2f, 1f))
            .putFloat("dm_font_sp", next.fontSizeSp.coerceIn(14f, 34f))
            .putFloat("dm_area", next.areaRatio.coerceIn(0.25f, 1f))
            .putFloat("dm_speed", next.speedFactor.coerceIn(0.6f, 1.8f))
            .putString("dm_custom_url", next.customApiUrl.trim())
            .putString("dm_custom_token", next.customApiToken.trim())
            .apply()
    }

    fun updateNasIptvPrefs(transform: (TvNasIptvPrefs) -> TvNasIptvPrefs) {
        val next = transform(_nasIptvPrefs.value)
        _nasIptvPrefs.value = next
        prefs.edit()
            .putString("nas_base_url", next.nasBaseUrl.trim().trimEnd('/'))
            .putString("nas_auth_code", next.nasAuthCode.trim())
            .putString("custom_m3u_url", next.customM3uUrl.trim())
            .putStringSet("hidden_lib_guids", next.hiddenLibraryGuids)
            .apply()
    }

    fun toggleHiddenLibrary(guid: String) {
        updateNasIptvPrefs { cur ->
            val next = if (guid in cur.hiddenLibraryGuids) {
                cur.hiddenLibraryGuids - guid
            } else {
                cur.hiddenLibraryGuids + guid
            }
            cur.copy(hiddenLibraryGuids = next)
        }
    }

    fun recordWatch(record: TvWatchRecord) {
        if (record.guid.isBlank() || record.title.isBlank()) return
        val next = (listOf(record) + _watchHistory.value.filterNot { it.guid == record.guid }).take(30)
        _watchHistory.value = next
        val arr = JSONArray()
        next.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("guid", r.guid)
                    put("title", r.title)
                    put("subtitle", r.subtitle)
                    put("poster", r.posterPath.orEmpty())
                    put("pos", r.positionSec)
                    put("dur", r.durationSec)
                    put("ts", r.updatedAt)
                },
            )
        }
        prefs.edit().putString("watch_history_json", arr.toString()).apply()
    }

    fun clearWatchHistory() {
        _watchHistory.value = emptyList()
        prefs.edit().remove("watch_history_json").apply()
    }

    private fun loadPlayerPrefs(): TvPlayerPrefs = TvPlayerPrefs(
        engineMode = PlaybackEngineMode.fromKey(prefs.getString("engine_mode", PlaybackEngineMode.AUTO.key)),
        hwdecMode = prefs.getString("hwdec_mode", "mediacodec-copy").orEmpty().ifBlank { "mediacodec-copy" },
        defaultShader = ShaderPreset.fromKey(prefs.getString("default_shader", ShaderPreset.OFF.key)),
        autoAnimeShader = prefs.getBoolean("auto_anime_shader", false),
        seekStepSec = prefs.getInt("seek_step_sec", 10).coerceIn(5, 60),
        autoPlayNext = prefs.getBoolean("auto_play_next", true),
        subtitleScale = prefs.getFloat("subtitle_scale", 1.15f).coerceIn(0.6f, 2.2f),
        skipIntroSec = prefs.getInt("skip_intro_sec", 0).coerceIn(0, 600),
        skipOutroSec = prefs.getInt("skip_outro_sec", 0).coerceIn(0, 600),
    )

    private fun loadDanmakuPrefs(): TvDanmakuPrefs = TvDanmakuPrefs(
        enabled = prefs.getBoolean("dm_enabled", true),
        opacity = prefs.getFloat("dm_opacity", 0.88f).coerceIn(0.2f, 1f),
        fontSizeSp = prefs.getFloat("dm_font_sp", 20f).coerceIn(14f, 34f),
        areaRatio = prefs.getFloat("dm_area", 0.65f).coerceIn(0.25f, 1f),
        speedFactor = prefs.getFloat("dm_speed", 1.0f).coerceIn(0.6f, 1.8f),
        customApiUrl = prefs.getString("dm_custom_url", "").orEmpty(),
        customApiToken = prefs.getString("dm_custom_token", "").orEmpty(),
    )

    private fun loadNasIptvPrefs(): TvNasIptvPrefs = TvNasIptvPrefs(
        nasBaseUrl = prefs.getString("nas_base_url", "").orEmpty(),
        nasAuthCode = prefs.getString("nas_auth_code", "").orEmpty(),
        customM3uUrl = prefs.getString("custom_m3u_url", "").orEmpty(),
        hiddenLibraryGuids = prefs.getStringSet("hidden_lib_guids", emptySet()).orEmpty().toSet(),
    )

    private fun loadWatchHistory(): List<TvWatchRecord> {
        val raw = prefs.getString("watch_history_json", null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val guid = o.optString("guid").trim()
                    val title = o.optString("title").trim()
                    if (guid.isNotEmpty() && title.isNotEmpty()) {
                        add(
                            TvWatchRecord(
                                guid = guid,
                                title = title,
                                subtitle = o.optString("subtitle"),
                                posterPath = o.optString("poster").takeIf { it.isNotBlank() },
                                positionSec = o.optDouble("pos", 0.0),
                                durationSec = o.optDouble("dur", 0.0),
                                updatedAt = o.optLong("ts", 0L),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private companion object {
        const val PREFS_NAME = "anibox_tv_prefs_v1"
    }
}
