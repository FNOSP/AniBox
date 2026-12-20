package com.anibox.mobile.ui.person

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import com.anibox.core.model.TmdbPersonDetail
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.theme.AniBoxRadius
import com.anibox.mobile.ui.theme.AniBoxSpace
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 演员详情页首屏横幅（对齐手机端 DetailScreen 氛围 + 桌面端 PersonHero 信息层级）：
 * 背景优先代表作横图，无横图则退回头像柔焦；左下角 2:3 竖版肖像 + 右侧姓名/原名/元信息/作品统计。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonHeroHeader(
    displayName: String,
    avatarUrl: String?,
    backdrop: PersonHeroBackdrop,
    info: TmdbPersonDetail?,
    inLibraryCount: Int,
    moreWorksCount: Int,
    totalWorksCount: Int,
    stockReady: Boolean,
    repository: FnMediaRepository,
    session: FnSession,
) {
    val layout = LocalAniBoxLayout.current
    val horizontalPad = if (layout.isTablet) 28.dp else AniBoxSpace.lg
    val portraitWidth = if (layout.isTablet) 114.dp else 88.dp
    val heroHeight = if (layout.isTablet) {
        (layout.heightDp * 0.56f).coerceIn(280f, 380f).dp
    } else {
        296.dp
    }

    val origName = remember(info, displayName) {
        if (info == null) return@remember ""
        when {
            info.originalName.isNotBlank() && info.originalName != displayName -> info.originalName
            else -> info.alsoKnownAs.firstOrNull { it != displayName }.orEmpty()
        }
    }

    val metaLine = remember(info) {
        if (info == null) return@remember ""
        buildList {
            PersonFormat.departmentLabel(info.knownFor).takeIf { it.isNotBlank() }?.let(::add)
            PersonFormat.genderLabel(info.gender).takeIf { it.isNotBlank() }?.let(::add)
            PersonFormat.formatLifespan(info.birthday, info.deathday).takeIf { it.isNotBlank() }?.let(::add)
        }.joinToString(" / ")
    }

    val placeText = info?.placeOfBirth?.trim().orEmpty()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heroHeight),
    ) {
        if (!backdrop.url.isNullOrBlank()) {
            FnPosterImage(
                repository = repository,
                session = session,
                path = backdrop.url,
                width = if (backdrop.isAvatarFallback) 160 else 1280,
                blurRadiusPx = if (backdrop.isAvatarFallback) 14 else 0,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF1A2233)),
            )
        }

        // 顶部留给白色返回箭头 + 状态栏，底部加强暗渐变保障文字对比度
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.42f),
                        0.32f to Color.Black.copy(alpha = 0.24f),
                        0.58f to Color.Black.copy(alpha = 0.66f),
                        0.82f to Color.Black.copy(alpha = 0.84f),
                        1f to Color.Black.copy(alpha = 0.94f),
                    ),
                ),
        )

        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = horizontalPad, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                modifier = Modifier
                    .width(portraitWidth)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(AniBoxRadius.md))
                    .border(
                        width = 0.75.dp,
                        color = Color.White.copy(alpha = 0.22f),
                        shape = RoundedCornerShape(AniBoxRadius.md),
                    )
                    .background(Color.White.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                if (!avatarUrl.isNullOrBlank()) {
                    FnPosterImage(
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
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White.copy(alpha = 0.88f),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = displayName.ifBlank { "未知人物" },
                    fontSize = if (layout.isTablet) 26.sp else 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (origName.isNotBlank()) {
                    Text(
                        text = origName,
                        fontSize = 12.5.sp,
                        color = Color.White.copy(alpha = 0.74f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (metaLine.isNotBlank()) {
                    Text(
                        text = metaLine,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = Color.White.copy(alpha = 0.88f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (placeText.isNotBlank()) {
                    Text(
                        text = placeText,
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FlowRow(
                    modifier = Modifier.padding(top = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HeroStatPill(text = "TMDB", accent = false)
                    if (stockReady && inLibraryCount > 0) {
                        HeroStatPill(text = "库内 $inLibraryCount", accent = true)
                    }
                    val countText = if (stockReady) "更多 $moreWorksCount" else "作品 $totalWorksCount"
                    HeroStatPill(text = countText, accent = false)
                }
            }
        }
    }
}

@Composable
private fun HeroStatPill(
    text: String,
    accent: Boolean,
) {
    val bg = if (accent) Color(0xCC2E6BE6) else Color.White.copy(alpha = 0.16f)
    val borderColor = if (accent) Color(0x667CA8FF) else Color.White.copy(alpha = 0.18f)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(AniBoxRadius.pill))
            .background(bg)
            .border(0.5.dp, borderColor, RoundedCornerShape(AniBoxRadius.pill))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            maxLines = 1,
        )
    }
}
