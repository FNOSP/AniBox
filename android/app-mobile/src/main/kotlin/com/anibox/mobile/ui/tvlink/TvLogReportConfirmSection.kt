package com.anibox.mobile.ui.tvlink

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.network.TvLogReportPayload
import com.anibox.mobile.ui.profile.SettingsCardDivider
import com.anibox.mobile.ui.profile.SettingsGroupCard
import com.anibox.mobile.ui.theme.AniBoxColors
import java.util.Locale

/**
 * 手机端扫码接收 TV 报错日志后的一键发工单表单区块：
 * - 展示 TV 设备型号、版本、触发场景与脱敏日志预览/复制；
 * - 问题描述默认自动预填电视报错摘要，用户可不打字直接一键发布，也可随手用手机键盘补充细节。
 */
@Composable
internal fun TvLogReportConfirmSection(
    report: TvLogReportPayload,
    message: String,
    onMessageChange: (String) -> Unit,
    contact: String,
    onContactChange: (String) -> Unit,
    includeLog: Boolean,
    onIncludeLogChange: (Boolean) -> Unit,
    fieldColors: TextFieldColors,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    var showLogPreview by remember { mutableStateOf(false) }
    var copiedHint by remember { mutableStateOf<String?>(null) }

    val logSizeText = remember(report.logText) {
        val kb = report.logText.toByteArray(Charsets.UTF_8).size / 1024.0
        String.format(Locale.US, "%.1f KB", kb)
    }

    // 1. 电视报错摘要与脱敏日志核验卡
    SettingsGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BugReport,
                        contentDescription = null,
                        tint = palette.danger,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = report.triggerSource.ifBlank { "电视报错日志" },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0A84FF).copy(alpha = 0.14f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "TV v${report.tvAppVersion}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF0A84FF),
                    )
                }
            }

            Text(
                text = "${report.tvModel.ifBlank { report.tvDevice }}  ${report.tvOsDesc}  ${report.tvArch}",
                fontSize = 12.sp,
                color = palette.text2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (report.errorSummary.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.danger.copy(alpha = 0.10f))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Text(
                        text = report.errorSummary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = palette.danger,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            SettingsCardDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showLogPreview = !showLogPreview }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (showLogPreview) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = Color(0xFF0A84FF),
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = if (showLogPreview) "收起脱敏日志" else "预览脱敏日志 ($logSizeText)",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF0A84FF),
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("AniBox TV 诊断日志", report.logText))
                            copiedHint = "已复制电视日志"
                        }
                        .padding(vertical = 4.dp, horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        tint = palette.text1,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = copiedHint ?: "复制日志",
                        fontSize = 12.sp,
                        color = if (copiedHint != null) palette.success else palette.text1,
                    )
                }
            }

            AnimatedVisibility(visible = showLogPreview) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 220.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.bg2.copy(alpha = 0.65f))
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    Text(
                        text = report.logText.take(12_000).ifBlank { "(日志为空)" },
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        color = palette.text1,
                    )
                }
            }
        }
    }

    // 2. 工单内容与联系方式（已预填，可直接一键发）
    SettingsGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = message,
                onValueChange = { if (it.length <= 1000) onMessageChange(it) },
                label = { Text("问题描述（已自动填入，可补充复现步骤）") },
                minLines = 3,
                maxLines = 5,
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = contact,
                onValueChange = { if (it.length <= 80) onContactChange(it) },
                label = { Text("联系方式（选填，邮箱或 QQ）") },
                singleLine = true,
                colors = fieldColors,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.bg2.copy(alpha = 0.45f))
                    .clickable { onIncludeLogChange(!includeLog) }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = includeLog,
                    onCheckedChange = onIncludeLogChange,
                    colors = CheckboxDefaults.colors(checkedColor = Color(0xFF0A84FF)),
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "附带电视完整脱敏诊断日志 ($logSizeText)",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text0,
                    )
                    Text(
                        text = "含电视环境、解码能力、${report.errorCount} 条报错记录与进程日志",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
            }
        }
    }
}
