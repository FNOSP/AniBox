package com.anibox.mobile.device

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.Surface
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

enum class DeviceFormFactor {
    /** 手机（自然方向竖屏且 smallestScreenWidthDp < 600） */
    PHONE,
    /** 平板 / 折叠屏大屏（smallestScreenWidthDp >= 600 且非车机） */
    TABLET,
    /** 车机 / 原生固定横屏座舱（UI_MODE_TYPE_CAR 或自然方向横屏且 sw < 600） */
    CAR,
}

/**
 * 窗口系统栏、全屏沉浸与三端（手机 / 平板 / 车机）播放屏幕方向统一控制器：
 * - 解决高版本 Android 11+ 车机无法依赖外部工具强开沉浸的问题；
 * - 通过 Display.rotation + Configuration.orientation 反推物理自然方向，
 *   100% 区分「真车机原生横屏」与「手机临时旋成的横屏」，杜绝手机横屏误判；
 * - 统一收口点播与直播播放器的进入方向决策和退出恢复逻辑。
 */
object SystemBarsController {

    /** 系统是否声明为车载座舱模式（Android Automotive OS / 标准车机 ROM） */
    fun isCarUiMode(context: Context): Boolean {
        val uiModeType = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        return uiModeType == Configuration.UI_MODE_TYPE_CAR
    }

    /** 推断当前屏幕物理自然方向（ROTATION_0 时）是否为横屏 */
    fun isNaturalLandscape(activity: Activity): Boolean {
        val cfg = activity.resources.configuration
        @Suppress("DEPRECATION")
        val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display?.rotation ?: Surface.ROTATION_0
        } else {
            activity.windowManager.defaultDisplay?.rotation ?: Surface.ROTATION_0
        }
        val rotated90 = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val currentLandscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (rotated90) !currentLandscape else currentLandscape
    }

    /** 精准区分手机 / 平板 / 车机，避免手机横屏播放时被误判成车机或平板 */
    fun resolveFormFactor(activity: Activity): DeviceFormFactor {
        if (isCarUiMode(activity)) return DeviceFormFactor.CAR
        val cfg = activity.resources.configuration
        if (cfg.smallestScreenWidthDp >= 600) return DeviceFormFactor.TABLET
        val naturalLandscape = isNaturalLandscape(activity)
        val longestDp = maxOf(cfg.screenWidthDp, cfg.screenHeightDp)
        if (naturalLandscape && longestDp >= 600) {
            return DeviceFormFactor.CAR
        }
        return DeviceFormFactor.PHONE
    }

    /**
     * 判断宿主非播放界面是否应偏好横屏/自由方向（不强制竖屏）：
     * - 车机、平板及用户手动锁定横屏时返回 true；
     * - 手机（即使刚退出横屏播放器）稳定返回 false。
     */
    fun shouldPreferLandscapeHost(activity: Activity): Boolean {
        val pref = DeviceShellPrefStore.ensureLoaded(activity)
        if (pref.orientationLock == AppOrientationLock.LANDSCAPE) return true
        return resolveFormFactor(activity) != DeviceFormFactor.PHONE
    }

    /**
     * 三端统一播放方向决策：
     * - 手动旋转覆盖最高优先（手机/平板顶栏旋转按钮）；
     * - 车机：开启自动横屏时锁定横屏，绝不因竖屏短剧扭转车机屏幕；关闭时跟随车机当前方向；
     * - 手机 & 平板：
     *   - 开启「播放时自动横屏」（默认开启）：常规影视与直播一进播放器立即横屏（不再干等首帧解码）；
     *     若解码确认视频本身为竖屏（videoHeight > videoWidth）或直链竖屏短剧，自动切竖屏满屏观看；
     *   - 关闭「播放时自动横屏」：返回 UNSPECIFIED 跟随当前握持与系统感应，同时保留手动旋转按钮。
     */
    fun resolvePlayerOrientation(
        formFactor: DeviceFormFactor,
        autoLandscape: Boolean,
        manualPortraitOverride: Boolean?,
        preferPortraitInitial: Boolean = false,
        videoWidth: Int = 0,
        videoHeight: Int = 0,
        isLive: Boolean = false,
    ): Int {
        if (manualPortraitOverride != null) {
            return if (manualPortraitOverride) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }

        if (formFactor == DeviceFormFactor.CAR) {
            return if (autoLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }

        if (!autoLandscape) {
            return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        if (isLive) {
            return ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        if (videoWidth > 0 && videoHeight > 0) {
            return if (videoHeight > videoWidth) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }

        return if (preferPortraitInitial) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    /** 退出点播 / 直播播放器时统一恢复宿主窗口常亮、亮度、沉浸状态与屏幕方向 */
    fun restoreHostWindowAfterPlayer(
        activity: Activity,
        resetBrightness: Boolean = true,
    ) {
        val win = activity.window ?: return
        val shellPref = DeviceShellPrefStore.ensureLoaded(activity)
        if (!shellPref.keepScreenAwake) {
            win.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if (resetBrightness) {
            val lp = win.attributes
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            win.attributes = lp
        }
        applySystemBars(
            activity = activity,
            immersive = shellPref.immersiveFullscreen,
        )
        val formFactor = resolveFormFactor(activity)
        activity.requestedOrientation = when (shellPref.orientationLock) {
            AppOrientationLock.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            AppOrientationLock.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            AppOrientationLock.AUTO -> when (formFactor) {
                DeviceFormFactor.CAR, DeviceFormFactor.TABLET -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                DeviceFormFactor.PHONE -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
    }

    /** 启用 Edge-to-Edge 与挖孔屏全屏延伸（Activity.onCreate 时调用一次） */
    fun prepareEdgeToEdgeWindow(activity: Activity) {
        val window = activity.window ?: return
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            window.attributes = lp
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
    }

    /**
     * 应用系统栏沉浸状态与图标反色：
     * - immersive = true：隐藏状态栏与导航栏，边缘滑动临时呼出；
     * - immersive = false：恢复系统栏显示并保留透明 Edge-to-Edge 延展。
     */
    fun applySystemBars(
        activity: Activity,
        immersive: Boolean,
        lightStatusBarIcons: Boolean? = null,
        lightNavBarIcons: Boolean? = null,
    ) {
        val window = activity.window ?: return
        val decor = window.decorView
        val controller = WindowCompat.getInsetsController(window, decor)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        if (lightStatusBarIcons != null) {
            controller.isAppearanceLightStatusBars = lightStatusBarIcons
        }
        if (lightNavBarIcons != null) {
            controller.isAppearanceLightNavigationBars = lightNavBarIcons
        }

        if (immersive) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }

        // Android 10 及以下同步设置传统可见性标志，确保老车机系统（Android 8.1/9/10）同样可靠沉浸
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (immersive) {
                flags = flags or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                if (lightStatusBarIcons == true) {
                    flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                }
                if (lightNavBarIcons == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                }
            }
            decor.systemUiVisibility = flags
        }
    }
}
