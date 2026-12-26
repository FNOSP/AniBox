package com.anibox.core.network

/**
 * 飞牛 Authx 签名材料（仅运行时从 BuildConfig / 环境变量传入，绝不硬编码）。
 */
data class FnAuthxCredentials(
    val apiKey: String = "",
    val apiSecret: String = "",
) {
    val isConfigured: Boolean
        get() = apiKey.isNotBlank() && apiSecret.isNotBlank()
}
