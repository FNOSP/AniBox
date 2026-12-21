package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 独立「播放设置」二级页：
 * 集中管理解码与画质、播放与字幕、手势与时间三大分组，修改即时落盘并同步到播放器。
 */
@Composable
fun PlaybackSettingsPage(
    prefs: PlayerPrefConfig,
    onUpdatePrefs: (PlayerPrefConfig) -> Unit,
    onOpenShaderPicker: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette

    ProfileSubPageScaffold(
        title = "播放设置",
        onBack = onDismiss,
    ) {
        // 1. 解码与画质
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("解码与画质")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.bg2.copy(alpha = 0.55f)),
            ) {
                ProfileMenuItem(
                    icon = Icons.Rounded.AutoAwesome,
                    iconTint = Color(0xFF5B7FFF),
                    title = "默认超分档位",
                    trailingText = prefs.defaultShader.displayName,
                    onClick = onOpenShaderPicker,
                )
                ProfileSectionDivider()
                ProfileSwitchItem(
                    icon = Icons.Rounded.AutoAwesome,
                    iconTint = Color(0xFF9E7BFF),
                    title = "动漫自动开启超分",
                    checked = prefs.autoAnimeShaderEnabled,
                    onCheckedChange = { enabled ->
                        onUpdatePrefs(prefs.copy(autoAnimeShaderEnabled = enabled))
                    },
                )
                ProfileSectionDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "硬件解码器",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                        )
                        Text(
                            text = prefs.hwdecMode.displayName,
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        HwdecMode.entries.forEach { mode ->
                            val selected = prefs.hwdecMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) palette.primary else palette.bg1.copy(alpha = 0.7f))
                                    .clickable {
                                        onUpdatePrefs(
                                            prefs.copy(
                                                hwdecMode = mode,
                                                hwdecEnabled = mode != HwdecMode.SOFTWARE,
                                            )
                                        )
                                    }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = mode.displayName,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) palette.primaryOn else palette.text1,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. 播放与字幕
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("播放与字幕")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.bg2.copy(alpha = 0.55f)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "字幕默认缩放",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                        )
                        Text(
                            text = String.format(Locale.US, "%.2fx", prefs.subtitleScale),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.primary,
                        )
                    }
                    Slider(
                        value = prefs.subtitleScale,
                        onValueChange = { raw ->
                            val snapped = (raw * 20f).roundToInt() / 20f
                            onUpdatePrefs(prefs.copy(subtitleScale = snapped.coerceIn(0.6f, 2.0f)))
                        },
                        valueRange = 0.6f..2.0f,
                        colors = SliderDefaults.colors(
                            thumbColor = palette.primary,
                            activeTrackColor = palette.primary,
                        ),
                    )
                }
                ProfileSectionDivider()
                ProfileSwitchItem(
                    icon = Icons.Rounded.SkipNext,
                    iconTint = Color(0xFF0090FF),
                    title = "播完自动连播下一集",
                    checked = prefs.autoPlayNext,
                    onCheckedChange = { enabled ->
                        onUpdatePrefs(prefs.copy(autoPlayNext = enabled))
                    },
                )
                ProfileSectionDivider()
                ProfileSwitchItem(
                    icon = Icons.Rounded.Headphones,
                    iconTint = Color(0xFF12A594),
                    title = "后台纯音频播放",
                    checked = prefs.backgroundAudioEnabled,
                    onCheckedChange = { enabled ->
                        onUpdatePrefs(prefs.copy(backgroundAudioEnabled = enabled))
                    },
                )
            }
        }

        // 3. 手势与时间
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("手势与时间")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.bg2.copy(alpha = 0.55f)),
            ) {
                ProfileSwitchItem(
                    icon = Icons.Rounded.TouchApp,
                    iconTint = Color(0xFFF76B15),
                    title = "滑动手势调节",
                    subtitle = "亮度、音量与进度拖动",
                    checked = prefs.gesturesEnabled,
                    onCheckedChange = { enabled ->
                        onUpdatePrefs(prefs.copy(gesturesEnabled = enabled))
                    },
                )
                ProfileSectionDivider()
                OptionChipRow(
                    title = "长按倍速",
                    options = PlayerPrefConfig.LONG_PRESS_SPEED_OPTIONS.map { sp ->
                        sp to String.format(Locale.US, "%.1fx", sp)
                    },
                    selected = prefs.longPressSpeed,
                    onSelect = { sp -> onUpdatePrefs(prefs.copy(longPressSpeed = sp)) },
                )
                ProfileSectionDivider()
                OptionChipRow(
                    title = "快进与快退步进",
                    options = PlayerPrefConfig.SEEK_STEP_OPTIONS.map { sec -> sec to "${sec} 秒" },
                    selected = prefs.seekStepSeconds,
                    onSelect = { sec -> onUpdatePrefs(prefs.copy(seekStepSeconds = sec)) },
                )
            }
        }
    }
}

@Composable
private fun <T> OptionChipRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEach { (value, label) ->
                val active = value == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) palette.primary else palette.bg1.copy(alpha = 0.7f))
                        .clickable { onSelect(value) }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) palette.primaryOn else palette.text1,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
