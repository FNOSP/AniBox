package com.anibox.mobile.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MpvMediaStats
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import java.util.Locale

/**
 * 播放器起播信息角标（左上角：弹幕平台与数据 + 着色器模式；右上角：视频格式 + 音频格式）：
 * - 起播完成、弹幕加载完成或切换着色器时自动淡入显示，随后柔和淡出不打扰观影；
 * - 当顶部控制栏展开时自动向下平滑避让，绝不与返回键/超分按钮重叠。
 */
@Composable
fun PlayerPlaybackHudBadges(
    visible: Boolean,
    controlsVisible: Boolean,
    danmakuPlatform: String,
    danmakuSummary: String,
    shaderPreset: ShaderPreset,
    showShaderBadge: Boolean = true,
    mediaStats: MpvMediaStats?,
    modifier: Modifier = Modifier,
) {
    val layout = LocalAniBoxLayout.current
    val isTabletUi = layout.smallestWidthDp >= 460 || (layout.widthDp >= 840 && layout.heightDp >= 460)
    val topPadding by animateDpAsState(
        targetValue = when {
            controlsVisible && isTabletUi -> 78.dp
            controlsVisible -> 58.dp
            isTabletUi -> 20.dp
            else -> 14.dp
        },
        animationSpec = tween(220),
        label = "hud_top_offset",
    )

    val videoLabel = formatVideoFormatBadge(mediaStats)
    val audioLabel = formatAudioFormatBadge(mediaStats)

    Box(
        modifier = modifier
            .fillMaxSize()
            .displayCutoutPadding()
            .padding(top = topPadding, start = 16.dp, end = 16.dp),
    ) {
        // 左上角：弹幕平台与数据 + 着色器模式
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(240)),
            exit = fadeOut(tween(300)),
            modifier = Modifier.align(Alignment.TopStart),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(5.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                HudPillBadge(
                    icon = Icons.Rounded.ChatBubbleOutline,
                    tint = Color(0xFF63D2FF),
                    label = danmakuPlatform,
                    value = danmakuSummary,
                )
                if (showShaderBadge) {
                    HudPillBadge(
                        icon = Icons.Rounded.AutoAwesome,
                        tint = Color(0xFFC59BFF),
                        label = "着色器",
                        value = shaderPreset.displayName,
                    )
                }
            }
        }

        // 右上角：视频格式 + 音频格式
        AnimatedVisibility(
            visible = visible && (videoLabel.isNotBlank() || audioLabel.isNotBlank()),
            enter = fadeIn(tween(240)),
            exit = fadeOut(tween(300)),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(5.dp),
                horizontalAlignment = Alignment.End,
            ) {
                if (videoLabel.isNotBlank()) {
                    HudPillBadge(
                        icon = Icons.Rounded.Hd,
                        tint = Color(0xFFFFCA6B),
                        label = "视频",
                        value = videoLabel,
                    )
                }
                if (audioLabel.isNotBlank()) {
                    HudPillBadge(
                        icon = Icons.Rounded.GraphicEq,
                        tint = Color(0xFF6EE7B7),
                        label = "音频",
                        value = audioLabel,
                    )
                }
            }
        }
    }
}

@Composable
private fun HudPillBadge(
    icon: ImageVector,
    tint: Color,
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xA610131A))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White.copy(alpha = 0.72f),
        )
        Text(
            text = value,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
    }
}

private fun formatVideoFormatBadge(stats: MpvMediaStats?): String {
    if (stats == null || (stats.width <= 0 && stats.videoCodec.isBlank())) return ""
    val res = when {
        stats.width >= 3800 || stats.height >= 2100 -> "4K"
        stats.width >= 2500 || stats.height >= 1400 -> "2K"
        stats.height >= 1000 || stats.width >= 1900 -> "1080P"
        stats.height >= 700 || stats.width >= 1200 -> "720P"
        stats.height > 0 -> "${stats.height}P"
        else -> ""
    }
    val codecRaw = stats.videoCodec.lowercase(Locale.US)
    val codec = when {
        codecRaw.contains("hevc") || codecRaw.contains("h265") -> "HEVC"
        codecRaw.contains("h264") || codecRaw.contains("avc") -> "H.264"
        codecRaw.contains("av1") -> "AV1"
        codecRaw.contains("vp9") -> "VP9"
        codecRaw.isNotBlank() -> stats.videoCodec.uppercase(Locale.US).take(8)
        else -> ""
    }
    val gamma = stats.colorGamma.lowercase(Locale.US)
    val primaries = stats.colorPrimaries.lowercase(Locale.US)
    val matrix = stats.colorMatrix.lowercase(Locale.US)
    val hdr = when {
        stats.isDolbyVision || matrix.contains("dolby") || gamma.contains("dolby") || codecRaw.contains("dvhe") || codecRaw.contains("dvh1") -> "Dolby Vision"
        gamma == "pq" || gamma.contains("smpte2084") -> "HDR10"
        gamma == "hlg" -> "HLG"
        primaries.contains("bt.2020") && stats.bitsPerComponent >= 10 -> "HDR"
        stats.bitsPerComponent >= 10 -> "10bit"
        else -> "SDR"
    }
    return listOf(res, codec, hdr).filter { it.isNotBlank() }.joinToString(" ")
}

private fun formatAudioFormatBadge(stats: MpvMediaStats?): String {
    if (stats == null || stats.audioCodec.isBlank()) return ""
    val raw = stats.audioCodec.lowercase(Locale.US)
    val codec = when {
        raw.contains("truehd") -> "TrueHD"
        raw.contains("eac3") || raw.contains("e-ac-3") -> "Dolby E-AC-3"
        raw.contains("ac3") || raw.contains("ac-3") -> "Dolby AC-3"
        raw.contains("dts") -> "DTS"
        raw.contains("flac") -> "FLAC"
        raw.contains("opus") -> "Opus"
        raw.contains("aac") -> "AAC"
        else -> stats.audioCodec.uppercase(Locale.US).take(8)
    }
    val ch = when (stats.audioChannels) {
        1 -> "1.0"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> if (stats.audioChannels > 0) "${stats.audioChannels}ch" else ""
    }
    return listOf(codec, ch).filter { it.isNotBlank() }.joinToString(" ")
}
