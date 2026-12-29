package com.anibox.mobile.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.anibox.mobile.device.DeviceShellPrefStore
import com.anibox.mobile.device.PlayerSeekBarStyle
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

enum class PlayerPanelSheet {
    DANMAKU,
    SUBTITLE,
    AUDIO,
    VERSION,
    BITRATE,
    SHADER,
    SPEED,
    SKIP,
    SLEEP,
    EPISODES,
    STATS,
}

/**
 * 底部无框透明悬浮控制栏：
 * - 上行：已播时间 | 粉白进度条 | 总时长
 * - 下行：左（弹幕 - 字幕 - 音频）| 中（倍速 - 播放/暂停正中 - 下一集）| 右（超分 - 跳过片头片尾 - 选集）
 */
@Composable
fun PlayerBottomPanel(
    positionFlow: StateFlow<Double>,
    durationSec: Double,
    isPlaying: Boolean,
    speed: Double,
    shaderPreset: ShaderPreset,
    danmakuEnabled: Boolean,
    skipActive: Boolean,
    introRange: ClosedFloatingPointRange<Float>? = null,
    outroRange: ClosedFloatingPointRange<Float>? = null,
    hasVersions: Boolean = false,
    showBitrate: Boolean = false,
    bitrateLabel: String = "原画",
    isTranscoding: Boolean = false,
    showTrackAndSkipControls: Boolean = true,
    hasNextEpisode: Boolean,
    hasEpisodes: Boolean,
    activeSheet: PlayerPanelSheet?,
    onSeek: (Double) -> Unit,
    onTogglePause: () -> Unit,
    onNextEpisode: () -> Unit,
    onOpenSheet: (PlayerPanelSheet) -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val layout = LocalAniBoxLayout.current
    val context = LocalContext.current
    val deviceShellConfig by DeviceShellPrefStore.state.collectAsState()
    LaunchedEffect(Unit) {
        DeviceShellPrefStore.ensureLoaded(context)
    }
    val isTabletUi = layout.smallestWidthDp >= 460 || (layout.widthDp >= 840 && layout.heightDp >= 460)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                // 拦截底栏区域触摸事件穿透至底层 PlayerGestureOverlay，避免在进度条周边滑动/停顿误触长按倍速
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent()
                    } while (ev.changes.any { it.pressed })
                }
            }
            .background(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.35f to Color(0x45000000),
                    1f to Color(0x9E000000),
                )
            )
            .padding(
                start = if (isTabletUi) 28.dp else 20.dp,
                end = if (isTabletUi) 28.dp else 20.dp,
                top = if (isTabletUi) 32.dp else 26.dp,
                bottom = if (isTabletUi) 20.dp else 14.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(if (isTabletUi) 10.dp else 6.dp),
    ) {
        PlayerSeekTimeRow(
            positionFlow = positionFlow,
            durationSec = durationSec,
            isPlaying = isPlaying,
            seekBarStyle = deviceShellConfig.seekBarStyle,
            isTabletUi = isTabletUi,
            introRange = introRange,
            outroRange = outroRange,
            onSeek = onSeek,
            onInteraction = onInteraction,
        )

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val panelWidth = maxWidth
            val isCompactSingleRow = !showTrackAndSkipControls && !hasVersions && !showBitrate && panelWidth >= 240.dp
            val useSingleRow = panelWidth >= 560.dp || isCompactSingleRow
            if (useSingleRow) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        LeftGroupButtons(
                            danmakuEnabled = danmakuEnabled,
                            hasVersions = hasVersions,
                            showSubAndAudio = showTrackAndSkipControls,
                            activeSheet = activeSheet,
                            onOpenSheet = onOpenSheet,
                            onInteraction = onInteraction,
                        )
                    }
                    Box(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CenterTransportButtons(
                            isPlaying = isPlaying,
                            speed = speed,
                            hasNextEpisode = hasNextEpisode,
                            compact = isCompactSingleRow && panelWidth < 360.dp,
                            onTogglePause = onTogglePause,
                            onOpenSpeed = {
                                onInteraction()
                                onOpenSheet(PlayerPanelSheet.SPEED)
                            },
                            onNextEpisode = onNextEpisode,
                            onInteraction = onInteraction,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        RightGroupButtons(
                            shaderPreset = shaderPreset,
                            skipActive = skipActive,
                            showBitrate = showBitrate,
                            bitrateLabel = bitrateLabel,
                            isTranscoding = isTranscoding,
                            showShaderAndSkip = showTrackAndSkipControls,
                            hasEpisodes = hasEpisodes,
                            activeSheet = activeSheet,
                            onOpenSheet = onOpenSheet,
                            onInteraction = onInteraction,
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        CenterTransportButtons(
                            isPlaying = isPlaying,
                            speed = speed,
                            hasNextEpisode = hasNextEpisode,
                            onTogglePause = onTogglePause,
                            onOpenSpeed = {
                                onInteraction()
                                onOpenSheet(PlayerPanelSheet.SPEED)
                            },
                            onNextEpisode = onNextEpisode,
                            onInteraction = onInteraction,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LeftGroupButtons(
                            danmakuEnabled = danmakuEnabled,
                            hasVersions = hasVersions,
                            showSubAndAudio = showTrackAndSkipControls,
                            activeSheet = activeSheet,
                            onOpenSheet = onOpenSheet,
                            onInteraction = onInteraction,
                        )
                        RightGroupButtons(
                            shaderPreset = shaderPreset,
                            skipActive = skipActive,
                            showBitrate = showBitrate,
                            bitrateLabel = bitrateLabel,
                            isTranscoding = isTranscoding,
                            showShaderAndSkip = showTrackAndSkipControls,
                            hasEpisodes = hasEpisodes,
                            activeSheet = activeSheet,
                            onOpenSheet = onOpenSheet,
                            onInteraction = onInteraction,
                        )
                    }
                }
            }
        }
    }
}

