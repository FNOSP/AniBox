package com.anibox.mobile.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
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
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Person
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.IconMotionStyle
import com.anibox.mobile.ui.components.MainTab
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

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
 * iPadOS / Apple TV+ 风格顶部居中悬浮液态玻璃胶囊：
 * - 居中悬浮三格胶囊（首页 | 发现 | 我的）带阻尼弹簧滑动指示器；
 * - 右侧紧邻同材质圆形液态玻璃切换球（影视 ↔ 轻小说）与原生全屏沉浸快捷球，
 *   确保平板与横屏大屏同样拥有完整的模式切换与全屏沉浸入口，并避让状态栏与异形屏挖孔。
 */
@Composable
fun TabletTopCapsule(
    activeTab: MainTab,
    isDark: Boolean,
    onHeroBackdrop: Boolean,
    novelMode: Boolean = false,
    immersiveEnabled: Boolean = false,
    onSelectTab: (MainTab) -> Unit,
    onToggleMode: ((originInRoot: Offset) -> Unit)? = null,
    onToggleImmersive: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val palette = AniBoxColors.palette
    val useDarkGlass = isDark
    val shellBg by animateColorAsState(
        targetValue = if (useDarkGlass) {
            Color(0xFF141821).copy(alpha = 0.72f)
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
    var modeOrbCenter by remember { mutableStateOf(Offset.Zero) }

    Row(
        modifier = modifier
            .statusBarsPadding()
            .displayCutoutPadding()
            .padding(top = 8.dp, start = 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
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
                    val resolvedIcon = when {
                        novelMode && item.tab == MainTab.HOME -> Icons.Rounded.Explore
                        novelMode && item.tab == MainTab.DISCOVER -> Icons.Rounded.AutoStories
                        else -> item.icon
                    }
                    val resolvedLabel = when {
                        novelMode && item.tab == MainTab.HOME -> "发现"
                        novelMode && item.tab == MainTab.DISCOVER -> "书架"
                        else -> item.label
                    }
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
                            imageVector = resolvedIcon,
                            contentDescription = resolvedLabel,
                            tint = tint,
                            triggerKey = if (selected) "${item.tab.name}_$novelMode" else false,
                            style = if (item.tab == MainTab.DISCOVER) IconMotionStyle.WIGGLE else IconMotionStyle.BOUNCE,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = resolvedLabel,
                            fontSize = 13.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = tint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (onToggleMode != null) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .glasmioPressScale(pressedScale = 0.90f)
                    .onGloballyPositioned { coords ->
                        val pos = coords.positionInRoot()
                        modeOrbCenter = Offset(
                            x = pos.x + coords.size.width / 2f,
                            y = pos.y + coords.size.height / 2f,
                        )
                    }
                    .shadow(
                        elevation = if (useDarkGlass) 12.dp else 8.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = if (useDarkGlass) 0.34f else 0.10f),
                        spotColor = Color.Black.copy(alpha = if (useDarkGlass) 0.34f else 0.10f),
                    )
                    .clip(CircleShape)
                    .background(shellBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {
                            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                            onToggleMode(modeOrbCenter)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = novelMode,
                    transitionSpec = {
                        (fadeIn(tween(180)) + scaleIn(tween(200), initialScale = 0.72f)) togetherWith
                            (fadeOut(tween(120)) + scaleOut(tween(140), targetScale = 0.72f))
                    },
                    label = "tabletCapsuleModeOrb",
                ) { isNovel ->
                    AniBoxAnimatedIcon(
                        imageVector = if (isNovel) Icons.Rounded.Movie else Icons.Rounded.AutoStories,
                        contentDescription = if (isNovel) "切换至影视模式" else "切换至轻小说模式",
                        tint = activeFg,
                        triggerKey = isNovel,
                        style = IconMotionStyle.BOUNCE,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }

        if (onToggleImmersive != null) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .glasmioPressScale(pressedScale = 0.90f)
                    .shadow(
                        elevation = if (useDarkGlass) 12.dp else 8.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = if (useDarkGlass) 0.34f else 0.10f),
                        spotColor = Color.Black.copy(alpha = if (useDarkGlass) 0.34f else 0.10f),
                    )
                    .clip(CircleShape)
                    .background(if (immersiveEnabled) palette.primary else shellBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {
                            AniBoxHaptics.trigger(context, HapticEvent.TOGGLE, view)
                            onToggleImmersive()
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                AniBoxAnimatedIcon(
                    imageVector = if (immersiveEnabled) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    contentDescription = if (immersiveEnabled) "退出全屏沉浸" else "开启全屏沉浸",
                    tint = if (immersiveEnabled) palette.primaryOn else activeFg,
                    triggerKey = immersiveEnabled,
                    style = IconMotionStyle.BOUNCE,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}
