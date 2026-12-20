package com.anibox.mobile.ui.home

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.anibox.mobile.ui.components.SkeletonBox
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxSpace
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 首页首次加载扫光骨架屏（替代旧版静态 previewFeed 假文字占位）。
 */
@Composable
fun HomeLoadingSkeleton(
    modifier: Modifier = Modifier,
) {
    val isDark = AniBoxColors.palette.isDark
    val layout = LocalAniBoxLayout.current
    val horizontalPad = layout.horizontalPadding

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState(), enabled = false)
            .padding(bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(layout.sectionGap),
    ) {
        // 1. 顶部主推 Hero 骨架
        SkeletonBox(
            isDark = isDark,
            cornerRadius = if (layout.isTablet) 20.dp else 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (layout.isTablet) {
                        Modifier
                            .padding(horizontal = horizontalPad)
                            .height(340.dp)
                    } else {
                        Modifier.aspectRatio(0.76f)
                    }
                ),
        )

        // 2. 继续观看骨架行
        Column(
            modifier = Modifier.padding(horizontal = horizontalPad),
            verticalArrangement = Arrangement.spacedBy(AniBoxSpace.sm),
        ) {
            SkeletonBox(
                isDark = isDark,
                cornerRadius = 6.dp,
                modifier = Modifier
                    .width(86.dp)
                    .height(18.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AniBoxSpace.md),
            ) {
                repeat(if (layout.isTablet) 4 else 2) {
                    Column(
                        modifier = Modifier.width(layout.continueCardWidth),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SkeletonBox(
                            isDark = isDark,
                            cornerRadius = 12.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f),
                        )
                        SkeletonBox(
                            isDark = isDark,
                            cornerRadius = 5.dp,
                            modifier = Modifier
                                .fillMaxWidth(0.74f)
                                .height(12.dp),
                        )
                        SkeletonBox(
                            isDark = isDark,
                            cornerRadius = 5.dp,
                            modifier = Modifier
                                .fillMaxWidth(0.45f)
                                .height(10.dp),
                        )
                    }
                }
            }
        }

        // 3. 媒体库海报网格骨架
        Column(
            modifier = Modifier.padding(horizontal = horizontalPad),
            verticalArrangement = Arrangement.spacedBy(AniBoxSpace.md),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                repeat(4) { idx ->
                    SkeletonBox(
                        isDark = isDark,
                        cornerRadius = 6.dp,
                        modifier = Modifier
                            .width(if (idx == 0) 48.dp else 40.dp)
                            .height(16.dp),
                    )
                }
            }
            val cols = if (layout.isTablet) 5 else 3
            repeat(2) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AniBoxSpace.sm),
                ) {
                    repeat(cols) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SkeletonBox(
                                isDark = isDark,
                                cornerRadius = 10.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(2f / 3f),
                            )
                            SkeletonBox(
                                isDark = isDark,
                                cornerRadius = 5.dp,
                                modifier = Modifier
                                    .fillMaxWidth(0.8f)
                                    .height(11.dp),
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}
