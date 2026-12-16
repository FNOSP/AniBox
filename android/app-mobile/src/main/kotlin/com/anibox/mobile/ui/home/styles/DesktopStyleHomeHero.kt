package com.anibox.mobile.ui.home.styles

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
 * 平板模式 1:1 复刻 AniBox 桌面端首页全宽轮播 Hero（HomeView / CarouselView）：
 * - 全屏宽幅高清横版剧照（高度约 68% 屏高，420~500dp），顶部为悬浮 NavCapsule 留出通透视野；
 * - 左下角：高清透明 Logo + 元数据行 + 白底黑字「立即播放」与磨砂玻璃「详情」双按钮；
 * - 右下角：极简横条分页指示器；底部自然融色渐隐衔接「继续观看」。
 */
@Composable
internal fun DesktopStyleHomeHero(
    slides: List<ShowcaseSlide>,
    pagerState: PagerState,
    baseBg: Color,
    repository: FnMediaRepository?,
    session: FnSession?,
    onOpenPlayer: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    val layout = LocalAniBoxLayout.current
    val heroHeight = (layout.heightDp * 0.66f).coerceIn(380f, 500f).dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heroHeight),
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
                    width = 1600,
                    fallbackColorA = slide.dominant,
                    fallbackColorB = slide.deep,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )

                // 顶部柔和渐隐，确保悬浮顶栏与状态栏纯白清晰
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(92.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.42f),
                                1f to Color.Transparent,
                            ),
                        ),
                )

                // 左侧氛围暗角 + 底部十段渐隐融进页面背景
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0f to Color.Black.copy(alpha = 0.66f),
                                0.45f to Color.Black.copy(alpha = 0.28f),
                                0.78f to Color.Transparent,
                                1f to Color.Transparent,
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(160.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.55f to baseBg.copy(alpha = 0.62f),
                                1f to baseBg,
                            ),
                        ),
                )

                // 左下内容区
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .statusBarsPadding()
                        .fillMaxWidth(0.56f)
                        .padding(start = 32.dp, bottom = 34.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!slide.logoPath.isNullOrBlank()) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = slide.logoPath,
                            width = 960,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            fallbackColorA = Color.Transparent,
                            fallbackColorB = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth(0.78f)
                                .height(76.dp),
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
                                fontSize = 13.5.sp,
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
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = String.format("%.1f", slide.voteAverage),
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                )
                            }
                        }
                    }

                    if (slide.overview.isNotBlank()) {
                        Text(
                            text = slide.overview,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = Color.White.copy(alpha = 0.78f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .height(44.dp)
                                .glasmioPressScale(0.96f)
                                .clip(RoundedCornerShape(999.dp))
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
                                modifier = Modifier.size(21.dp),
                            )
                            Text(
                                text = "立即播放",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF141821),
                            )
                        }

                        Row(
                            modifier = Modifier
                                .height(44.dp)
                                .glasmioPressScale(0.96f)
                                .clip(RoundedCornerShape(999.dp))
                                .liquidGlassSurface(cornerRadius = 999.dp, isDark = true, strong = true)
                                .clickable { onOpenDetail(slide.id) }
                                .padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = "详情",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White,
                            )
                        }
                    }
                }
            }
        }

        if (slides.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 32.dp, bottom = 36.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                slides.indices.forEach { i ->
                    val active = pagerState.currentPage == i
                    Box(
                        modifier = Modifier
                            .width(if (active) 22.dp else 6.dp)
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (active) 0.95f else 0.38f)),
                    )
                }
            }
        }
    }
}
