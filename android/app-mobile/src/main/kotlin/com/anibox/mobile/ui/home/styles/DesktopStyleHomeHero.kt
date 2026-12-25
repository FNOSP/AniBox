package com.anibox.mobile.ui.home.styles

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 平板模式沉浸式影院 Hero（对齐参考图比例与视觉）：
 * - 全屏宽幅高清横版剧照（约 64% 屏高，288~430dp），让下方「继续观看」模块直接露出一整排；
 * - 底部无缝黑化融入 #0A0C10 深色影院底面，左侧柔和暗角不遮挡中央主角；
 * - 左中内容区：类型小标 + 透明 Logo/标题 + 年份/元数据/金色评分 + 3 行简介 + 白色紧凑「播放」胶囊与圆形磨砂详情钮。
 */
@Composable
internal fun DesktopStyleHomeHero(
    slides: List<ShowcaseSlide>,
    rippleState: HeroRippleCarouselState,
    baseBg: Color,
    repository: FnMediaRepository?,
    session: FnSession?,
    autoPlayPaused: Boolean = false,
    cycleDurationMs: Int = 8000,
    onOpenPlayer: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    if (slides.isEmpty()) return
    val layout = LocalAniBoxLayout.current
    val scope = rememberCoroutineScope()
    val isShortLandscape = layout.heightDp < 520
    // 真平板大屏（heightDp >= 600）按 7:3 黄金比例；车机矮横屏按紧凑比例防止内容顶穿或按钮被裁
    val heroHeight = when {
        layout.heightDp >= 600 -> (layout.heightDp * 0.70f).coerceIn(420f, 660f).dp
        isShortLandscape -> (layout.heightDp * 0.66f).coerceIn(232f, 340f).dp
        else -> (layout.heightDp * 0.56f).coerceIn(252f, 380f).dp
    }

    val progress = rippleState.progress.coerceIn(0f, 1f)
    val showingTo = rippleState.isTransitioning && progress >= 0.45f
    val displayIndex = (if (showingTo) rippleState.toPage else rippleState.fromPage)
        .coerceIn(0, slides.lastIndex)
    val slide = slides[displayIndex]

    val overlayAlpha = if (!rippleState.isTransitioning) {
        1f
    } else if (progress < 0.45f) {
        (1f - progress / 0.45f).coerceIn(0f, 1f)
    } else {
        ((progress - 0.45f) / 0.55f).coerceIn(0f, 1f)
    }
    val overlayShiftPx = if (!rippleState.isTransitioning) {
        0f
    } else if (progress < 0.45f) {
        -rippleState.direction * (progress / 0.45f) * 32f
    } else {
        rippleState.direction * (1f - (progress - 0.45f) / 0.55f) * 32f
    }

    val typeTag = when (slide.subtitle) {
        "TV" -> "剧集  最近更新"
        "Movie" -> "电影  精选推荐"
        else -> "精选推荐"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heroHeight)
            .heroRippleDragGesture(state = rippleState, scope = scope)
            .clickable { onOpenDetail(slide.id) },
    ) {
        HeroRippleBackdrop(
            slides = slides,
            state = rippleState,
            repository = repository,
            session = session,
            imageWidth = 1600,
            bottomFadeStart = 1f,
            modifier = Modifier.fillMaxSize(),
        )

        // 顶部柔和渐隐，托起状态栏与居中悬浮胶囊
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(84.dp)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.56f),
                        0.6f to Color.Black.copy(alpha = 0.22f),
                        1f to Color.Transparent,
                    ),
                ),
        )

        // 左侧平滑暗角（柔和局部托起左中白字与按钮，底缘不污染主题浅底）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.00f to Color.Black.copy(alpha = 0.62f),
                        0.28f to Color.Black.copy(alpha = 0.36f),
                        0.54f to Color.Black.copy(alpha = 0.08f),
                        0.72f to Color.Transparent,
                        1.00f to Color.Transparent,
                    ),
                ),
        )

        // 底部高阶十段平滑缓动羽化渐变：直接由透明丝滑融入当前主题底色（消除黑→白灰脏断层）
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(if (layout.heightDp >= 600) 156.dp else 112.dp)
                .background(
                    Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        0.18f to baseBg.copy(alpha = 0.04f),
                        0.36f to baseBg.copy(alpha = 0.14f),
                        0.52f to baseBg.copy(alpha = 0.32f),
                        0.68f to baseBg.copy(alpha = 0.56f),
                        0.82f to baseBg.copy(alpha = 0.80f),
                        0.93f to baseBg.copy(alpha = 0.95f),
                        1.00f to baseBg,
                    ),
                ),
        )

        // 左中内容区（限宽 46%，避免压住中央主角；矮横屏车机自动收紧尺寸防顶部重叠或裁剪）
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .statusBarsPadding()
                .fillMaxWidth(if (isShortLandscape) 0.56f else 0.46f)
                .padding(
                    start = if (isShortLandscape) 20.dp else 28.dp,
                    top = if (layout.useTabletTopCapsule) 52.dp else 12.dp,
                    bottom = when {
                        layout.heightDp >= 600 -> 42.dp
                        isShortLandscape -> 16.dp
                        else -> 24.dp
                    },
                )
                .graphicsLayer {
                    alpha = overlayAlpha
                    translationX = overlayShiftPx
                },
            verticalArrangement = Arrangement.spacedBy(
                when {
                    layout.heightDp >= 600 -> 10.dp
                    isShortLandscape -> 5.dp
                    else -> 8.dp
                }
            ),
        ) {
                    Text(
                        text = typeTag,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.84f),
                        maxLines = 1,
                    )

                    if (!slide.logoPath.isNullOrBlank()) {
                        FnPosterImage(
                            repository = repository,
                            session = session,
                            path = slide.logoPath,
                            width = 960,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            fallbackColorA = Color.Transparent,
                            fallbackColorB = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth(0.84f)
                                .height(if (isShortLandscape) 42.dp else 62.dp),
                        )
                    } else {
                        Text(
                            text = slide.title,
                            fontSize = if (isShortLandscape) 20.sp else 24.sp,
                            lineHeight = if (isShortLandscape) 25.sp else 30.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = if (isShortLandscape) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val cleanedMeta = slide.meta
                            .split("  ")
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && !it.endsWith("分") }
                            .joinToString("  ")
                        if (cleanedMeta.isNotBlank()) {
                            Text(
                                text = cleanedMeta,
                                fontSize = 12.5.sp,
                                color = Color.White.copy(alpha = 0.86f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (slide.voteAverage > 0.0) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = Color(0xFFF5C518),
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = String.format("%.1f", slide.voteAverage),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFF5C518),
                                )
                            }
                        }
                    }

                    if (slide.overview.isNotBlank()) {
                        Text(
                            text = slide.overview,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = Color.White.copy(alpha = 0.78f),
                            maxLines = if (isShortLandscape) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 白底黑字紧凑「播放」胶囊
                        Row(
                            modifier = Modifier
                                .height(40.dp)
                                .glasmioPressScale(0.96f)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White)
                                .clickable { onOpenPlayer(slide.id) }
                                .padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color(0xFF11141C),
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "播放",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF11141C),
                            )
                        }

                        // 圆形半透玻璃详情按钮
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .glasmioPressScale(0.94f)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.16f))
                                .clickable { onOpenDetail(slide.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = "详情",
                                tint = Color.White,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
        }

        HeroProgressDots(
            count = slides.size,
            currentPage = rippleState.currentPage,
            cycleDurationMs = cycleDurationMs,
            paused = autoPlayPaused,
            dotSize = 5.dp,
            activeWidth = 28.dp,
            onSelectPage = { idx ->
                rippleState.animateToPage(targetPage = idx, scope = scope)
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 28.dp, bottom = if (layout.heightDp >= 600) 29.dp else 17.dp),
        )
    }
}
