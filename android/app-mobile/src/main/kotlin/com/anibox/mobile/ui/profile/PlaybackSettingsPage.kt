package com.anibox.mobile.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.mobile.device.DeviceShellPrefStore
import com.anibox.mobile.ui.theme.AniBoxColors
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 独立「播放设置」二级页：
 * 统一采用大圆角 22dp 卡片、实心彩底图标、Apple 胶囊开关与分段选择器。
 */
@Composable
fun PlaybackSettingsPage(
    prefs: PlayerPrefConfig,
    onUpdatePrefs: (PlayerPrefConfig) -> Unit,
    onOpenShaderPicker: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val context = LocalContext.current
    DeviceShellPrefStore.ensureLoaded(context)
    val shellConfig by DeviceShellPrefStore.state.collectAsState()

    ProfileSubPageScaffold(
        title = "播放设置",
        onBack = onDismiss,
    ) {
        // 1. 解码与画质
        Column {
            SettingsSectionTitle("解码与画质")
            SettingsGroupCard {
                SettingsGroupRow(
                    icon = Icons.Rounded.AutoAwesome,
                    iconBgColor = Color(0xFF5B7FFF),
                    title = "默认超分档位",
                    trailingText = prefs.defaultShader.displayName,
                    onClick = onOpenShaderPicker,
                )
                SettingsCardDivider()
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.AutoAwesome,
                    iconBgColor = Color(0xFF9E7BFF),
                    title = "动漫自动开启超分",
                    checked = prefs.autoAnimeShaderEnabled,
                    onCheckedChange = { enabled ->
                        onUpdatePrefs(prefs.copy(autoAnimeShaderEnabled = enabled))
                    },
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.Tune,
                    iconBgColor = Color(0xFF0A84FF),
                    title = "播放内核",
                    options = PlaybackEngineMode.entries.map { it to it.displayName },
                    selected = prefs.engineMode,
                    onSelect = { mode ->
                        onUpdatePrefs(prefs.copy(engineMode = mode))
                    },
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.Memory,
                    iconBgColor = Color(0xFF30D158),
                    title = "硬件解码器",
                    options = HwdecMode.entries.map { it to it.displayName },
                    selected = prefs.hwdecMode,
                    onSelect = { mode ->
                        onUpdatePrefs(
                            prefs.copy(
                                hwdecMode = mode,
                                hwdecEnabled = mode != HwdecMode.SOFTWARE,
                            )
                        )
                    },
                )
            }
        }

        // 2. 播放与字幕
        Column {
            SettingsSectionTitle("播放与字幕")
            SettingsGroupCard {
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
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                        )
                        Text(
                            text = String.format(Locale.US, "%.2fx", prefs.subtitleScale),
                            fontSize = 13.sp,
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
                            thumbColor = Color.White,
                            activeTrackColor = palette.primary,
                        ),
                    )
                }
                SettingsCardDivider(startPadding = 16.dp)
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.ScreenRotation,
                    iconBgColor = Color(0xFF30D158),
                    title = "播放时自动横屏",
                    subtitle = "横屏影片自动横屏，竖屏短剧自动适配",
                    checked = shellConfig.forceLandscapeInPlayer,
                    onCheckedChange = { enabled ->
                        DeviceShellPrefStore.update(context) { it.copy(forceLandscapeInPlayer = enabled) }
                    },
                )
                SettingsCardDivider()
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.SkipNext,
                    iconBgColor = Color(0xFF0A84FF),
                    title = "播完自动连播下一集",
                    checked = prefs.autoPlayNext,
                    onCheckedChange = { enabled ->
                        onUpdatePrefs(prefs.copy(autoPlayNext = enabled))
                    },
                )
                SettingsCardDivider()
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.Headphones,
                    iconBgColor = Color(0xFF12A594),
                    title = "后台纯音频播放",
                    checked = prefs.backgroundAudioEnabled,
                    onCheckedChange = { enabled ->
                        onUpdatePrefs(prefs.copy(backgroundAudioEnabled = enabled))
                    },
                )
            }
        }

        // 3. 手势与时间
        Column {
            SettingsSectionTitle("手势与时间")
            SettingsGroupCard {
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.TouchApp,
                    iconBgColor = Color(0xFFFF7A1A),
                    title = "滑动手势调节",
                    subtitle = "亮度、音量与进度拖动",
                    checked = prefs.gesturesEnabled,
                    onCheckedChange = { enabled ->
                        onUpdatePrefs(prefs.copy(gesturesEnabled = enabled))
                    },
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.Speed,
                    iconBgColor = Color(0xFF5E5CE6),
                    title = "长按倍速",
                    options = PlayerPrefConfig.LONG_PRESS_SPEED_OPTIONS.map { sp ->
                        sp to String.format(Locale.US, "%.1fx", sp)
                    },
                    selected = prefs.longPressSpeed,
                    onSelect = { sp -> onUpdatePrefs(prefs.copy(longPressSpeed = sp)) },
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.FastForward,
                    iconBgColor = Color(0xFF00A2C7),
                    title = "双击快进与快退步进",
                    options = PlayerPrefConfig.SEEK_STEP_OPTIONS.map { sec -> sec to "${sec} 秒" },
                    selected = prefs.seekStepSeconds,
                    onSelect = { sec -> onUpdatePrefs(prefs.copy(seekStepSeconds = sec)) },
                )
            }
        }
    }
}
