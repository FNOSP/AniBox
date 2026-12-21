package com.anibox.mobile.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

enum class SleepTimerPreset(val key: String, val label: String, val minutes: Int) {
    OFF("off", "关闭定时", 0),
    END_OF_EPISODE("eof", "播完本集后关闭", -1),
    MIN_15("15m", "15 分钟", 15),
    MIN_30("30m", "30 分钟", 30),
    MIN_45("45m", "45 分钟", 45),
    MIN_60("60m", "60 分钟", 60),
    MIN_90("90m", "90 分钟", 90),
}

fun formatSleepCountdown(remainingMs: Long): String {
    val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1000L
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}

@Composable
fun PlayerSleepSheetContent(
    activePreset: SleepTimerPreset,
    remainingMs: Long,
    onSelectPreset: (SleepTimerPreset) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (activePreset != SleepTimerPreset.OFF) {
            val statusText = when (activePreset) {
                SleepTimerPreset.END_OF_EPISODE -> "将在当前集播放结束后自动暂停并退出"
                else -> "剩余 ${formatSleepCountdown(remainingMs)} 后自动暂停并退出"
            }
            Text(
                text = statusText,
                color = PlayerGlassTokens.SeekFg,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
            Spacer(modifier = Modifier.height(2.dp))
        }

        SleepTimerPreset.entries.forEach { preset ->
            val selected = preset == activePreset
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) Color.White.copy(alpha = 0.10f) else Color.Transparent)
                    .clickable { onSelectPreset(preset) }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = preset.label,
                    color = if (selected) PlayerGlassTokens.SeekFg else Color.White.copy(alpha = 0.90f),
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = PlayerGlassTokens.SeekFg,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
