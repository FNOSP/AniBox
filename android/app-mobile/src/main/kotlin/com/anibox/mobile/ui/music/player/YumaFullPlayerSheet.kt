package com.anibox.mobile.ui.music.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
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
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.YumaPlayingWaveIndicator
import com.anibox.mobile.ui.music.components.YumaStardustSeekBar
import com.anibox.mobile.ui.music.components.formatMusicDuration
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaLyricsFont
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.buildYumaPlayerGradientBrush
import com.anibox.mobile.ui.music.theme.yumaClickable

private enum class FullPlayerPane { COVER, LYRICS, QUEUE }

/**
 * YumaPlayer 全屏音乐播放详情页（1:1 复刻 `fullplayer.png` + `lyrics_screen.png` + `queue.png`）：
 * - 封面动态四段渐变深邃背景（`PlayerGradientBackdrop.kt`）
 * - 主封面卡（24dp 圆角 + 柔和阴影 + 左右滑动切歌）+ 封面下方内联歌词条
 * - 22sp 点阵歌曲名 + 歌手名 + 48dp 红心收藏
 * - 48 颗星尘漂浮粒子进度条（`PlayerProgressSlider.kt`）
 * - 标志性 88dp 玻璃胶囊播放控制组（72dp 主色实心圆大按钮 + 上/下一首 + 外侧随机/循环）
 * - 底部三件套：歌词 / Cover 药丸 / 播放队列，无缝切换至全屏沉浸歌词页与沉浸队列页
 */
@Composable
fun YumaFullPlayerSheet(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by engine.state.collectAsState()
    val positionMs by engine.positionMs.collectAsState()
    var activePane by remember { mutableStateOf(FullPlayerPane.COVER) }

    BackHandler {
        if (activePane != FullPlayerPane.COVER) {
            activePane = FullPlayerPane.COVER
        } else {
            onCollapse()
        }
    }

    val track = state.currentTrack
    if (track == null) {
        LaunchedEffect(Unit) { onCollapse() }
        return
    }

    val vibrant by animateColorAsState(
        targetValue = state.palette.vibrantColor,
        animationSpec = tween(500),
        label = "yumaPlayerVibrant",
    )
    val darkMuted by animateColorAsState(
        targetValue = state.palette.darkMutedColor,
        animationSpec = tween(500),
        label = "yumaPlayerDarkBg",
    )

    val activeLyricIndex by remember(state.lyrics, positionMs) {
        derivedStateOf {
            val lines = state.lyrics.lines
            if (lines.isEmpty()) -1
            else lines.indexOfLast { it.timeMs <= positionMs + 180L }.coerceAtLeast(0)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(buildYumaPlayerGradientBrush(darkMuted, size.height))
            },
    ) {
        AnimatedContent(
            targetState = activePane,
            transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(180)) },
            label = "yumaPlayerPaneSwitch",
        ) { pane ->
            when (pane) {
                FullPlayerPane.COVER -> YumaPlayerCoverPane(
                    track = track,
                    state = state,
                    positionMs = positionMs,
                    vibrant = vibrant,
                    activeLyricIndex = activeLyricIndex,
                    repository = repository,
                    engine = engine,
                    onCollapse = onCollapse,
                    onOpenLyrics = { activePane = FullPlayerPane.LYRICS },
                    onOpenQueue = { activePane = FullPlayerPane.QUEUE },
                )

                FullPlayerPane.LYRICS -> YumaPlayerLyricsPane(
                    track = track,
                    state = state,
                    positionMs = positionMs,
                    activeLyricIndex = activeLyricIndex,
                    darkMuted = darkMuted,
                    vibrant = vibrant,
                    repository = repository,
                    engine = engine,
                    onCloseLyrics = { activePane = FullPlayerPane.COVER },
                )

                FullPlayerPane.QUEUE -> YumaPlayerQueuePane(
                    track = track,
                    state = state,
                    positionMs = positionMs,
                    vibrant = vibrant,
                    repository = repository,
                    engine = engine,
                    onCloseQueue = { activePane = FullPlayerPane.COVER },
                )
            }
        }
    }
}

