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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.SwapHoriz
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvIptvChannel
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 全屏电视直播播放器（专攻遥控器盲操）：
 * - 上 / 下键：直接切换上一台 / 下一台；
 * - OK / 左键：呼出左侧半透明频道列表抽屉；
 * - 右键：在当前频道的多条备用线路间秒切；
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

    var currentIndex by remember { mutableIntStateOf(initialIndex.coerceIn(0, channels.lastIndex)) }
    var lineIndex by remember(currentIndex) { mutableIntStateOf(0) }
    var drawerOpen by remember { mutableStateOf(false) }
    var bannerVisible by remember { mutableStateOf(true) }
    val rootFocus = remember { FocusRequester() }
    val ownedGenRef = remember { AtomicLong(-1L) }
    val stoppedRef = remember { AtomicBoolean(false) }

    val channel = channels[currentIndex]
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
        currentIndex = (currentIndex + delta + channels.size) % channels.size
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

    LaunchedEffect(currentIndex, lineIndex) {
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

    LaunchedEffect(bannerVisible, currentIndex, lineIndex) {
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
                if (drawerOpen) {
                    if (ev.key == Key.DirectionRight) {
                        drawerOpen = false
                        return@onPreviewKeyEvent true
                    }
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
                    Key.DirectionCenter, Key.Enter, Key.DirectionLeft -> {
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
                        text = "${currentIndex + 1}  ${channel.name}",
                        color = Color.White,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${channel.group}  ${activeLine?.label.orEmpty()}  上下键换台  右键换源  确认键选台",
                        color = palette.textSecondary,
                        fontSize = 16.sp,
                    )
                }
            }
        }

        // 左侧半透明毛玻璃频道抽屉
        AnimatedVisibility(
            visible = drawerOpen,
            enter = slideInHorizontally { -it } + fadeIn(),
            exit = slideOutHorizontally { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            Column(
                modifier = Modifier
                    .width(410.dp)
                    .fillMaxHeight()
                    .background(Color(0xCC484E5C))
                    .border(1.dp, palette.glassBorder)
                    .padding(26.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("频道列表", color = palette.textPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val isFav = channel.id in iptvState.favoriteIds
                        TvActionPill(
                            onClick = {
                                val added = container.iptvRepository.toggleFavorite(channel.id)
                                TvToastBus.show(if (added) "已收藏 ${channel.name}" else "已取消收藏")
                            },
                            horizontalPadding = 12.dp,
                            verticalPadding = 9.dp,
                        ) { _, fg ->
                            TvAnimatedIcon(
                                if (isFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                "收藏",
                                tint = if (isFav) palette.danger else fg,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        TvActionPill(
                            onClick = { switchLine() },
                            horizontalPadding = 12.dp,
                            verticalPadding = 9.dp,
                        ) { _, fg ->
                            TvAnimatedIcon(Icons.Rounded.SwapHoriz, "切线", tint = fg, modifier = Modifier.size(20.dp))
                        }
                    }
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    itemsIndexed(channels, key = { _, ch -> "dr_${ch.id}" }) { idx, ch ->
                        val active = idx == currentIndex
                        TvFocusCard(
                            onClick = {
                                currentIndex = idx
                                drawerOpen = false
                                bannerVisible = true
                            },
                            shape = RoundedCornerShape(14.dp),
                            focusedScale = 1.03f,
                            unfocusedBg = if (active) palette.accentSoft else Color.Transparent,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${idx + 1}  ${ch.name}",
                                    color = if (active) palette.accent else palette.textPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = ch.group,
                                    color = palette.textMuted,
                                    fontSize = 14.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
