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
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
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
import java.util.Locale

private val HERO_META_BASE_STYLE = TextStyle(
    fontSize = 12.sp,
    lineHeight = 14.sp,
    fontFeatureSettings = "tnum",
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.Both,
    ),
)

/**
 * 极简无边框首页轮播横幅：
 *   · 16:10 全宽高清剧照，底部采用 Alpha 羽化遮罩（DstIn）无缝融入真实氛围背景，彻底消除底边接缝线
 *   · 左下两层光学对齐信息：
 *       1. 透明片名 Logo（下方加强柔和暗影托底保证清晰度）+ 可选 TMDB tagline 一句话概括
 *       2. 严格光学齐平的轻信息行：[更新中/已完结]  [N 集 / N 分钟]  [年份]  [★ 分数]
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

            // 简洁无重复词：前面已有「更新中 / 已完结」，这里直接写「11 集」或电影片长
            val countText = when {
                s.subtitle == "Movie" && s.runtimeMin > 0 -> "${s.runtimeMin} 分钟"
                s.episodeCount > 0 -> "${s.episodeCount} 集"
                else -> ""
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onOpenDetail(s.id) },
            ) {
                // 剧照层 + 底部 Alpha 羽化（DstIn）：让图片底端平滑透明化，与下方真实氛围背景 100% 无缝融为一体
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0f to Color.Black,
                                    0.80f to Color.Black,
                                    1f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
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
                    // 顶部轻保护 + 下半部柔黑渐变托底（保证透明 Logo 与底部文字在花色画面上依然清晰）
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Black.copy(alpha = 0.22f),
                                    0.24f to Color.Transparent,
                                    0.40f to Color.Black.copy(alpha = 0.08f),
                                    0.66f to Color.Black.copy(alpha = 0.46f),
                                    0.88f to Color.Black.copy(alpha = 0.72f),
                                    1f to Color.Black.copy(alpha = 0.78f),
                                )
                            ),
                    )
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(start = AniBoxSpace.lg, end = AniBoxSpace.lg, bottom = 14.dp),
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
                            style = HERO_META_BASE_STYLE.copy(
                                fontWeight = FontWeight.Normal,
                                color = Color.White.copy(alpha = 0.84f),
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(0.86f),
                        )
                    }

                    // 2. 底部同线：全部文字走同一个 AnnotatedString 统一基线排版，彻底消除中文字与数字的高低落差
                    val inlineContent = remember {
                        mapOf(
                            "dot" to InlineTextContent(
                                Placeholder(
                                    width = 9.sp,
                                    height = 12.sp,
                                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                                )
                            ) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF7BF2AE)),
                                    )
                                }
                            },
                            "star" to InlineTextContent(
                                Placeholder(
                                    width = 14.sp,
                                    height = 13.sp,
                                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                                )
                            ) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                                    Icon(
                                        imageVector = Icons.Rounded.Star,
                                        contentDescription = null,
                                        tint = Color(0xFFFFC94D),
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            },
                        )
                    }

                    val useInlineTmdbScore = primaryRating != null && primaryRating.source == "tmdb"
                    val metaAnnotated = remember(
                        s.statusLabel,
                        s.isOngoing,
                        countText,
                        s.releaseYear,
                        primaryRating,
                        useInlineTmdbScore,
                    ) {
                        buildAnnotatedString {
                            var hasAny = false
                            if (s.statusLabel.isNotBlank()) {
                                if (s.isOngoing) {
                                    appendInlineContent("dot", "•")
                                }
                                withStyle(
                                    SpanStyle(
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (s.isOngoing) Color(0xFF7BF2AE) else Color.White.copy(alpha = 0.88f),
                                    )
                                ) {
                                    append(s.statusLabel)
                                }
                                hasAny = true
                            }
                            if (countText.isNotBlank()) {
                                if (hasAny) append("   ")
                                withStyle(
                                    SpanStyle(
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White.copy(alpha = 0.88f),
                                    )
                                ) {
                                    append(countText)
                                }
                                hasAny = true
                            }
                            if (s.releaseYear.isNotBlank()) {
                                if (hasAny) append("   ")
                                withStyle(
                                    SpanStyle(
                                        fontWeight = FontWeight.Normal,
                                        color = Color.White.copy(alpha = 0.68f),
                                    )
                                ) {
                                    append(s.releaseYear)
                                }
                                hasAny = true
                            }
                            if (useInlineTmdbScore && primaryRating != null) {
                                if (hasAny) append("   ")
                                appendInlineContent("star", "★")
                                withStyle(
                                    SpanStyle(
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White.copy(alpha = 0.96f),
                                    )
                                ) {
                                    append(String.format(Locale.US, "%.1f", primaryRating.value))
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (metaAnnotated.isNotEmpty()) {
                                Text(
                                    text = metaAnnotated,
                                    inlineContent = inlineContent,
                                    style = HERO_META_BASE_STYLE,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (primaryRating != null && !useInlineTmdbScore) {
                                MultiRatingsRow(
                                    ratings = listOf(primaryRating),
                                    enabledSources = setOf(primaryRating.source),
                                    textColor = Color.White,
                                )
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
