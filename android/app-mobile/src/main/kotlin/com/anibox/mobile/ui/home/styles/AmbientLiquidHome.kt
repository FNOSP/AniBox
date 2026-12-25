package com.anibox.mobile.ui.home.styles

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 风格 2：动态氛围色 + 液态玻璃（对齐 AniBox 桌面端 Ambient Tint + Liquid Glass）
 * 轮播图滑到哪部番，整屏背景光晕丝滑染成它的主色调，卡片采用高光边缘半透明液态玻璃。
 */
@Composable
fun AmbientLiquidHome(
    feed: ResolvedHomeFeed,
    repository: FnMediaRepository?,
    session: FnSession?,
    onOpenPlayer: () -> Unit,
    onOpenDetail: () -> Unit,
    headerOverlay: @Composable () -> Unit,
) {
    val palette = AniBoxColors.palette
    val pagerState = rememberPagerState(pageCount = { feed.slides.size })
    val activeSlide = feed.slides[pagerState.currentPage.coerceIn(0, feed.slides.lastIndex)]
    var activeLib by remember(feed.libraries) { mutableStateOf(feed.libraries.firstOrNull().orEmpty()) }
    val posters = feed.postersByLibrary[activeLib].orEmpty()

    val tintMain by animateColorAsState(activeSlide.dominant, tween(600), label = "ambientMain")
    val tintSub by animateColorAsState(activeSlide.secondary, tween(600), label = "ambientSub")
    val baseBg = if (palette.isDark) Color(0xFF0E1016) else Color(0xFFF0F3FA)

    val glassBrush = Brush.linearGradient(
        colors = if (palette.isDark) {
            listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.06f))
        } else {
            listOf(Color.White.copy(alpha = 0.80f), Color.White.copy(alpha = 0.50f))
        }
    )
    val glassBorder = Brush.linearGradient(
        colors = if (palette.isDark) {
            listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.08f))
        } else {
            listOf(Color.White, Color.White.copy(alpha = 0.35f))
        }
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(baseBg),
    ) {
        // 动态氛围光晕层
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(tintMain.copy(alpha = if (palette.isDark) 0.52f else 0.36f), Color.Transparent),
                    center = Offset(size.width * 0.25f, size.height * 0.16f),
                    radius = size.width * 0.9f,
                ),
                radius = size.width * 0.9f,
                center = Offset(size.width * 0.25f, size.height * 0.16f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(tintSub.copy(alpha = if (palette.isDark) 0.30f else 0.28f), Color.Transparent),
                    center = Offset(size.width * 0.88f, size.height * 0.52f),
                    radius = size.width * 0.75f,
                ),
                radius = size.width * 0.75f,
                center = Offset(size.width * 0.88f, size.height * 0.52f),
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 74.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // 居中放大感液态玻璃轮播卡
            item {
                HorizontalPager(
                    state = pagerState,
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    pageSpacing = 14.dp,
                ) { idx ->
                    val s = feed.slides[idx]
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(250.dp)
                            .clip(RoundedCornerShape(28.dp))
                            .border(1.5.dp, glassBorder, RoundedCornerShape(28.dp))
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
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        0.4f to Color.Black.copy(alpha = 0.25f),
                                        1f to Color.Black.copy(alpha = 0.72f),
                                    )
                                ),
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(16.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.20f))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(s.badge, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (!s.logoPath.isNullOrBlank()) {
                                FnPosterImage(
                                    repository = repository,
                                    session = session,
                                    path = s.logoPath,
                                    width = 640,
                                    contentScale = ContentScale.Fit,
                                    fallbackColorA = Color.Transparent,
                                    fallbackColorB = Color.Transparent,
                                    modifier = Modifier
                                        .fillMaxWidth(0.68f)
                                        .height(58.dp),
                                )
                            } else {
                                Text(s.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                            }
                            Text(s.meta, fontSize = 12.sp, color = Color.White.copy(alpha = 0.85f))
                            Row(
                                modifier = Modifier
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(19.dp))
                                    .background(Color.White.copy(alpha = 0.24f))
                                    .border(1.dp, Color.White.copy(alpha = 0.55f), RoundedCornerShape(19.dp))
                                    .clickable(onClick = onOpenPlayer)
                                    .padding(horizontal = 18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("立即播放", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // 液态玻璃继续观看卡
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(glassBrush)
                        .border(1.dp, glassBorder, RoundedCornerShape(24.dp))
                        .padding(vertical = 14.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "继续观看",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(feed.continues, key = { it.id }) { c ->
                                Row(
                                    modifier = Modifier
                                        .width(220.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(if (palette.isDark) Color.Black.copy(0.24f) else Color.White.copy(0.62f))
                                        .border(1.dp, glassBorder, RoundedCornerShape(16.dp))
                                        .clickable(onClick = onOpenPlayer)
                                        .padding(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FnPosterImage(
                                        repository = repository,
                                        session = session,
                                        path = c.imagePath,
                                        width = 400,
                                        fallbackColorA = c.colorA,
                                        fallbackColorB = c.colorB,
                                        modifier = Modifier
                                            .size(width = 56.dp, height = 74.dp)
                                            .clip(RoundedCornerShape(10.dp)),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Text(c.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary, maxLines = 1)
                                        Text("${c.episode}  ${c.remain}", fontSize = 12.sp, color = palette.textSecondary)
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(tintMain.copy(alpha = 0.22f)),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxHeight()
                                                    .fillMaxWidth(c.progress)
                                                    .clip(RoundedCornerShape(2.dp))
                                                    .background(tintMain),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 液态玻璃媒体库切换 + 具体媒体库海报
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(feed.libraries, key = { it }) { lib ->
                            val selected = lib == activeLib
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(
                                        if (selected) tintMain else if (palette.isDark) Color.White.copy(0.10f) else Color.White.copy(0.66f)
                                    )
                                    .border(1.dp, glassBorder, RoundedCornerShape(18.dp))
                                    .clickable { activeLib = lib }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = lib,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) Color.White else palette.textPrimary,
                                )
                            }
                        }
                    }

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
                                            .clip(RoundedCornerShape(16.dp))
                                            .border(1.dp, glassBorder, RoundedCornerShape(16.dp)),
                                    )
                                    Text(p.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary, maxLines = 1)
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
