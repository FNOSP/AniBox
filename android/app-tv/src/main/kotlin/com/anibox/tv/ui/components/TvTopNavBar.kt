package com.anibox.tv.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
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
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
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
    DUANJU("短剧", Icons.Rounded.Movie),
    SEARCH("搜索", Icons.Rounded.Search),
    PROFILE("我的", Icons.Rounded.Person),
}

/**
 * Apple TV 风格顶部悬浮液态玻璃导航栏：
 * - 左侧品牌字标与飞牛连接微光点；
 * - 中央居中液态玻璃导航胶囊（首页 / 发现 / 直播 / 短剧 / 搜索 / 我的，不含书籍）；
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
    onCommitTab: (TvMainTab) -> Unit = {},
    onMoveDown: () -> Boolean = { false },
    onNavFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val tabFocusRequesters = remember { TvMainTab.entries.associateWith { FocusRequester() } }
    val latestCurrentTab by rememberUpdatedState(currentTab)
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
                    0f to Color(0x4D1C1F26),
                    0.68f to Color(0x1C1C1F26),
                    1f to Color.Transparent,
                ),
            )
            .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 18.dp),
    ) {
        // 左侧品牌字标
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (isLoggedIn) palette.success else palette.textMuted),
            )
            Text(
                text = "AniBox",
                color = palette.textPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
            )
            Text(
                text = "TV",
                color = Color.White.copy(alpha = 0.94f),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .tvFrostedGlass(shape = RoundedCornerShape(8.dp), level = TvGlassLevel.PILL, borderWidth = 0.8.dp)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }

        // 中央浅灰半透玻璃悬浮导航胶囊（方向键/按键移焦即刻整体切页，从内容区按上键返回时稳落当前选中项）
        val capsuleShape = RoundedCornerShape(TvMetrics.RadiusPill)
        val tabEntries = TvMainTab.entries
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .tvFrostedGlass(shape = capsuleShape, level = TvGlassLevel.BAR)
                .padding(horizontal = 7.dp, vertical = 6.dp)
                .onFocusChanged { onNavFocusChanged(it.hasFocus) }
                .focusProperties {
                    @Suppress("DEPRECATION")
                    enter = { tabFocusRequesters[latestCurrentTab] ?: FocusRequester.Default }
                }
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabEntries.forEachIndexed { index, tab ->
                val requester = tabFocusRequesters.getValue(tab)
                val isSelected = currentTab == tab
                TvNavTabItem(
                    tab = tab,
                    selected = isSelected,
                    isFirst = index == 0,
                    isLast = index == tabEntries.lastIndex,
                    focusRequester = requester,
                    navFocusRequester = if (isSelected) navFocusRequester else null,
                    onFocusSelect = {
                        if (latestCurrentTab != tab) {
                            onSelectTab(tab)
                        }
                    },
                    onClick = {
                        if (latestCurrentTab != tab) {
                            onSelectTab(tab)
                        } else {
                            onCommitTab(tab)
                        }
                    },
                    onMoveDown = onMoveDown,
                )
            }
        }

        // 右侧时间与用户简标
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (isLoggedIn && username.isNotBlank()) {
                Text(
                    text = username,
                    color = palette.textSecondary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Text(
                text = clockText,
                color = palette.textPrimary.copy(alpha = 0.90f),
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvNavTabItem(
    tab: TvMainTab,
    selected: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    focusRequester: FocusRequester,
    navFocusRequester: FocusRequester?,
    onFocusSelect: () -> Unit,
    onClick: () -> Unit,
    onMoveDown: () -> Boolean,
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
            selected -> Color.White.copy(alpha = 0.28f)
            else -> Color.Transparent
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "nav_tab_bg",
    )
    val fg by animateColorAsState(
        targetValue = when {
            focused -> palette.primaryActionOn
            selected -> Color.White
            else -> Color(0xEBEEF3FA)
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "nav_tab_fg",
    )
    val labelShadow = if (focused) {
        null
    } else {
        Shadow(
            color = Color.Black.copy(alpha = 0.34f),
            offset = Offset(0f, 1f),
            blurRadius = 6f,
        )
    }
    val shape = RoundedCornerShape(TvMetrics.RadiusPill)

    Row(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bg)
            .then(if (navFocusRequester != null) Modifier.focusRequester(navFocusRequester) else Modifier)
            .focusRequester(focusRequester)
            .focusProperties {
                up = FocusRequester.Cancel
                if (isFirst) left = FocusRequester.Cancel
                if (isLast) right = FocusRequester.Cancel
            }
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                focused = nowFocused
                if (nowFocused && !selected) {
                    onFocusSelect()
                }
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown) {
                    onMoveDown()
                } else {
                    false
                }
            }
            .tvClickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvAnimatedIcon(
            imageVector = tab.icon,
            contentDescription = tab.label,
            tint = fg,
            triggerKey = if (focused || selected) "${tab.name}_${focused}_$selected" else null,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = tab.label,
            color = fg,
            fontSize = 17.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
            style = if (labelShadow != null) TextStyle(shadow = labelShadow) else TextStyle.Default,
        )
    }
}

private fun formatCurrentTime(): String =
    LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
