package com.anibox.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class DanmakuMode {
    SCROLL,
    TOP,
    BOTTOM,
}

@Serializable
data class DanmakuItem(
    val timeSec: Double,
    val text: String,
    val colorRgb: Int = 0xFFFFFF,
    val mode: DanmakuMode = DanmakuMode.SCROLL,
    val fontSizeSp: Int = 25,
)
