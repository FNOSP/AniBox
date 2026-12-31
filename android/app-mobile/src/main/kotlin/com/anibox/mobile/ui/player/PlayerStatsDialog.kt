package com.anibox.mobile.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.ui.components.rememberAppStarted
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * 右侧滑出「视频详情」实时列表内容（去掉标题、字幕、弹幕、着色器，所有信息与画面比例一屏完整展示）。
 */
@Composable
fun PlayerStatsSheetContent(
    controller: MpvPlayerController,
    aspectMode: VideoAspectMode,
    showFavoriteButton: Boolean = false,
    isFavorite: Boolean = false,
    sleepBadgeText: String = "",
    backgroundAudioEnabled: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    onOpenSleep: () -> Unit = {},
    onToggleBackgroundAudio: () -> Unit = {},
    onTakeScreenshot: () -> Unit = {},
    onSelectAspect: (VideoAspectMode) -> Unit,
) {
    val isAppStarted = rememberAppStarted()
    var stats by remember { mutableStateOf(controller.readMediaStats()) }
    var interpText by remember { mutableStateOf(controller.readInterpolationStatus()) }

    LaunchedEffect(isAppStarted) {
        if (!isAppStarted) return@LaunchedEffect
        while (true) {
            stats = controller.readMediaStats()
            interpText = controller.readInterpolationStatus()
            delay(1000L)
        }
    }

    val videoLine = buildList {
        if (stats.videoCodec.isNotBlank()) add(stats.videoCodec.uppercase())
        if (stats.width > 0 && stats.height > 0) add("${stats.width}×${stats.height}")
        if (stats.fps > 0.1) add(String.format(Locale.US, "%.2ffps", stats.fps))
    }.joinToString(" / ").ifBlank { "--" }

    val colorLine = buildList {
        when {
            stats.isDolbyVision ||
                stats.colorMatrix.contains("dolby", ignoreCase = true) ||
                stats.colorGamma.contains("dolby", ignoreCase = true) -> add("Dolby Vision")
            stats.colorGamma.contains("pq", ignoreCase = true) -> add("HDR10")
            stats.colorGamma.contains("hlg", ignoreCase = true) -> add("HLG")
            stats.colorPrimaries.contains("bt.2020", ignoreCase = true) && stats.bitsPerComponent >= 10 -> add("HDR")
            else -> add("SDR")
        }
        val prim = stats.colorPrimaries.lowercase()
        when {
            prim == "bt.709" || prim == "bt.470bg" -> add("Rec.709")
            prim == "bt.2020" -> add("Rec.2020")
            prim.isNotBlank() -> add(stats.colorPrimaries.uppercase())
        }
        if (stats.bitsPerComponent > 0) add("${stats.bitsPerComponent} bit")
    }.joinToString(" / ")

    val bitrateLine = buildList {
        if (stats.videoBitrateBps > 1.0) add(formatBitrate(stats.videoBitrateBps))
        if (stats.audioBitrateBps > 1.0) add(formatBitrate(stats.audioBitrateBps))
    }.joinToString(" / ").ifBlank { "--" }

    val audioLine = buildList {
        if (stats.audioCodec.isNotBlank()) add(stats.audioCodec.uppercase())
        if (stats.audioChannels > 0) add("${stats.audioChannels}ch")
        if (stats.audioSampleRate > 0) add("${stats.audioSampleRate / 1000}kHz")
    }.joinToString(" / ").ifBlank { "--" }

    val cacheLine = buildList {
        if (stats.cacheSpeedBytesPerSec > 1.0) add(formatNetSpeed(stats.cacheSpeedBytesPerSec))
        if (stats.cacheDurationSec > 0.1) add(String.format(Locale.US, "缓存 %.1fs", stats.cacheDurationSec))
    }.joinToString(" / ").ifBlank { "--" }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 1. 顶部精简快捷操作栏（把原本拥挤在顶栏的低频按钮统一收口在此）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showFavoriteButton) {
                QuickToolTile(
                    icon = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    label = if (isFavorite) "已收藏" else "收藏",
                    active = isFavorite,
                    activeColor = Color(0xFFFFD54F),
                    onClick = onToggleFavorite,
                    modifier = Modifier.weight(1f),
                )
            }
            QuickToolTile(
                icon = Icons.Rounded.Bedtime,
                label = sleepBadgeText.ifBlank { "定时" },
                active = sleepBadgeText.isNotBlank(),
                onClick = onOpenSleep,
                modifier = Modifier.weight(1f),
            )
            QuickToolTile(
                icon = Icons.Rounded.Headphones,
                label = if (backgroundAudioEnabled) "后台开" else "后台听",
                active = backgroundAudioEnabled,
                onClick = onToggleBackgroundAudio,
                modifier = Modifier.weight(1f),
            )
            QuickToolTile(
                icon = Icons.Rounded.PhotoCamera,
                label = "截图",
                active = false,
                onClick = onTakeScreenshot,
                modifier = Modifier.weight(1f),
            )
        }

        // 2. 画面比例
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("比例", color = PlayerGlassTokens.MutedText, fontSize = 12.sp)
            Spacer(modifier = Modifier.width(12.dp))
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VideoAspectMode.entries.forEach { mode ->
                    val selected = mode == aspectMode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(28.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(
                                if (selected) Color.White.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.06f)
                            )
                            .clickable { onSelectAspect(mode) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = mode.label,
                            color = if (selected) PlayerGlassTokens.SeekFg else Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            color = Color.White.copy(alpha = 0.08f),
            thickness = 0.7.dp,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        // 3. 实时媒体信息（精简紧凑，含补帧实时生效核验）
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DetailInfoRow("视频", videoLine)
            DetailInfoRow("解码", stats.hwdec.ifBlank { "软件" })
            DetailInfoRow("补帧", interpText)
            DetailInfoRow("色彩", colorLine)
            DetailInfoRow("音频", audioLine)
            DetailInfoRow("码率", bitrateLine)
            DetailInfoRow("缓冲", cacheLine)
            DetailInfoRow("同步", String.format(Locale.US, "%+.0f ms", stats.avSyncSec * 1000.0))
            DetailInfoRow("掉帧", "VO ${stats.droppedFrames} / 解码 ${stats.decoderDroppedFrames}")
        }
    }
}

@Composable
private fun QuickToolTile(
    icon: ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color = PlayerGlassTokens.SeekFg,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) activeColor.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.07f))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) activeColor else Color.White.copy(alpha = 0.90f),
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            color = if (active) activeColor else Color.White.copy(alpha = 0.85f),
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DetailInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = PlayerGlassTokens.MutedText,
            fontSize = 12.sp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun formatBitrate(bps: Double): String {
    if (bps <= 1.0) return "--"
    val kbps = bps / 1000.0
    return if (kbps >= 1000.0) {
        String.format(Locale.US, "%.1fMbps", kbps / 1000.0)
    } else {
        String.format(Locale.US, "%.0fkbps", kbps)
    }
}

private fun formatNetSpeed(bytesPerSec: Double): String {
    return if (bytesPerSec >= 1_000_000.0) {
        String.format(Locale.US, "%.1fMB/s", bytesPerSec / 1_000_000.0)
    } else {
        String.format(Locale.US, "%.0fKB/s", bytesPerSec / 1_000.0)
    }
}
