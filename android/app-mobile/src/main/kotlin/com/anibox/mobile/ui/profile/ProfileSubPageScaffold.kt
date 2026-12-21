package com.anibox.mobile.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.AtmosphereBackground
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 标记当前设置子页是否内嵌于平板 iPadOS 双栏右侧面板：
 * 内嵌时自动隐藏返回箭头、不重复追加状态栏留白、不拦截系统返回键。
 */
val LocalEmbeddedInSplitPane = compositionLocalOf { false }

/**
 * 「我的」二级/三级设置独立全屏页面统一骨架：
 * - 与「我的」主页一致的柔和底色（浅灰 / 深灰）
 * - 标准左返回顶栏 + 系统返回键拦截（平板内嵌模式自动切换为清爽大标题无返回键）
 * - 支持全屏可滚动或由子页自带 LazyColumn 接管滚动
 */
@Composable
fun ProfileSubPageScaffold(
    title: String,
    onBack: () -> Unit,
    trailingAction: @Composable (() -> Unit)? = null,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val embedded = LocalEmbeddedInSplitPane.current
    val sidePad = if (embedded) 0.dp else layout.centeredHorizontalPadding(820)

    if (!embedded) {
        BackHandler(onBack = onBack)
    }

    val pageContent: @Composable () -> Unit = {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (!embedded) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                } else {
                    Modifier
                },
            )
            .then(if (!embedded) Modifier.statusBarsPadding().navigationBarsPadding() else Modifier),
    ) {
        // 标准返回顶栏 / 平板内嵌清爽大标题栏（与左栏首张卡片顶部精确齐平）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = if (embedded) 4.dp else (sidePad - 4.dp).coerceAtLeast(12.dp),
                    end = if (embedded) 4.dp else sidePad,
                    top = if (embedded) 2.dp else 10.dp,
                    bottom = 10.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!embedded) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f))
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = palette.text0,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
            }
            Text(
                text = title,
                fontSize = if (embedded) 21.sp else 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (trailingAction != null) {
                Spacer(modifier = Modifier.width(8.dp))
                trailingAction()
            }
        }

        val bodyModifier = if (scrollable) {
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = sidePad, vertical = 8.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = sidePad, vertical = 8.dp)
        }

        Column(
            modifier = bodyModifier,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
    }

    if (embedded) {
        pageContent()
    } else {
        AtmosphereBackground {
            ProfileLiquidBackdrop()
            pageContent()
        }
    }
}
