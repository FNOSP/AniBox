package com.anibox.tv.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.LocalTvLitePerformance
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import com.anibox.tv.ui.theme.rememberReducedMotion

/**
 * 桌面端放映厅同款左侧 2:3 竖版立卡海报（`54-spotlight-home.css:839-891` `.sphot-poster-card`）：
 * 圆角 12dp、细白内描边 `rgba(255,255,255,0.18)`、浮影，TV 端支持聚焦高亮并按确定直达详情页。
 */
@Composable
internal fun TvSpotlightPosterCard(
    posterPath: String,
    repository: FnMediaRepository,
    session: FnSession,
    onClick: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    posterWidth: Dp = 178.dp,
    modifier: Modifier = Modifier,
) {
    val reduced = rememberReducedMotion()
    val lite = LocalTvLitePerformance.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)

    Surface(
        onClick = onClick,
        modifier = modifier
            .width(posterWidth)
            .aspectRatio(2f / 3f)
            .zIndex(if (focused) 8f else 0f)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                }
            },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.06f),
            focusedContainerColor = Color.White.copy(alpha = 0.08f),
            pressedContainerColor = Color.White.copy(alpha = 0.08f),
        ),
        scale = ClickableSurfaceDefaults.scale(
            focusedScale = if (reduced || lite) 1.02f else 1.045f,
            pressedScale = 0.98f,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)), shape = shape),
            focusedBorder = Border(border = BorderStroke(2.2.dp, Color.White), shape = shape),
            pressedBorder = Border(border = BorderStroke(2.dp, Color.White), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(
            glow = Glow.None,
            focusedGlow = if (lite) Glow.None else Glow(Color.White.copy(alpha = 0.24f), 14.dp),
            pressedGlow = Glow.None,
        ),
    ) {
        TvPosterImage(
            repository = repository,
            session = session,
            path = posterPath,
            width = 480,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * 桌面端放映厅同款无框元信息条（1:1 复刻 `SpotlightMetaBar.tsx` + `54-spotlight-home.css:946-1025`）：
 * 暖金星标 + 纯白粗体评分 | 年份 | 斜杠分隔题材 | 行内唯一状态圆胶囊（连载中绿底 `#7EE0A8` + 绿点 `#5CE696`）| 集数。
 */
@Composable
internal fun TvSpotlightMetaBar(
    meta: TvSpotlightMeta,
    modifier: Modifier = Modifier,
) {
    val metaShadow = Shadow(
        color = Color.Black.copy(alpha = 0.55f),
        offset = Offset(0f, 1.5f),
        blurRadius = 10f,
    )
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (meta.rating.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                TvAnimatedIcon(
                    imageVector = Icons.Rounded.StarBorder,
                    contentDescription = null,
                    tint = Color(0xFFF5C518),
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = meta.rating,
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(shadow = metaShadow),
                )
            }
        }

        if (meta.year.isNotEmpty()) {
            Text(
                text = meta.year,
                color = Color(0xE6F4F7FC),
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                style = TextStyle(shadow = metaShadow),
                maxLines = 1,
            )
        }

        if (meta.genresLabel.isNotEmpty()) {
            Text(
                text = meta.genresLabel,
                color = Color(0xE6F4F7FC),
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                style = TextStyle(shadow = metaShadow),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (meta.statusText.isNotEmpty()) {
            val pillBg = if (meta.isLiveStatus) Color(0x3834C778) else Color(0x5C788090)
            val pillBorder = if (meta.isLiveStatus) Color(0x5E34C778) else Color(0x45FFFFFF)
            val pillText = if (meta.isLiveStatus) Color(0xFF7EE0A8) else Color(0xF0F5F8FC)
            val dotColor = if (meta.isLiveStatus) Color(0xFF5CE696) else Color(0xC2FFFFFF)

            Row(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(TvMetrics.RadiusPill))
                    .background(pillBg)
                    .border(1.dp, pillBorder, RoundedCornerShape(TvMetrics.RadiusPill))
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = meta.statusText,
                    color = pillText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }

        if (meta.episodesText.isNotEmpty()) {
            Text(
                text = meta.episodesText,
                color = Color(0xE6F4F7FC),
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                style = TextStyle(shadow = metaShadow),
                maxLines = 1,
            )
        }
    }
}

/**
 * 桌面端放映厅同款双行圆角药丸主播放键（1:1 复刻 `54-spotlight-home.css:1049-1134` `.sphot-play-pill`）：
 * - 高 48dp、全圆角、`#F4F5F7` 浅白底（聚焦纯白 `#FFFFFF`）+ `#0E1015` 深色字；
 * - 左侧 `32dp` 浅灰圆底 `rgba(14,16,21,0.08)` 内嵌播放三角；
 * - 右侧双行排版：主标题（继续播放 / 播放）+ 副标题（第 N 集 X% / 年份 电影）；
 * - 底部内嵌 3dp 柔灰续播进度条。
 */
@Composable
internal fun TvSpotlightPlayPill(
    spec: TvHeroPlayButtonSpec,
    onClick: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduced = rememberReducedMotion()
    val lite = LocalTvLitePerformance.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(TvMetrics.RadiusPill)

    Surface(
        onClick = onClick,
        modifier = modifier
            .height(60.dp)
            .zIndex(if (focused) 8f else 0f)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                }
            },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color(0xFFF4F5F7),
            focusedContainerColor = Color.White,
            pressedContainerColor = Color.White,
            contentColor = Color(0xFF0E1015),
            focusedContentColor = Color(0xFF0E1015),
        ),
        scale = ClickableSurfaceDefaults.scale(
            focusedScale = if (reduced || lite) 1.02f else 1.045f,
            pressedScale = 0.97f,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, Color.White.copy(alpha = 0.72f)), shape = shape),
            focusedBorder = Border(border = BorderStroke(2.2.dp, Color.White), shape = shape),
            pressedBorder = Border(border = BorderStroke(2.dp, Color.White), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(
            glow = Glow.None,
            focusedGlow = if (lite) Glow.None else Glow(Color.White.copy(alpha = 0.34f), 14.dp),
            pressedGlow = Glow.None,
        ),
    ) {
        Box(
            modifier = Modifier
                .height(60.dp)
                .drawWithContent {
                    drawContent()
                    // 仅按按钮自身真实渲染宽度绘制底部 4dp 细进度条，不参与测量以免撑宽药丸
                    if (spec.progressPct > 0) {
                        val barH = 4.dp.toPx()
                        val barW = size.width * (spec.progressPct.coerceIn(1, 100) / 100f)
                        drawRect(
                            color = Color(0x290E1015),
                            topLeft = Offset(0f, size.height - barH),
                            size = Size(barW, barH),
                        )
                    }
                },
        ) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 10.dp, end = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color(0x140E1015)),
                    contentAlignment = Alignment.Center,
                ) {
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color(0xFF0E1015),
                        triggerKey = if (focused) "play_${spec.title}_${spec.subtitle}" else null,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = spec.title,
                        color = Color(0xFF0E1015),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 20.sp,
                        maxLines = 1,
                    )
                    if (spec.subtitle.isNotEmpty()) {
                        Text(
                            text = spec.subtitle,
                            color = Color(0x9C0E1015),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 16.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 桌面端放映厅同款通透暗灰「详情 ↗」药丸（1:1 复刻 `54-spotlight-home.css:1136-1166` `.sphot-detail-pill`）。
 */
@Composable
internal fun TvSpotlightDetailPill(
    onClick: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    val lite = LocalTvLitePerformance.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(TvMetrics.RadiusPill)

    Surface(
        onClick = onClick,
        modifier = modifier
            .height(60.dp)
            .zIndex(if (focused) 8f else 0f)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                }
            },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color(0x66788090),
            focusedContainerColor = Color.White,
            pressedContainerColor = Color.White,
            contentColor = Color(0xFAFFFFFF),
            focusedContentColor = palette.primaryActionOn,
        ),
        scale = ClickableSurfaceDefaults.scale(
            focusedScale = if (reduced || lite) 1.02f else 1.045f,
            pressedScale = 0.97f,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, Color.White.copy(alpha = 0.36f)), shape = shape),
            focusedBorder = Border(border = BorderStroke(2.dp, Color.White), shape = shape),
            pressedBorder = Border(border = BorderStroke(2.dp, Color.White), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(
            glow = Glow.None,
            focusedGlow = if (lite) Glow.None else Glow(Color.White.copy(alpha = 0.24f), 12.dp),
            pressedGlow = Glow.None,
        ),
    ) {
        val fg = if (focused) palette.primaryActionOn else Color(0xF5FFFFFF)
        Row(
            modifier = Modifier
                .height(60.dp)
                .padding(horizontal = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Text(
                text = "详情",
                color = fg,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            TvAnimatedIcon(
                imageVector = Icons.Rounded.NorthEast,
                contentDescription = null,
                tint = fg,
                triggerKey = if (focused) "detail_arrow" else null,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
