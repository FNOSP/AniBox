package com.anibox.tv.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MultiRatingItem
import com.anibox.core.network.TmdbHeroEnrich
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.TvThemeTokens
import com.anibox.tv.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * 桌面端同款全宽电影轮播舞台（Apple TV 沉浸式影院质感）：
 * - 全屏高清 16:9 横幅剧照，底部十段羽化融入深海黑底，左侧柔和暗角托起片名与简介；
 * - 优先呈现 TMDB 透明艺术字 Logo + 年份/状态/多平台评分徽章 + 纯白影院播放主按钮与毛玻璃详情钮；
 * - 支持自动轮播（焦点停留按钮时自动暂停）及遥控器一键左右切换。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvHomeHeroStage(
    items: List<FnMediaItem>,
    heroRatings: Map<String, List<MultiRatingItem>>,
    heroEnrich: Map<String, TmdbHeroEnrich>,
    repository: FnMediaRepository,
    session: FnSession,
    autoPlayActive: Boolean,
    playButtonFocusRequester: FocusRequester,
    onPlay: (FnMediaItem) -> Unit,
    onOpenDetail: (FnMediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    var activeIndex by remember(items.size) { mutableIntStateOf(0) }
    var userFocusedHero by remember { mutableStateOf(false) }

    LaunchedEffect(items.size, autoPlayActive, userFocusedHero) {
        if (items.size <= 1 || !autoPlayActive || userFocusedHero) return@LaunchedEffect
        while (true) {
            delay(8500L)
            activeIndex = (activeIndex + 1) % items.size
        }
    }

    val safeIndex = activeIndex.coerceIn(0, items.lastIndex)
    val item = items[safeIndex]
    val enrich = heroEnrich[item.guid]
    val ratings = heroRatings[item.guid].orEmpty()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(456.dp),
    ) {
        // 电影级交叉溶解背景剧照
        AnimatedContent(
            targetState = item,
            transitionSpec = {
                fadeIn(tween(if (reduced) 120 else 560, easing = TvMotion.EaseOutApple)) togetherWith
                    fadeOut(tween(if (reduced) 100 else 420, easing = TvMotion.EaseInApple))
            },
            label = "tv_hero_backdrop",
        ) { target ->
            TvPosterImage(
                repository = repository,
                session = session,
                path = target.backdropPath ?: target.posterPath,
                width = 1600,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 左侧柔和电影暗角（保护右侧主体画面通透）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.00f to palette.canvas.copy(alpha = 0.88f),
                        0.32f to palette.canvas.copy(alpha = 0.56f),
                        0.58f to palette.canvas.copy(alpha = 0.14f),
                        0.76f to Color.Transparent,
                        1.00f to Color.Transparent,
                    ),
                ),
        )

        // 底部十段羽化，丝滑融入画布底色
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(210.dp)
                .background(
                    Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        0.20f to palette.canvas.copy(alpha = 0.08f),
                        0.40f to palette.canvas.copy(alpha = 0.28f),
                        0.60f to palette.canvas.copy(alpha = 0.58f),
                        0.80f to palette.canvas.copy(alpha = 0.86f),
                        0.93f to palette.canvas.copy(alpha = 0.96f),
                        1.00f to palette.canvas,
                    ),
                ),
        )

        // 左下内容舞台（限宽 50%，避免压住中央主角）
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.52f)
                .padding(start = TvMetrics.OverscanHorizontal, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 类型与状态微标签（不使用中点分隔符）
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HeroMetaPill(
                    text = if (item.type == "Movie") "电影精选" else "剧集更新",
                    accent = true,
                )
                if (item.releaseYear.isNotBlank()) {
                    HeroMetaPill(text = item.releaseYear)
                }
                val epBadge = buildEpisodeStatus(item, enrich)
                if (epBadge.isNotBlank()) {
                    HeroMetaPill(text = epBadge)
                }
                if (item.resolution.isNotBlank()) {
                    HeroMetaPill(text = item.resolution)
                }
            }

            // 透明片名 Logo 或电影标题
            val logoPath = item.logoPath?.takeIf { it.isNotBlank() } ?: enrich?.logoUrl
            if (!logoPath.isNullOrBlank()) {
                TvPosterImage(
                    repository = repository,
                    session = session,
                    path = logoPath,
                    width = 960,
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                    transparentFallback = true,
                    modifier = Modifier
                        .fillMaxWidth(0.76f)
                        .height(74.dp),
                )
            } else {
                Text(
                    text = item.title,
                    color = palette.textPrimary,
                    fontSize = 32.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // 评分行（金星主评分 + MDBList 评分）
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.voteAverage > 0.0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TvAnimatedIcon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = palette.gold,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f", item.voteAverage),
                            color = palette.gold,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                ratings.take(3).forEach { r ->
                    val scoreText = if (r.score != null && r.source.lowercase() in setOf("tomatoes", "rotten_tomatoes", "metacritic", "popcorn")) {
                        "${r.score}%"
                    } else {
                        String.format(Locale.US, "%.1f", r.value)
                    }
                    Text(
                        text = "${r.source.uppercase()} $scoreText",
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.White.copy(alpha = 0.09f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            // 简介（严格限制 2 行保持呼吸感）
            if (item.overview.isNotBlank()) {
                Text(
                    text = item.overview,
                    color = palette.textSecondary.copy(alpha = 0.92f),
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            // 影院主/次操作胶囊 + 左右切页
            Row(
                modifier = Modifier
                    .focusRestorer()
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvActionPill(
                    onClick = { onPlay(item) },
                    primary = true,
                    horizontalPadding = 24.dp,
                    verticalPadding = 12.dp,
                    onFocusChange = { userFocusedHero = it },
                    modifier = Modifier.focusRequester(playButtonFocusRequester),
                ) { focused, fg ->
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = fg,
                        triggerKey = if (focused) "play_$safeIndex" else null,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = if (item.watchedSec > 10.0) "继续播放" else "立即播放",
                        color = fg,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                TvActionPill(
                    onClick = {
                        onOpenDetail(
                            item.copy(
                                logoPath = item.logoPath?.takeIf { it.isNotBlank() } ?: enrich?.logoUrl,
                                tmdbId = if (item.tmdbId > 0) item.tmdbId else (enrich?.tmdbId ?: 0),
                            ),
                        )
                    },
                    horizontalPadding = 20.dp,
                    verticalPadding = 12.dp,
                    onFocusChange = { userFocusedHero = it },
                ) { focused, fg ->
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = fg,
                        triggerKey = if (focused) "detail_$safeIndex" else null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "影片详情",
                        color = fg,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (items.size > 1) {
                    TvActionPill(
                        onClick = { activeIndex = if (safeIndex == 0) items.lastIndex else safeIndex - 1 },
                        horizontalPadding = 12.dp,
                        verticalPadding = 11.dp,
                        onFocusChange = { userFocusedHero = it },
                    ) { _, fg ->
                        TvAnimatedIcon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = "上一部",
                            tint = fg,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    TvActionPill(
                        onClick = { activeIndex = (safeIndex + 1) % items.size },
                        horizontalPadding = 12.dp,
                        verticalPadding = 11.dp,
                        onFocusChange = { userFocusedHero = it },
                    ) { _, fg ->
                        TvAnimatedIcon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "下一部",
                            tint = fg,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        // 右下角极简指示条（Apple TV 风格）
        if (items.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = TvMetrics.OverscanHorizontal, bottom = 44.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { idx, _ ->
                    val active = idx == safeIndex
                    Box(
                        modifier = Modifier
                            .width(if (active) 24.dp else 7.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(
                                if (active) Color.White else Color.White.copy(alpha = 0.28f),
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroMetaPill(
    text: String,
    accent: Boolean = false,
) {
    val palette = TvThemeTokens.palette
    val shape = RoundedCornerShape(8.dp)
    Text(
        text = text,
        color = if (accent) palette.accent else palette.textPrimary.copy(alpha = 0.90f),
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(shape)
            .background(if (accent) palette.accentSoft else Color.White.copy(alpha = 0.11f))
            .border(
                width = 0.8.dp,
                color = if (accent) palette.accent.copy(alpha = 0.45f) else palette.glassBorder,
                shape = shape,
            )
            .padding(horizontal = 9.dp, vertical = 3.dp),
    )
}

private fun buildEpisodeStatus(item: FnMediaItem, enrich: TmdbHeroEnrich?): String {
    if (item.type != "TV") return ""
    val local = item.localEpisodeCount
    val total = item.totalEpisodeCount.takeIf { it > 0 } ?: (enrich?.episodeCount ?: 0)
    return when {
        local > 0 && total > 0 && local >= total -> "全 $total 集"
        local > 0 && total > 0 -> "更新至 $local / $total 集"
        local > 0 -> "共 $local 集"
        else -> ""
    }
}
