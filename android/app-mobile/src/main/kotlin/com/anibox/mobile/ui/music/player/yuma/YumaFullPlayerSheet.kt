package com.anibox.mobile.ui.music.player.yuma

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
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
import com.anibox.mobile.ui.music.theme.rememberAniBoxMusicGlassColors
import com.anibox.mobile.ui.music.theme.MusicPlayerStyle
import com.anibox.mobile.ui.music.theme.MusicPlayerUiSettings
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaPlayerBgStyle
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.buildYumaPlayerGradientBrush
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.launch
import kotlin.math.abs

private enum class YumaPlayerPane { COVER, LYRICS, QUEUE }

/**
 * 完整 1:1 复刻 `MuwMx/YumaPlayer` 全屏播放器（覆盖全部 4 张官方截图与源码功能）：
 * - 双封面模式自由切换：`Card Cover`（`fullplayer.png`）与 `Full-Bleed` 全幅沉浸模式（`fullplayer2.png`）
 * - 三态动态背景：`Gradient` 四段深邃渐变 / `Blur` 封面模糊暗幕 / `Live` 呼吸流光
 * - `PlayerCoverGlow` 32dp 自适应专辑微光 + 弹簧阻尼左右滑切歌 + 双击封面红心收藏
 * - `PlayerInlineLyricsStrip` 封面下方逐字扫光单行实时歌词（带 `>` 箭头，点击进全屏歌词）
 * - 三种进度条（`Stardust` 48 粒子星尘 / `Pixel` 像素波浪矩阵 / `Standard` 极简条）+ 点阵时间戳 + 音质胶囊
 * - 标志性 88dp 玻璃胶囊主控组 + 底部三件套（`歌词 / Cover·Full-Bleed 药丸 / 队列`）
 * - 完整 3-Tier 景深模糊歌词页（`lyrics_screen.png`）、沉浸队列抽屉页（`queue.png`）与 2×2 Mini-Bento 更多菜单弹窗
 */
