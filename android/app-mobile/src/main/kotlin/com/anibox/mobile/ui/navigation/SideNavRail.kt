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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.AppContentMode
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.IconMotionStyle
import com.anibox.mobile.ui.components.MainTab
import com.anibox.mobile.ui.music.components.MusicDiscProgressButton
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 车机 / 横屏宽屏专属左侧液态玻璃导航栏（NavigationRail 范式）：
 * - 避开上下车机状态栏与底部空调/Dock 栏高危区，将宝贵的纵向高度完整让给内容；
 * - 自动消费左侧、顶部、底部的系统栏与异形屏安全内边距，即使系统强锁导航条也不被遮挡；
 * - 内置主 Tab（首页 / 发现 / 我的）+ 影视/轻小说模式切换 + 原生全屏沉浸一键开关；
 * - 极端矮屏自动压缩项高并启用 verticalScroll 兜底，彻底杜绝切换按钮被裁剪无法点击。
 */
@Composable
fun SideNavRail(
    activeTab: MainTab,
    isDark: Boolean,
    contentMode: AppContentMode,
    modePickerOpen: Boolean = false,
    immersiveEnabled: Boolean,
    onSelectTab: (MainTab) -> Unit,
    onToggleModePicker: (originInRoot: Offset) -> Unit,
    onOpenProfileDrawer: () -> Unit,
    onToggleImmersive: () -> Unit,
    activeMusicTrack: MusicTrack? = null,
    musicRepository: MusicRepository? = null,
    musicIsPlaying: Boolean = false,
    musicProgressFraction: Float = 0f,
    musicAccentColor: Color = Color(0xFFF62C55),
    onOpenMusicPlayer: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val ultraCompactHeight = layout.heightDp < 440

    val shellBg by animateColorAsState(
        targetValue = if (isDark) Color(0xFF141821).copy(alpha = 0.78f) else Color.White.copy(alpha = 0.88f),
        animationSpec = tween(220),
        label = "sideNavShellBg",
    )
    val shellBorder = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.06f)
    val activePillBg by animateColorAsState(
        targetValue = if (isDark) Color.White.copy(alpha = 0.22f) else Color(0xFF151820).copy(alpha = 0.08f),
        animationSpec = tween(220),
        label = "sideNavActiveBg",
    )
    val activeFg by animateColorAsState(
        targetValue = if (isDark) Color.White else Color(0xFF11141C),
        animationSpec = tween(200),
        label = "sideNavActiveFg",
    )
    val inactiveFg by animateColorAsState(
        targetValue = if (isDark) Color.White.copy(alpha = 0.66f) else Color(0xFF5E6575),
        animationSpec = tween(200),
        label = "sideNavInactiveFg",
    )

    val tabs = remember(contentMode) {
        listOf(MainTab.HOME, MainTab.DISCOVER)
    }
    val selectedIndex = if (modePickerOpen) tabs.size else tabs.indexOf(activeTab).coerceAtLeast(0)
    val itemHeight = if (ultraCompactHeight) 46.dp else 54.dp
    val indicatorOffsetY by animateDpAsState(
        targetValue = itemHeight * selectedIndex,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
        label = "sideNavIndicatorY",
    )
    val actionBtnSize = if (ultraCompactHeight) 40.dp else 44.dp
    var modeBtnCenterInRoot by remember { mutableStateOf(Offset.Zero) }

    val safeSideInsets = WindowInsets.statusBars
        .union(WindowInsets.navigationBars)
        .union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)

    Column(
        modifier = modifier
            .fillMaxHeight()
            .windowInsetsPadding(safeSideInsets)
            .width(74.dp)
            .verticalScroll(rememberScrollState())
            .padding(start = 10.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Spacer(modifier = Modifier.height(2.dp))

        // 主 Tab 竖向液态玻璃胶囊
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = if (isDark) 10.dp else 6.dp,
                    shape = RoundedCornerShape(24.dp),
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.34f else 0.10f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.34f else 0.10f),
                )
                .clip(RoundedCornerShape(24.dp))
                .background(shellBg)
                .border(0.8.dp, shellBorder, RoundedCornerShape(24.dp))
                .padding(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(itemHeight * (tabs.size + 1)),
            ) {
                Box(
                    modifier = Modifier
                        .offset(y = indicatorOffsetY)
                        .fillMaxWidth()
                        .height(itemHeight)
                        .clip(RoundedCornerShape(20.dp))
                        .background(activePillBg),
                )

                Column(modifier = Modifier.fillMaxWidth()) {
                    tabs.forEach { tab ->
                        val selected = !modePickerOpen && tab == activeTab
                        val tint by animateColorAsState(
                            targetValue = if (selected) activeFg else inactiveFg,
                            animationSpec = tween(160),
                            label = "sideNavTint_${tab.name}",
                        )
                        val resolvedIcon = when (contentMode) {
                            AppContentMode.NOVEL -> when (tab) {
                                MainTab.HOME -> Icons.Rounded.Explore
                                MainTab.DISCOVER -> Icons.Rounded.AutoStories
                                MainTab.PROFILE -> Icons.Rounded.Person
                            }
                            AppContentMode.MUSIC -> when (tab) {
                                MainTab.HOME -> Icons.Rounded.Home
                                MainTab.DISCOVER -> Icons.Rounded.LibraryMusic
                                MainTab.PROFILE -> Icons.Rounded.LibraryMusic
                            }
                            AppContentMode.VIDEO -> tab.icon
                        }
                        val resolvedLabel = when (contentMode) {
                            AppContentMode.NOVEL -> when (tab) {
                                MainTab.HOME -> "发现"
                                MainTab.DISCOVER -> "书架"
                                MainTab.PROFILE -> "我的"
                            }
                            AppContentMode.MUSIC -> when (tab) {
                                MainTab.HOME -> "首页"
                                MainTab.DISCOVER -> "曲库"
                                MainTab.PROFILE -> "曲库"
                            }
                            AppContentMode.VIDEO -> tab.label
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(itemHeight)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                        onSelectTab(tab)
                                    },
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                        ) {
                            AniBoxAnimatedIcon(
                                imageVector = resolvedIcon,
                                contentDescription = resolvedLabel,
                                tint = tint,
                                triggerKey = if (selected) "${tab.name}_${contentMode.name}" else false,
                                style = if (tab == MainTab.DISCOVER) IconMotionStyle.WIGGLE else IconMotionStyle.BOUNCE,
                                modifier = Modifier.size(if (ultraCompactHeight) 19.dp else 21.dp),
                            )
                            Text(
                                text = resolvedLabel,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = tint,
                                maxLines = 1,
                            )
                        }
                    }

                    // 最底部一格：模式切换按钮（影视 / 音乐 / 小说）
                    val modeTint by animateColorAsState(
                        targetValue = if (modePickerOpen) activeFg else inactiveFg,
                        animationSpec = tween(160),
                        label = "sideNavModeTint",
                    )
                    val modeIcon = when (contentMode) {
                        AppContentMode.VIDEO -> Icons.Rounded.Movie
                        AppContentMode.MUSIC -> Icons.Rounded.MusicNote
                        AppContentMode.NOVEL -> Icons.Rounded.AutoStories
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(itemHeight)
                            .onGloballyPositioned { coords ->
                                val pos = coords.positionInRoot()
                                modeBtnCenterInRoot = Offset(
                                    x = pos.x + coords.size.width / 2f,
                                    y = pos.y + coords.size.height / 2f,
                                )
                            }
                            .clip(RoundedCornerShape(20.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                    onToggleModePicker(modeBtnCenterInRoot)
                                },
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    ) {
                        AniBoxAnimatedIcon(
                            imageVector = modeIcon,
                            contentDescription = "切换影视、音乐、小说",
                            tint = modeTint,
                            triggerKey = "${contentMode.name}_$modePickerOpen",
                            style = IconMotionStyle.BOUNCE,
                            modifier = Modifier.size(if (ultraCompactHeight) 19.dp else 21.dp),
                        )
                        Text(
                            text = contentMode.displayName,
                            fontSize = 12.sp,
                            fontWeight = if (modePickerOpen) FontWeight.SemiBold else FontWeight.Medium,
                            color = modeTint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(if (ultraCompactHeight) 8.dp else 12.dp))

        // 下方快捷区：活跃播放唱片进全屏播放器 + 打开「我的页面」抽屉 + 原生全屏沉浸一键开关
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (ultraCompactHeight) 8.dp else 10.dp),
        ) {
            if (activeMusicTrack != null && musicRepository != null) {
                MusicDiscProgressButton(
                    track = activeMusicTrack,
                    repository = musicRepository,
                    isPlaying = musicIsPlaying,
                    progressFraction = musicProgressFraction,
                    accentColor = musicAccentColor,
                    isDark = isDark,
                    size = actionBtnSize,
                    onClick = {
                        AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                        onOpenMusicPlayer()
                    },
                )
            }

            Box(
                modifier = Modifier
                    .size(actionBtnSize)
                    .glasmioPressScale(pressedScale = 0.92f)
                    .shadow(
                        elevation = if (isDark) 8.dp else 5.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = if (isDark) 0.30f else 0.10f),
                        spotColor = Color.Black.copy(alpha = if (isDark) 0.30f else 0.10f),
                    )
                    .clip(CircleShape)
                    .background(shellBg)
                    .border(0.8.dp, shellBorder, CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {
                            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                            onOpenProfileDrawer()
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = "打开我的页面",
                    tint = activeFg,
                    triggerKey = false,
                    style = IconMotionStyle.BOUNCE,
                    modifier = Modifier.size(20.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(actionBtnSize)
                    .glasmioPressScale(pressedScale = 0.92f)
                    .shadow(
                        elevation = if (isDark) 8.dp else 5.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = if (isDark) 0.30f else 0.10f),
                        spotColor = Color.Black.copy(alpha = if (isDark) 0.30f else 0.10f),
                    )
                    .clip(CircleShape)
                    .background(if (immersiveEnabled) palette.primary else shellBg)
                    .border(
                        width = 0.8.dp,
                        color = if (immersiveEnabled) palette.primary else shellBorder,
                        shape = CircleShape,
                    )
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
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
