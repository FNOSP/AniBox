package com.anibox.core.player

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

enum class MpvRenderBackend(
    val vo: String,
    val gpuApi: String,
    val displayName: String,
) {
    VULKAN(
        vo = "gpu-next",
        gpuApi = "vulkan",
        displayName = "Vulkan (gpu-next)",
    ),
    OPENGL(
        vo = "gpu-next",
        gpuApi = "opengl",
        displayName = "OpenGL ES (gpu-next)",
    ),
    OPENGL_LEGACY(
        vo = "gpu",
        gpuApi = "opengl",
        displayName = "OpenGL ES (gpu)",
    );

    companion object {
        fun detectPreferred(context: Context): MpvRenderBackend {
            // Android / 模拟器 Vulkan 翻译层在 gpu-next + Anime4K 下易触发 FBO 紫屏，
            // vo=gpu 在 API 32 (MuMu) 上实测会出现解码/渲染花屏马赛克；
            // 统一默认走 OpenGL ES (gpu-next) + rgba8 + opengl-pbo=no，兼顾 Anime4K 性能与零花屏/零紫屏。
            return OPENGL
        }
    }
}
