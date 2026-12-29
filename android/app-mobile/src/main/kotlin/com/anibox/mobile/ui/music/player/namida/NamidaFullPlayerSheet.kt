package com.anibox.mobile.ui.music.player.namida

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.anibox.core.model.MusicPlayMode
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.music.playback.MusicPlaybackState
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.MusicAddToPlaylistSheet
import com.anibox.mobile.ui.music.components.MusicMarqueeText
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.formatMusicDuration
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaDimens
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.NamidaVisualizerStyle
import com.anibox.mobile.ui.music.theme.rememberNamidaColors
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.launch
import kotlin.math.abs

private enum class NamidaOverlaySheet { NONE, QUEUE, SOUND_CONTROL, FULL_LYRICS, TRACK_MENU, ADD_TO_PLAYLIST }

/**
 * 1:1 复刻 `namidaco/namida` 全屏音乐播放器（对齐 `collection_dark_1.webp` 中/右 + `collection_light_3.webp` 中/右 + `miniplayer_base.dart`）：
 * - 顶栏：左收起箭头 `∨` + 居中两行 `3/7` 序号（12sp）与专辑/队列来源（16sp SemiBold）+ 右侧 `•••` 胶囊按钮
 * - 中部封面区：`16dp` 圆角方形大封面（左右滑切歌、双击快速开关原地歌词）；
 *   打开歌词时直接原地毛玻璃模糊封面并在封面之上叠放 Namida 标志性居中同步歌词（当前行带 `8dp` 圆角主色半透明胶囊高亮条！）
 * - 歌名信息行：左对齐 `20sp Medium` 歌名 + `15sp` 歌手（点击弹出 `NamidaTrackActionDialog`）+ 右侧 `32dp` 渐变填充红心键
 * - `NamidaWaveformSeekBar` 76 柱音频波形进度条（精确还原 `waveform.dart`）
 * - 主控行：左当前时间（点按快退 10s）+ 上一首 + 标志性 `56dp` 圆形渐变发光大播放键 + 下一首 + 右总时长/倒计时剩余时间（点按切换）
 * - 底部操作栏：左侧 `Audio` 音频规格胶囊 + 右侧 4 键（循环模式 / Sound Control 10段均衡器 / 歌词开关 / 播放队列）
 */
