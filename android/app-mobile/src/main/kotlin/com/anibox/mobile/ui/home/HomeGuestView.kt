package com.anibox.mobile.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 未登录飞牛影视时的全屏引导界面：
 * - 竖屏模式：自上而下优雅居中展示，支持小屏/大字号垂直滚动防裁剪；
 * - 车机 / 横屏宽屏模式：自动切换为左右双栏对称卡片，即使在 360dp 矮横屏且未沉浸时也能一屏完整显示全部操作按钮。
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
    val layout = LocalAniBoxLayout.current
    val useLandscapeSplit = layout.isLandscapeWide

    val brandBlock: @Composable () -> Unit = {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(if (useLandscapeSplit) 72.dp else 80.dp)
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
                        .size(if (useLandscapeSplit) 54.dp else 58.dp)
                        .shadow(12.dp, RoundedCornerShape(16.dp))
                        .clip(RoundedCornerShape(16.dp)),
                )
            }

            AniBoxBrandWordmark(fontSize = if (useLandscapeSplit) 24.sp else 26.sp)
            Text(
                text = "连接飞牛影视，开启你的私人影院",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text2,
                textAlign = TextAlign.Center,
            )
        }
    }

    val versionBlock: @Composable () -> Unit = {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = "AniBox Design by 彩奈  v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text2,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "编译时间 ${BuildConfig.BUILD_TIME}",
                fontSize = 12.sp,
                color = palette.text3,
                textAlign = TextAlign.Center,
            )
        }
    }

    val actionCard: @Composable (Modifier) -> Unit = { cardModifier ->
        GlassCard(
            modifier = cardModifier,
            cornerRadius = 20.dp,
            strong = true,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 15.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (layout.isCompactLandscape) 8.dp else 10.dp),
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
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (useLandscapeSplit) 28.dp else 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (useLandscapeSplit) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 920.dp),
                horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(0.95f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    brandBlock()
                    versionBlock()
                }
                actionCard(Modifier.weight(1.15f))
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                brandBlock()
                actionCard(Modifier.fillMaxWidth())
                versionBlock()
            }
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
                fontSize = 12.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
