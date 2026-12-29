package com.anibox.mobile.ui.music.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 手机端音乐全屏播放器样式枚举：
 * - [NAMIDA]：完整复刻 `namidaco/namida`（封面外圈可视化动效、波形进度条、原地毛玻璃歌词覆盖层、圆形发光主控键、Sound Control 10段均衡器）
 * - [YUMA]：完整复刻 `MuwMx/YumaPlayer`（Card Cover + Full-Bleed 双布局、真彩 32dp 封面光晕、星尘/像素/标准三进度条、88dp 玻璃胶囊主控、3-Tier 景深歌词页 + 悬浮控制岛、沉浸队列抽屉）
 */
enum class MusicPlayerStyle(val id: String, val displayName: String, val subtitle: String) {
    NAMIDA("namida", "Namida", "波形进度条与封面外圈可视化动效"),
    YUMA("yuma", "YumaPlayer", "真彩封面光晕与 88dp 玻璃胶囊"),
    ;

    fun toggled(): MusicPlayerStyle = if (this == NAMIDA) YUMA else NAMIDA

    companion object {
        fun fromId(raw: String?): MusicPlayerStyle = entries.firstOrNull { it.id == raw } ?: NAMIDA
    }
}

enum class YumaPlayerBgStyle(val id: String, val label: String) {
    GRADIENT("gradient", "深邃渐变"),
    BLUR("blur", "封面模糊"),
    LIVE("live", "动态流光"),
    ;

    companion object {
        fun fromId(raw: String?): YumaPlayerBgStyle = entries.firstOrNull { it.id == raw } ?: GRADIENT
    }
}

enum class YumaSliderStyle(val id: String, val label: String) {
    STARDUST("stardust", "星尘"),
    PIXEL("pixel", "像素"),
    STANDARD("standard", "极简"),
    ;

    companion object {
        fun fromId(raw: String?): YumaSliderStyle = entries.firstOrNull { it.id == raw } ?: STARDUST
    }
}

/**
 * 1:1 对应 `namidaco/namida` 中 `effects.visualizers.dart` 的 `aroundArtwork` 封面外圈动效模式：
 * - [OUTLINE_AND_GLOW]：默认开启，同时绘制沿封面圆角法线发射的放射频谱细柱（`_OutlinePainter`）与呼吸彩光（`_GlowPainter`）
 * - [OUTLINE]：仅环绕封面圆角矩形四边放射频谱细柱（`_OutlinePainter`）
 * - [BEAT_RINGS]：节拍向外扩散的 6 层圆角波纹环（`_BeatRingsPainter`）
 * - [GLOW]：随电平与节拍呼吸膨胀的柔和圆角外光晕（`_GlowPainter`）
 * - [REACTIVE_PARTICLES]：节拍从封面四边爆发飘散的辉光粒子（`_ReactiveParticlesPainter`）
 * - [ALL_COMBO]：放射频谱 + 节拍波纹 + 呼吸光晕 + 粒子全开
 * - [OFF]：关闭封面外圈动效
 */
enum class NamidaVisualizerStyle(val id: String, val label: String) {
    OUTLINE_AND_GLOW("outline_glow", "频谱与光晕"),
    OUTLINE("outline", "放射频谱"),
    BEAT_RINGS("beat_rings", "节拍波纹"),
    GLOW("glow", "呼吸光晕"),
    REACTIVE_PARTICLES("particles", "节拍粒子"),
    ALL_COMBO("all", "炫彩全开"),
    OFF("off", "关闭"),
    ;

    fun next(): NamidaVisualizerStyle {
        val list = entries
        return list[(ordinal + 1) % list.size]
    }

    companion object {
        fun fromId(raw: String?): NamidaVisualizerStyle =
            entries.firstOrNull { it.id == raw } ?: OUTLINE_AND_GLOW
    }
}

/**
 * 首页在线推荐与榜单使用的音乐软件源（对应 NAS 服务端 `/api/v1/music-online/search?source=...`）。
 */
enum class MusicOnlineFeedSource(val id: String, val label: String) {
    NETEASE("netease", "网易云"),
    TENCENT("tencent", "QQ音乐"),
    KUGOU("kugou", "酷狗"),
    KUWO("kuwo", "酷我"),
    MIGU("migu", "咪咕"),
    ALL("all", "全平台"),
    ;

    companion object {
        fun fromId(raw: String?): MusicOnlineFeedSource =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() } ?: NETEASE
    }
}