@Composable
fun YumaCompletePlayerSheet(
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCollapse: () -> Unit,
    onOpenAudioOutput: () -> Unit = {},
    onSwitchToNamida: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by engine.state.collectAsState()
    val positionMs by engine.positionMs.collectAsState()
    val uiSettings by MusicUiPreferences.settings.collectAsState()
    val localPlaylistsSnap by repository.localPlaylists.state.collectAsState()

    var activePane by remember { mutableStateOf(YumaPlayerPane.COVER) }
    var optionsMenuScreen by remember { mutableStateOf<YumaMenuScreen?>(null) }
    var showAddToPlaylist by remember { mutableStateOf(false) }

    BackHandler {
        when {
            optionsMenuScreen != null -> optionsMenuScreen = null
            activePane != YumaPlayerPane.COVER -> activePane = YumaPlayerPane.COVER
            else -> onCollapse()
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
        label = "yumaVibrant",
    )
    val darkMuted by animateColorAsState(
        targetValue = state.palette.darkMutedColor,
        animationSpec = tween(500),
        label = "yumaDarkMuted",
    )

    val adjustedPosMs = (positionMs + uiSettings.yumaLyricsOffsetMs).coerceAtLeast(0L)
    val activeLyricIndex by remember(state.lyrics, adjustedPosMs) {
        derivedStateOf {
            val lines = state.lyrics.lines
            if (lines.isEmpty()) -1
            else lines.indexOfLast { it.timeMs <= adjustedPosMs + 180L }.coerceAtLeast(0)
        }
    }

    val liveTransition = rememberInfiniteTransition(label = "yumaLiveBg")
    val livePhase by liveTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(7000, easing = LinearEasing), RepeatMode.Reverse),
        label = "yumaLivePhase",
    )

    Box(modifier = modifier.fillMaxSize()) {
        // 背景层（Gradient / Blur / Live）
        when (uiSettings.yumaBgStyle) {
            YumaPlayerBgStyle.GRADIENT -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind { drawRect(buildYumaPlayerGradientBrush(darkMuted, size.height)) },
                )
            }
            YumaPlayerBgStyle.BLUR -> {
                Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0A0A0D))) {
                    YumaCoverImage(
                        repository = repository,
                        coverIdOrUrl = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                            track.coverUrl.ifBlank { track.coverId }
                        } else {
                            track.coverId.ifBlank { track.coverUrl }
                        },
                        sizePx = 220,
                        shape = RoundedCornerShape(0.dp),
                        accentFallback = darkMuted,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(48.dp) else Modifier)
                            .graphicsLayer { alpha = 0.52f; scaleX = 1.15f; scaleY = 1.15f },
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        darkMuted.copy(alpha = 0.55f),
                                        Color(0xCC0A0A0E),
                                        Color(0xEE07070A),
                                    ),
                                ),
                            ),
                    )
                }
            }
            YumaPlayerBgStyle.LIVE -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            drawRect(buildYumaPlayerGradientBrush(darkMuted, size.height, glowTransition = 0.25f))
                            val glowCenter = Offset(
                                x = size.width * (0.25f + 0.5f * livePhase),
                                y = size.height * (0.22f + 0.16f * (1f - livePhase)),
                            )
                            drawCircle(
                                brush = Brush.radialGradient(
                                    listOf(vibrant.copy(alpha = 0.30f), Color.Transparent),
                                    center = glowCenter,
                                    radius = size.width * 0.95f,
                                ),
                                radius = size.width * 0.95f,
                                center = glowCenter,
                            )
                        },
                )
            }
        }

        AnimatedContent(
            targetState = activePane,
            transitionSpec = {
                if (targetState != YumaPlayerPane.COVER && initialState == YumaPlayerPane.COVER) {
                    (slideInVertically(spring(dampingRatio = 0.86f, stiffness = 380f)) { it / 5 } + fadeIn(tween(240))) togetherWith
                        (fadeOut(tween(180)) + scaleOut(targetScale = 0.96f, animationSpec = tween(180)))
                } else if (targetState == YumaPlayerPane.COVER) {
                    (fadeIn(tween(230)) + scaleIn(initialScale = 0.96f, animationSpec = tween(230))) togetherWith
                        (slideOutVertically(tween(200)) { it / 6 } + fadeOut(tween(180)))
                } else {
                    fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                }
            },
            label = "yumaMainPaneSwitch",
        ) { pane ->
            when (pane) {
                YumaPlayerPane.COVER -> {
                    val layout = LocalAniBoxLayout.current
                    if (layout.isLandscapeWide) {
                        YumaLandscapePlayerContent(
                            track = track,
                            isFavorited = track.isFavorite || localPlaylistsSnap.isFavorite(track.guid),
                            state = state,
                            positionMs = positionMs,
                            activeLyricIndex = activeLyricIndex,
                            uiSettings = uiSettings,
                            vibrant = vibrant,
                            darkMuted = darkMuted,
                            repository = repository,
                            engine = engine,
                            onCollapse = onCollapse,
                            onOpenLyrics = { activePane = YumaPlayerPane.LYRICS },
                            onOpenQueue = { activePane = YumaPlayerPane.QUEUE },
                            onOpenOptions = { optionsMenuScreen = it },
                            onOpenAddToPlaylist = { showAddToPlaylist = true },
                        )
                    } else {
                        YumaCoverStage(
                            track = track,
                            isFavorited = track.isFavorite || localPlaylistsSnap.isFavorite(track.guid),
                            state = state,
                            positionMs = positionMs,
                            adjustedPosMs = adjustedPosMs,
                            activeLyricIndex = activeLyricIndex,
                            uiSettings = uiSettings,
                            vibrant = vibrant,
                            darkMuted = darkMuted,
                            repository = repository,
                            engine = engine,
                            onCollapse = onCollapse,
                            onOpenLyrics = { activePane = YumaPlayerPane.LYRICS },
                            onOpenQueue = { activePane = YumaPlayerPane.QUEUE },
                            onOpenOptions = { optionsMenuScreen = it },
                            onOpenAddToPlaylist = { showAddToPlaylist = true },
                            onToggleImmersive = {
                                MusicUiPreferences.update(context) { it.copy(yumaImmersiveMode = !it.yumaImmersiveMode) }
                            },
                        )
                    }
                }

                YumaPlayerPane.LYRICS -> YumaFullLyricsPane(
                    track = track,
                    state = state,
                    positionMs = positionMs,
                    activeLyricIndex = activeLyricIndex,
                    uiSettings = uiSettings,
                    darkMuted = darkMuted,
                    vibrant = vibrant,
                    repository = repository,
                    engine = engine,
                    onCloseLyrics = { activePane = YumaPlayerPane.COVER },
                )

                YumaPlayerPane.QUEUE -> YumaFullQueuePane(
                    track = track,
                    state = state,
                    positionMs = positionMs,
                    uiSettings = uiSettings,
                    vibrant = vibrant,
                    darkMuted = darkMuted,
                    repository = repository,
                    engine = engine,
                    onCloseQueue = { activePane = YumaPlayerPane.COVER },
                    onOpenMenu = { optionsMenuScreen = YumaMenuScreen.SETTINGS },
                )
            }
        }

        // 完整 YumaPlayer 选项菜单（底部抽屉弹簧滑入/收起，暗幕平滑淡入淡出）
        YumaPlayerOptionsOverlay(
            initialScreen = optionsMenuScreen,
            track = track,
            state = state,
            uiSettings = uiSettings,
            vibrant = vibrant,
            darkMuted = darkMuted,
            engine = engine,
            onAddToPlaylist = { showAddToPlaylist = true },
            onSaveOnlineTrack = if (track.source == MusicTrackSource.ONLINE_SERVER) {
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
            onSwitchToNamida = onSwitchToNamida,
            onOpenAudioOutput = onOpenAudioOutput,
            onDismiss = { optionsMenuScreen = null },
        )

        // 深海蓝玻璃「收藏到歌单 / 新建歌单」底部抽屉
        MusicAddToPlaylistSheet(
            track = if (showAddToPlaylist) track else null,
            repository = repository,
            colors = rememberAniBoxMusicGlassColors(isDark = true),
            onDismiss = { showAddToPlaylist = false },
            onFavoriteToggled = { fav -> engine.updateTrackFavoriteLocally(track.guid, fav) },
        )
    }
}

