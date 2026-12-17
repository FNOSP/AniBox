package com.anibox.mobile.ui.player

import android.content.Context
import org.json.JSONArray

/**
 * 弹幕个性化显示、微调与屏蔽配置。
 */
data class DanmakuConfig(
    val enabled: Boolean = true,
    val opacity: Float = 0.92f,
    val fontSizeSp: Float = 17f,
    val scrollDurationSec: Double = 12.0,
    val areaRatio: Float = 0.75f,
    val strokeWidthFactor: Float = 0.085f,
    val showScroll: Boolean = true,
    val showTop: Boolean = true,
    val showBottom: Boolean = true,
    val dedupEnabled: Boolean = true,
    val followSpeed: Boolean = true,
    val timeOffsetSec: Double = 0.0,
    val massiveMode: Boolean = false,
    val blockColor: Boolean = false,
    val blockedKeywords: List<String> = emptyList(),
    val pipEnabled: Boolean = true,
    val pipFontSizeSp: Float = 10f,
    val pipOpacity: Float = 0.82f,
    val pipAreaRatio: Float = 0.50f,
)

/**
 * 弹幕全局持久化存储（调整一次后跨剧集、跨启动自动沿用）。
 */
class DanmakuConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): DanmakuConfig = DanmakuConfig(
        enabled = prefs.getBoolean("enabled", true),
        opacity = prefs.getFloat("opacity", 0.92f).coerceIn(0.2f, 1.0f),
        fontSizeSp = prefs.getFloat("font_size_sp", 17f).coerceIn(12f, 26f),
        scrollDurationSec = prefs.getFloat("scroll_duration_sec", 12f).toDouble().coerceIn(6.0, 18.0),
        areaRatio = prefs.getFloat("area_ratio", 0.75f).coerceIn(0.25f, 1.0f),
        strokeWidthFactor = prefs.getFloat("stroke_width_factor", 0.085f).coerceIn(0.0f, 0.14f),
        showScroll = prefs.getBoolean("show_scroll", true),
        showTop = prefs.getBoolean("show_top", true),
        showBottom = prefs.getBoolean("show_bottom", true),
        dedupEnabled = prefs.getBoolean("dedup_enabled", true),
        followSpeed = prefs.getBoolean("follow_speed", true),
        timeOffsetSec = prefs.getFloat("time_offset_sec", 0f).toDouble().coerceIn(-10.0, 10.0),
        massiveMode = prefs.getBoolean("massive_mode", false),
        blockColor = prefs.getBoolean("block_color", false),
        blockedKeywords = parseKeywords(prefs.getString("blocked_keywords_json", null)),
        pipEnabled = prefs.getBoolean("pip_enabled", true),
        pipFontSizeSp = prefs.getFloat("pip_font_size_sp", 10f).coerceIn(7f, 16f),
        pipOpacity = prefs.getFloat("pip_opacity", 0.82f).coerceIn(0.2f, 1.0f),
        pipAreaRatio = prefs.getFloat("pip_area_ratio", 0.50f).coerceIn(0.25f, 1.0f),
    )

    fun save(config: DanmakuConfig) {
        val kwArr = JSONArray().apply {
            config.blockedKeywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { put(it) }
        }
        prefs.edit()
            .putBoolean("enabled", config.enabled)
            .putFloat("opacity", config.opacity.coerceIn(0.2f, 1.0f))
            .putFloat("font_size_sp", config.fontSizeSp.coerceIn(12f, 26f))
            .putFloat("scroll_duration_sec", config.scrollDurationSec.toFloat().coerceIn(6f, 18f))
            .putFloat("area_ratio", config.areaRatio.coerceIn(0.25f, 1.0f))
            .putFloat("stroke_width_factor", config.strokeWidthFactor.coerceIn(0f, 0.14f))
            .putBoolean("show_scroll", config.showScroll)
            .putBoolean("show_top", config.showTop)
            .putBoolean("show_bottom", config.showBottom)
            .putBoolean("dedup_enabled", config.dedupEnabled)
            .putBoolean("follow_speed", config.followSpeed)
            .putFloat("time_offset_sec", config.timeOffsetSec.toFloat().coerceIn(-10f, 10f))
            .putBoolean("massive_mode", config.massiveMode)
            .putBoolean("block_color", config.blockColor)
            .putString("blocked_keywords_json", kwArr.toString())
            .putBoolean("pip_enabled", config.pipEnabled)
            .putFloat("pip_font_size_sp", config.pipFontSizeSp.coerceIn(7f, 16f))
            .putFloat("pip_opacity", config.pipOpacity.coerceIn(0.2f, 1.0f))
            .putFloat("pip_area_ratio", config.pipAreaRatio.coerceIn(0.25f, 1.0f))
            .apply()
    }

    private fun parseKeywords(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
        }.getOrDefault(emptyList())
    }

    private companion object {
        const val PREFS_NAME = "anibox_danmaku_config"
    }
}
