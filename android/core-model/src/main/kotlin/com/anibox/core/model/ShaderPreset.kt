package com.anibox.core.model

import kotlinx.serialization.Serializable

/**
 * 移动端 / TV 端共享的动漫超分与画质增强预设档位。
 * shaderFiles 顺序即 libmpv glsl-shaders 的执行链顺序。
 */
@Serializable
enum class ShaderPreset(
    val key: String,
    val displayName: String,
    val shaderFiles: List<String>,
    val tvRecommended: Boolean,
) {
    OFF(
        key = "off",
        displayName = "关闭超分",
        shaderFiles = emptyList(),
        tvRecommended = true,
    ),
    SHARPEN_LIGHT(
        key = "sharpen_light",
        displayName = "自适应锐化（极轻）",
        shaderFiles = listOf("adaptive_sharpen_RT.glsl"),
        tvRecommended = true,
    ),
    FSR_LIGHT(
        key = "fsr_light",
        displayName = "AMD FSR（轻量）",
        shaderFiles = listOf("AMD_FSR_EASU_rgb_RT.glsl"),
        tvRecommended = true,
    ),
    A4K_FAST_A(
        key = "a4k_fast_a",
        displayName = "Anime4K Fast",
        shaderFiles = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_S.glsl",
            "Anime4K_Upscale_CNN_x2_S.glsl",
        ),
        tvRecommended = true,
    ),
    A4K_SOFT_B(
        key = "a4k_soft_b",
        displayName = "Anime4K 柔和（新番）",
        shaderFiles = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_Soft_M.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
        ),
        tvRecommended = false,
    ),
    A4K_PURE_C(
        key = "a4k_pure_c",
        displayName = "Anime4K 纯净放大",
        shaderFiles = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
        ),
        tvRecommended = true,
    ),
    A4K_DENOISE(
        key = "a4k_denoise",
        displayName = "Anime4K 去噪（老番）",
        shaderFiles = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Upscale_Denoise_CNN_x2_M.glsl",
        ),
        tvRecommended = false,
    ),
    A4K_BALANCED_A(
        key = "a4k_balanced_a",
        displayName = "Anime4K 均衡",
        shaderFiles = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_M.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
        ),
        tvRecommended = false,
    ),
    A4K_HQ_A(
        key = "a4k_hq_a",
        displayName = "Anime4K 高清",
        shaderFiles = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_L.glsl",
            "Anime4K_Upscale_CNN_x2_L.glsl",
        ),
        tvRecommended = false,
    ),
    A4K_COMPUTE_EFF(
        key = "a4k_compute_eff",
        displayName = "Anime4K 效率 (计算)",
        shaderFiles = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_M_Compute_Mobile.glsl",
            "Anime4K_Restore_CNN_S_Compute_Mobile.glsl",
        ),
        tvRecommended = false,
    ),
    A4K_COMPUTE_HQ(
        key = "a4k_compute_hq",
        displayName = "Anime4K 质量 (计算)",
        shaderFiles = listOf(
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_VL_Compute_Mobile.glsl",
        ),
        tvRecommended = false,
    );

    companion object {
        fun fromKey(key: String?): ShaderPreset =
            entries.firstOrNull { it.key == key } ?: OFF
    }
}