@Composable
fun NamidaFullPlayerSheet(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    isDark: Boolean,
    onCollapse: () -> Unit,
    onOpenAudioOutput: () -> Unit = {},
    onSwitchToYuma: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by engine.state.collectAsState()
    val positionMs by engine.positionMs.collectAsState()
    val uiSettings by MusicUiPreferences.settings.collectAsState()
    val localPlaylistsSnap by repository.localPlaylists.state.collectAsState()

    var activeOverlay by remember { mutableStateOf(NamidaOverlaySheet.NONE) }
    val showInlineLyrics = uiSettings.namidaLyricsOverlayEnabled

    BackHandler {
        when {
            activeOverlay != NamidaOverlaySheet.NONE -> activeOverlay = NamidaOverlaySheet.NONE
            else -> onCollapse()
        }
    }

    val track = state.currentTrack
    if (track == null) {
        LaunchedEffect(Unit) { onCollapse() }
        return
    }

    val colors = rememberNamidaColors(
        isDark = isDark,
        rawAccent = state.palette.vibrantColor,
    )

    val activeLyricIndex by remember(state.lyrics, positionMs) {
        derivedStateOf {
            val lines = state.lyrics.lines
            if (lines.isEmpty()) -1
            else lines.indexOfLast { it.timeMs <= positionMs + 180L }.coerceAtLeast(0)
        }
    }

    val bgBrush = Brush.verticalGradient(
        listOf(colors.playerPanelTopTint, colors.playerPanelBg, colors.playerPanelBottomTint),
    )
    val layout = LocalAniBoxLayout.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgBrush),
    ) {
        if (layout.isLandscapeWide) {
            NamidaLandscapePlayerContent(
                track = track,
                isFavorited = track.isFavorite || localPlaylistsSnap.isFavorite(track.guid),
                state = state,
                positionMs = positionMs,
                activeLyricIndex = activeLyricIndex,
                displayRemainingTime = uiSettings.namidaDisplayRemainingTime,
                visualizerStyle = uiSettings.namidaVisualizerStyle,
                colors = colors,
                repository = repository,
                engine = engine,
                onCollapse = onCollapse,
                onOpenFullLyrics = { activeOverlay = NamidaOverlaySheet.FULL_LYRICS },
                onOpenQueue = { activeOverlay = NamidaOverlaySheet.QUEUE },
                onOpenSoundControl = { activeOverlay = NamidaOverlaySheet.SOUND_CONTROL },
                onOpenTrackMenu = { activeOverlay = NamidaOverlaySheet.TRACK_MENU },
                onOpenAddToPlaylist = { activeOverlay = NamidaOverlaySheet.ADD_TO_PLAYLIST },
                onToggleRemainingTime = {
                    MusicUiPreferences.update(context) { it.copy(namidaDisplayRemainingTime = !it.namidaDisplayRemainingTime) }
                },
            )
        } else {
            NamidaPlayerMainContent(
                track = track,
                isFavorited = track.isFavorite || localPlaylistsSnap.isFavorite(track.guid),
                state = state,
                positionMs = positionMs,
                activeLyricIndex = activeLyricIndex,
                showInlineLyrics = showInlineLyrics,
                displayRemainingTime = uiSettings.namidaDisplayRemainingTime,
                visualizerStyle = uiSettings.namidaVisualizerStyle,
                colors = colors,
                repository = repository,
                engine = engine,
                onCollapse = onCollapse,
                onToggleInlineLyrics = {
                    MusicUiPreferences.update(context) { it.copy(namidaLyricsOverlayEnabled = !it.namidaLyricsOverlayEnabled) }
                },
                onOpenFullLyrics = { activeOverlay = NamidaOverlaySheet.FULL_LYRICS },
                onOpenQueue = { activeOverlay = NamidaOverlaySheet.QUEUE },
                onOpenSoundControl = { activeOverlay = NamidaOverlaySheet.SOUND_CONTROL },
                onOpenTrackMenu = { activeOverlay = NamidaOverlaySheet.TRACK_MENU },
                onOpenAddToPlaylist = { activeOverlay = NamidaOverlaySheet.ADD_TO_PLAYLIST },
                onToggleRemainingTime = {
                    MusicUiPreferences.update(context) { it.copy(namidaDisplayRemainingTime = !it.namidaDisplayRemainingTime) }
                },
            )
        }

        // 上滑播放队列层（苹果风自然弹簧上滑）
        AnimatedVisibility(
            visible = activeOverlay == NamidaOverlaySheet.QUEUE,
            enter = slideInVertically(spring(dampingRatio = 0.86f, stiffness = 360f)) { it } + fadeIn(tween(200)),
            exit = slideOutVertically(tween(210)) { it } + fadeOut(tween(170)),
        ) {
            NamidaPlayerQueueSheet(
                state = state,
                colors = colors,
                repository = repository,
                engine = engine,
                onClose = { activeOverlay = NamidaOverlaySheet.NONE },
            )
        }

        // 完整声音与 10 段均衡器页面（自然弹簧上滑）
        AnimatedVisibility(
            visible = activeOverlay == NamidaOverlaySheet.SOUND_CONTROL,
            enter = slideInVertically(spring(dampingRatio = 0.86f, stiffness = 360f)) { it } + fadeIn(tween(200)),
            exit = slideOutVertically(tween(210)) { it } + fadeOut(tween(170)),
        ) {
            NamidaSoundControlSheet(
                state = state,
                colors = colors,
                engine = engine,
                onClose = { activeOverlay = NamidaOverlaySheet.NONE },
            )
        }

        // 全屏沉浸歌词视图（带轻柔缩放与淡入淡出）
        AnimatedVisibility(
            visible = activeOverlay == NamidaOverlaySheet.FULL_LYRICS,
            enter = fadeIn(tween(240)) + slideInVertically(spring(dampingRatio = 0.88f, stiffness = 380f)) { it / 8 },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(190)) { it / 10 },
        ) {
            NamidaFullScreenLyricsOverlay(
                track = track,
                state = state,
                positionMs = positionMs,
                activeLyricIndex = activeLyricIndex,
                colors = colors,
                repository = repository,
                engine = engine,
                onClose = { activeOverlay = NamidaOverlaySheet.NONE },
            )
        }

        // 带弹簧缩放动画的居中圆角歌曲操作卡
        NamidaTrackActionDialog(
            track = if (activeOverlay == NamidaOverlaySheet.TRACK_MENU) track else null,
            colors = colors,
            repository = repository,
            visualizerStyleLabel = uiSettings.namidaVisualizerStyle.label,
            onCycleVisualizerStyle = {
                var nextLabel = ""
                MusicUiPreferences.update(context) {
                    val next = it.namidaVisualizerStyle.next()
                    nextLabel = next.label
                    it.copy(namidaVisualizerStyle = next)
                }
                AniBoxToast.show("封面外圈动效：$nextLabel")
            },
            onAddToPlaylist = { activeOverlay = NamidaOverlaySheet.ADD_TO_PLAYLIST },
            onDismiss = { activeOverlay = NamidaOverlaySheet.NONE },
            onPlayNext = {
                engine.playNextInQueue(track)
                AniBoxToast.show("已设为下一首播放")
            },
            onPlayLast = {
                engine.playLastInQueue(track)
                AniBoxToast.show("已添加到队尾")
            },
            onOpenSoundControl = { activeOverlay = NamidaOverlaySheet.SOUND_CONTROL },
            onOpenAudioOutput = onOpenAudioOutput,
            onSwitchPlayerStyle = onSwitchToYuma,
            onSaveToNas = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                {
                    scope.launch {
                        AniBoxToast.show("正在转存至 NAS：${track.displayTitle}")
                        repository.saveOnlineTrackToNas(track).fold(
                            onSuccess = { saved -> AniBoxToast.show("已存至 NAS 曲库：$saved") },
                            onFailure = { err -> AniBoxToast.show("转存失败：${err.message}") },
                        )
                    }
                }
            } else null,
        )

        // 收藏到歌单（含快速新建歌单）底部玻璃抽屉
        MusicAddToPlaylistSheet(
            track = if (activeOverlay == NamidaOverlaySheet.ADD_TO_PLAYLIST) track else null,
            repository = repository,
            colors = colors,
            onDismiss = { activeOverlay = NamidaOverlaySheet.NONE },
            onFavoriteToggled = { fav -> engine.updateTrackFavoriteLocally(track.guid, fav) },
        )
    }
}

