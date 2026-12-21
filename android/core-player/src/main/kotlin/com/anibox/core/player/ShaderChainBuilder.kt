package com.anibox.core.player

import com.anibox.core.model.ShaderPreset
import java.io.File

/**
 * 根据预设档位与本地着色器目录，拼接 libmpv 所需的 glsl-shaders 链。
 * Android/POSIX 平台使用冒号 `:` 作为多文件分隔符。
 */
object ShaderChainBuilder {
    private const val EXTRA_DEBLUR_SHADER = "adaptive_sharpen_RT.glsl"

    fun buildChain(
        shaderDir: File,
        preset: ShaderPreset,
        appendDeblur: Boolean = false,
    ): String {
        if (preset.shaderFiles.isEmpty()) return ""
        val files = preset.shaderFiles.toMutableList()
        if (appendDeblur && !files.contains(EXTRA_DEBLUR_SHADER)) {
            val extra = File(shaderDir, EXTRA_DEBLUR_SHADER)
            if (extra.isFile) {
                files += EXTRA_DEBLUR_SHADER
            }
        }
        return files
            .map { File(shaderDir, it).absolutePath }
            .joinToString(":")
    }
}
