package com.anibox.mobile.ui.music.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GppMaybe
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 手机端「开启在线音乐模式」合规与免责条款确认弹窗：
 * - 初次打开默认使用纯本地原版飞牛音乐界面；
 * - 任何入口尝试开启在线音乐模式或启用 Web 端在线音乐源时，必须先完整阅读并手动勾选确认本条款，
 *   明确声明 AniBox 不收集、不存储、不托管、不分发任何第三方在线资源，避免版权与法律风险。
 */
@Composable
fun MusicOnlineDisclaimerDialog(
    actionLabel: String = "确认并开启在线模式",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    var acknowledged by remember { mutableStateOf(false) }

    val cardBg = if (palette.isDark) Color(0xFF181E2B) else Color(0xFFFAFBFD)
    val boxBg = if (palette.isDark) Color.White.copy(alpha = 0.05f) else Color(0xFFEFF3FB)
    val warnTint = Color(0xFFE59500)
    val warnBg = warnTint.copy(alpha = if (palette.isDark) 0.16f else 0.12f)
    val primaryBg = Color(0xFF3E63DD)
    val primaryFg = Color.White
    val cancelBg = if (palette.isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.06f)
    val borderColor = if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF3E63DD).copy(alpha = 0.14f)

    val layout = LocalAniBoxLayout.current
    val cardMaxWidth = if (layout.isTablet) 480.dp else 400.dp

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 22.dp, vertical = 16.dp)
                .widthIn(max = cardMaxWidth)
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(cardBg)
                .border(1.dp, borderColor, RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(warnBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GppMaybe,
                        contentDescription = null,
                        tint = warnTint,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "在线音乐模式免责声明",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Text(
                        text = "请仔细阅读并手动确认后方可开启",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(boxBg)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MusicClauseItem(
                    title = "1. 不收集、不存储、不分发",
                    body = "AniBox 仅为本地私有媒体库（飞牛 NAS 等）播放与管理工具，软件本身不内置、不收集、不存储、不托管、不分发任何第三方在线音乐、歌词或版权作品。",
                )
                MusicClauseItem(
                    title = "2. 第三方源完全独立",
                    body = "开启在线模式后所连接的在线接口、社区脚本插件或解析服务均由您自行配置并指向第三方网络站点，其内容合法性、版权归属及隐私风险均与本软件作者及贡献者无关。",
                )
                MusicClauseItem(
                    title = "3. 严格遵守版权法规",
                    body = "请仅将在线模式用于个人学习、技术研究或访问您已获合法授权的音频内容，严禁用于侵犯著作权、批量抓取或任何商业传播行为。",
                )
                MusicClauseItem(
                    title = "4. 默认关闭与风险自担",
                    body = "在线模式默认保持关闭并优先呈现原版纯本地界面。开启及后续使用产生的一切版权与法律责任均由您本人自行承担，您可随时切换回原版界面或关闭在线开关。",
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { acknowledged = !acknowledged }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (acknowledged) primaryBg else cancelBg)
                        .border(
                            width = if (acknowledged) 0.dp else 1.dp,
                            color = if (acknowledged) Color.Transparent else palette.text2.copy(alpha = 0.35f),
                            shape = RoundedCornerShape(6.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (acknowledged) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(
                    text = "我已完整阅读并知晓上述条款，确认 AniBox 不收集、不分发任何在线资源，自行承担开启后的版权与合规责任",
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = palette.text0,
                    modifier = Modifier.weight(1f),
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
                        .glasmioPressScale(0.96f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(cancelBg)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "保持原版界面",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text0,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1.25f)
                        .height(42.dp)
                        .glasmioPressScale(if (acknowledged) 0.96f else 1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (acknowledged) primaryBg else primaryBg.copy(alpha = 0.32f))
                        .clickable(enabled = acknowledged, onClick = onConfirm),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = actionLabel,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (acknowledged) primaryFg else primaryFg.copy(alpha = 0.65f),
                    )
                }
            }
        }
    }
}

@Composable
private fun MusicClauseItem(
    title: String,
    body: String,
) {
    val palette = AniBoxColors.palette
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.text0,
        )
        Text(
            text = body,
            fontSize = 12.sp,
            lineHeight = 17.5.sp,
            color = palette.text1,
        )
    }
}
