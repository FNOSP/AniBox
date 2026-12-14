package com.anibox.mobile.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import java.util.Locale

/**
 * 发现页底部「Trakt 实时风向标」（对齐桌面端 PolarisTraktCharts.tsx，适配手机竖屏单手阅读）：
 * 支持在「热门剧集 Top 10」与「热门电影 Top 10」之间快速切换，顶部配 Top 1 背景横图头图。
 */
@Composable
fun DiscoverTraktChartsSection(
    session: FnSession?,
    repository: FnMediaRepository?,
    shows: List<DiscoverMediaItem>,
    movies: List<DiscoverMediaItem>,
    loading: Boolean,
    libIndex: Map<String, FnMediaItem>,
    onClickItem: (DiscoverMediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    var tabIdx by remember { mutableIntStateOf(0) } // 0: 剧集, 1: 电影
    val items = if (tabIdx == 0) shows.take(10) else movies.take(10)
    val chartTitle = if (tabIdx == 0) "Trakt 热门剧集" else "Trakt 热门电影"
    val chartSub = if (tabIdx == 0) "全球正在追看 Top 10" else "全球正在观看 Top 10"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Trakt 实时风向标",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
            )
            Row(
                modifier = Modifier
                    .liquidGlassSurface(cornerRadius = 999.dp, isDark = palette.isDark)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                listOf("热门剧集", "热门电影").forEachIndexed { idx, label ->
                    val active = tabIdx == idx
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (active) palette.primary else Color.Transparent)
                            .clickable { tabIdx = idx }
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.5.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) palette.primaryOn else palette.text1,
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .liquidGlassSurface(cornerRadius = 18.dp, isDark = palette.isDark, strong = true),
        ) {
            // 顶部背景头图（取 Top 1 横图或海报）
            val headArt = items.firstOrNull { !it.backdropUrl.isNullOrBlank() || !it.posterUrl.isNullOrBlank() }
            val headImg = headArt?.backdropUrl ?: headArt?.posterUrl
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .background(palette.bg2),
            ) {
                if (!headImg.isNullOrBlank()) {
                    FnPosterImage(
                        repository = repository,
                        session = session,
                        path = headImg,
                        width = 640,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color(0x450B0E17),
                                1f to Color(0xD60B0E17),
                            )
                        ),
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = chartTitle,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = chartSub,
                        fontSize = 11.5.sp,
                        color = Color.White.copy(alpha = 0.78f),
                    )
                }
            }

            if (loading && items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        color = palette.primary,
                        strokeWidth = 2.2.dp,
                    )
                }
            } else if (items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 26.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "暂无 Trakt 榜单数据",
                        fontSize = 12.5.sp,
                        color = palette.text2,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                ) {
                    items.forEachIndexed { idx, item ->
                        val inLib = DiscoverMatcher.findInLib(libIndex, item) != null
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onClickItem(item) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "${idx + 1}",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = when (idx) {
                                    0 -> Color(0xFFE5A000)
                                    1 -> Color(0xFF7D8FA3)
                                    2 -> Color(0xFFB86B35)
                                    else -> palette.text2
                                },
                                modifier = Modifier.width(22.dp),
                            )

                            Box(
                                modifier = Modifier
                                    .width(34.dp)
                                    .aspectRatio(2f / 3f)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(palette.bg2),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (!item.posterUrl.isNullOrBlank()) {
                                    FnPosterImage(
                                        repository = repository,
                                        session = session,
                                        path = item.posterUrl,
                                        width = 180,
                                        modifier = Modifier.matchParentSize(),
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Movie,
                                        contentDescription = null,
                                        tint = palette.text3,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = item.title,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.text0,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (inLib) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(5.dp))
                                                .background(Color(0xD92B8A4E))
                                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                        ) {
                                            Text(
                                                text = "已在库",
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color.White,
                                            )
                                        }
                                    }
                                }
                                val sub = buildString {
                                    if (item.year.isNotBlank()) append("${item.year} 年")
                                    if (item.originalTitle.isNotBlank() && item.originalTitle != item.title) {
                                        if (isNotEmpty()) append("  ")
                                        append(item.originalTitle)
                                    }
                                }
                                if (sub.isNotBlank()) {
                                    Text(
                                        text = sub,
                                        fontSize = 11.sp,
                                        color = palette.text2,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            if (item.voteAverage > 0.1) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Star,
                                        contentDescription = null,
                                        tint = Color(0xFFF5B400),
                                        modifier = Modifier.size(12.dp),
                                    )
                                    Text(
                                        text = String.format(Locale.US, "%.1f", item.voteAverage),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = palette.text1,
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
