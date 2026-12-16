package com.anibox.mobile.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.profile.ProfileSubPageScaffold
import com.anibox.mobile.ui.profile.SettingsGroupCard
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * AniBox 隐私与数据安全说明弹窗（未登录首页与飞牛登录页共用）。
 */
@Composable
fun PrivacyNoticeDialog(
    onDismiss: () -> Unit,
    asPage: Boolean = false,
) {
    val palette = AniBoxColors.palette

    if (asPage) {
        ProfileSubPageScaffold(
            title = "隐私与数据说明",
            onBack = onDismiss,
        ) {
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PrivacySection(
                        title = "1. 数据仅存本机",
                        body = "您的飞牛服务器地址、访问令牌、登录历史、画质与弹幕偏好仅保存在本机应用私有存储中，不会上传到第三方服务器。",
                    )
                    PrivacySection(
                        title = "2. 网络连接用途",
                        body = "应用仅在您主动操作时连接您配置的飞牛 NAS / FN ID 服务，以及可选的 TMDB、Bangumi、弹弹play、Trakt 等媒体与弹幕接口。",
                    )
                    PrivacySection(
                        title = "3. 权限与清理",
                        body = "本应用无需通讯录、定位或相册权限；您可随时在「我的」中退出登录或清理缓存，彻底移除本机凭据与缓存。",
                    )
                }
            }
        }
        return
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = palette.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = "隐私与数据说明",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                    )
                }

                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = palette.text0,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PrivacySection(
                    title = "1. 凭据仅存本机",
                    body = "您的飞牛服务器地址、账号令牌、Trakt 与 Bangumi 授权凭据仅保存在本机应用私有存储中，不会上传至任何第三方服务器。",
                )
                PrivacySection(
                    title = "2. 直连您的设备",
                    body = "媒体库浏览、影片播放、外挂字幕与播放进度同步均直接与您指定的飞牛影视服务器通信；选择 FN ID 远程登录时通过飞牛官方安全页面完成授权。",
                )
                PrivacySection(
                    title = "3. 按需访问公开元数据",
                    body = "发现页榜单、影片海报、新番时间表及弹幕仅按需请求 TMDB、Bangumi、Trakt 与弹弹play 接口，不包含您的个人身份信息。",
                )
                PrivacySection(
                    title = "4. 随时退出与清除",
                    body = "您可以随时在「我的」页面退出飞牛、Trakt 或 Bangumi 账号，或一键清理本地海报与临时字幕缓存。",
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.primary)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "我知道了",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.primaryOn,
                )
            }
        }
    }
}

@Composable
private fun PrivacySection(
    title: String,
    body: String,
) {
    val palette = AniBoxColors.palette
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            color = palette.text0,
        )
        Text(
            text = body,
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = palette.text1,
        )
    }
}
