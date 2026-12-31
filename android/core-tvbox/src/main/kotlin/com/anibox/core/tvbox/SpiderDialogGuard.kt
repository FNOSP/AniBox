package com.anibox.core.tvbox

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import java.lang.reflect.Proxy

/**
 * 第三方 TVBox spider.jar 防骚扰弹窗守卫：
 * 部分免费公开 spider.jar（如饭太硬等）会在初始化或搜源时，通过反射顶层 Activity
 * 强制弹出「谨防上当受骗 / 免费接口勿付费」等传统 AlertDialog 遮挡界面。
 * 本守卫在窗口失焦或插件初始化后瞬时检查非宿主窗口，命中关键词即静默关闭。
 */
object SpiderDialogGuard {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var toastHookInstalled = false
    private val BLOCK_KEYWORDS = listOf(
        "上当",
        "受骗",
        "谨防",
        "倒卖",
        "切勿付费",
        "免费接口",
        "付费购买",
        "饭太硬",
        "弹幕暂不可用",
        "x86 架构",
        "x86架构",
    )

    /**
     * 轻量拦截第三方 spider.jar 弹出的骚扰 Toast（如「当前设备为 x86 架构，弹幕暂不可用」「谨防上当受骗」等），
     * 其他正常 Toast 100% 透传；若系统限制反射则静默忽略，不影响稳定性。
     */
    fun installToastFilter() {
        if (toastHookInstalled) return
        synchronized(this) {
            if (toastHookInstalled) return
            toastHookInstalled = true
            runCatching {
                val getService = Toast::class.java.getDeclaredMethod("getService").apply { isAccessible = true }
                val rawService = getService.invoke(null) ?: return
                val serviceField = Toast::class.java.getDeclaredField("sService").apply { isAccessible = true }
                val iface = serviceField.type
                val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
                    if (method.name.startsWith("enqueueToast")) {
                        val hit = args.orEmpty().any { arg ->
                            val s = arg?.toString().orEmpty()
                            s.isNotBlank() && BLOCK_KEYWORDS.any { s.contains(it, ignoreCase = true) }
                        }
                        if (hit) {
                            return@newProxyInstance if (method.returnType == Boolean::class.javaPrimitiveType) false else null
                        }
                    }
                    if (args == null) method.invoke(rawService) else method.invoke(rawService, *args)
                }
                serviceField.set(null, proxy)
            }
        }
    }

    fun dismissSpamDialogsIfAny(hostActivity: Activity?) {
        val hostDecor = hostActivity?.window?.decorView
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val getInstance = wmgClass.getMethod("getInstance")
            val wmg = getInstance.invoke(null) ?: return
            val viewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val views = (viewsField.get(wmg) as? List<View>)?.toList().orEmpty()
            for (root in views) {
                if (root === hostDecor) continue
                val collectedText = StringBuilder()
                collectTexts(root, collectedText)
                val fullText = collectedText.toString()
                if (fullText.isNotBlank() && BLOCK_KEYWORDS.any { fullText.contains(it) }) {
                    // 优先隐藏避免闪烁，再点击按钮或直接从 WindowManager 移除
                    root.visibility = View.GONE
                    val clicked = clickAnyButton(root)
                    if (!clicked) {
                        runCatching {
                            val wm = root.context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                            wm?.removeViewImmediate(root)
                        }
                    }
                }
            }
        }
    }

    /**
     * 在 spider.jar 刚初始化后的 2 秒窗口期内做几次轻量检测，防止延迟 post 弹出的防倒卖弹窗。
     */
    fun scheduleShortSweep(hostActivity: Activity? = null) {
        val delays = longArrayOf(80L, 250L, 600L, 1200L, 2000L)
        delays.forEach { d ->
            mainHandler.postDelayed({ dismissSpamDialogsIfAny(hostActivity) }, d)
        }
    }

    private fun collectTexts(view: View, out: StringBuilder) {
        if (view is TextView) {
            val t = view.text?.toString().orEmpty()
            if (t.isNotBlank()) out.append(t).append(' ')
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectTexts(view.getChildAt(i), out)
            }
        }
    }

    private fun clickAnyButton(view: View): Boolean {
        if (view is Button && view.isClickable) {
            return view.performClick()
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (clickAnyButton(view.getChildAt(i))) return true
            }
        }
        return false
    }
}
