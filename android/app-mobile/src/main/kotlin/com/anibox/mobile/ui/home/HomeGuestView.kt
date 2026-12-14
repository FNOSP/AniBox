package com.anibox.mobile.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.VideoLibrary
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.R
import com.anibox.mobile.auth.PrivacyNoticeDialog
import com.anibox.mobile.ui.components.GlassCard
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 未登录飞牛影视时的全屏引导界面（无底部导航栏、紧凑一屏展示）：
 * - 右上角悬浮深浅主题切换（不占独立行高）
 * - 居中品牌 Logo + 标题 + 液态玻璃能力速览与登录操作卡 + 底部隐私说明条
 */
@Composable
fun HomeGuestView(
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    onOpenLogin: () -> Unit,
    onJumpToDiscover: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    var privacyOpen by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        ) {
            // 品牌 Logo + 标题区（紧凑居中）
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .background(
                                Brush.radialGradient(
                                    listOf(
                                        palette.primary.copy(alpha = if (isDark) 0.34f else 0.22f),
                                        Color.Transparent,
                                    )
                                )
                            ),
                    )
                    Image(
                        painter = painterResource(id = R.drawable.anibox_logo),
                        contentDescription = "AniBox",
                        modifier = Modifier
                            .size(64.dp)
                            .shadow(14.dp, RoundedCornerShape(18.dp))
                            .clip(RoundedCornerShape(18.dp)),
                    )
                }

                Text(
                    text = "AniBox",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = palette.text0,
                )
                Text(
                    text = "连接飞牛影视，开启你的私人影院",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                    textAlign = TextAlign.Center,
                )
            }

            // 能力介绍与主操作液态玻璃卡片
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                strong = true,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GuestFeatureRow(
                        icon = Icons.Rounded.VideoLibrary,
                        tint = Color(0xFF3E63DD),
                        title = "飞牛媒体库直连",
                        subtitle = "支持局域网地址直连与 FN ID 远程访问",
                    )
                    GuestFeatureRow(
                        icon = Icons.Rounded.AutoAwesome,
                        tint = Color(0xFF8C72EE),
                        title = "超分画质与弹幕",
                        subtitle = "libmpv 硬解、Anime4K 超分与在线弹幕",
                    )
                    GuestFeatureRow(
                        icon = Icons.Rounded.Sync,
                        tint = Color(0xFF30A46C),
                        title = "Trakt 与 Bangumi 同步",
                        subtitle = "同步追剧周历、观看历史与番剧收藏",
                    )

                    Spacer(modifier = Modifier.height(2.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.primary)
                            .clickable(onClick = onOpenLogin),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Login,
                            contentDescription = null,
                            tint = palette.primaryOn,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(modifier = Modifier.size(7.dp))
                        Text(
                            text = "连接飞牛影视",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.primaryOn,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .liquidGlassSurface(cornerRadius = 999.dp, isDark = isDark)
                            .clickable(onClick = onJumpToDiscover),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Explore,
                            contentDescription = null,
                            tint = palette.text0,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(
                            text = "暂不登录，先浏览发现页",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                        )
                    }
                }
            }

            // 底部隐私承诺提示条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .liquidGlassSurface(cornerRadius = 14.dp, isDark = isDark)
                    .clickable { privacyOpen = true }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = Color(0xFF30A46C),
                    modifier = Modifier.size(17.dp),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "本地直连与隐私保护",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Text(
                        text = "账号与令牌仅存本机，点击查看完整隐私说明",
                        fontSize = 11.sp,
                        color = palette.text2,
                    )
                }
            }

            // 底部版本与 APK 编译时间详细信息
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "AniBox v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text2,
                )
                Text(
                    text = "编译时间 ${BuildConfig.BUILD_TIME}  ${BuildConfig.BUILD_TYPE}",
                    fontSize = 10.5.sp,
                    color = palette.text3,
                )
            }
        }
    }

    if (privacyOpen) {
        PrivacyNoticeDialog(onDismiss = { privacyOpen = false })
    }
}

@Composable
private fun GuestFeatureRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = palette.text2,
                lineHeight = 15.sp,
            )
        }
    }
}
