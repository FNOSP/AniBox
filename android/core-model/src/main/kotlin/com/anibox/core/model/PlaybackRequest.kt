package com.anibox.core.model

import kotlinx.serialization.Serializable

/**
 * 统一播放请求参数，兼容直链、.strm 302 地址与带鉴权头的飞牛 / 网盘流。
 */
@Serializable
data class PlaybackRequest(
    val url: String,
    val title: String = "AniBox",
    val startPositionSec: Double = 0.0,
    val userAgent: String? = null,
    val referer: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val subtitlePaths: List<String> = emptyList(),
    val danmakuAssPath: String? = null,
    val initialShader: ShaderPreset = ShaderPreset.A4K_FAST_A,
    val hdrHint: String? = null,
    val isLive: Boolean = false,
    val preferDirectEngine: Boolean = false,
    val mimeType: String? = null,
)
