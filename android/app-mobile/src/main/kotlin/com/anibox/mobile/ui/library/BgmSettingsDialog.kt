package com.anibox.mobile.ui.library

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.core.model.BgmAccountState
import com.anibox.core.model.BgmCollectStats
import com.anibox.core.network.BgmAccountClient
import com.anibox.mobile.ui.components.LiquidConfirmDialog
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

private val BGM_PRIORITY_OPTIONS = listOf(
    "local" to "本地优先",
    "bangumi" to "Bangumi 优先",
    "time" to "最新优先",
)

/**
 * 1:1 复刻桌面端 BgmSettingsModal.tsx：
 * - 粘贴 Bangumi Access Token 验证绑定 + 一键前往官网生成令牌
 * - 已连接状态统计（在看 / 想看 / 看过 / 搁置 / 放弃）+ 冲突同步策略 + 立即同步 / 更换令牌 / 退出登录
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BgmSettingsDialog(
    bgmClient: BgmAccountClient,
    acct: BgmAccountState,
    stats: BgmCollectStats,
    onAccountChanged: (BgmAccountState, BgmCollectStats) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    var token by remember { mutableStateOf("") }
    var rememberNew by remember { mutableStateOf(acct.remember) }
    var rebindMode by remember { mutableStateOf(false) }
    var priority by remember { mutableStateOf(bgmClient.getSyncPriority()) }
    var busy by remember { mutableStateOf(false) }
    var errMsg by remember { mutableStateOf("") }
    var noteMsg by remember { mutableStateOf("") }
    var confirmLogout by remember { mutableStateOf(false) }

    val showBindForm = !acct.bound || rebindMode

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(if (palette.isDark) Color(0xFF151926) else Color(0xFFF7F9FC))
                .border(1.dp, palette.border, RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (acct.bound) "Bangumi 同步设置" else "连接 Bangumi 账号",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = palette.text0, modifier = Modifier.size(16.dp))
                }
            }

            if (acct.bound) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (acct.verified) Color(0xFF30A46C) else Color(0xFFE5A000)),
                        )
                        Text(
                            text = acct.nickname.ifBlank { acct.username.ifBlank { "已连接" } },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = "共 ${stats.total} 部追番",
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BgmMiniPill("在看 ${stats.doing}")
                        BgmMiniPill("想看 ${stats.wish}")
                        BgmMiniPill("看过 ${stats.collect}")
                        BgmMiniPill("搁置 ${stats.onHold}")
                        BgmMiniPill("放弃 ${stats.dropped}")
                    }
                }
            }

            if (showBindForm) {
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    placeholder = { Text("粘贴 Bangumi Access Token", fontSize = 13.sp) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://next.bgm.tv/demo/access-token"))
                                )
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = palette.primary, modifier = Modifier.size(14.dp))
                    Text(
                        text = "前往 Bangumi 官网生成访问令牌",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.primary,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { rememberNew = !rememberNew },
                ) {
                    Checkbox(
                        checked = rememberNew,
                        onCheckedChange = { rememberNew = it },
                        enabled = !busy,
                    )
                    Text("记住此账号", fontSize = 12.5.sp, color = palette.text1)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (acct.bound && rebindMode) {
                        Box(
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                .clickable { rebindMode = false }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text("取消", fontSize = 12.5.sp, color = palette.text1)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (token.isNotBlank() && !busy) palette.primary else palette.primary.copy(alpha = 0.45f))
                            .clickable(enabled = token.isNotBlank() && !busy) {
                                scope.launch {
                                    busy = true
                                    errMsg = ""
                                    noteMsg = ""
                                    bgmClient.bindToken(token, rememberNew)
                                        .onSuccess { nextAcct ->
                                            token = ""
                                            rebindMode = false
                                            // 绑定成功后顺手拉取一次远端收藏
                                            val syncRes = bgmClient.syncCollections(priority)
                                            val nextStats = syncRes.getOrNull()?.second ?: bgmClient.getCachedStats()
                                            onAccountChanged(nextAcct, nextStats)
                                            noteMsg = "已连接 ${nextAcct.username}，共 ${nextStats.total} 部追番"
                                        }
                                        .onFailure { e ->
                                            errMsg = e.message ?: "连接 Bangumi 失败"
                                        }
                                    busy = false
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = if (busy) "验证连接中…" else if (acct.bound) "更新令牌" else "连接 Bangumi",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.primaryOn,
                        )
                    }
                }
            } else {
                // 冲突同步策略
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("冲突同步策略", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text2)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BGM_PRIORITY_OPTIONS.forEach { (key, label) ->
                            val active = priority == key
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(999.dp))
                                    .then(
                                        if (active) Modifier.background(palette.primary)
                                        else Modifier.liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                    )
                                    .clickable {
                                        priority = key
                                        bgmClient.setSyncPriority(key)
                                    }
                                    .padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (active) palette.primaryOn else palette.text1,
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                            .clickable(enabled = !busy) { rebindMode = true }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("更换令牌", fontSize = 12.sp, color = palette.text1)
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.danger.copy(alpha = 0.14f))
                            .clickable(enabled = !busy) {
                                confirmLogout = true
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Logout, null, tint = palette.danger, modifier = Modifier.size(13.dp))
                        Text("退出", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.danger)
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.primary)
                            .clickable(enabled = !busy) {
                                scope.launch {
                                    busy = true
                                    errMsg = ""
                                    noteMsg = ""
                                    bgmClient.syncCollections(priority)
                                        .onSuccess { (res, nextStats) ->
                                            onAccountChanged(acct, nextStats)
                                            noteMsg = res.message
                                        }
                                        .onFailure { e ->
                                            errMsg = e.message ?: "同步失败"
                                        }
                                    busy = false
                                }
                            }
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Refresh, null, tint = palette.primaryOn, modifier = Modifier.size(14.dp))
                        Text(
                            text = if (busy) " 同步中…" else " 立即同步",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.primaryOn,
                        )
                    }
                }
            }

            if (errMsg.isNotBlank()) {
                Text(
                    text = errMsg,
                    fontSize = 12.sp,
                    color = Color(0xFFE5484D),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x1AE5484D))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            if (noteMsg.isNotBlank() && errMsg.isBlank()) {
                Text(
                    text = noteMsg,
                    fontSize = 12.sp,
                    color = Color(0xFF30A46C),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x1A30A46C))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }

    if (confirmLogout) {
        LiquidConfirmDialog(
            title = "退出 Bangumi",
            message = "退出后将解绑当前 Bangumi 令牌，确定要退出吗？",
            confirmText = "退出",
            cancelText = "取消",
            destructive = true,
            useOverlayHost = false,
            onConfirm = {
                confirmLogout = false
                val cleared = bgmClient.unbind()
                onAccountChanged(cleared, BgmCollectStats())
                onDismiss()
            },
            onDismiss = { confirmLogout = false },
        )
    }
}

@Composable
private fun BgmMiniPill(text: String) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text, fontSize = 11.sp, color = palette.text1)
    }
}
