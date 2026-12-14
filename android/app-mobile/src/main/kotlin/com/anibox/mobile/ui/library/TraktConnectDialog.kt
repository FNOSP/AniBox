package com.anibox.mobile.ui.library

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.core.model.TraktDeviceCode
import com.anibox.core.model.TraktStatus
import com.anibox.core.network.TraktClient
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 1:1 复刻桌面端 TraktConnectModal.tsx：
 * - 自动请求设备授权码 + 大号等宽显示 + 一键复制 + 一键跳转浏览器授权页
 * - 自动轮询授权状态 + 倒计时 + 可选自定义 Client ID / Secret
 */
@Composable
fun TraktConnectDialog(
    traktClient: TraktClient,
    status: TraktStatus,
    onConnected: (TraktStatus) -> Unit,
    onStatusChanged: (TraktStatus) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()

    var codeData by remember { mutableStateOf<TraktDeviceCode?>(null) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    var remainSec by remember { mutableIntStateOf(0) }
    var flowNonce by remember { mutableIntStateOf(0) }

    var customOpen by remember { mutableStateOf(false) }
    var customCid by remember { mutableStateOf(status.customClientId) }
    var customSecret by remember { mutableStateOf("") }

    // 申请设备授权码 + 后台轮询
    LaunchedEffect(flowNonce) {
        busy = true
        errorMsg = ""
        codeData = null
        val res = traktClient.startDeviceAuth()
        busy = false
        val dc = res.getOrElse { e ->
            errorMsg = e.message ?: "获取授权码失败"
            return@LaunchedEffect
        }
        codeData = dc
        remainSec = dc.expiresIn.coerceAtLeast(60)
        var intervalSec = dc.interval.coerceAtLeast(3)

        // 倒计时协程
        val timerJob = launch {
            while (remainSec > 0) {
                delay(1000L)
                remainSec = (remainSec - 1).coerceAtLeast(0)
            }
        }

        try {
            while (remainSec > 0) {
                delay(intervalSec * 1000L)
                val poll = traktClient.pollDeviceAuth(dc.deviceCode)
                when (poll.status) {
                    "ok" -> {
                        val s = poll.session ?: traktClient.getStatus()
                        onConnected(s)
                        onDismiss()
                        return@LaunchedEffect
                    }
                    "expired" -> {
                        errorMsg = "授权码已过期，请重新获取"
                        codeData = null
                        return@LaunchedEffect
                    }
                    "denied" -> {
                        errorMsg = poll.error.ifBlank { "授权请求已被拒绝" }
                        codeData = null
                        return@LaunchedEffect
                    }
                    "slow_down" -> intervalSec = (intervalSec + 3).coerceAtMost(30)
                }
            }
        } finally {
            timerJob.cancel()
        }
    }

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
                    text = "连接 Trakt",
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

            if (errorMsg.isNotBlank()) {
                Text(
                    text = errorMsg,
                    fontSize = 12.sp,
                    color = Color(0xFFE5484D),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x1AE5484D))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }

            if (busy && codeData == null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp, color = palette.primary)
                    Spacer(modifier = Modifier.size(10.dp))
                    Text("正在生成授权码…", fontSize = 13.sp, color = palette.text1)
                }
            } else if (codeData != null) {
                val dc = codeData!!
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = dc.userCode,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 2.sp,
                        color = palette.text0,
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.primary.copy(alpha = 0.12f))
                            .clickable {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Trakt Code", dc.userCode))
                                copied = true
                                scope.launch {
                                    delay(1800L)
                                    copied = false
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = palette.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = if (copied) "已复制" else "复制",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.primary,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.primary)
                            .clickable {
                                runCatching {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(dc.verificationUrl.ifBlank { "https://trakt.tv/activate" }))
                                    context.startActivity(intent)
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = palette.primaryOn, modifier = Modifier.size(14.dp))
                        Text("打开授权页面", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
                    }
                    Text(
                        text = "剩余 ${remainSec / 60}:${(remainSec % 60).toString().padStart(2, '0')}",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.primary)
                        .clickable { flowNonce++ }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text("重新获取授权码", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
                }
            }

            // 折叠式自定义应用凭证
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .clickable { customOpen = !customOpen }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Icons.Rounded.Settings, null, tint = palette.text2, modifier = Modifier.size(14.dp))
                    Text(
                        text = if (status.clientSource == "custom") "自定义应用凭证（已启用）" else "使用自定义应用凭证",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }

                if (customOpen) {
                    OutlinedTextField(
                        value = customCid,
                        onValueChange = { customCid = it },
                        placeholder = { Text("Trakt Client ID（必填）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = customSecret,
                        onValueChange = { customSecret = it },
                        placeholder = { Text("Client Secret（可选）", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.primary)
                                .clickable {
                                    if (customCid.isNotBlank()) {
                                        val next = traktClient.setCustomCredentials(customCid, customSecret.ifBlank { null })
                                        onStatusChanged(next)
                                        customOpen = false
                                        flowNonce++
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text("保存并重连", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = palette.primaryOn)
                        }
                        if (status.clientSource == "custom") {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                                    .clickable {
                                        val next = traktClient.clearCustomCredentials()
                                        customCid = ""
                                        customSecret = ""
                                        onStatusChanged(next)
                                        customOpen = false
                                        flowNonce++
                                    }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text("恢复内置应用", fontSize = 12.sp, color = palette.text1)
                            }
                        }
                    }
                }
            }
        }
    }
}
