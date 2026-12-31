package com.anibox.tv.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.anibox.core.model.ShaderPreset
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.core.player.PlayerEngineCapabilities
import com.anibox.tv.player.TvAfrMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * TV 端视觉与内存性能档位（低配电视盒子生存法则）：
 * - CINEMA：影院质感（完整焦点外光晕、高分辨率海报与 14 轨弹幕）；
 * - LITE：流畅省内存（自动禁用外光晕与阴影叠层、收紧海报解码尺寸与弹幕轨数至 8 轨，2GB 盒子默认启用）。
 */
enum class TvPerformanceMode(val key: String, val label: String) {
    CINEMA("cinema", "影院质感"),
    LITE("lite", "流畅省内存"),
    ;

    companion object {
        fun fromKey(key: String?): TvPerformanceMode? =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) }
    }
}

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
    val useNasSmartSkip: Boolean = true,
    val autoSkipIntro: Boolean = true,
    val autoSkipOutro: Boolean = true,
    val afrMode: TvAfrMode = TvAfrMode.OFF,
    val audioPassthrough: Boolean = false,
    val performanceMode: TvPerformanceMode = TvPerformanceMode.CINEMA,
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
 * TV 端统一偏好存储（双引擎/AFR 自动帧率/音频透传/NAS 智能跳过/性能档位/弹幕/直播源/隐藏库/观看历史）。
 */
class TvPrefStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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
            .putBoolean("use_nas_smart_skip", next.useNasSmartSkip)
            .putBoolean("auto_skip_intro_v2", next.autoSkipIntro)
            .putBoolean("auto_skip_outro_v2", next.autoSkipOutro)
            .putString("afr_mode", next.afrMode.key)
            .putBoolean("audio_passthrough", next.audioPassthrough)
            .putString("perf_mode", next.performanceMode.key)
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

    private fun detectDefaultPerformanceMode(): TvPerformanceMode {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return TvPerformanceMode.LITE
        }
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        val isLowRam = am?.isLowRamDevice == true
        val totalGb = runCatching {
            am?.getMemoryInfo(info)
            info.totalMem / (1024f * 1024f * 1024f)
        }.getOrDefault(4f)
        return if (isLowRam || totalGb <= 2.5f) TvPerformanceMode.LITE else TvPerformanceMode.CINEMA
    }

    private fun loadPlayerPrefs(): TvPlayerPrefs {
        val savedPerf = TvPerformanceMode.fromKey(prefs.getString("perf_mode", null))
        val rawEngine = PlaybackEngineMode.fromKey(prefs.getString("engine_mode", PlaybackEngineMode.AUTO.key))
        val effectiveEngine = PlayerEngineCapabilities.resolveEffectiveMode(rawEngine)
        val rawAfr = TvAfrMode.fromKey(prefs.getString("afr_mode", TvAfrMode.OFF.key))
        val effectiveAfr = if (PlayerEngineCapabilities.isAfrDisplayModeSupported) rawAfr else TvAfrMode.OFF
        return TvPlayerPrefs(
            engineMode = effectiveEngine,
            hwdecMode = prefs.getString("hwdec_mode", "mediacodec-copy").orEmpty().ifBlank { "mediacodec-copy" },
            defaultShader = if (PlayerEngineCapabilities.isLibmpvSupported) {
                ShaderPreset.fromKey(prefs.getString("default_shader", ShaderPreset.OFF.key))
            } else {
                ShaderPreset.OFF
            },
            autoAnimeShader = PlayerEngineCapabilities.isLibmpvSupported && prefs.getBoolean("auto_anime_shader", false),
            seekStepSec = prefs.getInt("seek_step_sec", 10).coerceIn(5, 60),
            autoPlayNext = prefs.getBoolean("auto_play_next", true),
            subtitleScale = prefs.getFloat("subtitle_scale", 1.15f).coerceIn(0.6f, 2.2f),
            skipIntroSec = prefs.getInt("skip_intro_sec", 0).coerceIn(0, 600),
            skipOutroSec = prefs.getInt("skip_outro_sec", 0).coerceIn(0, 600),
            useNasSmartSkip = prefs.getBoolean("use_nas_smart_skip", true),
            autoSkipIntro = prefs.getBoolean("auto_skip_intro_v2", true),
            autoSkipOutro = prefs.getBoolean("auto_skip_outro_v2", true),
            afrMode = effectiveAfr,
            audioPassthrough = prefs.getBoolean("audio_passthrough", false),
            performanceMode = savedPerf ?: detectDefaultPerformanceMode(),
        )
    }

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
