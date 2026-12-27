package com.anibox.tv.ui.player

import android.app.Activity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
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
import com.anibox.tv.data.TvPerformanceMode
import com.anibox.tv.data.TvSmartSkipSegment
import com.anibox.tv.data.TvWatchRecord
import com.anibox.tv.player.TvDisplayRefreshController
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * 大屏全功能点播播放器（对标 Wholphin / BV / SmartTube / Findroid）：
 * - 场景化双核（ExoPlayer 硬件杜比视界/HDR/音频透传 + libmpv ASS 字幕/Anime4K）与失败自动无缝回退；
 * - AFR 自动刷新率匹配（23.976/24/25/50/60Hz）与 HDMI 音频源码透传；
 * - NAS 音频指纹智能跳过片头片尾角标（按 OK 一键秒跳）与自动连播倒计时；
 * - SmartTube/BV 级遥控器盲操：
 *   - 短按 OK：有跳过角标时直接跳过，否则暂停/继续；长按 OK 或菜单键呼出右侧抽屉；
 *   - 短按 左/右：±步进快退/快进；长按右键：临时 2.0x 倍速快播（松手自动恢复）；长按左键：加速连续回退；
 *   - 上键：选集抽屉；下键：完整进度条 OSD；返回键：抽屉 -> OSD -> 二次确认退出。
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
    val nasPrefs by container.prefStore.nasIptvPrefs.collectAsState()

    val afrController = remember(context) { TvDisplayRefreshController(context as? Activity) }

    var currentGuid by remember(initialTargetGuid) { mutableStateOf(initialTargetGuid) }
    var currentTitle by remember(initialTargetGuid) { mutableStateOf(initialTitle) }
    var activePlayInfo by remember { mutableStateOf<FnPlayInfo?>(null) }
    var nasSubtitles by remember { mutableStateOf<List<FnTrackItem>>(emptyList()) }
    var danmakuItems by remember { mutableStateOf<List<DanmakuItem>>(emptyList()) }
    var danmakuStatus by remember { mutableStateOf("") }
    var smartSkipSegment by remember { mutableStateOf<TvSmartSkipSegment?>(null) }
    var mediaStats by remember { mutableStateOf(MpvMediaStats()) }

    var osdVisible by remember { mutableStateOf(true) }
    var drawerVisible by remember { mutableStateOf(false) }
    var drawerTab by remember { mutableStateOf(TvPlayerDrawerTab.TRACKS) }
    var osdTouchTick by remember { mutableIntStateOf(0) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var introSkippedForGuid by remember { mutableStateOf("") }
    var introPromptDismissedForGuid by remember { mutableStateOf("") }
    var nextCountdownSec by remember { mutableIntStateOf(0) }

    // SmartTube / BV 级长按倍速与轻量化快进浮标状态
    var tempFastForwardActive by remember { mutableStateOf(false) }
    var savedSpeedBeforeHold by remember { mutableDoubleStateOf(1.0) }
    var leftLongSeeking by remember { mutableStateOf(false) }
    var seekBadgeText by remember { mutableStateOf("") }
    var seekBadgeTick by remember { mutableIntStateOf(0) }

    val rootFocus = remember { FocusRequester() }
    val playBtnFocus = remember { FocusRequester() }

    val currentEpIdx = remember(episodes, currentGuid) {
        episodes.indexOfFirst { it.guid == currentGuid }
    }
    val nextEpisode = remember(episodes, currentEpIdx) {
        if (currentEpIdx in 0 until episodes.lastIndex) episodes[currentEpIdx + 1] else null
    }

    // 计算当前是否落入可跳过片头区间（优先 NAS 智能分段，其次本地手动设置）
    val effectiveIntroStart = remember(smartSkipSegment, playerPrefs.skipIntroSec) {
        smartSkipSegment?.takeIf { it.hasIntro }?.introStart ?: 0.0
    }
    val effectiveIntroEnd = remember(smartSkipSegment, playerPrefs.skipIntroSec) {
        smartSkipSegment?.takeIf { it.hasIntro }?.introEnd ?: playerPrefs.skipIntroSec.toDouble()
    }
    val inIntroWindow = effectiveIntroEnd > effectiveIntroStart + 5.0 &&
        introSkippedForGuid != currentGuid &&
        introPromptDismissedForGuid != currentGuid &&
        positionSec >= effectiveIntroStart &&
        positionSec < effectiveIntroEnd - 1.5

    fun bumpOsd() {
        osdVisible = true
        osdTouchTick++
    }

    fun showSeekBadge(text: String) {
        seekBadgeText = text
        seekBadgeTick++
    }

    fun triggerSkipIntro() {
        if (effectiveIntroEnd <= 1.0) return
        introSkippedForGuid = currentGuid
        controller.seekTo(effectiveIntroEnd)
        val label = if (smartSkipSegment?.hasIntro == true) "已智能跳过片头" else "已跳过片头"
        TvToastBus.show(label)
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

    // 1. 拉取播放直链、外挂字幕、NAS 智能片头片尾与弹幕并起播
    LaunchedEffect(currentGuid, preferredMediaGuid) {
        loadError = null
        nasSubtitles = emptyList()
        danmakuItems = emptyList()
        danmakuStatus = ""
        smartSkipSegment = null
        nextCountdownSec = 0
        controller.prepareForSwitch()

        controller.setPreferredEngineMode(playerPrefs.engineMode)
        controller.setHwdec(playerPrefs.hwdecMode)
        controller.setSubtitleScale(playerPrefs.subtitleScale)
        controller.setAudioPassthrough(playerPrefs.audioPassthrough)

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

            // 并发查询 NAS 增强服务音频指纹智能片头片尾分段
            if (playerPrefs.useNasSmartSkip && nasPrefs.nasBaseUrl.isNotBlank() && nasPrefs.nasAuthCode.isNotBlank()) {
                launch {
                    smartSkipSegment = container.nasServiceClient.fetchSmartSkipSegment(nasPrefs, info.itemGuid)
                }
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

    // 2. AFR 自动帧率匹配（监听实际视频帧率自动调整电视显示刷新率）
    LaunchedEffect(playerState.videoFps, playerPrefs.afrMode) {
        if (playerState.videoFps > 10f) {
            val res = afrController.applyForVideo(playerState.videoFps, playerPrefs.afrMode)
            if (res.switched && res.summary.isNotBlank()) {
                TvToastBus.show(res.summary)
            }
        }
    }

    // 3. 定时上报播放进度至飞牛与本地历史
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

    // 4. 智能跳过片头（自动模式或角标触发）与片尾连播倒计时
    LaunchedEffect(
        positionSec,
        playerState.eofReached,
        smartSkipSegment,
        playerPrefs.skipIntroSec,
        playerPrefs.skipOutroSec,
        playerPrefs.autoSkipIntro,
    ) {
        if (inIntroWindow && playerPrefs.autoSkipIntro && positionSec >= effectiveIntroStart + 0.8) {
            triggerSkipIntro()
        }
        val dur = playerState.durationSec
        val creditsStart = smartSkipSegment?.takeIf { it.hasCredits }?.creditsStart ?: 0.0
        val manualOutro = playerPrefs.skipOutroSec
        val hitCredits = when {
            creditsStart > 30.0 -> positionSec >= creditsStart
            manualOutro > 5 && dur > manualOutro + 30 -> positionSec >= dur - manualOutro
            else -> false
        }
        if ((playerState.eofReached || hitCredits) && playerPrefs.autoPlayNext && nextEpisode != null && nextCountdownSec == 0) {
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

    // 5. 轻量化快进浮标自动消失
    LaunchedEffect(seekBadgeTick) {
        if (seekBadgeText.isBlank()) return@LaunchedEffect
        delay(1100L)
        if (!tempFastForwardActive && !leftLongSeeking) {
            seekBadgeText = ""
        }
    }

    // 6. OSD 自动隐退与媒体参数刷新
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

    // 7. 监听引擎自动回退通知
    LaunchedEffect(playerState.fallbackNoticeTick) {
        val msg = playerState.fallbackNotice
        if (!msg.isNullOrBlank()) {
            TvToastBus.show(msg)
        }
    }

    DisposableEffect(Unit) {
        val gen = controller.currentGeneration()
        onDispose {
            if (tempFastForwardActive) {
                controller.setSpeed(savedSpeedBeforeHold)
            }
            afrController.restore()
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
            inIntroWindow -> introPromptDismissedForGuid = currentGuid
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
                val repeat = ev.nativeKeyEvent.repeatCount
                if (drawerVisible) {
                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.Menu) {
                        drawerVisible = false
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }

                // 松键收尾：结束长按 2x 临时倍速、结束长按加速回退，或触发短按左右快进退
                if (ev.type == KeyEventType.KeyUp) {
                    when (ev.key) {
                        Key.DirectionRight -> {
                            if (tempFastForwardActive) {
                                tempFastForwardActive = false
                                controller.setSpeed(savedSpeedBeforeHold)
                                seekBadgeText = ""
                                return@onPreviewKeyEvent true
                            }
                            if (!osdVisible) {
                                val step = playerPrefs.seekStepSec
                                controller.seekRelative(step.toDouble())
                                showSeekBadge("快进 +${step}s")
                                return@onPreviewKeyEvent true
                            }
                        }
                        Key.DirectionLeft -> {
                            if (leftLongSeeking) {
                                leftLongSeeking = false
                                seekBadgeText = ""
                                return@onPreviewKeyEvent true
                            }
                            if (!osdVisible) {
                                val step = playerPrefs.seekStepSec
                                controller.seekRelative(-step.toDouble())
                                showSeekBadge("快退 -${step}s")
                                return@onPreviewKeyEvent true
                            }
                        }
                        else -> Unit
                    }
                    return@onPreviewKeyEvent false
                }

                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false

                when (ev.key) {
                    Key.MediaPlayPause, Key.Spacebar -> {
                        if (repeat == 0) {
                            controller.togglePause()
                            bumpOsd()
                        }
                        true
                    }
                    Key.Menu -> {
                        if (repeat == 0) {
                            drawerTab = TvPlayerDrawerTab.TRACKS
                            drawerVisible = true
                            osdVisible = false
                        }
                        true
                    }
                    Key.DirectionCenter, Key.Enter -> {
                        if (!osdVisible) {
                            if (repeat >= 3) {
                                // 长按确定键直呼右侧设置抽屉
                                drawerTab = TvPlayerDrawerTab.PLAYBACK
                                drawerVisible = true
                                true
                            } else if (repeat == 0) {
                                if (inIntroWindow) {
                                    triggerSkipIntro()
                                } else {
                                    controller.togglePause()
                                    bumpOsd()
                                }
                                true
                            } else {
                                true
                            }
                        } else {
                            false
                        }
                    }
                    Key.DirectionRight -> {
                        if (!osdVisible) {
                            if (repeat >= 2) {
                                if (!tempFastForwardActive) {
                                    savedSpeedBeforeHold = playerState.speed.takeIf { it > 0.2 } ?: 1.0
                                    tempFastForwardActive = true
                                    controller.setSpeed(2.0)
                                    seekBadgeText = "2.0x 倍速快进  松开恢复"
                                }
                            }
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionLeft -> {
                        if (!osdVisible) {
                            if (repeat >= 2) {
                                leftLongSeeking = true
                                val accelStep = (playerPrefs.seekStepSec * if (repeat >= 6) 3 else 2).coerceAtMost(45)
                                controller.seekRelative(-accelStep.toDouble())
                                showSeekBadge("连续快退 -${accelStep}s")
                            }
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionUp -> {
                        if (!osdVisible && repeat == 0) {
                            drawerTab = if (episodes.isNotEmpty()) TvPlayerDrawerTab.EPISODES else TvPlayerDrawerTab.TRACKS
                            drawerVisible = true
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionDown -> {
                        if (!osdVisible && repeat == 0) {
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
        // 视频渲染 Surface（同步绑定 AFR Surface 句柄）
        TvVideoSurface(
            controller = controller,
            activeEngine = playerState.activeEngine,
            aspectMode = playerState.aspectMode,
            videoWidth = playerState.videoWidth,
            videoHeight = playerState.videoHeight,
            onSurfaceChange = { surface -> afrController.attachSurface(surface) },
        )

        // 原生高性能弹幕层（低配盒子自动限轨降载保帧率）
        if (danmakuPrefs.enabled && danmakuItems.isNotEmpty()) {
            TvDanmakuOverlay(
                items = danmakuItems,
                prefs = danmakuPrefs,
                isPlaying = playerState.isPlaying,
                speed = playerState.speed,
                positionFlow = controller.playbackPositionSec,
                liteMode = playerPrefs.performanceMode == TvPerformanceMode.LITE,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 顶部轻量化盲操快进 / 2x 临时倍速胶囊（不遮挡视频主体）
        if (seekBadgeText.isNotBlank()) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 34.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xD90E131E))
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(999.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val icon = if (seekBadgeText.contains("退")) Icons.Rounded.FastRewind else Icons.Rounded.FastForward
                TvAnimatedIcon(icon, null, tint = palette.accent, modifier = Modifier.size(18.dp))
                Text(
                    text = seekBadgeText,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // 加载/缓冲指示或带一键切核重试的错误浮层
        if (loadError != null || !playerState.error.isNullOrBlank()) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xE610141F))
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(18.dp))
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = loadError ?: playerState.error.orEmpty(),
                    color = palette.danger,
                    fontSize = 15.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvActionPill(
                        onClick = {
                            val alt = if (playerState.activeEngine == PlaybackEngineMode.EXOPLAYER) {
                                PlaybackEngineMode.MPV
                            } else {
                                PlaybackEngineMode.EXOPLAYER
                            }
                            loadError = null
                            controller.switchEngine(alt)
                            TvToastBus.show("已切换至 ${alt.displayName} 重试")
                        },
                        primary = true,
                    ) { _, fg ->
                        Text("切换内核重试", color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    TvActionPill(onClick = onBack) { _, fg ->
                        Text("返回", color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        } else if (playerState.isLoading || playerState.isBuffering) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // 右下角「跳过片头（按确定键）」悬浮角标（不干扰全屏观影，按一下 OK 直接秒跳）
        if (inIntroWindow && !drawerVisible && nextCountdownSec == 0) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 48.dp, bottom = if (osdVisible) 138.dp else 44.dp),
            ) {
                TvActionPill(
                    onClick = ::triggerSkipIntro,
                    primary = true,
                    horizontalPadding = 20.dp,
                    verticalPadding = 11.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.SkipNext, null, tint = fg, modifier = Modifier.size(18.dp))
                    Text(
                        text = if (smartSkipSegment?.hasIntro == true) "跳过片头  按确定键" else "跳过片头",
                        color = fg,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // 下一集倒计时悬浮卡
        if (nextCountdownSec > 0 && nextEpisode != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 48.dp, bottom = 110.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xE810141F))
                    .border(1.dp, palette.glassBorder, RoundedCornerShape(16.dp))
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
                TvActionPill(
                    onClick = { switchToEpisode(nextEpisode) },
                    primary = true,
                    horizontalPadding = 14.dp,
                    verticalPadding = 7.dp,
                ) { _, fg ->
                    Text("立即播放", color = fg, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                TvActionPill(
                    onClick = { nextCountdownSec = 0 },
                    horizontalPadding = 12.dp,
                    verticalPadding = 7.dp,
                ) { _, fg ->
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
    onSurfaceChange: (Surface?) -> Unit,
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
                            onSurfaceChange(holder.surface)
                            controller.attachSurface(holder.surface, width, height)
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            controller.setSurfaceSize(width, height)
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            onSurfaceChange(null)
                            controller.detachSurface()
                        }
                    })
                }
            },
        )
    }
}
