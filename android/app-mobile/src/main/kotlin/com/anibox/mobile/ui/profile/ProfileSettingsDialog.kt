package com.anibox.mobile.ui.profile

import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.ThemeMode

/**
 * 应用设置面板（用于平板分栏与搜索直达，与手机端主设置页完全统一组件与视觉风格）。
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
    onOpenDeviceShell: () -> Unit = {},
    onOpenRatingDisplay: () -> Unit,
    onOpenBackupRestore: () -> Unit,
    onOpenDiagnosticsLab: () -> Unit,
    onClearPosterCache: () -> Unit,
    onOpenAbout: () -> Unit,
    onDismiss: () -> Unit,
) {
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
        Column {
            SettingsSectionTitle("播放")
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

        Column {
            SettingsSectionTitle("显示")
            SettingsGroupCard {
                SettingsGroupRow(
                    icon = Icons.Rounded.Smartphone,
                    iconBgColor = Color(0xFF30D158),
                    title = "设备与交互",
                    subtitle = "全屏沉浸、导航栏布局与屏幕方向",
                    onClick = onOpenDeviceShell,
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.Palette,
                    iconBgColor = Color(0xFF636366),
                    title = "外观主题",
                    options = ThemeMode.entries.map { it to it.displayName },
                    selected = themeMode,
                    onSelect = onSelectThemeMode,
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.Speed,
                    iconBgColor = Color(0xFF0A84FF),
                    title = "界面性能",
                    options = UiPerformanceMode.entries.map { it to it.displayName },
                    selected = uiPerfConfig.mode,
                    onSelect = { mode -> onUpdateUiPerf(uiPerfConfig.copy(mode = mode)) },
                )
                SettingsCardDivider()
                SettingsGroupSwitchRow(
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

        Column {
            SettingsSectionTitle("缓存与数据")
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

        Column {
            SettingsSectionTitle("支持与关于")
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
