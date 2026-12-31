package com.anibox.mobile.ui.navigation

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.auth.FnConnectionManager
import com.anibox.mobile.auth.FnConnectionState
import com.anibox.mobile.auth.LoginScreen
import com.anibox.mobile.ui.components.AniBoxToastHost
import com.anibox.mobile.ui.components.AtmosphereBackground
import com.anibox.mobile.ui.components.ConfirmDialogHostOverlay
import com.anibox.mobile.ui.components.ConfirmDialogHostState
import com.anibox.mobile.ui.components.ConnectionSwitchDialog
import com.anibox.mobile.ui.components.LiquidConfirmDialog
import com.anibox.mobile.ui.detail.DetailScreen
import com.anibox.mobile.ui.iptv.IptvLivePlayerScreen
import com.anibox.mobile.ui.library.LibraryDetailScreen
import com.anibox.mobile.ui.novel.NovelDetailScreen
import com.anibox.mobile.ui.novel.NovelReaderScreen
import com.anibox.mobile.ui.person.PersonScreen
import com.anibox.mobile.ui.player.FullPlayerScreen
import com.anibox.mobile.ui.profile.MobileReleaseResult
import com.anibox.mobile.ui.profile.MobileUpdateChecker
import com.anibox.mobile.ui.profile.MobileUpdatePromptDialog
import com.anibox.mobile.ui.profile.PerformanceSamplerState
import com.anibox.mobile.ui.profile.PlaybackCrashRecovery
import com.anibox.mobile.ui.profile.PlayerPrefConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.GlasmioMotion

/**
 * 全站二级页面覆盖层与全局悬浮弹窗宿主（从 AppShell 中拆出，实现主导航壳与覆盖路由解耦）：
 * - 媒体库 / 详情 / 演职人员 / 登录 / 播放器 / 轻小说详情与阅读器覆盖层；
 * - 更新提醒 / 断线切换 / 流畅度采样提示 / 崩溃恢复 / 退出确认 / 全局 Toast。
 */
