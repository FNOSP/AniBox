package com.anibox.tv.ui.player

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnPlayInfo
import com.anibox.core.model.FnSession
import com.anibox.core.model.FnTrackItem
import com.anibox.core.model.MpvMediaStats
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.network.DandanplayClient
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvWatchRecord
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * 大屏全功能点播播放器（双引擎 ExoPlayer + libmpv、遥控盲操、自动弹幕匹配、飞牛外挂字幕与进度同步、自动连播）。
 *
 * 遥控器快捷键：
 * - OK / 播放键：暂停/继续（或唤起 OSD）；
 * - 左 / 右键：无 OSD 时快退/快进；
 * - 上键：直接呼出选集抽屉；
 * - 下键：呼出底部播控栏；
 * - 菜单键：呼出右侧设置抽屉；
 * - 返回键：依次收起抽屉 -> 收起 OSD -> 再按一次退出播放。
 */
@Composable
fun TvPlayerScreen(
    initialTargetGuid: String,
    initialTitle: String,
    seriesTitle: String,
    episodes: List<FnEpisode>,
    preferredMediaGuid: String?,
    fromStart: Boolean,
    session: FnSession,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val container = LocalTvContainer.current
    val controller = container.playerController
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()

    val playerState by controller.state.collectAsState()
    val positionSec by controller.playbackPositionSec.collectAsState()
    val playerPrefs by container.prefStore.playerPrefs.collectAsState()
    val danmakuPrefs by container.prefStore.danmakuPrefs.collectAsState()

    var currentGuid by remember(initialTargetGuid) { mutableStateOf(initialTargetGuid) }
    var currentTitle by remember(initialTargetGuid) { mutableStateOf(initialTitle) }
    var activePlayInfo by remember { mutableStateOf<FnPlayInfo?>(null) }
    var nasSubtitles by remember { mutableStateOf<List<FnTrackItem>>(emptyList()) }
    var danmakuItems by remember { mutableStateOf<List<DanmakuItem>>(emptyList()) }
    var danmakuStatus by remember { mutableStateOf("") }
    var mediaStats by remember { mutableStateOf(MpvMediaStats()) }

    var osdVisible by remember { mutableStateOf(true) }
    var drawerVisible by remember { mutableStateOf(false) }
    var drawerTab by remember { mutableStateOf(TvPlayerDrawerTab.TRACKS) }
    var osdTouchTick by remember { mutableIntStateOf(0) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var skipAppliedForGuid by remember { mutableStateOf("") }
    var nextCountdownSec by remember { mutableIntStateOf(0) }

    val rootFocus = remember { FocusRequester() }
    val playBtnFocus = remember { FocusRequester() }

    val currentEpIdx = remember(episodes, currentGuid) {
        episodes.indexOfFirst { it.guid == currentGuid }
    }
    val nextEpisode = remember(episodes, currentEpIdx) {
        if (currentEpIdx in 0 until episodes.lastIndex) episodes[currentEpIdx + 1] else null
    }

    fun bumpOsd() {
        osdVisible = true
        osdTouchTick++
    }

    fun switchToEpisode(ep: FnEpisode) {
        drawerVisible = false
        nextCountdownSec = 0
        currentGuid = ep.guid
        currentTitle = if (ep.episodeNumber > 0 && seriesTitle.isNotBlank()) {
            "$seriesTitle 第 ${ep.episodeNumber} 集"
        } else {
            ep.title
        }
        bumpOsd()
    }

    // 1. 拉取播放直链、外挂字幕并起播
    LaunchedEffect(currentGuid, preferredMediaGuid) {
        loadError = null
        nasSubtitles = emptyList()
        danmakuItems = emptyList()
        danmakuStatus = ""
        nextCountdownSec = 0
        controller.prepareForSwitch()

        controller.setPreferredEngineMode(playerPrefs.engineMode)
        controller.setHwdec(playerPrefs.hwdecMode)
        controller.setSubtitleScale(playerPrefs.subtitleScale)

        val playRes = container.mediaRepository.fetchPlayInfo(
            session = session,
            targetGuid = currentGuid,
            preferredMediaGuid = preferredMediaGuid,
        )
        playRes.onFailure { err ->
            loadError = err.message.orEmpty().ifBlank { "获取播放地址失败" }
        }.onSuccess { info ->
            activePlayInfo = info
            if (currentTitle.isBlank()) currentTitle = info.title
            val startPos = if (fromStart && currentGuid == initialTargetGuid) 0.0 else info.resumeSec
            val isAnime = runCatching { container.mediaRepository.detectIsAnimeItem(session, info.itemGuid) }
                .getOrDefault(false)
            val shader = if (playerPrefs.autoAnimeShader && isAnime && playerPrefs.defaultShader == ShaderPreset.OFF) {
                ShaderPreset.A4K_FAST_A
            } else {
                playerPrefs.defaultShader
            }
            controller.load(
                PlaybackRequest(
                    url = info.streamUrl,
                    headers = info.headers,
                    title = currentTitle.ifBlank { info.title },
                    startPositionSec = startPos,
                    initialShader = shader,
                    isLive = info.isLive,
                ),
            )
            // 并发拉取飞牛外挂字幕列表
            launch {
                val streamInfo = runCatching {
                    container.mediaRepository.fetchStreamInfo(session, info.itemGuid)
                }.getOrNull()
                nasSubtitles = streamInfo?.subtitleTracks?.filter { it.isExternal }.orEmpty()
            }
            // 并发自动匹配弹幕（优先自建源，其次官方弹弹Play）
            launch {
                val epObj = episodes.getOrNull(currentEpIdx)
                val qTitle = seriesTitle.ifBlank { info.title }
                val epNum = epObj?.episodeNumber?.takeIf { it > 0 } ?: 1
                val seasonNum = epObj?.seasonNumber?.takeIf { it > 0 } ?: 1
                danmakuStatus = "正在匹配弹幕"
                val customUrl = danmakuPrefs.customApiUrl.trim()
                val client = if (customUrl.isNotBlank()) {
                    DandanplayClient(
                        appId = "",
                        appSecret = "",
                        baseUrl = customUrl,
                        token = danmakuPrefs.customApiToken,
                        sourceName = "自建弹幕源",
                    )
                } else {
                    container.dandanplayClient
                }
                val match = runCatching {
                    client.fetchDanmakuForEpisode(
                        seriesTitle = qTitle,
                        episodeNumber = epNum,
                        seasonNumber = seasonNum,
                    )
                }.getOrNull()
                if (match != null && match.items.isNotEmpty()) {
                    danmakuItems = match.items
                    danmakuStatus = match.statusNote
                } else {
                    danmakuStatus = match?.statusNote.orEmpty()
                }
            }
        }
    }

    // 2. 定时上报播放进度至飞牛与本地历史
    LaunchedEffect(activePlayInfo?.itemGuid) {
        val info = activePlayInfo ?: return@LaunchedEffect
        while (true) {
            delay(12_000L)
            val pos = controller.currentPositionSec
            val dur = controller.state.value.durationSec
            if (pos > 3.0 && dur > 10.0) {
                runCatching { container.mediaRepository.reportPlayProgress(session, info, pos, dur) }
                container.prefStore.recordWatch(
                    TvWatchRecord(
                        guid = info.itemGuid,
                        title = currentTitle.ifBlank { info.title },
                        subtitle = formatClock(pos),
                        positionSec = pos,
                        durationSec = dur,
                    ),
                )
            }
        }
    }

    // 3. 自动跳过片头与片尾连播倒计时
    LaunchedEffect(positionSec, playerState.eofReached, playerPrefs.skipIntroSec, playerPrefs.skipOutroSec) {
        val intro = playerPrefs.skipIntroSec
        if (intro > 5 && skipAppliedForGuid != currentGuid && positionSec in 1.0..(intro - 2).toDouble()) {
            skipAppliedForGuid = currentGuid
            controller.seekTo(intro.toDouble())
            TvToastBus.show("已自动跳过片头")
        }
        val dur = playerState.durationSec
        val outro = playerPrefs.skipOutroSec
        val hitOutro = outro > 5 && dur > outro + 30 && positionSec >= dur - outro
        if ((playerState.eofReached || hitOutro) && playerPrefs.autoPlayNext && nextEpisode != null && nextCountdownSec == 0) {
            nextCountdownSec = 5
        }
    }

    LaunchedEffect(nextCountdownSec) {
        if (nextCountdownSec <= 0) return@LaunchedEffect
        delay(1000L)
        if (nextCountdownSec == 1) {
            nextEpisode?.let { switchToEpisode(it) }
        } else {
            nextCountdownSec--
        }
    }

    // 4. OSD 自动隐退与媒体参数刷新
    LaunchedEffect(osdVisible, drawerVisible, osdTouchTick, playerState.isPlaying) {
        if (!osdVisible || drawerVisible || !playerState.isPlaying) return@LaunchedEffect
        delay(4500L)
        osdVisible = false
    }

    LaunchedEffect(drawerVisible, drawerTab) {
        if (drawerVisible && drawerTab == TvPlayerDrawerTab.STATS) {
            while (drawerVisible && drawerTab == TvPlayerDrawerTab.STATS) {
                mediaStats = controller.readMediaStats()
                delay(1000L)
            }
        }
    }

    LaunchedEffect(osdVisible, drawerVisible) {
        when {
            drawerVisible -> Unit
            osdVisible -> runCatching { playBtnFocus.requestFocus() }
            else -> runCatching { rootFocus.requestFocus() }
        }
    }

    // 5. 监听引擎自动回退通知
    LaunchedEffect(playerState.fallbackNoticeTick) {
        val msg = playerState.fallbackNotice
        if (!msg.isNullOrBlank()) {
            TvToastBus.show(msg)
        }
    }

    DisposableEffect(Unit) {
        val gen = controller.currentGeneration()
        onDispose {
            val info = activePlayInfo
            val pos = controller.currentPositionSec
            val dur = controller.state.value.durationSec
            if (info != null && pos > 3.0 && dur > 10.0) {
                scope.launch {
                    runCatching { container.mediaRepository.reportPlayProgress(session, info, pos, dur) }
                }
            }
            controller.stopIfGeneration(gen)
            controller.detachSurface()
        }
    }

    BackHandler {
        when {
            drawerVisible -> drawerVisible = false
            osdVisible -> osdVisible = false
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 2000L) {
                    onBack()
                } else {
                    lastBackPressMs = now
                    TvToastBus.show("再按一次返回键退出播放")
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (drawerVisible) {
                    if (ev.key == Key.Menu) {
                        drawerVisible = false
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }
                when (ev.key) {
                    Key.MediaPlayPause, Key.Spacebar -> {
                        controller.togglePause()
                        bumpOsd()
                        true
                    }
                    Key.Menu -> {
                        drawerTab = TvPlayerDrawerTab.TRACKS
                        drawerVisible = true
                        osdVisible = false
                        true
                    }
                    Key.DirectionCenter, Key.Enter -> {
                        if (!osdVisible) {
                            controller.togglePause()
                            bumpOsd()
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionLeft -> {
                        if (!osdVisible) {
                            controller.seekRelative(-playerPrefs.seekStepSec.toDouble())
                            bumpOsd()
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionRight -> {
                        if (!osdVisible) {
                            controller.seekRelative(playerPrefs.seekStepSec.toDouble())
                            bumpOsd()
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionUp -> {
                        if (!osdVisible) {
                            drawerTab = if (episodes.isNotEmpty()) TvPlayerDrawerTab.EPISODES else TvPlayerDrawerTab.TRACKS
                            drawerVisible = true
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionDown -> {
                        if (!osdVisible) {
                            bumpOsd()
                            true
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            },
    ) {
        // 视频渲染 Surface（自动适配 ExoPlayer 与 libmpv 画面比例）
        TvVideoSurface(
            controller = controller,
            activeEngine = playerState.activeEngine,
            aspectMode = playerState.aspectMode,
            videoWidth = playerState.videoWidth,
            videoHeight = playerState.videoHeight,
        )

        // 原生高性能弹幕层
        if (danmakuPrefs.enabled && danmakuItems.isNotEmpty()) {
            TvDanmakuOverlay(
                items = danmakuItems,
                prefs = danmakuPrefs,
                isPlaying = playerState.isPlaying,
                speed = playerState.speed,
                positionFlow = controller.playbackPositionSec,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 加载/缓冲指示或错误提示
        if (loadError != null || !playerState.error.isNullOrBlank()) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xE010141F))
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = loadError ?: playerState.error.orEmpty(),
                    color = palette.danger,
                    fontSize = 15.sp,
                )
                TvActionPill(onClick = onBack, primary = true) { _, fg ->
                    Text("返回", color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        } else if (playerState.isLoading || playerState.isBuffering) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // 下一集倒计时悬浮卡
        if (nextCountdownSec > 0 && nextEpisode != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 48.dp, bottom = 110.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xE810141F))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${nextCountdownSec}s 后自动播放下一集",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                TvActionPill(onClick = { switchToEpisode(nextEpisode) }, primary = true, horizontalPadding = 14.dp, verticalPadding = 7.dp) { _, fg ->
                    Text("立即播放", color = fg, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                TvActionPill(onClick = { nextCountdownSec = 0 }, horizontalPadding = 12.dp, verticalPadding = 7.dp) { _, fg ->
                    Text("取消", color = fg, fontSize = 13.sp)
                }
            }
        }

        // 底部 OSD 控制栏
        TvPlayerOsdOverlay(
            visible = osdVisible && !drawerVisible,
            title = currentTitle,
            danmakuStatus = danmakuStatus,
            danmakuEnabled = danmakuPrefs.enabled,
            hasEpisodes = episodes.isNotEmpty(),
            hasNextEpisode = nextEpisode != null,
            playerState = playerState,
            positionSec = positionSec,
            playButtonFocus = playBtnFocus,
            onTogglePause = {
                controller.togglePause()
                bumpOsd()
            },
            onSeekBy = { delta ->
                controller.seekRelative(delta)
                bumpOsd()
            },
            onNextEpisode = { nextEpisode?.let { switchToEpisode(it) } },
            onToggleDanmaku = {
                container.prefStore.updateDanmakuPrefs { it.copy(enabled = !it.enabled) }
                bumpOsd()
            },
            onOpenEpisodes = {
                drawerTab = TvPlayerDrawerTab.EPISODES
                drawerVisible = true
                osdVisible = false
            },
            onOpenSettings = {
                drawerTab = TvPlayerDrawerTab.TRACKS
                drawerVisible = true
                osdVisible = false
            },
        )

        // 右侧设置与选集抽屉
        TvPlayerSideDrawer(
            visible = drawerVisible,
            initialTab = drawerTab,
            episodes = episodes,
            currentEpisodeGuid = currentGuid,
            nasSubtitles = nasSubtitles,
            playerState = playerState,
            danmakuPrefs = danmakuPrefs,
            mediaStats = mediaStats,
            onSelectEpisode = { switchToEpisode(it) },
            onSelectAudio = { aid ->
                controller.selectAudioTrack(aid)
                TvToastBus.show("已切换音轨")
            },
            onSelectSubtitle = { sid ->
                controller.selectSubtitleTrack(sid)
                TvToastBus.show(if (sid == null) "已关闭字幕" else "已切换字幕")
            },
            onLoadNasSubtitle = { sub ->
                scope.launch {
                    TvToastBus.show("正在下载字幕：${sub.title}")
                    val ext = sub.codec.lowercase().takeIf { it in setOf("ass", "ssa", "srt", "vtt") } ?: "ass"
                    val outFile = File(context.cacheDir, "subs/${sub.guid}.$ext")
                    container.mediaRepository.downloadSubtitle(session, sub.guid, outFile)
                        .onSuccess { file ->
                            controller.addAssSubtitle(file.absolutePath, select = true, title = sub.title)
                            TvToastBus.show("已挂载字幕：${sub.title}")
                        }
                        .onFailure { err ->
                            TvToastBus.show(err.message ?: "字幕下载失败")
                        }
                }
            },
            onSelectSpeed = { spd ->
                controller.setSpeed(spd)
                TvToastBus.show("播放倍速 ${spd}x")
            },
            onSelectAspect = { mode ->
                controller.setAspectMode(mode)
                TvToastBus.show("画面比例：${mode.label}")
            },
            onSelectEngine = { mode ->
                container.prefStore.updatePlayerPrefs { it.copy(engineMode = mode) }
                controller.switchEngine(mode)
                TvToastBus.show("已切换内核：${mode.displayName}")
            },
            onSelectShader = { preset ->
                container.prefStore.updatePlayerPrefs { it.copy(defaultShader = preset) }
                controller.applyShader(preset)
                TvToastBus.show("超分模式：${preset.displayName}")
            },
            onUpdateDanmaku = { transform ->
                container.prefStore.updateDanmakuPrefs(transform)
            },
        )
    }
}

@Composable
private fun TvVideoSurface(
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
                    isClickable = false
                    isFocusable = false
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