@Composable
private fun YumaCoverStage(
    track: MusicTrack,
    isFavorited: Boolean,
    state: MusicPlaybackState,
    positionMs: Long,
    adjustedPosMs: Long,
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
    onToggleImmersive: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxTensionPx = with(density) { 60.dp.toPx() }
    val snapThresholdPx = with(density) { 80.dp.toPx() }
    val dragOffsetX = remember { Animatable(0f) }
    var accumDrag by remember { mutableFloatStateOf(0f) }
    val isImmersive = uiSettings.yumaImmersiveMode

    val triggerFavorite: () -> Unit = {
        engine.toggleFavoriteCurrent { res ->
            res.onSuccess { fav ->
                AniBoxToast.show(if (fav) "已添加到我喜欢" else "已取消喜欢")
            }.onFailure { err ->
                AniBoxToast.show(err.message ?: "收藏操作失败")
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Full-Bleed 沉浸式模式顶幅全屏封面（平滑淡入/缩放过渡）
        AnimatedVisibility(
            visible = isImmersive,
            enter = fadeIn(tween(260)) + scaleIn(initialScale = 1.04f, animationSpec = tween(280)),
            exit = fadeOut(tween(200)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .pointerInput(track.guid) {
                        detectHorizontalDragGestures(
                            onDragStart = { accumDrag = 0f },
                            onHorizontalDrag = { change, drag ->
                                change.consume()
                                accumDrag += drag
                            },
                            onDragEnd = {
                                if (accumDrag < -snapThresholdPx) engine.skipNext()
                                else if (accumDrag > snapThresholdPx) engine.skipPrevious()
                                accumDrag = 0f
                            },
                        )
                    }
                    .pointerInput(track.guid) {
                        detectTapGestures(onDoubleTap = { triggerFavorite() })
                    },
            ) {
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                        track.coverUrl.ifBlank { track.coverId }
                    } else {
                        track.coverId.ifBlank { track.coverUrl }
                    },
                    sizePx = 960,
                    shape = RoundedCornerShape(0.dp),
                    accentFallback = darkMuted,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0.0f to Color.Black,
                                    0.58f to Color.Black,
                                    0.86f to Color.Black.copy(alpha = 0.25f),
                                    1.0f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 顶栏（对齐 PlayerToolbar.kt：标准卡片模式显示 Now Playing 点阵 + 睡眠定时胶囊 + `⋮` 更多；Full-Bleed 模式仅保留极简左上角收起热区）
            if (!isImmersive) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(horizontal = 12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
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

                    val subtitle = state.queueSourceTitle.ifBlank { track.displayAlbum }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 56.dp),
                    ) {
                        Text(
                            text = "正在播放",
                            fontFamily = YumaDotMatrixFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.62f),
                            maxLines = 1,
                        )
                        MusicMarqueeText(
                            text = subtitle,
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 13.sp,
                            fontFamily = YumaPoppinsFont,
                            fontWeight = FontWeight.Medium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            resetKey = track.guid,
                        )
                    }

                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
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
            } else {
                // Full-Bleed 顶部保持极简轻透收起按钮（不压住封面主体）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .yumaClickable(pressedScale = 0.90f, onClick = onCollapse)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.24f))
                            .border(0.7.dp, Color.White.copy(alpha = 0.12f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "收起",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }

            if (!isImmersive) {
                // 1:1 复刻 YumaPlayer PlayerLayout.kt + FullPlayerCoverSlot.kt + FullPlayerCoverKinematics.kt + PlayerCoverGlow.kt：
                // - 封面保留充足外扩呼吸空间（绝不顶满屏宽或裁切外圈光晕）
                // - 播放/暂停弹簧缩放：isPlaying=1.0f / paused=0.84f（spring dampingRatio=0.55, stiffness=350）
                // - 封面正后方真实封面图 1.04x + RenderEffect(32dp blur + 1.25x 提亮矩阵) 多色弥散光晕 + 播放时呼吸流光外圈动效
                val coverShape = RoundedCornerShape(24.dp)
                val playPauseScale by animateFloatAsState(
                    targetValue = if (state.isPlaying) 1.0f else 0.84f,
                    animationSpec = spring(dampingRatio = 0.55f, stiffness = 350f),
                    label = "yumaCoverPlayPauseScale",
                )
                val glowAlpha by animateFloatAsState(
                    targetValue = if (uiSettings.yumaCoverGlow && state.isPlaying) 0.95f else if (uiSettings.yumaCoverGlow) 0.36f else 0f,
                    animationSpec = tween(420),
                    label = "yumaCoverGlowAlpha",
                )
                val glowAnim = rememberInfiniteTransition(label = "yumaCoverGlowPulse")
                val glowBreath by glowAnim.animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Reverse),
                    label = "yumaGlowBreath",
                )
                val glowOrbit by glowAnim.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(tween(6800, easing = LinearEasing), RepeatMode.Restart),
                    label = "yumaGlowOrbit",
                )

                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    // 按 1:1 视觉比例留出外圈光晕与动效呼吸边距（宽左右各 38dp，高上下各 28dp）
                    val coverSide = minOf(
                        (maxWidth - 76.dp).coerceAtLeast(180.dp),
                        (maxHeight - 56.dp).coerceAtLeast(180.dp),
                    ).coerceAtMost(320.dp)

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
                        // 1:1 复刻 PlayerCoverGlow.kt：封面正后方真实专辑图 + RenderEffect(32dp blur + 1.25x提亮) 绝不裁切
                        val yumaCoverKey = if (track.source == MusicTrackSource.ONLINE_SERVER) {
                            track.coverUrl.ifBlank { track.coverId }
                        } else {
                            track.coverId.ifBlank { track.coverUrl }
                        }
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
                    }
                }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }

            // 1:1 复刻 PlayerInlineLyricsStrip.kt（逐字扫光高亮 + 右侧 `>` 箭头 + 上滑切行动画）
            if (uiSettings.yumaInlineLyrics) {
                val activeLine = state.lyrics.lines.getOrNull(activeLyricIndex)
                val nextStartMs = state.lyrics.lines.getOrNull(activeLyricIndex + 1)?.timeMs
                    ?: ((activeLine?.timeMs ?: 0L) + 4200L)
                val inlineText = activeLine?.text
                    ?: state.lyrics.plainText.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()

                if (inlineText.isNotBlank()) {
                    val lineProg = if (activeLine != null) {
                        val span = (nextStartMs - activeLine.timeMs).coerceAtLeast(600L).toFloat()
                        ((adjustedPosMs - activeLine.timeMs).toFloat() / span).coerceIn(0f, 1f)
                    } else {
                        1f
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .yumaClickable(pressedScale = 0.98f, onClick = onOpenLyrics)
                            .clip(RoundedCornerShape(10.dp))
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        AnimatedContent(
                            targetState = inlineText,
                            transitionSpec = {
                                (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 3 }) togetherWith
                                    (fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 3 })
                            },
                            label = "yumaInlineLyric",
                            modifier = Modifier.weight(1f, fill = false),
                        ) { lineStr ->
                            val lit = (lineStr.length * lineProg).toInt().coerceIn(1, lineStr.length)
                            val annotated = buildAnnotatedString {
                                withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.SemiBold)) {
                                    append(lineStr.substring(0, lit))
                                }
                                if (lit < lineStr.length) {
                                    withStyle(SpanStyle(color = Color.White.copy(alpha = 0.45f), fontWeight = FontWeight.Medium)) {
                                        append(lineStr.substring(lit))
                                    }
                                }
                            }
                            Text(
                                text = annotated,
                                fontFamily = YumaPoppinsFont,
                                fontSize = 14.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "打开全屏歌词",
                            tint = Color.White.copy(alpha = 0.72f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // 元信息行（1:1 复刻 PlayerMetadata.kt：22sp 点阵歌名 + 16sp 歌手 + 48dp 红心 + Full-Bleed 模式右侧 `⋮` 更多按钮）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    MusicMarqueeText(
                        text = track.displayTitle,
                        color = Color.White,
                        fontSize = 22.sp,
                        fontFamily = YumaDotMatrixFont,
                        fontWeight = FontWeight.Bold,
                        resetKey = track.guid,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    MusicMarqueeText(
                        text = track.displayArtist,
                        color = Color(0xF2FFFFFF),
                        fontSize = 16.sp,
                        fontFamily = YumaPoppinsFont,
                        resetKey = track.guid,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .yumaClickable(pressedScale = 0.86f, onClick = onOpenAddToPlaylist)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlaylistAdd,
                            contentDescription = "收藏到歌单",
                            tint = Color.White.copy(alpha = 0.76f),
                            modifier = Modifier.size(25.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .yumaClickable(pressedScale = 0.85f, onClick = triggerFavorite)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isFavorited) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "收藏",
                            tint = if (isFavorited) Color(0xFFFF5C8A) else Color.White.copy(alpha = 0.62f),
                            modifier = Modifier.size(29.dp),
                        )
                    }
                    if (isImmersive) {
                        Box(
                            modifier = Modifier
                                .padding(start = 2.dp)
                                .size(44.dp)
                                .yumaClickable(pressedScale = 0.85f) { onOpenOptions(YumaMenuScreen.SETTINGS) }
                                .clip(CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "更多选项",
                                tint = Color.White.copy(alpha = 0.88f),
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }

            if (!state.errorMessage.isNullOrBlank()) {
                Text(
                    text = state.errorMessage,
                    fontFamily = YumaPoppinsFont,
                    fontSize = 11.sp,
                    color = Color(0xFFFF8A96),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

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
                showSleepBadgeInline = isImmersive,
                onSeek = { engine.seekTo(it) },
                onBadgeClick = { onOpenOptions(YumaMenuScreen.DETAILS) },
                onSleepBadgeClick = { onOpenOptions(YumaMenuScreen.SLEEP_TIMER) },
            )

            Spacer(modifier = Modifier.height(10.dp))

            YumaTransportControlsCapsule(
                state = state,
                vibrant = vibrant,
                engine = engine,
            )

            Spacer(modifier = Modifier.height(10.dp))

            // 底部三件套（1:1 复刻 PlayerBottomBar.kt：歌词 | Cover/Immersive 模式切换药丸 | 播放队列）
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
                        modifier = Modifier.size(27.dp),
                    )
                }

                // 中央 Cover 药丸：点击一键切换 Card Cover ↔ Full-Bleed 沉浸式封面（对应 fullplayer.png vs fullplayer2.png）
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .yumaClickable(pressedScale = 0.94f, onClick = onToggleImmersive)
                        .clip(RoundedCornerShape(50))
                        .background(if (isImmersive) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.26f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(50))
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = if (isImmersive) "全幅" else "卡片",
                        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                        label = "yumaModeChip",
                    ) { lbl ->
                        Text(
                            text = lbl,
                            fontFamily = YumaPoppinsFont,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = if (isImmersive) 0.95f else 0.82f),
                        )
                    }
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
                        modifier = Modifier.size(27.dp),
                    )
                }
            }
        }
    }
}