/**
 * 手机端音乐主页界面模式：
 * - [AUTO]：按 Web 端在线音乐源是否开启自动选择；
 * - [FN_NATIVE]：强制展示 1:1 复刻飞牛音乐原版主页；
 * - [ONLINE]：强制展示在线源多源音乐主页。
 */
enum class MusicHomeMode(val id: String, val label: String) {
    AUTO("auto", "自动"),
    FN_NATIVE("fn_native", "飞牛原版"),
    ONLINE("online", "在线源"),
    ;

    companion object {
        fun fromId(raw: String?): MusicHomeMode =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() } ?: FN_NATIVE
    }
}

/**
 * 音乐通知栏控件 UI 皮肤样式（全部单层原生融合，零套娃外框，统一在「设置 → 设备与交互 → 系统通知」中切换）：
 * - [CLEAN_ADAPTIVE]：清透融合（默认），透明无框直接融入系统外层卡片，日夜双色自动适配，歌名满宽不截断；
 * - [COLORIZED_ALBUM]：专辑染色，播放时整张外层通知卡片跟随专辑封面深邃取色无缝一体着色；
 * - [SYSTEM_NATIVE]：系统原生 MediaStyle 媒体卡片。
 */
enum class MusicNotificationStyle(val id: String, val label: String) {
    CLEAN_ADAPTIVE("clean_adaptive", "清透融合"),
    COLORIZED_ALBUM("colorized_album", "专辑染色"),
    SYSTEM_NATIVE("system_native", "系统原生"),
    ;

    companion object {
        fun fromId(raw: String?): MusicNotificationStyle = when (raw?.trim()?.lowercase()) {
            "clean_adaptive", "frosted_light" -> CLEAN_ADAPTIVE
            "colorized_album", "glass_aurora" -> COLORIZED_ALBUM
            "system_native" -> SYSTEM_NATIVE
            else -> CLEAN_ADAPTIVE
        }
    }
}

data class MusicPlayerUiSettings(
    val playerStyle: MusicPlayerStyle = MusicPlayerStyle.NAMIDA,
    // YumaPlayer 完整播放器视觉定制项（对齐 CustomizationMenuContent.kt + ShowLyricsPlayerControlsKey）
    val yumaImmersiveMode: Boolean = false,
    val yumaBgStyle: YumaPlayerBgStyle = YumaPlayerBgStyle.GRADIENT,
    val yumaSliderStyle: YumaSliderStyle = YumaSliderStyle.STARDUST,
    val yumaCoverGlow: Boolean = true,
    val yumaInlineLyrics: Boolean = true,
    val yumaShowCodecBadge: Boolean = true,
    val yumaLyricsBlur: Boolean = true,
    val yumaLyricsTranslation: Boolean = true,
    val yumaLyricsCentered: Boolean = false,
    val yumaLyricsShowControls: Boolean = true,
    val yumaLyricsOffsetMs: Int = 0,
    // Namida 完整播放器偏好项
    val namidaLyricsOverlayEnabled: Boolean = false,
    val namidaDisplayRemainingTime: Boolean = false,
    val namidaDisplayAudioInfo: Boolean = true,
    val namidaShowWaveform: Boolean = true,
    val namidaVisualizerStyle: NamidaVisualizerStyle = NamidaVisualizerStyle.OUTLINE_AND_GLOW,
    // 首页每日推荐与榜单当前选中的音乐软件源
    val onlineFeedSource: MusicOnlineFeedSource = MusicOnlineFeedSource.NETEASE,
    // 音乐主页界面模式（默认初次打开为原版飞牛界面，在线模式需手动同意条款后开启）
    val homeMode: MusicHomeMode = MusicHomeMode.FN_NATIVE,
    // 是否已阅读并手动确认「在线音乐模式免责声明」条款
    val onlineModeTermsAccepted: Boolean = false,
    // 音乐通知栏控件皮肤样式（清透融合 / 专辑染色 / 系统原生）
    val notificationStyle: MusicNotificationStyle = MusicNotificationStyle.CLEAN_ADAPTIVE,
)

/**
 * 音乐播放器视觉偏好与双样式切换持久化存储（跨页全局响应式同步）。
 */
