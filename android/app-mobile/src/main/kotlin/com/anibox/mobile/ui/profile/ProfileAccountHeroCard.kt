package com.anibox.mobile.ui.profile

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.AniBoxAccountSession
import com.anibox.mobile.R
import com.anibox.mobile.ui.components.GlassCard
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 「我的」页顶部双层统一液态玻璃名片：
 * - 上层：AniBox 软件账号（社区与云端身份、昵称、认证标、登录/管理入口）
 * - 下层：内嵌同心圆飞牛影视连接槽（服务地址、在线状态指示点、连接/退出操作）
 */
@Composable
fun ProfileAccountHeroCard(
    aniboxAccount: AniBoxAccountSession?,
    fnSession: FnSession?,
    onOpenAniBoxAccount: () -> Unit,
    onOpenFnLogin: () -> Unit,
    onFnLogout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 24.dp,
        strong = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 上层：AniBox 软件账号
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenAniBoxAccount)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (aniboxAccount != null) {
                    val initial = aniboxAccount.nick.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "A"
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF5EC8E8), Color(0xFF7B8FE8), Color(0xFFC77BD8))
                                )
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = initial,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                } else {
                    Image(
                        painter = painterResource(id = R.drawable.anibox_logo),
                        contentDescription = "AniBox",
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(15.dp)),
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (aniboxAccount != null) {
                                aniboxAccount.nick.ifBlank { "AniBox 用户" }
                            } else {
                                "登录 AniBox 账号"
                            },
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text0,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (aniboxAccount != null && (aniboxAccount.role == "admin" || aniboxAccount.badge == "admin")) {
                            Icon(
                                imageVector = Icons.Rounded.Verified,
                                contentDescription = "认证",
                                tint = palette.primary,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                    Text(
                        text = when {
                            aniboxAccount != null && aniboxAccount.email.isNotBlank() -> aniboxAccount.email
                            aniboxAccount != null -> "已登录 AniBox 账号"
                            else -> "注册或登录社区与跨端账号"
                        },
                        fontSize = 12.sp,
                        color = palette.text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (aniboxAccount != null) palette.bg2.copy(alpha = 0.78f) else palette.primary)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = if (aniboxAccount != null) "管理" else "登录",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (aniboxAccount != null) palette.text0 else palette.primaryOn,
                    )
                }
            }

            // 下层：内嵌同心圆飞牛影视连接槽（外圆角 24dp - 12dp 边距 ≈ 14dp）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.bg2.copy(alpha = if (palette.isDark) 0.56f else 0.62f))
                    .border(
                        width = 0.6.dp,
                        color = if (fnSession != null) palette.success.copy(alpha = 0.25f) else palette.divider,
                        shape = RoundedCornerShape(14.dp),
                    )
                    .clickable(onClick = if (fnSession == null) onOpenFnLogin else onOpenFnLogin)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            if (fnSession != null) palette.success.copy(alpha = 0.14f) else palette.primarySoft
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = if (fnSession != null) palette.success else palette.primary,
                        modifier = Modifier.size(17.dp),
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = fnSession?.username?.let { "飞牛影视  $it" } ?: "飞牛影视未连接",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (fnSession != null) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(palette.success),
                            )
                        }
                    }
                    Text(
                        text = fnSession?.server ?: "连接媒体库同步影片、历史与字幕",
                        fontSize = 11.sp,
                        color = palette.text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            if (fnSession != null) palette.danger.copy(alpha = 0.13f) else palette.primarySoft
                        )
                        .clickable(onClick = if (fnSession != null) onFnLogout else onOpenFnLogin)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = if (fnSession != null) "断开" else "连接",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (fnSession != null) palette.danger else palette.primary,
                    )
                }
            }
        }
    }
}
