package com.anibox.mobile.ui.profile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.ThemeMode

/**
 * 本地脱敏配置备份与恢复页：
 * 支持一键复制备份码与从剪贴板恢复主题、播放偏好、评分显示、弹幕样式与自定义弹幕源。
 */
@Composable
fun SettingsBackupDialog(
    onRestored: (themeMode: ThemeMode?, playerPrefs: PlayerPrefConfig?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    var statusText by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    ProfileSubPageScaffold(
        title = "配置备份与恢复",
        onBack = onDismiss,
    ) {
        SettingsGroupCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "包含主题、界面性能、播放设置、多平台评分、弹幕样式与自定义弹幕源地址。",
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    color = palette.text1,
                )
                Text(
                    text = "不包含账号密码、登录凭据、字幕 API Key 或 Cookie。",
                    fontSize = 12.sp,
                    color = palette.text2,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.primary)
                    .clickable {
                        runCatching {
                            val code = SettingsBackupManager.exportBackupCode(context)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("AniBox 配置备份码", code))
                            isError = false
                            statusText = "已复制备份码（${code.length} 字符）"
                        }.onFailure { e ->
                            isError = true
                            statusText = "导出失败：${e.message}"
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = palette.primaryOn,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "复制备份码",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.primaryOn,
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.bg2.copy(alpha = 0.72f))
                    .clickable {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val raw = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (raw.isBlank()) {
                            isError = true
                            statusText = "剪贴板为空"
                            return@clickable
                        }
                        SettingsBackupManager.restoreFromBackupCode(context, raw)
                            .onSuccess { summary ->
                                isError = false
                                statusText = "已恢复：${summary.restoredSections.joinToString("、")}"
                                onRestored(summary.themeMode, summary.playerPrefs)
                            }
                            .onFailure { e ->
                                isError = true
                                statusText = e.message ?: "恢复失败"
                            }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentPaste,
                    contentDescription = null,
                    tint = palette.text0,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "从剪贴板恢复",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text0,
                )
            }
        }

        statusText?.let { msg ->
            Text(
                text = msg,
                fontSize = 12.5.sp,
                color = if (isError) palette.danger else palette.success,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}