object MusicUiPreferences {
    private const val PREFS_NAME = "anibox_music_ui_prefs"
    private const val KEY_PLAYER_STYLE = "player_style"
    private const val KEY_YUMA_IMMERSIVE = "yuma_immersive"
    private const val KEY_YUMA_BG_STYLE = "yuma_bg_style"
    private const val KEY_YUMA_SLIDER_STYLE = "yuma_slider_style"
    private const val KEY_YUMA_COVER_GLOW = "yuma_cover_glow"
    private const val KEY_YUMA_INLINE_LYRICS = "yuma_inline_lyrics"
    private const val KEY_YUMA_CODEC_BADGE = "yuma_codec_badge"
    private const val KEY_YUMA_LYRICS_BLUR = "yuma_lyrics_blur"
    private const val KEY_YUMA_LYRICS_TRANS = "yuma_lyrics_trans"
    private const val KEY_YUMA_LYRICS_CENTER = "yuma_lyrics_center"
    private const val KEY_YUMA_LYRICS_CONTROLS = "yuma_lyrics_controls"
    private const val KEY_YUMA_LYRICS_OFFSET = "yuma_lyrics_offset"
    private const val KEY_NAMIDA_LYRICS_OVERLAY = "namida_lyrics_overlay"
    private const val KEY_NAMIDA_REMAINING_TIME = "namida_remaining_time"
    private const val KEY_NAMIDA_AUDIO_INFO = "namida_audio_info"
    private const val KEY_NAMIDA_WAVEFORM = "namida_waveform"
    private const val KEY_NAMIDA_VISUALIZER = "namida_visualizer"
    private const val KEY_ONLINE_FEED_SOURCE = "online_feed_source"
    private const val KEY_HOME_MODE = "home_mode"
    private const val KEY_ONLINE_TERMS_ACCEPTED = "online_mode_terms_accepted"
    private const val KEY_NOTIFICATION_STYLE = "notification_style"

    @Volatile
    private var initialized = false

