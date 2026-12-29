package com.anibox.tv.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import com.anibox.tv.ui.components.tvClickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvPosterImage

private const val STRIP_VISIBLE_CARDS = 4
private val STRIP_CARD_SPACING = 16.dp
private const val STRIP_SLIDE_MS = 250
private const val STRIP_PAST_DIM_ALPHA = 0.45f
private const val STRIP_UP_NEXT_ALPHA_1 = 0.25f
private const val STRIP_UP_NEXT_ALPHA_2 = 0.12f

/**
 * Prime 风格底部展开选集条（对标 izuko-tv TvPlayerEpisodeStrip + FocusEpisodeCarousel）：
 * - 图标行按下键从屏幕底缘丝滑滑出，同时上方控制行淡出让位；
 * - 一行精准排版 4 张 16:9 剧照卡，出血至屏幕右缘，左侧已过卡压暗至 45%；
 * - 标题槽位恒占一行：普通态显示「剧集」，片尾倒计时态交叉淡切为「接下来播放  Ns 后自动播放」；
 * - 片尾「接下来播放」态自动落焦下一集并绘制顺时针纯白倒计时描边环，后续卡渐隐；
 * - 首卡左键 / 末卡右键边界消费不跑焦。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvPlayerEpisodeStrip(
    visible: Boolean,
    episodes: List<FnEpisode>,
    currentEpisodeGuid: String,
    nextEpisodeGuid: String?,
    countingDown: Boolean,
    countdownSeconds: Int,
    countdownFraction: Float,
    fallbackBackdrop: String?,
    repository: FnMediaRepository,
    session: FnSession?,
    focusRequestTick: Int,
    onFocusedRegion: () -> Unit,
    onSelectEpisode: (FnEpisode) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (episodes.isEmpty()) return

    val listState = rememberLazyListState()
    val targetGuid = if (countingDown && !nextEpisodeGuid.isNullOrBlank()) nextEpisodeGuid else currentEpisodeGuid
    val targetIndex = remember(episodes, targetGuid) {
        episodes.indexOfFirst { it.guid == targetGuid }.coerceAtLeast(0)
    }
    var focusedIndex by remember(episodes) { mutableIntStateOf(targetIndex) }
    val itemFocusRequesters = remember(episodes.size) { List(episodes.size) { FocusRequester() } }

    // 打开选集条或进入片尾倒计时时自动滚动并落焦到当前集 / 下一集
    LaunchedEffect(visible, countingDown, targetIndex, focusRequestTick) {
        if (!visible) return@LaunchedEffect
        focusedIndex = targetIndex
        runCatching { listState.scrollToItem(targetIndex) }
        runCatching { itemFocusRequesters.getOrNull(targetIndex)?.requestFocus() }
    }

    val anchorSpec = remember {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float,
            ): Float {
                val targetOffset = 0f
                val delta = offset - targetOffset
                return if (kotlin.math.abs(delta) < 1f) 0f else delta
            }
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(tween(STRIP_SLIDE_MS)) { it } + fadeIn(tween(STRIP_SLIDE_MS)),
        exit = slideOutVertically(tween(STRIP_SLIDE_MS)) { it } + fadeOut(tween(STRIP_SLIDE_MS)),
        modifier = modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 24.dp)
                .onFocusChanged { if (it.hasFocus) onFocusedRegion() }
                .focusGroup(),
        ) {
            val containerWidth = maxWidth
            val cardWidth = ((containerWidth - TvPlayerMetrics.HorizontalPad * 2 - STRIP_CARD_SPACING * (STRIP_VISIBLE_CARDS - 1)) / STRIP_VISIBLE_CARDS)
                .coerceIn(190.dp, 280.dp)
            val cardHeight = cardWidth * 9f / 16f

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 恒占一行标题槽位：拆成独立 Composable 避开 ColumnScope.AnimatedVisibility 重载冲突
                TvEpisodeStripHeaderSlot(
                    countingDown = countingDown,
                    countdownSeconds = countdownSeconds,
                    modifier = Modifier.padding(horizontal = TvPlayerMetrics.HorizontalPad),
                )

                CompositionLocalProvider(LocalBringIntoViewSpec provides anchorSpec) {
                    LazyRow(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                // 边界消费铁律：首卡左键、末卡右键消费掉，避免空间搜索把焦点甩飞
                                when (ev.key) {
                                    Key.DirectionLeft -> focusedIndex <= 0
                                    Key.DirectionRight -> focusedIndex >= episodes.lastIndex
                                    else -> false
                                }
                            },
                        horizontalArrangement = Arrangement.spacedBy(STRIP_CARD_SPACING),
                        contentPadding = PaddingValues(
                            start = TvPlayerMetrics.HorizontalPad,
                            end = (containerWidth - TvPlayerMetrics.HorizontalPad - cardWidth).coerceAtLeast(TvPlayerMetrics.HorizontalPad),
                        ),
                    ) {
                        itemsIndexed(episodes, key = { _, ep -> "strip_ep_${ep.guid}" }) { index, ep ->
                            val isPlaying = ep.guid == currentEpisodeGuid
                            val isUpNextAnchor = countingDown && index == targetIndex
                            val pastFactor = if (index < focusedIndex) STRIP_PAST_DIM_ALPHA else 1f
                            val countdownTrailFactor = if (!countingDown) {
                                1f
                            } else {
                                when (index - targetIndex) {
                                    1 -> STRIP_UP_NEXT_ALPHA_1
                                    2 -> STRIP_UP_NEXT_ALPHA_2
                                    else -> if (index > targetIndex) 0.04f else 1f
                                }
                            }
                            val cardAlpha by animateFloatAsState(
                                targetValue = pastFactor * countdownTrailFactor,
                                animationSpec = tween(220),
                                label = "strip_card_alpha_$index",
                            )

                            TvEpisodeStripCard(
                                episode = ep,
                                isPlaying = isPlaying,
                                showCountdownRing = isUpNextAnchor,
                                countdownFraction = countdownFraction,
                                fallbackBackdrop = fallbackBackdrop,
                                repository = repository,
                                session = session,
                                cardWidth = cardWidth,
                                cardHeight = cardHeight,
                                onFocused = {
                                    focusedIndex = index
                                    onFocusedRegion()
                                },
                                onClick = { onSelectEpisode(ep) },
                                modifier = Modifier
                                    .focusRequester(itemFocusRequesters[index])
                                    .graphicsLayer { alpha = cardAlpha },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvEpisodeStripHeaderSlot(
    countingDown: Boolean,
    countdownSeconds: Int,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        AnimatedVisibility(
            visible = !countingDown,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
        ) {
            Text(
                text = "剧集",
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        AnimatedVisibility(
            visible = countingDown,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = "接下来播放",
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                if (countdownSeconds > 0) {
                    Text(
                        text = "${countdownSeconds}s 后自动播放",
                        color = Color.White.copy(alpha = 0.80f),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvEpisodeStripCard(
    episode: FnEpisode,
    isPlaying: Boolean,
    showCountdownRing: Boolean,
    countdownFraction: Float,
    fallbackBackdrop: String?,
    repository: FnMediaRepository,
    session: FnSession?,
    cardWidth: Dp,
    cardHeight: Dp,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val corner = 8.dp
    val shape = RoundedCornerShape(corner)

    LaunchedEffect(focused) {
        if (focused) onFocused()
    }

    val hasProgress = episode.progress > 0.02f && !episode.watched

    Box(
        modifier = modifier
            .width(cardWidth)
            .height(cardHeight)
            .drawWithContent {
                drawContent()
                if (focused) {
                    val strokePx = 2.5.dp.toPx()
                    val r = corner.toPx()
                    if (showCountdownRing) {
                        // 底框淡白 + 顺时针行进的纯白倒计时描边环
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.28f),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = strokePx),
                        )
                        val rect = Rect(
                            left = strokePx / 2f,
                            top = strokePx / 2f,
                            right = size.width - strokePx / 2f,
                            bottom = size.height - strokePx / 2f,
                        )
                        val fullPath = Path().apply {
                            addRoundRect(RoundRect(rect, CornerRadius(r, r)))
                        }
                        val measure = PathMeasure().apply { setPath(fullPath, false) }
                        val segPath = Path()
                        val stopDist = measure.length * countdownFraction.coerceIn(0.02f, 1f)
                        measure.getSegment(0f, stopDist, segPath, true)
                        drawPath(
                            path = segPath,
                            color = Color.White,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    } else {
                        drawRoundRect(
                            color = Color.White,
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = strokePx),
                        )
                    }
                }
            }
            .clip(shape)
            .background(Color(0xFF151821))
            .border(
                width = if (focused) 0.dp else 0.8.dp,
                color = if (focused) Color.Transparent else Color.White.copy(alpha = 0.14f),
                shape = shape,
            )
            .tvClickable(
                interactionSource = interactionSource,
                indication = null,
                useExplicitIndication = true,
                onClick = onClick,
            ),
    ) {
        TvPosterImage(
            repository = repository,
            session = session,
            path = episode.stillPath ?: fallbackBackdrop,
            width = 560,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        // 底部可读性渐变遮罩
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(cardHeight * 0.56f)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.45f to Color.Black.copy(alpha = 0.48f),
                        1f to Color.Black.copy(alpha = 0.88f),
                    ),
                ),
        )

        // 左上角「正在播放」纯白高对比小徽标
        if (isPlaying) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.White)
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvAnimatedIcon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = Color.Black,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "正在播放",
                    color = Color.Black,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        } else if (episode.watched) {
            TvAnimatedIcon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "已看",
                tint = Color.White.copy(alpha = 0.88f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(18.dp),
            )
        }

        // 底部集号与集名（有进度条时整体上抬避免贴压 3dp 进度条）
        val epPrefix = if (episode.episodeNumber > 0) "第 ${episode.episodeNumber} 集" else ""
        val displayLine = when {
            epPrefix.isNotEmpty() && episode.title.isNotBlank() && episode.title != epPrefix -> "$epPrefix  ${episode.title}"
            episode.title.isNotBlank() -> episode.title
            else -> epPrefix
        }
        Text(
            text = displayLine,
            color = Color.White,
            fontSize = 16.sp,
            lineHeight = 20.sp,
            fontWeight = if (focused || isPlaying) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    bottom = if (hasProgress) 16.dp else 12.dp,
                ),
        )

        // 底部 4dp 观看进度条（左右内缩与圆角对齐）
        if (hasProgress) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(Color.White.copy(alpha = 0.28f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(episode.progress.coerceIn(0.04f, 1f))
                        .height(4.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(Color.White),
                )
            }
        }
    }
}