/**
 * 1:1 复刻 YumaPlayer `PlayerTransportControls.kt` 标志性 88dp 玻璃胶囊主控组。
 */
@Composable
internal fun YumaTransportControlsCapsule(
    state: MusicPlaybackState,
    vibrant: Color,
    engine: MusicPlaybackEngine,
    modifier: Modifier = Modifier,
) {
    val isShuffle = state.playMode == MusicPlayMode.SHUFFLE
    val isRepeatOne = state.playMode == MusicPlayMode.SINGLE_LOOP

    Row(
        modifier = modifier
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
                            listOf(vibrant.copy(alpha = 0.20f), vibrant.copy(alpha = 0.08f)),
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

            val playIconTint = if (vibrant.luminance() > 0.36f) Color(0xFF121212) else Color.White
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
                    tint = playIconTint,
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
 * 1:1 复刻 `MuwMx/YumaPlayer` 的 `PlayerCoverGlow.kt`（lines 53-175）：
 * - 在封面正后方渲染同一张低清专辑封面纹理（`sizePx = 120`），内缩 `6.dp`、`RoundedCornerShape(26.dp)`
 * - Android 12+ 使用原生 `RenderEffect.createChainEffect(createBlurEffect(32.dp, CLAMP), createColorFilterEffect(1.25x 提亮矩阵))`
 * - `scaleX/Y = 1.04f` 叠加播放期轻微呼吸脉动（`+0.045f`），不裁切边界让封面边缘色彩向四周自然溢彩，同时沿圆角边缘描一层柔化呼吸流光圈
 */
@Composable
internal fun YumaCoverGlowBackdrop(
    repository: MusicRepository,
    coverIdOrUrl: String?,
    vibrant: Color,
    darkMuted: Color,
    isPlaying: Boolean,
    glowAlpha: Float,
    breath: Float,
    orbitDeg: Float,
    coverSide: androidx.compose.ui.unit.Dp,
) {
    val density = LocalDensity.current
    val blurRadiusPx = remember(density) { with(density) { 32.dp.toPx() } }
    val glowRenderEffect = remember(blurRadiusPx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val blur = android.graphics.RenderEffect.createBlurEffect(
                blurRadiusPx,
                blurRadiusPx,
                android.graphics.Shader.TileMode.DECAL,
            )
            val brighten = android.graphics.RenderEffect.createColorFilterEffect(
                android.graphics.ColorMatrixColorFilter(
                    floatArrayOf(
                        1.25f, 0f, 0f, 0f, 0f,
                        0f, 1.25f, 0f, 0f, 0f,
                        0f, 0f, 1.25f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
            android.graphics.RenderEffect.createChainEffect(blur, brighten).asComposeRenderEffect()
        } else {
            null
        }
    }
    val glowShape = remember { RoundedCornerShape(26.dp) }
    val pulseScale = if (isPlaying) 1.04f + 0.055f * breath else 1.01f
    val pulseAlpha = if (isPlaying) (glowAlpha * (0.86f + 0.14f * breath)).coerceIn(0f, 1f) else glowAlpha
    val canvasSide = coverSide + 88.dp

    Box(
        modifier = Modifier.requiredSize(canvasSide),
        contentAlignment = Alignment.Center,
    ) {
        // 1:1 复刻 PlayerCoverGlow.kt：纯真彩专辑封面 32dp 模糊 + 1.25x 提亮无界弥散光晕（无生硬细线框，随播放轻柔呼吸脉动）
        if (glowRenderEffect != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        renderEffect = glowRenderEffect
                        alpha = pulseAlpha
                        clip = false
                    },
                contentAlignment = Alignment.Center,
            ) {
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = coverIdOrUrl,
                    sizePx = 120,
                    shape = glowShape,
                    accentFallback = vibrant,
                    modifier = Modifier
                        .size(coverSide)
                        .graphicsLayer {
                            scaleX = pulseScale
                            scaleY = pulseScale
                        }
                        .padding(6.dp),
                )
            }
        } else {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = coverSide.toPx() * (0.70f + 0.07f * breath)
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to vibrant.copy(alpha = 0.54f * pulseAlpha),
                        0.58f to darkMuted.copy(alpha = 0.24f * pulseAlpha),
                        1.0f to Color.Transparent,
                        radius = r,
                    ),
                    radius = r,
                )
            }
        }
    }
}
