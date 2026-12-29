package com.anibox.mobile.ui.music.player.yuma

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.music.playback.MusicPlaybackState
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.components.MusicMarqueeText
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.YumaPlayingWaveIndicator
import com.anibox.mobile.ui.music.components.formatMusicDuration
import com.anibox.mobile.ui.music.theme.MusicPlayerUiSettings
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaLyricsFont
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 1:1 复刻 YumaPlayer `lyrics_screen.png` + `PlayerOverlaySheet.kt` + `LyricsHeader.kt` + `LyricsContentCard.kt` + `YumaKaraokeView.kt` + `YumaLyricsStyle.kt`：
 * - 顶部 64dp 高 24dp 圆角悬浮胶囊 `OverlayCapsuleShell`（左收起 + 40dp 持续 15s 旋转圆形封面 + 滚动歌名/歌手 + 右侧 `⋮` 歌词选项菜单）
 * - 胶囊正下方 `PlayerOverlaySheet` 的 `RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)` 透明玻璃边容器（顶部弧形玻璃反光边）
 * - 主体严格按 `YumaLyricsStyle.kt`：`anchorRatio = 0.37f`、`baseFontSizeSp = 26f`、`lineHeightMultiplier = 1.333f`、`horizontalPaddingDp = 16f`、`restScale = 0.95f`（左对齐 `TransformOrigin(0f, 0.5f)`）、未唱 `dimAlpha = 0.30f` + 逐字发光扫光、非活跃行按 `VisualTokens` 阶梯景深模糊（`0.35 / 0.67 / 1.0 × 4.dp` RenderEffect）、手动滚动暂停自动跟随并浮现 `恢复自动滚动` 胶囊
 * - 底部完整还原 `LyricsContentCard.kt` 悬浮 `32dp` 圆角毛玻璃播放控制岛（内含 `YumaFullSeekBar` + 上一首 `36dp` + `68dp` 主色实心圆大播放键 + 下一首 `36dp`，可在菜单中开关）
 */
