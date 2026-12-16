package com.anibox.mobile.ui.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import com.anibox.mobile.ui.theme.GlasmioMotion
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.anibox.core.model.TmdbDetailExtras
import com.anibox.core.network.BgmWorkSummary
import com.anibox.core.network.CommunityWorkSummary
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.TraktCommentItem
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxSpace
import java.util.Locale

private val HIST_AVATAR_COLORS = listOf(
    Color(0xFF3E63DD),
    Color(0xFF2B8A4E),
    Color(0xFFD98200),
    Color(0xFF8C72EE),
    Color(0xFF28A3C7),
    Color(0xFFC93B40),
)

/**
 * 详情页「评价与讨论」区块：
 * 1. 最顶部：1:1 复刻原版桌面端 PolarisBgmPanel (.pdt-bgm-scorebox) 10 列竖向评分条形图
 * 2. 中间：AniBox 站内讨论区（均值 + 写评价入口）
 * 3. 下方：优化排版的 Bangumi 中文短评与 TMDB 评价（带头像圆徽、分数胶囊与清晰间距）
 */
@Composable
fun DetailReviewsSection(
    extras: TmdbDetailExtras?,
    bgmSummary: BgmWorkSummary?,
    traktComments: List<TraktCommentItem> = emptyList(),
    communitySummary: CommunityWorkSummary,
    loadingExtras: Boolean,
    loadingBgm: Boolean,
    repository: FnMediaRepository,
    session: FnSession,
    cardBg: Color,
    onOpenWriteReview: () -> Unit,
) {
    val palette = AniBoxColors.palette

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AniBoxSpace.lg),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. 最顶部：1:1 复刻原版 .pdt-bgm-scorebox 10 列竖向柱状条形图
        if (bgmSummary != null) {
            PolarisScoreHistogramBox(summary = bgmSummary, cardBg = cardBg)
        } else if (loadingBgm) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(cardBg)
                    .padding(18.dp),
            ) {
                Text("正在加载评分分布...", fontSize = 12.sp, color = palette.text2)
            }
        }

        // 2. AniBox 站内讨论区
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "AniBox 讨论区",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                    )
                    if (communitySummary.scoreCount > 0) {
                        Text(
                            text = "${String.format(Locale.US, "%.1f", communitySummary.avgScore)} / 5.0 (${communitySummary.scoreCount})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.primary,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.primarySoft)
                        .clickable(onClick = onOpenWriteReview)
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        tint = palette.primary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "写评价",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primary,
                    )
                }
            }

            if (communitySummary.posts.isEmpty() && communitySummary.comments.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(cardBg)
                        .padding(14.dp),
                ) {
                    Text(
                        text = "暂无站内讨论，点击右上角「写评价」抢沙发",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
            } else {
                CommentListCard(cardBg = cardBg) {
                    communitySummary.posts.forEachIndexed { idx, post ->
                        if (idx > 0) HorizontalDivider(color = palette.divider, thickness = 0.6.dp)
                        OptimizedCommentRow(
                            author = post.nick,
                            scoreText = post.score?.let { "$it ★" },
                            dateText = post.createdAtText,
                            title = post.title,
                            body = post.body,
                        )
                    }
                    communitySummary.comments.forEachIndexed { idx, c ->
                        if (idx > 0 || communitySummary.posts.isNotEmpty()) {
                            HorizontalDivider(color = palette.divider, thickness = 0.6.dp)
                        }
                        OptimizedCommentRow(
                            author = c.nick,
                            scoreText = null,
                            dateText = c.createdAtText,
                            title = "",
                            body = c.body,
                        )
                    }
                }
            }
        }

        // 3. 外部影评（Bangumi 短评 / TMDB 评价 / Trakt 热门影评：多源自动切换标签页）
        val bgmComments = bgmSummary?.comments.orEmpty()
        val tmdbReviews = extras?.reviews.orEmpty()
        val availableSources = remember(bgmComments.size, tmdbReviews.size, traktComments.size) {
            buildList {
                if (bgmComments.isNotEmpty()) add("bgm" to "Bangumi (${bgmComments.size})")
                if (tmdbReviews.isNotEmpty()) add("tmdb" to "TMDB (${tmdbReviews.size})")
                if (traktComments.isNotEmpty()) add("trakt" to "Trakt (${traktComments.size})")
            }
        }
        var reviewSourceTab by remember(availableSources) { mutableIntStateOf(0) }
        val activeSourceKey = availableSources.getOrNull(reviewSourceTab)?.first

        if (availableSources.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (availableSources.size > 1) {
                    val activeReviewBg = if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color.White
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(cardBg)
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        availableSources.forEachIndexed { tabIdx, (_, label) ->
                            val selected = reviewSourceTab == tabIdx
                            val tabBg by animateColorAsState(
                                targetValue = if (selected) activeReviewBg else Color.Transparent,
                                animationSpec = tween(180),
                                label = "reviewSrcBg_$tabIdx",
                            )
                            val tabFg by animateColorAsState(
                                targetValue = if (selected) palette.text0 else palette.text2,
                                animationSpec = tween(180),
                                label = "reviewSrcFg_$tabIdx",
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(tabBg)
                                    .clickable { reviewSourceTab = tabIdx }
                                    .padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = tabFg,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                } else {
                    val titleText = when (activeSourceKey) {
                        "bgm" -> "Bangumi 短评 (${bgmComments.size})"
                        "tmdb" -> "TMDB 评价 (${extras?.voteCount ?: tmdbReviews.size})"
                        else -> "Trakt 热门影评 (${traktComments.size})"
                    }
                    Text(
                        text = titleText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                    )
                }

                AnimatedContent(
                    targetState = activeSourceKey,
                    transitionSpec = { GlasmioMotion.tabSwitchTransition() },
                    label = "reviewSourceSwitch",
                ) { sourceKey ->
                CommentListCard(cardBg = cardBg) {
                    when (sourceKey) {
                        "bgm" -> {
                            bgmComments.forEachIndexed { idx, c ->
                                if (idx > 0) HorizontalDivider(color = palette.divider, thickness = 0.6.dp)
                                OptimizedCommentRow(
                                    author = c.nickname,
                                    avatarUrl = c.avatarUrl,
                                    repository = repository,
                                    session = session,
                                    scoreText = if (c.score > 0) "${c.score} 分" else null,
                                    dateText = c.createdAtText,
                                    title = "",
                                    body = c.content,
                                )
                            }
                        }
                        "tmdb" -> {
                            tmdbReviews.forEachIndexed { idx, r ->
                                if (idx > 0) HorizontalDivider(color = palette.divider, thickness = 0.6.dp)
                                OptimizedCommentRow(
                                    author = r.author,
                                    scoreText = r.rating?.let { "${it.toInt()}/10" },
                                    dateText = r.createdAt,
                                    title = "",
                                    body = r.content,
                                )
                            }
                        }
                        "trakt" -> {
                            traktComments.forEachIndexed { idx, c ->
                                if (idx > 0) HorizontalDivider(color = palette.divider, thickness = 0.6.dp)
                                var revealed by remember(c.id) { mutableStateOf(!c.spoiler) }
                                val metaDate = buildString {
                                    if (c.createdAt.isNotBlank()) append(c.createdAt)
                                    if (c.likes > 0) {
                                        if (isNotEmpty()) append("  ")
                                        append("赞 ${c.likes}")
                                    }
                                }
                                if (!revealed) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { revealed = true }
                                            .padding(vertical = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = c.author,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = palette.text0,
                                            )
                                            val rScore = c.rating
                                            if (rScore != null && rScore > 0) {
                                                Text(
                                                    text = "$rScore/10",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = palette.primary,
                                                )
                                            }
                                        }
                                        Text(
                                            text = "含剧透内容，点击查看",
                                            fontSize = 12.sp,
                                            color = palette.text2,
                                        )
                                    }
                                } else {
                                    OptimizedCommentRow(
                                        author = c.author,
                                        scoreText = c.rating?.let { "$it/10" },
                                        dateText = metaDate,
                                        title = "",
                                        body = c.comment,
                                    )
                                }
                            }
                        }
                    }
                }
                }
            }
        } else if (loadingExtras) {
            Text("正在加载外部评价...", fontSize = 12.sp, color = palette.text2)
        }
    }
}