@Composable
internal fun BoxScope.AppOverlayHost(
    route: AppRoute,
    lastLibraryRoute: AppRoute.Library?,
    lastOverlayRoute: AppRoute?,
    lastPlayerRoute: AppRoute.Player?,
    session: FnSession?,
    apiClient: FnApiClient,
    mediaRepository: FnMediaRepository,
    controller: MpvPlayerController,
    playerPrefs: PlayerPrefConfig,
    isInPipMode: Boolean,
    detailRefreshSignal: Int,
    backdropLayer: GraphicsLayer,
    shouldRecordBackdrop: Boolean,
    contentOriginInRoot: Offset,
    pendingUpdatePrompt: MobileReleaseResult?,
    confirmDialogHost: ConfirmDialogHostState,
    showConnectionDialog: Boolean,
    connState: FnConnectionState,
    connectionManager: FnConnectionManager?,
    perfSamplerState: PerformanceSamplerState,
    crashRecoveryAlert: PlaybackCrashRecovery?,
    showExitAppConfirm: Boolean,
    onRouteChange: (AppRoute) -> Unit,
    onSaveSession: (FnSession) -> Unit,
    onSubtitleScaleChanged: (Float) -> Unit,
    onHomeRefresh: () -> Unit,
    onDetailRefresh: () -> Unit,
    onReopenDiagnosticsLab: () -> Unit,
    onDismissUpdatePrompt: () -> Unit,
    onResetDismissedConnKey: () -> Unit,
    onDismissConnectionAlert: () -> Unit,
    onDismissCrashRecovery: (openDiagnostics: Boolean) -> Unit,
    onDismissExitConfirm: () -> Unit,
) {
    val context = LocalContext.current

    val activeLibraryRoute: AppRoute.Library? = remember(route) {
        findAncestorLibrary(route)
    }

    // 媒体库在进入作品详情页、演员页或播放器期间保持存活，返回时 0ms 原位恢复滚动位置与已加载分页
    AnimatedVisibility(
        visible = activeLibraryRoute != null && session != null,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        val libRoute = activeLibraryRoute ?: lastLibraryRoute
        if (libRoute != null && session != null) {
            AtmosphereBackground {
                LibraryDetailScreen(
                    libraryGuid = libRoute.guid,
                    libraryName = libRoute.name,
                    session = session,
                    repository = mediaRepository,
                    initialFolder = libRoute.initialFolder,
                    isActive = route is AppRoute.Library,
                    onBack = { onRouteChange(AppRoute.Main) },
                    onOpenDetail = { itemGuid ->
                        onRouteChange(AppRoute.Detail(itemGuid = itemGuid, backTo = libRoute))
                    },
                    onOpenPlayer = { itemGuid ->
                        onRouteChange(AppRoute.Player(targetGuid = itemGuid, backTo = libRoute))
                    },
                )
            }
        }
    }

    // 详情页与演职人员页共享覆盖层，支持 Detail -> Person -> Detail 任意深度切换与精准返回
    val activeOverlayRoute: AppRoute? = when {
        route is AppRoute.Detail || route is AppRoute.Person -> route
        route is AppRoute.Player && (route.backTo is AppRoute.Detail || route.backTo is AppRoute.Person) -> route.backTo
        else -> null
    }

    AnimatedVisibility(
        visible = activeOverlayRoute != null && session != null,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        val overlayRoute = activeOverlayRoute ?: lastOverlayRoute
        if (overlayRoute != null && session != null) {
            AnimatedContent(
                targetState = overlayRoute,
                transitionSpec = {
                    val pushing = routeDepth(targetState) >= routeDepth(initialState)
                    GlasmioMotion.levelTransition(forward = pushing)
                },
                label = "detailPersonOverlay",
            ) { currentOverlay ->
                AtmosphereBackground {
                    when (currentOverlay) {
                        is AppRoute.Detail -> DetailScreen(
                            itemGuid = currentOverlay.itemGuid,
                            session = session,
                            repository = mediaRepository,
                            seedItem = currentOverlay.seedItem,
                            refreshSignal = detailRefreshSignal,
                            onBack = { onRouteChange(currentOverlay.backTo) },
                            onPlayGuid = { playGuid, epList, mediaGuid, workTitle ->
                                onRouteChange(
                                    AppRoute.Player(
                                        targetGuid = playGuid,
                                        episodes = epList,
                                        initialSeriesTitle = workTitle,
                                        preferredMediaGuid = mediaGuid,
                                        backTo = currentOverlay,
                                    ),
                                )
                            },
                            onPlayDirect = { req, onlineCtx ->
                                onRouteChange(
                                    AppRoute.Player(
                                        targetGuid = null,
                                        directRequest = req,
                                        onlinePlayContext = onlineCtx,
                                        backTo = currentOverlay,
                                    ),
                                )
                            },
                            onOpenPerson = { member ->
                                onRouteChange(
                                    AppRoute.Person(
                                        id = member.id,
                                        name = member.name,
                                        profileUrl = member.profileUrl,
                                        backTo = currentOverlay,
                                    ),
                                )
                            },
                        )

                        is AppRoute.Person -> PersonScreen(
                            personId = currentOverlay.id,
                            personName = currentOverlay.name,
                            initialProfileUrl = currentOverlay.profileUrl,
                            session = session,
                            repository = mediaRepository,
                            onBack = { onRouteChange(currentOverlay.backTo) },
                            onOpenLibraryItem = { itemGuid ->
                                onRouteChange(
                                    AppRoute.Detail(
                                        itemGuid = itemGuid,
                                        backTo = currentOverlay,
                                    ),
                                )
                            },
                            onOpenDiscoverItem = { seed ->
                                onRouteChange(
                                    AppRoute.Detail(
                                        itemGuid = seed.guid,
                                        seedItem = seed,
                                        backTo = currentOverlay,
                                    ),
                                )
                            },
                        )

                        else -> Unit
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = route is AppRoute.Login || ((route is AppRoute.Library || route is AppRoute.Detail || route is AppRoute.Person) && session == null),
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        LoginScreen(
            apiClient = apiClient,
            initialSession = session,
            onLoginSuccess = { newSession ->
                onSaveSession(newSession)
                onRouteChange(AppRoute.Main)
            },
            onSkipToPlayer = { onRouteChange(AppRoute.Main) },
        )
    }

    // 播放器最顶层覆盖层：全程保活底层页面
    AnimatedVisibility(
        visible = route is AppRoute.Player,
        enter = fadeIn(tween(220)) + scaleIn(animationSpec = tween(240), initialScale = 0.96f),
        exit = fadeOut(tween(180)),
    ) {
        val playerRoute = (route as? AppRoute.Player) ?: lastPlayerRoute
        if (playerRoute != null) {
            key(playerRoute.launchId) {
                val iptvCtx = playerRoute.iptvPlayContext
                if (iptvCtx != null) {
                    IptvLivePlayerScreen(
                        controller = controller,
                        iptvContext = iptvCtx,
                        isInPipMode = isInPipMode,
                        onBack = { onRouteChange(playerRoute.backTo) },
                    )
                } else {
                    FullPlayerScreen(
                        controller = controller,
                        session = session,
                        repository = mediaRepository,
                        initialGuid = playerRoute.targetGuid,
                        initialEpisodes = playerRoute.episodes,
                        initialSeriesTitle = playerRoute.initialSeriesTitle,
                        preferredMediaGuid = playerRoute.preferredMediaGuid,
                        fromStart = playerRoute.fromStart,
                        directRequest = playerRoute.directRequest,
                        onlinePlayContext = playerRoute.onlinePlayContext,
                        defaultShader = playerPrefs.defaultShader,
                        autoAnimeShaderEnabled = playerPrefs.autoAnimeShaderEnabled,
                        isInPipMode = isInPipMode,
                        onSubtitleScaleChanged = onSubtitleScaleChanged,
                        onProgressReported = {
                            onHomeRefresh()
                            onDetailRefresh()
                        },
                        onBack = {
                            if (playerRoute.returnToDiagnosticsLab) {
                                onReopenDiagnosticsLab()
                            }
                            onRouteChange(playerRoute.backTo)
                            onHomeRefresh()
                            if (playerRoute.backTo is AppRoute.Detail) {
                                onDetailRefresh()
                            }
                        },
                    )
                }
            }
        }
    }

    // 轻小说详情页覆盖层
    val novelDetailRoute = (route as? AppRoute.NovelDetail)
        ?: (route as? AppRoute.NovelReader)?.backTo as? AppRoute.NovelDetail
    AnimatedVisibility(
        visible = novelDetailRoute != null,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        if (novelDetailRoute != null) {
            BackHandler(enabled = route is AppRoute.NovelDetail) {
                onRouteChange(novelDetailRoute.backTo)
            }
            AtmosphereBackground {
                NovelDetailScreen(
                    initialBook = novelDetailRoute.book,
                    onBack = { onRouteChange(novelDetailRoute.backTo) },
                    onStartRead = { book, volumes, chapterIndex ->
                        onRouteChange(
                            AppRoute.NovelReader(
                                book = book,
                                volumes = volumes,
                                chapterIndex = chapterIndex,
                                backTo = novelDetailRoute,
                            ),
                        )
                    },
                )
            }
        }
    }

    // 轻小说沉浸式阅读器覆盖层
    val novelReaderRoute = route as? AppRoute.NovelReader
    AnimatedVisibility(
        visible = novelReaderRoute != null,
        enter = GlasmioMotion.pushEnter(),
        exit = GlasmioMotion.popExit(),
    ) {
        if (novelReaderRoute != null) {
            BackHandler(enabled = true) {
                onRouteChange(novelReaderRoute.backTo)
            }
            NovelReaderScreen(
                book = novelReaderRoute.book,
                volumes = novelReaderRoute.volumes,
                initialChapterIndex = novelReaderRoute.chapterIndex,
                onBack = { onRouteChange(novelReaderRoute.backTo) },
            )
        }
    }

    var lastUpdatePrompt by remember { mutableStateOf<MobileReleaseResult?>(null) }
    if (pendingUpdatePrompt != null) {
        lastUpdatePrompt = pendingUpdatePrompt
    }
    AnimatedVisibility(
        visible = pendingUpdatePrompt != null && route !is AppRoute.Player,
        enter = fadeIn(tween(220)) + scaleIn(
            animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
            initialScale = 0.92f,
        ),
        exit = fadeOut(tween(170)) + scaleOut(tween(170), targetScale = 0.95f),
    ) {
        val promptRelease = pendingUpdatePrompt ?: lastUpdatePrompt
        if (promptRelease != null) {
            MobileUpdatePromptDialog(
                release = promptRelease,
                backdropLayer = if (shouldRecordBackdrop) backdropLayer else null,
                backdropOriginInRoot = contentOriginInRoot,
                onIgnoreVersion = { ver -> MobileUpdateChecker.ignoreVersion(context, ver) },
                onDismiss = onDismissUpdatePrompt,
            )
        }
    }

    ConfirmDialogHostOverlay(
        hostState = confirmDialogHost,
        backdropLayer = if (shouldRecordBackdrop) backdropLayer else null,
        backdropOriginInRoot = contentOriginInRoot,
    )

    if (showConnectionDialog && session != null) {
        ConnectionSwitchDialog(
            state = connState,
            session = session,
            backdropLayer = if (shouldRecordBackdrop) backdropLayer else null,
            backdropOriginInRoot = contentOriginInRoot,
            onSaveAndSwitch = { lan, wan, mode ->
                onResetDismissedConnKey()
                connectionManager?.updateRoutes(lan, wan, mode)
            },
            onQuickSwitchAlternate = {
                onResetDismissedConnKey()
                connectionManager?.switchToAlternate()
            },
            onRelogin = {
                onDismissConnectionAlert()
                onRouteChange(AppRoute.Login)
            },
            onDismiss = onDismissConnectionAlert,
        )
    }

    if (perfSamplerState.running && route !is AppRoute.Player) {
        val p = AniBoxColors.palette
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 60.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(p.primary)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Text(
                text = "正在采样首页流畅度  剩余 ${perfSamplerState.remainingSec}s",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = p.primaryOn,
            )
        }
    }

    crashRecoveryAlert?.let { recovery ->
        LiquidConfirmDialog(
            title = recovery.title,
            message = recovery.message,
            confirmText = "知道了",
            cancelText = "查看诊断",
            onConfirm = { onDismissCrashRecovery(false) },
            onDismiss = { onDismissCrashRecovery(true) },
        )
    }

    if (showExitAppConfirm) {
        LiquidConfirmDialog(
            title = "退出 AniBox",
            message = "确定要退出当前应用吗？",
            confirmText = "退出",
            cancelText = "取消",
            destructive = true,
            onConfirm = {
                onDismissExitConfirm()
                (context as? Activity)?.finish()
            },
            onDismiss = onDismissExitConfirm,
        )
    }

    AniBoxToastHost(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .zIndex(99f),
    )
}
