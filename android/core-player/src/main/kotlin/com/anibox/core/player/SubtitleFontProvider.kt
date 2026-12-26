package com.anibox.core.player

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 复用系统自带中文字体作为 libass/mpv 的字幕与弹幕字体（零 APK 体积增加）。
 * Android 版 libmpv 通常没有 fontconfig，必须显式提供 sub-fonts-dir + subfont.ttf。
 */
object SubtitleFontProvider {
    private const val TAG = "AniBoxPlayer"
    private const val FONT_DIR_NAME = "fonts"

    private val CANDIDATES = listOf(
        "/system/fonts/NotoSansCJKsc-Regular.ttf" to "NotoSansCJKsc-Regular.ttf",
        "/system/fonts/NotoSansSC-Regular.otf" to "NotoSansSC-Regular.otf",
        "/system/fonts/NotoSansSC-Bold.otf" to "NotoSansSC-Bold.otf",
        "/system/fonts/NotoSansCJK-Regular.ttc" to "NotoSansCJK-Regular.ttc",
        "/system/fonts/DroidSansFallback.ttf" to "DroidSansFallback.ttf",
    )

    data class FontResult(
        val configDir: File,
        val fontsDir: File,
        val fontsConf: File,
        val fontFamily: String,
    )

    fun ensureFontReady(context: Context): FontResult {
        val configDir = File(context.filesDir, "mpv").apply { mkdirs() }
        val fontsDir = File(configDir, FONT_DIR_NAME).apply { mkdirs() }
        val fallbackTarget = File(configDir, "subfont.ttf")
        val fontsConf = File(configDir, "fonts.conf")

        // 写入最小 fontconfig 配置，让 libass 直接扫描系统字体与应用字体目录
        fontsConf.writeText(
            """
            <?xml version="1.0"?>
            <!DOCTYPE fontconfig SYSTEM "fonts.dtd">
            <fontconfig>
                <dir>${fontsDir.absolutePath}</dir>
                <dir>/system/fonts</dir>
                <cachedir>${File(context.cacheDir, "fontconfig").apply { mkdirs() }.absolutePath}</cachedir>
            </fontconfig>
            """.trimIndent()
        )

        var copiedCount = 0
        var chosenFamily = "Noto Sans CJK SC"
        for ((srcPath, fileName) in CANDIDATES) {
            val srcFile = File(srcPath)
            if (!srcFile.isFile) continue
            val dstFile = File(fontsDir, fileName)
            runCatching {
                if (!dstFile.exists() || dstFile.length() != srcFile.length()) {
                    srcFile.copyTo(dstFile, overwrite = true)
                }
                if (copiedCount == 0 && (!fallbackTarget.exists() || fallbackTarget.length() != srcFile.length())) {
                    srcFile.copyTo(fallbackTarget, overwrite = true)
                    chosenFamily = when {
                        fileName.contains("NotoSansCJK", ignoreCase = true) -> "Noto Sans CJK SC"
                        fileName.contains("NotoSansSC", ignoreCase = true) -> "Noto Sans SC"
                        fileName.contains("DroidSansFallback", ignoreCase = true) -> "Droid Sans Fallback"
                        else -> "sans-serif"
                    }
                }
                copiedCount++
                Log.i(TAG, "subtitle font ready: $srcPath (${srcFile.length() / 1024} KB)")
            }.onFailure { err ->
                Log.w(TAG, "copy subtitle font failed: ${err.message}")
            }
            if (copiedCount >= 1) break
        }

        return FontResult(
            configDir = configDir,
            fontsDir = fontsDir,
            fontsConf = fontsConf,
            fontFamily = if (copiedCount > 0) chosenFamily else "sans-serif",
        )
    }
}