@Composable
private fun YumaPlayerCoverPane(
    track: MusicTrack,
    state: MusicPlaybackState,
    positionMs: Long,
    vibrant: Color,
    activeLyricIndex: Int,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCollapse: () -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
) {
    var dragAccum by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 顶栏（对齐 fullplayer.png：左收起箭头 + 居中 Now Playing / 歌名来源）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .yumaClickable(pressedScale = 0.88f, onClick = onCollapse)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "收起",
                    tint = Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.size(28.dp),
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "Now Playing",
                    fontFamily = YumaPoppinsFont,
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.65f),
                )
                Text(
                    text = state.queueSourceTitle.ifBlank { track.displayAlbum },
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.size(44.dp))
        }

        Spacer(modifier = Modifier.weight(0.55f))

        // 24dp 圆角大封面卡（对齐 PlayerCoverCard.kt + fullplayer.png，支持左右滑切歌）
        val coverShape = RoundedCornerShape(24.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 380.dp)
                .aspectRatio(1f)
                .shadow(
                    elevation = 16.dp,
                    shape = coverShape,
                    ambientColor = Color.Black.copy(alpha = 0.55f),
                    spotColor = vibrant.copy(alpha = 0.35f),
                )
                .pointerInput(track.guid) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragAccum = 0f },
                        onHorizontalDrag = { _, delta -> dragAccum += delta },
                        onDragEnd = {
                            if (dragAccum < -90f) engine.skipNext()
                            else if (dragAccum > 90f) engine.skipPrevious()
                            dragAccum = 0f
                        },
                    )
                },
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = track.coverId.ifBlank { track.coverUrl },
                sizePx = 900,
                shape = coverShape,
                accentFallback = vibrant.copy(alpha = 0.4f),
                modifier = Modifier
                    .fillMaxSize()
                    .border(1.dp, Color.White.copy(alpha = 0.14f), coverShape),
            )
            if (state.isBuffering) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(14.dp)
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = vibrant, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                }
            }
        }

        Spacer(modifier = Modifier.weight(0.55f))

        // 内联单行歌词条（对齐 fullplayer.png 封面下方一行实时歌词，点击进入全屏歌词）
        val inlineLyricText = remember(state.lyrics, activeLyricIndex) {
            state.lyrics.lines.getOrNull(activeLyricIndex)?.text
                ?: state.lyrics.plainText.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        }
        if (inlineLyricText.isNotBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .yumaClickable(pressedScale = 0.98f, onClick = onOpenLyrics),
            ) {
                Text(
                    text = inlineLyricText,
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 元信息行（对齐 PlayerMetadata.kt：22sp 点阵粗体歌名 + 16sp 歌手 + 48dp 红心）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.displayTitle,
                    fontFamily = YumaDotMatrixFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = track.displayArtist,
                    fontFamily = YumaPoppinsFont,
                    fontSize = 15.sp,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .yumaClickable(pressedScale = 0.85f) {
                        engine.toggleFavoriteCurrent { res ->
                            res.onSuccess { fav ->
                                AniBoxToast.show(if (fav) "已添加到我喜欢" else "已取消喜欢")
                            }.onFailure { err ->
                                AniBoxToast.show(err.message ?: "收藏操作失败")
                            }
                        }
                    }
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "收藏",
                    tint = if (track.isFavorite) vibrant else Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        if (!state.errorMessage.isNullOrBlank()) {
            Text(
                text = state.errorMessage,
                fontSize = 11.sp,
                color = Color(0xFFFF8A96),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 星尘粒子进度条（对齐 PlayerProgressSlider.kt）
        val badge = remember(track) {
            if (track.source == MusicTrackSource.ONLINE_SERVER) {
                "ONLINE ${track.onlineSourcePlatform.uppercase().ifBlank { "WEB" }}"
            } else {
                track.audioSpec.qualityBadge()
            }
        }
        YumaStardustSeekBar(
            positionMs = positionMs,
            durationMs = state.durationMs.takeIf { it > 0L } ?: track.durationMs,
            accentColor = vibrant,
            isPlaying = state.isPlaying,
            codecBadge = badge,
            onSeek = { engine.seekTo(it) },
        )

        Spacer(modifier = Modifier.height(14.dp))

        // 标志性 88dp 玻璃胶囊播放控制组（1:1 对齐 PlayerTransportControls.kt）
        YumaTransportControlsCapsule(
            state = state,
            vibrant = vibrant,
            engine = engine,
        )

        Spacer(modifier = Modifier.height(18.dp))

        // 底部三件套（对齐 PlayerBottomBar.kt：歌词 / Cover 药丸 / 播放队列）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .yumaClickable(pressedScale = 0.85f, onClick = onOpenLyrics)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lyrics,
                    contentDescription = "歌词",
                    tint = Color.White.copy(alpha = 0.78f),
                    modifier = Modifier.size(26.dp),
                )
            }

            Box(
                modifier = Modifier
                    .height(32.dp)
                    .yumaClickable(pressedScale = 0.94f, onClick = onOpenLyrics)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.24f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Cover",
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.85f),
                )
            }

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .yumaClickable(pressedScale = 0.85f, onClick = onOpenQueue)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = "播放队列",
                    tint = Color.White.copy(alpha = 0.78f),
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

