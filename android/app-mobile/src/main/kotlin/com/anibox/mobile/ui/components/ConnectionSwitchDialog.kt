package com.anibox.mobile.ui.components

import android.os.Build
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.WifiOff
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnRouteMode
import com.anibox.core.model.FnSession
import com.anibox.mobile.auth.FnConnectionState
import com.anibox.mobile.auth.LoginHistoryStore
import com.anibox.mobile.auth.SessionStore
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 居中磨砂玻璃强弹窗：
 * 当检测到网络环境变化导致当前线路不可达（或登录过期）时弹出，
 * 引导用户提前切换并保存内网/外网地址；保存后启用自动模式，下次网络切换时自动完成切换。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectionSwitchDialog(
    state: FnConnectionState,
    session: FnSession,
    backdropLayer: GraphicsLayer? = null,
    backdropOriginInRoot: Offset = Offset.Zero,
    onSaveAndSwitch: (lanServer: String, wanServer: String, routeMode: FnRouteMode) -> Unit,
    onQuickSwitchAlternate: () -> Unit,
    onRelogin: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val cardMaxWidth = if (layout.isTablet) 460.dp else 380.dp
    val context = LocalContext.current
    BackHandler(enabled = true, onBack = onDismiss)
    val historyStore = remember(context) { LoginHistoryStore(context) }
    val historyServers = remember(historyStore) {
        historyStore.load()
            .filter { it.mode == "direct" && it.server.isNotBlank() }
            .map { it.server.trim() }
            .distinctBy { it.lowercase() }
    }

    var lanText by remember(session) { mutableStateOf(session.lanServer) }
    var wanText by remember(session) { mutableStateOf(session.wanServer) }
    var hintError by remember { mutableStateOf<String?>(null) }
    var cardOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    val isExpired = state is FnConnectionState.AuthExpired
    val accent = if (isExpired) Color(0xFFE5484D) else Color(0xFF2E6BE6)
    val failedRoute = (state as? FnConnectionState.Unreachable)?.routeLabel.orEmpty()
    val hasAlternate = session.alternateServers().isNotEmpty()
    val altLabel = when (session.activeRouteKind) {
        "lan" -> "外网"
        "wan" -> "内网"
        else -> "备用线路"
    }

    val quickLan = historyServers.filter { SessionStore.isPrivateUrl(it) && !it.equals(lanText, true) && !it.equals(wanText, true) }
    val quickWan = historyServers.filter {
        !it.equals(lanText, true) && !it.equals(wanText, true) &&
            (!SessionStore.isPrivateUrl(it) || it.contains("://100.") || it.startsWith("100."))
    }

    val canRealBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && backdropLayer != null
    val glassTint = when {
        canRealBlur && palette.isDark -> Color(0x70181B22)
        canRealBlur -> Color(0x78F7F8FA)
        palette.isDark -> Color(0xE81A1D24)
        else -> Color(0xECF4F5F7)
    }
    val innerBorder = if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.72f)
    val inputBg = if (palette.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
    val secondaryBtnBg = if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.07f)

    val shape = RoundedCornerShape(26.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.34f))
            // 强弹窗：点击空白遮罩不关闭，防止误触忽略
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = cardMaxWidth)
                .fillMaxWidth()
                .clip(shape)
                .onGloballyPositioned { cardOriginInRoot = it.positionInRoot() },
        ) {
            // 独立背景实时模糊层（绝不模糊前景文字与输入框）
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawWithContent {
                        if (canRealBlur && backdropLayer != null) {
                            val dx = backdropOriginInRoot.x - cardOriginInRoot.x
                            val dy = backdropOriginInRoot.y - cardOriginInRoot.y
                            translate(left = dx, top = dy) {
                                drawLayer(backdropLayer)
                            }
                        }
                    }
                    .then(
                        if (canRealBlur) {
                            Modifier.graphicsLayer {
                                renderEffect = BlurEffect(28f, 28f, TileMode.Clamp)
                            }
                        } else {
                            Modifier
                        },
                    )
                    .background(glassTint),
            )
            // 顶部内高光
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = if (palette.isDark) 0.08f else 0.34f),
                            1f to Color.Transparent,
                        ),
                    ),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, innerBorder, shape)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isExpired) Icons.Rounded.WifiOff else Icons.Rounded.SwapHoriz,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isExpired) "飞牛登录已过期" else "检测到网络环境变化",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                        )
                        Text(
                            text = if (isExpired) {
                                "请重新登录后继续使用"
                            } else if (failedRoute.isNotBlank()) {
                                "当前无法连接${failedRoute}服务器"
                            } else {
                                "当前无法连接服务器"
                            },
                            fontSize = 12.sp,
                            color = palette.text2,
                        )
                    }
                }

                if (!isExpired) {
                    Text(
                        text = "提前保存好内网与外网地址后，下次检测到网络切换时会自动切换。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = palette.text1,
                    )

                    DialogRouteField(
                        label = "内网地址",
                        value = lanText,
                        placeholder = "http://192.168.1.10:5666",
                        bg = inputBg,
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
                                HistoryAddressChip(label = s, bg = inputBg) { lanText = s }
                            }
                        }
                    }

                    DialogRouteField(
                        label = "外网地址",
                        value = wanText,
                        placeholder = "https://nas.example.com",
                        bg = inputBg,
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
                                HistoryAddressChip(label = s, bg = inputBg) { wanText = s }
                            }
                        }
                    }

                    if (!hintError.isNullOrBlank()) {
                        Text(text = hintError.orEmpty(), fontSize = 12.sp, color = palette.danger)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(AniBoxRadius.pill))
                                .background(secondaryBtnBg)
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "暂不处理",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text1,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1.25f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(AniBoxRadius.pill))
                                .background(accent)
                                .clickable {
                                    val lan = lanText.trim()
                                    val wan = wanText.trim()
                                    if (lan.isBlank() && wan.isBlank()) {
                                        hintError = "请至少填写一个地址"
                                        return@clickable
                                    }
                                    onSaveAndSwitch(lan, wan, FnRouteMode.AUTO)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (hasAlternate) "保存并自动切换" else "保存并切换",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                    }

                    if (hasAlternate) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(38.dp)
                                .clip(RoundedCornerShape(AniBoxRadius.pill))
                                .background(accent.copy(alpha = 0.14f))
                                .clickable(onClick = onQuickSwitchAlternate),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "直接切换至$altLabel",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (palette.isDark) Color(0xFF9EC0FF) else Color(0xFF2E6BE6),
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(AniBoxRadius.pill))
                                .background(secondaryBtnBg)
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "暂不处理",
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
                                .background(accent)
                                .clickable(onClick = onRelogin),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "重新登录",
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
}

@Composable
private fun DialogRouteField(
    label: String,
    value: String,
    placeholder: String,
    bg: Color,
    onValueChange: (String) -> Unit,
) {
    val palette = AniBoxColors.palette
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text2,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 13.sp,
                    color = palette.text2.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = palette.text0, fontSize = 13.sp),
                cursorBrush = SolidColor(Color(0xFF2E6BE6)),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun HistoryAddressChip(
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
