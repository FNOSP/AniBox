package com.anibox.mobile.ui.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Text
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.IconMotionStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.MainTab

private data class TabletCapsuleItem(
    val tab: MainTab,
    val label: String,
    val icon: ImageVector,
)

private val TABLET_CAPSULE_ITEMS = listOf(
    TabletCapsuleItem(MainTab.HOME, "首页", Icons.Rounded.Home),
    TabletCapsuleItem(MainTab.DISCOVER, "发现", Icons.Rounded.Explore),
    TabletCapsuleItem(MainTab.PROFILE, "我的", Icons.Rounded.Person),
)

/**
 * iPadOS / Apple TV+ 风格顶部唯一居中悬浮液态玻璃胶囊：
 * - 无左上角汉堡、无右上角零散按钮、无笨重外框；
 * - 居中悬浮三格胶囊（首页 | 发现 | 我的）带阻尼弹簧滑动指示器；
 * - 首页深色 Hero 上自动切换深色微透玻璃 + 纯白字，浅色页自动切换浅色磨砂玻璃 + 纯黑字。
 */
@Composable
fun TabletTopCapsule(
    activeTab: MainTab,
    isDark: Boolean,
    onHeroBackdrop: Boolean,
    onSelectTab: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 严格跟随全局浅色/深色主题（浅色模式全站统一浅色液态玻璃白底黑字，深色模式统一深色磨砂白字）
    val useDarkGlass = isDark
    val shellBg by animateColorAsState(
        targetValue = if (useDarkGlass) {
            Color(0xFF141821).copy(alpha = 0.68f)
        } else {
            Color.White.copy(alpha = 0.88f)
        },
        animationSpec = tween(220),
        label = "tabletCapsuleShellBg",
    )
    val activePillBg by animateColorAsState(
        targetValue = if (useDarkGlass) {
            Color.White.copy(alpha = 0.22f)
        } else {
            Color(0xFF151820).copy(alpha = 0.08f)
        },
        animationSpec = tween(220),
        label = "tabletCapsuleActiveBg",
    )
    val activeFg by animateColorAsState(
        targetValue = if (useDarkGlass) Color.White else Color(0xFF11141C),
        animationSpec = tween(200),
        label = "tabletCapsuleActiveFg",
    )
    val inactiveFg by animateColorAsState(
        targetValue = if (useDarkGlass) Color.White.copy(alpha = 0.66f) else Color(0xFF5E6575),
        animationSpec = tween(200),
        label = "tabletCapsuleInactiveFg",
    )

    val activeIndex = TABLET_CAPSULE_ITEMS.indexOfFirst { it.tab == activeTab }.coerceAtLeast(0)

    Box(
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .width(268.dp)
                .height(42.dp)
                .shadow(
                    elevation = if (useDarkGlass) 12.dp else 8.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = if (useDarkGlass) 0.34f else 0.10f),
                    spotColor = Color.Black.copy(alpha = if (useDarkGlass) 0.34f else 0.10f),
                )
                .clip(CircleShape)
                .background(shellBg)
                .padding(3.dp),
        ) {
            val segWidth = maxWidth / TABLET_CAPSULE_ITEMS.size
            val indicatorOffset by animateDpAsState(
                targetValue = segWidth * activeIndex,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
                label = "tabletCapsuleOffset",
            )

            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(segWidth)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(activePillBg),
            )

            Row(modifier = Modifier.fillMaxSize()) {
                TABLET_CAPSULE_ITEMS.forEach { item ->
                    val selected = item.tab == activeTab
                    val tint by animateColorAsState(
                        targetValue = if (selected) activeFg else inactiveFg,
                        animationSpec = tween(160),
                        label = "tabletCapsuleTint_${item.tab.name}",
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSelectTab(item.tab) },
                            ),
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AniBoxAnimatedIcon(
                            imageVector = item.icon,
                            contentDescription = item.label,
                            tint = tint,
                            triggerKey = if (selected) item.tab.name else false,
                            style = if (item.tab == MainTab.DISCOVER) IconMotionStyle.WIGGLE else IconMotionStyle.BOUNCE,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = item.label,
                            fontSize = 13.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = tint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
