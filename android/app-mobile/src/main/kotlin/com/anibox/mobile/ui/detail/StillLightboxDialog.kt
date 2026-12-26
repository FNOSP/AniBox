package com.anibox.mobile.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.components.FnPosterImage
import kotlinx.coroutines.launch

data class ArtworkLightboxState(
    val urls: List<String>,
    val initialIndex: Int,
    val roleKey: String,
    val roleLabel: String,
)

/**
 * 微磨砂艺术图居中查看器（配合底层 DetailScreen 实时 blur 实现全屏微磨砂）：
 * - 背景微磨砂虚化，不遮盖黑边；
 * - 大图全宽居中展示；
 * - 操作按钮与指示点居中紧贴图片下方。
 */
@Composable
fun ArtworkLightboxOverlay(
    urls: List<String>,
    initialIndex: Int,
    roleLabel: String,
    pickedUrl: String?,
    session: FnSession,
    repository: FnMediaRepository,
    onSelectAsDefault: (String) -> Unit,
    onResetDefault: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (urls.isEmpty()) return
    BackHandler(onBack = onDismiss)

    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, urls.lastIndex),
        pageCount = { urls.size },
    )
    val indicatorState = rememberLazyListState()

    LaunchedEffect(pagerState.currentPage) {
        val idx = pagerState.currentPage
        if (idx in urls.indices) {
            indicatorState.animateScrollToItem((idx - 4).coerceAtLeast(0))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.28f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val isPoster = roleLabel == "海报"
        val pagerWidthFraction = if (isPoster) 0.86f else 1f
        val pagerAspectRatio = if (isPoster) 2f / 3f else 16f / 9f

        // 封面/剧照/Logo 居中展示（预留底部固定操作区空间）
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = if (isPoster) 76.dp else 40.dp)
                .fillMaxWidth(pagerWidthFraction)
                .aspectRatio(pagerAspectRatio),
        ) { page ->
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                FnPosterImage(
                    repository = repository,
                    session = session,
                    path = urls[page],
                    width = 1280,
                    contentScale = ContentScale.Fit,
                    fallbackColorA = Color.Transparent,
                    fallbackColorB = Color.Transparent,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                )
            }
        }

        // 统一以封面底部黄金位置固定操作按钮与指示点（剧照 / 海报 / Logo 全部一致）
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 44.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val currentUrl = urls.getOrNull(pagerState.currentPage).orEmpty()
            val isCurrentPicked = !pickedUrl.isNullOrBlank() && currentUrl == pickedUrl
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (isCurrentPicked) Color.White else Color.White.copy(alpha = 0.18f)
                        )
                        .clickable(enabled = !isCurrentPicked && currentUrl.isNotBlank()) {
                            onSelectAsDefault(currentUrl)
                            scope.launch { pagerState.scrollToPage(0) }
                        }
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = if (isCurrentPicked) "当前默认" else "设为默认",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isCurrentPicked) Color.Black else Color.White,
                    )
                }

                if (!pickedUrl.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .clickable { onResetDefault() }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = "恢复默认",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.92f),
                        )
                    }
                }
            }

            if (urls.size > 1) {
                LazyRow(
                    state = indicatorState,
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(urls.size) { idx ->
                        val active = idx == pagerState.currentPage
                        Box(
                            modifier = Modifier
                                .size(width = if (active) 16.dp else 6.dp, height = 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (active) Color.White else Color.White.copy(alpha = 0.42f)
                                )
                                .clickable {
                                    scope.launch { pagerState.animateScrollToPage(idx) }
                                },
                        )
                    }
                }
            }
        }
    }
}