/**
 * 1:1 复刻 YumaPlayer `PlayerTransportControls.kt`（见 `fullplayer.png` 与 `queue.png`）。
 */
@Composable
private fun YumaTransportControlsCapsule(
    state: MusicPlaybackState,
    vibrant: Color,
    engine: MusicPlaybackEngine,
) {
    val isShuffle = state.playMode == MusicPlayMode.SHUFFLE
    val isRepeatOne = state.playMode == MusicPlayMode.SINGLE_LOOP

    Row(
        modifier = Modifier
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(YumaDimens.OuterButtonSize)
                .yumaClickable(pressedScale = 0.90f) { engine.toggleShuffle() }
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Shuffle,
                contentDescription = "随机播放",
                tint = if (isShuffle) vibrant else Color.White.copy(alpha = 0.50f),
                modifier = Modifier.size(YumaDimens.OuterIconSize),
            )
        }

        Spacer(modifier = Modifier.width(YumaDimens.CapsuleMarginHoriz))

        Row(
            modifier = Modifier
                .weight(1f)
                .height(YumaDimens.CapsuleHeight)
                .clip(CircleShape)
                .background(vibrant.copy(alpha = 0.12f))
                .border(
                    BorderStroke(
                        YumaDimens.CapsuleBorderWidth,
                        Brush.verticalGradient(
                            listOf(
                                vibrant.copy(alpha = 0.18f),
                                vibrant.copy(alpha = 0.08f),
                            ),
                        ),
                    ),
                    CircleShape,
                )
                .padding(horizontal = YumaDimens.CapsulePadHorizontal),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(YumaDimens.SkipButtonSize)
                    .yumaClickable(pressedScale = 0.88f) { engine.skipPrevious() }
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "上一首",
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(YumaDimens.CenterButtonSize)
                    .yumaClickable(pressedScale = 0.92f) { engine.togglePlayPause() }
                    .clip(CircleShape)
                    .background(vibrant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (state.isPlaying) "暂停" else "播放",
                    tint = Color(0xFF121212),
                    modifier = Modifier.size(38.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(YumaDimens.SkipButtonSize)
                    .yumaClickable(pressedScale = 0.88f) { engine.skipNext() }
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "下一首",
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
            }
        }

        Spacer(modifier = Modifier.width(YumaDimens.CapsuleMarginHoriz))

        Box(
            modifier = Modifier
                .size(YumaDimens.OuterButtonSize)
                .yumaClickable(pressedScale = 0.90f) { engine.toggleRepeat() }
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isRepeatOne) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                contentDescription = "循环模式",
                tint = if (isRepeatOne) vibrant else Color.White.copy(alpha = 0.50f),
                modifier = Modifier.size(YumaDimens.OuterIconSize),
            )
        }
    }
}