    private val _settings = MutableStateFlow(MusicPlayerUiSettings())
    val settings: StateFlow<MusicPlayerUiSettings> = _settings.asStateFlow()

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _settings.value = MusicPlayerUiSettings(
                playerStyle = MusicPlayerStyle.fromId(sp.getString(KEY_PLAYER_STYLE, MusicPlayerStyle.NAMIDA.id)),
                yumaImmersiveMode = sp.getBoolean(KEY_YUMA_IMMERSIVE, false),
                yumaBgStyle = YumaPlayerBgStyle.fromId(sp.getString(KEY_YUMA_BG_STYLE, YumaPlayerBgStyle.GRADIENT.id)),
                yumaSliderStyle = YumaSliderStyle.fromId(sp.getString(KEY_YUMA_SLIDER_STYLE, YumaSliderStyle.STARDUST.id)),
                yumaCoverGlow = sp.getBoolean(KEY_YUMA_COVER_GLOW, true),
                yumaInlineLyrics = sp.getBoolean(KEY_YUMA_INLINE_LYRICS, true),
                yumaShowCodecBadge = sp.getBoolean(KEY_YUMA_CODEC_BADGE, true),
                yumaLyricsBlur = sp.getBoolean(KEY_YUMA_LYRICS_BLUR, true),
                yumaLyricsTranslation = sp.getBoolean(KEY_YUMA_LYRICS_TRANS, true),
                yumaLyricsCentered = sp.getBoolean(KEY_YUMA_LYRICS_CENTER, false),
                yumaLyricsShowControls = sp.getBoolean(KEY_YUMA_LYRICS_CONTROLS, true),
                yumaLyricsOffsetMs = sp.getInt(KEY_YUMA_LYRICS_OFFSET, 0),
                namidaLyricsOverlayEnabled = sp.getBoolean(KEY_NAMIDA_LYRICS_OVERLAY, false),
                namidaDisplayRemainingTime = sp.getBoolean(KEY_NAMIDA_REMAINING_TIME, false),
                namidaDisplayAudioInfo = sp.getBoolean(KEY_NAMIDA_AUDIO_INFO, true),
                namidaShowWaveform = sp.getBoolean(KEY_NAMIDA_WAVEFORM, true),
                namidaVisualizerStyle = NamidaVisualizerStyle.fromId(
                    sp.getString(KEY_NAMIDA_VISUALIZER, NamidaVisualizerStyle.OUTLINE_AND_GLOW.id),
                ),
                onlineFeedSource = MusicOnlineFeedSource.fromId(
                    sp.getString(KEY_ONLINE_FEED_SOURCE, MusicOnlineFeedSource.NETEASE.id),
                ),
                homeMode = MusicHomeMode.fromId(
                    sp.getString(KEY_HOME_MODE, MusicHomeMode.FN_NATIVE.id),
                ),
                onlineModeTermsAccepted = sp.getBoolean(KEY_ONLINE_TERMS_ACCEPTED, false),
                notificationStyle = MusicNotificationStyle.fromId(
                    sp.getString(KEY_NOTIFICATION_STYLE, MusicNotificationStyle.CLEAN_ADAPTIVE.id),
                ),
            )
            initialized = true
        }
    }

    fun update(context: Context, transform: (MusicPlayerUiSettings) -> MusicPlayerUiSettings) {
        ensureLoaded(context)
        val next = transform(_settings.value)
        _settings.value = next
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putString(KEY_PLAYER_STYLE, next.playerStyle.id)
            .putBoolean(KEY_YUMA_IMMERSIVE, next.yumaImmersiveMode)
            .putString(KEY_YUMA_BG_STYLE, next.yumaBgStyle.id)
            .putString(KEY_YUMA_SLIDER_STYLE, next.yumaSliderStyle.id)
            .putBoolean(KEY_YUMA_COVER_GLOW, next.yumaCoverGlow)
            .putBoolean(KEY_YUMA_INLINE_LYRICS, next.yumaInlineLyrics)
            .putBoolean(KEY_YUMA_CODEC_BADGE, next.yumaShowCodecBadge)
            .putBoolean(KEY_YUMA_LYRICS_BLUR, next.yumaLyricsBlur)
            .putBoolean(KEY_YUMA_LYRICS_TRANS, next.yumaLyricsTranslation)
            .putBoolean(KEY_YUMA_LYRICS_CENTER, next.yumaLyricsCentered)
            .putBoolean(KEY_YUMA_LYRICS_CONTROLS, next.yumaLyricsShowControls)
            .putInt(KEY_YUMA_LYRICS_OFFSET, next.yumaLyricsOffsetMs)
            .putBoolean(KEY_NAMIDA_LYRICS_OVERLAY, next.namidaLyricsOverlayEnabled)
            .putBoolean(KEY_NAMIDA_REMAINING_TIME, next.namidaDisplayRemainingTime)
            .putBoolean(KEY_NAMIDA_AUDIO_INFO, next.namidaDisplayAudioInfo)
            .putBoolean(KEY_NAMIDA_WAVEFORM, next.namidaShowWaveform)
            .putString(KEY_NAMIDA_VISUALIZER, next.namidaVisualizerStyle.id)
            .putString(KEY_ONLINE_FEED_SOURCE, next.onlineFeedSource.id)
            .putString(KEY_HOME_MODE, next.homeMode.id)
            .putBoolean(KEY_ONLINE_TERMS_ACCEPTED, next.onlineModeTermsAccepted)
            .putString(KEY_NOTIFICATION_STYLE, next.notificationStyle.id)
            .apply()
    }

    fun setHomeMode(context: Context, mode: MusicHomeMode) {
        update(context) { it.copy(homeMode = mode) }
    }

    fun acceptOnlineModeTerms(context: Context) {
        update(context) { it.copy(onlineModeTermsAccepted = true) }
    }

    fun acceptOnlineModeTermsAndEnableOnline(context: Context) {
        update(context) { it.copy(onlineModeTermsAccepted = true, homeMode = MusicHomeMode.ONLINE) }
    }

    fun setNotificationStyle(context: Context, style: MusicNotificationStyle) {
        update(context) { it.copy(notificationStyle = style) }
    }

    fun toggleHomeMode(context: Context, currentlyShowingOnline: Boolean): MusicHomeMode {
        val target = if (currentlyShowingOnline) MusicHomeMode.FN_NATIVE else MusicHomeMode.ONLINE
        setHomeMode(context, target)
        return target
    }

    fun setOnlineFeedSource(context: Context, source: MusicOnlineFeedSource) {
        update(context) { it.copy(onlineFeedSource = source) }
    }

    fun setPlayerStyle(context: Context, style: MusicPlayerStyle) {
        update(context) { it.copy(playerStyle = style) }
    }

    fun togglePlayerStyle(context: Context): MusicPlayerStyle {
        var result = MusicPlayerStyle.NAMIDA
        update(context) {
            result = it.playerStyle.toggled()
            it.copy(playerStyle = result)
        }
        return result
    }
}
