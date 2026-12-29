package com.anibox.mobile.ui.music.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.music.playback.MusicAudioOutputDevice
import com.anibox.mobile.music.playback.MusicAudioOutputManager
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.theme.MusicNotificationStyle
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * Apple 液态玻璃零卡顿「播放输出设备与通知栏样式」切换面板：
 * - 点击通知栏卡片右上角设备胶囊或播放器内入口瞬间弹出，彻底替代模拟器卡死 4 秒的系统 MediaOutputDialog；
 * - 实时列出本机扬声器 / 蓝牙 / 有线耳机 / USB 音频设备，支持一键切换与媒体音量直调；
 * - 内置三套通知栏皮肤即时热切换（流光沉浸卡 / 冰川浅蓝卡 / 系统原生），切换后通知栏立刻刷新。
 */
@Composable
fun MusicAudioOutputSheet(
    visible: Boolean,
    isDark: Boolean,
    engine: MusicPlaybackEngine,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val uiSettings by MusicUiPreferences.settings.collectAsState()
    var devices by remember { mutableStateOf<List<MusicAudioOutputDevice>>(emptyList()) }
    var volumeFraction by remember { mutableFloatStateOf(0.7f) }

    LaunchedEffect(visible) {
        if (visible) {
            devices = MusicAudioOutputManager.listOutputDevices(context)
            volumeFraction = MusicAudioOutputManager.getMediaVolumeFraction(context)
        }
    }

    if (visible) {
        BackHandler(onBack = onDismiss)
    }

    val panelBg = if (isDark) Color(0xF5151926) else Color(0xFAF5F8FF)
    val cardBg = if (isDark) Color(0xFF1F2538) else Color(0xFFFFFFFF)
    val borderCol = if (isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF3E63DD).copy(alpha = 0.12f)
    val primaryText = if (isDark) Color(0xFFF3F6FC) else Color(0xFF151C2E)
    val secondaryText = if (isDark) Color(0xFF9AA5BD) else Color(0xFF5D6982)
    val accentBlue = Color(0xFF3E63DD)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(160)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (isDark) 0.56f else 0.34f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            Column(
                modifier = Modifier
                    .animateEnterExit(
                        enter = slideInVertically(
                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 400f),
                            initialOffsetY = { it },
                        ),
                        exit = slideOutVertically(
                            animationSpec = tween(190),
                            targetOffsetY = { it },
                        ),
                    )
                    .fillMaxWidth()
                    .clip(sheetShape)
                    .background(panelBg)
                    .border(1.dp, borderCol, sheetShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(secondaryText.copy(alpha = 0.32f)),
                )
                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "播放设备与通知栏",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryText,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .glasmioPressScale(0.90f)
                            .clip(CircleShape)
                            .background(cardBg)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = secondaryText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 1. 音频输出设备列表（零卡顿原生直读）
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    devices.forEach { dev ->
                        val active = dev.isActive
                        val rowBg by animateColorAsState(
                            targetValue = if (active) accentBlue.copy(alpha = if (isDark) 0.24f else 0.12f) else cardBg,
                            animationSpec = tween(160),
                            label = "audio_dev_bg_${dev.id}",
                        )
                        val rowBorder = if (active) accentBlue.copy(alpha = 0.55f) else borderCol
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .glasmioPressScale(0.98f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(rowBg)
                                .border(1.dp, rowBorder, RoundedCornerShape(16.dp))
                                .clickable {
                                    MusicAudioOutputManager.selectOutputDevice(context, dev)
                                    devices = MusicAudioOutputManager.listOutputDevices(context)
                                    engine.refreshMediaNotification()
                                    AniBoxToast.show("音频输出：${dev.name}")
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (active) accentBlue else secondaryText.copy(alpha = 0.14f),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = deviceIconFor(dev.kind),
                                    contentDescription = dev.name,
                                    tint = if (active) Color.White else primaryText,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = dev.name,
                                fontSize = 14.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (active) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "当前使用",
                                    tint = accentBlue,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 2. 媒体音量直调 + 蓝牙配对入口
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(cardBg)
                        .border(1.dp, borderCol, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VolumeUp,
                        contentDescription = "媒体音量",
                        tint = accentBlue,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Slider(
                        value = volumeFraction,
                        onValueChange = { v ->
                            volumeFraction = v
                            MusicAudioOutputManager.setMediaVolumeFraction(context, v)
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = accentBlue,
                            activeTrackColor = accentBlue,
                            inactiveTrackColor = accentBlue.copy(alpha = 0.20f),
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .glasmioPressScale(0.94f)
                            .clip(RoundedCornerShape(99.dp))
                            .background(accentBlue.copy(alpha = if (isDark) 0.22f else 0.11f))
                            .clickable {
                                onDismiss()
                                MusicAudioOutputManager.openBluetoothSettings(context)
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bluetooth,
                            contentDescription = "蓝牙设置",
                            tint = accentBlue,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "配对",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = accentBlue,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 3. 通知栏控件皮肤三套即时热切换
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.NotificationsActive,
                        contentDescription = null,
                        tint = accentBlue,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "通知栏控件样式",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText,
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MusicNotificationStyle.entries.forEach { style ->
                        val selected = uiSettings.notificationStyle == style
                        val previewBrush = when (style) {
                            MusicNotificationStyle.GLASS_AURORA -> Brush.linearGradient(
                                listOf(Color(0xFF1D2844), Color(0xFF0E1320)),
                            )
                            MusicNotificationStyle.FROSTED_LIGHT -> Brush.linearGradient(
                                listOf(Color(0xFFF6F9FF), Color(0xFFE3ECFE)),
                            )
                            MusicNotificationStyle.SYSTEM_NATIVE -> Brush.linearGradient(
                                listOf(Color(0xFF394152), Color(0xFF252A36)),
                            )
                        }
                        val labelColor = when {
                            selected -> accentBlue
                            else -> primaryText
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .glasmioPressScale(0.95f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (selected) accentBlue.copy(alpha = if (isDark) 0.22f else 0.12f) else cardBg,
                                )
                                .border(
                                    width = if (selected) 1.4.dp else 1.dp,
                                    color = if (selected) accentBlue else borderCol,
                                    shape = RoundedCornerShape(14.dp),
                                )
                                .clickable {
                                    MusicUiPreferences.setNotificationStyle(context, style)
                                    engine.refreshMediaNotification(force = true)
                                    AniBoxToast.show("通知栏已切换为「${style.label}」")
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(22.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(previewBrush)
                                    .border(0.6.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(8.dp)),
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = style.label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = labelColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun deviceIconFor(kind: MusicAudioOutputDevice.Kind): ImageVector = when (kind) {
    MusicAudioOutputDevice.Kind.SPEAKER -> Icons.Rounded.Speaker
    MusicAudioOutputDevice.Kind.BLUETOOTH -> Icons.Rounded.Bluetooth
    MusicAudioOutputDevice.Kind.WIRED_HEADSET -> Icons.Rounded.Headphones
    MusicAudioOutputDevice.Kind.USB_AUDIO -> Icons.Rounded.Usb
    MusicAudioOutputDevice.Kind.HDMI_OR_CAST -> Icons.Rounded.Tv
    MusicAudioOutputDevice.Kind.EARPIECE -> Icons.Rounded.VolumeUp
    MusicAudioOutputDevice.Kind.OTHER -> Icons.Rounded.Speaker
}
