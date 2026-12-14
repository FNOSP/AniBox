package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.player.DanmakuConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 完整版弹幕微调与屏蔽设置弹窗：
 * - 显示微调：字号 / 不透明度 / 滚动速度 / 显示区域 / 描边粗细 / 时间轴偏移 / 倍速同步 / 合并重复 / 海量模式
 * - 屏蔽规则：顶部 / 底部 / 滚动 / 彩色弹幕屏蔽 + 自定义屏蔽关键词增删
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DanmakuSettingsDialog(
    config: DanmakuConfig,
    onUpdate: (DanmakuConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    var newKeyword by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(if (palette.isDark) Color(0xFF151926) else Color(0xFFF7F9FC))
                .border(1.dp, palette.border, RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("弹幕微调与屏蔽", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = palette.text0)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "恢复默认",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.primary,
                        modifier = Modifier.clickable { onUpdate(DanmakuConfig()) },
                    )
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = palette.text0, modifier = Modifier.size(15.dp))
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // ── 一、显示与微调 ──────────────────────────────────
                SettingToggleRow("默认开启弹幕", config.enabled) { onUpdate(config.copy(enabled = it)) }

                SettingSliderRow(
                    label = "弹幕字号",
                    valueText = "${config.fontSizeSp.roundToInt()} sp",
                    value = config.fontSizeSp,
                    range = 12f..26f,
                    onChange = { onUpdate(config.copy(fontSizeSp = it)) },
                )

                SettingSliderRow(
                    label = "不透明度",
                    valueText = "${(config.opacity * 100).roundToInt()}%",
                    value = config.opacity,
                    range = 0.2f..1.0f,
                    onChange = { onUpdate(config.copy(opacity = it)) },
                )

                SettingSliderRow(
                    label = "滚动速度（同屏时长）",
                    valueText = "${config.scrollDurationSec.roundToInt()} 秒",
                    value = config.scrollDurationSec.toFloat(),
                    range = 6f..18f,
                    onChange = { onUpdate(config.copy(scrollDurationSec = it.toDouble())) },
                )

                SettingSliderRow(
                    label = "文字描边粗细",
                    valueText = "${(config.strokeWidthFactor * 1000).roundToInt()}%",
                    value = config.strokeWidthFactor,
                    range = 0f..0.14f,
                    onChange = { onUpdate(config.copy(strokeWidthFactor = it)) },
                )

                // 显示区域
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("显示区域", fontSize = 12.sp, color = palette.text1)
                    val areaOptions = listOf(0.25f to "1/4 屏", 0.50f to "半屏", 0.75f to "3/4 屏", 1.0f to "全屏")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        areaOptions.forEach { (ratio, label) ->
                            val selected = kotlin.math.abs(config.areaRatio - ratio) < 0.08f
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(999.dp))
                                    .then(
                                        if (selected) Modifier.background(palette.primary)
                                        else Modifier.liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                    )
                                    .clickable { onUpdate(config.copy(areaRatio = ratio)) }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) palette.primaryOn else palette.text1,
                                )
                            }
                        }
                    }
                }

                // 时间轴微调偏移
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "时间轴微调 ${String.format(Locale.US, "%+.1fs", config.timeOffsetSec)}",
                        fontSize = 12.5.sp,
                        color = palette.text0,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OffsetPill("-0.5s") {
                            onUpdate(config.copy(timeOffsetSec = (config.timeOffsetSec - 0.5).coerceAtLeast(-10.0)))
                        }
                        OffsetPill("归零") {
                            onUpdate(config.copy(timeOffsetSec = 0.0))
                        }
                        OffsetPill("+0.5s") {
                            onUpdate(config.copy(timeOffsetSec = (config.timeOffsetSec + 0.5).coerceAtMost(10.0)))
                        }
                    }
                }

                SettingToggleRow("弹幕速度随倍速同步", config.followSpeed) { onUpdate(config.copy(followSpeed = it)) }
                SettingToggleRow("合并 5 秒内重复弹幕", config.dedupEnabled) { onUpdate(config.copy(dedupEnabled = it)) }
                SettingToggleRow("海量弹幕模式（允许重叠）", config.massiveMode) { onUpdate(config.copy(massiveMode = it)) }

                HorizontalDivider(color = palette.divider, thickness = 0.6.dp)

                // ── 二、类型与彩色屏蔽 ──────────────────────────────
                Text("弹幕屏蔽规则", fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = palette.text0)

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BlockChip("屏蔽顶部", !config.showTop) { onUpdate(config.copy(showTop = !config.showTop)) }
                    BlockChip("屏蔽底部", !config.showBottom) { onUpdate(config.copy(showBottom = !config.showBottom)) }
                    BlockChip("屏蔽滚动", !config.showScroll) { onUpdate(config.copy(showScroll = !config.showScroll)) }
                    BlockChip("屏蔽彩色", config.blockColor) { onUpdate(config.copy(blockColor = !config.blockColor)) }
                }

                // ── 三、关键词屏蔽 ──────────────────────────────────
                Text("关键词屏蔽（命中自动隐藏）", fontSize = 12.sp, color = palette.text1)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = newKeyword,
                        onValueChange = { newKeyword = it },
                        placeholder = { Text("输入屏蔽词（如 剧透 / 刷屏）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (newKeyword.isNotBlank()) palette.primary else palette.primary.copy(alpha = 0.4f))
                            .clickable(enabled = newKeyword.isNotBlank()) {
                                val kw = newKeyword.trim()
                                if (kw.isNotEmpty() && kw !in config.blockedKeywords) {
                                    onUpdate(config.copy(blockedKeywords = config.blockedKeywords + kw))
                                }
                                newKeyword = ""
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "添加屏蔽词", tint = palette.primaryOn, modifier = Modifier.size(20.dp))
                    }
                }

                if (config.blockedKeywords.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        config.blockedKeywords.forEach { kw ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                    .clickable {
                                        onUpdate(config.copy(blockedKeywords = config.blockedKeywords - kw))
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(kw, fontSize = 11.5.sp, color = palette.text0)
                                Icon(Icons.Rounded.Close, contentDescription = "移除", tint = palette.text3, modifier = Modifier.size(12.dp))
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.primary)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Text("完成", fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 13.sp, color = palette.text0)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.primaryOn,
                checkedTrackColor = palette.primary,
            ),
        )
    }
}

@Composable
private fun SettingSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val palette = AniBoxColors.palette
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 12.sp, color = palette.text1)
            Text(valueText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.primary)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.height(26.dp),
            colors = SliderDefaults.colors(thumbColor = palette.primary, activeTrackColor = palette.primary),
        )
    }
}

@Composable
private fun OffsetPill(label: String, onClick: () -> Unit) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = palette.text0)
    }
}

@Composable
private fun BlockChip(label: String, blocked: Boolean, onClick: () -> Unit) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .then(
                if (blocked) Modifier.background(palette.danger.copy(alpha = 0.16f))
                else Modifier.liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (blocked) FontWeight.Bold else FontWeight.Medium,
            color = if (blocked) palette.danger else palette.text1,
        )
    }
}
