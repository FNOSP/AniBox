package com.anibox.tv.ui.person

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import com.anibox.core.model.TmdbPersonDetail
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * TV 端演职人员电影级首屏横幅：
 * - 氛围背景：优先代表作高清横图，无则降级演员肖像柔暗化兜底，叠加左暗角与底部十段羽化；
 * - 左上角返回胶囊（获焦自动平滑回顶）；
 * - 左下角 2:3 竖版大肖像 + 姓名 / 原名 / 身份与生平 / 出生地 / 已入库与未入库快捷跳转胶囊 / 简介展开切换。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TvPersonHeroSection(
    displayName: String,
    avatarUrl: String?,
    backdrop: TvPersonHeroBackdrop,
    info: TmdbPersonDetail?,
    inLibraryCount: Int,
    notInLibraryCount: Int,
    stockReady: Boolean,
    bioExpanded: Boolean,
    onToggleBio: () -> Unit,
    onJumpInLibrary: () -> Unit,
    onJumpNotInLibrary: () -> Unit,
    onMoveDownFromHero: () -> Boolean,
    onBack: () -> Unit,
    onHeroFocus: () -> Unit,
    backFocusRequester: FocusRequester,
    primaryActionFocusRequester: FocusRequester,
    repository: FnMediaRepository,
    session: FnSession?,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val origName = remember(info, displayName) {
        if (info == null) return@remember ""
        when {
            info.originalName.isNotBlank() && info.originalName != displayName -> info.originalName
            else -> info.alsoKnownAs.firstOrNull { it != displayName }.orEmpty()
        }
    }
    val metaTags = remember(info) {
        if (info == null) return@remember emptyList<String>()
        buildList {
            TvPersonDomain.departmentLabel(info.knownFor).takeIf { it.isNotBlank() }?.let(::add)
            TvPersonDomain.genderLabel(info.gender).takeIf { it.isNotBlank() }?.let(::add)
            TvPersonDomain.formatLifespan(info.birthday, info.deathday).takeIf { it.isNotBlank() }?.let(::add)
            info.placeOfBirth.trim().takeIf { it.isNotBlank() }?.let(::add)
        }
    }
    val bio = info?.biography?.trim().orEmpty()
    val canExpandBio = bio.length > 72 || bio.contains('\n')

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(366.dp),
    ) {
        if (!backdrop.url.isNullOrBlank()) {
            TvPosterImage(
                repository = repository,
                session = session,
                path = backdrop.url,
                width = if (backdrop.isAvatarFallback) 420 else 1600,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.canvas),
            )
        }

        // 左侧电影暗角 + 头像兜底时压暗柔化保证文字清晰可读
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.00f to palette.canvas.copy(alpha = if (backdrop.isAvatarFallback) 0.94f else 0.92f),
                        0.48f to palette.canvas.copy(alpha = if (backdrop.isAvatarFallback) 0.80f else 0.66f),
                        0.78f to palette.canvas.copy(alpha = if (backdrop.isAvatarFallback) 0.68f else 0.24f),
                        1.00f to palette.canvas.copy(alpha = if (backdrop.isAvatarFallback) 0.60f else 0.08f),
                    ),
                ),
        )
        // 底部平滑羽化进全站浅冷灰画布
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(220.dp)
                .background(
                    Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        0.45f to palette.canvas.copy(alpha = 0.50f),
                        0.85f to palette.canvas.copy(alpha = 0.92f),
                        1.00f to palette.canvas,
                    ),
                ),
        )

        // 左上角返回按钮（获焦自动滚回绝对顶部）
        TvActionPill(
            onClick = onBack,
            horizontalPadding = 18.dp,
            verticalPadding = 10.dp,
            onFocusChange = { if (it) onHeroFocus() },
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = TvMetrics.OverscanHorizontal, top = 26.dp)
                .focusRequester(backFocusRequester)
                .focusProperties {
                    up = FocusRequester.Cancel
                    left = FocusRequester.Cancel
                },
        ) { _, fg ->
            TvAnimatedIcon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = fg,
                modifier = Modifier.size(22.dp),
            )
            Text("返回", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        }

        // 左下角肖像与演职人员主体资料
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            val portraitShape = RoundedCornerShape(TvMetrics.RadiusMd)
            Box(
                modifier = Modifier
                    .width(136.dp)
                    .aspectRatio(2f / 3f)
                    .clip(portraitShape)
                    .border(1.dp, Color.White.copy(alpha = 0.24f), portraitShape)
                    .background(palette.surface1),
                contentAlignment = Alignment.Center,
            ) {
                if (!avatarUrl.isNullOrBlank()) {
                    TvPosterImage(
                        repository = repository,
                        session = session,
                        path = avatarUrl,
                        width = 500,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = displayName.take(1).ifBlank { "?" },
                        color = palette.textSecondary,
                        fontSize = 44.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 36.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = displayName.ifBlank { "未知演职人员" },
                        color = palette.textPrimary,
                        fontSize = 36.sp,
                        lineHeight = 42.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (origName.isNotBlank()) {
                        Text(
                            text = origName,
                            color = palette.textSecondary.copy(alpha = 0.82f),
                            fontSize = 17.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (metaTags.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        metaTags.forEach { tag ->
                            PersonMetaBadge(text = tag)
                        }
                    }
                }

                if (bio.isNotBlank()) {
                    Text(
                        text = bio,
                        color = palette.textSecondary.copy(alpha = 0.94f),
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                // 快捷跳转与简介操作胶囊（按钮完整无省略，聚焦自动回顶）
                FlowRow(
                    modifier = Modifier
                        .onFocusChanged { if (it.hasFocus) onHeroFocus() }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown) {
                                onMoveDownFromHero()
                            } else {
                                false
                            }
                        }
                        .focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val hasInLibBtn = stockReady && inLibraryCount > 0
                    val hasNotInLibBtn = notInLibraryCount > 0
                    if (hasInLibBtn) {
                        TvActionPill(
                            onClick = onJumpInLibrary,
                            primary = true,
                            horizontalPadding = 22.dp,
                            verticalPadding = 11.dp,
                            modifier = Modifier
                                .focusRequester(primaryActionFocusRequester)
                                .focusProperties { left = FocusRequester.Cancel },
                        ) { _, fg ->
                            TvAnimatedIcon(
                                imageVector = Icons.Rounded.Inventory2,
                                contentDescription = null,
                                tint = fg,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "已入库作品 $inLibraryCount",
                                color = fg,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    if (hasNotInLibBtn) {
                        TvActionPill(
                            onClick = onJumpNotInLibrary,
                            primary = !hasInLibBtn,
                            selected = !hasInLibBtn,
                            horizontalPadding = 22.dp,
                            verticalPadding = 11.dp,
                            modifier = Modifier
                                .then(if (!hasInLibBtn) Modifier.focusRequester(primaryActionFocusRequester) else Modifier)
                                .focusProperties { if (!hasInLibBtn) left = FocusRequester.Cancel },
                        ) { _, fg ->
                            TvAnimatedIcon(
                                imageVector = Icons.Rounded.Movie,
                                contentDescription = null,
                                tint = fg,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "未入库作品 $notInLibraryCount",
                                color = fg,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    if (canExpandBio) {
                        TvActionPill(
                            onClick = onToggleBio,
                            selected = bioExpanded,
                            horizontalPadding = 20.dp,
                            verticalPadding = 11.dp,
                            modifier = Modifier
                                .then(if (!hasInLibBtn && !hasNotInLibBtn) Modifier.focusRequester(primaryActionFocusRequester) else Modifier),
                        ) { _, fg ->
                            TvAnimatedIcon(
                                imageVector = if (bioExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = fg,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = if (bioExpanded) "收起简介" else "展开简介",
                                color = fg,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonMetaBadge(text: String) {
    val palette = TvThemeTokens.palette
    val shape = RoundedCornerShape(8.dp)
    Text(
        text = text,
        color = palette.textPrimary.copy(alpha = 0.90f),
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(shape)
            .background(Color.White.copy(alpha = 0.12f))
            .border(0.8.dp, palette.glassBorder, shape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
