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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Login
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
import com.anibox.mobile.R
import com.anibox.mobile.auth.PrivacyNoticeDialog
import com.anibox.mobile.ui.components.GlassCard
import com.anibox.mobile.ui.components.ThemeToggleButton
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 未登录飞牛影视时的首页引导界面：
 * - 顶部品牌 Logo 与深浅主题切换
 * - 核心能力速览卡（媒体库直连 / 超分与弹幕 / 跨平台追剧）
 * - 主操作「连接飞牛影视」+ 次级入口「先浏览发现页」
 * - 底部本地隐私说明条（点击展开完整隐私说明弹窗）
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // 顶部主题切换
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemeToggleButton(isDark = isDark, onToggle = onToggleTheme)
        }

        // 品牌 Logo + 标题区
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(116.dp)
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
                        .size(76.dp)
                        .shadow(16.dp, RoundedCornerShape(22.dp))
                        .clip(RoundedCornerShape(22.dp)),
                )
            }

            Text(
                text = "AniBox",
                fontSize = 26.sp,
                fontWeight = FontWeight.ExtraBold,
                color = palette.text0,
            )
            Text(
                text = "连接飞牛影视，开启高清追番与私享影库",
                fontSize = 13.sp,
                color = palette.text2,
                textAlign = TextAlign.Center,
            )
        }

        // 能力介绍液态玻璃卡片
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 22.dp,
            strong = true,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                GuestFeatureRow(
                    icon = Icons.Rounded.VideoLibrary,
                    tint = Color(0xFF3E63DD),
                    title = "飞牛媒体库直连",
                    subtitle = "支持局域网地址直连与 FN ID 远程安全访问",
                )
                GuestFeatureRow(
                    icon = Icons.Rounded.AutoAwesome,
                    tint = Color(0xFF8C72EE),
                    title = "超分画质与弹幕",
                    subtitle = "内置 libmpv 硬件解码、Anime4K 着色器与在线弹幕",
                )
                GuestFeatureRow(
                    icon = Icons.Rounded.Sync,
                    tint = Color(0xFF30A46C),
                    title = "Trakt 与 Bangumi 同步",
                    subtitle = "自动同步追剧周历、观看历史与番剧收藏状态",
                )

                Spacer(modifier = Modifier.height(2.dp))

                // 主操作：连接飞牛影视
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.primary)
                        .clickable(onClick = onOpenLogin),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Login,
                        contentDescription = null,
                        tint = palette.primaryOn,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = "连接飞牛影视",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.primaryOn,
                    )
                }

                // 次级操作：先去发现页逛逛
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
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
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(
                        text = "暂不登录，先浏览发现页",
                        fontSize = 13.5.sp,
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
                .clip(RoundedCornerShape(16.dp))
                .liquidGlassSurface(cornerRadius = 16.dp, isDark = isDark)
                .clickable { privacyOpen = true }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.VerifiedUser,
                contentDescription = null,
                tint = Color(0xFF30A46C),
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "本地直连与隐私保护",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                )
                Text(
                    text = "账号与令牌仅存本机，点击查看完整隐私说明",
                    fontSize = 11.5.sp,
                    color = palette.text2,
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
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = palette.text2,
                lineHeight = 16.sp,
            )
        }
    }
}
