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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 风格 3：追番杂志风（高辨识度二次元排版）
 * 大字展示标题 + 星期追番表横条 + 大小混排不对称封面网格 + 鲜明状态角标。
 */
@Composable
fun MagazineHome(
    feed: ResolvedHomeFeed,
    repository: FnMediaRepository?,
    session: FnSession?,
    onOpenPlayer: () -> Unit,
    onOpenDetail: () -> Unit,
    headerOverlay: @Composable () -> Unit,
) {
    val palette = AniBoxColors.palette
    val bgBase = if (palette.isDark) Color(0xFF0E0E12) else Color(0xFFF6F6F8)
    val cardBg = if (palette.isDark) Color(0xFF18181F) else Color.White
    var activeDay by remember { mutableStateOf("周六") }
    val firstLib = feed.libraries.firstOrNull().orEmpty()
    val posters = feed.postersByLibrary[firstLib].orEmpty()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBase),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 74.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // 杂志大标题 + 今日更新条
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "本周追番",
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black,
                        color = palette.textPrimary,
                        letterSpacing = (-0.5).sp,
                    )
                    Text(
                        text = "4K 超分  实时弹幕  飞牛直连",
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                    )
                }
            }

            // 不对称杂志封面：左大主推 + 右上下双小卡
            item {
                val lead = feed.slides.getOrNull(0) ?: return@item
                val rightA = feed.slides.getOrNull(1) ?: lead
                val rightB = feed.slides.getOrNull(2) ?: lead
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(256.dp)
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1.35f)
                            .fillMaxSize()
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(onClick = onOpenDetail),
                    ) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = lead.imagePath,
                            width = 900,
                            fallbackColorA = lead.dominant,
                            fallbackColorB = lead.deep,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(0f to Color.Transparent, 0.55f to Color.Black.copy(0.18f), 1f to Color.Black.copy(0.75f))
                                ),
                        )
                        Box(
                            modifier = Modifier
                                .padding(12.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFFFF4F6D))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text("TOP 1", fontSize = 12.sp, fontWeight = FontWeight.Black, color = Color.White)
                        }
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(lead.title, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 1)
                            Text(lead.meta, fontSize = 12.sp, color = Color.White.copy(0.8f), maxLines = 1)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        listOf(rightA, rightB).forEach { item ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable(onClick = onOpenPlayer),
                            ) {
                                FnPosterImage(
                                    repository = repository,
                                    session = session,
                                    path = item.imagePath,
                                    width = 640,
                                    fallbackColorA = item.dominant,
                                    fallbackColorB = item.deep,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black.copy(0.72f))
                                        ),
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(8.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(Color.Black.copy(alpha = 0.45f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(item.badge, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium)
                                }
                                Text(
                                    text = item.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(10.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 追番日历星期条
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(HomeShowcaseData.todaySchedule, key = { it }) { day ->
                        val active = day == activeDay
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) Color(0xFFFF4F6D) else cardBg)
                                .clickable { activeDay = day }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = day,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) Color.White else palette.textPrimary,
                            )
                        }
                    }
                }
            }

            // 杂志风继续观看清单（带左色条编号）
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "接着看",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Black,
                        color = palette.textPrimary,
                    )
                    feed.continues.take(4).forEachIndexed { idx, c ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(cardBg)
                                .clickable(onClick = onOpenPlayer)
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "0${idx + 1}",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Black,
                                color = c.colorA,
                            )
                            FnPosterImage(
                                repository = repository,
                                session = session,
                                path = c.imagePath,
                                width = 400,
                                fallbackColorA = c.colorA,
                                fallbackColorB = c.colorB,
                                modifier = Modifier
                                    .size(width = 72.dp, height = 46.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(c.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = palette.textPrimary, maxLines = 1)
                                Text("${c.episode}  ${c.remain}", fontSize = 12.sp, color = palette.textSecondary)
                            }
                            Text("播放", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFF4F6D))
                        }
                    }
                }
            }

            // 媒体库 3 列海报
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(firstLib.ifBlank { "媒体库" }, fontSize = 20.sp, fontWeight = FontWeight.Black, color = palette.textPrimary)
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
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(2f / 3f)
                                            .clip(RoundedCornerShape(12.dp)),
                                    ) {
                                        FnPosterImage(
                                            repository = repository,
                                            session = session,
                                            path = p.imagePath,
                                            width = 500,
                                            fallbackColorA = p.colorA,
                                            fallbackColorB = p.colorB,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                        if (p.tag.isNotBlank()) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopStart)
                                                    .padding(6.dp)
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(Color.Black.copy(0.62f))
                                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                            ) {
                                                Text(p.tag, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                    Text(p.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary, maxLines = 1)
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
