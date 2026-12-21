package com.anibox.mobile.ui.profile

import android.content.Context
import android.util.Base64
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.player.DanmakuConfig
import com.anibox.mobile.ui.player.DanmakuConfigStore
import com.anibox.mobile.ui.theme.ThemeMode
import com.anibox.mobile.ui.theme.ThemePreferenceStore
import org.json.JSONArray
import org.json.JSONObject

data class SettingsRestoreSummary(
    val restoredSections: List<String>,
    val themeMode: ThemeMode?,
    val playerPrefs: PlayerPrefConfig?,
)

/**
 * 本地脱敏配置导出 / 恢复工具：
 * - 导出主题模式、播放设置、多平台评分偏好、弹幕样式与自定义弹幕源地址
 * - 严格不导出任何账号密码、登录 Token、Cookie 或私钥
 */
object SettingsBackupManager {
    private const val PREFIX = "ANIBOX_CFG_V1:"

    fun exportBackupCode(context: Context): String {
        val appCtx = context.applicationContext
        val themeStore = ThemePreferenceStore(appCtx)
        val playerStore = PlayerPrefStore(appCtx)
        val danmakuStore = DanmakuConfigStore(appCtx)
        val danmakuSourceStore = DanmakuSourceStore(appCtx)
        val ratingConfig = RatingDisplayPrefStore.current(appCtx)
        val uiPerf = UiPerformancePrefStore.current(appCtx)
        val subApi = SubtitleApiStore(appCtx).load()

        val player = playerStore.load()
        val dm = danmakuStore.load()
        val dmSrc = danmakuSourceStore.load()

        val root = JSONObject().apply {
            put("v", 1)
            put("appVersion", BuildConfig.VERSION_NAME)
            put("exportedAt", System.currentTimeMillis())
            put("themeMode", themeStore.loadThemeMode().key)
            put(
                "uiPerf",
                JSONObject().apply {
                    put("mode", uiPerf.mode.key)
                    put("motionEnabled", uiPerf.motionEnabled)
                }
            )
            put("subtitlePreferredLang", subApi.preferredLanguage.code)
            put(
                "player",
                JSONObject().apply {
                    put("defaultShader", player.defaultShader.key)
                    put("autoAnimeShaderEnabled", player.autoAnimeShaderEnabled)
                    put("hwdecMode", player.hwdecMode.key)
                    put("subtitleScale", player.subtitleScale.toDouble())
                    put("longPressSpeed", player.longPressSpeed.toDouble())
                    put("backgroundAudioEnabled", player.backgroundAudioEnabled)
                    put("seekStepSeconds", player.seekStepSeconds)
                    put("autoPlayNext", player.autoPlayNext)
                    put("gesturesEnabled", player.gesturesEnabled)
                }
            )
            put(
                "rating",
                JSONObject().apply {
                    put("showOnHomeBanner", ratingConfig.showOnHomeBanner)
                    put("enabledSources", JSONArray(ratingConfig.enabledSources.toList()))
                }
            )
            put(
                "danmaku",
                JSONObject().apply {
                    put("enabled", dm.enabled)
                    put("opacity", dm.opacity.toDouble())
                    put("fontSizeSp", dm.fontSizeSp.toDouble())
                    put("scrollDurationSec", dm.scrollDurationSec)
                    put("areaRatio", dm.areaRatio.toDouble())
                    put("strokeWidthFactor", dm.strokeWidthFactor.toDouble())
                    put("showScroll", dm.showScroll)
                    put("showTop", dm.showTop)
                    put("showBottom", dm.showBottom)
                    put("dedupEnabled", dm.dedupEnabled)
                    put("followSpeed", dm.followSpeed)
                    put("timeOffsetSec", dm.timeOffsetSec)
                    put("massiveMode", dm.massiveMode)
                    put("blockColor", dm.blockColor)
                    put("blockedKeywords", JSONArray(dm.blockedKeywords))
                    put("pipEnabled", dm.pipEnabled)
                }
            )
            put(
                "danmakuCustomSources",
                JSONArray().apply {
                    dmSrc.customSources.forEach { src ->
                        put(
                            JSONObject().apply {
                                put("name", src.name)
                                put("baseUrl", src.baseUrl)
                                put("enabled", src.enabled)
                                // 显式不导出 token
                            }
                        )
                    }
                }
            )
        }
        val encoded = Base64.encodeToString(root.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "$PREFIX$encoded"
    }

    fun restoreFromBackupCode(context: Context, rawInput: String): Result<SettingsRestoreSummary> = runCatching {
        val trimmed = rawInput.trim()
        require(trimmed.startsWith(PREFIX)) { "剪贴板内容不是有效的 AniBox 备份码" }
        val payload = trimmed.removePrefix(PREFIX)
        val jsonText = String(Base64.decode(payload, Base64.DEFAULT), Charsets.UTF_8)
        val root = JSONObject(jsonText)
        require(root.optInt("v", 0) == 1) { "不支持的备份码版本" }

        val appCtx = context.applicationContext
        val restored = mutableListOf<String>()

        var restoredTheme: ThemeMode? = null
        root.optString("themeMode", "").takeIf { it.isNotBlank() }?.let { key ->
            val mode = ThemeMode.fromKey(key)
            ThemePreferenceStore(appCtx).saveThemeMode(mode)
            restoredTheme = mode
            restored.add("主题")
        }

        root.optJSONObject("uiPerf")?.let { u ->
            UiPerformancePrefStore.update(appCtx) {
                UiPerformanceConfig(
                    mode = UiPerformanceMode.fromKey(u.optString("mode", UiPerformanceMode.AUTO.key)),
                    motionEnabled = u.optBoolean("motionEnabled", true),
                )
            }
            restored.add("界面性能")
        }

        if (root.has("subtitlePreferredLang")) {
            val subStore = SubtitleApiStore(appCtx)
            val cur = subStore.load()
            subStore.save(
                cur.copy(
                    preferredLanguage = SubtitlePreferredLanguage.fromCode(root.optString("subtitlePreferredLang"))
                )
            )
            restored.add("字幕语言")
        }

        var restoredPlayer: PlayerPrefConfig? = null
        root.optJSONObject("player")?.let { p ->
            val mode = HwdecMode.fromKey(p.optString("hwdecMode", HwdecMode.MEDIACODEC_COPY.key))
            val cfg = PlayerPrefConfig(
                defaultShader = ShaderPreset.fromKey(p.optString("defaultShader", ShaderPreset.OFF.key)),
                autoAnimeShaderEnabled = p.optBoolean("autoAnimeShaderEnabled", true),
                hwdecEnabled = mode != HwdecMode.SOFTWARE,
                hwdecMode = mode,
                subtitleScale = p.optDouble("subtitleScale", PlayerPrefConfig.DEFAULT_SUBTITLE_SCALE.toDouble()).toFloat(),
                longPressSpeed = p.optDouble("longPressSpeed", PlayerPrefConfig.DEFAULT_LONG_PRESS_SPEED.toDouble()).toFloat(),
                backgroundAudioEnabled = p.optBoolean("backgroundAudioEnabled", false),
                seekStepSeconds = p.optInt("seekStepSeconds", PlayerPrefConfig.DEFAULT_SEEK_STEP_SECONDS),
                autoPlayNext = p.optBoolean("autoPlayNext", true),
                gesturesEnabled = p.optBoolean("gesturesEnabled", true),
            )
            PlayerPrefStore(appCtx).save(cfg)
            restoredPlayer = cfg
            restored.add("播放设置")
        }

        root.optJSONObject("rating")?.let { r ->
            val arr = r.optJSONArray("enabledSources")
            val sources = buildSet {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i).trim()
                        if (s in ALL_RATING_SOURCES) add(s)
                    }
                }
            }
            RatingDisplayPrefStore.update(appCtx) {
                RatingDisplayConfig(
                    showOnHomeBanner = r.optBoolean("showOnHomeBanner", true),
                    enabledSources = sources,
                )
            }
            restored.add("评分显示")
        }

        root.optJSONObject("danmaku")?.let { d ->
            val dmStore = DanmakuConfigStore(appCtx)
            val cur = dmStore.load()
            val kwArr = d.optJSONArray("blockedKeywords")
            val kws = buildList {
                if (kwArr != null) {
                    for (i in 0 until kwArr.length()) {
                        val k = kwArr.optString(i).trim()
                        if (k.isNotEmpty()) add(k)
                    }
                }
            }
            dmStore.save(
                cur.copy(
                    enabled = d.optBoolean("enabled", cur.enabled),
                    opacity = d.optDouble("opacity", cur.opacity.toDouble()).toFloat(),
                    fontSizeSp = d.optDouble("fontSizeSp", cur.fontSizeSp.toDouble()).toFloat(),
                    scrollDurationSec = d.optDouble("scrollDurationSec", cur.scrollDurationSec),
                    areaRatio = d.optDouble("areaRatio", cur.areaRatio.toDouble()).toFloat(),
                    strokeWidthFactor = d.optDouble("strokeWidthFactor", cur.strokeWidthFactor.toDouble()).toFloat(),
                    showScroll = d.optBoolean("showScroll", cur.showScroll),
                    showTop = d.optBoolean("showTop", cur.showTop),
                    showBottom = d.optBoolean("showBottom", cur.showBottom),
                    dedupEnabled = d.optBoolean("dedupEnabled", cur.dedupEnabled),
                    followSpeed = d.optBoolean("followSpeed", cur.followSpeed),
                    timeOffsetSec = d.optDouble("timeOffsetSec", cur.timeOffsetSec),
                    massiveMode = d.optBoolean("massiveMode", cur.massiveMode),
                    blockColor = d.optBoolean("blockColor", cur.blockColor),
                    blockedKeywords = kws,
                    pipEnabled = d.optBoolean("pipEnabled", cur.pipEnabled),
                )
            )
            restored.add("弹幕样式")
        }

        root.optJSONArray("danmakuCustomSources")?.let { arr ->
            if (arr.length() > 0) {
                val srcStore = DanmakuSourceStore(appCtx)
                val cur = srcStore.load()
                val existingUrls = cur.customSources.map { it.baseUrl.trim() }.toMutableSet()
                val merged = cur.customSources.toMutableList()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("baseUrl").trim()
                    if (url.isNotEmpty() && existingUrls.add(url)) {
                        merged.add(
                            CustomDanmakuSource(
                                name = o.optString("name", "自建弹幕源").ifBlank { "自建弹幕源" },
                                baseUrl = url,
                                enabled = o.optBoolean("enabled", true),
                            )
                        )
                    }
                }
                srcStore.save(cur.copy(customSources = merged))
                restored.add("自定义弹幕源")
            }
        }

        require(restored.isNotEmpty()) { "备份码中不包含可恢复的配置项" }
        SettingsRestoreSummary(
            restoredSections = restored,
            themeMode = restoredTheme,
            playerPrefs = restoredPlayer,
        )
    }
}
