package com.anibox.mobile.ui.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import com.anibox.mobile.ui.theme.GlasmioMotion
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.model.FnStreamInfo
import com.anibox.core.model.TmdbCastMember
import com.anibox.core.model.TmdbDetailExtras
import com.anibox.core.model.TmdbRecommendation
import com.anibox.core.model.TmdbReviewItem
import com.anibox.core.network.BgmWorkSummary
import com.anibox.core.network.CommunityWorkSummary
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.network.TraktCommentItem
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace
import java.util.Locale

private enum class DetailInfoTab(val label: String) {
    SPECS("媒体规格"),
    ARTWORK("艺术集"),
    CAST("演职员"),
    REVIEWS("评价"),
    RELATED("推荐"),
}

/**
 * 详情页下方极简下划线二级 Tab：完整承接桌面端媒体规格、剧照灯箱、演职员/声优、评价讨论与相关推荐。
 */
@Composable
fun DetailTabsSection(
    streamInfo: FnStreamInfo?,
    selectedMediaGuid: String? = null,
    loadingStream: Boolean,
    tmdbExtras: TmdbDetailExtras?,
    artworkPicks: DetailArtworkPicks,
    bgmSummary: BgmWorkSummary?,
    traktComments: List<TraktCommentItem> = emptyList(),
    communitySummary: CommunityWorkSummary,
    loadingExtras: Boolean,
    loadingBgm: Boolean,
    repository: FnMediaRepository,
    session: FnSession,
    onOpenLightbox: (ArtworkLightboxState) -> Unit,
    onOpenWriteReview: () -> Unit,
    onOpenPerson: (TmdbCastMember) -> Unit = {},
) {
    val palette = AniBoxColors.palette
    var activeTab by remember { mutableStateOf(DetailInfoTab.SPECS) }
    val indicatorColor = if (palette.isDark) Color.White else Color(0xFF161A23)
    val cardBg = if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.56f)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = AniBoxSpace.lg),
            horizontalArrangement = Arrangement.spacedBy(AniBoxSpace.xl),
        ) {
            items(DetailInfoTab.entries, key = { it.name }) { tab ->
                val selected = tab == activeTab
                val textColor by animateColorAsState(
                    targetValue = if (selected) palette.text0 else palette.text2,
                    animationSpec = tween(180),
                    label = "detailTabText_${tab.name}",
                )
                val barWidth by animateDpAsState(
                    targetValue = if (selected) 20.dp else 0.dp,
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = 520f),
                    label = "detailTabBar_${tab.name}",
                )
                Column(
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { activeTab = tab },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = tab.label,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = textColor,
                    )
                    Box(
                        modifier = Modifier
                            .width(barWidth)
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(AniBoxRadius.pill))
                            .background(indicatorColor),
                    )
                }
            }
        }

        AnimatedContent(
            targetState = activeTab,
            transitionSpec = { GlasmioMotion.tabSwitchTransition() },
            label = "detailInfoTabSwitch",
        ) { currentTab ->
        when (currentTab) {
            DetailInfoTab.SPECS -> SpecsCard(streamInfo, selectedMediaGuid, loadingStream, cardBg)
            DetailInfoTab.ARTWORK -> DetailArtworkSection(
                extras = tmdbExtras,
                artworkPicks = artworkPicks,
                loading = loadingExtras,
                repository = repository,
                session = session,
                cardBg = cardBg,
                onOpenLightbox = onOpenLightbox,
            )
            DetailInfoTab.CAST -> CastRail(
                cast = tmdbExtras?.cast.orEmpty(),
                loading = loadingExtras,
                repository = repository,
                session = session,
                cardBg = cardBg,
                onOpenPerson = onOpenPerson,
            )
            DetailInfoTab.REVIEWS -> DetailReviewsSection(
                extras = tmdbExtras,
                bgmSummary = bgmSummary,
                traktComments = traktComments,
                communitySummary = communitySummary,
                loadingExtras = loadingExtras,
                loadingBgm = loadingBgm,
                repository = repository,
                session = session,
                cardBg = cardBg,
                onOpenWriteReview = onOpenWriteReview,
            )
            DetailInfoTab.RELATED -> RecommendationsGrid(
                items = tmdbExtras?.recommendations.orEmpty(),
                loading = loadingExtras,
                repository = repository,
                session = session,
                cardBg = cardBg,
            )
        }
        }
    }
}

