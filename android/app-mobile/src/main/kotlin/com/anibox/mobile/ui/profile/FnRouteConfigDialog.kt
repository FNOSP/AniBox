package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.FnRouteMode
import com.anibox.core.model.FnSession
import com.anibox.mobile.auth.LoginHistoryStore
import com.anibox.mobile.auth.SessionStore
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 飞牛内外网双地址配置与线路切换弹窗（可在「飞牛账号」页、首页离线横幅与播放器报错页复用）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FnRouteConfigDialog(
    session: FnSession,
    onSave: (lanServer: String, wanServer: String, routeMode: FnRouteMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val cardMaxWidth = if (layout.isTablet) 460.dp else 380.dp
    val context = LocalContext.current
    val historyStore = remember(context) { LoginHistoryStore(context) }
    val historyServers = remember(historyStore) {
        historyStore.load()
            .filter { it.mode == "direct" && it.server.isNotBlank() }
            .map { it.server.trim() }
            .distinctBy { it.lowercase() }
    }

    var lanText by remember(session) { mutableStateOf(session.lanServer) }
    var wanText by remember(session) { mutableStateOf(session.wanServer) }
    var mode by remember(session) { mutableStateOf(session.parsedRouteMode) }
    var hintError by remember { mutableStateOf<String?>(null) }

    val cardBg = if (palette.isDark) Color(0xEC1B1F27) else Color(0xF5F6F8FB)
    val inputBg = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
    val borderColor = if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)

    val quickLan = historyServers.filter { SessionStore.isPrivateUrl(it) && !it.equals(lanText, true) && !it.equals(wanText, true) }
    val quickWan = historyServers.filter {
        !it.equals(lanText, true) && !it.equals(wanText, true) &&
            (!SessionStore.isPrivateUrl(it) || it.contains("://100.") || it.startsWith("100."))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.36f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = cardMaxWidth)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(cardBg)
                    .border(0.75.dp, borderColor, RoundedCornerShape(22.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "连接线路设置",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )

                // 线路策略三选一（同心圆角分段胶囊）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(inputBg)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FnRouteMode.entries.forEach { item ->
                        val selected = item == mode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (selected) Color(0xFF2E6BE6) else Color.Transparent)
                                .clickable { mode = item }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = item.label,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) Color.White else palette.text1,
                            )
                        }
                    }
                }

                // 内网地址
                RouteInputField(
                    label = "内网地址",
                    value = lanText,
                    placeholder = "http://192.168.1.10:5666",
                    inputBg = inputBg,
                    onValueChange = {
                        lanText = it
                        hintError = null
                    },
                )
                if (quickLan.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        quickLan.take(2).forEach { s ->
                            QuickHistoryChip(label = s, bg = inputBg) { lanText = s }
                        }
                    }
                }

                // 外网地址
                RouteInputField(
                    label = "外网地址",
                    value = wanText,
                    placeholder = "https://nas.example.com",
                    inputBg = inputBg,
                    onValueChange = {
                        wanText = it
                        hintError = null
                    },
                )
                if (quickWan.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        quickWan.take(2).forEach { s ->
                            QuickHistoryChip(label = s, bg = inputBg) { wanText = s }
                        }
                    }
                }

                if (!hintError.isNullOrBlank()) {
                    Text(
                        text = hintError.orEmpty(),
                        fontSize = 12.sp,
                        color = palette.danger,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(AniBoxRadius.pill))
                            .background(inputBg)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "取消",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text1,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(AniBoxRadius.pill))
                            .background(Color(0xFF2E6BE6))
                            .clickable {
                                if (lanText.isBlank() && wanText.isBlank()) {
                                    hintError = "请至少填写一个服务器地址"
                                    return@clickable
                                }
                                onSave(lanText.trim(), wanText.trim(), mode)
                                onDismiss()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "保存并检测",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RouteInputField(
    label: String,
    value: String,
    placeholder: String,
    inputBg: Color,
    onValueChange: (String) -> Unit,
) {
    val palette = AniBoxColors.palette
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text2,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(inputBg)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 13.sp,
                    color = palette.text2.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = palette.text0,
                    fontSize = 13.sp,
                ),
                cursorBrush = SolidColor(Color(0xFF2E6BE6)),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun QuickHistoryChip(
    label: String,
    bg: Color,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(AniBoxRadius.pill))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label.removePrefix("http://").removePrefix("https://"),
            fontSize = 12.sp,
            color = palette.text1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
