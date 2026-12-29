package com.anibox.mobile.ui.music.player.yuma

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.playback.DefaultMusicEqPresets
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.music.playback.MusicPlaybackState
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.formatMusicDuration
import com.anibox.mobile.ui.music.theme.MusicNotificationStyle
import com.anibox.mobile.ui.music.theme.MusicPlayerStyle
import com.anibox.mobile.ui.music.theme.MusicPlayerUiSettings
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaPlayerBgStyle
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.YumaSliderStyle
import com.anibox.mobile.ui.music.theme.yumaClickable
import java.util.Locale

enum class YumaMenuScreen {
    SETTINGS,
    CUSTOMIZATION,
    SLEEP_TIMER,
    SPEED_PITCH,
    EQUALIZER,
    DETAILS,
}

/**
 * 1:1 复刻 YumaPlayer `FullPlayerOptionsMenu.kt` + `SettingsMenuContent.kt` + `CustomizationMenuContent.kt`：
 * - 顶部 2×2 Mini-Bento 网格（睡眠定时 / 均衡器 / 播放速度 / 界面与视觉）
 * - 4 格快捷动作行（切换 Namida / 存至 NAS / 复制歌名 / 音频详情）
 * - 水平滑动切换二级页（视觉定制含三段进度条样式 + 沉浸全幅开关 + 背景风格 + 封面光晕 + 内联歌词；睡眠定时；倍速音调；10 段均衡预设）
 */