/** 左边：弹幕 - 字幕 - 音频 - 版本 */
@Composable
private fun LeftGroupButtons(
    danmakuEnabled: Boolean,
    hasVersions: Boolean,
    showSubAndAudio: Boolean = true,
    activeSheet: PlayerPanelSheet?,
    onOpenSheet: (PlayerPanelSheet) -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val layout = LocalAniBoxLayout.current
    val isTabletUi = layout.smallestWidthDp >= 460 || (layout.widthDp >= 840 && layout.heightDp >= 460)
    val btnSize = if (isTabletUi) 48.dp else 34.dp
    val dmIconSize = if (isTabletUi) 26.dp else 19.dp
    val stdIconSize = if (isTabletUi) 27.dp else 20.dp
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isTabletUi) 10.dp else 4.dp),
    ) {
        MpvControlButton(
            onClick = {
                onInteraction()
                onOpenSheet(PlayerPanelSheet.DANMAKU)
            },
            size = btnSize,
            active = activeSheet == PlayerPanelSheet.DANMAKU,
        ) {
            Icon(
                imageVector = Icons.Rounded.ChatBubbleOutline,
                contentDescription = "弹幕",
                tint = if (danmakuEnabled) PlayerGlassTokens.SeekFg else Color.White.copy(alpha = 0.68f),
                modifier = Modifier.size(dmIconSize),
            )
        }
        if (showSubAndAudio) {
            MpvControlButton(
                onClick = {
                    onInteraction()
                    onOpenSheet(PlayerPanelSheet.SUBTITLE)
                },
                size = btnSize,
                active = activeSheet == PlayerPanelSheet.SUBTITLE,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Subtitles,
                    contentDescription = "字幕",
                    tint = Color.White,
                    modifier = Modifier.size(stdIconSize),
                )
            }
            MpvControlButton(
                onClick = {
                    onInteraction()
                    onOpenSheet(PlayerPanelSheet.AUDIO)
                },
                size = btnSize,
                active = activeSheet == PlayerPanelSheet.AUDIO,
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = "音频",
                    tint = Color.White,
                    modifier = Modifier.size(stdIconSize),
                )
            }
        }
        if (hasVersions) {
            MpvControlButton(
                onClick = {
                    onInteraction()
                    onOpenSheet(PlayerPanelSheet.VERSION)
                },
                size = btnSize,
                active = activeSheet == PlayerPanelSheet.VERSION,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Layers,
                    contentDescription = "切换版本",
                    tint = if (activeSheet == PlayerPanelSheet.VERSION) PlayerGlassTokens.SeekFg else Color.White,
                    modifier = Modifier.size(stdIconSize),
                )
            }
        }
    }
}

