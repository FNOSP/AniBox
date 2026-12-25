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
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 解析手动输入的时间（支持纯秒数、m:ss、h:mm:ss，兼容中文冒号），不再硬截断 300s。
 */
private fun parseSkipSecondsInput(raw: String, maxDurSec: Int): Int? {
    val s = raw.trim().replace('：', ':')
    if (s.isEmpty()) return null
    val upper = if (maxDurSec > 0) maxDurSec else 86400
    val asNum = s.toDoubleOrNull()
    if (asNum != null && asNum >= 0.0) {
        return asNum.roundToInt().coerceIn(0, upper)
    }
    val parts = s.split(":")
    if (parts.size == 2) {
        val m = parts[0].toIntOrNull() ?: return null
        val sec = parts[1].toIntOrNull() ?: return null
        if (m < 0 || sec !in 0..59) return null
        return (m * 60 + sec).coerceIn(0, upper)
    }
    if (parts.size == 3) {
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        val sec = parts[2].toIntOrNull() ?: return null
        if (h < 0 || m !in 0..59 || sec !in 0..59) return null
        return (h * 3600 + m * 60 + sec).coerceIn(0, upper)
    }
    return null
}

private fun formatSkipField(sec: Int, showZero: Boolean): String {
    if (sec < 0) return ""
    if (sec == 0 && !showZero) return ""
    return formatPlayerTime(sec.toDouble())
}

private fun sourceBadgeLabel(source: String): String = when (source.lowercase()) {
    "chapter" -> "NAS 章节"
    "chromaprint" -> "NAS 指纹"
    "spectral32", "nas-audio" -> "NAS 音频"
    "manual" -> "已同步手动"
    else -> ""
}

/**
 * 手机端「跳过片头片尾」完整 4 值直控抽屉（对齐 Web / 桌面端）：
 * 1. 顶部双开关：跳过（开/关）+ 自动跳过（开/关）；
 * 2. 片头区间：起 / 止（支持手填 m:ss 或秒数 + 一键「当前」，0:00 高亮不清空）；
 * 3. 片尾区间：起 / 止（支持完整视频时长，一键「当前」）；
 * 4. 快捷动作：立即跳过片头 + 清除全部标记。
 */