@Composable
private fun SpecsCard(
    streamInfo: FnStreamInfo?,
    selectedMediaGuid: String?,
    loadingStream: Boolean,
    cardBg: Color,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AniBoxSpace.lg)
            .clip(RoundedCornerShape(AniBoxRadius.md))
            .background(cardBg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (loadingStream && streamInfo == null) {
            Text("正在读取飞牛媒体轨道信息…", fontSize = 12.sp, color = palette.text2)
        } else if (streamInfo == null) {
            Text("暂无媒体轨道信息", fontSize = 12.sp, color = palette.text2)
        } else {
            val activeVer = streamInfo.mediaVersions.firstOrNull { it.mediaGuid == selectedMediaGuid }
                ?: streamInfo.mediaVersions.firstOrNull()
            val activeMg = activeVer?.mediaGuid?.ifBlank { null } ?: selectedMediaGuid?.ifBlank { null }

            val activeVideos = if (activeMg != null && streamInfo.videoTracks.any { it.mediaGuid == activeMg }) {
                streamInfo.videoTracks.filter { it.mediaGuid == activeMg }
            } else {
                streamInfo.videoTracks
            }
            val activeAudios = if (activeMg != null && streamInfo.audioTracks.any { it.mediaGuid.isNotBlank() }) {
                streamInfo.audioTracks.filter { it.mediaGuid == activeMg || it.mediaGuid.isBlank() }
            } else {
                streamInfo.audioTracks
            }
            val activeSubs = if (activeMg != null && streamInfo.subtitleTracks.any { it.mediaGuid.isNotBlank() }) {
                streamInfo.subtitleTracks.filter { it.mediaGuid == activeMg || it.mediaGuid.isBlank() }
            } else {
                streamInfo.subtitleTracks
            }

            val videoBase = activeVideos.firstOrNull()?.title?.ifBlank { null }
                ?: activeVer?.let { listOf(it.resolution, it.codec, it.hdr).filter { s -> s.isNotBlank() }.joinToString("  ") }
                    ?.ifBlank { null }
                ?: "未知"
            val resolutionPx = activeVer?.resolutionPx?.ifBlank { null } ?: streamInfo.resolutionPx
            val fpsLabel = activeVer?.fpsLabel?.ifBlank { null } ?: streamInfo.fpsLabel
            val bitDepth = activeVer?.bitDepth?.ifBlank { null } ?: streamInfo.bitDepth
            val aspectRatio = activeVer?.aspectRatio?.ifBlank { null } ?: streamInfo.aspectRatio
            val videoExtra = listOf(resolutionPx, fpsLabel, bitDepth, aspectRatio)
                .filter { it.isNotBlank() }
                .joinToString("  /  ")
            val videoSummary = if (videoExtra.isNotBlank()) "$videoBase  ($videoExtra)" else videoBase
            val audioSummary = activeAudios.joinToString("\n") { it.title }.ifBlank { "无" }

            val embeddedSubs = activeSubs.filter { !it.isExternal }
            val externalSubs = activeSubs.filter { it.isExternal }
            val embeddedSubSummary = embeddedSubs.joinToString("\n") { it.title }.ifBlank { "无" }
            val externalSubSummary = externalSubs.joinToString("\n") { it.title }

            val containerFormat = activeVer?.containerFormat?.ifBlank { null } ?: streamInfo.containerFormat
            val fileSizeBytes = activeVer?.sizeBytes?.takeIf { it > 0L } ?: streamInfo.fileSizeBytes
            val bitrateBps = activeVer?.bitrateBps?.takeIf { it > 0L } ?: streamInfo.bitrateBps
            val durationSec = activeVer?.durationSec?.takeIf { it > 0.0 } ?: streamInfo.durationSec
            val mediaFormatSummary = buildList {
                if (containerFormat.isNotBlank()) add(containerFormat)
                if (fileSizeBytes > 0L) add(formatFileSize(fileSizeBytes))
                if (bitrateBps > 0L) add(formatBitrate(bitrateBps))
                if (durationSec > 0.0) add(formatDuration(durationSec))
            }.joinToString("  /  ")

            SpecRow("视频轨", videoSummary, maxLines = 3)
            SpecRow("音轨", audioSummary, maxLines = Int.MAX_VALUE)
            SpecRow("内封字幕", embeddedSubSummary, maxLines = Int.MAX_VALUE)
            if (externalSubSummary.isNotBlank()) {
                SpecRow("外挂字幕", externalSubSummary, maxLines = Int.MAX_VALUE)
            }
            if (mediaFormatSummary.isNotBlank()) {
                SpecRow("媒体规格", mediaFormatSummary, maxLines = 2)
            }
            val fullPath = activeVer?.filePath?.ifBlank { null }
                ?: activeVer?.fileName?.ifBlank { null }
                ?: streamInfo.filePath.ifBlank { streamInfo.fileName }
            if (fullPath.isNotBlank()) {
                SpecRow("文件位置", fullPath, maxLines = Int.MAX_VALUE)
            }
        }
    }
}

