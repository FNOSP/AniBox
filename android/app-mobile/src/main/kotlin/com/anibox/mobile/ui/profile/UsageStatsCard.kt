package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.app.LocalAppContainer
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

/**
 * 匿名使用统计独立卡片（挂载于「问题诊断 → 异常与日志」，与桌面端/Web 端诊断页口径一致）：
 * - 每日至多上报一次匿名 ID、版本号、系统类型、CPU 架构与日期，不含账号或内容信息；
 * - 支持用户随时开关，并提供手动验证上报入口。
 */
@Composable
fun UsageStatsCard(
    onStatusMessage: (String) -> Unit = {},
) {
    val reporter = LocalAppContainer.current?.usageStatsReporter ?: return
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val snap by reporter.snapshot.collectAsState()
    var testing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        reporter.refreshSnapshot()
    }

    val statusText = when {
        !snap.configured -> "非官方构建未启用"
        !snap.enabled -> "已关闭"
        snap.lastPingOk && snap.lastPingDay.isNotBlank() -> "最近上报 ${snap.lastPingDay}"
        snap.pendingDaysCount > 0 -> "待补报 ${snap.pendingDaysCount} 天"
        else -> "等待首次上报"
    }

    SettingsGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AniBoxAnimatedIcon(
                        imageVector = Icons.Rounded.BarChart,
                        contentDescription = null,
                        tint = palette.primary,
                        triggerKey = snap.enabled,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "匿名使用统计",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                }
                Switch(
                    checked = snap.enabled,
                    enabled = snap.configured,
                    onCheckedChange = { checked ->
                        reporter.setEnabled(checked)
                        onStatusMessage(if (checked) "已开启匿名使用统计" else "已关闭匿名使用统计")
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = palette.primaryOn,
                        checkedTrackColor = palette.primary,
                    ),
                )
            }

            Text(
                text = "每日最多上报一次匿名标识、版本号、系统与架构，不含账号、IP 或观看内容。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = palette.text2,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val idLabel = if (snap.anonIdShort.isNotBlank()) "ID ${snap.anonIdShort}  $statusText" else statusText
                Text(
                    text = idLabel,
                    fontSize = 12.sp,
                    color = if (snap.lastPingOk && snap.enabled) palette.success else palette.text2,
                )

                if (snap.configured && snap.enabled) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.primarySoft)
                            .clickable(enabled = !testing) {
                                testing = true
                                scope.launch {
                                    val res = reporter.ping(force = true)
                                    testing = false
                                    onStatusMessage(
                                        when {
                                            res.reported -> "匿名设备心跳上报成功"
                                            res.skippedReason.isNotBlank() -> res.skippedReason
                                            else -> "上报失败：${res.error.ifBlank { "网络不可达" }}"
                                        },
                                    )
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (testing) {
                            CircularProgressIndicator(
                                color = palette.primary,
                                strokeWidth = 1.8.dp,
                                modifier = Modifier.size(13.dp),
                            )
                        } else {
                            Text(
                                text = "立即上报",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}