/**
 * 1:1 复刻 YumaPlayer `lyrics_screen.png` + `LyricsHeader.kt` + `OverlayCapsuleShell.kt`：
 * - 顶部 64dp 高 24dp 圆角悬浮胶囊，内嵌 40dp 缓慢旋转圆形封面 + 歌名/歌手 + 收起键；
 * - 主体大号 `sfprodisplaybold` 同步歌词（当前行纯白大字 + 翻译行 + 点击任意行精准 seek）。
 */
@Composable
private fun YumaPlayerLyricsPane(
    track: MusicTrack,
    state: MusicPlaybackState,
    positionMs: Long,
    activeLyricIndex: Int,
    darkMuted: Color,
    vibrant: Color,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCloseLyrics: () -> Unit,
) {
    val listState = rememberLazyListState()
    val rotation = remember { Animatable(0f) }

    LaunchedEffect(state.isPlaying) {
        if (state.isPlaying) {
            while (true) {
                rotation.animateTo(rotation.value + 360f, tween(15_000, easing = LinearEasing))
            }
        }
    }

    LaunchedEffect(activeLyricIndex) {
        if (activeLyricIndex >= 0 && state.lyrics.lines.isNotEmpty()) {
            listState.animateScrollToItem((activeLyricIndex - 2).coerceAtLeast(0))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 顶部 OverlayCapsuleShell（对齐 LyricsHeader.kt）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = YumaDimens.LyricsCapsuleHorizontalPadding, vertical = 10.dp)
                .height(YumaDimens.LyricsCapsuleHeight)
                .clip(RoundedCornerShape(YumaDimens.LyricsCapsuleRadius))
                .background(darkMuted.copy(alpha = 0.92f))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(YumaDimens.LyricsCapsuleRadius))
                .padding(horizontal = 12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .yumaClickable(pressedScale = 0.90f, onClick = onCloseLyrics)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.KeyboardArrowDown, "返回封面", tint = Color.White, modifier = Modifier.size(24.dp))
            }
            Spacer(modifier = Modifier.width(8.dp))
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = track.coverId.ifBlank { track.coverUrl },
                sizePx = 180,
                shape = CircleShape,
                modifier = Modifier
                    .size(40.dp)
                    .graphicsLayer { rotationZ = rotation.value },
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.displayTitle,
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.displayArtist,
                    fontFamily = YumaPoppinsFont,
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .yumaClickable { engine.togglePlayPause() }
                    .clip(CircleShape)
                    .background(vibrant.copy(alpha = 0.24f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = "播放暂停",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // 同步歌词主体
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.lyricsLoading -> {
                    CircularProgressIndicator(
                        color = vibrant,
                        strokeWidth = 2.dp,
                        modifier = Modifier.align(Alignment.Center).size(26.dp),
                    )
                }
                state.lyrics.synced && state.lyrics.lines.isNotEmpty() -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 72.dp),
                        verticalArrangement = Arrangement.spacedBy(22.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(state.lyrics.lines, key = { i, l -> "lrc_${i}_${l.timeMs}" }) { idx, line ->
                            val isCurrent = idx == activeLyricIndex
                            val alpha by animateFloatAsState(
                                targetValue = if (isCurrent) 1f else 0.34f,
                                animationSpec = tween(240),
                                label = "lrcAlpha",
                            )
                            val scale by animateFloatAsState(
                                targetValue = if (isCurrent) 1.0f else 0.94f,
                                animationSpec = tween(240),
                                label = "lrcScale",
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        this.alpha = alpha
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                    .yumaClickable(pressedScale = 0.97f) { engine.seekTo(line.timeMs) },
                            ) {
                                Text(
                                    text = line.text,
                                    fontFamily = YumaLyricsFont,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = if (isCurrent) 27.sp else 23.sp,
                                    lineHeight = if (isCurrent) 34.sp else 30.sp,
                                    color = Color.White,
                                )
                                if (line.translation.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(5.dp))
                                    Text(
                                        text = line.translation,
                                        fontFamily = YumaPoppinsFont,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 16.sp,
                                        lineHeight = 22.sp,
                                        color = Color.White.copy(alpha = 0.80f),
                                    )
                                }
                            }
                        }
                    }
                }
                state.lyrics.plainText.isNotBlank() -> {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 28.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item {
                            Text(
                                text = state.lyrics.plainText,
                                fontFamily = YumaLyricsFont,
                                fontSize = 19.sp,
                                lineHeight = 30.sp,
                                color = Color.White.copy(alpha = 0.84f),
                            )
                        }
                    }
                }
                else -> {
                    Text(
                        text = "暂无歌词",
                        fontFamily = YumaDotMatrixFont,
                        fontSize = 20.sp,
                        color = Color.White.copy(alpha = 0.55f),
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }
    }
}