@Composable
fun PlayerSkipSheetContent(
    config: SkipConfig,
    positionSec: Double,
    durationSec: Double,
    onUpdateConfig: (SkipConfig) -> Unit,
    onSkipIntroNow: () -> Unit,
) {
    var introStartTouched by remember { mutableStateOf(false) }
    val curSec = floor(positionSec.coerceAtLeast(0.0)).toInt()
    val maxDur = if (durationSec > 0.0) floor(durationSec).toInt() else 0
    fun clampSec(sec: Int): Int = if (maxDur > 0) sec.coerceIn(0, maxDur) else sec.coerceAtLeast(0)

    val effectiveOutroEnd = when {
        config.outroEndSec > config.outroStartSec -> config.outroEndSec
        config.outroStartSec > 0 && maxDur > config.outroStartSec -> maxDur
        else -> 0
    }
    val introDur = if (config.hasIntro) config.introEndSec - config.introStartSec else 0
    val outroDur = if (config.outroStartSec > 0 && effectiveOutroEnd > config.outroStartSec) {
        effectiveOutroEnd - config.outroStartSec
    } else {
        0
    }
    val sourceBadge = sourceBadgeLabel(config.source)

    fun commitIntroStart(sec: Int) {
        val v = clampSec(sec)
        introStartTouched = true
        val nextEnd = if (config.introEndSec in 1..v) clampSec(v + 1) else config.introEndSec
        onUpdateConfig(
            config.copy(
                introStartSec = v,
                introEndSec = nextEnd,
                enabled = config.enabled || nextEnd > v,
                source = "manual",
            ),
        )
    }

    fun commitIntroEnd(sec: Int) {
        if (sec <= 0) {
            onUpdateConfig(config.copy(introEndSec = 0, source = "manual"))
            return
        }
        val v = clampSec(maxOf(sec, config.introStartSec + 1))
        onUpdateConfig(
            config.copy(
                introEndSec = v,
                enabled = true,
                source = "manual",
            ),
        )
    }

    fun commitOutroStart(sec: Int) {
        if (sec <= 0) {
            onUpdateConfig(config.copy(outroStartSec = 0, outroEndSec = 0, source = "manual"))
            return
        }
        val v = clampSec(sec)
        val nextEnd = when {
            config.outroEndSec > v -> config.outroEndSec
            maxDur > v -> maxDur
            else -> v + 60
        }
        onUpdateConfig(
            config.copy(
                outroStartSec = v,
                outroEndSec = nextEnd,
                enabled = true,
                source = "manual",
            ),
        )
    }

    fun commitOutroEnd(sec: Int) {
        if (sec <= 0) {
            onUpdateConfig(config.copy(outroEndSec = 0, source = "manual"))
            return
        }
        val v = clampSec(maxOf(sec, config.outroStartSec + 1))
        onUpdateConfig(
            config.copy(
                outroEndSec = v,
                enabled = config.enabled || config.outroStartSec > 0,
                source = "manual",
            ),
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. 两个核心开关胶囊
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SkipToggleChip(
                label = "跳过",
                active = config.enabled,
                modifier = Modifier.weight(1f),
                onClick = { onUpdateConfig(config.copy(enabled = !config.enabled)) },
            )
            SkipToggleChip(
                label = "自动跳过",
                active = config.autoSkip,
                modifier = Modifier.weight(1f),
                onClick = { onUpdateConfig(config.copy(autoSkip = !config.autoSkip)) },
            )
        }

        // 2. 片头起止区间
        SkipRangeCard(
            title = if (introDur > 0) "片头 ${introDur}s" else "片头",
            badge = sourceBadge,
            startSec = config.introStartSec,
            endSec = config.introEndSec,
            showStartZero = config.hasIntro || introStartTouched,
            startPlaceholder = "0:00",
            endPlaceholder = "1:30",
            maxDurSec = maxDur,
            onCommitStart = ::commitIntroStart,
            onCommitEnd = ::commitIntroEnd,
            onUseCurrentStart = { commitIntroStart(curSec) },
            onUseCurrentEnd = { commitIntroEnd(curSec) },
        )

        // 3. 片尾起止区间
        SkipRangeCard(
            title = if (outroDur > 0) "片尾 ${outroDur}s" else "片尾",
            badge = "",
            startSec = config.outroStartSec,
            endSec = effectiveOutroEnd,
            showStartZero = false,
            startPlaceholder = if (maxDur > 90) formatPlayerTime((maxDur - 90).toDouble()) else "20:00",
            endPlaceholder = if (maxDur > 0) formatPlayerTime(maxDur.toDouble()) else "24:00",
            maxDurSec = maxDur,
            onCommitStart = ::commitOutroStart,
            onCommitEnd = ::commitOutroEnd,
            onUseCurrentStart = { commitOutroStart(curSec) },
            onUseCurrentEnd = { commitOutroEnd(curSec) },
        )

        // 4. 快捷操作栏（立即跳过片头 + 清除）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (config.hasIntro) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFF3E8BFF).copy(alpha = 0.24f))
                        .border(0.7.dp, Color(0xFF7EC8FF).copy(alpha = 0.45f), RoundedCornerShape(9.dp))
                        .clickable(onClick = onSkipIntroNow),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "跳过片头 → ${formatPlayerTime(config.introEndSec.toDouble())}",
                        color = Color(0xFFF5F7FA),
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .height(34.dp)
                    .then(if (config.hasIntro) Modifier else Modifier.fillMaxWidth())
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(9.dp))
                    .clickable {
                        introStartTouched = false
                        onUpdateConfig(
                            config.copy(
                                introStartSec = 0,
                                introEndSec = 0,
                                outroStartSec = 0,
                                outroEndSec = 0,
                                source = "",
                            ),
                        )
                    }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "清除标记",
                    color = Color.White.copy(alpha = 0.80f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun SkipToggleChip(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Color(0xFF3E8BFF).copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
            .border(
                width = 0.8.dp,
                color = if (active) Color(0xFF7EC8FF).copy(alpha = 0.55f) else Color.White.copy(alpha = 0.10f),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = Color(0xFFF5F7FA),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = if (active) "开" else "关",
            color = if (active) Color(0xFF7EC8FF) else Color.White.copy(alpha = 0.50f),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun SkipRangeCard(
    title: String,
    badge: String,
    startSec: Int,
    endSec: Int,
    showStartZero: Boolean,
    startPlaceholder: String,
    endPlaceholder: String,
    maxDurSec: Int,
    onCommitStart: (Int) -> Unit,
    onCommitEnd: (Int) -> Unit,
    onUseCurrentStart: () -> Unit,
    onUseCurrentEnd: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.055f))
            .border(0.6.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = Color(0xFFF5F7FA),
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
            )
            if (badge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF3E8BFF).copy(alpha = 0.18f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = badge,
                        color = Color(0xFF9CD4FF),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        SkipTimeFieldRow(
            label = "起",
            seconds = startSec,
            showZero = showStartZero,
            placeholder = startPlaceholder,
            maxDurSec = maxDurSec,
            onCommit = onCommitStart,
            onUseCurrent = onUseCurrentStart,
        )
        SkipTimeFieldRow(
            label = "止",
            seconds = endSec,
            showZero = false,
            placeholder = endPlaceholder,
            maxDurSec = maxDurSec,
            onCommit = onCommitEnd,
            onUseCurrent = onUseCurrentEnd,
        )
    }
}

@Composable
private fun SkipTimeFieldRow(
    label: String,
    seconds: Int,
    showZero: Boolean,
    placeholder: String,
    maxDurSec: Int,
    onCommit: (Int) -> Unit,
    onUseCurrent: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var text by remember { mutableStateOf(formatSkipField(seconds, showZero)) }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(seconds, showZero, focused) {
        if (!focused) {
            text = formatSkipField(seconds, showZero)
        }
    }

    fun commit() {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            if (seconds != 0) onCommit(0)
            return
        }
        val parsed = parseSkipSecondsInput(trimmed, maxDurSec)
        if (parsed != null) {
            onCommit(parsed)
            text = formatPlayerTime(parsed.toDouble())
        } else {
            text = formatSkipField(seconds, showZero)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.65f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(30.dp)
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
                    text = placeholder,
                    color = Color.White.copy(alpha = 0.30f),
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                cursorBrush = SolidColor(Color(0xFF7EC8FF)),
                textStyle = TextStyle(
                    color = Color(0xFFF5F7FA),
                    fontSize = 12.sp,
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
                .height(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.12f))
                .clickable(onClick = onUseCurrent)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "当前",
                color = Color(0xFFF5F7FA),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
