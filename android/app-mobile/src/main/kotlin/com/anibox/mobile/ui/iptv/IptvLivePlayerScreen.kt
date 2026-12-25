package com.anibox.mobile.ui.iptv

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.player.MpvPlayerController
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.mobile.app.AppBackgroundScope
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.IconMotionStyle
import com.anibox.mobile.ui.components.rememberAppStarted
import com.anibox.mobile.ui.player.MpvControlButton
import com.anibox.mobile.ui.player.PlayerGlassTokens
import com.anibox.mobile.ui.player.PlayerPipHelper
import com.anibox.mobile.ui.player.PlayerSystemHooks
import com.anibox.mobile.ui.player.mpvGlassPanel
import com.anibox.mobile.ui.theme.LocalAniBoxLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 轻量专属电视直播播放器（独立于 2500 行点播播放器，零字节码膨胀风险）：
 * - 直播流默认走 Media3 ExoPlayer 硬件直通内核（零拷贝音画强同步），可一键切换 libmpv 或自动回退；
 * - 专为直播设计的精简顶底栏：LIVE 脉动指示 / 上一台 / 下一台 / 一键切线 / 画面比例 / 收藏 / 频道抽屉 / 画中画。
 */
@Composable
fun IptvLivePlayerScreen(
    controller: MpvPlayerController,
    iptvContext: IptvPlayContext,
    isInPipMode: Boolean = false,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val state by controller.state.collectAsState()
    val repoState by IptvRepository.state.collectAsState()

    var channelIndex by remember(iptvContext) {
        mutableIntStateOf(iptvContext.currentIndex.coerceIn(0, (iptvContext.channels.size - 1).coerceAtLeast(0)))
    }
    var lineIndex by remember(iptvContext) { mutableIntStateOf(iptvContext.lineIndex.coerceAtLeast(0)) }
    var retryTick by remember { mutableIntStateOf(0) }
    var controlsVisible by remember { mutableStateOf(true) }
    var showChannelDrawer by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var noticeText by remember { mutableStateOf<String?>(null) }
    var isExiting by remember { mutableStateOf(false) }
    var portraitOverride by remember { mutableStateOf<Boolean?>(null) }
    var videoBoundsRect by remember { mutableStateOf<Rect?>(null) }
    var surfaceViewRef by remember { mutableStateOf<SurfaceView?>(null) }

    val isTabletDevice = remember(activity) {
        activity != null && com.anibox.mobile.device.SystemBarsController.shouldPreferLandscapeHost(activity)
    }

    fun restoreHostWindowOnExit(act: Activity) {
        val win = act.window ?: return
        val shellPref = com.anibox.mobile.device.DeviceShellPrefStore.ensureLoaded(act)
        if (!shellPref.keepScreenAwake) {
            win.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        com.anibox.mobile.device.SystemBarsController.applySystemBars(
            activity = act,
            immersive = shellPref.immersiveFullscreen,
        )
        act.requestedOrientation = when (shellPref.orientationLock) {
            com.anibox.mobile.device.AppOrientationLock.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            com.anibox.mobile.device.AppOrientationLock.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            com.anibox.mobile.device.AppOrientationLock.AUTO ->
                if (com.anibox.mobile.device.SystemBarsController.shouldPreferLandscapeHost(act)) {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
        }
    }
    val channels = iptvContext.channels
    val activeChannel = channels.getOrNull(channelIndex)
    val isFavorite = remember(repoState.favorites, activeChannel?.id) {
        val id = activeChannel?.id ?: return@remember false
        repoState.favorites.any { it.id == id }
    }

    fun selectChannel(nextIndex: Int, nextLine: Int = 0) {
        val ch = channels.getOrNull(nextIndex) ?: return
        channelIndex = nextIndex
        lineIndex = nextLine.coerceIn(0, (ch.lineCount - 1).coerceAtLeast(0))
        IptvRepository.recordRecent(context, ch)
        interactionTick++
    }

    val handleExit: () -> Unit = {
        if (!isExiting) {
            isExiting = true
            val exitGen = controller.currentGeneration()
            controller.pause()
            AppBackgroundScope.launchIo {
                runCatching { controller.stopIfGeneration(exitGen) }
            }
            if (activity != null) {
                restoreHostWindowOnExit(activity)
            }
            scope.launch {
                delay(65L)
                onBack()
            }
        }
    }

    BackHandler {
        when {
            showChannelDrawer -> showChannelDrawer = false
            else -> handleExit()
        }
    }

    // 沉浸式全屏与屏幕常亮
    LaunchedEffect(activity, isInPipMode, isExiting) {
        val win = activity?.window
        if (activity != null && win != null && !isExiting && !isInPipMode) {
            win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            com.anibox.mobile.device.SystemBarsController.applySystemBars(
                activity = activity,
                immersive = true,
                lightStatusBarIcons = false,
                lightNavBarIcons = false,
            )
        }
    }

    // 默认横屏播电视（平板跟随系统，手机支持一键手动切竖屏）
    LaunchedEffect(activity, portraitOverride, isInPipMode, isExiting) {
        if (activity == null || isTabletDevice || isExiting || isInPipMode) return@LaunchedEffect
        val target = when (portraitOverride) {
            true -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            false, null -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (activity.requestedOrientation != target) {
            activity.requestedOrientation = target
        }
    }

    // 画中画同步
    LaunchedEffect(activity, state.videoWidth, state.videoHeight, state.isPlaying, isExiting, videoBoundsRect) {
        if (isExiting) {
            PlayerPipHelper.disableAutoEnter(activity)
        } else {
            PlayerPipHelper.updateParamsSafely(
                activity = activity,
                videoWidth = state.videoWidth,
                videoHeight = state.videoHeight,
                isPlaying = state.isPlaying,
                autoEnter = state.isPlaying,
                sourceRectHint = videoBoundsRect,
            )
        }
    }

    // 系统音频焦点与线控（rememberUpdatedState 防止切台后闭包读到旧 channelIndex；退后台自动挂起 MediaSession）
    val isAppStarted = rememberAppStarted()
    val latestChannelIndex by rememberUpdatedState(channelIndex)
    val latestChannels by rememberUpdatedState(channels)
    val systemHooks = remember(controller) {
        PlayerSystemHooks(
            context = context,
            onPlay = { controller.resume() },
            onPause = { controller.pause() },
            onSeekToSec = {},
            onSkipNext = {
                val list = latestChannels
                if (list.size > 1) selectChannel((latestChannelIndex + 1) % list.size)
            },
            isCurrentlyPlaying = { controller.state.value.isPlaying },
        )
    }
    DisposableEffect(systemHooks) {
        systemHooks.install()
        onDispose { systemHooks.release() }
    }
    LaunchedEffect(isAppStarted, isInPipMode) {
        systemHooks.setBackgroundSuspended(!isAppStarted && !isInPipMode)
    }

    DisposableEffect(activity) {
        onDispose {
            PlayerPipHelper.disableAutoEnter(activity)
            if (!isExiting) {
                val exitGen = controller.currentGeneration()
                AppBackgroundScope.launchIo {
                    runCatching { controller.stopIfGeneration(exitGen) }
                }
                if (activity != null) {
                    restoreHostWindowOnExit(activity)
                }
            }
        }
    }

    // 切换频道 / 线路 / 重试时加载直播流
    LaunchedEffect(channelIndex, lineIndex, retryTick) {
        val ch = activeChannel ?: return@LaunchedEffect
        val url = ch.urlAt(lineIndex)
        IptvRepository.recordRecent(context, ch)
        systemHooks.updateMetadata(ch.name, 0.0)
        controller.prepareForSwitch()
        controller.load(
            PlaybackRequest(
                url = url,
                title = ch.name,
                userAgent = "AniBox/1.0",
                initialShader = ShaderPreset.OFF,
                isLive = true,
            ),
        )
    }

    LaunchedEffect(state.fallbackNoticeTick) {
        val msg = state.fallbackNotice
        if (!msg.isNullOrBlank()) noticeText = msg
    }

    LaunchedEffect(noticeText) {
        if (noticeText != null) {
            delay(2600L)
            noticeText = null
        }
    }

    LaunchedEffect(controlsVisible, interactionTick, showChannelDrawer, state.isPlaying) {
        if (controlsVisible && !showChannelDrawer && state.isPlaying) {
            delay(4000L)
            controlsVisible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // 1. 视频 Surface
        if (!isExiting) {
            LiveVideoSurface(
                controller = controller,
                activeEngine = state.activeEngine,
                aspectMode = state.aspectMode,
                videoWidth = state.videoWidth,
                videoHeight = state.videoHeight,
                isInPipMode = isInPipMode,
                onBoundsChanged = { videoBoundsRect = it },
                onSurfaceRef = { surfaceViewRef = it },
            )
        }

        // 2. 点击手势（单击显隐控件，双击暂停/播放）
        if (!isInPipMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(showChannelDrawer) {
                        detectTapGestures(
                            onTap = {
                                if (showChannelDrawer) {
                                    showChannelDrawer = false
                                } else {
                                    controlsVisible = !controlsVisible
                                    interactionTick++
                                }
                            },
                            onDoubleTap = {
                                controller.togglePause()
                                controlsVisible = true
                                interactionTick++
                            },
                        )
                    },
            )
        }

        // 3. 居中加载 / 缓冲 / 错误卡
        val activeError = state.error
        if (!isInPipMode && activeError != null && !state.isLoading && !state.isBuffering) {
            LiveErrorOverlay(
                errorText = activeError,
                hasMoreLines = (activeChannel?.lineCount ?: 1) > 1,
                onBack = handleExit,
                onSwitchLine = {
                    val ch = activeChannel ?: return@LiveErrorOverlay
                    val nextLine = (lineIndex + 1) % ch.lineCount
                    lineIndex = nextLine
                    noticeText = "已切换至线路 ${nextLine + 1}/${ch.lineCount}"
                },
                onRetry = { retryTick++ },
                modifier = Modifier.align(Alignment.Center),
            )
        } else if (state.isLoading || state.isBuffering) {
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .mpvGlassPanel(cornerRadius = 999.dp, baseColor = Color(0xBA17181C))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
                if (!isInPipMode) {
                    Text(
                        text = if (state.isBuffering) "正在缓冲直播流..." else "正在连接频道...",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // 4. 轻量通知胶囊
        AnimatedVisibility(
            visible = !isInPipMode && noticeText != null,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(top = 64.dp),
        ) {
            noticeText?.let { msg ->
                Box(
                    modifier = Modifier
                        .mpvGlassPanel(cornerRadius = 999.dp, baseColor = Color(0xCC12141A))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(text = msg, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        // 5. 左侧悬浮画中画按钮
        AnimatedVisibility(
            visible = !isInPipMode && controlsVisible && !showChannelDrawer,
            enter = fadeIn(tween(140)),
            exit = fadeOut(tween(110)),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .navigationBarsPadding()
                .displayCutoutPadding()
                .padding(start = 18.dp),
        ) {
            MpvControlButton(
                onClick = {
                    controlsVisible = false
                    showChannelDrawer = false
                    PlayerPipHelper.enterPipSafely(
                        activity = activity,
                        videoWidth = state.videoWidth,
                        videoHeight = state.videoHeight,
                        isPlaying = state.isPlaying,
                        sourceRectHint = videoBoundsRect,
                    )
                },
                size = 42.dp,
            ) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.PictureInPictureAlt,
                    contentDescription = "画中画",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        // 6. 顶部直播透明控制栏（车机系统栏常驻时自动避让防裁剪）
        AnimatedVisibility(
            visible = !isInPipMode && controlsVisible && !showChannelDrawer,
            enter = fadeIn(tween(150)) + slideInVertically(tween(160)) { -it / 3 },
            exit = fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 3 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                .displayCutoutPadding(),
        ) {
            LivePlayerTopBar(
                channel = activeChannel,
                lineIndex = lineIndex,
                activeEngine = state.activeEngine,
                showRotate = !isTabletDevice,
                onBack = handleExit,
                onSwitchLine = {
                    val ch = activeChannel ?: return@LivePlayerTopBar
                    val nextLine = (lineIndex + 1) % ch.lineCount
                    lineIndex = nextLine
                    noticeText = "已切换至线路 ${nextLine + 1}/${ch.lineCount}"
                    interactionTick++
                },
                onToggleEngine = {
                    val nextEngine = if (state.activeEngine == PlaybackEngineMode.EXOPLAYER) {
                        PlaybackEngineMode.MPV
                    } else {
                        PlaybackEngineMode.EXOPLAYER
                    }
                    controller.switchEngine(nextEngine)
                    noticeText = if (nextEngine == PlaybackEngineMode.EXOPLAYER) {
                        "已切换至 ExoPlayer 硬件直通"
                    } else {
                        "已切换至 libmpv 内核"
                    }
                    interactionTick++
                },
                onToggleRotate = {
                    val isPortraitNow = when (portraitOverride) {
                        true -> true
                        false -> false
                        null -> activity?.resources?.configuration?.orientation ==
                            android.content.res.Configuration.ORIENTATION_PORTRAIT
                    }
                    portraitOverride = !isPortraitNow
                    interactionTick++
                },
            )
        }

        // 7. 底部直播透明控制栏（渐变铺满全宽，内部取对称安全边距确保中控严格物理居中）
        AnimatedVisibility(
            visible = !isInPipMode && controlsVisible && !showChannelDrawer,
            enter = fadeIn(tween(150)) + slideInVertically(tween(160)) { it / 3 },
            exit = fadeOut(tween(120)) + slideOutVertically(tween(120)) { it / 3 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            LivePlayerBottomBar(
                isRadio = activeChannel?.isRadio == true,
                isPlaying = state.isPlaying,
                isFavorite = isFavorite,
                aspectMode = state.aspectMode,
                hasMultipleChannels = channels.size > 1,
                onPrev = {
                    if (channels.size > 1) selectChannel((channelIndex - 1 + channels.size) % channels.size)
                },
                onTogglePause = {
                    controller.togglePause()
                    interactionTick++
                },
                onNext = {
                    if (channels.size > 1) selectChannel((channelIndex + 1) % channels.size)
                },
                onCycleAspect = {
                    val modes = listOf(VideoAspectMode.FIT, VideoAspectMode.FILL, VideoAspectMode.RATIO_16_9, VideoAspectMode.STRETCH)
                    val next = modes[(modes.indexOf(state.aspectMode) + 1) % modes.size]
                    controller.setAspectMode(next)
                    noticeText = "画面比例：${next.label}"
                    interactionTick++
                },
                onToggleFavorite = {
                    val ch = activeChannel ?: return@LivePlayerBottomBar
                    val added = IptvRepository.toggleFavorite(context, ch)
                    noticeText = if (added) "已收藏 ${ch.name}" else "已取消收藏"
                    interactionTick++
                },
                onRefreshStream = {
                    retryTick++
                    noticeText = "正在重新拉取直播流"
                    interactionTick++
                },
                onOpenChannels = {
                    showChannelDrawer = true
                    interactionTick++
                },
            )
        }

        // 8. 右侧液态玻璃频道列表与线路抽屉
        AnimatedVisibility(
            visible = !isInPipMode && showChannelDrawer,
            enter = fadeIn(tween(170, easing = FastOutSlowInEasing)) +
                slideInHorizontally(tween(180, easing = FastOutSlowInEasing)) { it },
            exit = fadeOut(tween(130, easing = FastOutLinearInEasing)) +
                slideOutHorizontally(tween(140, easing = FastOutLinearInEasing)) { it },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .systemBarsPadding()
                .displayCutoutPadding(),
        ) {
            LiveChannelDrawer(
                groupName = activeChannel?.group ?: iptvContext.groupName,
                channels = channels,
                currentIndex = channelIndex,
                currentLineIndex = lineIndex,
                onSelectChannel = { idx ->
                    selectChannel(idx)
                    showChannelDrawer = false
                },
                onSelectLine = { lIdx ->
                    lineIndex = lIdx
                    showChannelDrawer = false
                    noticeText = "已切换至线路 ${lIdx + 1}/${activeChannel?.lineCount ?: 1}"
                },
                onDismiss = { showChannelDrawer = false },
            )
        }
    }
}

@Composable
private fun LiveVideoSurface(
    controller: MpvPlayerController,
    activeEngine: PlaybackEngineMode,
    aspectMode: VideoAspectMode,
    videoWidth: Int,
    videoHeight: Int,
    isInPipMode: Boolean,
    onBoundsChanged: (Rect) -> Unit,
    onSurfaceRef: (SurfaceView) -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onGloballyPositioned { coords ->
                if (isInPipMode) return@onGloballyPositioned
                val b = coords.boundsInWindow()
                val rect = Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
                if (!rect.isEmpty) onBoundsChanged(rect)
            },
        contentAlignment = Alignment.Center,
    ) {
        val surfaceModifier = if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            val cW = maxWidth.value.coerceAtLeast(1f)
            val cH = maxHeight.value.coerceAtLeast(1f)
            val containerRatio = cW / cH
            val videoRatio = if (videoWidth > 0 && videoHeight > 0) {
                videoWidth.toFloat() / videoHeight.toFloat()
            } else {
                16f / 9f
            }
            when (aspectMode) {
                VideoAspectMode.STRETCH -> Modifier.fillMaxSize()
                VideoAspectMode.FIT -> if (videoRatio > containerRatio) {
                    Modifier.requiredSize(width = maxWidth, height = (cW / videoRatio).dp)
                } else {
                    Modifier.requiredSize(width = (cH * videoRatio).dp, height = maxHeight)
                }
                VideoAspectMode.FILL -> if (videoRatio > containerRatio) {
                    Modifier.requiredSize(width = (cH * videoRatio).dp, height = maxHeight)
                } else {
                    Modifier.requiredSize(width = maxWidth, height = (cW / videoRatio).dp)
                }
                VideoAspectMode.RATIO_16_9 -> {
                    val r = 16f / 9f
                    if (r > containerRatio) Modifier.requiredSize(width = maxWidth, height = (cW / r).dp)
                    else Modifier.requiredSize(width = (cH * r).dp, height = maxHeight)
                }
                VideoAspectMode.RATIO_4_3 -> {
                    val r = 4f / 3f
                    if (r > containerRatio) Modifier.requiredSize(width = maxWidth, height = (cW / r).dp)
                    else Modifier.requiredSize(width = (cH * r).dp, height = maxHeight)
                }
            }
        } else {
            Modifier.fillMaxSize()
        }

        AndroidView(
            modifier = surfaceModifier,
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    isClickable = false
                    isFocusable = false
                    onSurfaceRef(this)
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            controller.attachSurface(holder.surface, width, height)
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            controller.setSurfaceSize(width, height)
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            controller.detachSurface()
                        }
                    })
                }
            },
        )
    }
}

@Composable
private fun LivePlayerTopBar(
    channel: IptvChannel?,
    lineIndex: Int,
    activeEngine: PlaybackEngineMode,
    showRotate: Boolean,
    onBack: () -> Unit,
    onSwitchLine: () -> Unit,
    onToggleEngine: () -> Unit,
    onToggleRotate: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to Color(0x94000000),
                    0.7f to Color(0x38000000),
                    1f to Color.Transparent,
                ),
            )
            .padding(start = 14.dp, end = 16.dp, top = 12.dp, bottom = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MpvControlButton(onClick = onBack, size = 36.dp) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
            if (channel != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.White.copy(alpha = 0.16f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = channel.group,
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = channel?.name ?: "电视直播",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (channel != null && channel.lineCount > 1) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.16f))
                        .clickable(onClick = onSwitchLine)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AniBoxAnimatedIcon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = "切换线路",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "线路 ${lineIndex + 1}/${channel.lineCount}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable(onClick = onToggleEngine)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = if (activeEngine == PlaybackEngineMode.EXOPLAYER) "直通" else "MPV",
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            if (showRotate) {
                MpvControlButton(onClick = onToggleRotate, size = 36.dp) {
                    AniBoxAnimatedIcon(
                        imageVector = Icons.Rounded.ScreenRotation,
                        contentDescription = "旋转屏幕",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LivePlayerBottomBar(
    isRadio: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    aspectMode: VideoAspectMode,
    hasMultipleChannels: Boolean,
    onPrev: () -> Unit,
    onTogglePause: () -> Unit,
    onNext: () -> Unit,
    onCycleAspect: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRefreshStream: () -> Unit,
    onOpenChannels: () -> Unit,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val cutout = WindowInsets.displayCutout
    val navBars = WindowInsets.navigationBars
    // 同步避让异形屏挖孔与车机常驻底部/侧边导航栏，并保持左右对称让中控三钮几何居中
    val horizontalSafePadding = with(density) {
        maxOf(
            cutout.getLeft(this, layoutDirection),
            cutout.getRight(this, layoutDirection),
            navBars.getLeft(this, layoutDirection),
            navBars.getRight(this, layoutDirection),
        ).toDp()
    } + 20.dp
    val bottomSafePadding = with(density) {
        maxOf(cutout.getBottom(this), navBars.getBottom(this)).toDp()
    } + 16.dp

    val liveBadge: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.14f))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LivePulseIndicatorDot()
            Text(
                text = if (isRadio) "FM 直播" else "LIVE",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }

    val refreshBtn: @Composable () -> Unit = {
        MpvControlButton(onClick = onRefreshStream, size = 36.dp) {
            AniBoxAnimatedIcon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "重新连接",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }

    val aspectBtn: @Composable () -> Unit = {
        MpvControlButton(onClick = onCycleAspect, size = 36.dp) {
            AniBoxAnimatedIcon(
                imageVector = Icons.Rounded.AspectRatio,
                contentDescription = "画面比例 ${aspectMode.label}",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }

    val favoriteBtn: @Composable () -> Unit = {
        MpvControlButton(onClick = onToggleFavorite, size = 36.dp) {
            AniBoxAnimatedIcon(
                imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                contentDescription = if (isFavorite) "取消收藏" else "收藏",
                tint = if (isFavorite) Color(0xFFFFB224) else Color.White,
                triggerKey = isFavorite,
                style = IconMotionStyle.HEARTBEAT,
                modifier = Modifier.size(20.dp),
            )
        }
    }

    val channelPill: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.16f))
                .clickable(onClick = onOpenChannels)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            AniBoxAnimatedIcon(
                imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                contentDescription = "频道列表",
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "频道",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }

    val centerTransport: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (hasMultipleChannels) {
                MpvControlButton(onClick = onPrev, size = 38.dp) {
                    AniBoxAnimatedIcon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "上一台",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            MpvControlButton(onClick = onTogglePause, size = 44.dp) {
                AniBoxAnimatedIcon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }
            if (hasMultipleChannels) {
                MpvControlButton(onClick = onNext, size = 38.dp) {
                    AniBoxAnimatedIcon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "下一台",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.4f to Color(0x45000000),
                    1f to Color(0xAD000000),
                ),
            )
            .padding(
                start = horizontalSafePadding,
                end = horizontalSafePadding,
                top = 26.dp,
                bottom = bottomSafePadding,
            ),
    ) {
        if (maxWidth >= 480.dp) {
            // 横屏 / 平板：左右对称 weight(1f) 均匀分配辅助按钮，中间三枚核心播控严格几何居中
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.Start),
                ) {
                    liveBadge()
                    refreshBtn()
                    aspectBtn()
                }

                Box(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    centerTransport()
                }

                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                ) {
                    favoriteBtn()
                    channelPill()
                }
            }
        } else {
            // 竖屏窄屏：上行三枚核心播控严格居中，下行辅助操作均匀铺开防挤压
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                centerTransport()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    liveBadge()
                    refreshBtn()
                    aspectBtn()
                    favoriteBtn()
                    channelPill()
                }
            }
        }
    }
}

@Composable
private fun LiveErrorOverlay(
    errorText: String,
    hasMoreLines: Boolean,
    onBack: () -> Unit,
    onSwitchLine: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .padding(horizontal = 32.dp)
            .mpvGlassPanel(cornerRadius = 18.dp, baseColor = Color(0xCC17181C))
            .padding(horizontal = 22.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = errorText,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.16f))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Text("返回", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            if (hasMoreLines) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF3E63DD))
                        .clickable(onClick = onSwitchLine)
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                ) {
                    Text("切换线路", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White)
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Text("重试", color = Color(0xFF141820), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun LiveChannelDrawer(
    groupName: String,
    channels: List<IptvChannel>,
    currentIndex: Int,
    currentLineIndex: Int,
    onSelectChannel: (Int) -> Unit,
    onSelectLine: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val layout = LocalAniBoxLayout.current
    val sheetWidth = if (layout.widthDp < 500) {
        (layout.widthDp * 0.82f).dp.coerceIn(260.dp, 340.dp)
    } else {
        332.dp
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (currentIndex - 2).coerceAtLeast(0),
    )
    val activeChannel = channels.getOrNull(currentIndex)

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .width(sheetWidth)
            .background(
                Brush.horizontalGradient(
                    0.00f to Color(0x000D0F14),
                    0.12f to Color(0x880D0F14),
                    0.26f to Color(0xD60D0F14),
                    1.00f to Color(0xF00D0F14),
                ),
            )
            .padding(start = 32.dp, end = 18.dp, top = 16.dp, bottom = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$groupName (${channels.size})",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MpvControlButton(onClick = onDismiss, size = 30.dp) {
                AniBoxAnimatedIcon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    tint = PlayerGlassTokens.MutedText,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // 多线路快捷切换区
        if (activeChannel != null && activeChannel.lineCount > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (i in 0 until activeChannel.lineCount) {
                    val selected = i == currentLineIndex
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) Color(0xFF3E63DD) else Color.White.copy(alpha = 0.10f))
                            .clickable { onSelectLine(i) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = "线路 ${i + 1}",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            color = Color.White.copy(alpha = 0.10f),
            thickness = 0.6.dp,
            modifier = Modifier.padding(vertical = 10.dp),
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            itemsIndexed(channels, key = { idx, ch -> "${ch.id}_$idx" }) { idx, ch ->
                val selected = idx == currentIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable { onSelectChannel(idx) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${idx + 1}  ${ch.name}",
                        color = if (selected) PlayerGlassTokens.SeekFg else Color.White.copy(alpha = 0.90f),
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Spacer(modifier = Modifier.width(8.dp))
                        AniBoxAnimatedIcon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = PlayerGlassTokens.SeekFg,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 独立 7dp 呼吸红点组件：仅在直播底栏可见时挂载，并在 graphicsLayer 内读取透明度，
 * 避免全屏播放直播时每帧触发 1215 行 IptvLivePlayerScreen 全树重组。
 */
@Composable
private fun LivePulseIndicatorDot() {
    val alphaState = rememberInfiniteTransition(label = "live_player_dot").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "live_player_alpha",
    )
    Box(
        modifier = Modifier
            .size(7.dp)
            .graphicsLayer { alpha = alphaState.value }
            .clip(CircleShape)
            .background(Color(0xFFE5484D)),
    )
}
