package com.anibox.mobile.device

import android.content.Context
import com.anibox.mobile.ui.home.styles.HomeStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class StatusBarTone(val key: String, val displayName: String) {
    AUTO("auto", "跟随主题"),
    LIGHT("light", "浅色图标"),
    DARK("dark", "深色图标");

    companion object {
        fun fromKey(key: String?): StatusBarTone = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

enum class AppOrientationLock(val key: String, val displayName: String) {
    AUTO("auto", "跟随系统"),
    PORTRAIT("portrait", "锁定竖屏"),
    LANDSCAPE("landscape", "锁定横屏");

    companion object {
        fun fromKey(key: String?): AppOrientationLock = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

enum class PlayerSeekBarStyle(val key: String, val displayName: String) {
    WAVY("wavy", "灵动波浪"),
    LIQUID_GLASS("glass", "液态玻璃"),
    CHAPTER("chapter", "章节分段"),
    NEON("neon", "霓虹流光"),
    CAT_EAR("cat", "猫耳专属");

    companion object {
        fun fromKey(key: String?): PlayerSeekBarStyle =
            entries.firstOrNull { it.key == key } ?: LIQUID_GLASS
    }
}

enum class AppContentMode(val key: String, val displayName: String) {
    VIDEO("video", "影视"),
    MUSIC("music", "音乐"),
    NOVEL("novel", "小说");

    companion object {
        fun fromKey(key: String?): AppContentMode =
            entries.firstOrNull { it.key == key } ?: VIDEO
    }
}

enum class ModeSwitchAnimation(val key: String, val displayName: String) {
    CIRCULAR_REVEAL("circular_reveal", "圆形波纹"),
    DEPTH_CROSSFADE("depth_crossfade", "轻景深");

    companion object {
        fun fromKey(key: String?): ModeSwitchAnimation =
            entries.firstOrNull { it.key == key } ?: CIRCULAR_REVEAL
    }
}

enum class NavBarPlacement(val key: String, val displayName: String) {
    AUTO("auto", "自动适配"),
    SIDE_RAIL("side", "左侧边栏"),
    TOP_CAPSULE("top", "顶部胶囊"),
    BOTTOM_PILL("bottom", "底部胶囊");

    companion object {
        fun fromKey(key: String?): NavBarPlacement =
            entries.firstOrNull { it.key == key } ?: AUTO
    }
}

/**
 * 设备级硬件与外壳偏好（仅保存在本机，不随账号跨设备同步）。
 */
data class DeviceShellConfig(
    val homeStyle: HomeStyle = HomeStyle.PORTRAIT_FULL,
    val seekBarStyle: PlayerSeekBarStyle = PlayerSeekBarStyle.LIQUID_GLASS,
    val contentMode: AppContentMode = AppContentMode.VIDEO,
    val modeSwitchAnimation: ModeSwitchAnimation = ModeSwitchAnimation.CIRCULAR_REVEAL,
    val navBarPlacement: NavBarPlacement = NavBarPlacement.AUTO,
    val immersiveFullscreen: Boolean = false,
    val hapticFeedback: Boolean = true,
    val keepScreenAwake: Boolean = false,
    val statusBarTone: StatusBarTone = StatusBarTone.AUTO,
    val orientationLock: AppOrientationLock = AppOrientationLock.AUTO,
    val forceLandscapeInPlayer: Boolean = true,
    val downloadProgressNotifications: Boolean = true,
    val downloadCompleteNotifications: Boolean = true,
)

object DeviceShellPrefStore {
    private const val PREFS_NAME = "anibox_device_shell_prefs"

    private const val KEY_HOME_STYLE = "home_style"
    private const val KEY_SEEK_BAR_STYLE = "seek_bar_style"
    private const val KEY_CONTENT_MODE = "content_mode"
    private const val KEY_MODE_SWITCH_ANIMATION = "mode_switch_animation"
    private const val KEY_NAV_BAR_PLACEMENT = "nav_bar_placement"
    private const val KEY_IMMERSIVE_FULLSCREEN = "immersive_fullscreen"
    private const val KEY_HAPTIC_FEEDBACK = "haptic_feedback"
    private const val KEY_KEEP_SCREEN_AWAKE = "keep_screen_awake"
    private const val KEY_STATUS_BAR_TONE = "status_bar_tone"
    private const val KEY_ORIENTATION_LOCK = "orientation_lock"
    private const val KEY_FORCE_LANDSCAPE_IN_PLAYER = "force_landscape_in_player"
    private const val KEY_DOWNLOAD_PROGRESS_NOTIF = "download_progress_notif"
    private const val KEY_DOWNLOAD_COMPLETE_NOTIF = "download_complete_notif"

    private val _state = MutableStateFlow(DeviceShellConfig())
    val state: StateFlow<DeviceShellConfig> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): DeviceShellConfig {
        if (loaded) return _state.value
        synchronized(this) {
            if (loaded) return _state.value
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val styleName = prefs.getString(KEY_HOME_STYLE, null)
            val homeStyle = HomeStyle.entries.firstOrNull { it.name == styleName } ?: HomeStyle.PORTRAIT_FULL
            val isCarDefault = SystemBarsController.isCarUiMode(context)
            val cfg = DeviceShellConfig(
                homeStyle = homeStyle,
                seekBarStyle = PlayerSeekBarStyle.fromKey(prefs.getString(KEY_SEEK_BAR_STYLE, null)),
                contentMode = AppContentMode.fromKey(prefs.getString(KEY_CONTENT_MODE, null)),
                modeSwitchAnimation = ModeSwitchAnimation.fromKey(prefs.getString(KEY_MODE_SWITCH_ANIMATION, null)),
                navBarPlacement = NavBarPlacement.fromKey(prefs.getString(KEY_NAV_BAR_PLACEMENT, null)),
                immersiveFullscreen = prefs.getBoolean(KEY_IMMERSIVE_FULLSCREEN, isCarDefault),
                hapticFeedback = prefs.getBoolean(KEY_HAPTIC_FEEDBACK, true),
                keepScreenAwake = prefs.getBoolean(KEY_KEEP_SCREEN_AWAKE, false),
                statusBarTone = StatusBarTone.fromKey(prefs.getString(KEY_STATUS_BAR_TONE, null)),
                orientationLock = AppOrientationLock.fromKey(prefs.getString(KEY_ORIENTATION_LOCK, null)),
                forceLandscapeInPlayer = prefs.getBoolean(KEY_FORCE_LANDSCAPE_IN_PLAYER, true),
                downloadProgressNotifications = prefs.getBoolean(KEY_DOWNLOAD_PROGRESS_NOTIF, true),
                downloadCompleteNotifications = prefs.getBoolean(KEY_DOWNLOAD_COMPLETE_NOTIF, true),
            )
            _state.value = cfg
            loaded = true
            return cfg
        }
    }

    fun current(context: Context): DeviceShellConfig = ensureLoaded(context)

    fun update(context: Context, transform: (DeviceShellConfig) -> DeviceShellConfig): DeviceShellConfig {
        val prev = ensureLoaded(context)
        val next = transform(prev)
        if (next == prev) return prev
        _state.value = next
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HOME_STYLE, next.homeStyle.name)
            .putString(KEY_SEEK_BAR_STYLE, next.seekBarStyle.key)
            .putString(KEY_CONTENT_MODE, next.contentMode.key)
            .putString(KEY_MODE_SWITCH_ANIMATION, next.modeSwitchAnimation.key)
            .putString(KEY_NAV_BAR_PLACEMENT, next.navBarPlacement.key)
            .putBoolean(KEY_IMMERSIVE_FULLSCREEN, next.immersiveFullscreen)
            .putBoolean(KEY_HAPTIC_FEEDBACK, next.hapticFeedback)
            .putBoolean(KEY_KEEP_SCREEN_AWAKE, next.keepScreenAwake)
            .putString(KEY_STATUS_BAR_TONE, next.statusBarTone.key)
            .putString(KEY_ORIENTATION_LOCK, next.orientationLock.key)
            .putBoolean(KEY_FORCE_LANDSCAPE_IN_PLAYER, next.forceLandscapeInPlayer)
            .putBoolean(KEY_DOWNLOAD_PROGRESS_NOTIF, next.downloadProgressNotifications)
            .putBoolean(KEY_DOWNLOAD_COMPLETE_NOTIF, next.downloadCompleteNotifications)
            .apply()
        return next
    }
}
