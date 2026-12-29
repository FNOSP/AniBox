package com.anibox.mobile.ui.profile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesomeMotion
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.ScreenLockRotation
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.R
import com.anibox.mobile.app.LocalAppContainer
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.AppIconManager
import com.anibox.mobile.device.AppIconVariant
import com.anibox.mobile.device.AppOrientationLock
import com.anibox.mobile.device.DeviceShellPrefStore
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.device.ModeSwitchAnimation
import com.anibox.mobile.device.NavBarPlacement
import com.anibox.mobile.device.PlayerSeekBarStyle
import com.anibox.mobile.device.StatusBarTone
import com.anibox.mobile.ui.home.styles.HomeStyle
import com.anibox.mobile.ui.music.theme.MusicNotificationStyle
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.player.StyledSeekBarCanvas
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 集中式「设备与交互」设置页：
 * - 动态切换桌面图标（4 套高质感图标 + Spring 选中动效 + 原子回滚）
 * - 手机端首页外观方案切换（带物理弹簧滑块动效）
 * - 触觉反馈、屏幕常亮、状态栏图标风格、屏幕方向锁、通知开关
 */
@Composable
fun DeviceShellSettingsPage(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val palette = AniBoxColors.palette
    DeviceShellPrefStore.ensureLoaded(context)
    MusicUiPreferences.ensureLoaded(context)
    val config by DeviceShellPrefStore.state.collectAsState()
    var activeIcon by remember { mutableStateOf(AppIconManager.currentVariant(context)) }
    var iconStatusHint by remember { mutableStateOf<String?>(null) }

    ProfileSubPageScaffold(
        title = "设备与交互",
        onBack = onBack,
    ) {
        Column {
            SettingsSectionTitle("桌面图标")
            SettingsGroupCard {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AppIconVariant.entries.forEach { variant ->
                            val selected = variant == activeIcon
                            val iconRes = when (variant) {
                                AppIconVariant.DEFAULT -> R.mipmap.ic_launcher
                                AppIconVariant.DARK -> R.drawable.icon_preview_dark
                                AppIconVariant.LIGHT -> R.drawable.icon_preview_light
                                AppIconVariant.MONOCHROME -> R.drawable.icon_preview_monochrome
                            }
                            val cardScale by animateFloatAsState(
                                targetValue = if (selected) 1.03f else 0.97f,
                                animationSpec = spring(dampingRatio = 0.68f, stiffness = 420f),
                                label = "icon_card_scale_${variant.key}",
                            )
                            val borderColor by animateColorAsState(
                                targetValue = if (selected) palette.accent else palette.border.copy(alpha = 0.45f),
                                animationSpec = tween(200),
                                label = "icon_card_border_${variant.key}",
                            )
                            val borderWidth by animateDpAsState(
                                targetValue = if (selected) 2.dp else 1.dp,
                                animationSpec = tween(180),
                                label = "icon_card_border_w_${variant.key}",
                            )
                            val labelColor by animateColorAsState(
                                targetValue = if (selected) palette.accent else palette.textSecondary,
                                animationSpec = tween(180),
                                label = "icon_card_label_${variant.key}",
                            )
                            val cardBg by animateColorAsState(
                                targetValue = if (selected) {
                                    palette.accent.copy(alpha = if (palette.isDark) 0.14f else 0.10f)
                                } else {
                                    Color.Transparent
                                },
                                animationSpec = tween(200),
                                label = "icon_card_bg_${variant.key}",
                            )
                            val interaction = remember { MutableInteractionSource() }

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .weight(1f)
                                    .graphicsLayer {
                                        scaleX = cardScale
                                        scaleY = cardScale
                                    }
                                    .glasmioPressScale(pressedScale = 0.94f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(cardBg)
                                    .border(
                                        width = borderWidth,
                                        color = borderColor,
                                        shape = RoundedCornerShape(16.dp),
                                    )
                                    .clickable(
                                        interactionSource = interaction,
                                        indication = null,
                                    ) {
                                        if (variant == activeIcon) {
                                            AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                            return@clickable
                                        }
                                        val result = AppIconManager.switchVariant(context, variant)
                                        result.onSuccess {
                                            activeIcon = it
                                            iconStatusHint = "已切换为「${it.displayName}」，部分桌面需数秒刷新"
                                            AniBoxHaptics.trigger(context, HapticEvent.SUCCESS, view)
                                        }.onFailure { err ->
                                            iconStatusHint = err.message ?: "切换失败，已自动恢复原图标"
                                            AniBoxHaptics.trigger(context, HapticEvent.ERROR, view)
                                        }
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                            ) {
                                Box(
                                    modifier = Modifier.size(54.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        painter = painterResource(id = iconRes),
                                        contentDescription = variant.displayName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .shadow(
                                                elevation = if (selected) 8.dp else 2.dp,
                                                shape = RoundedCornerShape(14.dp),
                                                clip = false,
                                            )
                                            .clip(RoundedCornerShape(14.dp)),
                                    )
                                    androidx.compose.animation.AnimatedVisibility(
                                        visible = selected,
                                        enter = scaleIn(spring(dampingRatio = 0.6f, stiffness = 480f)) + fadeIn(tween(150)),
                                        exit = scaleOut(tween(140)) + fadeOut(tween(120)),
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(3.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(18.dp)
                                                .shadow(2.dp, CircleShape)
                                                .clip(CircleShape)
                                                .background(palette.accent),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(12.dp),
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(7.dp))
                                Text(
                                    text = variant.displayName,
                                    color = labelColor,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = !iconStatusHint.isNullOrBlank(),
                        enter = fadeIn(tween(200)) + expandVertically(tween(220)),
                        exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
                    ) {
                        Text(
                            text = iconStatusHint.orEmpty(),
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
            }
        }

        Column {
            SettingsSectionTitle("首页外观")
            SettingsGroupCard {
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.ViewCarousel,
                    iconBgColor = Color(0xFF5E5CE6),
                    title = "首页版式",
                    options = listOf(
                        HomeStyle.PORTRAIT_FULL to "沉浸全屏",
                        HomeStyle.WIDE_BANNER to "宽屏影院",
                        HomeStyle.POSTER_GALLERY to "海报画廊",
                    ),
                    selected = config.homeStyle,
                    onSelect = { style ->
                        DeviceShellPrefStore.update(context) { it.copy(homeStyle = style) }
                    },
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.AutoAwesomeMotion,
                    iconBgColor = Color(0xFF3E63DD),
                    title = "模式切换动画",
                    options = ModeSwitchAnimation.entries.map { it to it.displayName },
                    selected = config.modeSwitchAnimation,
                    onSelect = { anim ->
                        DeviceShellPrefStore.update(context) { it.copy(modeSwitchAnimation = anim) }
                    },
                )
            }
        }

        Column {
            SettingsSectionTitle("播放进度条")
            SettingsGroupCard {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PlayerSeekBarStyle.entries.forEach { style ->
                        val selected = style == config.seekBarStyle
                        val cardSurfaceBg by animateColorAsState(
                            targetValue = when {
                                selected && !palette.isDark -> palette.accent.copy(alpha = 0.09f)
                                selected && palette.isDark -> palette.accent.copy(alpha = 0.16f)
                                !palette.isDark -> Color.White.copy(alpha = 0.62f)
                                else -> Color.White.copy(alpha = 0.07f)
                            },
                            animationSpec = tween(160),
                            label = "seek_preview_bg_${style.key}",
                        )
                        val borderColor by animateColorAsState(
                            targetValue = if (selected) {
                                palette.accent
                            } else if (palette.isDark) {
                                Color.White.copy(alpha = 0.12f)
                            } else {
                                Color.White.copy(alpha = 0.85f)
                            },
                            animationSpec = tween(160),
                            label = "seek_preview_border_${style.key}",
                        )
                        val titleColor by animateColorAsState(
                            targetValue = if (selected) palette.accent else palette.textPrimary,
                            animationSpec = tween(160),
                            label = "seek_preview_title_${style.key}",
                        )
                        val interaction = remember { MutableInteractionSource() }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(cardSurfaceBg)
                                .border(
                                    width = if (selected) 1.6.dp else 1.dp,
                                    color = borderColor,
                                    shape = RoundedCornerShape(14.dp),
                                )
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                ) {
                                    if (!selected) {
                                        DeviceShellPrefStore.update(context) { it.copy(seekBarStyle = style) }
                                        AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = style.displayName,
                                    color = titleColor,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                                if (selected) {
                                    Box(
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(palette.accent),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(12.dp),
                                        )
                                    }
                                }
                            }
                            // 复用播放器同款 Canvas 渲染真实预览；适配深浅玻璃表面，彻底去除黑底
                            StyledSeekBarCanvas(
                                style = style,
                                fraction = 0.42f,
                                isPlaying = selected,
                                isDragging = false,
                                animateWave = selected && style == PlayerSeekBarStyle.WAVY,
                                lightSurface = !palette.isDark,
                                height = 22.dp,
                            )
                        }
                    }
                }
            }
        }

        Column {
            SettingsSectionTitle("触觉与屏幕")
            SettingsGroupCard {
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.Fullscreen,
                    iconBgColor = Color(0xFF3E63DD),
                    title = "全屏沉浸模式",
                    subtitle = "隐藏系统状态栏与导航栏，适配高版本车机",
                    checked = config.immersiveFullscreen,
                    onCheckedChange = { enabled ->
                        DeviceShellPrefStore.update(context) { it.copy(immersiveFullscreen = enabled) }
                    },
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.ViewSidebar,
                    iconBgColor = Color(0xFF00A2C7),
                    title = "导航栏布局",
                    options = listOf(
                        NavBarPlacement.AUTO to "自动",
                        NavBarPlacement.SIDE_RAIL to "左侧栏",
                        NavBarPlacement.TOP_CAPSULE to "顶部",
                        NavBarPlacement.BOTTOM_PILL to "底部",
                    ),
                    selected = config.navBarPlacement,
                    onSelect = { placement ->
                        DeviceShellPrefStore.update(context) { it.copy(navBarPlacement = placement) }
                    },
                )
                SettingsCardDivider()
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.Vibration,
                    iconBgColor = Color(0xFFFF7A1A),
                    title = "触觉反馈",
                    checked = config.hapticFeedback,
                    onCheckedChange = { enabled ->
                        DeviceShellPrefStore.update(context) { it.copy(hapticFeedback = enabled) }
                        if (enabled) {
                            AniBoxHaptics.trigger(context, HapticEvent.SUCCESS, view)
                        }
                    },
                )
                SettingsCardDivider()
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.Smartphone,
                    iconBgColor = Color(0xFF30D158),
                    title = "保持屏幕常亮",
                    checked = config.keepScreenAwake,
                    onCheckedChange = { enabled ->
                        DeviceShellPrefStore.update(context) { it.copy(keepScreenAwake = enabled) }
                    },
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.Brightness6,
                    iconBgColor = Color(0xFF0A84FF),
                    title = "状态栏图标",
                    options = StatusBarTone.entries.map { it to it.displayName },
                    selected = config.statusBarTone,
                    onSelect = { tone ->
                        DeviceShellPrefStore.update(context) { it.copy(statusBarTone = tone) }
                    },
                )
                SettingsCardDivider()
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.ScreenLockRotation,
                    iconBgColor = Color(0xFF8C72EE),
                    title = "屏幕方向",
                    options = AppOrientationLock.entries.map { it to it.displayName },
                    selected = config.orientationLock,
                    onSelect = { lock ->
                        DeviceShellPrefStore.update(context) { it.copy(orientationLock = lock) }
                    },
                )
                SettingsCardDivider()
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.ScreenRotation,
                    iconBgColor = Color(0xFF12A594),
                    title = "播放时自动横屏",
                    subtitle = "横屏影片自动横屏，竖屏短剧自动适配",
                    checked = config.forceLandscapeInPlayer,
                    onCheckedChange = { enabled ->
                        DeviceShellPrefStore.update(context) { it.copy(forceLandscapeInPlayer = enabled) }
                    },
                )
            }
        }

        Column {
            val appContainer = LocalAppContainer.current
            val musicUiSettings by MusicUiPreferences.settings.collectAsState()
            SettingsSectionTitle("系统通知")
            SettingsGroupCard {
                SettingsGroupSegmentedRow(
                    icon = Icons.Rounded.MusicNote,
                    iconBgColor = Color(0xFF3E63DD),
                    title = "音乐通知栏样式",
                    options = MusicNotificationStyle.entries.map { it to it.label },
                    selected = musicUiSettings.notificationStyle,
                    onSelect = { style ->
                        MusicUiPreferences.setNotificationStyle(context, style)
                        appContainer?.musicPlaybackEngine?.refreshMediaNotification(force = true)
                    },
                )
                SettingsCardDivider()
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconBgColor = Color(0xFFF5B724),
                    title = "缓存进度通知",
                    checked = config.downloadProgressNotifications,
                    onCheckedChange = { enabled ->
                        DeviceShellPrefStore.update(context) { it.copy(downloadProgressNotifications = enabled) }
                    },
                )
                SettingsCardDivider()
                SettingsGroupSwitchRow(
                    icon = Icons.Rounded.NotificationsNone,
                    iconBgColor = Color(0xFFE06388),
                    title = "缓存完成提醒",
                    checked = config.downloadCompleteNotifications,
                    onCheckedChange = { enabled ->
                        DeviceShellPrefStore.update(context) { it.copy(downloadCompleteNotifications = enabled) }
                    },
                )
            }
        }
    }
}
