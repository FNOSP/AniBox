package com.anibox.tv.ui.iptv

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.core.player.PlayerEngineCapabilities
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.diagnostics.TvLogReportBus
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 全屏电视直播播放器（专攻遥控器盲操 + 左侧双栏分组频道抽屉 + 智能线路容灾）：
 * - 上 / 下键：直接切换当前频道池的上一台 / 下一台；
 * - OK / 左键 / 菜单键：呼出左侧半透毛玻璃分组频道抽屉（自动定位正在播放的频道）；
 * - 右键（抽屉关闭时）：在当前频道的多条备用线路（含跨分组同名备用源）间秒切；
 * - 央视频 `/iptv/relay/ysp-*` 缺失前缀或投屏 503 时自动无感切原方案高清流；
 * - 单条线路失败自动容灾尝试下一条线路，全部失败呈现可操作毛玻璃恢复卡，绝不静默黑屏。
 */
@Composable
fun TvLivePlayerScreen(
    channels: List<TvIptvChannel>,
    initialIndex: Int,
    onBack: () -> Unit,
) {
    if (channels.isEmpty()) {
        onBack()
        return
    }
    val container = LocalTvContainer.current
    val controller = container.playerController
    val palette = TvThemeTokens.palette
    val playerState by controller.state.collectAsState()
    val iptvState by container.iptvRepository.state.collectAsState()

    val initialChannel = channels[initialIndex.coerceIn(0, channels.lastIndex)]
    // 抽屉全量频道池：优先复用仓库完整频道表，确保从任一分组进入后依然可在抽屉内直达全部分组与收藏
    val allAvailableChannels = remember(iptvState.channels, channels) {
        if (iptvState.channels.any { it.id == initialChannel.id }) {
            iptvState.channels
        } else {
            channels
        }
    }
    val drawerGroups = remember(allAvailableChannels, iptvState.groups) {
        val rawGroups = iptvState.groups.ifEmpty { allAvailableChannels.map { it.group }.distinct() }
        if (rawGroups.size > 1) {
            listOf("全部", "收藏") + rawGroups
        } else {
            rawGroups.ifEmpty { listOf("全部") }
        }
    }
    val initialGroupName = remember(channels, initialChannel, drawerGroups) {
        val uniqueGroups = channels.map { it.group }.distinct()
        when {
            uniqueGroups.size == 1 && uniqueGroups.first() in drawerGroups -> uniqueGroups.first()
            "全部" in drawerGroups -> "全部"
            else -> drawerGroups.first()
        }
    }

    var activePlaylist by remember { mutableStateOf(channels) }
    var currentIndex by remember { mutableIntStateOf(initialIndex.coerceIn(0, channels.lastIndex)) }
    var selectedDrawerGroup by remember { mutableStateOf(initialGroupName) }
    var lineIndex by remember(activePlaylist, currentIndex) { mutableIntStateOf(0) }
    var retryTick by remember(activePlaylist, currentIndex) { mutableIntStateOf(0) }
    var autoTriedLines by remember(activePlaylist, currentIndex) { mutableStateOf(setOf<Int>()) }
    var drawerOpen by remember { mutableStateOf(false) }
    var bannerVisible by remember { mutableStateOf(true) }
    val rootFocus = remember { FocusRequester() }
    val ownedGenRef = remember { AtomicLong(-1L) }
    val stoppedRef = remember { AtomicBoolean(false) }
    val activeLogReportReq by TvLogReportBus.activeRequest.collectAsState()

    val safeIndex = currentIndex.coerceIn(0, activePlaylist.lastIndex)
    val channel = activePlaylist[safeIndex]
    val effectiveLines = remember(channel, allAvailableChannels) {
        TvLiveStreamResolver.buildEffectiveLines(channel, allAvailableChannels)
    }
    val safeLineIndex = lineIndex.coerceIn(0, (effectiveLines.size - 1).coerceAtLeast(0))
    val activeLine = effectiveLines.getOrNull(safeLineIndex)
    val activeError = playerState.error?.takeIf { it.isNotBlank() && !playerState.isLoading && !playerState.isBuffering }

    fun stopAndReleasePlayback() {
        val owned = ownedGenRef.get()
        if (owned < 0L) {
            controller.stop()
        } else {
            controller.stopIfGeneration(owned)
        }
        controller.detachSurface()
    }

    fun exitLivePlayer() {
        if (stoppedRef.compareAndSet(false, true)) {
            controller.stop()
            controller.detachSurface()
        }
        onBack()
    }

    fun switchChannel(delta: Int) {
        if (activePlaylist.isEmpty()) return
        currentIndex = (safeIndex + delta + activePlaylist.size) % activePlaylist.size
        bannerVisible = true
    }

    fun switchLine() {
        if (effectiveLines.size <= 1) {
            TvToastBus.show("当前频道仅有一条线路")
            return
        }
        lineIndex = (safeLineIndex + 1) % effectiveLines.size
        bannerVisible = true
        TvToastBus.show("已切换至 ${effectiveLines[lineIndex].label}")
    }

    LaunchedEffect(channel.id, safeLineIndex, retryTick) {
        if (stoppedRef.get()) return@LaunchedEffect
        val line = activeLine ?: return@LaunchedEffect
        container.iptvRepository.markWatched(channel.id)
        controller.prepareForSwitch()
        val resolvedUrl = TvLiveStreamResolver.resolvePlayableUrl(line.url)
        if (stoppedRef.get()) return@LaunchedEffect
        controller.load(
            PlaybackRequest(
                url = resolvedUrl,
                title = channel.name,
                userAgent = "AniBox/1.0",
                isLive = true,
                preferDirectEngine = true,
                initialShader = ShaderPreset.OFF,
            ),
        )
        ownedGenRef.set(controller.currentGeneration())
    }

    // 单线路失败自动容灾：依次尝试本频道其他线路及同名跨分组备用源，避免一挂即黑屏
    LaunchedEffect(activeError, channel.id, safeLineIndex, effectiveLines.size) {
        if (activeError == null) return@LaunchedEffect
        if (effectiveLines.size <= 1) {
            AppErrorReporter.report(
                category = "TV直播",
                summary = "${channel.name} 播放失败：$activeError",
                detail = "Channel=${channel.name} Group=${channel.group} Line=${activeLine?.label.orEmpty()} Engine=${playerState.activeEngine.key}",
            )
            return@LaunchedEffect
        }
        val updatedTried = autoTriedLines + safeLineIndex
        autoTriedLines = updatedTried
        val nextUntried = (1 until effectiveLines.size)
            .map { (safeLineIndex + it) % effectiveLines.size }
            .firstOrNull { it !in updatedTried }
        if (nextUntried != null) {
            val nextLabel = effectiveLines[nextUntried].label
            TvToastBus.show("当前线路异常，自动切换至 $nextLabel")
            delay(280L)
            lineIndex = nextUntried
            bannerVisible = true
        } else {
            AppErrorReporter.report(
                category = "TV直播",
                summary = "${channel.name} 全部 ${effectiveLines.size} 条线路异常：$activeError",
                detail = "Channel=${channel.name} Group=${channel.group} Engine=${playerState.activeEngine.key}",
            )
        }
    }

    LaunchedEffect(bannerVisible, channel.id, safeLineIndex) {
        if (!bannerVisible) return@LaunchedEffect
        delay(3800L)
        bannerVisible = false
    }

    LaunchedEffect(drawerOpen, activeError != null, activeLogReportReq != null) {
        when {
            activeLogReportReq != null -> Unit
            drawerOpen -> Unit
            activeError != null -> Unit
            else -> runCatching { rootFocus.requestFocus() }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            stoppedRef.set(true)
            stopAndReleasePlayback()
        }
    }

    BackHandler {
        if (drawerOpen) {
            drawerOpen = false
        } else {
            exitLivePlayer()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (activeLogReportReq != null) return@onPreviewKeyEvent false
                if (ev.key == Key.Back || ev.key == Key.Escape) {
                    if (ev.type == KeyEventType.KeyUp) {
                        if (drawerOpen) {
                            drawerOpen = false
                        } else {
                            exitLivePlayer()
                        }
                    }
                    return@onPreviewKeyEvent true
                }
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                // 抽屉打开时将所有方向键与确认键完全交由 TvLiveChannelDrawer 处理，
                // 彻底避免根层抢先拦截右键而导致顶部收藏/切线钮及分组栏无法右移。
                if (drawerOpen) {
                    return@onPreviewKeyEvent false
                }
                // 错误恢复卡显示时，放行左右键与确认键给恢复按钮，仅保留上下换台与菜单键开抽屉
                if (activeError != null) {
                    return@onPreviewKeyEvent when (ev.key) {
                        Key.DirectionUp, Key.ChannelUp -> {
                            switchChannel(-1)
                            true
                        }
                        Key.DirectionDown, Key.ChannelDown -> {
                            switchChannel(1)
                            true
                        }
                        Key.Menu -> {
                            drawerOpen = true
                            true
                        }
                        else -> false
                    }
                }
                when (ev.key) {
                    Key.DirectionUp, Key.ChannelUp -> {
                        switchChannel(-1)
                        true
                    }
                    Key.DirectionDown, Key.ChannelDown -> {
                        switchChannel(1)
                        true
                    }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.DirectionLeft, Key.Menu -> {
                        drawerOpen = true
                        true
                    }
                    Key.DirectionRight -> {
                        switchLine()
                        true
                    }
                    Key.Bookmark -> {
                        val added = container.iptvRepository.toggleFavorite(channel.id)
                        TvToastBus.show(if (added) "已收藏 ${channel.name}" else "已取消收藏 ${channel.name}")
                        true
                    }
                    else -> false
                }
            },
    ) {
        TvLiveVideoSurface(
            controller = controller,
            activeEngine = playerState.activeEngine,
            aspectMode = playerState.aspectMode,
            videoWidth = playerState.videoWidth,
            videoHeight = playerState.videoHeight,
        )

        if (playerState.isLoading || playerState.isBuffering) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier.align(Alignment.Center),
            )
        } else if (activeError != null && !drawerOpen && activeLogReportReq == null) {
            val libmpvSupported = PlayerEngineCapabilities.isLibmpvSupported
            Dialog(
                onDismissRequest = ::exitLivePlayer,
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                ),
            ) {
                val errorRetryFocus = remember { FocusRequester() }
                val errorSwitchLineFocus = remember { FocusRequester() }
                val errorSwitchEngineFocus = remember { FocusRequester() }
                val errorReportFocus = remember { FocusRequester() }
                val errorOpenDrawerFocus = remember { FocusRequester() }
                var dialogHasFocus by remember { mutableStateOf(false) }

                LaunchedEffect(channel.id, activeError) {
                    for (attempt in 0 until 8) {
                        delay(if (attempt == 0) 36L else 55L)
                        if (dialogHasFocus) break
                        runCatching { errorRetryFocus.requestFocus() }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 40.dp)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                Key.DirectionUp, Key.ChannelUp -> {
                                    switchChannel(-1)
                                    true
                                }
                                Key.DirectionDown, Key.ChannelDown -> {
                                    switchChannel(1)
                                    true
                                }
                                Key.Menu -> {
                                    drawerOpen = true
                                    true
                                }
                                else -> false
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xDE2C323E))
                            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(22.dp))
                            .onFocusChanged { dialogHasFocus = it.hasFocus }
                            .focusGroup()
                            .padding(horizontal = 36.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            text = "${channel.name} 暂时无法播放",
                            color = palette.textPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = activeError,
                            color = palette.textSecondary,
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TvActionPill(
                                onClick = {
                                    autoTriedLines = emptySet()
                                    retryTick++
                                    TvToastBus.show("正在重新连接 ${channel.name}")
                                },
                                primary = true,
                                horizontalPadding = 20.dp,
                                verticalPadding = 11.dp,
                                modifier = Modifier
                                    .focusRequester(errorRetryFocus)
                                    .focusProperties {
                                        right = when {
                                            effectiveLines.size > 1 -> errorSwitchLineFocus
                                            libmpvSupported -> errorSwitchEngineFocus
                                            else -> errorReportFocus
                                        }
                                        left = FocusRequester.Cancel
                                    },
                            ) { _, fg ->
                                TvAnimatedIcon(Icons.Rounded.Refresh, null, tint = fg, modifier = Modifier.size(18.dp))
                                Text("重试", color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            }

                            if (effectiveLines.size > 1) {
                                TvActionPill(
                                    onClick = ::switchLine,
                                    horizontalPadding = 20.dp,
                                    verticalPadding = 11.dp,
                                    modifier = Modifier
                                        .focusRequester(errorSwitchLineFocus)
                                        .focusProperties {
                                            left = errorRetryFocus
                                            right = if (libmpvSupported) errorSwitchEngineFocus else errorReportFocus
                                        },
                                ) { _, fg ->
                                    TvAnimatedIcon(Icons.Rounded.SwapHoriz, null, tint = fg, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = "切换线路 (${safeLineIndex + 1}/${effectiveLines.size})",
                                        color = fg,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }

                            if (libmpvSupported) {
                                val altEngine = if (playerState.activeEngine == PlaybackEngineMode.EXOPLAYER) {
                                    PlaybackEngineMode.MPV
                                } else {
                                    PlaybackEngineMode.EXOPLAYER
                                }
                                TvActionPill(
                                    onClick = {
                                        controller.switchEngine(altEngine)
                                        ownedGenRef.set(controller.currentGeneration())
                                        TvToastBus.show("已切换至 ${altEngine.displayName} 重试")
                                    },
                                    horizontalPadding = 20.dp,
                                    verticalPadding = 11.dp,
                                    modifier = Modifier
                                        .focusRequester(errorSwitchEngineFocus)
                                        .focusProperties {
                                            left = if (effectiveLines.size > 1) errorSwitchLineFocus else errorRetryFocus
                                            right = errorReportFocus
                                        },
                                ) { _, fg ->
                                    TvAnimatedIcon(Icons.Rounded.Tune, null, tint = fg, modifier = Modifier.size(18.dp))
                                    Text("切内核重试", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                }
                            }

                            TvActionPill(
                                onClick = {
                                    TvLogReportBus.open(
                                        triggerSource = "直播播放报错",
                                        errorSummary = "${channel.name}：$activeError",
                                        extraContext = "Channel=${channel.name}\nGroup=${channel.group}\nLine=${activeLine?.label.orEmpty()} (${safeLineIndex + 1}/${effectiveLines.size})\nEngine=${playerState.activeEngine.key}\nError=$activeError",
                                    )
                                },
                                horizontalPadding = 20.dp,
                                verticalPadding = 11.dp,
                                modifier = Modifier
                                    .focusRequester(errorReportFocus)
                                    .focusProperties {
                                        left = when {
                                            libmpvSupported -> errorSwitchEngineFocus
                                            effectiveLines.size > 1 -> errorSwitchLineFocus
                                            else -> errorRetryFocus
                                        }
                                        right = errorOpenDrawerFocus
                                    },
                            ) { _, fg ->
                                TvAnimatedIcon(Icons.Rounded.QrCodeScanner, null, tint = fg, modifier = Modifier.size(18.dp))
                                Text("扫码上报日志", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            }

                            TvActionPill(
                                onClick = { drawerOpen = true },
                                horizontalPadding = 20.dp,
                                verticalPadding = 11.dp,
                                modifier = Modifier
                                    .focusRequester(errorOpenDrawerFocus)
                                    .focusProperties {
                                        left = errorReportFocus
                                        right = FocusRequester.Cancel
                                    },
                            ) { _, fg ->
                                Text("频道列表", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }

        // 底部极简台标信息条
        AnimatedVisibility(
            visible = bannerVisible && !drawerOpen && activeError == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.86f),
                        ),
                    )
                    .padding(horizontal = TvMetrics.OverscanHorizontal, vertical = 28.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "${safeIndex + 1}  ${channel.name}",
                        color = Color.White,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${channel.group}  ${activeLine?.label.orEmpty()}  上下换台  右键换源  确认键打开频道与收藏",
                        color = palette.textSecondary,
                        fontSize = 16.sp,
                    )
                }
            }
        }

        // 左侧双栏浅灰半透毛玻璃频道抽屉
        AnimatedVisibility(
            visible = drawerOpen,
            enter = slideInHorizontally { -it } + fadeIn(),
            exit = slideOutHorizontally { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            TvLiveChannelDrawer(
                allChannels = allAvailableChannels,
                groupNames = drawerGroups,
                favoriteIds = iptvState.favoriteIds,
                currentChannel = channel,
                currentLineIndex = safeLineIndex,
                totalLineCount = effectiveLines.size,
                selectedGroup = selectedDrawerGroup,
                onSelectGroup = { selectedDrawerGroup = it },
                onPickChannel = { groupChannels, picked ->
                    if (groupChannels.isNotEmpty()) {
                        activePlaylist = groupChannels
                        currentIndex = groupChannels.indexOfFirst { it.id == picked.id }.coerceAtLeast(0)
                    }
                    drawerOpen = false
                    bannerVisible = true
                },
                onToggleFavorite = { targetCh ->
                    val added = container.iptvRepository.toggleFavorite(targetCh.id)
                    TvToastBus.show(if (added) "已收藏 ${targetCh.name}" else "已取消收藏 ${targetCh.name}")
                },
                onSwitchLine = ::switchLine,
                onDismiss = { drawerOpen = false },
            )
        }
    }
}

@Composable
private fun TvLiveVideoSurface(
    controller: com.anibox.core.player.MpvPlayerController,
    activeEngine: PlaybackEngineMode,
    aspectMode: VideoAspectMode,
    videoWidth: Int,
    videoHeight: Int,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds(),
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
                    Modifier.requiredSize(maxWidth, (cW / videoRatio).dp)
                } else {
                    Modifier.requiredSize((cH * videoRatio).dp, maxHeight)
                }
                VideoAspectMode.FILL -> if (videoRatio > containerRatio) {
                    Modifier.requiredSize((cH * videoRatio).dp, maxHeight)
                } else {
                    Modifier.requiredSize(maxWidth, (cW / videoRatio).dp)
                }
                VideoAspectMode.RATIO_16_9 -> Modifier.requiredSize(maxWidth, (cW / (16f / 9f)).dp)
                VideoAspectMode.RATIO_4_3 -> Modifier.requiredSize((cH * (4f / 3f)).dp, maxHeight)
            }
        } else {
            Modifier.fillMaxSize()
        }

        AndroidView(
            modifier = surfaceModifier,
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    isFocusable = false
                    isClickable = false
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