/**
 * 1:1 复刻桌面端 PolarisBgmPanel.tsx:184-218 & 55-polaris-detail.css:2357-2426 (.pdt-bgm-scorebox)
 */
@Composable
private fun PolarisScoreHistogramBox(
    summary: BgmWorkSummary,
    cardBg: Color,
) {
    val palette = AniBoxColors.palette
    val maxCount = (summary.distribution.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
    val trackBg = if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.06f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(cardBg)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // .pdt-bgm-score-top
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = String.format(Locale.US, "%.1f", summary.score),
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text0,
                lineHeight = 32.sp,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (summary.totalVotes > 0) {
                    Text(
                        text = "${summary.totalVotes} 人评分",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
                if (summary.rank > 0) {
                    Text(
                        text = "全站排名 #${summary.rank}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFFBBF24),
                    )
                }
            }
        }

        // .pdt-bgm-hist (10 列等宽竖向条形图，10..1 分从左到右)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            summary.distribution.forEach { (star, count) ->
                val fraction = if (count > 0) (count.toFloat() / maxCount.toFloat()).coerceIn(0.04f, 1f) else 0f
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // .pdt-bgm-hist-track (58dp 高)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(trackBg),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        if (fraction > 0f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight(fraction)
                                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color(0xFFFBBF24), Color(0xFFF59E0B))
                                        )
                                    ),
                            )
                        }
                    }
                    // .pdt-bgm-hist-lbl
                    Text(
                        text = star.toString(),
                        fontSize = 12.sp,
                        color = palette.text2,
                        lineHeight = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun CommentListCard(
    cardBg: Color,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(cardBg),
    ) {
        content()
    }
}

@Composable
private fun OptimizedCommentRow(
    author: String,
    avatarUrl: String? = null,
    repository: FnMediaRepository? = null,
    session: FnSession? = null,
    scoreText: String?,
    dateText: String,
    title: String,
    body: String,
) {
    val palette = AniBoxColors.palette
    val cleanAuthor = author.trim().ifBlank { "匿名用户" }
    val avatarChar = cleanAuthor.firstOrNull()?.uppercaseChar()?.toString() ?: "A"
    val avatarColor = HIST_AVATAR_COLORS[kotlin.math.abs(cleanAuthor.hashCode()) % HIST_AVATAR_COLORS.size]

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (!avatarUrl.isNullOrBlank() && repository != null && session != null) {
            FnPosterImage(
                repository = repository,
                session = session,
                path = avatarUrl,
                width = 180,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(avatarColor.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = avatarChar,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = avatarColor,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = cleanAuthor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!scoreText.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0x28FBBF24))
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = scoreText,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFFBBF24),
                            )
                        }
                    }
                }
                if (dateText.isNotBlank()) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = dateText,
                        fontSize = 11.sp,
                        color = palette.text2,
                    )
                }
            }

            if (title.isNotBlank()) {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                )
            }

            Text(
                text = body,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = palette.text1,
            )
        }
    }
}
