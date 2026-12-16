package com.anibox.mobile.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffold
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.tvbox.OnlinePlayContext
import com.anibox.mobile.ui.detail.DetailScreen
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.LocalAniBoxLayout

/**
 * 基于 Google 官方 Material 3 Adaptive `ListDetailPaneScaffold` 的媒体库主从分栏容器（类 Findroid 平板体验）：
 * - 手机端（!isTablet）：直接渲染单页 `LibraryDetailScreen`，点击影片走原有全屏详情路由；
 * - 平板端（isTablet）：左侧常驻媒体库海报网格，点击任意影片右侧 `detailPane` 实时同屏展示完整 `DetailScreen`（选季/选集/简介/一键播放）。
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun LibraryAdaptiveScreen(
    libraryGuid: String,
    libraryName: String,
    session: FnSession,
    repository: FnMediaRepository,
    initialFolder: FnMediaItem? = null,
    onBack: () -> Unit,
    onOpenDetailPhone: (String) -> Unit,
    onPlayGuid: (String, List<FnEpisode>) -> Unit,
    onPlayDirect: (PlaybackRequest, OnlinePlayContext) -> Unit,
) {
    val layout = LocalAniBoxLayout.current
    if (!layout.isTablet) {
        LibraryDetailScreen(
            libraryGuid = libraryGuid,
            libraryName = libraryName,
            session = session,
            repository = repository,
            initialFolder = initialFolder,
            onBack = onBack,
            onOpenDetail = onOpenDetailPhone,
            onOpenPlayer = { guid -> onPlayGuid(guid, emptyList()) },
        )
        return
    }

    val palette = AniBoxColors.palette
    val navigator = rememberListDetailPaneScaffoldNavigator<String>()
    var selectedGuid by remember(libraryGuid) { mutableStateOf<String?>(null) }

    BackHandler(enabled = navigator.canNavigateBack()) {
        navigator.navigateBack()
    }

    ListDetailPaneScaffold(
        directive = navigator.scaffoldDirective,
        value = navigator.scaffoldValue,
        listPane = {
            AnimatedPane {
                LibraryDetailScreen(
                    libraryGuid = libraryGuid,
                    libraryName = libraryName,
                    session = session,
                    repository = repository,
                    initialFolder = initialFolder,
                    onBack = onBack,
                    onOpenDetail = { itemGuid ->
                        selectedGuid = itemGuid
                        navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, itemGuid)
                    },
                    onOpenPlayer = { guid -> onPlayGuid(guid, emptyList()) },
                )
            }
        },
        detailPane = {
            AnimatedPane {
                val activeGuid = navigator.currentDestination?.content ?: selectedGuid
                if (!activeGuid.isNullOrBlank()) {
                    DetailScreen(
                        itemGuid = activeGuid,
                        session = session,
                        repository = repository,
                        onBack = {
                            if (navigator.canNavigateBack()) {
                                navigator.navigateBack()
                            } else {
                                selectedGuid = null
                            }
                        },
                        onPlayGuid = onPlayGuid,
                        onPlayDirect = onPlayDirect,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(if (palette.isDark) Color(0xFF10141D) else Color(0xFFF3F5F9))
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Movie,
                                contentDescription = null,
                                tint = palette.text2.copy(alpha = 0.55f),
                                modifier = Modifier.size(48.dp),
                            )
                            Text(
                                text = "在左侧选择影片查看详情",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text2,
                            )
                        }
                    }
                }
            }
        },
    )
}