@Composable
fun YumaFullLyricsPane(
    track: MusicTrack,
    state: MusicPlaybackState,
    positionMs: Long,
    activeLyricIndex: Int,
    uiSettings: MusicPlayerUiSettings,
    darkMuted: Color,
    vibrant: Color,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCloseLyrics: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val rotation = remember { Animatable(0f) }
    var showLyricsMenu by remember { mutableStateOf(false) }
    var userScrollUntilMs by remember(track.guid) { mutableLongStateOf(0L) }
    val isAutoscrollPaused = userScrollUntilMs > 0L

    LaunchedEffect(userScrollUntilMs) {
        if (userScrollUntilMs <= 0L) return@LaunchedEffect
        val remain = userScrollUntilMs - System.currentTimeMillis()
        if (remain > 0L) delay(remain)
        userScrollUntilMs = 0L
    }

    LaunchedEffect(state.isPlaying) {
        if (state.isPlaying) {
            while (true) {
                rotation.animateTo(rotation.value + 360f, tween(15_000, easing = LinearEasing))
            }
        }
    }

    val nestedScrollConnection = remember(track.guid) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    userScrollUntilMs = System.currentTimeMillis() + 8_000L
                }
                return Offset.Zero
            }
        }
    }

    val animatedAccent by animateColorAsState(
        targetValue = vibrant,
        animationSpec = tween(500),
        label = "yumaLyricsAccent",
    )
    val sheetShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
    val showBottomControls = uiSettings.yumaLyricsShowControls
    val bottomIslandReserveDp = if (showBottomControls) 164.dp else 44.dp

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // 1. 顶部 OverlayCapsuleShell（1:1 对齐 LyricsHeader.kt：64dp 高、24dp 圆角、旋转 40dp 圆形封面）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = YumaDimens.LyricsCapsuleHorizontalPadding, vertical = 10.dp)
                    .height(YumaDimens.LyricsCapsuleHeight)
                    .clip(RoundedCornerShape(YumaDimens.LyricsCapsuleRadius))
                    .background(darkMuted.copy(alpha = 0.92f))
                    .border(
                        width = 0.8.dp,
                        brush = Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.05f)),
                        ),
                        shape = RoundedCornerShape(YumaDimens.LyricsCapsuleRadius),
                    )
                    .padding(horizontal = 12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .yumaClickable(pressedScale = 0.92f, onClick = onCloseLyrics)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "返回封面",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = if (track.source == com.anibox.core.model.MusicTrackSource.ONLINE_SERVER) {
                        track.coverUrl.ifBlank { track.coverId }
                    } else {
                        track.coverId.ifBlank { track.coverUrl }
                    },
                    sizePx = 180,
                    shape = CircleShape,
                    modifier = Modifier
                        .size(40.dp)
                        .graphicsLayer { rotationZ = rotation.value },
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    MusicMarqueeText(
                        text = track.displayTitle,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontFamily = YumaPoppinsFont,
                        fontWeight = FontWeight.Bold,
                        resetKey = track.guid,
                    )
                    MusicMarqueeText(
                        text = track.displayArtist,
                        color = Color(0xD9FFFFFF),
                        fontSize = 12.sp,
                        fontFamily = YumaPoppinsFont,
                        resetKey = track.guid,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .yumaClickable(pressedScale = 0.92f) { showLyricsMenu = !showLyricsMenu }
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "歌词选项",
                        tint = Color.White,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }

            // 2. 1:1 复刻 PlayerOverlaySheet（topStart/topEnd = 32dp 透明弧形玻璃顶边，见 lyrics_screen.png 顶部细弧反光）
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(sheetShape)
                    .border(
                        width = 0.9.dp,
                        brush = Brush.verticalGradient(
                            0.0f to Color.White.copy(alpha = 0.22f),
                            0.12f to Color.White.copy(alpha = 0.06f),
                            1.0f to Color.Transparent,
                        ),
                        shape = sheetShape,
                    )
                    .nestedScroll(nestedScrollConnection),
            ) {
                val viewportHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                // YumaLyricsStyle.kt VisualTokens.anchorRatio = 0.37f
                val anchorOffsetPx = (viewportHeightPx * 0.37f).toInt()
                val topFadeFrac = (with(density) { 40.dp.toPx() } / viewportHeightPx).coerceIn(0.04f, 0.16f)
                val bottomFadeFrac = (with(density) { (if (showBottomControls) 168.dp else 56.dp).toPx() } / viewportHeightPx).coerceIn(0.08f, 0.32f)

                LaunchedEffect(activeLyricIndex, isAutoscrollPaused, anchorOffsetPx) {
                    if (!isAutoscrollPaused && activeLyricIndex >= 0 && state.lyrics.lines.isNotEmpty()) {
                        listState.animateScrollToItem(
                            index = activeLyricIndex,
                            scrollOffset = -(anchorOffsetPx - with(density) { 64.dp.roundToPx() }).coerceAtLeast(0),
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
                                    topFadeFrac to Color.Black,
                                    (1f - bottomFadeFrac) to Color.Black,
                                    1.0f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                ) {
                    when {
                        state.lyricsLoading -> {
                            CircularProgressIndicator(
                                color = animatedAccent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.align(Alignment.Center).size(26.dp),
                            )
                        }
                        state.lyrics.synced && state.lyrics.lines.isNotEmpty() -> {
                            val adjustedPosMs = (positionMs + uiSettings.yumaLyricsOffsetMs).coerceAtLeast(0L)
                            val textAlign = if (uiSettings.yumaLyricsCentered) TextAlign.Center else TextAlign.Start
                            val colAlign = if (uiSettings.yumaLyricsCentered) Alignment.CenterHorizontally else Alignment.Start
                            val scaleOrigin = if (uiSettings.yumaLyricsCentered) TransformOrigin(0.5f, 0.5f) else TransformOrigin(0f, 0.5f)

                            LazyColumn(
                                state = listState,
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 28.dp,
                                    bottom = bottomIslandReserveDp + 80.dp,
                                ),
                                verticalArrangement = Arrangement.spacedBy(18.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                itemsIndexed(state.lyrics.lines, key = { i, l -> "ylrc_${i}_${l.timeMs}" }) { idx, line ->
                                    val dist = if (activeLyricIndex >= 0) abs(idx - activeLyricIndex) else idx + 1
                                    val isCurrent = idx == activeLyricIndex
                                    // 严格对齐 YumaLyricsStyle.kt VisualTokens.past / upcoming + dimAlpha(0.30f)
                                    val blurFraction = when {
                                        isCurrent || isAutoscrollPaused || !uiSettings.yumaLyricsBlur -> 0f
                                        dist == 1 -> 0.35f
                                        dist == 2 -> 0.67f
                                        else -> 1.0f
                                    }
                                    val targetBlurDp = 4.0f * blurFraction
                                    val animBlurDp by animateFloatAsState(
                                        targetValue = targetBlurDp,
                                        animationSpec = tween(200),
                                        label = "ylrcBlur",
                                    )
                                    val targetLineAlpha = when {
                                        isCurrent || isAutoscrollPaused -> 1.0f
                                        dist == 1 -> 0.52f
                                        dist == 2 -> 0.36f
                                        else -> 0.24f
                                    }
                                    val lineAlpha by animateFloatAsState(
                                        targetValue = targetLineAlpha,
                                        animationSpec = tween(200),
                                        label = "ylrcAlpha",
                                    )
                                    // MotionTokens: restScale = 0.95f, activeScale = 1.0f
                                    val lineScale by animateFloatAsState(
                                        targetValue = if (isCurrent) 1.0f else 0.95f,
                                        animationSpec = tween(166),
                                        label = "ylrcScale",
                                    )

                                    val nextStartMs = state.lyrics.lines.getOrNull(idx + 1)?.timeMs ?: (line.timeMs + 4200L)
                                    val lineProgress = if (isCurrent) {
                                        val span = (nextStartMs - line.timeMs).coerceAtLeast(600L).toFloat()
                                        ((adjustedPosMs - line.timeMs).toFloat() / span).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }

                                    Column(
                                        horizontalAlignment = colAlign,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .graphicsLayer {
                                                scaleX = lineScale
                                                scaleY = lineScale
                                                transformOrigin = scaleOrigin
                                                alpha = lineAlpha
                                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && animBlurDp > 0.25f) {
                                                    val px = animBlurDp.dp.toPx()
                                                    renderEffect = android.graphics.RenderEffect.createBlurEffect(
                                                        px,
                                                        px,
                                                        android.graphics.Shader.TileMode.DECAL,
                                                    ).asComposeRenderEffect()
                                                }
                                            }
                                            .clip(RoundedCornerShape(12.dp))
                                            .yumaClickable(pressedScale = 0.98f) {
                                                userScrollUntilMs = 0L
                                                engine.seekTo(line.timeMs)
                                            }
                                            .padding(vertical = 4.dp),
                                    ) {
                                        // 1:1 对齐 YumaLyricsStyle.kt: baseFontSizeSp = 26f, lineHeightMultiplier = 1.333f
                                        if (isCurrent && line.text.isNotEmpty()) {
                                            val litCount = (line.text.length * lineProgress).toInt().coerceIn(1, line.text.length)
                                            val annotated = buildAnnotatedString {
                                                withStyle(
                                                    SpanStyle(
                                                        color = Color.White,
                                                        shadow = Shadow(
                                                            color = Color.White.copy(alpha = 0.45f),
                                                            offset = Offset.Zero,
                                                            blurRadius = 12f,
                                                        ),
                                                    ),
                                                ) {
                                                    append(line.text.substring(0, litCount))
                                                }
                                                if (litCount < line.text.length) {
                                                    withStyle(SpanStyle(color = Color.White.copy(alpha = 0.30f))) {
                                                        append(line.text.substring(litCount))
                                                    }
                                                }
                                            }
                                            Text(
                                                text = annotated,
                                                style = TextStyle(
                                                    fontFamily = YumaLyricsFont,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 26.sp,
                                                    lineHeight = 34.6.sp,
                                                    textAlign = textAlign,
                                                ),
                                            )
                                        } else {
                                            Text(
                                                text = line.text,
                                                fontFamily = YumaLyricsFont,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 26.sp,
                                                lineHeight = 34.6.sp,
                                                color = Color.White.copy(alpha = if (isAutoscrollPaused) 0.85f else 0.78f),
                                                textAlign = textAlign,
                                            )
                                        }

                                        // 副行/翻译严格对齐 lyrics_screen.png & VisualTokens（translationScale = 2/3 ≈ 17.3sp）
                                        if (uiSettings.yumaLyricsTranslation && line.translation.isNotBlank()) {
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text = line.translation,
                                                fontFamily = YumaLyricsFont,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 17.sp,
                                                lineHeight = 23.sp,
                                                color = Color.White.copy(alpha = if (isCurrent) 0.78f else 0.60f),
                                                textAlign = textAlign,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        state.lyrics.plainText.isNotBlank() -> {
                            LazyColumn(
                                contentPadding = PaddingValues(
                                    start = 18.dp,
                                    end = 18.dp,
                                    top = 28.dp,
                                    bottom = bottomIslandReserveDp + 24.dp,
                                ),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                item {
                                    Text(
                                        text = state.lyrics.plainText,
                                        fontFamily = YumaLyricsFont,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 22.sp,
                                        lineHeight = 34.sp,
                                        color = Color.White.copy(alpha = 0.86f),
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

                // 3. 1:1 复刻 YumaKaraokeView.kt lines 482-532：手动滚动时底部浮现恢复自动滚动胶囊
                androidx.compose.animation.AnimatedVisibility(
                    visible = isAutoscrollPaused && state.lyrics.lines.isNotEmpty(),
                    enter = fadeIn() + slideInVertically { it / 2 },
                    exit = fadeOut() + slideOutVertically { it / 2 },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (showBottomControls) 168.dp else 20.dp),
                ) {
                    Surface(
                        onClick = {
                            userScrollUntilMs = 0L
                            if (activeLyricIndex >= 0) {
                                scope.launch {
                                    listState.animateScrollToItem(
                                        index = activeLyricIndex,
                                        scrollOffset = -(anchorOffsetPx - with(density) { 64.dp.roundToPx() }).coerceAtLeast(0),
                                    )
                                }
                            }
                        },
                        shape = CircleShape,
                        color = Color(0xEB22212B),
                        contentColor = Color.White,
                        shadowElevation = 6.dp,
                    ) {
                        Text(
                            text = "恢复自动滚动",
                            fontFamily = YumaPoppinsFont,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                        )
                    }
                }

                // 4. 1:1 复刻 LyricsContentCard.kt lines 107-278：底部悬浮 32dp 圆角毛玻璃播放控制岛
                if (showBottomControls) {
                    val islandShape = RoundedCornerShape(32.dp)
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 20.dp, vertical = 14.dp)
                            .fillMaxWidth()
                            .clip(islandShape)
                            .background(animatedAccent.copy(alpha = 0.14f))
                            .background(darkMuted.copy(alpha = 0.58f))
                            .border(
                                width = 0.9.dp,
                                brush = Brush.verticalGradient(
                                    listOf(animatedAccent.copy(alpha = 0.24f), animatedAccent.copy(alpha = 0.08f)),
                                ),
                                shape = islandShape,
                            )
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            YumaFullSeekBar(
                                positionMs = positionMs,
                                durationMs = state.durationMs.takeIf { it > 0L } ?: track.durationMs,
                                accentColor = animatedAccent,
                                isPlaying = state.isPlaying,
                                sliderStyle = uiSettings.yumaSliderStyle,
                                showCodecBadge = false,
                                codecBadge = "",
                                sleepTimerRemainingSeconds = null,
                                sleepAfterCurrentTrack = false,
                                showSleepBadgeInline = false,
                                onSeek = { engine.seekTo(it) },
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .yumaClickable(pressedScale = 0.90f) { engine.skipPrevious() }
                                        .clip(CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SkipPrevious,
                                        contentDescription = "上一首",
                                        tint = Color.White,
                                        modifier = Modifier.size(36.dp),
                                    )
                                }

                                val islandIconTint = if (animatedAccent.luminance() > 0.36f) Color(0xFF121212) else Color.White
                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .yumaClickable(pressedScale = 0.92f) { engine.togglePlayPause() }
                                        .clip(CircleShape)
                                        .drawBehind { drawCircle(animatedAccent) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (state.isBuffering) {
                                        CircularProgressIndicator(
                                            color = islandIconTint,
                                            strokeWidth = 2.6.dp,
                                            modifier = Modifier.size(34.dp),
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                            contentDescription = if (state.isPlaying) "暂停" else "播放",
                                            tint = islandIconTint,
                                            modifier = Modifier.size(44.dp),
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .yumaClickable(pressedScale = 0.90f) { engine.skipNext() }
                                        .clip(CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SkipNext,
                                        contentDescription = "下一首",
                                        tint = Color.White,
                                        modifier = Modifier.size(36.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 顶部浮现歌词定制浮卡（对应 LyricsOptionsMenu.kt，含底部播放控制岛开关）
        AnimatedVisibility(
            visible = showLyricsMenu,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 82.dp, end = 20.dp),
        ) {
            Column(
                modifier = Modifier
                    .width(256.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xF21A1922))
                    .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(20.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("景深模糊", fontFamily = YumaPoppinsFont, fontSize = 13.sp, color = Color.White, modifier = Modifier.weight(1f))
                    Switch(
                        checked = uiSettings.yumaLyricsBlur,
                        onCheckedChange = { v -> MusicUiPreferences.update(context) { it.copy(yumaLyricsBlur = v) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = animatedAccent, checkedThumbColor = Color(0xFF141416)),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("双语翻译", fontFamily = YumaPoppinsFont, fontSize = 13.sp, color = Color.White, modifier = Modifier.weight(1f))
                    Switch(
                        checked = uiSettings.yumaLyricsTranslation,
                        onCheckedChange = { v -> MusicUiPreferences.update(context) { it.copy(yumaLyricsTranslation = v) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = animatedAccent, checkedThumbColor = Color(0xFF141416)),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("居中排版", fontFamily = YumaPoppinsFont, fontSize = 13.sp, color = Color.White, modifier = Modifier.weight(1f))
                    Switch(
                        checked = uiSettings.yumaLyricsCentered,
                        onCheckedChange = { v -> MusicUiPreferences.update(context) { it.copy(yumaLyricsCentered = v) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = animatedAccent, checkedThumbColor = Color(0xFF141416)),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("底部播放控制岛", fontFamily = YumaPoppinsFont, fontSize = 13.sp, color = Color.White, modifier = Modifier.weight(1f))
                    Switch(
                        checked = uiSettings.yumaLyricsShowControls,
                        onCheckedChange = { v -> MusicUiPreferences.update(context) { it.copy(yumaLyricsShowControls = v) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = animatedAccent, checkedThumbColor = Color(0xFF141416)),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "同步 ${if (uiSettings.yumaLyricsOffsetMs >= 0) "+" else ""}${uiSettings.yumaLyricsOffsetMs / 1000f}s",
                        fontFamily = YumaDotMatrixFont,
                        fontSize = 11.sp,
                        color = animatedAccent,
                        modifier = Modifier.weight(1f),
                    )
                    listOf("-0.5" to -500, "0" to 0, "+0.5" to 500).forEach { (lbl, delta) ->
                        Box(
                            modifier = Modifier
                                .yumaClickable {
                                    MusicUiPreferences.update(context) {
                                        it.copy(yumaLyricsOffsetMs = if (delta == 0) 0 else (it.yumaLyricsOffsetMs + delta).coerceIn(-5000, 5000))
                                    }
                                }
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.12f))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(lbl, fontFamily = YumaPoppinsFont, fontSize = 11.sp, color = Color.White)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 1:1 复刻 YumaPlayer `queue.png` + `PlayerQueueLayer.kt` + `PlayerOverlaySheet.kt` + `QueueItem.kt`：
 * - 上半部：全幅沉浸封面渐隐背景 + 顶部 Now Playing 点阵栏 + 左下大号歌名/歌手 + 进度条 + 88dp 玻璃胶囊主控组
 * - 下半部：`topStart/topEnd = 32dp` 顶部微亮玻璃描边抽屉 + 居中 `36dp x 10dp` 弯曲 `⌄` 拖动手柄 + 左滑移出队列 + 右侧 `=` 排序句柄
 */
@Composable
fun YumaFullQueuePane(
    track: MusicTrack,
    state: MusicPlaybackState,
    positionMs: Long,
    uiSettings: MusicPlayerUiSettings,
    vibrant: Color,
    darkMuted: Color,
    repository: MusicRepository,
    engine: MusicPlaybackEngine,
    onCloseQueue: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    val listState = rememberLazyListState()
    var expandedReorderIdx by remember { mutableIntStateOf(-1) }

    LaunchedEffect(state.currentIndex) {
        if (state.currentIndex in state.queue.indices) {
            listState.scrollToItem((state.currentIndex - 1).coerceAtLeast(0))
        }
    }

    val layout = LocalAniBoxLayout.current
    val isLandscape = layout.isLandscapeWide

    Box(modifier = Modifier.fillMaxSize()) {
        // 顶部全幅沉浸渐隐封面（精确对应 queue.png 上半部；横屏/车机下收紧高度让队列列表完整可见）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isLandscape) 180.dp else 410.dp),
        ) {
            YumaCoverImage(
                repository = repository,
                coverIdOrUrl = if (track.source == com.anibox.core.model.MusicTrackSource.ONLINE_SERVER) {
                    track.coverUrl.ifBlank { track.coverId }
                } else {
                    track.coverId.ifBlank { track.coverUrl }
                },
                sizePx = 720,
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
                                0.52f to Color.Black,
                                0.85f to Color.Black.copy(alpha = 0.25f),
                                1.0f to Color.Transparent,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    },
            )
            // 顶部柔暗衬托
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(100.dp)
                    .background(
                        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)),
                    ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // 顶栏（左收起 + 居中 Now Playing 点阵 + 右侧更多）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .padding(horizontal = 12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .yumaClickable(pressedScale = 0.90f, onClick = onCloseQueue)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.KeyboardArrowDown, "收起队列", tint = Color.White, modifier = Modifier.size(24.dp))
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = "正在播放",
                        fontFamily = YumaDotMatrixFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.5.sp,
                        color = Color.White.copy(alpha = 0.68f),
                    )
                    Text(
                        text = state.queueSourceTitle.ifBlank { track.displayAlbum },
                        fontFamily = YumaPoppinsFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.5.sp,
                        color = Color.White.copy(alpha = 0.92f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .yumaClickable(pressedScale = 0.90f, onClick = onOpenMenu)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.MoreVert, "更多选项", tint = Color.White, modifier = Modifier.size(21.dp))
                }
            }

            Spacer(modifier = Modifier.height(if (isLandscape) 6.dp else 78.dp))

            // 封面左下歌名 + 歌手（对齐 queue.png，支持无限跑马灯）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
            ) {
                MusicMarqueeText(
                    text = track.displayTitle,
                    color = Color.White,
                    fontSize = if (isLandscape) 18.sp else 21.sp,
                    fontFamily = YumaDotMatrixFont,
                    fontWeight = FontWeight.Bold,
                    resetKey = track.guid,
                )
                MusicMarqueeText(
                    text = track.displayArtist,
                    color = Color.White.copy(alpha = 0.86f),
                    fontSize = if (isLandscape) 13.sp else 14.5.sp,
                    fontFamily = YumaPoppinsFont,
                    resetKey = track.guid,
                )
            }

            if (!isLandscape) {
                Spacer(modifier = Modifier.height(6.dp))

                YumaFullSeekBar(
                    positionMs = positionMs,
                    durationMs = state.durationMs.takeIf { it > 0L } ?: track.durationMs,
                    accentColor = vibrant,
                    isPlaying = state.isPlaying,
                    sliderStyle = uiSettings.yumaSliderStyle,
                    showCodecBadge = false,
                    codecBadge = "",
                    sleepTimerRemainingSeconds = null,
                    sleepAfterCurrentTrack = false,
                    showSleepBadgeInline = false,
                    onSeek = { engine.seekTo(it) },
                )

                Spacer(modifier = Modifier.height(10.dp))

                YumaTransportControlsCapsule(
                    state = state,
                    vibrant = vibrant,
                    engine = engine,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }

            Spacer(modifier = Modifier.height(if (isLandscape) 10.dp else 16.dp))

            // 下半部 32dp 圆角顶部玻璃描边队列抽屉（1:1 复刻 PlayerOverlaySheet.kt + queue.png）
            val sheetShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(sheetShape)
                    .background(darkMuted.copy(alpha = 0.56f), sheetShape)
                    .border(
                        width = 0.8.dp,
                        brush = Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.03f)),
                        ),
                        shape = sheetShape,
                    ),
            ) {
                // 居中弯曲折线 ⌄ 拖动手柄 + 右侧快捷操作
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(32.dp)
                        .yumaClickable(pressedScale = 0.98f, onClick = onCloseQueue)
                        .padding(horizontal = 16.dp),
                ) {
                    val handlePath = remember { Path() }
                    Canvas(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(width = 36.dp, height = 10.dp),
                    ) {
                        val sw = 3.6.dp.toPx()
                        val half = sw * 0.5f
                        val midY = size.height * 0.72f
                        val edgeY = size.height * 0.28f
                        handlePath.reset()
                        handlePath.moveTo(half, edgeY)
                        handlePath.lineTo(size.width * 0.5f, midY)
                        handlePath.lineTo(size.width - half, edgeY)
                        drawPath(
                            path = handlePath,
                            color = Color.White.copy(alpha = 0.44f),
                            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                    Text(
                        text = "队列 ${state.queue.size}",
                        fontFamily = YumaPoppinsFont,
                        fontSize = 11.sp,
                        color = Color.White.copy(alpha = 0.55f),
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "打乱队列",
                            tint = Color.White.copy(alpha = 0.62f),
                            modifier = Modifier
                                .size(18.dp)
                                .yumaClickable {
                                    engine.shuffleRemainingQueue()
                                    AniBoxToast.show("已打乱后续队列")
                                },
                        )
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "清空后续",
                            tint = Color.White.copy(alpha = 0.62f),
                            modifier = Modifier
                                .size(18.dp)
                                .yumaClickable {
                                    engine.clearUpNext()
                                    AniBoxToast.show("已清空后续队列")
                                },
                        )
                    }
                }

                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(state.queue, key = { i, t -> "yq_${i}_${t.guid}" }) { idx, item ->
                        val isCurrent = idx == state.currentIndex
                        YumaQueueRowItem(
                            item = item,
                            index = idx,
                            totalCount = state.queue.size,
                            isCurrent = isCurrent,
                            isPlaying = state.isPlaying,
                            showReorderControls = expandedReorderIdx == idx,
                            vibrant = vibrant,
                            repository = repository,
                            onPlay = { engine.jumpToQueueIndex(idx) },
                            onRemove = { engine.removeQueueItem(idx) },
                            onToggleReorder = { expandedReorderIdx = if (expandedReorderIdx == idx) -1 else idx },
                            onMoveUp = {
                                if (idx > 0) {
                                    engine.moveQueueItem(idx, idx - 1)
                                    expandedReorderIdx = idx - 1
                                }
                            },
                            onMoveDown = {
                                if (idx < state.queue.lastIndex) {
                                    engine.moveQueueItem(idx, idx + 1)
                                    expandedReorderIdx = idx + 1
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun YumaQueueRowItem(
    item: MusicTrack,
    index: Int,
    totalCount: Int,
    isCurrent: Boolean,
    isPlaying: Boolean,
    showReorderControls: Boolean,
    vibrant: Color,
    repository: MusicRepository,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
    onToggleReorder: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val swipeOffset = remember(item.guid, index) { Animatable(0f) }

    Box(modifier = Modifier.fillMaxWidth()) {
        if (swipeOffset.value < -8f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x66E5484D))
                    .padding(end = 18.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "移除",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = swipeOffset.value }
                .pointerInput(item.guid, index) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, drag ->
                            change.consume()
                            scope.launch {
                                val next = (swipeOffset.value + drag).coerceIn(-220f, 0f)
                                swipeOffset.snapTo(next)
                            }
                        },
                        onDragEnd = {
                            scope.launch {
                                if (swipeOffset.value < -130f) {
                                    onRemove()
                                    swipeOffset.snapTo(0f)
                                } else {
                                    swipeOffset.animateTo(0f, tween(180))
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch { swipeOffset.animateTo(0f, tween(180)) }
                        },
                    )
                }
                .yumaClickable(pressedScale = 0.98f, onClick = onPlay)
                .clip(RoundedCornerShape(16.dp))
                .background(if (isCurrent) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                YumaCoverImage(
                    repository = repository,
                    coverIdOrUrl = if (item.source == com.anibox.core.model.MusicTrackSource.ONLINE_SERVER) {
                        item.coverUrl.ifBlank { item.coverId }
                    } else {
                        item.coverId.ifBlank { item.coverUrl }
                    },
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
                        YumaPlayingWaveIndicator(isPlaying = isPlaying, color = Color.White)
                    }
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                val activeTitleColor = if (vibrant.luminance() < 0.35f) lerp(vibrant, Color.White, 0.56f) else vibrant
                Text(
                    text = item.displayTitle,
                    fontFamily = YumaPoppinsFont,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 14.sp,
                    color = if (isCurrent) activeTitleColor else Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = buildString {
                    append(item.displayArtist)
                    if (item.durationMs > 0L) {
                        if (isNotEmpty()) append("  ")
                        append(formatMusicDuration(item.durationMs))
                    }
                }
                Text(
                    text = sub,
                    fontFamily = YumaPoppinsFont,
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showReorderControls) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .yumaClickable(enabled = index > 0, onClick = onMoveUp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (index > 0) 0.14f else 0.04f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.ArrowUpward, "上移", tint = Color.White.copy(alpha = if (index > 0) 0.9f else 0.3f), modifier = Modifier.size(16.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .yumaClickable(enabled = index < totalCount - 1, onClick = onMoveDown)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (index < totalCount - 1) 0.14f else 0.04f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.ArrowDownward, "下移", tint = Color.White.copy(alpha = if (index < totalCount - 1) 0.9f else 0.3f), modifier = Modifier.size(16.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .yumaClickable(onClick = onRemove)
                            .clip(CircleShape)
                            .background(Color(0x38FF6B6B)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, "删除", tint = Color(0xFFFFA8A8), modifier = Modifier.size(16.dp))
                    }
                }
            } else {
                // 对齐 queue.png 右侧标志性 `=` 拖拽排序手柄
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .yumaClickable(pressedScale = 0.88f, onClick = onToggleReorder)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DragHandle,
                        contentDescription = "调整顺序",
                        tint = Color.White.copy(alpha = 0.62f),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}
