package com.anibox.mobile.auth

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
import com.anibox.mobile.ui.profile.SettingsSectionTitle
import com.anibox.mobile.ui.theme.AniBoxColors

private data class PrivacyItem(
    val title: String,
    val body: String,
)

private val PRIVACY_DATA_ITEMS = listOf(
    PrivacyItem(
        title = "1. 数据仅存本机",
        body = "飞牛服务器地址、访问令牌、登录历史、ABK1 授权配置、可选的 Bangumi / Trakt / B站凭据、画质字幕偏好、阅读进度与离线缓存文件均仅保存在本机应用私有存储中。",
    ),
    PrivacyItem(
        title = "2. 直连您的设备",
        body = "媒体浏览、影片播放、外挂字幕、进度同步及已启用的 NAS 弹幕 / IPTV / 短剧 / 片头片尾分析联动，均直接与您指定的飞牛 NAS 或 FN ID 服务通信；FN ID 登录经由飞牛官方页面完成授权。",
    ),
    PrivacyItem(
        title = "3. 公开元数据与加速镜像",
        body = "发现页榜单、海报、新番时间表、评分及弹幕仅按需请求 TMDB、Bangumi、Trakt、弹弹play / B站或您配置的自建弹幕源；部分公开请求经社区维护的加速镜像转发，仅携带公开作品标识，不含账号或文件路径。",
    ),
    PrivacyItem(
        title = "4. 社区账号与反馈工单",
        body = "仅在您主动登录 AniBox 社区账号或提交反馈工单时连接对应服务；反馈时仅发送您确认的设备信息、应用版本与诊断日志，不包含账号密码或媒体文件。",
    ),
    PrivacyItem(
        title = "5. 应用更新检查",
        body = "检测新版仅拉取公开版本清单（腾讯 CNB、官网 690075.xyz 或 GitHub Releases 兜底），不上传个人使用数据。",
    ),
    PrivacyItem(
        title = "6. 匿名使用统计（可选）",
        body = "启用时每日最多上报一次不可逆匿名设备标识、应用版本号、系统类型、CPU 架构与日期，用于统计装机量与版本分布；不含账号、IP、媒体库或观看内容，可在「我的 → 问题诊断」中随时关闭。",
    ),
)

private val PRIVACY_CONTROL_ITEMS = listOf(
    PrivacyItem(
        title = "7. 权限使用说明",
        body = "应用仅按功能需要声明网络访问、后台播放与下载前台服务、通知（Android 13 及以上播放与下载提醒）、应用内安装更新包及触觉振动权限；不申请通讯录、定位、相机、麦克风或相册权限。",
    ),
    PrivacyItem(
        title = "8. 第三方扩展与内容边界",
        body = "TVBox 插件、在线规则源与小说书源均由用户自行接入与管理；AniBox 不内置、不存储、不分发任何影视或图书内容，第三方站点行为遵循其自身隐私政策。",
    ),
    PrivacyItem(
        title = "9. 退出、清理与联系",
        body = "您可以随时在「我的」中退出飞牛或第三方同步账号、清理离线缓存、海报与临时字幕缓存，或卸载应用彻底移除全部本机数据。如需反馈隐私与数据问题，请通过应用内反馈或 GitHub Issues（FNOSP/AniBox）联系。",
    ),
)

private val ALL_PRIVACY_ITEMS = PRIVACY_DATA_ITEMS + PRIVACY_CONTROL_ITEMS

/**
 * AniBox 隐私与数据安全说明（支持二级页面态与登录前弹窗态，共用同一份条款来源）。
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
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.primary.copy(alpha = if (palette.isDark) 0.22f else 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = palette.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = "AniBox 采用本地优先设计，个人凭据、偏好与缓存默认保存在您自己的设备与 NAS 上。",
                        fontSize = 12.5.sp,
                        lineHeight = 18.5.sp,
                        color = palette.text1,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            SettingsSectionTitle("数据与连接")
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    PRIVACY_DATA_ITEMS.forEach { item ->
                        PrivacySection(title = item.title, body = item.body)
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            SettingsSectionTitle("权限与边界")
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    PRIVACY_CONTROL_ITEMS.forEach { item ->
                        PrivacySection(title = item.title, body = item.body)
                    }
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
                ALL_PRIVACY_ITEMS.forEach { item ->
                    PrivacySection(title = item.title, body = item.body)
                }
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
