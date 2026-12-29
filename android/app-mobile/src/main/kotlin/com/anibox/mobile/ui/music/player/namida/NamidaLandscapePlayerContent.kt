package com.anibox.mobile.ui.music.player.namida

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicPlayMode
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.music.playback.MusicPlaybackState
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.MusicMarqueeText
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.NamidaVisualizerStyle
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.launch

/**
 * Namida 横屏 / 平板 / 车机专属左右双栏全屏播放器布局：
 * - 左栏（42%）：居中带外圈音频动效的大封面（左右滑切歌）+ 无限滚动歌名/歌手跑马灯 + 收藏/歌单 + 音频规格胶囊；
 * - 右栏（58%）：上半区常驻纯净居中同步歌词流（点击行即跳转，右下角一键全屏大歌词），下半区完整波形进度条 + 车机大热区播控行 + 循环/均衡/歌词/队列 4 键；
 * - 极矮车机屏（`heightDp < 460`）自动微缩上下留白与封面上限，彻底杜绝按钮被挤出屏幕。
 */
@Composable
internal fun NamidaLandscapePlayerContent(
    track: MusicTrack,
    isFavorited: Boolean,
    state: MusicPlaybackState,
    positionMs: Long,
    activeLyricIndex: Int,
    displayRemainingTime: Boolean,
    visualizerStyle: NamidaVisualizerStyle,
    colors: NamidaColorScheme,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCollapse: () -> Unit,
    onOpenFullLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSoundControl: () -> Unit,
    onOpenTrackMenu: () -> Unit,
    onOpenAddToPlaylist: () -> Unit,
    onToggleRemainingTime: () -> Unit,
) {
    val layout = LocalAniBoxLayout.current
    val compactH = layout.heightDp < 460
    val scope = rememberCoroutineScope()
    val dragX = remember { Animatable(0f) }
    var accumDrag by remember { mutableFloatStateOf(0f) }
    var thumbBreathScale by remember { mutableFloatStateOf(1f) }
    val safeDur = state.durationMs.takeIf { it > 0L } ?: track.durationMs
    val coverUrlForUi = if (track.source == MusicTrackSource.ONLINE_SERVER) {
        track.coverUrl.ifBlank { track.coverId }
    } else {
        track.coverId.ifBlank { track.coverUrl }
    }
    val audioBadgeText = remember(track) {
        if (track.source == MusicTrackSource.ONLINE_SERVER) {
            val plat = when (track.onlineSourcePlatform.trim().lowercase()) {
                "netease", "wy" -> "网易云"
                "tencent", "qq", "tx" -> "QQ音乐"
                "kugou", "kg" -> "酷狗"
                "kuwo", "kw" -> "酷我"
                "migu", "mg" -> "咪咕"
                else -> "在线"
            }
            "音频  $plat"
        } else {
            val spec = track.audioSpec.qualityBadge()
            if (spec.isNotBlank()) "音频  $spec" else "音频"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(horizontal = if (compactH) 14.dp else 22.dp, vertical = if (compactH) 4.dp else 10.dp),
    ) {
        // 顶栏（极简紧凑，不侵占车机/横屏纵向空间）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compactH) 40.dp else 48.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .yumaClickable(pressedScale = 0.90f, onClick = onCollapse)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "收起播放器",
                    tint = colors.onSecondaryContainer.copy(alpha = 0.88f),
                    modifier = Modifier.size(26.dp),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = "${(state.currentIndex + 1).coerceAtLeast(1)}/${state.queue.size.coerceAtLeast(1)}",
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp,
                    color = colors.onSecondaryContainer.copy(alpha = 0.68f),
                    maxLines = 1,
                )
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    MusicMarqueeText(
                        text = track.album.ifBlank { state.queueSourceTitle.ifBlank { "正在播放" } },
                        color = colors.onSecondaryContainer.copy(alpha = 0.92f),
                        fontSize = 14.5.sp,
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        resetKey = track.guid,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .yumaClickable(pressedScale = 0.95f, onClick = onOpenTrackMenu)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.secondaryContainer.copy(alpha = if (colors.isDark) 0.55f else 0.72f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Headphones,
                        contentDescription = "音频规格",
                        tint = colors.onSecondaryContainer,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = audioBadgeText,
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp,
                        color = colors.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .yumaClickable(pressedScale = 0.90f, onClick = onOpenTrackMenu)
                        .clip(CircleShape)
                        .background(colors.onSecondaryContainer.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "更多选项",
                        tint = colors.onSecondaryContainer.copy(alpha = 0.88f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // 左右双栏主舞台
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(top = if (compactH) 2.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compactH) 16.dp else 28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左栏：封面 + 音频动效 + 跑马灯歌名/歌手 + 收藏操作
            Column(
                modifier = Modifier
                    .weight(0.43f)
                    .fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val coverRadius = 16.dp
                val coverShape = RoundedCornerShape(coverRadius)
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    val margin = if (compactH) 28.dp else 44.dp
                    val coverSide = minOf(
                        (maxWidth - margin).coerceAtLeast(132.dp),
                        (maxHeight - if (compactH) 18.dp else 32.dp).coerceAtLeast(132.dp),
                    ).coerceAtMost(if (compactH) 216.dp else 308.dp)

                    if (visualizerStyle != NamidaVisualizerStyle.OFF) {
                        NamidaArtworkVisualizer(
                            trackKey = track.guid,
                            isPlaying = state.isPlaying,
                            style = visualizerStyle,
                            colors = colors,
                            coverSize = coverSide,
                            artworkRadius = coverRadius,
                            onBreathScale = { thumbBreathScale = it },
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    translationX = dragX.value
                                    clip = false
                                },
                        )
                    }

                    val activeBreathScale = if (state.isPlaying) thumbBreathScale else 1f
                    val softShadowTint = if (colors.isDark) Color.Black else colors.shadow
                    Box(
                        modifier = Modifier
                            .size(coverSide)
                            .graphicsLayer {
                                translationX = dragX.value
                                scaleX = activeBreathScale
                                scaleY = activeBreathScale
                                clip = false
                            }
                            .drawBehind {
                                val r = coverRadius.toPx()
                                val layers = listOf(
                                    Triple(14.dp.toPx(), 10.dp.toPx(), 0.08f),
                                    Triple(8.dp.toPx(), 6.dp.toPx(), 0.11f),
                                    Triple(3.dp.toPx(), 3.dp.toPx(), 0.12f),
                                )
                                for ((spread, dy, a) in layers) {
                                    drawRoundRect(
                                        color = softShadowTint.copy(alpha = a),
                                        topLeft = Offset(-spread * 0.45f, dy - spread * 0.35f),
                                        size = Size(size.width + spread * 0.9f, size.height + spread * 0.85f),
                                        cornerRadius = CornerRadius(r + spread * 0.45f, r + spread * 0.45f),
                                    )
                                }
                            }
                            .pointerInput(track.guid) {
                                detectHorizontalDragGestures(
                                    onDragStart = { accumDrag = 0f },
                                    onHorizontalDrag = { change, delta ->
                                        change.consume()
                                        accumDrag += delta
                                        scope.launch {
                                            dragX.snapTo((accumDrag * 0.35f).coerceIn(-120f, 120f))
                                        }
                                    },
                                    onDragEnd = {
                                        if (accumDrag < -110f) engine.skipNext()
                                        else if (accumDrag > 110f) engine.skipPrevious()
                                        accumDrag = 0f
                                        scope.launch {
                                            dragX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow))
                                        }
                                    },
                                    onDragCancel = {
                                        accumDrag = 0f
                                        scope.launch { dragX.animateTo(0f, tween(200)) }
                                    },
                                )
                            }
                            .pointerInput(track.guid) {
                                detectTapGestures(onTap = { onOpenFullLyrics() })
                            },
                    ) {
                        YumaCoverImage(
                            repository = repository,
                            coverIdOrUrl = coverUrlForUi,
                            sizePx = 900,
                            shape = coverShape,
                            bleedCropScale = 1.035f,
                            accentFallback = colors.accent.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (state.isBuffering) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(10.dp)
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.42f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(color = colors.primary, strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(if (compactH) 6.dp else 12.dp))

                // 歌名 + 歌手无限跑马灯 + 收藏/加歌单
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onOpenTrackMenu)
                            .padding(end = 6.dp),
                    ) {
                        MusicMarqueeText(
                            text = track.displayTitle,
                            color = colors.textLarge,
                            fontSize = if (compactH) 18.sp else 20.sp,
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.SemiBold,
                            resetKey = track.guid,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        MusicMarqueeText(
                            text = track.displayArtist,
                            color = colors.textMedium,
                            fontSize = if (compactH) 13.5.sp else 14.5.sp,
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.Medium,
                            resetKey = track.guid,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .yumaClickable(pressedScale = 0.86f, onClick = onOpenAddToPlaylist)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlaylistAdd,
                            contentDescription = "收藏到歌单",
                            tint = colors.onSecondaryContainer.copy(alpha = 0.82f),
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    val heartColor by animateColorAsState(
                        targetValue = if (isFavorited) Color(0xFFE5486D) else colors.secondary.copy(alpha = 0.72f),
                        animationSpec = tween(260),
                        label = "namidaLandHeart",
                    )
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .yumaClickable(pressedScale = 0.85f) {
                                engine.toggleFavoriteCurrent { res ->
                                    res.onSuccess { fav ->
                                        AniBoxToast.show(if (fav) "已加入「我喜欢的」" else "已从「我喜欢的」移除")
                                    }.onFailure { err ->
                                        AniBoxToast.show(err.message ?: "收藏操作失败")
                                    }
                                }
                            }
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isFavorited) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "收藏",
                            tint = heartColor,
                            modifier = Modifier.size(27.dp),
                        )
                    }
                }
            }

            // 右栏：常驻同步歌词舞台 + 波形进度条 + 车机易点播控行 + 4 快捷操作键
            Column(
                modifier = Modifier
                    .weight(0.57f)
                    .fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    NamidaInCardLyricsOverlay(
                        state = state,
                        activeLyricIndex = activeLyricIndex,
                        colors = colors,
                        onSeekLine = { engine.seekTo(it) },
                        onReturnToCover = onOpenFullLyrics,
                        onExpandFullScreen = onOpenFullLyrics,
                        showReturnCoverButton = false,
                    )
                }

                if (!state.errorMessage.isNullOrBlank()) {
                    Text(
                        text = state.errorMessage,
                        fontFamily = NamidaLexendFont,
                        fontSize = 11.sp,
                        color = Color(0xFFE5484D),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }

                NamidaWaveformSeekBar(
                    trackKey = track.guid,
                    positionMs = positionMs,
                    durationMs = safeDur,
                    isPlaying = state.isPlaying,
                    colors = colors,
                    onSeek = { engine.seekTo(it) },
                )

                Spacer(modifier = Modifier.height(if (compactH) 4.dp else 8.dp))

                NamidaTransportRow(
                    positionMs = positionMs,
                    durationMs = safeDur,
                    isPlaying = state.isPlaying,
                    isBuffering = state.isBuffering,
                    displayRemainingTime = displayRemainingTime,
                    colors = colors,
                    onSeekBack10s = { engine.seekBy(-10_000L) },
                    onToggleRemainingTime = onToggleRemainingTime,
                    onPrevious = { engine.skipPrevious() },
                    onTogglePlayPause = { engine.togglePlayPause() },
                    onNext = { engine.skipNext() },
                )

                Spacer(modifier = Modifier.height(if (compactH) 2.dp else 8.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(if (compactH) 12.dp else 18.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val modeIcon = when (state.playMode) {
                        MusicPlayMode.SHUFFLE -> Icons.Rounded.Shuffle
                        MusicPlayMode.SINGLE_LOOP -> Icons.Rounded.RepeatOne
                        MusicPlayMode.LIST_LOOP -> Icons.Rounded.Repeat
                    }
                    val modeActive = state.playMode != MusicPlayMode.LIST_LOOP
                    NamidaBottomIconButton(
                        icon = modeIcon,
                        contentDescription = "循环模式",
                        tint = if (modeActive) colors.primary else colors.onSecondaryContainer.copy(alpha = 0.80f),
                        onClick = {
                            val next = engine.cyclePlayMode()
                            val msg = when (next) {
                                MusicPlayMode.LIST_LOOP -> "列表循环"
                                MusicPlayMode.SHUFFLE -> "随机播放"
                                MusicPlayMode.SINGLE_LOOP -> "单曲循环"
                            }
                            AniBoxToast.show(msg)
                        },
                    )
                    NamidaBottomIconButton(
                        icon = Icons.Rounded.GraphicEq,
                        contentDescription = "声音与均衡",
                        tint = if (state.eqEnabled || state.playbackSpeed != 1f || state.loudnessEnabled) colors.primary else colors.onSecondaryContainer.copy(alpha = 0.80f),
                        onClick = onOpenSoundControl,
                    )
                    NamidaBottomIconButton(
                        icon = Icons.Rounded.Description,
                        contentDescription = "全屏歌词",
                        tint = colors.primary,
                        onClick = onOpenFullLyrics,
                    )
                    NamidaBottomIconButton(
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = "播放队列",
                        tint = colors.onSecondaryContainer.copy(alpha = 0.80f),
                        onClick = onOpenQueue,
                    )
                }
            }
        }
    }
}
