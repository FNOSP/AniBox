package com.anibox.mobile.ui.home.styles

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.text.TextStyle
import java.util.Locale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MultiRatingItem
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.detail.MultiRatingsRow
import com.anibox.mobile.ui.profile.ALL_RATING_SOURCES
import com.anibox.mobile.ui.profile.RatingDisplayPrefStore
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace

/**
 * 极简电影感首页轮播横幅：
 *   · 16:10 全宽高清剧照，上半部完全通透，底部柔黑渐进暗角
 *   · 左下两层精简信息（无叠加竖封面）：
 *       1. 透明片名 Logo（无 Logo 时显示 20sp 粗体白字标题）
 *       2. 单平台主评分徽章 + 连载状态胶囊（更新中/已完结）+ 集数或片长 + 年份
 *   · 右下与信息行同线排布极简分页胶囊点
 */
@Composable
internal fun HomeHeroBanner(
    slides: List<ShowcaseSlide>,
    pagerState: PagerState,
    baseBg: Color,
    repository: FnMediaRepository?,
    session: FnSession?,
    onOpenDetail: (String) -> Unit,
) {
    val context = LocalContext.current
    val ratingPref by RatingDisplayPrefStore.observe(context).collectAsState()

    Box(modifier = Modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f),
        ) { page ->
            val s = slides[page]
            // 首页横幅只取一个主评分（按用户设置中勾选的平台优先级取首个命中）
            val primaryRating = remember(s.ratings, s.voteAverage, ratingPref) {
                if (!ratingPref.showOnHomeBanner || ratingPref.enabledSources.isEmpty()) {
                    null
                } else {
                    val candidates = buildList {
                        addAll(s.ratings)
                        if (none { it.source == "tmdb" } && s.voteAverage > 0.0) {
                            add(0, MultiRatingItem(source = "tmdb", value = s.voteAverage))
                        }
                    }
                    ALL_RATING_SOURCES
                        .asSequence()
                        .filter { it in ratingPref.enabledSources }
                        .mapNotNull { src -> candidates.firstOrNull { it.source == src } }
                        .firstOrNull()
                }
            }

            val countText = when {
                s.subtitle == "Movie" && s.runtimeMin > 0 -> "${s.runtimeMin} 分钟"
                s.episodeCount > 0 && s.isOngoing -> "更新至 ${s.episodeCount} 集"
                s.episodeCount > 0 -> "共 ${s.episodeCount} 集"
                else -> ""
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onOpenDetail(s.id) },
            ) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = s.imagePath ?: s.posterPath,
                    width = 1280,
                    fallbackColorA = s.dominant,
                    fallbackColorB = s.deep,
                    modifier = Modifier.fillMaxSize(),
                )

                // 顶部极淡状态栏保护 + 底部柔黑渐进暗角 + 最底端与页面底色 baseBg 无缝融合（消除硬切线）
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.20f),
                                0.28f to Color.Transparent,
                                0.50f to Color.Transparent,
                                0.76f to Color.Black.copy(alpha = 0.44f),
                                0.92f to baseBg.copy(alpha = 0.78f),
                                1f to baseBg,
                            )
                        ),
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(start = AniBoxSpace.lg, end = AniBoxSpace.lg, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 1. 透明片名 Logo 或标题
                    if (!s.logoPath.isNullOrBlank()) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = s.logoPath,
                            width = 800,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            fallbackColorA = Color.Transparent,
                            fallbackColorB = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth(0.56f)
                                .height(46.dp),
                        )
                    } else {
                        Text(
                            text = s.title,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(0.76f),
                        )
                    }

                    // 1.5 官方一句话概括（TMDB tagline，有则优雅展示，无则不占位）
                    if (s.tagline.isNotBlank()) {
                        Text(
                            text = s.tagline,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                            color = Color.White.copy(alpha = 0.86f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(0.86f),
                        )
                    }

                    // 2. 底部同线：左侧 [更新状态 -> 飞牛真实集数 -> 年份 -> 评分(无TMDB大标)] | 右侧 [分页胶囊点]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (s.statusLabel.isNotBlank()) {
                                HeroStatusBadge(
                                    label = s.statusLabel,
                                    isOngoing = s.isOngoing,
                                )
                            }
                            if (countText.isNotBlank()) {
                                Text(
                                    text = countText,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White.copy(alpha = 0.88f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (s.releaseYear.isNotBlank()) {
                                Text(
                                    text = s.releaseYear,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Normal,
                                    color = Color.White.copy(alpha = 0.68f),
                                    maxLines = 1,
                                )
                            }
                            if (primaryRating != null) {
                                if (primaryRating.source == "tmdb") {
                                    // 首页轮播去掉彩色 TMDB 大方块标，改用极简金星 + 等宽分数
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Star,
                                            contentDescription = null,
                                            tint = Color(0xFFFFC94D),
                                            modifier = Modifier.size(13.dp),
                                        )
                                        Text(
                                            text = String.format(Locale.US, "%.1f", primaryRating.value),
                                            style = TextStyle(
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White.copy(alpha = 0.94f),
                                                fontFeatureSettings = "tnum",
                                            ),
                                        )
                                    }
                                } else {
                                    MultiRatingsRow(
                                        ratings = listOf(primaryRating),
                                        enabledSources = setOf(primaryRating.source),
                                        textColor = Color.White,
                                    )
                                }
                            }
                        }

                        if (slides.size > 1) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                repeat(slides.size) { i ->
                                    val active = pagerState.currentPage == i
                                    val dotWidth by animateDpAsState(
                                        targetValue = if (active) 14.dp else 4.dp,
                                        animationSpec = tween(220),
                                        label = "heroDotW",
                                    )
                                    val dotColor by animateColorAsState(
                                        targetValue = if (active) Color.White else Color.White.copy(alpha = 0.42f),
                                        animationSpec = tween(220),
                                        label = "heroDotC",
                                    )
                                    Box(
                                        modifier = Modifier
                                            .height(3.5.dp)
                                            .width(dotWidth)
                                            .clip(RoundedCornerShape(AniBoxRadius.pill))
                                            .background(dotColor),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroStatusBadge(
    label: String,
    isOngoing: Boolean,
) {
    val fg = if (isOngoing) Color(0xFF7BF2AE) else Color.White.copy(alpha = 0.88f)

    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isOngoing) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF7BF2AE)),
            )
        }
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
        )
    }
}