@Composable
private fun NamidaPlayerMainContent(
    track: MusicTrack,
    isFavorited: Boolean,
    state: MusicPlaybackState,
    positionMs: Long,
    activeLyricIndex: Int,
    showInlineLyrics: Boolean,
    displayRemainingTime: Boolean,
    visualizerStyle: NamidaVisualizerStyle,
    colors: NamidaColorScheme,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCollapse: () -> Unit,
    onToggleInlineLyrics: () -> Unit,
    onOpenFullLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSoundControl: () -> Unit,
    onOpenTrackMenu: () -> Unit,
    onOpenAddToPlaylist: () -> Unit,
    onToggleRemainingTime: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val dragX = remember { Animatable(0f) }
    var accumDrag by remember { mutableFloatStateOf(0f) }
    var thumbBreathScale by remember { mutableFloatStateOf(1f) }
    val safeDur = state.durationMs.takeIf { it > 0L } ?: track.durationMs

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 1. 顶栏（1:1 复刻 miniplayer_base.dart topRowChild：`∨` | `3/7` + 专辑/队列名 | `•••`）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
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

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
            ) {
                Text(
                    text = "${(state.currentIndex + 1).coerceAtLeast(1)}/${state.queue.size.coerceAtLeast(1)}",
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp,
                    color = colors.onSecondaryContainer.copy(alpha = 0.72f),
                    maxLines = 1,
                )
                MusicMarqueeText(
                    text = track.album.ifBlank { state.queueSourceTitle.ifBlank { "正在播放" } },
                    color = colors.onSecondaryContainer.copy(alpha = 0.92f),
                    fontSize = 15.5.sp,
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    resetKey = track.guid,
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

        // 2. 封面模式 ↔ 歌词模式丝滑连续硬件过渡（单击封面即切歌词，单击当前歌词/空白处或封面按钮即切回封面）
        // 封面清晰层与轻量模糊氛围层分离渲染，避免开关 RenderEffect 掉帧闪烁，全程 60/120fps 顺滑流畅
        val coverRadius = 14.dp
        val coverShape = RoundedCornerShape(coverRadius)
        val lyricsProgress by animateFloatAsState(
            targetValue = if (showInlineLyrics) 1f else 0f,
            animationSpec = spring(dampingRatio = 0.88f, stiffness = 320f),
            label = "namidaLyricsProgress",
        )
        val coverUrlForUi = if (track.source == MusicTrackSource.ONLINE_SERVER) {
            track.coverUrl.ifBlank { track.coverId }
        } else {
            track.coverId.ifBlank { track.coverUrl }
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val sideMargin = maxOf(maxWidth * 0.22f, 84.dp)
            val coverSide = minOf(
                (maxWidth - sideMargin).coerceAtLeast(172.dp),
                (maxHeight - 56.dp).coerceAtLeast(172.dp),
            ).coerceAtMost(292.dp)

            // 2a. 歌词模式轻量模糊彩雾氛围底（与清晰封面分层，随 lyricsProgress 平滑淡入，零重建卡顿）
            if (lyricsProgress > 0.01f) {
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = coverUrlForUi,
                    sizePx = 220,
                    shape = RoundedCornerShape(0.dp),
                    accentFallback = colors.accent.copy(alpha = 0.35f),
                    modifier = Modifier
                        .size(coverSide * 1.12f)
                        .then(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                Modifier.blur(32.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                            } else {
                                Modifier
                            },
                        )
                        .graphicsLayer {
                            val s = 0.92f + 0.14f * lyricsProgress
                            scaleX = s
                            scaleY = s
                            alpha = lyricsProgress * (if (colors.isDark) 0.42f else 0.50f)
                            clip = false
                        },
                )
            }

            // 2b. 封面外圈音频反应动效（随进入歌词平滑淡隐）
            if (lyricsProgress < 0.98f && visualizerStyle != NamidaVisualizerStyle.OFF) {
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
                            alpha = (1f - lyricsProgress).coerceIn(0f, 1f)
                            val s = 1f - 0.06f * lyricsProgress
                            scaleX = s
                            scaleY = s
                            clip = false
                        },
                )
            }

            // 2c. 居中清晰封面卡：单击封面丝滑进入歌词模式，左右滑切歌；使用 drawBehind 无白底软阴影 + 1.035f 吃边零白边
            if (lyricsProgress < 0.98f) {
                val activeBreathScale = if (state.isPlaying) thumbBreathScale else 1f
                val coverScale = activeBreathScale * (1f - 0.10f * lyricsProgress)
                val coverAlpha = (1f - lyricsProgress).coerceIn(0f, 1f)
                val softShadowTint = if (colors.isDark) Color.Black else colors.shadow
                Box(
                    modifier = Modifier
                        .size(coverSide)
                        .graphicsLayer {
                            translationX = dragX.value
                            scaleX = coverScale
                            scaleY = coverScale
                            alpha = coverAlpha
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
                        .pointerInput(track.guid, showInlineLyrics) {
                            if (!showInlineLyrics) {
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
                        }
                        .pointerInput(track.guid, showInlineLyrics) {
                            if (!showInlineLyrics) {
                                detectTapGestures(
                                    onTap = { onToggleInlineLyrics() },
                                )
                            }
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
                                .padding(12.dp)
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.42f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = colors.primary, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // 2d. 居中无底框高亮同步歌词层（随 lyricsProgress 丝滑浮现；单击当前行/空白或切回按钮平滑回到封面）
            if (lyricsProgress > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = lyricsProgress
                            val s = 0.95f + 0.05f * lyricsProgress
                            scaleX = s
                            scaleY = s
                        },
                ) {
                    NamidaInCardLyricsOverlay(
                        state = state,
                        activeLyricIndex = activeLyricIndex,
                        colors = colors,
                        onSeekLine = { engine.seekTo(it) },
                        onReturnToCover = onToggleInlineLyrics,
                        onExpandFullScreen = onOpenFullLyrics,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // 3. 歌名 + 歌手 + 右侧 32dp 实心爱心（1:1 复刻 miniplayer_base.dart _TrackInfo）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 6.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onOpenTrackMenu)
                    .padding(end = 10.dp),
            ) {
                MusicMarqueeText(
                    text = track.displayTitle,
                    color = colors.textLarge,
                    fontSize = 20.sp,
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.SemiBold,
                    resetKey = track.guid,
                )
                Spacer(modifier = Modifier.height(3.dp))
                MusicMarqueeText(
                    text = track.displayArtist,
                    color = colors.textMedium,
                    fontSize = 15.sp,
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
                    modifier = Modifier.size(26.dp),
                )
            }

            val heartColor by animateColorAsState(
                targetValue = if (isFavorited) Color(0xFFE5486D) else colors.secondary.copy(alpha = 0.72f),
                animationSpec = tween(260),
                label = "namidaHeart",
            )
            Box(
                modifier = Modifier
                    .size(44.dp)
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
                    modifier = Modifier.size(29.dp),
                )
            }
        }

        if (!state.errorMessage.isNullOrBlank()) {
            Text(
                text = state.errorMessage,
                fontFamily = NamidaLexendFont,
                fontSize = 11.sp,
                color = Color(0xFFE5484D),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 2.dp),
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // 4. Namida 标志性 76 柱音频波形进度条（1:1 复刻 waveform.dart）
        NamidaWaveformSeekBar(
            trackKey = track.guid,
            positionMs = positionMs,
            durationMs = safeDur,
            isPlaying = state.isPlaying,
            colors = colors,
            onSeek = { engine.seekTo(it) },
        )

        Spacer(modifier = Modifier.height(10.dp))

        // 5. 主播放控制行（1:1 复刻 player_transport_controls.dart：左时间 | 上一首 | 圆形发光渐变主按钮 | 下一首 | 右时间）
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

        Spacer(modifier = Modifier.height(12.dp))

        // 6. 底部工具栏（1:1 复刻 miniplayer_base.dart：左侧 Audio 音频信息胶囊 + 右侧 4 键：循环/音效/歌词/队列）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
        ) {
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
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .yumaClickable(pressedScale = 0.95f, onClick = onOpenTrackMenu)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.secondaryContainer.copy(alpha = if (colors.isDark) 0.55f else 0.72f))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Headphones,
                        contentDescription = "音频规格",
                        tint = colors.onSecondaryContainer,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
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
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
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
                    contentDescription = "歌词",
                    tint = if (showInlineLyrics) colors.primary else colors.onSecondaryContainer.copy(alpha = 0.80f),
                    onClick = onToggleInlineLyrics,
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

/**
 * 1:1 复刻 Namida `player_transport_controls.dart`：
 * - 左右时间文本（13sp）
 * - 居中 `56dp` 圆形斜向渐变 + `blurRadius = 8dp` 发光投影主按钮（按压缩放 `0.97f`）
 */
@Composable
internal fun NamidaTransportRow(
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    isBuffering: Boolean,
    displayRemainingTime: Boolean,
    colors: NamidaColorScheme,
    onSeekBack10s: () -> Unit,
    onToggleRemainingTime: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = tween(180),
        label = "namidaPlayScale",
    )

    val rightTimeText = if (displayRemainingTime) {
        "-${formatMusicDuration((durationMs - positionMs).coerceAtLeast(0L))}"
    } else {
        formatMusicDuration(durationMs)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onSeekBack10s)
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = formatMusicDuration(positionMs),
                fontFamily = NamidaLexendFont,
                fontSize = 12.5.sp,
                color = colors.textSmall,
                maxLines = 1,
            )
        }

        Box(
            modifier = Modifier
                .size(44.dp)
                .yumaClickable(pressedScale = 0.88f, onClick = onPrevious)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = "上一首",
                tint = colors.onSecondaryContainer.copy(alpha = 0.88f),
                modifier = Modifier.size(28.dp),
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        // Namida 标志性圆形主色渐变发光大播放按钮
        val gradEnd = lerp(colors.accent, Color(0xFF888888), 0.24f)
        Box(
            modifier = Modifier
                .size(58.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .shadow(
                    elevation = if (pressed) 12.dp else 8.dp,
                    shape = CircleShape,
                    ambientColor = colors.accent.copy(alpha = 0.65f),
                    spotColor = colors.accent.copy(alpha = 0.65f),
                )
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(listOf(colors.accent, gradEnd)),
                )
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onTogglePlayPause,
                ),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = isPlaying,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                label = "namidaPlayIcon",
            ) { playing ->
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playing) "暂停" else "播放",
                    tint = Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.size(32.dp),
                )
            }
            if (isBuffering) {
                CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.55f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(48.dp),
                )
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        Box(
            modifier = Modifier
                .size(44.dp)
                .yumaClickable(pressedScale = 0.88f, onClick = onNext)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = "下一首",
                tint = colors.onSecondaryContainer.copy(alpha = 0.88f),
                modifier = Modifier.size(28.dp),
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggleRemainingTime)
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = rightTimeText,
                fontFamily = NamidaLexendFont,
                fontSize = 12.5.sp,
                color = colors.textSmall,
                maxLines = 1,
            )
        }
    }
}