/**
 * 1:1 复刻 YumaPlayer `queue.png`：上方紧凑封面+进度+胶囊控制，下方沉浸播放队列。
 */
@Composable
private fun YumaPlayerQueuePane(
    track: MusicTrack,
    state: MusicPlaybackState,
    positionMs: Long,
    vibrant: Color,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCloseQueue: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 顶栏 + 紧凑元信息
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .yumaClickable(onClick = onCloseQueue)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.KeyboardArrowDown, "收起队列", tint = Color.White, modifier = Modifier.size(26.dp))
            }
            Spacer(modifier = Modifier.width(8.dp))
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = track.coverId.ifBlank { track.coverUrl },
                sizePx = 180,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.size(44.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    fontFamily = YumaDotMatrixFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${track.displayArtist}  队列 ${state.queue.size} 首",
                    fontFamily = YumaPoppinsFont,
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        YumaStardustSeekBar(
            positionMs = positionMs,
            durationMs = state.durationMs.takeIf { it > 0L } ?: track.durationMs,
            accentColor = vibrant,
            isPlaying = state.isPlaying,
            codecBadge = "",
            onSeek = { engine.seekTo(it) },
        )

        Spacer(modifier = Modifier.height(10.dp))

        YumaTransportControlsCapsule(
            state = state,
            vibrant = vibrant,
            engine = engine,
        )

        Spacer(modifier = Modifier.height(14.dp))

        // 队列列表（对齐 queue.png 下半部玻璃卡片行）
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            itemsIndexed(state.queue, key = { i, t -> "q_${i}_${t.guid}" }) { idx, item ->
                val isCurrent = idx == state.currentIndex
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .yumaClickable(pressedScale = 0.97f) { engine.jumpToQueueIndex(idx) }
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isCurrent) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        YumaCoverImage(
                            repository = repository,
                            coverIdOrUrl = item.coverId.ifBlank { item.coverUrl },
                            sizePx = 180,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (isCurrent) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.Black.copy(alpha = 0.50f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                YumaPlayingWaveIndicator(isPlaying = state.isPlaying, color = Color.White)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            fontFamily = YumaPoppinsFont,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 14.sp,
                            color = if (isCurrent) vibrant else Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val dur = if (item.durationMs > 0L) "  ${formatMusicDuration(item.durationMs)}" else ""
                        Text(
                            text = "${item.displayArtist}$dur",
                            fontFamily = YumaPoppinsFont,
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.65f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .yumaClickable(pressedScale = 0.85f) { engine.removeQueueItem(idx) }
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "移出队列",
                            tint = Color.White.copy(alpha = 0.45f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}
