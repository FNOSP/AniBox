package com.anibox.mobile.ui.home.styles

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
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
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 风格 1：沉浸海报流（Infuse / Apple TV 风）
 * 去掉外层厚卡片框，顶部全幅大图直达顶边，底部柔和渐融到背景里，强调光影呼吸感。
 */
@Composable
fun ImmersiveHome(
    feed: ResolvedHomeFeed,
    repository: FnMediaRepository?,
    session: FnSession?,
    onOpenPlayer: () -> Unit,
    onOpenDetail: () -> Unit,
    headerOverlay: @Composable () -> Unit,
) {
    val palette = AniBoxColors.palette
    val pagerState = rememberPagerState(pageCount = { feed.slides.size })
    val bgBase = if (palette.isDark) Color(0xFF0A0C10) else Color(0xFFF3F6FC)
    val firstLib = feed.libraries.firstOrNull().orEmpty()
    val posters = feed.postersByLibrary[firstLib].orEmpty()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBase),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            // 全幅无边框海报轮播（一直铺到状态栏顶部）
            item {
                Box(modifier = Modifier.fillMaxWidth()) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(440.dp),
                    ) { idx ->
                        val s = feed.slides[idx]
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(onClick = onOpenDetail),
                        ) {
                            FnPosterImage(
                                repository = repository,
                                session = session,
                                path = s.imagePath,
                                width = 1280,
                                fallbackColorA = s.dominant,
                                fallbackColorB = s.deep,
                                modifier = Modifier.fillMaxSize(),
                            )
                            // 底部柔和渐融到页面底色
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            0f to Color.Black.copy(alpha = 0.25f),
                                            0.35f to Color.Transparent,
                                            0.72f to bgBase.copy(alpha = 0.72f),
                                            1f to bgBase,
                                        )
                                    ),
                            )
                            Column(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(horizontal = 24.dp, vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (!s.logoPath.isNullOrBlank()) {
                                    FnPosterImage(
                                        repository = repository,
                                        session = session,
                                        path = s.logoPath,
                                        width = 800,
                                        contentScale = ContentScale.Fit,
                                        fallbackColorA = Color.Transparent,
                                        fallbackColorB = Color.Transparent,
                                        modifier = Modifier
                                            .fillMaxWidth(0.72f)
                                            .height(74.dp),
                                    )
                                } else {
                                    Text(
                                        text = s.title,
                                        fontSize = 26.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = palette.textPrimary,
                                        maxLines = 2,
                                    )
                                }
                                Text(
                                    text = s.meta,
                                    fontSize = 12.sp,
                                    color = palette.textSecondary,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .height(40.dp)
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(palette.textPrimary)
                                            .clickable(onClick = onOpenPlayer)
                                            .padding(horizontal = 24.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = null,
                                            tint = bgBase,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "播放",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = bgBase,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .height(40.dp)
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(palette.textPrimary.copy(alpha = 0.12f))
                                            .clickable(onClick = onOpenDetail)
                                            .padding(horizontal = 22.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "详情",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.textPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 指示器放在底部中央
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        repeat(feed.slides.size) { i ->
                            val active = pagerState.currentPage == i
                            Box(
                                modifier = Modifier
                                    .height(4.dp)
                                    .width(if (active) 18.dp else 4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        if (active) palette.textPrimary else palette.textSecondary.copy(alpha = 0.35f)
                                    ),
                            )
                        }
                    }
                }
            }

            // 继续观看：无框干净横卡
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "继续观看",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 18.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(feed.continues, key = { it.id }) { item ->
                            Column(
                                modifier = Modifier
                                    .width(214.dp)
                                    .clickable(onClick = onOpenPlayer),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(16f / 9f)
                                        .clip(RoundedCornerShape(12.dp)),
                                ) {
                                    FnPosterImage(
                                        repository = repository,
                                        session = session,
                                        path = item.imagePath,
                                        width = 640,
                                        fallbackColorA = item.colorA,
                                        fallbackColorB = item.colorB,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .height(3.dp)
                                            .background(Color.White.copy(alpha = 0.2f)),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .fillMaxWidth(item.progress)
                                                .background(Color.White),
                                        )
                                    }
                                }
                                Text(
                                    text = item.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${item.episode}  ${item.remain}",
                                    fontSize = 12.sp,
                                    color = palette.textSecondary,
                                )
                            }
                        }
                    }
                }
            }

            // 媒体库：无框纯文字横向导航 + 3 列大海报
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = firstLib.ifBlank { "媒体库" },
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    posters.chunked(3).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            row.forEach { p ->
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable(onClick = onOpenPlayer),
                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    FnPosterImage(
                                        repository = repository,
                                        session = session,
                                        path = p.imagePath,
                                        width = 500,
                                        fallbackColorA = p.colorA,
                                        fallbackColorB = p.colorB,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(2f / 3f)
                                            .clip(RoundedCornerShape(10.dp)),
                                    )
                                    Text(
                                        text = p.title,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                    )
                                }
                            }
                            repeat(3 - row.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        headerOverlay()
    }
}