/** 中间：倍速 - 播放/暂停（严格居中） - 下一集 */
@Composable
private fun CenterTransportButtons(
    isPlaying: Boolean,
    speed: Double,
    hasNextEpisode: Boolean,
    compact: Boolean = false,
    onTogglePause: () -> Unit,
    onOpenSpeed: () -> Unit,
    onNextEpisode: () -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val layout = LocalAniBoxLayout.current
    val isTabletUi = layout.smallestWidthDp >= 460 || (layout.widthDp >= 840 && layout.heightDp >= 460)
    val sideBoxW = if (isTabletUi) 56.dp else if (compact) 38.dp else 42.dp
    val sideBoxH = if (isTabletUi) 48.dp else 38.dp
    val playBtnSize = if (isTabletUi) 56.dp else 44.dp
    val playIconSize = if (isTabletUi) 38.dp else 30.dp
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isTabletUi) 18.dp else if (compact) 8.dp else 12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(sideBoxW)
                .height(sideBoxH)
                .clickable(onClick = onOpenSpeed),
            contentAlignment = Alignment.Center,
        ) {
            val speedText = if (speed == 1.0) "1.0x" else String.format(Locale.US, "%.2gx", speed)
            Text(
                text = speedText,
                color = if (speed != 1.0) PlayerGlassTokens.SeekFg else Color.White,
                fontSize = if (isTabletUi) 16.sp else 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        MpvControlButton(
            onClick = {
                onInteraction()
                onTogglePause()
            },
            size = playBtnSize,
            active = false,
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (isPlaying) "暂停" else "播放",
                tint = Color.White,
                modifier = Modifier.size(playIconSize),
            )
        }
        if (hasNextEpisode) {
            Box(
                modifier = Modifier
                    .width(sideBoxW)
                    .height(sideBoxH),
                contentAlignment = Alignment.Center,
            ) {
                MpvControlButton(
                    onClick = {
                        onInteraction()
                        onNextEpisode()
                    },
                    size = sideBoxH,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一集",
                        tint = Color.White,
                        modifier = Modifier.size(if (isTabletUi) 32.dp else 24.dp),
                    )
                }
            }
        } else {
            Box(modifier = Modifier.width(sideBoxW).height(sideBoxH))
        }
    }
}

/** 右边：码率 - 超分 - 跳过片头片尾 - 选集 */
@Composable
private fun RightGroupButtons(
    shaderPreset: ShaderPreset,
    skipActive: Boolean,
    showBitrate: Boolean,
    bitrateLabel: String,
    isTranscoding: Boolean,
    showShaderAndSkip: Boolean = true,
    hasEpisodes: Boolean,
    activeSheet: PlayerPanelSheet?,
    onOpenSheet: (PlayerPanelSheet) -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val layout = LocalAniBoxLayout.current
    val isTabletUi = layout.smallestWidthDp >= 460 || (layout.widthDp >= 840 && layout.heightDp >= 460)
    val btnSize = if (isTabletUi) 48.dp else 34.dp
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isTabletUi) 10.dp else 4.dp),
    ) {
        if (showBitrate) {
            Box(
                modifier = Modifier
                    .height(btnSize)
                    .clickable {
                        onInteraction()
                        onOpenSheet(PlayerPanelSheet.BITRATE)
                    }
                    .padding(horizontal = if (isTabletUi) 8.dp else 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = bitrateLabel.ifBlank { "原画" },
                    color = if (isTranscoding || activeSheet == PlayerPanelSheet.BITRATE) {
                        PlayerGlassTokens.SeekFg
                    } else {
                        Color.White
                    },
                    fontSize = if (isTabletUi) 14.sp else 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        if (showShaderAndSkip) {
            MpvControlButton(
                onClick = {
                    onInteraction()
                    onOpenSheet(PlayerPanelSheet.SHADER)
                },
                size = btnSize,
                active = activeSheet == PlayerPanelSheet.SHADER,
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = "超分",
                    tint = if (shaderPreset != ShaderPreset.OFF) PlayerGlassTokens.SeekFg else Color.White,
                    modifier = Modifier.size(if (isTabletUi) 27.dp else 21.dp),
                )
            }
            MpvControlButton(
                onClick = {
                    onInteraction()
                    onOpenSheet(PlayerPanelSheet.SKIP)
                },
                size = btnSize,
                active = activeSheet == PlayerPanelSheet.SKIP,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FastForward,
                    contentDescription = "跳过片头片尾",
                    tint = if (skipActive) PlayerGlassTokens.SeekFg else Color.White,
                    modifier = Modifier.size(if (isTabletUi) 28.dp else 22.dp),
                )
            }
        }
        if (hasEpisodes) {
            MpvControlButton(
                onClick = {
                    onInteraction()
                    onOpenSheet(PlayerPanelSheet.EPISODES)
                },
                size = btnSize,
                active = activeSheet == PlayerPanelSheet.EPISODES,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                    contentDescription = "选集",
                    tint = Color.White,
                    modifier = Modifier.size(if (isTabletUi) 29.dp else 23.dp),
                )
            }
        }
    }
}

