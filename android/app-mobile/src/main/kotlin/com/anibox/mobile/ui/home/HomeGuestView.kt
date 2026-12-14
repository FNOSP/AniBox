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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Sync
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.R
import com.anibox.mobile.ui.components.AniBoxBrandWordmark
import com.anibox.mobile.ui.components.GlassCard
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 未登录飞牛影视时的全屏引导界面（严格一屏展示，无滚动、无底部导航栏）：
 * - 顶部品牌 Logo 与标语
 * - 中部液态玻璃能力速览与登录操作卡
 * - 底部紧凑隐私说明条 + 软件版本号与 APK 编译时间详细信息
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Spacer(modifier = Modifier.weight(0.6f))

        // 1. 品牌 Logo + 标题区
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(80.dp)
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
                        .size(58.dp)
                        .shadow(12.dp, RoundedCornerShape(16.dp))
                        .clip(RoundedCornerShape(16.dp)),
                )
            }

            AniBoxBrandWordmark(fontSize = 26.sp)
            Text(
                text = "连接飞牛影视，开启你的私人影院",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text2,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(modifier = Modifier.weight(0.5f))

        // 2. 能力介绍与主操作液态玻璃卡片
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
            strong = true,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 15.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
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
                        .height(44.dp)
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
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(7.dp))
                    Text(
                        text = "连接飞牛影视",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.primaryOn,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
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
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(
                        text = "暂不登录，先浏览发现页",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.weight(0.5f))

        // 3. 底部品牌署名与版本编译时间信息（固定一屏内展示）
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = "AniBox Design by 彩奈  v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text2,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "编译时间 ${BuildConfig.BUILD_TIME}  ${BuildConfig.BUILD_TYPE}",
                fontSize = 10.sp,
                color = palette.text3,
                textAlign = TextAlign.Center,
            )
        }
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
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(17.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
