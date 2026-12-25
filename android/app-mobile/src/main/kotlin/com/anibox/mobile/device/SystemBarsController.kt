package com.anibox.mobile.device

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 窗口系统栏与全屏沉浸统一控制器（兼容 Android 8–16 手机、平板与高版本车机）：
 * - 解决高版本 Android 11+ 车机无法再依赖外部工具修改 policy_control 强开沉浸的痛点；
 * - 统一在应用内通过原生 WindowInsetsControllerCompat 控制状态栏与导航栏显隐，
 *   开启沉浸时采用 BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE（边缘轻滑临时呼出后自动收回），
 *   并配置 SHORT_EDGES 挖孔延伸，确保异形屏与车机宽屏不留黑边；
 * - 提供车机 / 宽横屏设备识别，避免播放器退出时误将车机窗口强行拗回竖屏。
 */
object SystemBarsController {

    /** 系统是否声明为车载座舱模式（Android Automotive OS / 标准车机 ROM） */
    fun isCarUiMode(context: Context): Boolean {
        val uiModeType = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        return uiModeType == Configuration.UI_MODE_TYPE_CAR
    }

    /**
     * 判断当前设备是否属于车机、平板或用户已锁定横屏的宽横屏环境：
     * 避免 1920x720 / 1280x720 / 1920x1080@320dpi 等 smallestScreenWidthDp < 600 的车机
     * 在进入或退出播放器时被误判为竖屏手机并强行锁定 SCREEN_ORIENTATION_PORTRAIT。
     */
    fun shouldPreferLandscapeHost(activity: Activity): Boolean {
        val cfg = activity.resources.configuration
        val pref = DeviceShellPrefStore.ensureLoaded(activity)
        if (pref.orientationLock == AppOrientationLock.LANDSCAPE) return true
        if (isCarUiMode(activity)) return true
        if (cfg.smallestScreenWidthDp >= 600) return true
        val isNaturalWideLandscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            cfg.screenWidthDp >= 600 &&
            cfg.screenWidthDp > cfg.screenHeightDp
        return isNaturalWideLandscape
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