@Composable
fun YumaPlayerOptionsOverlay(
    initialScreen: YumaMenuScreen?,
    track: MusicTrack,
    state: MusicPlaybackState,
    uiSettings: MusicPlayerUiSettings,
    vibrant: Color,
    darkMuted: Color,
    engine: MusicPlaybackEngine,
    onAddToPlaylist: () -> Unit,
    onSaveOnlineTrack: (() -> Unit)?,
    onSwitchToNamida: () -> Unit,
    onOpenAudioOutput: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var screen by remember { mutableStateOf(initialScreen ?: YumaMenuScreen.SETTINGS) }
    val visible = initialScreen != null
    if (initialScreen != null && screen != initialScreen && !visible) {
        screen = initialScreen
    }
    androidx.compose.runtime.LaunchedEffect(initialScreen) {
        if (initialScreen != null) {
            screen = initialScreen
        }
    }

    if (visible) {
        BackHandler {
            if (screen != YumaMenuScreen.SETTINGS) {
                screen = YumaMenuScreen.SETTINGS
            } else {
                onDismiss()
            }
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(180)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.56f))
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
                            animationSpec = spring(dampingRatio = 0.84f, stiffness = 380f),
                            initialOffsetY = { it },
                        ),
                        exit = slideOutVertically(
                            animationSpec = tween(200),
                            targetOffsetY = { it },
                        ),
                    )
                    .fillMaxWidth()
                    .heightIn(max = 580.dp)
                    .clip(sheetShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0xF5191820),
                                Color(0xFA111116),
                            ),
                        ),
                    )
                    .border(
                        width = 0.8.dp,
                        brush = Brush.verticalGradient(
                            listOf(vibrant.copy(alpha = 0.32f), Color.White.copy(alpha = 0.06f)),
                        ),
                        shape = sheetShape,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
            // 顶部短指示条
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(38.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.24f)),
            )
            Spacer(modifier = Modifier.height(14.dp))

            AnimatedContent(
                targetState = screen,
                transitionSpec = {
                    if (targetState != YumaMenuScreen.SETTINGS) {
                        (slideInHorizontally { it / 2 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 2 } + fadeOut())
                    } else {
                        (slideInHorizontally { -it / 2 } + fadeIn()) togetherWith (slideOutHorizontally { it / 2 } + fadeOut())
                    }
                },
                label = "yumaMenuNav",
            ) { cur ->
                when (cur) {
                    YumaMenuScreen.SETTINGS -> YumaMainOptionsContent(
                        track = track,
                        state = state,
                        vibrant = vibrant,
                        onOpenSleep = { screen = YumaMenuScreen.SLEEP_TIMER },
                        onOpenEq = { screen = YumaMenuScreen.EQUALIZER },
                        onOpenSpeed = { screen = YumaMenuScreen.SPEED_PITCH },
                        onOpenCustomization = { screen = YumaMenuScreen.CUSTOMIZATION },
                        onOpenDetails = { screen = YumaMenuScreen.DETAILS },
                        onAddToPlaylist = {
                            onDismiss()
                            onAddToPlaylist()
                        },
                        onSaveToNas = {
                            onDismiss()
                            onSaveOnlineTrack?.invoke()
                        },
                        onCopyInfo = {
                            clipboard.setText(AnnotatedString("${track.displayTitle} - ${track.displayArtist}"))
                            AniBoxToast.show("已复制歌曲信息")
                            onDismiss()
                        },
                        onSwitchToNamida = {
                            onDismiss()
                            onSwitchToNamida()
                        },
                    )

                    YumaMenuScreen.CUSTOMIZATION -> YumaCustomizationContent(
                        uiSettings = uiSettings,
                        vibrant = vibrant,
                        onBack = { screen = YumaMenuScreen.SETTINGS },
                        onUpdate = { transform -> MusicUiPreferences.update(context, transform) },
                        onNotificationStyleChanged = { style ->
                            MusicUiPreferences.setNotificationStyle(context, style)
                            engine.refreshMediaNotification(force = true)
                            AniBoxToast.show("通知栏已切换为「${style.label}」")
                        },
                        onOpenAudioOutput = {
                            onDismiss()
                            onOpenAudioOutput()
                        },
                        onSwitchToNamida = {
                            onDismiss()
                            onSwitchToNamida()
                        },
                    )

                    YumaMenuScreen.SLEEP_TIMER -> YumaSleepTimerContent(
                        state = state,
                        vibrant = vibrant,
                        onBack = { screen = YumaMenuScreen.SETTINGS },
                        onSetMinutes = { mins ->
                            engine.setSleepTimerMinutes(mins)
                            AniBoxToast.show(if (mins > 0) "已设置 $mins 分钟后暂停" else "已关闭睡眠定时")
                        },
                        onSetAfterTrack = { enabled ->
                            engine.setSleepAfterCurrentTrack(enabled)
                            AniBoxToast.show(if (enabled) "播完本首后自动暂停" else "已取消播完暂停")
                        },
                    )

                    YumaMenuScreen.SPEED_PITCH -> YumaSpeedPitchContent(
                        state = state,
                        vibrant = vibrant,
                        engine = engine,
                        onBack = { screen = YumaMenuScreen.SETTINGS },
                    )

                    YumaMenuScreen.EQUALIZER -> YumaEqualizerQuickContent(
                        state = state,
                        vibrant = vibrant,
                        engine = engine,
                        onBack = { screen = YumaMenuScreen.SETTINGS },
                    )

                    YumaMenuScreen.DETAILS -> YumaTrackDetailsContent(
                        track = track,
                        state = state,
                        vibrant = vibrant,
                        onBack = { screen = YumaMenuScreen.SETTINGS },
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun YumaMainOptionsContent(
    track: MusicTrack,
    state: MusicPlaybackState,
    vibrant: Color,
    onOpenSleep: () -> Unit,
    onOpenEq: () -> Unit,
    onOpenSpeed: () -> Unit,
    onOpenCustomization: () -> Unit,
    onOpenDetails: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onSaveToNas: () -> Unit,
    onCopyInfo: () -> Unit,
    onSwitchToNamida: () -> Unit,
) {
    val sleepStatus = when {
        state.sleepTimerRemainingSeconds != null && state.sleepTimerRemainingSeconds > 0 ->
            "%02d:%02d".format(state.sleepTimerRemainingSeconds / 60, state.sleepTimerRemainingSeconds % 60)
        state.sleepAfterCurrentTrack -> "播完本首"
        else -> "未开启"
    }
    val speedStatus = String.format(Locale.US, "%.2gx", state.playbackSpeed)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 2x2 Mini-Bento 网格（1:1 复刻 SettingsMenuContent.kt）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            YumaMiniBentoTile(
                icon = Icons.Rounded.Bedtime,
                title = "睡眠定时",
                status = sleepStatus,
                active = state.sleepTimerRemainingSeconds != null || state.sleepAfterCurrentTrack,
                accent = vibrant,
                onClick = onOpenSleep,
                modifier = Modifier.weight(1f),
            )
            YumaMiniBentoTile(
                icon = Icons.Rounded.GraphicEq,
                title = "均衡音效",
                status = if (state.eqEnabled) state.eqPresetName else "关闭",
                active = state.eqEnabled,
                accent = vibrant,
                onClick = onOpenEq,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            YumaMiniBentoTile(
                icon = Icons.Rounded.Speed,
                title = "倍速与音调",
                status = speedStatus,
                active = state.playbackSpeed != 1f || state.playbackPitch != 1f,
                accent = vibrant,
                onClick = onOpenSpeed,
                modifier = Modifier.weight(1f),
            )
            YumaMiniBentoTile(
                icon = Icons.Rounded.Palette,
                title = "界面与视觉",
                status = "封面/进度条/背景",
                active = true,
                accent = vibrant,
                onClick = onOpenCustomization,
                modifier = Modifier.weight(1f),
            )
        }

        // 快捷按钮行（收藏到歌单 / 切 Namida / 存至 NAS / 音轨详情）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            YumaQuickActionButton(
                icon = Icons.Rounded.PlaylistAdd,
                label = "加歌单",
                accent = vibrant,
                highlighted = true,
                onClick = onAddToPlaylist,
                modifier = Modifier.weight(1f),
            )
            YumaQuickActionButton(
                icon = Icons.Rounded.SwapHoriz,
                label = "切 Namida",
                accent = vibrant,
                onClick = onSwitchToNamida,
                modifier = Modifier.weight(1f),
            )
            if (track.source == MusicTrackSource.ONLINE_SERVER) {
                YumaQuickActionButton(
                    icon = Icons.Rounded.Download,
                    label = "存至 NAS",
                    accent = vibrant,
                    onClick = onSaveToNas,
                    modifier = Modifier.weight(1f),
                )
            } else {
                YumaQuickActionButton(
                    icon = Icons.Rounded.Share,
                    label = "复制信息",
                    accent = vibrant,
                    onClick = onCopyInfo,
                    modifier = Modifier.weight(1f),
                )
            }
            YumaQuickActionButton(
                icon = Icons.Rounded.Info,
                label = "音轨详情",
                accent = vibrant,
                onClick = onOpenDetails,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun YumaCustomizationContent(
    uiSettings: MusicPlayerUiSettings,
    vibrant: Color,
    onBack: () -> Unit,
    onUpdate: ((MusicPlayerUiSettings) -> MusicPlayerUiSettings) -> Unit,
    onNotificationStyleChanged: (MusicNotificationStyle) -> Unit,
    onOpenAudioOutput: () -> Unit,
    onSwitchToNamida: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        YumaSubMenuHeader(title = "界面与视觉定制", onBack = onBack)

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            YumaMiniBentoTile(
                icon = Icons.Rounded.BlurOn,
                title = "背景风格",
                status = uiSettings.yumaBgStyle.label,
                active = uiSettings.yumaBgStyle != YumaPlayerBgStyle.GRADIENT,
                accent = vibrant,
                onClick = {
                    val next = when (uiSettings.yumaBgStyle) {
                        YumaPlayerBgStyle.GRADIENT -> YumaPlayerBgStyle.BLUR
                        YumaPlayerBgStyle.BLUR -> YumaPlayerBgStyle.LIVE
                        YumaPlayerBgStyle.LIVE -> YumaPlayerBgStyle.GRADIENT
                    }
                    onUpdate { it.copy(yumaBgStyle = next) }
                },
                modifier = Modifier.weight(1f),
            )
            YumaMiniBentoTile(
                icon = if (uiSettings.yumaImmersiveMode) Icons.Rounded.Fullscreen else Icons.Rounded.FullscreenExit,
                title = "封面模式",
                status = if (uiSettings.yumaImmersiveMode) "全幅沉浸" else "标准卡片",
                active = uiSettings.yumaImmersiveMode,
                accent = vibrant,
                onClick = { onUpdate { it.copy(yumaImmersiveMode = !it.yumaImmersiveMode) } },
                modifier = Modifier.weight(1f),
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            YumaMiniBentoTile(
                icon = Icons.Rounded.AutoAwesome,
                title = "封面氛围光晕",
                status = if (uiSettings.yumaCoverGlow) "已开启" else "已关闭",
                active = uiSettings.yumaCoverGlow,
                accent = vibrant,
                onClick = { onUpdate { it.copy(yumaCoverGlow = !it.yumaCoverGlow) } },
                modifier = Modifier.weight(1f),
            )
            YumaMiniBentoTile(
                icon = Icons.Rounded.Lyrics,
                title = "内联歌词条",
                status = if (uiSettings.yumaInlineLyrics) "已开启" else "已关闭",
                active = uiSettings.yumaInlineLyrics,
                accent = vibrant,
                onClick = { onUpdate { it.copy(yumaInlineLyrics = !it.yumaInlineLyrics) } },
                modifier = Modifier.weight(1f),
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            YumaMiniBentoTile(
                icon = Icons.Rounded.Tune,
                title = "音质规格徽章",
                status = if (uiSettings.yumaShowCodecBadge) "显示" else "隐藏",
                active = uiSettings.yumaShowCodecBadge,
                accent = vibrant,
                onClick = { onUpdate { it.copy(yumaShowCodecBadge = !it.yumaShowCodecBadge) } },
                modifier = Modifier.weight(1f),
            )
            YumaMiniBentoTile(
                icon = Icons.Rounded.SwapHoriz,
                title = "播放器皮肤",
                status = "当前 Yuma，点此切 Namida",
                active = false,
                accent = vibrant,
                onClick = onSwitchToNamida,
                modifier = Modifier.weight(1f),
            )
        }

        Text(
            text = "进度条风格",
            fontFamily = YumaDotMatrixFont,
            fontSize = 12.sp,
            color = Color.White.copy(alpha = 0.65f),
            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
        )

        // 三段式进度条风格切换（Standard | Stardust | Pixel）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(YumaSliderStyle.STANDARD, YumaSliderStyle.STARDUST, YumaSliderStyle.PIXEL).forEach { style ->
                val selected = uiSettings.yumaSliderStyle == style
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .yumaClickable(pressedScale = 0.96f) {
                            onUpdate { it.copy(yumaSliderStyle = style) }
                        }
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) vibrant else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = style.label,
                        fontFamily = YumaPoppinsFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = if (selected) Color(0xFF141416) else Color.White.copy(alpha = 0.80f),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        ) {
            Text(
                text = "通知栏控件样式",
                fontFamily = YumaDotMatrixFont,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.65f),
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .yumaClickable(pressedScale = 0.94f, onClick = onOpenAudioOutput)
                    .clip(RoundedCornerShape(99.dp))
                    .background(Color.White.copy(alpha = 0.10f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = "播放设备",
                    tint = vibrant,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "播放设备",
                    fontFamily = YumaPoppinsFont,
                    fontSize = 11.5.sp,
                    color = Color.White.copy(alpha = 0.90f),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            MusicNotificationStyle.entries.forEach { nStyle ->
                val selected = uiSettings.notificationStyle == nStyle
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .yumaClickable(pressedScale = 0.96f) {
                            onNotificationStyleChanged(nStyle)
                        }
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) vibrant else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = nStyle.label,
                        fontFamily = YumaPoppinsFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        maxLines = 1,
                        color = if (selected) Color(0xFF141416) else Color.White.copy(alpha = 0.80f),
                    )
                }
            }
        }
    }
}

@Composable
private fun YumaSleepTimerContent(
    state: MusicPlaybackState,
    vibrant: Color,
    onBack: () -> Unit,
    onSetMinutes: (Int) -> Unit,
    onSetAfterTrack: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        YumaSubMenuHeader(title = "睡眠定时", onBack = onBack)

        val presets = listOf(15, 30, 45, 60)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { mins ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .yumaClickable(pressedScale = 0.95f) { onSetMinutes(mins) }
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.09f))
                        .border(0.8.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "${mins}分钟",
                        fontFamily = YumaPoppinsFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = Color.White,
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.07f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "播完当前曲目后暂停",
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = Color.White,
                )
                Text(
                    text = "不打断正在听的这首歌",
                    fontFamily = YumaPoppinsFont,
                    fontSize = 11.5.sp,
                    color = Color.White.copy(alpha = 0.60f),
                )
            }
            Switch(
                checked = state.sleepAfterCurrentTrack,
                onCheckedChange = onSetAfterTrack,
                colors = SwitchDefaults.colors(checkedTrackColor = vibrant, checkedThumbColor = Color(0xFF141416)),
            )
        }

        if (state.sleepTimerRemainingSeconds != null || state.sleepAfterCurrentTrack) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .yumaClickable(pressedScale = 0.97f) { onSetMinutes(0) }
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0x38FF6B6B)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "关闭当前定时",
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = Color(0xFFFFA8A8),
                )
            }
        }
    }
}

