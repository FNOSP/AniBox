package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Star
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 独立设置页面弹窗：集中收纳播放画质、播放器与系统联调台、外观主题、缓存清理与关于信息。
 */
@Composable
fun ProfileSettingsDialog(
    isDark: Boolean,
    defaultShader: ShaderPreset,
    hwdecEnabled: Boolean,
    cacheSizeText: String,
    cacheHint: String?,
    ratingSummaryText: String,
    onToggleTheme: () -> Unit,
    onOpenRatingDisplay: () -> Unit,
    onOpenShaderPicker: () -> Unit,
    onToggleHwdec: (Boolean) -> Unit,
    onOpenDiagnosticsLab: () -> Unit,
    onClearCache: () -> Unit,
    onOpenAbout: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(24.dp))
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.96f else 0.98f))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "应用设置",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(palette.bg2.copy(alpha = 0.7f))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = palette.text1,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProfileSectionHeader("播放与调试")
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
                            trailingText = defaultShader.displayName,
                            onClick = onOpenShaderPicker,
                        )
                        ProfileSectionDivider()
                        ProfileSwitchItem(
                            icon = Icons.Rounded.Memory,
                            iconTint = Color(0xFF34B37E),
                            title = "硬件解码加速",
                            checked = hwdecEnabled,
                            onCheckedChange = onToggleHwdec,
                        )
                        ProfileSectionDivider()
                        ProfileMenuItem(
                            icon = Icons.Rounded.BugReport,
                            iconTint = Color(0xFFE06388),
                            title = "播放器与系统联调台",
                            subtitle = "超分测试、镜像探活、实时日志与诊断包",
                            onClick = {
                                onDismiss()
                                onOpenDiagnosticsLab()
                            },
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProfileSectionHeader("外观与存储")
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(palette.bg2.copy(alpha = 0.55f)),
                    ) {
                        ProfileSwitchItem(
                            icon = Icons.Rounded.DarkMode,
                            iconTint = Color(0xFF8C72EE),
                            title = "深色主题",
                            checked = isDark,
                            onCheckedChange = { want ->
                                if (want != isDark) onToggleTheme()
                            },
                        )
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
                            icon = Icons.Rounded.CleaningServices,
                            iconTint = Color(0xFF28A3C7),
                            title = "清理本地缓存",
                            subtitle = cacheHint,
                            trailingText = cacheSizeText,
                            onClick = onClearCache,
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
    }
}
