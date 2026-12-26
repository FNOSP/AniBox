package com.anibox.core.player

import android.content.Context
import java.io.File

/**
 * 将 assets/shaders 下的 Anime4K / AMD FSR 着色器解压到应用私有目录，
 * 供 libmpv 的 glsl-shaders 属性通过绝对路径加载。
 */
object ShaderInstaller {
    private const val ASSET_DIR = "shaders"

    fun ensureInstalled(context: Context): File {
        val targetDir = File(context.filesDir, ASSET_DIR)
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        val names = context.assets.list(ASSET_DIR).orEmpty()
        for (name in names) {
            val outFile = File(targetDir, name)
            if (outFile.exists() && outFile.length() > 0L) continue
            context.assets.open("$ASSET_DIR/$name").use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
        return targetDir
    }
}
