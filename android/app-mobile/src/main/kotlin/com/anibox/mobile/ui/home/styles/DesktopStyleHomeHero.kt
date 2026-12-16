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
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 平板模式沉浸式影院 Hero（对齐参考图比例与视觉）：
 * - 全屏宽幅高清横版剧照（约 64% 屏高，288~430dp），让下方「继续观看」模块直接露出一整排；
 * - 底部无缝黑化融入 #0A0C10 深色影院底面，左侧柔和暗角不遮挡中央主角；
 * - 左中内容区：类型小标 + 透明 Logo/标题 + 年份/元数据/金色评分 + 3 行简介 + 白色紧凑「播放」胶囊与圆形磨砂详情钮。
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
    val heroHeight = (layout.heightDp * 0.56f).coerceIn(252f, 380f).dp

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
            val typeTag = when (slide.subtitle) {
                "TV" -> "剧集  最近更新"
                "Movie" -> "电影  精选推荐"
                else -> "精选推荐"
            }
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

                // 顶部柔和渐隐，托起状态栏与居中悬浮胶囊
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(84.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.56f),
                                0.6f to Color.Black.copy(alpha = 0.22f),
                                1f to Color.Transparent,
                            ),
                        ),
                )

                // 左侧平滑暗角，确保文字在任意主题下均清晰可读且不压暗右侧人物画面
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0f to Color.Black.copy(alpha = 0.72f),
                                0.36f to Color.Black.copy(alpha = 0.44f),
                                0.64f to Color.Transparent,
                                1f to Color.Transparent,
                            ),
                        ),
                )

                // 底部先做深色托底保护白字，最底缘柔和过渡到当前主题底色（浅色/深色自然衔接）
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(110.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.58f to Color.Black.copy(alpha = 0.52f),
                                0.88f to baseBg.copy(alpha = 0.85f),
                                1f to baseBg,
                            ),
                        ),
                )

                // 左中内容区（限宽 46%，避免压住中央主角）
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .statusBarsPadding()
                        .fillMaxWidth(0.46f)
                        .padding(start = 28.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = typeTag,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.84f),
                        maxLines = 1,
                    )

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
                                .fillMaxWidth(0.84f)
                                .height(62.dp),
                        )
                    } else {
                        Text(
                            text = slide.title,
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val cleanedMeta = slide.meta
                            .split("  ")
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && !it.endsWith("分") }
                            .joinToString("  ")
                        if (cleanedMeta.isNotBlank()) {
                            Text(
                                text = cleanedMeta,
                                fontSize = 12.5.sp,
                                color = Color.White.copy(alpha = 0.86f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (slide.voteAverage > 0.0) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = Color(0xFFF5C518),
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = String.format("%.1f", slide.voteAverage),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFF5C518),
                                )
                            }
                        }
                    }

                    if (slide.overview.isNotBlank()) {
                        Text(
                            text = slide.overview,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = Color.White.copy(alpha = 0.78f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 白底黑字紧凑「播放」胶囊
                        Row(
                            modifier = Modifier
                                .height(40.dp)
                                .glasmioPressScale(0.96f)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White)
                                .clickable { onOpenPlayer(slide.id) }
                                .padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color(0xFF11141C),
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "播放",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF11141C),
                            )
                        }

                        // 圆形半透玻璃详情按钮
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .glasmioPressScale(0.94f)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.16f))
                                .clickable { onOpenDetail(slide.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = "详情",
                                tint = Color.White,
                                modifier = Modifier.size(19.dp),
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
                    .padding(end = 28.dp, bottom = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                slides.indices.forEach { i ->
                    val active = pagerState.currentPage == i
                    Box(
                        modifier = Modifier
                            .width(if (active) 20.dp else 5.dp)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (active) 0.92f else 0.34f)),
                    )
                }
            }
        }
    }
}
