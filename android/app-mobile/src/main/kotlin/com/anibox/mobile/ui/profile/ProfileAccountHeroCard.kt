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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.mobile.R
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 「我的」页账号分组卡首行（圆形头像 + 用户名/飞牛连接名 + 服务器地址副标题 + 右箭头）。
 */
@Composable
fun ProfileAccountHeroCard(
    fnSession: FnSession?,
    onOpenFnLogin: () -> Unit,
    onFnLogout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenFnLogin)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Image(
                painter = painterResource(id = R.drawable.anibox_logo),
                contentDescription = "AniBox",
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape),
            )
            if (fnSession != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(if (palette.isDark) androidx.compose.ui.graphics.Color(0xFF1B202B) else androidx.compose.ui.graphics.Color.White)
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(palette.success),
                )
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = fnSession?.username?.takeIf { it.isNotBlank() } ?: "飞牛影视",
                fontSize = 16.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = fnSession?.server?.takeIf { it.isNotBlank() } ?: "未连接服务器，点击登录",
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = palette.text3,
            modifier = Modifier.size(19.dp),
        )
    }
}
