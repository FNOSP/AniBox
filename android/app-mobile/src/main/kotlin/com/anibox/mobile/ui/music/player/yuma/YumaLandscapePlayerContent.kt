package com.anibox.mobile.ui.music.player.yuma

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.music.playback.MusicPlaybackState
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.MusicMarqueeText
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.theme.MusicPlayerUiSettings
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * YumaPlayer 横屏 / 平板 / 车机专属左右双栏全屏播放器布局：
 * - 左栏（43%）：32dp 专辑弥散光晕 + 播放弹簧缩放方形封面（支持左右滑切歌、双击红心收藏）+ 点阵歌名/歌手无限跑马灯 + 加歌单/红心；
 * - 右栏（57%）：上方常驻同步滚动歌词舞台（点按任意行跳转，点击全屏歌词钮进 3-Tier 景深全屏歌词），下方 Stardust/Pixel/Standard 进度条 + 玻璃胶囊主控组 + 快捷工具栏。
 */
@Composable
internal fun YumaLandscapePlayerContent(
    track: MusicTrack,
    isFavorited: Boolean,
    state: MusicPlaybackState,
    positionMs: Long,
    activeLyricIndex: Int,
    uiSettings: MusicPlayerUiSettings,
    vibrant: Color,
    darkMuted: Color,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCollapse: () -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenOptions: (YumaMenuScreen) -> Unit,
    onOpenAddToPlaylist: () -> Unit,
) {
    val layout = LocalAniBoxLayout.current
    val compactH = layout.heightDp < 460
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxTensionPx = with(density) { 60.dp.toPx() }
    val snapThresholdPx = with(density) { 80.dp.toPx() }
    val dragOffsetX = remember { Animatable(0f) }
    var accumDrag by remember { mutableFloatStateOf(0f) }

    val triggerFavorite: () -> Unit = {
        engine.toggleFavoriteCurrent { res ->
            res.onSuccess { fav ->
                AniBoxToast.show(if (fav) "已添加到我喜欢" else "已取消喜欢")
            }.onFailure { err ->
                AniBoxToast.show(err.message ?: "收藏操作失败")
            }
        }
    }

    val yumaCoverKey = if (track.source == MusicTrackSource.ONLINE_SERVER) {
        track.coverUrl.ifBlank { track.coverId }
    } else {
        track.coverId.ifBlank { track.coverUrl }
    }

    val playPauseScale by animateFloatAsState(
        targetValue = if (state.isPlaying) 1.0f else 0.88f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 350f),
        label = "yumaLandCoverScale",
    )
    val glowAlpha by animateFloatAsState(
        targetValue = if (uiSettings.yumaCoverGlow && state.isPlaying) 0.92f else if (uiSettings.yumaCoverGlow) 0.34f else 0f,
        animationSpec = tween(420),
        label = "yumaLandGlowAlpha",
    )
    val glowAnim = rememberInfiniteTransition(label = "yumaLandGlowPulse")
    val glowBreath by glowAnim.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Reverse),
        label = "yumaLandGlowBreath",
    )
    val glowOrbit by glowAnim.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(6800, easing = LinearEasing), RepeatMode.Restart),
        label = "yumaLandGlowOrbit",
    )

    val codecBadge = remember(track) {
        if (track.source == MusicTrackSource.ONLINE_SERVER) {
            val plat = when (track.onlineSourcePlatform.trim().lowercase()) {
                "netease", "wy" -> "网易云"
                "tencent", "qq", "tx" -> "QQ音乐"
                "kugou", "kg" -> "酷狗"
                "kuwo", "kw" -> "酷我"
                "migu", "mg" -> "咪咕"
                else -> "在线"
            }
            "在线 $plat"
        } else {
            track.audioSpec.qualityBadge()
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
        // 顶栏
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
                    contentDescription = "收起",
                    tint = Color.White.copy(alpha = 0.90f),
                    modifier = Modifier.size(26.dp),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                MusicMarqueeText(
                    text = state.queueSourceTitle.ifBlank { track.displayAlbum },
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 13.5.sp,
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    resetKey = track.guid,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                YumaSleepTimerBadge(
                    remainingSeconds = state.sleepTimerRemainingSeconds,
                    sleepAfterTrack = state.sleepAfterCurrentTrack,
                    accentColor = vibrant,
                    onClick = { onOpenOptions(YumaMenuScreen.SLEEP_TIMER) },
                )
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .yumaClickable(pressedScale = 0.90f) { onOpenOptions(YumaMenuScreen.SETTINGS) }
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多选项",
                        tint = Color.White.copy(alpha = 0.90f),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        // 左右双栏主舞台
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(top = if (compactH) 2.dp else 6.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compactH) 16.dp else 28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左栏：带 32dp 弥散光晕的大封面 + 点阵跑马灯歌名/歌手 + 收藏操作
            Column(
                modifier = Modifier
                    .weight(0.43f)
                    .fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val coverShape = RoundedCornerShape(22.dp)
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    val coverSide = minOf(
                        (maxWidth - if (compactH) 36.dp else 56.dp).coerceAtLeast(136.dp),
                        (maxHeight - if (compactH) 20.dp else 36.dp).coerceAtLeast(136.dp),
                    ).coerceAtMost(if (compactH) 216.dp else 310.dp)

                    Box(
                        modifier = Modifier
                            .size(coverSide)
                            .graphicsLayer {
                                translationX = dragOffsetX.value
                                scaleX = playPauseScale
                                scaleY = playPauseScale
                                clip = false
                            }
                            .pointerInput(track.guid) {
                                detectHorizontalDragGestures(
                                    onDragStart = { accumDrag = 0f },
                                    onHorizontalDrag = { change, delta ->
                                        change.consume()
                                        accumDrag += delta
                                        val frac = (abs(accumDrag) / (size.width * 1.5f)).coerceIn(0f, 1f)
                                        val tension = lerp(0f, maxTensionPx, frac)
                                        scope.launch {
                                            dragOffsetX.snapTo(if (accumDrag > 0f) tension else -tension)
                                        }
                                    },
                                    onDragEnd = {
                                        if (accumDrag < -snapThresholdPx) engine.skipNext()
                                        else if (accumDrag > snapThresholdPx) engine.skipPrevious()
                                        accumDrag = 0f
                                        scope.launch {
                                            dragOffsetX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow))
                                        }
                                    },
                                    onDragCancel = {
                                        accumDrag = 0f
                                        scope.launch {
                                            dragOffsetX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow))
                                        }
                                    },
                                )
                            }
                            .pointerInput(track.guid) {
                                detectTapGestures(onDoubleTap = { triggerFavorite() })
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (uiSettings.yumaCoverGlow && glowAlpha > 0.01f) {
                            YumaCoverGlowBackdrop(
                                repository = repository,
                                coverIdOrUrl = yumaCoverKey,
                                vibrant = vibrant,
                                darkMuted = darkMuted,
                                isPlaying = state.isPlaying,
                                glowAlpha = glowAlpha,
                                breath = glowBreath,
                                orbitDeg = glowOrbit,
                                coverSide = coverSide,
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .shadow(
                                    elevation = 16.dp,
                                    shape = coverShape,
                                    ambientColor = Color.Black.copy(alpha = 0.52f),
                                    spotColor = vibrant.copy(alpha = 0.35f),
                                ),
                        ) {
                            YumaCoverImage(
                                repository = repository,
                                coverIdOrUrl = yumaCoverKey,
                                sizePx = 900,
                                shape = coverShape,
                                accentFallback = vibrant.copy(alpha = 0.35f),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .border(1.dp, Color.White.copy(alpha = 0.14f), coverShape),
                            )
                            if (state.isBuffering) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(10.dp)
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.45f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(color = vibrant, strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(if (compactH) 6.dp else 12.dp))

                // 歌名/歌手点阵无限跑马灯 + 加歌单 + 红心
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                        MusicMarqueeText(
                            text = track.displayTitle,
                            color = Color.White,
                            fontSize = if (compactH) 19.sp else 21.sp,
                            fontFamily = YumaDotMatrixFont,
                            fontWeight = FontWeight.Bold,
                            resetKey = track.guid,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        MusicMarqueeText(
                            text = track.displayArtist,
                            color = Color(0xE6FFFFFF),
                            fontSize = if (compactH) 13.5.sp else 15.sp,
                            fontFamily = YumaPoppinsFont,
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
                            tint = Color.White.copy(alpha = 0.78f),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .yumaClickable(pressedScale = 0.85f, onClick = triggerFavorite)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isFavorited) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "收藏",
                            tint = if (isFavorited) Color(0xFFFF5C8A) else Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.size(27.dp),
                        )
                    }
                }
            }

            // 右栏：常驻同步歌词预览 + Yuma 进度条 + 玻璃胶囊主控组 + 底部快捷按钮
            Column(
                modifier = Modifier
                    .weight(0.57f)
                    .fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                YumaLandscapeInlineLyrics(
                    state = state,
                    activeLyricIndex = activeLyricIndex,
                    vibrant = vibrant,
                    onSeekLine = { engine.seekTo(it) },
                    onOpenFullLyrics = onOpenLyrics,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )

                if (!state.errorMessage.isNullOrBlank()) {
                    Text(
                        text = state.errorMessage,
                        fontFamily = YumaPoppinsFont,
                        fontSize = 11.sp,
                        color = Color(0xFFFF8A96),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }

                YumaFullSeekBar(
                    positionMs = positionMs,
                    durationMs = state.durationMs.takeIf { it > 0L } ?: track.durationMs,
                    accentColor = vibrant,
                    isPlaying = state.isPlaying,
                    sliderStyle = uiSettings.yumaSliderStyle,
                    showCodecBadge = uiSettings.yumaShowCodecBadge,
                    codecBadge = codecBadge,
                    sleepTimerRemainingSeconds = state.sleepTimerRemainingSeconds,
                    sleepAfterCurrentTrack = state.sleepAfterCurrentTrack,
                    showSleepBadgeInline = false,
                    onSeek = { engine.seekTo(it) },
                    onBadgeClick = { onOpenOptions(YumaMenuScreen.DETAILS) },
                    onSleepBadgeClick = { onOpenOptions(YumaMenuScreen.SLEEP_TIMER) },
                )

                Spacer(modifier = Modifier.height(if (compactH) 4.dp else 8.dp))

                YumaTransportControlsCapsule(
                    state = state,
                    vibrant = vibrant,
                    engine = engine,
                )

                Spacer(modifier = Modifier.height(if (compactH) 2.dp else 6.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .yumaClickable(pressedScale = 0.85f, onClick = onOpenLyrics)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lyrics,
                            contentDescription = "全屏歌词",
                            tint = Color.White.copy(alpha = 0.86f),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .yumaClickable(pressedScale = 0.85f, onClick = onOpenQueue)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = "播放队列",
                            tint = Color.White.copy(alpha = 0.86f),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun YumaLandscapeInlineLyrics(
    state: MusicPlaybackState,
    activeLyricIndex: Int,
    vibrant: Color,
    onSeekLine: (Long) -> Unit,
    onOpenFullLyrics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    BoxWithConstraints(
        modifier = modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.18f to Color.Black,
                        0.82f to Color.Black,
                        1.0f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val centerPad = (maxHeight * 0.40f).coerceAtLeast(36.dp)
        LaunchedEffect(activeLyricIndex, state.lyrics.lines.size) {
            if (activeLyricIndex >= 0 && state.lyrics.lines.isNotEmpty()) {
                listState.animateScrollToItem(
                    index = activeLyricIndex.coerceIn(0, state.lyrics.lines.lastIndex),
                    scrollOffset = 0,
                )
            }
        }

        when {
            state.lyricsLoading -> {
                CircularProgressIndicator(
                    color = vibrant,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(22.dp),
                )
            }
            state.lyrics.synced && state.lyrics.lines.isNotEmpty() -> {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = centerPad),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(state.lyrics.lines, key = { i, l -> "ylrc_${i}_${l.timeMs}" }) { idx, line ->
                        val isSelected = idx == activeLyricIndex
                        val dist = if (activeLyricIndex >= 0) abs(idx - activeLyricIndex) else idx + 1
                        val targetColor = when {
                            isSelected -> Color.White
                            dist == 1 -> Color.White.copy(alpha = 0.50f)
                            dist == 2 -> Color.White.copy(alpha = 0.34f)
                            else -> Color.White.copy(alpha = 0.20f)
                        }
                        val animColor by animateColorAsState(targetColor, tween(220), label = "ylrcColor")
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    if (isSelected) onOpenFullLyrics() else onSeekLine(line.timeMs)
                                }
                                .padding(vertical = 4.dp),
                        ) {
                            Text(
                                text = line.text,
                                fontFamily = YumaPoppinsFont,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                fontSize = if (isSelected) 18.sp else 14.5.sp,
                                lineHeight = if (isSelected) 25.sp else 20.sp,
                                color = animColor,
                                textAlign = TextAlign.Center,
                            )
                            if (line.translation.isNotBlank()) {
                                Text(
                                    text = line.translation,
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = if (isSelected) 13.5.sp else 12.sp,
                                    color = animColor.copy(alpha = 0.78f),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }
            else -> {
                Text(
                    text = state.lyrics.plainText.ifBlank { "暂无同步歌词，点击查看详情" },
                    fontFamily = YumaPoppinsFont,
                    fontSize = 14.sp,
                    color = Color.White.copy(alpha = 0.56f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onOpenFullLyrics,
                        )
                        .padding(horizontal = 18.dp),
                )
            }
        }
    }
}
