package com.anibox.mobile.ui.home.styles

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 平板模式专属电影感宽屏首页 Hero 横幅（Apple TV+ / iPadOS 风格）：
 * - 全宽 16:7 影院比例大横幅（高度自适应 380~440dp），避免手机竖版全出血海报在平板横屏下被过度拉伸；
 * - 左侧叠加柔和深色渐变，突出高清透明 Logo / 标题、元数据、评分与大号「立即播放 / 详情」按钮；
 * - 右侧保留完整剧照画面与精致分页指示器，底部自然渐隐融入氛围底色。
 */
@Composable
internal fun TabletHomeHeroBanner(
    slides: List<ShowcaseSlide>,
    pagerState: PagerState,
    baseBg: Color,
    repository: FnMediaRepository?,
    session: FnSession?,
    onOpenPlayer: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    val layout = LocalAniBoxLayout.current
    val bannerHeight = if (layout.isExpanded) 430.dp else 380.dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(bannerHeight),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { idx ->
            val slide = slides[idx]
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onOpenDetail(slide.id) },
            ) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = slide.imagePath ?: slide.posterPath,
                    width = 1440,
                    fallbackColorA = slide.dominant,
                    fallbackColorB = slide.deep,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )

                // 顶部状态栏暗角保护罩
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(72.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.45f),
                                1f to Color.Transparent,
                            ),
                        ),
                )

                // 左侧横向渐变 + 底部柔和融色渐隐
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0f to Color.Black.copy(alpha = 0.72f),
                                0.48f to Color.Black.copy(alpha = 0.34f),
                                0.78f to Color.Transparent,
                                1f to Color.Transparent,
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(140.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.65f to baseBg.copy(alpha = 0.68f),
                                1f to baseBg,
                            ),
                        ),
                )

                // 左侧内容区：大透明 Logo + 元数据 + 大尺寸双按钮
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .statusBarsPadding()
                        .fillMaxWidth(if (layout.isExpanded) 0.56f else 0.72f)
                        .padding(start = layout.horizontalPadding, bottom = 30.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!slide.logoPath.isNullOrBlank()) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = slide.logoPath,
                            width = 900,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            fallbackColorA = Color.Transparent,
                            fallbackColorB = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth(0.75f)
                                .height(74.dp),
                        )
                    } else {
                        Text(
                            text = slide.title,
                            fontSize = 30.sp,
                            lineHeight = 36.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (slide.meta.isNotBlank()) {
                            Text(
                                text = slide.meta,
                                fontSize = 14.sp,
                                color = Color.White.copy(alpha = 0.88f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (slide.voteAverage > 0.0) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = Color(0xFFF5C518),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = String.format("%.1f", slide.voteAverage),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .height(46.dp)
                                .glasmioPressScale(0.96f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White)
                                .clickable { onOpenPlayer(slide.id) }
                                .padding(horizontal = 22.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color(0xFF141821),
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = "立即播放",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF141821),
                            )
                        }

                        Row(
                            modifier = Modifier
                                .height(46.dp)
                                .glasmioPressScale(0.96f)
                                .clip(RoundedCornerShape(14.dp))
                                .liquidGlassSurface(cornerRadius = 14.dp, isDark = true, strong = true)
                                .clickable { onOpenDetail(slide.id) }
                                .padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "查看详情",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White,
                            )
                        }
                    }
                }
            }
        }

        // 右下角精致分页指示器
        if (slides.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = layout.horizontalPadding, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                slides.indices.forEach { i ->
                    val active = pagerState.currentPage == i
                    Box(
                        modifier = Modifier
                            .width(if (active) 22.dp else 7.dp)
                            .height(7.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (active) 0.95f else 0.4f)),
                    )
                }
            }
        }
    }
}
