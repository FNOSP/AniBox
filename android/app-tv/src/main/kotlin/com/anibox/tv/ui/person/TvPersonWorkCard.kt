package com.anibox.tv.ui.person

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import java.util.Locale

/**
 * TV 端单张参演作品 2:3 海报卡（同时服务「已入库作品」与「未入库作品」分区）：
 * - 已入库作品右上角展示清晰「已入库」蓝底角标，点击直达飞牛库内详情页立即可播；
 * - 未入库作品右上角展示星标评分，点击直达详情页自动联动在线源搜源播放；
 * - 底部海报内柔暗条展示饰演角色名或职位，海报下方双行大字展示片名与年份/类型。
 */
@Composable
internal fun TvPersonWorkCard(
    entry: TvPersonWorkEntry,
    repository: FnMediaRepository,
    session: FnSession?,
    isRowStart: Boolean,
    isRowEnd: Boolean,
    cardFocusRequester: FocusRequester? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val work = entry.work
    val posterPath = work.posterUrl?.takeIf { it.isNotBlank() } ?: entry.libraryItem?.posterPath
    val roleText = TvPersonDomain.cleanRoleLabel(work)
    val metaLine = TvPersonDomain.formatWorkMeta(work)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TvFocusCard(
            onClick = onClick,
            shape = RoundedCornerShape(TvMetrics.RadiusMd),
            focusedScale = 1.055f,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .then(if (cardFocusRequester != null) Modifier.focusRequester(cardFocusRequester) else Modifier)
                .focusProperties {
                    if (isRowStart) left = FocusRequester.Cancel
                    if (isRowEnd) right = FocusRequester.Cancel
                },
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (!posterPath.isNullOrBlank()) {
                    TvPosterImage(
                        repository = repository,
                        session = session,
                        path = posterPath,
                        width = 440,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(palette.surface2),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = work.title.take(1).ifBlank { "?" },
                            color = palette.textSecondary,
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                // 右上角状态/评分角标
                if (entry.owned) {
                    Text(
                        text = "已入库",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xE62E6BE6))
                            .border(0.8.dp, Color(0x809EC0FF), RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                } else if (work.voteAverage > 0.0) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0x99353B48))
                            .border(0.6.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TvAnimatedIcon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = palette.gold,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f", work.voteAverage),
                            color = palette.gold,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                // 海报底缘饰演角色/职位柔暗托底
                if (roleText.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    1.0f to Color.Black.copy(alpha = 0.82f),
                                ),
                            )
                            .padding(start = 10.dp, end = 10.dp, top = 24.dp, bottom = 9.dp),
                    ) {
                        Text(
                            text = roleText,
                            color = Color.White.copy(alpha = 0.94f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = work.title.ifBlank { "未命名作品" },
                color = palette.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (metaLine.isNotBlank()) {
                Text(
                    text = metaLine,
                    color = palette.textSecondary.copy(alpha = 0.80f),
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 演职人员页 5 列自适应网格单行组件（避免嵌套网格高度冲突，保证遥控器逐行流畅滚屏）。
 */
@Composable
internal fun TvPersonWorkGridRow(
    row: List<TvPersonWorkEntry>,
    columns: Int,
    firstCardFocusRequester: FocusRequester? = null,
    onMoveUp: (() -> Boolean)? = null,
    repository: FnMediaRepository,
    session: FnSession?,
    onOpen: (TvPersonWorkEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = TvMetrics.OverscanHorizontal)
            .then(
                if (onMoveUp != null) {
                    Modifier.onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                            onMoveUp()
                        } else {
                            false
                        }
                    }
                } else {
                    Modifier
                },
            )
            .focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        row.forEachIndexed { idx, entry ->
            TvPersonWorkCard(
                entry = entry,
                repository = repository,
                session = session,
                isRowStart = idx == 0,
                isRowEnd = idx == row.lastIndex,
                cardFocusRequester = if (idx == 0) firstCardFocusRequester else null,
                onClick = { onOpen(entry) },
                modifier = Modifier.weight(1f),
            )
        }
        repeat((columns - row.size).coerceAtLeast(0)) {
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

/**
 * 分区标题行（如「已入库作品」+ 蓝色语义胶囊 / 「未入库作品」+ 浅灰胶囊）。
 */
@Composable
internal fun TvPersonSectionHeader(
    title: String,
    badge: String,
    accent: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val badgeShape = RoundedCornerShape(TvMetrics.RadiusPill)
    val badgeBg = if (accent) Color(0x3D6BA6FF) else Color.White.copy(alpha = 0.12f)
    val badgeBorder = if (accent) Color(0x706BA6FF) else palette.glassBorder
    val badgeFg = if (accent) Color(0xFFB5D2FF) else palette.textSecondary

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = TvMetrics.OverscanHorizontal),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = badge,
            color = badgeFg,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(badgeShape)
                .background(badgeBg)
                .border(0.8.dp, badgeBorder, badgeShape)
                .padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}

/**
 * 未入库作品的媒体类型筛选药丸栏（全部 / 剧集 / 电影）。
 */
@Composable
internal fun TvPersonFilterBar(
    active: TvPersonWorkFilter,
    totalCount: Int,
    seriesCount: Int,
    movieCount: Int,
    onSelect: (TvPersonWorkFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = listOf(
        Triple(TvPersonWorkFilter.ALL, "全部", totalCount),
        Triple(TvPersonWorkFilter.SERIES, "剧集", seriesCount),
        Triple(TvPersonWorkFilter.MOVIE, "电影", movieCount),
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = TvMetrics.OverscanHorizontal)
            .focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { idx, (filter, label, count) ->
            TvActionPill(
                onClick = { onSelect(filter) },
                selected = filter == active,
                horizontalPadding = 20.dp,
                verticalPadding = 9.dp,
                modifier = Modifier.focusProperties {
                    if (idx == 0) left = FocusRequester.Cancel
                    if (idx == options.lastIndex) right = FocusRequester.Cancel
                },
            ) { _, fg ->
                Text(
                    text = "$label $count",
                    color = fg,
                    fontSize = 16.sp,
                    fontWeight = if (filter == active) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}
