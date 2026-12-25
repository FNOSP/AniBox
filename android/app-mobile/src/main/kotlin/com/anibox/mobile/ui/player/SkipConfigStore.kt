package com.anibox.mobile.ui.player

import android.content.Context

/**
 * 手机端「跳过片头片尾」完整 4 值配置（对齐 Web / 桌面端与 NAS 分析模型）：
 * - 片头区间：[introStartSec, introEndSec]（秒）
 * - 片尾区间：[outroStartSec, outroEndSec]（秒；outroEndSec == 0 表示到视频结尾）
 * - enabled：是否启用跳过（含浮标与自动跳过总开关）
 * - autoSkip：是否进入区间后自动跳过
 * - source：来源标记（"local" / "chapter" / "chromaprint" / "spectral32" / "manual" 等，仅展示用）
 */
data class SkipConfig(
    val enabled: Boolean = false,
    val autoSkip: Boolean = true,
    val introStartSec: Int = 0,
    val introEndSec: Int = 0,
    val outroStartSec: Int = 0,
    val outroEndSec: Int = 0,
    val source: String = "",
) {
    val hasIntro: Boolean get() = introEndSec > introStartSec && introEndSec > 0
    val hasOutro: Boolean get() = outroStartSec > 0 && (outroEndSec == 0 || outroEndSec > outroStartSec)
    val isActive: Boolean get() = enabled && (hasIntro || hasOutro)
}

/**
 * 跳过片头/片尾本地持久化配置（按作品/分集键隔离存储，同时向后兼容旧版 intro_sec / outro_sec 字段）。
 */
class SkipConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(seriesKey: String): SkipConfig {
        val k = normalizeKey(seriesKey)
        val hasV2 = prefs.contains("${k}_v2")
        if (hasV2) {
            return SkipConfig(
                enabled = prefs.getBoolean("${k}_enabled", false),
                autoSkip = prefs.getBoolean("${k}_auto_skip", true),
                introStartSec = prefs.getInt("${k}_intro_start", 0).coerceAtLeast(0),
                introEndSec = prefs.getInt("${k}_intro_end", 0).coerceAtLeast(0),
                outroStartSec = prefs.getInt("${k}_outro_start", 0).coerceAtLeast(0),
                outroEndSec = prefs.getInt("${k}_outro_end", 0).coerceAtLeast(0),
                source = prefs.getString("${k}_source", "").orEmpty(),
            )
        }
        // 兼容旧版 2 值（intro_on / intro_sec）平滑迁移
        val oldIntroOn = prefs.getBoolean("${k}_intro_on", false)
        val oldIntroSec = prefs.getInt("${k}_intro_sec", 0).coerceIn(0, 600)
        return SkipConfig(
            enabled = oldIntroOn,
            autoSkip = oldIntroOn,
            introStartSec = 0,
            introEndSec = if (oldIntroOn && oldIntroSec > 0) oldIntroSec else 0,
            outroStartSec = 0,
            outroEndSec = 0,
            source = if (oldIntroOn) "local" else "",
        )
    }

    fun save(seriesKey: String, config: SkipConfig) {
        val k = normalizeKey(seriesKey)
        prefs.edit()
            .putBoolean("${k}_v2", true)
            .putBoolean("${k}_enabled", config.enabled)
            .putBoolean("${k}_auto_skip", config.autoSkip)
            .putInt("${k}_intro_start", config.introStartSec.coerceAtLeast(0))
            .putInt("${k}_intro_end", config.introEndSec.coerceAtLeast(0))
            .putInt("${k}_outro_start", config.outroStartSec.coerceAtLeast(0))
            .putInt("${k}_outro_end", config.outroEndSec.coerceAtLeast(0))
            .putString("${k}_source", config.source)
            .apply()
    }

    private fun normalizeKey(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.isEmpty()) "default" else trimmed.hashCode().toString()
    }

    private companion object {
        const val PREFS_NAME = "anibox_skip_config"
    }
}
