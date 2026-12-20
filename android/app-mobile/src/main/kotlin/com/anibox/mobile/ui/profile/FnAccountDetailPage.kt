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
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
    var confirmLogout by remember { mutableStateOf(false) }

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
                            .background(Color(0xFF30A46C)),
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
                                .background(Color(0xFF30A46C).copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "已连接",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF30A46C),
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

        // 2. 连接管理操作
        SettingsGroupCard {
            SettingsGroupRow(
                icon = Icons.Rounded.Dns,
                iconBgColor = Color(0xFF3E63DD),
                title = "服务器地址",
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
