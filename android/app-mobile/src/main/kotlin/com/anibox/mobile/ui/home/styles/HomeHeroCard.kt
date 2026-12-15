package com.anibox.mobile.ui.home.styles

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.detail.MultiRatingsRow
import com.anibox.mobile.ui.profile.RatingDisplayPrefStore
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace

/**
 * 新版手机端首页沉浸式轮播卡：
 *   · 背景：16:11 全宽横幅高清剧照 + 丝滑渐进暗角（上半通透，底部保障文字与评分对比度）
 *   · 左下：2:3 竖版封面海报小卡（72x106dp，细白描边 + 轻投影，拉开空间景深）
 *   · 右侧信息纵列（与封面光学底对齐）：
 *       1. 透明片名 Logo（无 Logo 时显示 18sp 粗体标题）
 *       2. 状态胶囊（更新中 / 已完结 / 已上映）+ 集数或片长 + 年份（无中点分隔）
 *       3. 多平台评分徽章条（实时响应设置页「多平台评分显示」）
 *   · 最底部居中：极简胶囊分页指示器
 */
@Composable
internal fun HomeHeroBanner(
    slides: List<ShowcaseSlide>,
    pagerState: PagerState,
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
                .aspectRatio(16f / 11f),
        ) { page ->
            val s = slides[page]
            val showMultiRatings = ratingPref.showOnHomeBanner &&
                ratingPref.enabledSources.isNotEmpty() &&
                (s.ratings.any { it.source in ratingPref.enabledSources } ||
                    (s.voteAverage > 0.0 && "tmdb" in ratingPref.enabledSources))

            val countText = when {
                s.subtitle == "Movie" && s.runtimeMin > 0 -> "${s.runtimeMin} 分钟"
                s.episodeCount > 0 -> "共 ${s.episodeCount} 集"
                else -> ""
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onOpenDetail(s.id) },
            ) {
                // 底层横幅剧照
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = s.imagePath ?: s.posterPath,
                    width = 1280,
                    fallbackColorA = s.dominant,
                    fallbackColorB = s.deep,
                    modifier = Modifier.fillMaxSize(),
                )

                // 顶部极轻状态栏暗角 + 底部丝滑深影，保持剧照主体通透
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.24f),
                                0.26f to Color.Transparent,
                                0.46f to Color.Black.copy(alpha = 0.14f),
                                0.74f to Color.Black.copy(alpha = 0.58f),
                                1f to Color.Black.copy(alpha = 0.86f),
                            )
                        ),
                )

                // 左封面海报 + 右信息纵列
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(start = AniBoxSpace.lg, end = AniBoxSpace.lg, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    // 2:3 竖版封面小卡
                    Box(
                        modifier = Modifier
                            .width(72.dp)
                            .height(106.dp)
                            .shadow(
                                elevation = 10.dp,
                                shape = RoundedCornerShape(12.dp),
                                ambientColor = Color.Black.copy(alpha = 0.55f),
                                spotColor = Color.Black.copy(alpha = 0.55f),
                            )
                            .clip(RoundedCornerShape(12.dp))
                            .border(
                                width = 0.75.dp,
                                color = Color.White.copy(alpha = 0.26f),
                                shape = RoundedCornerShape(12.dp),
                            ),
                    ) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = s.posterPath ?: s.imagePath,
                            width = 400,
                            fallbackColorA = s.dominant,
                            fallbackColorB = s.deep,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    // 右侧三层结构：Logo -> 状态/集数/年份 -> 多平台评分
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(bottom = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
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
                                    .fillMaxWidth(0.76f)
                                    .height(38.dp),
                            )
                        } else {
                            Text(
                                text = s.title,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 2,
                                lineHeight = 22.sp,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        // 2. 连载状态胶囊 + 集数/片长 + 年份
                        val hasMetaRow = s.statusLabel.isNotBlank() || countText.isNotBlank() || s.releaseYear.isNotBlank()
                        if (hasMetaRow) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White.copy(alpha = 0.92f),
                                        maxLines = 1,
                                    )
                                }
                                if (s.releaseYear.isNotBlank()) {
                                    Text(
                                        text = s.releaseYear,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White.copy(alpha = 0.74f),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        // 3. 多平台评分条（实时受设置控制）
                        if (showMultiRatings) {
                            MultiRatingsRow(
                                ratings = s.ratings,
                                fallbackTmdb = s.voteAverage.takeIf { it > 0.0 },
                                enabledSources = ratingPref.enabledSources,
                                textColor = Color.White,
                            )
                        }
                    }
                }
            }
        }

        // 底部居中极简分页指示器
        if (slides.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(slides.size) { i ->
                    val active = pagerState.currentPage == i
                    val dotWidth by animateDpAsState(
                        targetValue = if (active) 16.dp else 4.dp,
                        animationSpec = tween(220),
                        label = "heroDotW",
                    )
                    val dotColor by animateColorAsState(
                        targetValue = if (active) Color.White else Color.White.copy(alpha = 0.40f),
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

@Composable
private fun HeroStatusBadge(
    label: String,
    isOngoing: Boolean,
) {
    val bg = if (isOngoing) Color(0xCC123C27) else Color(0x88141820)
    val fg = if (isOngoing) Color(0xFF88F2B4) else Color.White.copy(alpha = 0.90f)
    val borderColor = if (isOngoing) Color(0x666FEBA3) else Color.White.copy(alpha = 0.24f)

    Box(
        modifier = Modifier
            .height(20.dp)
            .clip(RoundedCornerShape(AniBoxRadius.pill))
            .background(bg)
            .border(0.6.dp, borderColor, RoundedCornerShape(AniBoxRadius.pill))
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            lineHeight = 12.sp,
        )
    }
}
