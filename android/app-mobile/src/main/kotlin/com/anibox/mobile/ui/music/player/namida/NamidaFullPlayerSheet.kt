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
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.formatMusicDuration
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaDimens
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.NamidaVisualizerStyle
import com.anibox.mobile.ui.music.theme.rememberNamidaColors
import com.anibox.mobile.ui.music.theme.yumaClickable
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgBrush),
    ) {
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
                Text(
                    text = track.album.ifBlank { state.queueSourceTitle.ifBlank { "正在播放" } },
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.5.sp,
                    color = colors.onSecondaryContainer.copy(alpha = 0.92f),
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

        // 2. 封面 + NamidaVisualizer.aroundArtwork 外圈动效 + 全宽无硬框原地毛玻璃歌词层
        // 严格 1:1 复刻 miniplayer_base.dart lines 1070-1082 & 1665-1736 + lyrics_lrc_parsed_view.dart lines 1022-1041 & 2368-2410：
        // - 封面最大宽度遵循 imageMaxWidthPre = screenWidth - max(screenWidth * 0.22, 84.dp)，四周留足外圈频谱/波纹空间
        // - 开启原地歌词时，封面在中心原地施以柔和模糊并羽化边缘融入背景（LyricsOverlayBackdrop），歌词横跨整屏宽（左右各 24dp），绝不关进硬方框！
        val coverRadius = 14.dp
        val coverShape = RoundedCornerShape(coverRadius)
        val lyricsMaskAlpha by animateFloatAsState(
            targetValue = if (showInlineLyrics) 1f else 0f,
            animationSpec = tween(360),
            label = "namidaLyricsVis",
        )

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

            // 2a. 封面外圈音频反应动效（NamidaVisualizer.aroundArtwork：放射频谱/节拍波纹/呼吸光晕/粒子，严禁裁切）
            if (!showInlineLyrics && visualizerStyle != NamidaVisualizerStyle.OFF) {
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

            // 2b. 居中封面卡：用纯 drawBehind 软阴影替代 Modifier.shadow，杜绝非整数缩放 + RenderNode 隐式白底在封面四周渗出白边；
            // 同时开启 bleedCropScale=1.035f 自动裁除老专辑封面自带的 1-3px 扫描白框
            val activeBreathScale = if (showInlineLyrics) 1.06f else if (state.isPlaying) thumbBreathScale else 1f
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
                    .then(
                        if (!showInlineLyrics) {
                            Modifier.drawBehind {
                                val r = coverRadius.toPx()
                                val layers = listOf(
                                    Triple(14.dp.toPx(), 10.dp.toPx(), 0.08f),
                                    Triple(8.dp.toPx(), 6.dp.toPx(), 0.11f),
                                    Triple(3.dp.toPx(), 3.dp.toPx(), 0.12f),
                                )
                                for ((spread, dy, alpha) in layers) {
                                    drawRoundRect(
                                        color = softShadowTint.copy(alpha = alpha),
                                        topLeft = Offset(-spread * 0.45f, dy - spread * 0.35f),
                                        size = Size(size.width + spread * 0.9f, size.height + spread * 0.85f),
                                        cornerRadius = CornerRadius(r + spread * 0.45f, r + spread * 0.45f),
                                    )
                                }
                            }
                        } else {
                            Modifier
                        },
                    )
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
                        detectTapGestures(
                            onDoubleTap = { onToggleInlineLyrics() },
                            onLongPress = { if (showInlineLyrics) onOpenFullLyrics() },
                        )
                    },
            ) {
                // 原地封面：单一 clip(coverShape) + bleedCropScale=1.035f 吃边，彻底消除四周白边；歌词态保持 Unbounded 无界柔模糊
                val blurModifier = if (showInlineLyrics && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Modifier.blur(30.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                } else {
                    Modifier
                }
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                        track.coverUrl.ifBlank { track.coverId }
                    } else {
                        track.coverId.ifBlank { track.coverUrl }
                    },
                    sizePx = 900,
                    shape = if (showInlineLyrics) RoundedCornerShape(0.dp) else coverShape,
                    bleedCropScale = if (showInlineLyrics) 1.0f else 1.035f,
                    accentFallback = colors.accent.copy(alpha = 0.4f),
                    modifier = Modifier
                        .fillMaxSize()
                        .then(blurModifier)
                        .graphicsLayer {
                            alpha = if (showInlineLyrics) (if (colors.isDark) 0.58f else 0.72f) else 1f
                            clip = false
                        },
                )

                if (state.isBuffering && !showInlineLyrics) {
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

            // 2c. 全宽通栏原地毛玻璃同步歌词层（1:1 复刻 collection_light_3.webp 中间图 + OverflowBox 全宽排版！）
            androidx.compose.animation.AnimatedVisibility(
                visible = showInlineLyrics,
                enter = fadeIn(tween(340)),
                exit = fadeOut(tween(220)),
                modifier = Modifier.fillMaxSize(),
            ) {
                NamidaInCardLyricsOverlay(
                    state = state,
                    activeLyricIndex = activeLyricIndex,
                    colors = colors,
                    onSeekLine = { engine.seekTo(it) },
                    onExpandFullScreen = onOpenFullLyrics,
                )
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
                Text(
                    text = track.displayTitle,
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp,
                    color = colors.textLarge,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(),
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = track.displayArtist,
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp,
                    color = colors.textMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
private fun NamidaTransportRow(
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
 * 1:1 复刻 Namida `collection_light_3.webp` 中间图与 `lyrics_lrc_parsed_view.dart`（lines 540-1060 & 1660-1830）：
 * - 横跨全宽（左右 `24.dp`，`OverflowBox` 视觉通透，绝不关进硬切小方框），背后透出柔和模糊的封面色彩
 * - 当前行稳定停留在视口 **40%**（`_LyricsEffects.listAlignment = 0.4`），套在 `RoundedCornerShape(8.dp)`、
 *   背景 `lerp(scaffold, primary, 0.55f).copy(alpha = 0.50f)`、`padding(horizontal = 8.dp, vertical = 8.dp)` 的宽长条胶囊中
 * - 相邻行精确透明度递减：`dist=1 → 0.50, dist=2 → 0.40, dist>=3 → 0.25`，叠加 `_LyricsFocalEffect` 焦距缩放（`1.0f → 0.92f`）与轻量景深模糊
 * - 顶部和底部 `ShaderFadingWidget` 羽化渐隐，右下角提供 `OpenInFull` 展开至全屏歌词
 */
@Composable
private fun NamidaInCardLyricsOverlay(
    state: MusicPlaybackState,
    activeLyricIndex: Int,
    colors: NamidaColorScheme,
    onSeekLine: (Long) -> Unit,
    onExpandFullScreen: () -> Unit,
) {
    val density = LocalDensity.current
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

    // 1:1 对齐 lyrics_lrc_parsed_view.dart:988：Color.alphaBlend(miniplayerColor.withOpacity(0.55), colors.scaffold).withOpacity(0.50)
    val capsuleColor = lerp(colors.scaffold, colors.accent, 0.55f).copy(alpha = if (colors.isDark) 0.54f else 0.50f)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(nestedScroll),
    ) {
        val viewportHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        // _LyricsEffects.listAlignment = 0.4
        val focalOffsetPx = (viewportHeightPx * 0.40f).toInt()

        LaunchedEffect(activeLyricIndex, isManualScrolling, focalOffsetPx) {
            if (!isManualScrolling && activeLyricIndex >= 0 && state.lyrics.lines.isNotEmpty()) {
                listState.animateScrollToItem(
                    index = activeLyricIndex,
                    scrollOffset = -(focalOffsetPx - with(density) { 26.dp.roundToPx() }).coerceAtLeast(0),
                )
            }
        }

        // ShaderFadingWidget 上下柔和羽化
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
                        contentPadding = PaddingValues(vertical = 112.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(state.lyrics.lines, key = { i, l -> "nlrc_${i}_${l.timeMs}" }) { idx, line ->
                            val isSelected = idx == activeLyricIndex
                            val dist = if (activeLyricIndex >= 0) abs(idx - activeLyricIndex) else idx + 1
                            // 严格照抄 lyrics_lrc_parsed_view.dart:915-921（0.5 / 0.4 / 0.25）
                            val textAlpha = when {
                                isSelected -> 0.96f
                                dist == 1 -> 0.50f
                                dist == 2 -> 0.40f
                                else -> 0.25f
                            }
                            // 严格照抄 _RenderLyricsFocalEffect（_minScale = 0.92, _maxBlurSigma = 1.2）
                            val focalDist = (dist / 4f).coerceIn(0f, 1f)
                            val targetScale = if (isSelected) 1.0f else (1.0f - 0.08f * focalDist)
                            val animScale by animateFloatAsState(
                                targetValue = targetScale,
                                animationSpec = tween(260),
                                label = "nlrcScale",
                            )
                            val rowBg by animateColorAsState(
                                targetValue = if (isSelected) capsuleColor else Color.Transparent,
                                animationSpec = tween(300),
                                label = "nlrcBg",
                            )
                            val blurPx = if (!isSelected && !isManualScrolling && dist >= 2 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                with(density) { (0.65f + 0.55f * focalDist).dp.toPx() }
                            } else {
                                0f
                            }

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                                    .graphicsLayer {
                                        scaleX = animScale
                                        scaleY = animScale
                                        if (blurPx > 0.5f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                            renderEffect = android.graphics.RenderEffect.createBlurEffect(
                                                blurPx,
                                                blurPx,
                                                android.graphics.Shader.TileMode.DECAL,
                                            ).asComposeRenderEffect()
                                        }
                                    }
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(rowBg)
                                    .pointerInput(line.timeMs) {
                                        detectTapGestures(
                                            onTap = {
                                                userScrollUntilMs = 0L
                                                onSeekLine(line.timeMs)
                                            },
                                            onLongPress = { onExpandFullScreen() },
                                        )
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = line.text,
                                    fontFamily = NamidaLexendFont,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 15.sp,
                                    lineHeight = 22.5.sp,
                                    color = colors.onSurface.copy(alpha = textAlpha),
                                    textAlign = TextAlign.Center,
                                )
                                if (line.translation.isNotBlank()) {
                                    Text(
                                        text = line.translation,
                                        fontFamily = NamidaLexendFont,
                                        fontSize = 12.75.sp,
                                        lineHeight = 18.sp,
                                        color = colors.onSurface.copy(alpha = textAlpha * 0.80f),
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
                        text = "暂无同步歌词",
                        fontFamily = NamidaLexendFont,
                        fontSize = 14.5.sp,
                        color = colors.textMedium,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }

        // 右下角全屏展开按钮（严格对齐 lyrics_lrc_parsed_view.dart:1066 bottom=8.dp, right=12.dp）
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 14.dp, bottom = 8.dp)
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
                    Text(
                        text = track.displayTitle,
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 17.sp,
                        color = colors.textLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = track.displayArtist,
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 15.sp,
                        color = colors.textMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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

            // 主体 26sp 全屏歌词（上下羽化 + 焦距缩放 + 8dp 圆角 0.40 胶囊）
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(nestedScroll),
            ) {
                val viewportHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                val focalOffsetPx = (viewportHeightPx * 0.40f).toInt()

                LaunchedEffect(activeLyricIndex, isManualScrolling, focalOffsetPx) {
                    if (!isManualScrolling && activeLyricIndex >= 0 && state.lyrics.lines.isNotEmpty()) {
                        listState.animateScrollToItem(
                            index = activeLyricIndex,
                            scrollOffset = -(focalOffsetPx - with(density) { 40.dp.roundToPx() }).coerceAtLeast(0),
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
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 140.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(state.lyrics.lines, key = { i, l -> "nflrc_${i}_${l.timeMs}" }) { idx, line ->
                                val isSelected = idx == activeLyricIndex
                                val dist = if (activeLyricIndex >= 0) abs(idx - activeLyricIndex) else idx + 1
                                val alpha = when {
                                    isSelected -> 0.98f
                                    dist == 1 -> 0.50f
                                    dist == 2 -> 0.40f
                                    else -> 0.25f
                                }
                                val focalDist = (dist / 4f).coerceIn(0f, 1f)
                                val rowScale by animateFloatAsState(
                                    targetValue = if (isSelected) 1.0f else (1.0f - 0.08f * focalDist),
                                    animationSpec = tween(260),
                                    label = "nflrcScale",
                                )
                                val rowBg by animateColorAsState(
                                    targetValue = if (isSelected) fullCapsuleColor else Color.Transparent,
                                    animationSpec = tween(300),
                                    label = "nflrcBg",
                                )

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                        .graphicsLayer {
                                            scaleX = rowScale
                                            scaleY = rowScale
                                        }
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(rowBg)
                                        .clickable {
                                            userScrollUntilMs = 0L
                                            engine.seekTo(line.timeMs)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                ) {
                                    Text(
                                        text = line.text,
                                        fontFamily = NamidaLexendFont,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 24.sp,
                                        lineHeight = 35.sp,
                                        color = colors.onSurface.copy(alpha = alpha),
                                    )
                                    if (line.translation.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = line.translation,
                                            fontFamily = NamidaLexendFont,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 18.sp,
                                            lineHeight = 26.sp,
                                            color = colors.onSurface.copy(alpha = alpha * 0.78f),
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
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 24.dp),
                        )
                    }
                }

                // 手动滑动后右下角显示 Jump 回到当前行按钮（对齐 lyrics_lrc_parsed_view.dart:1076）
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
                                        index = activeLyricIndex,
                                        scrollOffset = -(focalOffsetPx - with(density) { 40.dp.roundToPx() }).coerceAtLeast(0),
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
private fun NamidaBottomIconButton(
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