@Composable
private fun MpvSeekBar(
    style: PlayerSeekBarStyle,
    fraction: Float,
    isPlaying: Boolean,
    isDragging: Boolean,
    isTabletUi: Boolean = false,
    introRange: ClosedFloatingPointRange<Float>? = null,
    outroRange: ClosedFloatingPointRange<Float>? = null,
    onDragStart: (Float) -> Unit,
    onDragChange: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnDragChange by rememberUpdatedState(onDragChange)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)

    Box(
        modifier = modifier
            .height(if (isTabletUi) 40.dp else 36.dp)
            .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                // 统一单手势处理器：按下即实时预览并独占消费，松手提交，彻底避免穿透或双 pointerInput 冲突
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    var currentFrac = (down.position.x / trackWidthPx).coerceIn(0f, 1f)
                    latestOnDragStart(currentFrac)
                    try {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            ch.consume()
                            currentFrac = (ch.position.x / trackWidthPx).coerceIn(0f, 1f)
                            if (!ch.pressed) {
                                break
                            }
                            latestOnDragChange(currentFrac)
                        }
                    } finally {
                        latestOnDragEnd(currentFrac)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        StyledSeekBarCanvas(
            style = style,
            fraction = fraction,
            isPlaying = isPlaying,
            isDragging = isDragging,
            height = if (isTabletUi) 28.dp else 24.dp,
            introRange = introRange,
            outroRange = outroRange,
        )
    }
}

/**
 * 隔离高频播放进度订阅的独立进度条行：
 * 仅此子组件收集 `positionFlow`（且仅控制栏可见时挂载），下方三组操作按钮与整棵播放器树全程 0 进度重组。
 */
@Composable
private fun PlayerSeekTimeRow(
    positionFlow: StateFlow<Double>,
    durationSec: Double,
    isPlaying: Boolean,
    seekBarStyle: PlayerSeekBarStyle,
    isTabletUi: Boolean,
    introRange: ClosedFloatingPointRange<Float>?,
    outroRange: ClosedFloatingPointRange<Float>?,
    onSeek: (Double) -> Unit,
    onInteraction: () -> Unit,
) {
    val positionSec by positionFlow.collectAsState()
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val progress = if (durationSec > 0.1) {
        (positionSec / durationSec).toFloat().coerceIn(0f, 1f)
    } else {
        0f
    }
    val displayFraction = if (dragging) dragFraction else progress
    val displayPosSec = if (dragging && durationSec > 0.1) dragFraction * durationSec else positionSec
    val timeTextSize = if (isTabletUi) 14.5.sp else 12.sp

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isTabletUi) 16.dp else 12.dp),
    ) {
        Text(
            text = formatPlayerTime(displayPosSec),
            color = Color.White,
            fontSize = timeTextSize,
            fontWeight = FontWeight.Medium,
        )
        MpvSeekBar(
            style = seekBarStyle,
            fraction = displayFraction,
            isPlaying = isPlaying,
            isDragging = dragging,
            isTabletUi = isTabletUi,
            introRange = introRange,
            outroRange = outroRange,
            onDragStart = { frac ->
                dragging = true
                dragFraction = frac
                onInteraction()
            },
            onDragChange = { frac ->
                dragFraction = frac
                onInteraction()
            },
            onDragEnd = { frac ->
                dragging = false
                if (durationSec > 0.1) {
                    onSeek(frac * durationSec)
                }
                onInteraction()
            },
            modifier = Modifier.weight(1f),
        )
        Text(
            text = formatPlayerTime(durationSec),
            color = PlayerGlassTokens.MutedText,
            fontSize = timeTextSize,
            fontWeight = FontWeight.Medium,
        )
    }
}
