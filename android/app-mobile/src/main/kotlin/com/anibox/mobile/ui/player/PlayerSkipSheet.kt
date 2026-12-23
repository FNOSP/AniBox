package com.anibox.mobile.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * 解析手动输入的跳过时间（支持纯秒数如 90，或 m:ss 如 1:30，兼容中文冒号）。
 */
private fun parseSkipSecondsInput(raw: String): Int? {
    val s = raw.trim().replace('：', ':')
    if (s.isEmpty()) return null
    val asNum = s.toDoubleOrNull()
    if (asNum != null && asNum >= 0.0) {
        return asNum.roundToInt().coerceIn(0, 300)
    }
    val parts = s.split(":")
    if (parts.size == 2) {
        val m = parts[0].toIntOrNull() ?: return null
        val sec = parts[1].toIntOrNull() ?: return null
        if (m < 0 || sec !in 0..59) return null
        return (m * 60 + sec).coerceIn(0, 300)
    }
    return null
}

/**
 * 极简版「跳过片头片尾」抽屉：
 * - 仅保留片头/片尾开关 + 直接输入时间（支持 m:ss 或秒数）+ 一键「当前」
 */
@Composable
fun PlayerSkipSheetContent(
    config: SkipConfig,
    positionSec: Double,
    durationSec: Double,
    onUpdateConfig: (SkipConfig) -> Unit,
    onSkipIntroNow: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SimpleSkipRow(
            title = "跳过片头",
            enabled = config.skipIntroEnabled,
            seconds = config.introSec,
            nowLabel = "当前",
            onToggle = { onUpdateConfig(config.copy(skipIntroEnabled = it)) },
            onCommitSeconds = { sec ->
                onUpdateConfig(config.copy(introSec = sec, skipIntroEnabled = sec > 0))
            },
            onUseCurrent = {
                val cur = positionSec.roundToInt().coerceIn(5, 300)
                onUpdateConfig(config.copy(introSec = cur, skipIntroEnabled = true))
            },
        )

        SimpleSkipRow(
            title = "跳过片尾",
            enabled = config.skipOutroEnabled,
            seconds = config.outroSec,
            nowLabel = "剩余",
            onToggle = { onUpdateConfig(config.copy(skipOutroEnabled = it)) },
            onCommitSeconds = { sec ->
                onUpdateConfig(config.copy(outroSec = sec, skipOutroEnabled = sec > 0))
            },
            onUseCurrent = {
                if (durationSec > positionSec + 5.0) {
                    val rem = (durationSec - positionSec).roundToInt().coerceIn(5, 300)
                    onUpdateConfig(config.copy(outroSec = rem, skipOutroEnabled = true))
                }
            },
        )

        if (config.introSec > 0) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(onClick = onSkipIntroNow),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "立即跳过片头 (${formatPlayerTime(config.introSec.toDouble())})",
                    color = Color(0xFFF5F7FA),
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }
}

@Composable
private fun SimpleSkipRow(
    title: String,
    enabled: Boolean,
    seconds: Int,
    nowLabel: String,
    onToggle: (Boolean) -> Unit,
    onCommitSeconds: (Int) -> Unit,
    onUseCurrent: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var text by remember { mutableStateOf(if (seconds > 0) formatPlayerTime(seconds.toDouble()) else "") }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(seconds, focused) {
        if (!focused) {
            text = if (seconds > 0) formatPlayerTime(seconds.toDouble()) else ""
        }
    }

    fun commit() {
        val parsed = parseSkipSecondsInput(text)
        if (parsed != null) {
            onCommitSeconds(parsed)
        } else {
            text = if (seconds > 0) formatPlayerTime(seconds.toDouble()) else ""
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.055f))
            .border(0.6.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, color = Color(0xFFF5F7FA), fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF17181C),
                    checkedTrackColor = PlayerGlassTokens.SeekFg,
                ),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.28f))
                    .border(
                        width = 0.8.dp,
                        color = if (focused) Color(0xFF7EC8FF) else Color.White.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(8.dp),
                    )
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = "如 1:30 或 90",
                        color = Color.White.copy(alpha = 0.30f),
                        fontSize = 12.sp,
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    cursorBrush = SolidColor(Color(0xFF7EC8FF)),
                    textStyle = TextStyle(
                        color = Color(0xFFF5F7FA),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            commit()
                            focusManager.clearFocus()
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { st ->
                            val was = focused
                            focused = st.isFocused
                            if (was && !st.isFocused) commit()
                        },
                )
            }

            Box(
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(onClick = onUseCurrent)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = nowLabel,
                    color = Color(0xFFF5F7FA),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}
