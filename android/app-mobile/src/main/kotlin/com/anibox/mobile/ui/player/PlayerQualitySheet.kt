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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.ShaderPreset
import com.anibox.core.player.PlayerUiState
import kotlin.math.roundToInt

private val TONE_MAP_OPTIONS = listOf(
    "auto" to "自动",
    "bt.2446a" to "标准",
    "hable" to "电影感",
    "reinhard" to "高亮度",
)

private val DYNAMIC_RANGE_OPTIONS = listOf(
    "auto" to "自动",
    "soft_tm" to "软件映射",
    "passthrough" to "原样直连",
)

/**
 * 右侧「超分与画质」抽屉内容（每项均经 libmpv Android 实测生效）：
 * 1. 软/硬解切换（最前面）
 * 2. 超分与增强着色器预设（11 档，含 Anime4K Fast/柔和/纯净/去噪/均衡/高清 + Mobile Compute 效率/质量 + FSR + 自适应锐化）
 * 3. 去色带（Deband）
 * 4. HDR 色调映射（Tone Mapping）
 * 5. 色彩微调（亮度 / 对比度 / 饱和度 / 伽马 + 重置）
 */
@Composable
fun PlayerQualitySheetContent(
    state: PlayerUiState,
    onSetHwdec: (String) -> Unit,
    onSelectShader: (ShaderPreset) -> Unit,
    onToggleShaderDeblur: (Boolean) -> Unit = {},
    onToggleFrameInterpolation: (Boolean) -> Unit = {},
    onSelectDynamicRangePolicy: (String) -> Unit = {},
    onToggleDeband: (Boolean) -> Unit,
    onSelectToneMapping: (String) -> Unit,
    onUpdateColorEq: (Int, Int, Int, Int) -> Unit,
    onResetColorEq: () -> Unit,
) {
    val isHw = state.hwdecCurrent.isNotBlank() && state.hwdecCurrent != "no"

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. 软/硬解切换（放最前面）
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionLabel("解码模式")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SegmentChip(
                    label = "硬件解码",
                    selected = isHw,
                    onClick = { onSetHwdec("mediacodec-copy") },
                    modifier = Modifier.weight(1f),
                )
                SegmentChip(
                    label = "软件解码",
                    selected = !isHw,
                    onClick = { onSetHwdec("no") },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 2. 智能补帧与去色带
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("智能补帧", color = Color.White, fontSize = 13.sp)
            Switch(
                checked = state.frameInterpolationEnabled,
                onCheckedChange = onToggleFrameInterpolation,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF17181C),
                    checkedTrackColor = PlayerGlassTokens.SeekFg,
                ),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("去色带 (Deband)", color = Color.White, fontSize = 13.sp)
            Switch(
                checked = state.debandEnabled,
                onCheckedChange = onToggleDeband,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF17181C),
                    checkedTrackColor = PlayerGlassTokens.SeekFg,
                ),
            )
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.07f), thickness = 0.6.dp)

        // 3. 超分着色器预设与线条去模糊增强
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionLabel("超分与锐化着色器")
                if (state.shaderPreset != ShaderPreset.OFF) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("线条锐化", color = PlayerGlassTokens.MutedText, fontSize = 12.sp)
                        Switch(
                            checked = state.shaderDeblurEnabled,
                            onCheckedChange = onToggleShaderDeblur,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFF17181C),
                                checkedTrackColor = PlayerGlassTokens.SeekFg,
                            ),
                        )
                    }
                }
            }
            ShaderPreset.entries.forEach { preset ->
                val selected = preset == state.shaderPreset
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) Color.White.copy(alpha = 0.10f) else Color.Transparent)
                        .clickable { onSelectShader(preset) }
                        .padding(horizontal = 8.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = preset.displayName,
                        color = if (selected) PlayerGlassTokens.SeekFg else Color.White,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Spacer(modifier = Modifier.width(6.dp))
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

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.7.dp)

        // 4. 动态范围与杜比视界策略
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionLabel("动态范围 / 杜比视界")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DYNAMIC_RANGE_OPTIONS.forEach { (key, label) ->
                    SegmentChip(
                        label = label,
                        selected = state.dynamicRangePolicy == key,
                        onClick = { onSelectDynamicRangePolicy(key) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 5. HDR 色调映射
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionLabel("HDR 色调映射")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TONE_MAP_OPTIONS.forEach { (key, label) ->
                    SegmentChip(
                        label = label,
                        selected = state.toneMapping == key,
                        onClick = { onSelectToneMapping(key) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f), thickness = 0.7.dp)

        // 5. 色彩微调（GPU 实时生效）
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionLabel("色彩微调")
                if (state.brightness != 0 || state.contrast != 0 || state.saturation != 0 || state.gamma != 0) {
                    Text(
                        text = "重置",
                        color = PlayerGlassTokens.SeekFg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable(onClick = onResetColorEq)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
            EqSliderRow("亮度", state.brightness) { v ->
                onUpdateColorEq(v, state.contrast, state.saturation, state.gamma)
            }
            EqSliderRow("对比度", state.contrast) { v ->
                onUpdateColorEq(state.brightness, v, state.saturation, state.gamma)
            }
            EqSliderRow("饱和度", state.saturation) { v ->
                onUpdateColorEq(state.brightness, state.contrast, v, state.gamma)
            }
            EqSliderRow("伽马", state.gamma) { v ->
                onUpdateColorEq(state.brightness, state.contrast, state.saturation, v)
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = PlayerGlassTokens.MutedText,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
private fun SegmentChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) Color.White.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) PlayerGlassTokens.SeekFg else Color.White,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun EqSliderRow(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
            Text(
                text = if (value > 0) "+$value" else value.toString(),
                color = if (value != 0) PlayerGlassTokens.SeekFg else PlayerGlassTokens.MutedText,
                fontSize = 12.sp,
            )
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = -50f..50f,
            modifier = Modifier.height(28.dp),
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = PlayerGlassTokens.SeekFg,
                inactiveTrackColor = PlayerGlassTokens.SeekBg,
            ),
        )
    }
}
