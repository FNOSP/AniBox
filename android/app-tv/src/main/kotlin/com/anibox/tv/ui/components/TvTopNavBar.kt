package com.anibox.tv.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.TvThemeTokens
import com.anibox.tv.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter

enum class TvMainTab(
    val label: String,
    val icon: ImageVector,
) {
    HOME("首页", Icons.Rounded.Home),
    DISCOVER("发现", Icons.Rounded.Explore),
    IPTV("直播", Icons.Rounded.LiveTv),
    SEARCH("搜索", Icons.Rounded.Search),
    PROFILE("我的", Icons.Rounded.Person),
}

/**
 * Apple TV 风格顶部悬浮液态玻璃导航栏：
 * - 左侧品牌字标与飞牛连接微光点；
 * - 中央居中液态玻璃导航胶囊（首页 / 发现 / 直播 / 搜索 / 我的，不含书籍）；
 * - 右侧极简时间显示。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvTopNavBar(
    currentTab: TvMainTab,
    isLoggedIn: Boolean,
    username: String,
    navFocusRequester: FocusRequester,
    onSelectTab: (TvMainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    var clockText by remember { mutableStateOf(formatCurrentTime()) }
    LaunchedEffect(Unit) {
        while (true) {
            clockText = formatCurrentTime()
            delay(20_000L)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.62f),
                    0.7f to Color.Black.copy(alpha = 0.24f),
                    1f to Color.Transparent,
                ),
            )
            .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 20.dp),
    ) {
        // 左侧品牌字标
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (isLoggedIn) palette.success else palette.textMuted),
            )
            Text(
                text = "AniBox",
                color = palette.textPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
            )
            Text(
                text = "TV",
                color = palette.accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.accentSoft)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }

        // 中央液态玻璃悬浮导航胶囊
        val capsuleShape = RoundedCornerShape(TvMetrics.RadiusPill)
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .clip(capsuleShape)
                .background(palette.glassBg)
                .border(1.dp, palette.glassBorder, capsuleShape)
                .padding(horizontal = 6.dp, vertical = 5.dp)
                .focusRequester(navFocusRequester)
                .focusRestorer()
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvMainTab.entries.forEach { tab ->
                TvNavTabItem(
                    tab = tab,
                    selected = currentTab == tab,
                    onClick = { onSelectTab(tab) },
                )
            }
        }

        // 右侧时间与用户简标
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isLoggedIn && username.isNotBlank()) {
                Text(
                    text = username,
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Text(
                text = clockText,
                color = palette.textPrimary.copy(alpha = 0.88f),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun TvNavTabItem(
    tab: TvMainTab,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        animationSpec = TvMotion.focusScaleSpec(reduced),
        label = "nav_tab_scale",
    )
    val bg by animateColorAsState(
        targetValue = when {
            focused -> palette.primaryActionBg
            selected -> Color.White.copy(alpha = 0.18f)
            else -> Color.Transparent
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "nav_tab_bg",
    )
    val fg by animateColorAsState(
        targetValue = when {
            focused -> palette.primaryActionOn
            selected -> palette.textPrimary
            else -> palette.textSecondary
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "nav_tab_fg",
    )
    val shape = RoundedCornerShape(TvMetrics.RadiusPill)

    Row(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .tvClickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvAnimatedIcon(
            imageVector = tab.icon,
            contentDescription = tab.label,
            tint = fg,
            triggerKey = if (focused || selected) "${tab.name}_${focused}_$selected" else null,
            modifier = Modifier.size(17.dp),
        )
        Spacer(modifier = Modifier.width(7.dp))
        Text(
            text = tab.label,
            color = fg,
            fontSize = 14.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

private fun formatCurrentTime(): String =
    LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
