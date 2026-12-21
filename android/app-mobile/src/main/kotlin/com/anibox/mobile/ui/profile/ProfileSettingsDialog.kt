package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.ThemeMode

/**
 * 重构后的应用设置页面：
 * 参考系统设置与 LumiPlayer 分层规范，按「播放」「显示」「缓存与数据」「支持与关于」四大分组，
 * 使用纯色大圆角分组卡 + 实心彩底圆角图标，层次清晰、视觉克制。
 */
@Composable
fun ProfileSettingsDialog(
    themeMode: ThemeMode,
    uiPerfConfig: UiPerformanceConfig,
    playerPrefs: PlayerPrefConfig,
    danmakuEnabled: Boolean,
    subtitleApiSummary: String,
    posterCacheSizeText: String,
    posterCacheHint: String?,
    ratingSummaryText: String,
    crashUnreadCount: Int = 0,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onUpdateUiPerf: (UiPerformanceConfig) -> Unit,
    onOpenPlaybackSettings: () -> Unit,
    onOpenDanmakuSettings: () -> Unit,
    onOpenSubtitleApiSettings: () -> Unit,
    onOpenRatingDisplay: () -> Unit,
    onOpenBackupRestore: () -> Unit,
    onOpenDiagnosticsLab: () -> Unit,
    onClearPosterCache: () -> Unit,
    onOpenAbout: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val playbackSummary = buildString {
        append(playerPrefs.hwdecMode.displayName)
        if (playerPrefs.defaultShader != ShaderPreset.OFF) {
            append(" / ")
            append(playerPrefs.defaultShader.displayName)
        }
    }

    ProfileSubPageScaffold(
        title = "应用设置",
        onBack = onDismiss,
    ) {
        // 1. 播放
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("播放")
            SettingsGroupCard {
                SettingsGroupRow(
                    icon = Icons.Rounded.PlayArrow,
                    iconBgColor = Color(0xFFFF7A1A),
                    title = "播放设置",
                    trailingText = playbackSummary,
                    onClick = onOpenPlaybackSettings,
                )
                SettingsCardDivider()
                SettingsGroupRow(
                    icon = Icons.Rounded.ChatBubbleOutline,
                    iconBgColor = Color(0xFF5E5CE6),
                    title = "弹幕设置",
                    trailingText = if (danmakuEnabled) "开" else "关",
                    onClick = onOpenDanmakuSettings,
                )
                SettingsCardDivider()
                SettingsGroupRow(
                    icon = Icons.Rounded.ClosedCaption,
                    iconBgColor = Color(0xFF30D158),
                    title = "在线字幕 / 字幕 API",
                    trailingText = subtitleApiSummary,
                    onClick = onOpenSubtitleApiSettings,
                )
            }
        }

        // 2. 显示
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("显示")
            SettingsGroupCard {
                SettingsSegmentedRow(
                    icon = Icons.Rounded.Palette,
                    iconBgColor = Color(0xFF636366),
                    title = "外观主题",
                    options = ThemeMode.entries.map { it to it.displayName },
                    selected = themeMode,
                    onSelect = onSelectThemeMode,
                )
                SettingsCardDivider()
                SettingsSegmentedRow(
                    icon = Icons.Rounded.Speed,
                    iconBgColor = Color(0xFF0A84FF),
                    title = "界面性能",
                    options = UiPerformanceMode.entries.map { it to it.displayName },
                    selected = uiPerfConfig.mode,
                    onSelect = { mode -> onUpdateUiPerf(uiPerfConfig.copy(mode = mode)) },
                )
                SettingsCardDivider()
                SettingsSwitchRow(
                    icon = Icons.Rounded.Animation,
                    iconBgColor = Color(0xFF8C72EE),
                    title = "界面动效",
                    checked = uiPerfConfig.motionEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateUiPerf(uiPerfConfig.copy(motionEnabled = enabled))
                    },
                )
                SettingsCardDivider()
                SettingsGroupRow(
                    icon = Icons.Rounded.Star,
                    iconBgColor = Color(0xFFF5B724),
                    title = "多平台评分显示",
                    trailingText = ratingSummaryText,
                    onClick = onOpenRatingDisplay,
                )
            }
        }

        // 3. 缓存与数据
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("缓存与数据")
            SettingsGroupCard {
                SettingsGroupRow(
                    icon = Icons.Rounded.DeleteOutline,
                    iconBgColor = Color(0xFFFF9F0A),
                    title = "清理海报缓存",
                    subtitle = posterCacheHint,
                    trailingText = posterCacheSizeText,
                    showChevron = false,
                    onClick = onClearPosterCache,
                )
                SettingsCardDivider()
                SettingsGroupRow(
                    icon = Icons.Rounded.Backup,
                    iconBgColor = Color(0xFF12A594),
                    title = "配置备份与恢复",
                    onClick = onOpenBackupRestore,
                )
            }
        }

        // 4. 支持与关于
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("支持与关于")
            SettingsGroupCard {
                SettingsGroupRow(
                    icon = Icons.Rounded.BugReport,
                    iconBgColor = Color(0xFFE06388),
                    title = "问题诊断",
                    trailingText = if (crashUnreadCount > 0) "$crashUnreadCount 条新异常" else null,
                    showAlertDot = crashUnreadCount > 0,
                    onClick = {
                        onDismiss()
                        onOpenDiagnosticsLab()
                    },
                )
                SettingsCardDivider()
                SettingsGroupRow(
                    icon = Icons.Rounded.Info,
                    iconBgColor = Color(0xFF8E8E93),
                    title = "关于 AniBox",
                    trailingText = "v${BuildConfig.VERSION_NAME}",
                    onClick = {
                        onDismiss()
                        onOpenAbout()
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingsCardDivider() {
    val palette = AniBoxColors.palette
    HorizontalDivider(
        color = palette.divider,
        thickness = 0.6.dp,
        modifier = Modifier.padding(start = 62.dp, end = 16.dp),
    )
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    iconBgColor: Color,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsSolidIconBadge(icon = icon, containerColor = iconBgColor)
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
            modifier = Modifier.weight(1f),
        )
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
private fun <T> SettingsSegmentedRow(
    icon: ImageVector,
    iconBgColor: Color,
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val palette = AniBoxColors.palette
    val trackBg = if (palette.isDark) Color(0xFF121620) else Color(0xFFF0F2F6)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsSolidIconBadge(icon = icon, containerColor = iconBgColor)
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text0,
                modifier = Modifier.weight(1f),
            )
            val currentLabel = options.firstOrNull { it.first == selected }?.second.orEmpty()
            Text(
                text = currentLabel,
                fontSize = 12.5.sp,
                color = palette.text2,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(trackBg)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            options.forEach { (value, label) ->
                val active = value == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (active) palette.primary else Color.Transparent)
                        .clickable { onSelect(value) }
                        .padding(vertical = 7.dp),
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
