package com.anibox.mobile.ui.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.mobile.R
import com.anibox.mobile.auth.FnConnectionState
import com.anibox.mobile.auth.LocalFnConnectionManager
import com.anibox.mobile.ui.components.LiquidConfirmDialog
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 飞牛账号与连接管理全屏二级页：
 * - 展示当前已连接的飞牛用户名、服务器地址与在线状态
 * - 提供「切换服务器 / 重新登录」与「退出飞牛账号」操作
 */
@Composable
fun FnAccountDetailPage(
    session: FnSession,
    onSwitchServer: () -> Unit,
    onLogout: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val connectionManager = LocalFnConnectionManager.current
    val connState = connectionManager?.state?.collectAsState()?.value ?: FnConnectionState.Idle
    val isChecking = connectionManager?.isChecking?.collectAsState()?.value ?: false
    val lastProbe = connectionManager?.lastProbeSummary?.collectAsState()?.value
    var confirmLogout by remember { mutableStateOf(false) }
    var showRouteConfig by remember { mutableStateOf(false) }

    val statusText: String
    val statusColor: Color
    when (connState) {
        is FnConnectionState.Connected -> {
            statusText = if (connState.routeLabel.isNotBlank()) "已连接 ${connState.routeLabel}" else "已连接"
            statusColor = Color(0xFF30A46C)
        }
        is FnConnectionState.Checking -> {
            statusText = "检测中…"
            statusColor = Color(0xFF3E63DD)
        }
        is FnConnectionState.Unreachable -> {
            statusText = "无法连接"
            statusColor = Color(0xFFE59500)
        }
        is FnConnectionState.AuthExpired -> {
            statusText = "登录已过期"
            statusColor = palette.danger
        }
        FnConnectionState.Idle -> {
            statusText = if (session.activeRouteLabel.isNotBlank()) session.activeRouteLabel else "待检测"
            statusColor = palette.text2
        }
    }

    ProfileSubPageScaffold(
        title = "飞牛账号",
        onBack = onDismiss,
        scrollable = true,
    ) {
        // 1. 当前账号与服务器信息卡
        SettingsGroupCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(modifier = Modifier.size(56.dp)) {
                    Image(
                        painter = painterResource(id = R.drawable.anibox_logo),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(14.dp)),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(if (palette.isDark) Color(0xFF1A1E26) else Color.White)
                            .padding(2.dp)
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = session.username.ifBlank { "飞牛用户" },
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(statusColor.copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = statusText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = statusColor,
                            )
                        }
                    }
                    Text(
                        text = session.server,
                        fontSize = 13.sp,
                        color = palette.text2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 2. 内外网线路与连接检测
        SettingsGroupCard {
            SettingsGroupRow(
                icon = Icons.Rounded.Router,
                iconBgColor = Color(0xFF2E6BE6),
                title = "线路策略",
                trailingText = session.parsedRouteMode.label,
                onClick = { showRouteConfig = true },
            )
            SettingsGroupRow(
                icon = Icons.Rounded.Lan,
                iconBgColor = Color(0xFF30A46C),
                title = "内网地址",
                trailingText = session.lanServer.removePrefix("http://").removePrefix("https://").ifBlank { "未设置" },
                onClick = { showRouteConfig = true },
            )
            SettingsGroupRow(
                icon = Icons.Rounded.Public,
                iconBgColor = Color(0xFF6E56CF),
                title = "外网地址",
                trailingText = session.wanServer.removePrefix("http://").removePrefix("https://").ifBlank { "未设置" },
                onClick = { showRouteConfig = true },
            )
            val probeTrailing = when {
                isChecking -> "检测中…"
                lastProbe != null -> lastProbe.detail
                else -> "点击检测"
            }
            SettingsGroupRow(
                icon = Icons.Rounded.Refresh,
                iconBgColor = Color(0xFF0090FF),
                title = "立即检测连通性",
                trailingText = probeTrailing,
                showChevron = false,
                onClick = {
                    if (!isChecking) {
                        connectionManager?.checkNow(force = true, userTriggered = true)
                    }
                },
            )
        }

        // 3. 连接管理操作
        SettingsGroupCard {
            SettingsGroupRow(
                icon = Icons.Rounded.Dns,
                iconBgColor = Color(0xFF3E63DD),
                title = "当前活跃地址",
                trailingText = session.server.removePrefix("http://").removePrefix("https://"),
                showChevron = false,
                onClick = {},
            )
            SettingsGroupRow(
                icon = Icons.Rounded.SwapHoriz,
                iconBgColor = Color(0xFF0090FF),
                title = "切换服务器或账号",
                onClick = {
                    onDismiss()
                    onSwitchServer()
                },
            )
        }

        // 3. 退出账号按钮
        SettingsGroupCard {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .glasmioPressScale(0.98f)
                    .clickable {
                        confirmLogout = true
                    }
                    .padding(vertical = 15.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "退出账号",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.danger,
                )
            }
        }
    }

    if (showRouteConfig) {
        FnRouteConfigDialog(
            session = session,
            onSave = { lan, wan, mode ->
                connectionManager?.updateRoutes(lan, wan, mode)
            },
            onDismiss = { showRouteConfig = false },
        )
    }

    if (confirmLogout) {
        LiquidConfirmDialog(
            title = "退出飞牛账号",
            message = "退出后将断开与当前服务器的连接，确定要退出吗？",
            confirmText = "退出",
            cancelText = "取消",
            destructive = true,
            onConfirm = {
                confirmLogout = false
                onLogout()
                onDismiss()
            },
            onDismiss = { confirmLogout = false },
        )
    }
}
