package com.anibox.mobile.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.MultiRatingItem
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 平板模式详情页影院级左右分栏 Hero 头区（Apple TV+ / Infuse iPad 风格）：
 * 宽幅剧照底图之上，左侧展示带精致阴影的 2:3 大竖版海报，右侧展示透明 Logo / 片名、
 * 元数据、多平台评分、大尺寸播放/收藏/评分按钮与简介。
 */
@Composable
internal fun DetailTabletHero(
    detail: FnMediaItem?,
    effectiveBackdrop: String?,
    effectivePoster: String?,
    effectiveLogo: String?,
    metaLine: String,
    hasVisibleMultiRatings: Boolean,
    multiRatings: List<MultiRatingItem>,
    fallbackTmdbRating: Double?,
    enabledRatingSources: Set<String>,
    hasLocalPlayable: Boolean,
    useOnlinePrimary: Boolean,
    primaryEnabled: Boolean,
    playBtnLabel: String,
    onlineQuickPlay: OnlineQuickPlayState,
    bookmarked: Boolean,
    starred: Boolean,
    overviewExpanded: Boolean,
    repository: FnMediaRepository,
    session: FnSession,
    onPrimaryPlay: () -> Unit,
    onToggleBookmark: () -> Unit,
    onToggleStar: () -> Unit,
    onToggleOverview: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val layout = LocalAniBoxLayout.current
    val posterWidth = if (layout.isExpanded) 196.dp else 164.dp

    Box(
        modifier = Modifier
            .fillMaxWidth(),
    ) {
        // 宽幅剧照氛围背景
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (layout.isExpanded) 430.dp else 390.dp),
        ) {
            FnPosterImage(
                repository = repository,
                session = session,
                path = effectiveBackdrop,
                width = 1440,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.42f),
                            0.45f to Color.Black.copy(alpha = 0.52f),
                            0.85f to Color.Black.copy(alpha = 0.78f),
                            1f to Color.Transparent,
                        ),
                    ),
            )
        }

        // 左右分栏核心内容
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    start = layout.horizontalPadding,
                    end = layout.horizontalPadding,
                    top = 56.dp,
                    bottom = 12.dp,
                ),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            // 左侧 2:3 大竖版海报
            FnPosterImage(
                repository = repository,
                session = session,
                path = effectivePoster,
                width = 640,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(posterWidth)
                    .aspectRatio(2f / 3f)
                    .shadow(18.dp, RoundedCornerShape(18.dp))
                    .clip(RoundedCornerShape(18.dp)),
            )

            // 右侧标题 + 评分 + 按钮 + 简介
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!effectiveLogo.isNullOrBlank()) {
                    FnPosterImage(
                        repository = repository,
                        session = session,
                        path = effectiveLogo,
                        width = 900,
                        contentScale = ContentScale.Fit,
                        alignment = Alignment.CenterStart,
                        fallbackColorA = Color.Transparent,
                        fallbackColorB = Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth(0.65f)
                            .height(68.dp),
                    )
                } else {
                    Text(
                        text = detail?.title.orEmpty(),
                        fontSize = 28.sp,
                        lineHeight = 34.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (metaLine.isNotBlank()) {
                    Text(
                        text = metaLine,
                        fontSize = 14.sp,
                        color = Color.White.copy(alpha = 0.88f),
                    )
                }

                if (hasVisibleMultiRatings) {
                    MultiRatingsRow(
                        ratings = multiRatings,
                        fallbackTmdb = fallbackTmdbRating,
                        enabledSources = enabledRatingSources,
                    )
                }

                // 操作按钮行
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .height(48.dp)
                            .clip(RoundedCornerShape(AniBoxRadius.md))
                            .background(if (primaryEnabled) Color.White else Color.White.copy(alpha = 0.2f))
                            .clickable(enabled = primaryEnabled, onClick = onPrimaryPlay)
                            .padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasLocalPlayable || (useOnlinePrimary && !onlineQuickPlay.searching)) {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = if (primaryEnabled) Color(0xFF141821) else Color.White.copy(alpha = 0.7f),
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = when {
                                hasLocalPlayable -> playBtnLabel
                                useOnlinePrimary -> onlineQuickPlay.label
                                else -> "暂未入库"
                            },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (primaryEnabled) Color(0xFF141821) else Color.White.copy(alpha = 0.7f),
                            maxLines = 1,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(AniBoxRadius.md))
                            .liquidGlassSurface(cornerRadius = AniBoxRadius.md, isDark = true, strong = true)
                            .clickable(onClick = onToggleBookmark),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (bookmarked) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = "收藏",
                            tint = if (bookmarked) palette.primary else Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(AniBoxRadius.md))
                            .liquidGlassSurface(cornerRadius = AniBoxRadius.md, isDark = true, strong = true)
                            .clickable(onClick = onToggleStar),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (starred) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                            contentDescription = "评分",
                            tint = if (starred) Color(0xFFE5A033) else Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                val overview = detail?.overview?.trim().orEmpty()
                if (overview.isNotBlank()) {
                    Text(
                        text = overview,
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = Color.White.copy(alpha = 0.88f),
                        maxLines = if (overviewExpanded) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onToggleOverview,
                        ),
                    )
                }
            }
        }
    }
}