/**
 * 纯净无底框、严格垂直+水平居中的同步歌词层：
 * - 当前正在唱的行稳稳居中在视口正中央（`contentPadding = top/bottom 44%` + `scrollOffset = 0`），彻底去掉行级背景底框；
 * - 仅用高亮主色 + 加粗放大（`18.5sp Bold` vs `14.5sp` 半透明）凸显正在唱的歌词，观感干净通透；
 * - 交互：单击当前居中行或任意空白处即丝滑切回封面模式；单击其他非当前行跳转该句进度；右下角保留返回封面与全屏歌词快捷钮。
 */
@Composable
internal fun NamidaInCardLyricsOverlay(
    state: MusicPlaybackState,
    activeLyricIndex: Int,
    colors: NamidaColorScheme,
    onSeekLine: (Long) -> Unit,
    onReturnToCover: () -> Unit,
    onExpandFullScreen: () -> Unit,
    showReturnCoverButton: Boolean = true,
) {
    val listState = rememberLazyListState()
    var userScrollUntilMs by remember(state.currentTrack?.guid) { mutableLongStateOf(0L) }
    val isManualScrolling = userScrollUntilMs > 0L

    LaunchedEffect(userScrollUntilMs) {
        if (userScrollUntilMs <= 0L) return@LaunchedEffect
        val remain = userScrollUntilMs - System.currentTimeMillis()
        if (remain > 0L) delay(remain)
        userScrollUntilMs = 0L
    }

    val nestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    userScrollUntilMs = System.currentTimeMillis() + 3_000L
                }
                return Offset.Zero
            }
        }
    }

    val highlightTextColor = if (colors.isDark) Color.White else colors.primary

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(nestedScroll)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onReturnToCover() })
            },
    ) {
        val centerPad = (maxHeight * 0.44f).coerceAtLeast(64.dp)

        LaunchedEffect(activeLyricIndex, isManualScrolling, state.lyrics.lines.size) {
            if (!isManualScrolling && activeLyricIndex >= 0 && state.lyrics.lines.isNotEmpty()) {
                listState.animateScrollToItem(
                    index = activeLyricIndex.coerceIn(0, state.lyrics.lines.lastIndex),
                    scrollOffset = 0,
                )
            }
        }

        // 上下柔和羽化渐隐
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp)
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
        ) {
            when {
                state.lyricsLoading -> {
                    CircularProgressIndicator(
                        color = colors.primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.align(Alignment.Center).size(24.dp),
                    )
                }
                state.lyrics.synced && state.lyrics.lines.isNotEmpty() -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(top = centerPad, bottom = centerPad),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(state.lyrics.lines, key = { i, l -> "nlrc_${i}_${l.timeMs}" }) { idx, line ->
                            val isSelected = idx == activeLyricIndex
                            val dist = if (activeLyricIndex >= 0) abs(idx - activeLyricIndex) else idx + 1
                            val targetColor = when {
                                isSelected -> highlightTextColor
                                dist == 1 -> colors.onSurface.copy(alpha = 0.46f)
                                dist == 2 -> colors.onSurface.copy(alpha = 0.34f)
                                else -> colors.onSurface.copy(alpha = 0.22f)
                            }
                            val animColor by animateColorAsState(
                                targetValue = targetColor,
                                animationSpec = tween(240),
                                label = "nlrcColor",
                            )
                            val targetScale = if (isSelected) 1.08f else (0.96f - (dist.coerceAtMost(3) * 0.02f))
                            val animScale by animateFloatAsState(
                                targetValue = targetScale,
                                animationSpec = spring(dampingRatio = 0.85f, stiffness = 360f),
                                label = "nlrcScale",
                            )

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        scaleX = animScale
                                        scaleY = animScale
                                    }
                                    .pointerInput(line.timeMs, isSelected) {
                                        detectTapGestures(
                                            onTap = {
                                                if (isSelected) {
                                                    onReturnToCover()
                                                } else {
                                                    userScrollUntilMs = 0L
                                                    onSeekLine(line.timeMs)
                                                }
                                            },
                                            onLongPress = { onExpandFullScreen() },
                                        )
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = line.text,
                                    fontFamily = NamidaLexendFont,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = if (isSelected) 17.5.sp else 14.5.sp,
                                    lineHeight = if (isSelected) 25.sp else 21.sp,
                                    color = animColor,
                                    textAlign = TextAlign.Center,
                                )
                                if (line.translation.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = line.translation,
                                        fontFamily = NamidaLexendFont,
                                        fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                        fontSize = if (isSelected) 13.5.sp else 12.sp,
                                        lineHeight = 18.sp,
                                        color = animColor.copy(alpha = if (isSelected) 0.85f else 0.78f),
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }
                state.lyrics.plainText.isNotBlank() -> {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item {
                            Text(
                                text = state.lyrics.plainText,
                                fontFamily = NamidaLexendFont,
                                fontSize = 15.sp,
                                lineHeight = 27.sp,
                                color = colors.onSurface.copy(alpha = 0.84f),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                else -> {
                    Text(
                        text = "暂无同步歌词，轻点返回封面",
                        fontFamily = NamidaLexendFont,
                        fontSize = 14.sp,
                        color = colors.textMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }

        // 右下角轻量操作双键：返回封面 + 全屏歌词
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 14.dp, bottom = 8.dp),
        ) {
            if (showReturnCoverButton) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .yumaClickable(pressedScale = 0.88f, onClick = onReturnToCover)
                        .clip(CircleShape)
                        .background(colors.scaffold.copy(alpha = 0.65f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Album,
                        contentDescription = "返回封面",
                        tint = colors.onSurface.copy(alpha = 0.84f),
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .yumaClickable(pressedScale = 0.88f, onClick = onExpandFullScreen)
                    .clip(CircleShape)
                    .background(colors.scaffold.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.OpenInFull,
                    contentDescription = "全屏歌词",
                    tint = colors.onSurface.copy(alpha = 0.84f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * 1:1 复刻 Namida 全屏歌词页 `LyricsLRCParsedView(isFullScreenView = true)`（`lyrics_lrc_parsed_view.dart:565-720 & 1100-1240`）：
 * - 背景 `_LyricsFullscreenArtwork`：全屏铺满强模糊封面 + 暗色 0.40 / 亮色 0.20 + `scaffold 0.60` 遮罩
 * - 顶栏：左 `←` 返回箭头（`10.dp`）、正中绝对居中双行（歌名 `17sp Medium` + `4.dp` + 歌手 `15sp Medium`，无封面缩略图）、右侧歌词图标按钮
 * - 主体：`26sp Medium LexendDeca` 歌词，当前行 `8.dp` 圆角 `0.40` 透明度主色胶囊 + 焦距缩放，上下 `ShaderFadingWidget` 大羽化
 * - 底部完整挂 `PlayerTransportControls`（波形 + 时间 + 上一首/圆形发光主播放键/下一首）
 */
@Composable
private fun NamidaFullScreenLyricsOverlay(
    track: MusicTrack,
    state: MusicPlaybackState,
    positionMs: Long,
    activeLyricIndex: Int,
    colors: NamidaColorScheme,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var userScrollUntilMs by remember(track.guid) { mutableLongStateOf(0L) }
    val isManualScrolling = userScrollUntilMs > 0L

    LaunchedEffect(userScrollUntilMs) {
        if (userScrollUntilMs <= 0L) return@LaunchedEffect
        val remain = userScrollUntilMs - System.currentTimeMillis()
        if (remain > 0L) delay(remain)
        userScrollUntilMs = 0L
    }

    val nestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    userScrollUntilMs = System.currentTimeMillis() + 3_000L
                }
                return Offset.Zero
            }
        }
    }

    val fullCapsuleColor = lerp(colors.scaffold, colors.accent, 0.55f).copy(alpha = 0.40f)

    Box(modifier = Modifier.fillMaxSize()) {
        // 1:1 复刻 _LyricsFullscreenArtwork（60dp 强模糊底图 + 双层柔光遮罩）
        YumaCoverImage(
            repository = repository,
            coverIdOrUrl = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                track.coverUrl.ifBlank { track.coverId }
            } else {
                track.coverId.ifBlank { track.coverUrl }
            },
            sizePx = 320,
            shape = RoundedCornerShape(0.dp),
            accentFallback = colors.accent,
            modifier = Modifier
                .fillMaxSize()
                .then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(48.dp) else Modifier)
                .graphicsLayer { scaleX = 1.18f; scaleY = 1.18f },
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (colors.isDark) Color.Black.copy(alpha = 0.40f) else Color.White.copy(alpha = 0.20f)),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.scaffold.copy(alpha = 0.60f)),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Spacer(modifier = Modifier.height(8.dp))
            // 1:1 复刻 lyrics_lrc_parsed_view.dart:595-665 居中顶栏（左 ← 返回、正中歌名17sp+歌手15sp、右歌词按钮）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(40.dp)
                        .yumaClickable(pressedScale = 0.90f, onClick = onClose)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "退出全屏歌词",
                        tint = colors.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 52.dp),
                ) {
                    MusicMarqueeText(
                        text = track.displayTitle,
                        color = colors.textLarge,
                        fontSize = 17.sp,
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        resetKey = track.guid,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    MusicMarqueeText(
                        text = track.displayArtist,
                        color = colors.textMedium,
                        fontSize = 15.sp,
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        resetKey = track.guid,
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(40.dp)
                        .yumaClickable(pressedScale = 0.90f, onClick = onClose)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = "收起全屏歌词",
                        tint = colors.primary,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }

            // 主体全屏居中无底框纯净高亮歌词（上下柔和羽化 + 当前行垂直与水平双重居中）
            val fullHighlightColor = if (colors.isDark) Color.White else colors.primary
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(nestedScroll),
            ) {
                val centerPad = (maxHeight * 0.44f).coerceAtLeast(88.dp)

                LaunchedEffect(activeLyricIndex, isManualScrolling, state.lyrics.lines.size) {
                    if (!isManualScrolling && activeLyricIndex >= 0 && state.lyrics.lines.isNotEmpty()) {
                        listState.animateScrollToItem(
                            index = activeLyricIndex.coerceIn(0, state.lyrics.lines.lastIndex),
                            scrollOffset = 0,
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    0.14f to Color.Black,
                                    0.86f to Color.Black,
                                    1.0f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                ) {
                    if (state.lyrics.synced && state.lyrics.lines.isNotEmpty()) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(
                                start = 18.dp,
                                end = 18.dp,
                                top = centerPad,
                                bottom = centerPad,
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(state.lyrics.lines, key = { i, l -> "nflrc_${i}_${l.timeMs}" }) { idx, line ->
                                val isSelected = idx == activeLyricIndex
                                val dist = if (activeLyricIndex >= 0) abs(idx - activeLyricIndex) else idx + 1
                                val targetColor = when {
                                    isSelected -> fullHighlightColor
                                    dist == 1 -> colors.onSurface.copy(alpha = 0.45f)
                                    dist == 2 -> colors.onSurface.copy(alpha = 0.32f)
                                    else -> colors.onSurface.copy(alpha = 0.20f)
                                }
                                val animColor by animateColorAsState(
                                    targetValue = targetColor,
                                    animationSpec = tween(240),
                                    label = "nflrcColor",
                                )
                                val rowScale by animateFloatAsState(
                                    targetValue = if (isSelected) 1.06f else (0.95f - dist.coerceAtMost(3) * 0.02f),
                                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 360f),
                                    label = "nflrcScale",
                                )

                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .graphicsLayer {
                                            scaleX = rowScale
                                            scaleY = rowScale
                                        }
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            if (isSelected) {
                                                onClose()
                                            } else {
                                                userScrollUntilMs = 0L
                                                engine.seekTo(line.timeMs)
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = line.text,
                                        fontFamily = NamidaLexendFont,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        fontSize = if (isSelected) 25.sp else 19.sp,
                                        lineHeight = if (isSelected) 35.sp else 27.sp,
                                        color = animColor,
                                        textAlign = TextAlign.Center,
                                    )
                                    if (line.translation.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = line.translation,
                                            fontFamily = NamidaLexendFont,
                                            fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                            fontSize = if (isSelected) 17.sp else 14.5.sp,
                                            lineHeight = 24.sp,
                                            color = animColor.copy(alpha = if (isSelected) 0.84f else 0.76f),
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            text = state.lyrics.plainText.ifBlank { "暂无歌词" },
                            fontFamily = NamidaLexendFont,
                            fontSize = 18.sp,
                            lineHeight = 32.sp,
                            color = colors.textMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 24.dp),
                        )
                    }
                }

                // 手动滑动后右下角显示回到当前行按钮
                androidx.compose.animation.AnimatedVisibility(
                    visible = isManualScrolling && activeLyricIndex >= 0,
                    enter = fadeIn(tween(240)),
                    exit = fadeOut(tween(180)),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .yumaClickable(pressedScale = 0.94f) {
                                userScrollUntilMs = 0L
                                scope.launch {
                                    listState.animateScrollToItem(
                                        index = activeLyricIndex.coerceIn(0, state.lyrics.lines.lastIndex),
                                        scrollOffset = 0,
                                    )
                                }
                            }
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.secondary.copy(alpha = 0.30f))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "定位当前行",
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.5.sp,
                            color = colors.onSurface,
                        )
                    }
                }
            }

            // 底部完整 PlayerTransportControls（波形 + 时间 + 上一首/圆形发光主播放键/下一首）
            NamidaWaveformSeekBar(
                trackKey = track.guid,
                positionMs = positionMs,
                durationMs = state.durationMs.takeIf { it > 0L } ?: track.durationMs,
                isPlaying = state.isPlaying,
                colors = colors,
                onSeek = { engine.seekTo(it) },
            )
            Spacer(modifier = Modifier.height(8.dp))
            NamidaTransportRow(
                positionMs = positionMs,
                durationMs = state.durationMs.takeIf { it > 0L } ?: track.durationMs,
                isPlaying = state.isPlaying,
                isBuffering = state.isBuffering,
                displayRemainingTime = false,
                colors = colors,
                onSeekBack10s = { engine.seekBy(-10_000L) },
                onToggleRemainingTime = {},
                onPrevious = { engine.skipPrevious() },
                onTogglePlayPause = { engine.togglePlayPause() },
                onNext = { engine.skipNext() },
            )
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
internal fun NamidaBottomIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .yumaClickable(pressedScale = 0.86f, onClick = onClick)
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
    }
}