@Composable
private fun YumaSpeedPitchContent(
    state: MusicPlaybackState,
    vibrant: Color,
    engine: MusicPlaybackEngine,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            YumaSubMenuHeader(title = "倍速与音调", onBack = onBack, modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .yumaClickable { engine.resetSpeedAndPitch() }
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Refresh, "重置", tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.07f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("播放速度", fontFamily = YumaPoppinsFont, fontSize = 13.sp, color = Color.White)
                Text(
                    String.format(Locale.US, "%.2fx", state.playbackSpeed),
                    fontFamily = YumaDotMatrixFont,
                    fontSize = 13.sp,
                    color = vibrant,
                )
            }
            Slider(
                value = state.playbackSpeed,
                onValueChange = { engine.setPlaybackSpeed((it * 20f).toInt() / 20f) },
                valueRange = 0.5f..2.0f,
                colors = SliderDefaults.colors(thumbColor = vibrant, activeTrackColor = vibrant),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("音调高低", fontFamily = YumaPoppinsFont, fontSize = 13.sp, color = Color.White)
                Text(
                    String.format(Locale.US, "%.2fx", state.playbackPitch),
                    fontFamily = YumaDotMatrixFont,
                    fontSize = 13.sp,
                    color = vibrant,
                )
            }
            Slider(
                value = state.playbackPitch,
                onValueChange = { engine.setPlaybackPitch((it * 20f).toInt() / 20f) },
                valueRange = 0.5f..2.0f,
                colors = SliderDefaults.colors(thumbColor = vibrant, activeTrackColor = vibrant),
            )
        }
    }
}

