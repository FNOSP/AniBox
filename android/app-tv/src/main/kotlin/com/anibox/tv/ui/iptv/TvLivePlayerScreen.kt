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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 全屏电视直播播放器（专攻遥控器盲操 + 左侧双栏分组频道抽屉）：
 * - 上 / 下键：直接切换当前频道池的上一台 / 下一台；
 * - OK / 左键 / 菜单键：呼出左侧半透毛玻璃分组频道抽屉（自动定位正在播放的频道）；
 * - 右键（抽屉关闭时）：在当前频道的多条备用线路间秒切；
 * - 抽屉打开时：彻底放行方向键给抽屉内的顶部「收藏 / 切线」栏、左侧分组栏与右侧频道列；
 * - 返回键：收起抽屉或退出直播。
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
    var drawerOpen by remember { mutableStateOf(false) }
    var bannerVisible by remember { mutableStateOf(true) }
    val rootFocus = remember { FocusRequester() }
    val ownedGenRef = remember { AtomicLong(-1L) }
    val stoppedRef = remember { AtomicBoolean(false) }

    val safeIndex = currentIndex.coerceIn(0, activePlaylist.lastIndex)
    val channel = activePlaylist[safeIndex]
    val activeLine = channel.sources.getOrNull(lineIndex) ?: channel.sources.firstOrNull()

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
        if (channel.sources.size <= 1) {
            TvToastBus.show("当前频道仅有一条线路")
            return
        }
        lineIndex = (lineIndex + 1) % channel.sources.size
        bannerVisible = true
        TvToastBus.show("已切换至 ${channel.sources[lineIndex].label}")
    }

    LaunchedEffect(channel.id, lineIndex) {
        if (stoppedRef.get()) return@LaunchedEffect
        val line = activeLine ?: return@LaunchedEffect
        container.iptvRepository.markWatched(channel.id)
        controller.prepareForSwitch()
        controller.load(
            PlaybackRequest(
                url = line.url,
                title = channel.name,
                isLive = true,
                preferDirectEngine = true,
                initialShader = ShaderPreset.OFF,
            ),
        )
        ownedGenRef.set(controller.currentGeneration())
    }

    LaunchedEffect(bannerVisible, channel.id, lineIndex) {
        if (!bannerVisible) return@LaunchedEffect
        delay(3800L)
        bannerVisible = false
    }

    LaunchedEffect(drawerOpen) {
        if (!drawerOpen) {
            runCatching { rootFocus.requestFocus() }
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
                    else -> false
                }
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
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

        if (playerState.isLoading || playerState.isBuffering) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // 底部极简台标信息条
        AnimatedVisibility(
            visible = bannerVisible && !drawerOpen,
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
                        text = "${channel.group}  ${activeLine?.label.orEmpty()}  上下键换台  右键换源  确认键打开频道菜单",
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
                currentLineIndex = lineIndex,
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
