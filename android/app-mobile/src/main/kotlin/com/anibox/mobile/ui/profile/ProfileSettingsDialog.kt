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
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.ThemeMode

/**
 * 应用设置主页面：按「播放」「外观与数据」「支持与关于」三组分层组织。
 */
@Composable
fun ProfileSettingsDialog(
    themeMode: ThemeMode,
    playerPrefs: PlayerPrefConfig,
    cacheSizeText: String,
    cacheHint: String?,
    ratingSummaryText: String,
    crashUnreadCount: Int = 0,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onOpenPlaybackSettings: () -> Unit,
    onOpenRatingDisplay: () -> Unit,
    onOpenBackupRestore: () -> Unit,
    onOpenDiagnosticsLab: () -> Unit,
    onClearCache: () -> Unit,
    onOpenAbout: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val playbackSummary = buildString {
        append(playerPrefs.hwdecMode.displayName)
        if (playerPrefs.defaultShader != com.anibox.core.model.ShaderPreset.OFF) {
            append(" / ")
            append(playerPrefs.defaultShader.displayName)
        }
    }

    ProfileSubPageScaffold(
        title = "应用设置",
        onBack = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("播放")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.bg2.copy(alpha = 0.55f)),
            ) {
                ProfileMenuItem(
                    icon = Icons.Rounded.PlayCircleOutline,
                    iconTint = Color(0xFF5B7FFF),
                    title = "播放设置",
                    trailingText = playbackSummary,
                    onClick = onOpenPlaybackSettings,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("外观与数据")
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
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "外观主题",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                        )
                        Text(
                            text = themeMode.displayName,
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            val selected = mode == themeMode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) palette.primary else palette.bg1.copy(alpha = 0.7f))
                                    .clickable { onSelectThemeMode(mode) }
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
                ProfileSectionDivider()
                ProfileMenuItem(
                    icon = Icons.Rounded.Star,
                    iconTint = Color(0xFFF5B724),
                    title = "多平台评分显示",
                    trailingText = ratingSummaryText,
                    onClick = onOpenRatingDisplay,
                )
                ProfileSectionDivider()
                ProfileMenuItem(
                    icon = Icons.Rounded.Backup,
                    iconTint = Color(0xFF12A594),
                    title = "配置备份与恢复",
                    onClick = onOpenBackupRestore,
                )
                ProfileSectionDivider()
                ProfileMenuItem(
                    icon = Icons.Rounded.CleaningServices,
                    iconTint = Color(0xFF28A3C7),
                    title = "清理本地缓存",
                    subtitle = cacheHint,
                    trailingText = cacheSizeText,
                    onClick = onClearCache,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("支持与关于")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.bg2.copy(alpha = 0.55f)),
            ) {
                ProfileMenuItem(
                    icon = Icons.Rounded.BugReport,
                    iconTint = Color(0xFFE06388),
                    title = "问题诊断",
                    trailingText = if (crashUnreadCount > 0) "$crashUnreadCount 条新异常" else null,
                    onClick = {
                        onDismiss()
                        onOpenDiagnosticsLab()
                    },
                )
                ProfileSectionDivider()
                ProfileMenuItem(
                    icon = Icons.Rounded.Info,
                    iconTint = palette.text1,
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