@Composable
private fun YumaEqualizerQuickContent(
    state: MusicPlaybackState,
    vibrant: Color,
    engine: MusicPlaybackEngine,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            YumaSubMenuHeader(title = "均衡音效", onBack = onBack, modifier = Modifier.weight(1f))
            Switch(
                checked = state.eqEnabled,
                onCheckedChange = { engine.setEqEnabled(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = vibrant, checkedThumbColor = Color(0xFF141416)),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DefaultMusicEqPresets.chunked(3).forEach { rowPresets ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowPresets.forEach { preset ->
                        val active = state.eqEnabled && state.eqPresetName == preset.name
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .yumaClickable(pressedScale = 0.96f) {
                                    engine.setEqEnabled(true)
                                    engine.applyEqPreset(preset)
                                }
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) vibrant else Color.White.copy(alpha = 0.08f))
                                .border(0.7.dp, Color.White.copy(alpha = if (active) 0f else 0.14f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = preset.name,
                                fontFamily = YumaPoppinsFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                color = if (active) Color(0xFF141416) else Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }
                    repeat(3 - rowPresets.size) { Spacer(modifier = Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun YumaTrackDetailsContent(
    track: MusicTrack,
    state: MusicPlaybackState,
    vibrant: Color,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        YumaSubMenuHeader(title = "音频与曲目详情", onBack = onBack)
        val rows = listOf(
            "标题" to track.displayTitle,
            "艺术家" to track.displayArtist.ifBlank { "未知" },
            "专辑" to track.displayAlbum,
            "来源" to if (track.source == MusicTrackSource.ONLINE_SERVER) "Web 端音乐源引擎 (${track.onlineSourcePlatform.uppercase().ifBlank { "ONLINE" }})" else "飞牛本地音乐库",
            "音频规格" to track.audioSpec.qualityBadge().ifBlank { "标准音频流" },
            "时长" to formatMusicDuration(state.durationMs.takeIf { it > 0L } ?: track.durationMs),
            "队列位置" to "${(state.currentIndex + 1).coerceAtLeast(1)} / ${state.queue.size.coerceAtLeast(1)}",
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.07f))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            rows.forEach { (k, v) ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(k, fontFamily = YumaPoppinsFont, fontSize = 12.sp, color = Color.White.copy(alpha = 0.58f))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = v,
                        fontFamily = YumaPoppinsFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.5.sp,
                        color = if (k == "音频规格") vibrant else Color.White.copy(alpha = 0.92f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun YumaSubMenuHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .yumaClickable(pressedScale = 0.90f, onClick = onBack)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = title,
            fontFamily = YumaDotMatrixFont,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = Color.White,
        )
    }
}

@Composable
private fun YumaMiniBentoTile(
    icon: ImageVector,
    title: String,
    status: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(18.dp)
    val bg = if (active) accent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.07f)
    val borderColor = if (active) accent.copy(alpha = 0.48f) else Color.White.copy(alpha = 0.12f)
    Column(
        modifier = modifier
            .yumaClickable(pressedScale = 0.96f, onClick = onClick)
            .clip(shape)
            .background(bg, shape)
            .border(0.8.dp, borderColor, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = if (active) accent else Color.White.copy(alpha = 0.84f),
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = title,
            fontFamily = YumaPoppinsFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.5.sp,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = status,
            fontFamily = YumaPoppinsFont,
            fontSize = 11.sp,
            color = if (active) accent.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.58f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun YumaQuickActionButton(
    icon: ImageVector,
    label: String,
    accent: Color,
    highlighted: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .height(62.dp)
            .yumaClickable(pressedScale = 0.94f, onClick = onClick)
            .clip(shape)
            .background(if (highlighted) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.07f))
            .border(0.7.dp, if (highlighted) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.12f), shape)
            .padding(horizontal = 4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (highlighted) accent else Color.White.copy(alpha = 0.86f),
            modifier = Modifier.size(19.dp),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            fontFamily = YumaPoppinsFont,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.86f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
