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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.player.MpvPlayerController
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * 右侧滑出「视频详情」实时列表内容（去掉标题、字幕、弹幕、着色器，所有信息与画面比例一屏完整展示）。
 */
@Composable
fun PlayerStatsSheetContent(
    controller: MpvPlayerController,
    aspectMode: VideoAspectMode,
    onSelectAspect: (VideoAspectMode) -> Unit,
) {
    var stats by remember { mutableStateOf(controller.readMediaStats()) }

    LaunchedEffect(Unit) {
        while (true) {
            stats = controller.readMediaStats()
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
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        DetailInfoRow("视频", videoLine)
        DetailInfoRow("硬解", stats.hwdec.ifBlank { "软件" })
        DetailInfoRow("色彩", colorLine)
        DetailInfoRow("码率", bitrateLine)
        DetailInfoRow("音频", audioLine)
        DetailInfoRow("网速", cacheLine)
        DetailInfoRow("掉帧", "VO ${stats.droppedFrames} / 解码 ${stats.decoderDroppedFrames}")

        HorizontalDivider(
            color = Color.White.copy(alpha = 0.08f),
            thickness = 0.7.dp,
            modifier = Modifier.padding(vertical = 3.dp),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("比例", color = PlayerGlassTokens.MutedText, fontSize = 12.sp)
            Spacer(modifier = Modifier.width(14.dp))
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
