package com.anibox.mobile.ui.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.mobile.R
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 「我的」页顶部精简无边框飞牛影视连接状态卡（社区账号已收进下方 3 列方格矩阵）。
 */
@Composable
fun ProfileAccountHeroCard(
    fnSession: FnSession?,
    onOpenFnLogin: () -> Unit,
    onFnLogout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val cardSurface = if (palette.isDark) Color.White.copy(alpha = 0.10f) else palette.bg1.copy(alpha = 0.82f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(cardSurface)
            .clickable(onClick = onOpenFnLogin)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(id = R.drawable.anibox_logo),
            contentDescription = "AniBox",
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(13.dp)),
        )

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
                    text = fnSession?.username ?: "飞牛影视未连接",
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold,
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
                text = fnSession?.server ?: "连接飞牛影视同步媒体库与进度",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(11.dp))
                .background(
                    if (fnSession != null) palette.danger.copy(alpha = 0.13f) else palette.primary
                )
                .clickable(onClick = if (fnSession != null) onFnLogout else onOpenFnLogin)
                .padding(horizontal = 13.dp, vertical = 7.dp),
        ) {
            Text(
                text = if (fnSession != null) "断开" else "连接",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (fnSession != null) palette.danger else palette.primaryOn,
            )
        }
    }
}
