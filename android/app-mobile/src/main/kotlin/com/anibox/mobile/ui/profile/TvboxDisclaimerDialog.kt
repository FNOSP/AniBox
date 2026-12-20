package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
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
 * 第三方在线源开启前的免责与风险提示确认弹窗：
 * - 明确声明 AniBox 仅为本地媒体库播放器，不托管、不存储、不分发任何第三方内容；
 * - 需用户主动勾选确认后方可开启。
 */
@Composable
fun TvboxDisclaimerDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    var acknowledged by remember { mutableStateOf(false) }

    val cardBg = if (palette.isDark) Color(0xFF1C212B) else Color.White
    val warnTint = Color(0xFFE59500)
    val warnBg = warnTint.copy(alpha = if (palette.isDark) 0.16f else 0.12f)
    val primaryBg = if (palette.isDark) Color.White else Color(0xFF161A23)
    val primaryFg = if (palette.isDark) Color(0xFF141821) else Color.White
    val cancelBg = if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)

    val layout = LocalAniBoxLayout.current
    val cardMaxWidth = if (layout.isTablet) 480.dp else 400.dp
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .widthIn(max = cardMaxWidth)
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(cardBg)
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
                        text = "第三方在线源风险提示",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Text(
                        text = "请阅读以下声明后决定是否开启",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (palette.isDark) Color.White.copy(alpha = 0.04f) else Color.Black.copy(alpha = 0.03f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DisclaimerBullet(
                    title = "本地播放器定位",
                    body = "AniBox 仅提供本地媒体库播放与通用协议解析能力，不托管、不存储、不审查任何第三方音视频内容。",
                )
                DisclaimerBullet(
                    title = "第三方来源风险",
                    body = "在线源及解析脚本均由外部站点提供，其合法性、稳定性、清晰度及网络隐私风险与本应用无关。",
                )
                DisclaimerBullet(
                    title = "仅作未入库兜底",
                    body = "开启后仅对您媒体库内不存在的条目展示在线源；库内已有影片始终优先本地播放，不触发外部搜索。",
                )
                DisclaimerBullet(
                    title = "合规与自担责任",
                    body = "请仅用于个人学习、技术研究或访问您有权观看的合法资源，关闭开关可随时停止并清除本地缓存。",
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
                        .background(
                            if (acknowledged) primaryBg else cancelBg,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (acknowledged) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = primaryFg,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(
                    text = "我已阅读并理解上述风险，自愿开启第三方在线源",
                    fontSize = 13.sp,
                    color = palette.text0,
                    lineHeight = 18.sp,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .glasmioPressScale(0.97f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(cancelBg)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "保持关闭",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text0,
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .glasmioPressScale(0.97f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (acknowledged) primaryBg else cancelBg)
                        .clickable(enabled = acknowledged, onClick = onConfirm),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "确认开启",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (acknowledged) primaryFg else palette.text2,
                    )
                }
            }
        }
    }
}

@Composable
private fun DisclaimerBullet(
    title: String,
    body: String,
) {
    val palette = AniBoxColors.palette
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.text0,
        )
        Text(
            text = body,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = palette.text1,
        )
    }
}