@Composable
private fun CastRail(
    cast: List<TmdbCastMember>,
    loading: Boolean,
    repository: FnMediaRepository,
    session: FnSession,
    cardBg: Color,
    onOpenPerson: (TmdbCastMember) -> Unit,
) {
    val palette = AniBoxColors.palette
    if (loading && cast.isEmpty()) {
        EmptyHintCard("正在拉取演职员与声优表…", cardBg)
        return
    }
    if (cast.isEmpty()) {
        EmptyHintCard("TMDB 暂无该作品演职员信息", cardBg)
        return
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = AniBoxSpace.lg),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(cast, key = { "${it.id}_${it.name}_${it.character}" }) { person ->
            Column(
                modifier = Modifier
                    .width(74.dp)
                    .clip(RoundedCornerShape(AniBoxRadius.sm))
                    .clickable { onOpenPerson(person) }
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(cardBg),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!person.profileUrl.isNullOrBlank()) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = person.profileUrl,
                            width = 185,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            text = person.name.take(1),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text1,
                        )
                    }
                }
                Text(
                    text = person.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                if (person.character.isNotBlank()) {
                    Text(
                        text = person.character,
                        fontSize = 11.sp,
                        color = palette.text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReviewsSection(
    extras: TmdbDetailExtras?,
    loading: Boolean,
    cardBg: Color,
) {
    val palette = AniBoxColors.palette
    if (loading && extras == null) {
        EmptyHintCard("正在拉取评分与评价…", cardBg)
        return
    }
    if (extras == null) {
        EmptyHintCard("暂无 TMDB 评分与评价信息", cardBg)
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AniBoxSpace.lg),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 评分概览卡
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(AniBoxRadius.md))
                .background(cardBg)
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = if (extras.voteAverage > 0.0) String.format(Locale.US, "%.1f", extras.voteAverage) else "--",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                Text(
                    text = "TMDB  ${extras.voteCount} 人评分",
                    fontSize = 12.sp,
                    color = palette.text2,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            if (extras.status.isNotBlank()) {
                Text(
                    text = extras.status,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.text1,
                )
            }
        }

        if (extras.genres.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(extras.genres, key = { it }) { g ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(AniBoxRadius.sm))
                            .background(cardBg)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(text = g, fontSize = 12.sp, color = palette.text1)
                    }
                }
            }
        }

        if (extras.reviews.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(AniBoxRadius.md))
                    .background(cardBg)
                    .padding(14.dp),
            ) {
                Text("暂无文字长评", fontSize = 12.sp, color = palette.text2)
            }
        } else {
            extras.reviews.forEach { r ->
                ReviewCard(r, cardBg)
            }
        }
    }
}

@Composable
private fun ReviewCard(
    review: TmdbReviewItem,
    cardBg: Color,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AniBoxRadius.md))
            .background(cardBg)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = review.author,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
            )
            val rightMeta = buildList {
                review.rating?.let { add("${it.toInt()} / 10") }
                if (review.createdAt.isNotBlank()) add(review.createdAt)
            }.joinToString("  ")
            if (rightMeta.isNotBlank()) {
                Text(text = rightMeta, fontSize = 11.sp, color = palette.text2)
            }
        }
        Text(
            text = review.content,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = palette.text1,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RecommendationsGrid(
    items: List<TmdbRecommendation>,
    loading: Boolean,
    repository: FnMediaRepository,
    session: FnSession,
    cardBg: Color,
) {
    val palette = AniBoxColors.palette
    if (loading && items.isEmpty()) {
        EmptyHintCard("正在拉取相关推荐…", cardBg)
        return
    }
    if (items.isEmpty()) {
        EmptyHintCard("暂无相关推荐作品", cardBg)
        return
    }
    Column(
        modifier = Modifier.padding(horizontal = AniBoxSpace.lg),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items.chunked(3).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                row.forEach { rec ->
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(AniBoxRadius.md)),
                        ) {
                            FnPosterImage(
                                repository = repository,
                                session = session,
                                path = rec.posterUrl,
                                width = 342,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (rec.voteAverage > 0.0) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0xA6000000))
                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "%.1f", rec.voteAverage),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                }
                            }
                        }
                        Text(
                            text = rec.title,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.text0,
                            maxLines = 2,
                            lineHeight = 16.sp,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                repeat(3 - row.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun EmptyHintCard(
    text: String,
    cardBg: Color,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AniBoxSpace.lg)
            .clip(RoundedCornerShape(AniBoxRadius.md))
            .background(cardBg)
            .padding(14.dp),
    ) {
        Text(text = text, fontSize = 12.sp, color = palette.text2)
    }
}

@Composable
private fun SpecRow(
    label: String,
    value: String,
    maxLines: Int = 1,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = palette.text2,
            modifier = Modifier.width(60.dp),
        )
        Text(
            text = value,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text0,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun formatFileSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb)
    }
}

private fun formatBitrate(bps: Long): String {
    val mbps = bps / 1_000_000.0
    return if (mbps >= 1.0) {
        String.format(Locale.US, "%.1f Mbps", mbps)
    } else {
        String.format(Locale.US, "%d kbps", (bps / 1000L).coerceAtLeast(1L))
    }
}

private fun formatDuration(sec: Double): String {
    val totalSec = sec.toInt().coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "${h}小时${m}分" else "${m}分${s}秒"
}
