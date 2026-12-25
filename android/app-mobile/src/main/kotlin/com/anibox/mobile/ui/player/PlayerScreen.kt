package com.anibox.mobile.ui.player

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.DanmakuItem
import com.anibox.core.network.FnApiClient
import com.anibox.mobile.auth.LocalFnConnectionManager
import com.anibox.mobile.ui.profile.FnRouteConfigDialog
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaVersion
import com.anibox.core.model.FnPlayInfo
import com.anibox.core.model.FnQualityBundle
import com.anibox.core.model.FnQualityOption
import com.anibox.core.model.FnSession
import com.anibox.core.model.FnTrackItem
import com.anibox.core.model.MpvMediaStats
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.network.DandanplayClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.MpvPlayerController
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.mobile.ui.components.MediaActionStateBus
import com.anibox.mobile.ui.components.rememberAppStarted
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.player.BackgroundAudioService
import com.anibox.mobile.player.DanmakuOverlay
import com.anibox.mobile.player.DanmakuView
import com.anibox.mobile.tvbox.MobileTvboxEngine
import com.anibox.mobile.tvbox.OnlinePlayContext
import com.anibox.mobile.tvbox.OnlineSourceSessionCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private const val DEFAULT_SAMPLE_URL =
    "https://media.w3.org/2010/05/sintel/trailer.mp4"

/**
 * AniBox 完整全屏手势播放器：
 * - 顶栏：返回 - 第几季第几集 - 集标题（不显示剧名） | 最右：超分展示 - 省略号（视频详情/媒体统计弹窗）
 * - 中间右侧：居中右置锁定/解锁按钮
 * - 底栏：进度条 + 左（倍速-字幕-音频）| 中（快退10s-播放/暂停-快进10s-下一集）| 右（超分-弹幕-选集）
 */
@Composable
fun FullPlayerScreen(
    controller: MpvPlayerController,
    session: FnSession? = null,
    repository: FnMediaRepository? = null,
    initialGuid: String? = null,
    initialEpisodes: List<FnEpisode> = emptyList(),
    preferredMediaGuid: String? = null,
    fromStart: Boolean = false,
    directRequest: PlaybackRequest? = null,
    onlinePlayContext: OnlinePlayContext? = null,
    defaultShader: ShaderPreset = ShaderPreset.OFF,
    autoAnimeShaderEnabled: Boolean = true,
    isInPipMode: Boolean = false,
    onSubtitleScaleChanged: (Float) -> Unit = {},
    onProgressReported: () -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val isAppStarted = rememberAppStarted()
    val scope = rememberCoroutineScope()
    val state by controller.state.collectAsState()
    val danmakuSourceSettings = remember(context) {
        com.anibox.mobile.ui.profile.DanmakuSourceStore(context).load()
    }
    val dandanplayClient = remember(danmakuSourceSettings) {
        val useCustom = danmakuSourceSettings.useCustomDandanplay
        val effAppId = if (useCustom && danmakuSourceSettings.customDandanAppId.isNotBlank()) {
            danmakuSourceSettings.customDandanAppId
        } else {
            BuildConfig.DANDANPLAY_APP_ID
        }
        val effSecret = if (useCustom && danmakuSourceSettings.customDandanAppSecret.isNotBlank()) {
            danmakuSourceSettings.customDandanAppSecret
        } else {
            BuildConfig.DANDANPLAY_APP_SECRET
        }
        val effBase = if (useCustom && danmakuSourceSettings.customDandanBaseUrl.isNotBlank()) {
            danmakuSourceSettings.customDandanBaseUrl
        } else {
            "https://api.dandanplay.net"
        }
        DandanplayClient(
            appId = effAppId,
            appSecret = effSecret,
            baseUrl = effBase,
        )
    }
    val skipStore = remember(context) { SkipConfigStore(context) }
    val nasServiceStore = remember(context) { com.anibox.mobile.ui.profile.NasServiceStore(context) }
    val danmakuStore = remember(context) { DanmakuConfigStore(context) }
    val trackMemoryStore = remember(context) { TrackPreferenceMemoryStore(context) }
    val playerPrefStore = remember(context) { com.anibox.mobile.ui.profile.PlayerPrefStore(context) }
    var playerPref by remember(context) { mutableStateOf(playerPrefStore.load()) }
    var preLongPressSpeed by remember { mutableStateOf<Double?>(null) }
    var screenshotToast by remember { mutableStateOf<PlayerScreenshotResult?>(null) }
    var danmakuViewRef by remember { mutableStateOf<DanmakuView?>(null) }

    val onlineEpisodesMapped = remember(onlinePlayContext) {
        onlinePlayContext?.episodes?.mapIndexed { idx, ep ->
            FnEpisode(
                guid = "online:$idx",
                title = ep.name,
                seasonNumber = 1,
                episodeNumber = idx + 1,
            )
        }.orEmpty()
    }
    var activeDirectRequest by remember(directRequest) { mutableStateOf(directRequest) }
    var activeOnlineIndex by remember(onlinePlayContext) {
        mutableIntStateOf(onlinePlayContext?.currentIndex ?: -1)
    }

    var currentGuid by remember(initialGuid, onlinePlayContext) {
        mutableStateOf(
            if (onlinePlayContext != null) "online:${onlinePlayContext.currentIndex}" else initialGuid,
        )
    }
    var episodes by remember(initialEpisodes, onlineEpisodesMapped) {
        mutableStateOf(
            if (onlineEpisodesMapped.isNotEmpty()) onlineEpisodesMapped else initialEpisodes,
        )
    }
    var seriesTitle by remember { mutableStateOf("") }
    var activeSeasonNum by remember { mutableIntStateOf(1) }
    var activeEpisodeNum by remember { mutableIntStateOf(1) }
    var episodeTag by remember { mutableStateOf("") }
    var episodeTitle by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }
    val connectionManager = LocalFnConnectionManager.current
    var loadErrorText by remember { mutableStateOf<String?>(null) }
    var loadErrorIsNetwork by remember { mutableStateOf(false) }
    var showRouteConfig by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }
    var activePlayInfo by remember { mutableStateOf<FnPlayInfo?>(null) }

    var skipConfig by remember { mutableStateOf(SkipConfig()) }
    var introSkippedForGuid by remember { mutableStateOf<String?>(null) }
    var outroSkippedForGuid by remember { mutableStateOf<String?>(null) }
    var skipToast by remember { mutableStateOf<String?>(null) }

    var controlsVisible by remember { mutableStateOf(true) }
    var activeSheet by remember { mutableStateOf<PlayerPanelSheet?>(null) }
    var screenLocked by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var sleepPreset by remember { mutableStateOf(SleepTimerPreset.OFF) }
    var sleepEndElapsedMs by remember { mutableStateOf(0L) }
    var sleepRemainingMs by remember { mutableStateOf(0L) }
    var isFavorite by remember { mutableStateOf(false) }
    var favoriteTargetGuid by remember { mutableStateOf<String?>(null) }
    var togglingFavorite by remember { mutableStateOf(false) }

    var danmakuItems by remember { mutableStateOf<List<DanmakuItem>>(emptyList()) }
    var danmakuConfig by remember(context) { mutableStateOf(danmakuStore.load()) }
    var danmakuStatus by remember { mutableStateOf("正在匹配弹幕...") }
    var danmakuMatchTitle by remember { mutableStateOf("") }
    var danmakuReloadTick by remember { mutableIntStateOf(0) }
    var hudMediaStats by remember { mutableStateOf<MpvMediaStats?>(null) }
    var hudOverlayVisible by remember { mutableStateOf(false) }

    var nasSubtitles by remember { mutableStateOf<List<FnTrackItem>>(emptyList()) }
    var activeNasSubGuid by remember { mutableStateOf<String?>(null) }
    var loadingNasSubGuid by remember { mutableStateOf<String?>(null) }

    val localSubPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            LocalSubtitleFileHelper.importFromUri(context, uri)
                .onSuccess { imported ->
                    activeNasSubGuid = null
                    controller.addAssSubtitle(imported.filePath, select = true, title = imported.displayName)
                    skipToast = "已加载本地字幕：${imported.displayName}"
                    activeSheet = null
                }
                .onFailure { err ->
                    val msg = err.message ?: "加载本地字幕失败"
                    AppErrorReporter.reportThrowable("字幕", msg, err)
                    skipToast = msg
                }
        }
    }
    var nasSubtitlesLoadedForKey by remember { mutableStateOf<String?>(null) }
    var audioRestoredForKey by remember { mutableStateOf<String?>(null) }
    var subtitleAppliedForKey by remember { mutableStateOf<String?>(null) }
    var userTouchedAudioForKey by remember { mutableStateOf<String?>(null) }
    var userTouchedSubtitleForKey by remember { mutableStateOf<String?>(null) }
    var mediaVersions by remember { mutableStateOf<List<FnMediaVersion>>(emptyList()) }
    var activeMediaGuid by remember { mutableStateOf<String?>(preferredMediaGuid) }
    var qualityBundle by remember { mutableStateOf(FnQualityBundle()) }
    var activeQualityId by remember { mutableStateOf("original") }
    var activeTranscodePlayLink by remember { mutableStateOf<String?>(null) }
    var switchingQuality by remember { mutableStateOf(false) }
    var preferredVersionHint by remember { mutableStateOf<PreferredVersionHint?>(null) }
    var autoAdvancedForGuid by remember { mutableStateOf<String?>(null) }
    var loadedMediaKey by remember { mutableStateOf<String?>(null) }
    var manualShaderTouched by remember { mutableStateOf(false) }
    var isExiting by remember { mutableStateOf(false) }
    // null = 跟随视频宽高比自动（竖屏视频竖屏播、横屏视频横屏播），true = 手动竖屏，false = 手动横屏
    var orientationOverride by remember { mutableStateOf<Boolean?>(null) }
    var videoBoundsRect by remember { mutableStateOf<Rect?>(null) }
    val isTabletDevice = remember(activity) {
        (activity?.resources?.configuration?.smallestScreenWidthDp ?: 0) >= 600
    }

    val handleExit: () -> Unit = {
        if (!isExiting) {
            isExiting = true
            // 1. 停止解码器前先快照最新播放进度并立即写入进程总线 + 异步上报飞牛，
            //    避免 stopIfGeneration 先把 positionSec 清零导致退出进度丢失。
            val exitInfo = activePlayInfo
            val exitState = controller.state.value
            val exitPos = exitState.positionSec
            val exitDur = exitState.durationSec
            if (exitInfo != null && !exitInfo.isLive && exitPos > 1.0 && exitDur > 1.0) {
                MediaActionStateBus.recordProgress(exitInfo.itemGuid, exitPos, exitDur)
                if (session != null && repository != null) {
                    CoroutineScope(Dispatchers.IO).launch {
                        repository.reportPlayProgress(session, exitInfo, exitPos, exitDur)
                            .onSuccess { onProgressReported() }
                    }
                }
            }
            val exitOnlineCtx = onlinePlayContext
            if (exitOnlineCtx != null && exitOnlineCtx.directStreamMode && activeOnlineIndex >= 0) {
                exitOnlineCtx.onProgressUpdate?.invoke(activeOnlineIndex, exitPos, exitDur)
            }
            // 2. 暂停并捕获当前会话代数，异步释放解码器（若期间已起播新视频则不误杀）
            val exitGen = controller.currentGeneration()
            controller.pause()
            val quitLink = activeTranscodePlayLink
            activeTranscodePlayLink = null
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { controller.stopIfGeneration(exitGen) }
                if (!quitLink.isNullOrBlank() && session != null && repository != null) {
                    repository.quitTranscodeSession(session, quitLink)
                }
            }
            // 2. 在黑幕遮挡下提前切回竖屏与系统栏，避免底层详情页在横屏下闪跳
            val win = activity?.window
            if (activity != null && win != null) {
                win.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val lp = win.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                win.attributes = lp
                WindowCompat.getInsetsController(win, win.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
                val isTablet = activity.resources.configuration.smallestScreenWidthDp >= 600
                activity.requestedOrientation = if (isTablet) {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }
            // 3. 短暂等待方向切换首帧稳定后再淡出播放器，露出底层保活页面
            scope.launch {
                delay(65L)
                onBack()
            }
        }
    }

    BackHandler {
        when {
            activeSheet != null -> activeSheet = null
            screenLocked -> {
                controlsVisible = true
                interactionTick++
            }
            else -> handleExit()
        }
    }

    // 进入时开启常亮与沉浸式系统栏隐藏；从 PiP 恢复全屏时自动重新隐藏系统栏
    LaunchedEffect(activity, isInPipMode) {
        val win = activity?.window
        if (activity != null && win != null && !isExiting && !isInPipMode) {
            win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val insetsController = WindowCompat.getInsetsController(win, win.decorView)
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    // 切集/换片时恢复自动方向匹配
    LaunchedEffect(currentGuid, activeDirectRequest) {
        orientationOverride = null
    }

    // 竖屏视频优化：根据视频真实显示宽高自动决定竖屏或横屏播放，同时支持用户手动切换
    LaunchedEffect(activity, state.videoWidth, state.videoHeight, orientationOverride, isInPipMode, isExiting) {
        if (activity == null || isTabletDevice || isExiting || isInPipMode) return@LaunchedEffect
        val targetOrientation = when (orientationOverride) {
            true -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            false -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            null -> {
                if (state.videoWidth <= 0 || state.videoHeight <= 0) {
                    null
                } else if (state.isPortraitVideo) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            }
        }
        if (targetOrientation != null && activity.requestedOrientation != targetOrientation) {
            activity.requestedOrientation = targetOrientation
        }
    }

    // 实时同步画中画参数（动态宽高比、播放/暂停动作按钮、Android 12+ 自动进入小窗与无缝缩放区域）
    LaunchedEffect(activity, isAppStarted, state.videoWidth, state.videoHeight, state.isPlaying, isExiting, isInPipMode, playerPref.backgroundAudioEnabled, videoBoundsRect) {
        if (isExiting) {
            PlayerPipHelper.disableAutoEnter(activity)
        } else if (isAppStarted || isInPipMode) {
            PlayerPipHelper.updateParamsSafely(
                activity = activity,
                videoWidth = state.videoWidth,
                videoHeight = state.videoHeight,
                isPlaying = state.isPlaying,
                autoEnter = state.isPlaying && !playerPref.backgroundAudioEnabled,
                sourceRectHint = videoBoundsRect,
            )
        }
    }

    LaunchedEffect(screenshotToast) {
        if (screenshotToast != null) {
            delay(3600L)
            screenshotToast = null
        }
    }

    // 同步当前播放标题给后台纯音频通知栏，且开启后台纯音频时关闭自动进入 PiP 避免冲突
    LaunchedEffect(seriesTitle, episodeTag, episodeTitle, playerPref.backgroundAudioEnabled) {
        controller.setBackgroundAudioEnabled(playerPref.backgroundAudioEnabled)
        val label = listOf(seriesTitle, episodeTag, episodeTitle)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("  ")
        BackgroundAudioService.currentTitleProvider = { label.ifBlank { "AniBox 后台播放中" } }
        if (playerPref.backgroundAudioEnabled) {
            PlayerPipHelper.disableAutoEnter(activity)
        }
    }

    // 控制栏弹出时自动抬升字幕避让，收起时平滑回落底部
    LaunchedEffect(controlsVisible, screenLocked, isInPipMode, activeSheet, state.isReady) {
        if (!state.isReady) return@LaunchedEffect
        val bottomBarVisible = !isInPipMode && controlsVisible && !screenLocked && activeSheet == null
        controller.setSubtitlePos(if (bottomBarVisible) 82 else 100)
    }

    // 睡眠定时倒计时：到点自动暂停并退出播放页
    LaunchedEffect(sleepPreset, sleepEndElapsedMs, isExiting) {
        if (isExiting || sleepPreset == SleepTimerPreset.OFF || sleepPreset == SleepTimerPreset.END_OF_EPISODE) {
            sleepRemainingMs = 0L
            return@LaunchedEffect
        }
        while (!isExiting && sleepEndElapsedMs > 0L) {
            val left = sleepEndElapsedMs - SystemClock.elapsedRealtime()
            if (left <= 0L) {
                sleepRemainingMs = 0L
                sleepPreset = SleepTimerPreset.OFF
                sleepEndElapsedMs = 0L
                controller.pause()
                handleExit()
                break
            }
            sleepRemainingMs = left
            delay(1000L)
        }
    }

    // 查询当前飞牛影视片源的收藏状态（供顶部一键收藏按钮展示与切换）
    LaunchedEffect(currentGuid, session?.token, activeDirectRequest?.url) {
        val guid = currentGuid
        if (guid.isNullOrBlank() || session == null || repository == null || activeDirectRequest != null) {
            favoriteTargetGuid = null
            isFavorite = false
            return@LaunchedEffect
        }
        runCatching { repository.fetchItemDetail(session, guid) }.getOrNull()?.let { item ->
            val target = item.parentGuid.takeIf { it.isNotBlank() && item.episodeNumber > 0 } ?: item.guid
            favoriteTargetGuid = target
            if (target == item.guid) {
                isFavorite = item.isFavorite
            } else {
                val parent = runCatching { repository.fetchItemDetail(session, target) }.getOrNull()
                isFavorite = parent?.isFavorite ?: item.isFavorite
            }
        }
    }

    // 进入画中画时立即收起所有控制栏、弹窗与 HUD；退出画中画返回全屏时强制同步最新 Surface 尺寸并重算画面比例
    var surfaceViewRef by remember { mutableStateOf<SurfaceView?>(null) }
    var wasInPipMode by remember { mutableStateOf(false) }
    LaunchedEffect(isInPipMode) {
        if (isInPipMode) {
            wasInPipMode = true
            controlsVisible = false
            activeSheet = null
            hudOverlayVisible = false
        } else if (wasInPipMode) {
            wasInPipMode = false
            // 覆盖系统 PiP 退出缩放动画前后两个时间点，确保 SurfaceView 最终全屏尺寸同步给 libmpv
            delay(80L)
            surfaceViewRef?.let { sv ->
                controller.reapplyViewportAfterResize(sv.width, sv.height)
            } ?: controller.reapplyViewportAfterResize()
            delay(220L)
            surfaceViewRef?.let { sv ->
                controller.reapplyViewportAfterResize(sv.width, sv.height)
            } ?: controller.reapplyViewportAfterResize()
        }
    }

    DisposableEffect(activity) {
        com.anibox.mobile.ui.profile.PlayerCrashGuard.markPlaybackEntered(
            context = context,
            shader = playerPref.defaultShader,
            hwdecMode = playerPref.hwdecMode,
            title = directRequest?.title ?: initialGuid.orEmpty(),
        )
        onDispose {
            com.anibox.mobile.ui.profile.PlayerCrashGuard.markPlaybackExitedCleanly(context)
            BackgroundAudioService.stop(context)
            BackgroundAudioService.currentTitleProvider = null
            PlayerPipHelper.disableAutoEnter(activity)
            if (!isExiting) {
                val exitGen = controller.currentGeneration()
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching { controller.stopIfGeneration(exitGen) }
                }
                val win = activity?.window
                if (activity != null && win != null) {
                    win.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    val lp = win.attributes
                    lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    win.attributes = lp
                    WindowCompat.getInsetsController(win, win.decorView)
                        .show(WindowInsetsCompat.Type.systemBars())
                    val isTablet = activity.resources.configuration.smallestScreenWidthDp >= 600
                    activity.requestedOrientation = if (isTablet) {
                        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                }
            }
        }
    }

    // 控件无操作 4 秒自动隐藏（打开抽屉或暂停时保持可见）
    LaunchedEffect(controlsVisible, interactionTick, activeSheet, state.isPlaying) {
        if (controlsVisible && activeSheet == null && state.isPlaying) {
            delay(4000L)
            controlsVisible = false
        }
    }

    // 起播后轮询读取真实视频/音频格式统计，并触发左右上角 HUD 展示 7 秒后优雅淡出
    LaunchedEffect(state.isPlaying, currentGuid, directRequest, state.shaderPreset, state.hwdecCurrent, state.isDolbyVision, danmakuItems.size, danmakuStatus) {
        if (!state.isPlaying) return@LaunchedEffect
        hudOverlayVisible = true
        repeat(6) {
            val s = controller.readMediaStats()
            hudMediaStats = s
            if (s.width > 0 && s.audioCodec.isNotBlank()) return@repeat
            delay(500L)
        }
        delay(6500L)
        hudOverlayVisible = false
    }

    fun switchOnlineEpisode(targetIndex: Int) {
        val ctx = onlinePlayContext ?: return
        val targetEp = ctx.episodes.getOrNull(targetIndex) ?: return
        if (ctx.directStreamMode && activeOnlineIndex >= 0 && activeOnlineIndex != targetIndex) {
            val prevSt = controller.state.value
            ctx.onProgressUpdate?.invoke(activeOnlineIndex, prevSt.positionSec, prevSt.durationSec)
        }
        activeOnlineIndex = targetIndex
        seriesTitle = ctx.workTitle
        activeEpisodeNum = targetIndex + 1
        episodeTag = targetEp.name
        episodeTitle = ctx.workTitle
        loadErrorText = null
        loadedMediaKey = null
        controller.prepareForSwitch()
        if (ctx.directStreamMode) {
            statusText = null
            currentGuid = "online:$targetIndex"
            activeDirectRequest = PlaybackRequest(
                url = targetEp.url,
                title = "${ctx.workTitle} ${targetEp.name}",
                initialShader = ShaderPreset.OFF,
                preferDirectEngine = ctx.preferDirectEngine,
            )
            ctx.onEpisodeSwitched?.invoke(targetIndex)
            ctx.onPrewarmNext?.invoke(targetIndex + 1)
            return
        }
        statusText = "正在解析 ${targetEp.name}..."
        OnlineSourceSessionCache.updateLastPlayed(ctx.workTitle, targetEp.url)
        scope.launch {
            MobileTvboxEngine.get(context).resolvePlayUrl(ctx.source, targetEp.url).fold(
                onSuccess = { play ->
                    statusText = null
                    currentGuid = "online:$targetIndex"
                    activeDirectRequest = PlaybackRequest(
                        url = play.url,
                        title = "${ctx.workTitle} ${targetEp.name}",
                        userAgent = play.userAgent.takeIf { it.isNotBlank() },
                        referer = play.referer.takeIf { it.isNotBlank() },
                    )
                },
                onFailure = { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    statusText = null
                    loadErrorText = err.message ?: "解析 ${targetEp.name} 失败"
                },
            )
        }
    }

    // 自动解析飞牛直链开播 + 提取「第几季第几集 - 集标题」（不显示剧名），支持多版本偏好延续与从头重播
    LaunchedEffect(currentGuid, session?.token, activeDirectRequest, retryTick, fromStart, preferredMediaGuid) {
        loadErrorText = null
        autoAdvancedForGuid = null
        loadedMediaKey = null
        nasSubtitlesLoadedForKey = null
        audioRestoredForKey = null
        subtitleAppliedForKey = null
        userTouchedAudioForKey = null
        userTouchedSubtitleForKey = null
        controller.prepareForSwitch()
        manualShaderTouched = false
        val targetInitialShader = defaultShader
        controller.applyShader(targetInitialShader)
        val req = activeDirectRequest
        if (req != null) {
            val ctx = onlinePlayContext
            if (ctx != null) {
                val ep = ctx.episodes.getOrNull(activeOnlineIndex)
                seriesTitle = ctx.workTitle
                activeEpisodeNum = (activeOnlineIndex + 1).coerceAtLeast(1)
                episodeTag = ep?.name.orEmpty()
                episodeTitle = ctx.workTitle
                if (ctx.directStreamMode) {
                    ctx.onPrewarmNext?.invoke(activeOnlineIndex + 1)
                } else {
                    ep?.let { OnlineSourceSessionCache.updateLastPlayed(ctx.workTitle, it.url) }
                }
            } else {
                episodeTag = ""
                episodeTitle = req.title.ifBlank { "在线播放" }
            }
            statusText = null
            val directShader = if (req.initialShader != ShaderPreset.OFF) req.initialShader else targetInitialShader
            val key = currentGuid ?: req.url
            loadedMediaKey = key
            nasSubtitlesLoadedForKey = key
            controller.load(
                req.copy(initialShader = directShader)
            )
            return@LaunchedEffect
        }
        val guid = currentGuid
        if (guid.isNullOrBlank() || session == null || repository == null) {
            episodeTag = "示例视频"
            episodeTitle = ""
            statusText = null
            loadedMediaKey = DEFAULT_SAMPLE_URL
            nasSubtitlesLoadedForKey = DEFAULT_SAMPLE_URL
            controller.load(
                PlaybackRequest(
                    url = DEFAULT_SAMPLE_URL,
                    title = "示例视频",
                    initialShader = state.shaderPreset,
                )
            )
            return@LaunchedEffect
        }

        // 先从传入的 episodes 解析「第几季第几集 + 集标题」或个人文件夹视频序号
        val matchedEp = episodes.firstOrNull { it.guid == guid }
        if (matchedEp != null) {
            activeSeasonNum = matchedEp.seasonNumber.coerceAtLeast(1)
            activeEpisodeNum = matchedEp.episodeNumber.coerceAtLeast(1)
            if (matchedEp.seasonNumber == 0) {
                episodeTag = if (episodes.size > 1) "${matchedEp.episodeNumber}/${episodes.size}" else ""
                episodeTitle = matchedEp.title.trim()
            } else {
                episodeTag = "第${activeSeasonNum}季 第${activeEpisodeNum}集"
                episodeTitle = cleanEpisodeTitle(matchedEp.title, matchedEp.episodeNumber)
            }
        } else {
            // 若从首页直接续播或个人视频直接进入，补查元数据 + 自动拉取同季选集或整个文件夹视频列表
            runCatching { repository.fetchItemDetail(session, guid) }.getOrNull()?.let { item ->
                if (item.title.isNotBlank()) seriesTitle = item.title
                if (item.episodeNumber > 0) {
                    activeSeasonNum = item.seasonNumber.coerceAtLeast(1)
                    activeEpisodeNum = item.episodeNumber
                    episodeTag = "第${activeSeasonNum}季 第${activeEpisodeNum}集"
                } else {
                    episodeTag = ""
                }
                episodeTitle = cleanEpisodeTitle(item.episodeTitle.ifBlank { item.title }, item.episodeNumber)
                if (episodes.isEmpty() && item.parentGuid.isNotBlank()) {
                    if (item.type == "Video") {
                        // 个人类型视频：直接加载当前整个文件夹里的全部视频作为播放队列
                        val folderVideos = runCatching { repository.fetchFolderVideos(session, item.parentGuid) }
                            .getOrDefault(emptyList())
                        if (folderVideos.isNotEmpty()) {
                            episodes = folderVideos
                            val idx = folderVideos.indexOfFirst { it.guid == guid }
                            if (idx >= 0) {
                                activeEpisodeNum = idx + 1
                                episodeTag = if (folderVideos.size > 1) "${idx + 1}/${folderVideos.size}" else ""
                                episodeTitle = folderVideos[idx].title.trim().ifBlank { episodeTitle }
                            }
                        }
                    } else if (item.type != "LiveChannel") {
                        val siblingEps = runCatching { repository.fetchEpisodes(session, item.parentGuid) }
                            .getOrDefault(emptyList())
                        if (siblingEps.isNotEmpty()) {
                            episodes = siblingEps
                        }
                    }
                }
            }
        }

        // 重置本集外挂字幕与转码状态
        nasSubtitles = emptyList()
        activeNasSubGuid = null
        loadingNasSubGuid = null
        mediaVersions = emptyList()
        qualityBundle = FnQualityBundle()
        activeQualityId = "original"
        val prevTranscodeLink = activeTranscodePlayLink
        activeTranscodePlayLink = null
        if (!prevTranscodeLink.isNullOrBlank()) {
            launch { repository.quitTranscodeSession(session, prevTranscodeLink) }
        }

        statusText = "正在连接飞牛视频流..."
        // 多版本视频连播适配：
        // - 首集使用详情页选中的 preferredMediaGuid，并拉取 streamInfo 记住该版本的特征；
        // - 切集/自动连播下一集时，若存在版本偏好，先查下一集的可选版本并自动匹配同版本 mediaGuid。
        var prefetchedStream: com.anibox.core.model.FnStreamInfo? = null
        val useMediaGuid: String? = when {
            guid == initialGuid -> preferredMediaGuid
            preferredVersionHint != null -> {
                prefetchedStream = runCatching { repository.fetchStreamInfo(session, guid) }.getOrNull()
                val versions = prefetchedStream?.mediaVersions.orEmpty()
                matchPreferredMediaGuid(versions, preferredVersionHint!!)
            }
            else -> null
        }
        val playResult = repository.fetchPlayInfo(session, guid, preferredMediaGuid = useMediaGuid)
        playResult
            .onSuccess { info ->
                activePlayInfo = info
                if (seriesTitle.isBlank() && info.title.isNotBlank()) {
                    seriesTitle = cleanSeriesQuery(info.title)
                }
                if (episodeTag.isBlank() && episodeTitle.isBlank()) {
                    episodeTitle = info.title
                }
                statusText = null
                loadErrorText = null
                loadErrorIsNetwork = false
                val forceZero = fromStart && guid == initialGuid
                if (forceZero && !info.isLive) {
                    launch {
                        repository.resetPlayRecord(session, info.itemGuid, info.mediaGuid)
                    }
                }
                val startSec = if (info.isLive || forceZero) 0.0 else info.resumeSec
                Log.d("AniBoxPlay", "play/info ok guid=${info.itemGuid} media=${info.mediaGuid} live=${info.isLive} resume=${info.resumeSec} startSec=$startSec fromStart=$forceZero")
                val customUa = info.headers.entries
                    .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                    ?.value
                val customReferer = info.headers.entries
                    .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                    ?.value
                val filteredHeaders = info.headers.filterKeys {
                    !it.equals("User-Agent", ignoreCase = true) && !it.equals("Referer", ignoreCase = true)
                }
                val activeVerHdr = prefetchedStream?.mediaVersions
                    ?.firstOrNull { it.mediaGuid == info.mediaGuid || it.mediaGuid == useMediaGuid }
                    ?.hdr
                    ?.takeIf { it.isNotBlank() }
                    ?: prefetchedStream?.videoTracks?.firstOrNull()?.detail?.takeIf { it.isNotBlank() }
                    ?: prefetchedStream?.bitDepth?.takeIf { it.contains("10") || it.contains("12") }
                loadedMediaKey = guid
                controller.load(
                    PlaybackRequest(
                        url = info.streamUrl,
                        title = listOf(episodeTag, episodeTitle).filter { it.isNotBlank() }.joinToString(" "),
                        startPositionSec = startSec,
                        headers = filteredHeaders,
                        userAgent = customUa,
                        referer = customReferer,
                        initialShader = targetInitialShader,
                        hdrHint = activeVerHdr,
                    )
                )
            }
            .onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                statusText = null
                val isNetErr = FnApiClient.isNetworkError(err)
                loadErrorIsNetwork = isNetErr
                loadErrorText = if (isNetErr) {
                    val label = session.activeRouteLabel
                    val baseMsg = FnApiClient.friendlyNetworkMessage(err)
                    if (label.isNotBlank()) "无法连接${label}服务器：$baseMsg" else baseMsg
                } else {
                    err.message ?: "视频流加载失败"
                }
                connectionManager?.reportFailure(session, err)
                Log.w("AniBoxPlay", "play/info failed: ${err.message}")
            }

        // 后台拉取飞牛真实 NAS 字幕轨道列表、多版本清单与码率档位（直播无外挂字幕与转码档位）
        val loadedInfo = playResult.getOrNull()
        if (loadedInfo != null && !loadedInfo.isLive) {
            activeMediaGuid = loadedInfo.mediaGuid.ifBlank { useMediaGuid }
            val stream = prefetchedStream ?: runCatching { repository.fetchStreamInfo(session, guid) }.getOrNull()
            if (stream != null) {
                nasSubtitles = stream.subtitleTracks.filter { it.guid.isNotBlank() }
                mediaVersions = stream.mediaVersions
                if (guid == initialGuid && !preferredMediaGuid.isNullOrBlank() && stream.mediaVersions.size > 1) {
                    val idx = stream.mediaVersions.indexOfFirst { it.mediaGuid == preferredMediaGuid }
                    if (idx >= 0) {
                        val ver = stream.mediaVersions[idx]
                        preferredVersionHint = PreferredVersionHint(
                            resolution = ver.resolution,
                            hdr = ver.hdr,
                            codec = ver.codec,
                            isStrm = ver.isStrm,
                            index = idx,
                        )
                    }
                }
            }
            nasSubtitlesLoadedForKey = guid
            val effMediaGuid = activeMediaGuid.orEmpty()
            if (effMediaGuid.isNotBlank()) {
                launch {
                    qualityBundle = runCatching {
                        repository.fetchQualityOptions(
                            session = session,
                            mediaGuid = effMediaGuid,
                            sourceBitrateBps = stream?.bitrateBps ?: 0L,
                        )
                    }.getOrDefault(FnQualityBundle(mediaGuid = effMediaGuid))
                }
            }
            // 默认超分为关闭且开启「动漫自动开启超分」时：检测当前条目是否属于动漫，命中后自动开启超分
            if (targetInitialShader == ShaderPreset.OFF && autoAnimeShaderEnabled && !manualShaderTouched) {
                val filePathHint = stream?.filePath.orEmpty()
                launch {
                    val isAnime = runCatching {
                        repository.detectIsAnimeItem(
                            session = session,
                            itemGuid = guid,
                            filePathHint = filePathHint,
                        )
                    }.getOrDefault(false)
                    if (isAnime && !manualShaderTouched && currentGuid == guid) {
                        controller.applyShader(ShaderPreset.A4K_FAST_A)
                        skipToast = "检测到动漫，已自动开启超分"
                    }
                }
            }
        }
    }

    fun resolveTrackItemKey(): String =
        loadedMediaKey ?: currentGuid ?: activeDirectRequest?.url.orEmpty()

    fun resolveTrackSeriesKey(): String =
        cleanSeriesQuery(seriesTitle.ifBlank { activePlayInfo?.title.orEmpty() })

    suspend fun loadAndAttachNasSubtitle(
        sub: FnTrackItem,
        expectedMediaKey: String,
        fromUser: Boolean,
    ): Boolean {
        val activeSession = session ?: return false
        val activeRepo = repository ?: return false
        loadingNasSubGuid = sub.guid
        return try {
            val ext = sub.codec.lowercase().takeIf { it in listOf("ass", "ssa", "srt", "vtt") } ?: "sub"
            val outFile = File(context.cacheDir, "subs/${sub.guid}.$ext")
            val fileResult = if (outFile.exists() && outFile.length() > 0L) {
                Result.success(outFile)
            } else {
                activeRepo.downloadSubtitle(activeSession, sub.guid, outFile)
            }
            var attached = false
            fileResult
                .onSuccess { file ->
                    if (loadedMediaKey == expectedMediaKey && (fromUser || userTouchedSubtitleForKey != expectedMediaKey)) {
                        controller.addAssSubtitle(
                            path = file.absolutePath,
                            select = true,
                            title = sub.title.ifBlank { sub.language.ifBlank { "外挂字幕" } },
                        )
                        activeNasSubGuid = sub.guid
                        attached = true
                        if (fromUser) {
                            val idx = nasSubtitles.indexOfFirst { it.guid == sub.guid }
                            trackMemoryStore.saveSubtitle(
                                itemKey = expectedMediaKey,
                                seriesKey = resolveTrackSeriesKey(),
                                subtitle = SavedSubtitlePref(
                                    kind = SavedSubtitleKind.NAS,
                                    guid = sub.guid,
                                    title = sub.title,
                                    lang = sub.language,
                                    codec = sub.codec,
                                    index = idx,
                                    isExternal = sub.isExternal,
                                ),
                            )
                        }
                    }
                }
                .onFailure { err ->
                    Log.w("AniBoxPlay", "NAS subtitle dl failed: ${err.message}")
                }
            attached
        } finally {
            if (loadingNasSubGuid == sub.guid) {
                loadingNasSubGuid = null
            }
        }
    }

    // 音轨记忆自动恢复：文件就绪拿到音轨列表后，按单集/同系列记忆自动切回上次音轨
    LaunchedEffect(loadedMediaKey, state.audioTracks, state.isLoading, seriesTitle) {
        val key = loadedMediaKey ?: return@LaunchedEffect
        if (state.isLoading || state.audioTracks.isEmpty()) return@LaunchedEffect
        if (audioRestoredForKey == key || userTouchedAudioForKey == key) return@LaunchedEffect
        audioRestoredForKey = key
        val savedAudio = trackMemoryStore.load(key, resolveTrackSeriesKey())?.audio ?: return@LaunchedEffect
        val matched = TrackPreferenceMemoryStore.matchSavedAudioTrack(state.audioTracks, savedAudio) ?: return@LaunchedEffect
        if (matched.id != state.currentAid) {
            controller.selectAudioTrack(matched.id)
        }
    }

    // 字幕记忆自动恢复 + 外挂字幕（jpsc / jptc 等）默认自动加载
    LaunchedEffect(
        loadedMediaKey,
        nasSubtitlesLoadedForKey,
        state.isLoading,
        state.subtitleTracks,
        nasSubtitles,
        activeMediaGuid,
        seriesTitle,
    ) {
        val key = loadedMediaKey ?: return@LaunchedEffect
        if (state.isLoading || nasSubtitlesLoadedForKey != key) return@LaunchedEffect
        if (subtitleAppliedForKey == key || userTouchedSubtitleForKey == key) return@LaunchedEffect
        subtitleAppliedForKey = key

        val savedSub = trackMemoryStore.load(key, resolveTrackSeriesKey())?.subtitle
        if (savedSub != null) {
            when (savedSub.kind) {
                SavedSubtitleKind.OFF -> {
                    activeNasSubGuid = null
                    controller.selectSubtitleTrack(null)
                    return@LaunchedEffect
                }
                SavedSubtitleKind.NAS -> {
                    val subHints = buildList {
                        if (seriesTitle.isNotBlank()) add(seriesTitle)
                        val activeVer = mediaVersions.firstOrNull { it.mediaGuid == activeMediaGuid }
                        if (activeVer != null) {
                            addAll(com.anibox.core.model.NasSubtitleMatcher.hintsFromPath(activeVer.filePath, activeVer.fileName))
                        }
                    }.distinct()
                    val matchedNas = TrackPreferenceMemoryStore.matchSavedNasSubtitle(
                        nasSubtitles = nasSubtitles,
                        saved = savedSub,
                        activeMediaGuid = activeMediaGuid,
                        mediaHints = subHints,
                    )
                    if (matchedNas != null && loadAndAttachNasSubtitle(matchedNas, key, fromUser = false)) {
                        return@LaunchedEffect
                    }
                }
                SavedSubtitleKind.MPV -> {
                    val matchedMpv = TrackPreferenceMemoryStore.matchSavedMpvSubtitle(
                        tracks = state.subtitleTracks,
                        saved = savedSub,
                    )
                    if (matchedMpv != null) {
                        activeNasSubGuid = null
                        if (matchedMpv.id != state.currentSid) {
                            controller.selectSubtitleTrack(matchedMpv.id)
                        }
                        return@LaunchedEffect
                    }
                }
            }
        }

        // 无记忆或记忆轨道未命中：优先自动加载当前版本的 NAS 外挂字幕（如 jpsc / jptc / chs 等）
        val autoSubHints = buildList {
            if (seriesTitle.isNotBlank()) add(seriesTitle)
            val activeVer = mediaVersions.firstOrNull { it.mediaGuid == activeMediaGuid }
            if (activeVer != null) {
                addAll(com.anibox.core.model.NasSubtitleMatcher.hintsFromPath(activeVer.filePath, activeVer.fileName))
            }
        }.distinct()
        val autoExternal = TrackPreferenceMemoryStore.pickBestAutoExternalSubtitle(
            nasSubtitles = nasSubtitles,
            activeMediaGuid = activeMediaGuid,
            mediaHints = autoSubHints,
        )
        if (autoExternal != null && loadAndAttachNasSubtitle(autoExternal, key, fromUser = false)) {
            return@LaunchedEffect
        }

        // 无外挂字幕且 mpv 默认未开启任何字幕时，自动启用最佳中文内嵌字幕轨
        if (state.currentSid <= 0 && activeNasSubGuid == null) {
            val autoEmbedded = TrackPreferenceMemoryStore.pickBestAutoEmbeddedSubtitle(state.subtitleTracks)
            if (autoEmbedded != null) {
                controller.selectSubtitleTrack(autoEmbedded.id)
            }
        }
    }

    // 自动匹配锁定标记与持久化记忆：用户手动匹配当前集后永久记忆，下次进入自动恢复
    val danmakuMatchMemoryStore = remember(context) { DanmakuMatchMemoryStore(context) }
    var manualMatchedKey by remember { mutableStateOf<String?>(null) }
    val activeDirectDanmakuUrl = remember(onlinePlayContext, activeOnlineIndex) {
        onlinePlayContext?.danmakuDirectUrlAt(activeOnlineIndex)
    }

    // 真实弹幕自动匹配：离线缓存 -> 已记忆匹配 -> 红果短剧原生直链（零误匹配） -> 常规剧名+集号并发拉取
    LaunchedEffect(
        currentGuid,
        activeDirectRequest?.url,
        activeDirectDanmakuUrl,
        seriesTitle,
        activeSeasonNum,
        activeEpisodeNum,
        activePlayInfo?.isLive,
        danmakuReloadTick,
    ) {
        val activeKey = if (onlinePlayContext?.directStreamMode == true) {
            activeDirectDanmakuUrl ?: activeDirectRequest?.url ?: currentGuid.orEmpty()
        } else {
            currentGuid ?: activeDirectRequest?.url.orEmpty()
        }
        if (manualMatchedKey != null && manualMatchedKey == activeKey) {
            return@LaunchedEffect
        }
        if (activePlayInfo?.isLive == true) {
            danmakuItems = emptyList()
            danmakuStatus = ""
            danmakuMatchTitle = ""
            return@LaunchedEffect
        }
        val directUrl = activeDirectRequest?.url.orEmpty()
        if (directUrl.startsWith("file://") || directUrl.startsWith("/")) {
            val offlineDmPath = com.anibox.mobile.offline.OfflineCacheManager.findOfflineDanmakuPath(context, directUrl)
            if (!offlineDmPath.isNullOrBlank()) {
                val localItems = com.anibox.mobile.offline.OfflineCacheManager.loadOfflineDanmaku(offlineDmPath)
                if (localItems.isNotEmpty()) {
                    danmakuItems = localItems
                    danmakuStatus = "离线弹幕 (${localItems.size} 条)"
                    danmakuMatchTitle = activeDirectRequest?.title.orEmpty()
                    return@LaunchedEffect
                }
            }
        }
        val savedMatch = danmakuMatchMemoryStore.load(activeKey)
        if (savedMatch != null && savedMatch.episodeId > 0L) {
            danmakuItems = emptyList()
            danmakuStatus = "正在恢复已记忆弹幕..."
            danmakuMatchTitle = listOf(savedMatch.animeTitle, savedMatch.episodeTitle)
                .filter { it.isNotBlank() }
                .joinToString("  ")
            val targetClient = if (savedMatch.sourceBaseUrl.isNotBlank()) {
                DandanplayClient(
                    appId = "",
                    appSecret = "",
                    baseUrl = savedMatch.sourceBaseUrl,
                    token = savedMatch.sourceToken,
                    sourceName = savedMatch.sourceName,
                )
            } else {
                dandanplayClient
            }
            val restored = runCatching {
                targetClient.fetchCommentsByEpisodeId(
                    episodeId = savedMatch.episodeId,
                    animeTitle = savedMatch.animeTitle,
                    episodeTitle = savedMatch.episodeTitle,
                )
            }.getOrNull()
            if (restored != null && restored.items.isNotEmpty()) {
                manualMatchedKey = activeKey
                danmakuItems = restored.items.toList()
                danmakuStatus = "${restored.statusNote}（已记忆）"
                danmakuMatchTitle = listOf(restored.animeTitle, restored.episodeTitle)
                    .filter { it.isNotBlank() }
                    .joinToString("  ")
                return@LaunchedEffect
            }
        }

        val enabledCustom = buildList {
            nasServiceStore.effectiveDanmakuSource()?.let { nasSrc ->
                add(nasSrc)
            }
            danmakuSourceSettings.customSources
                .filter { it.enabled && it.baseUrl.isNotBlank() }
                .forEach { src ->
                    if (none { it.baseUrl.trimEnd('/') == src.baseUrl.trimEnd('/') }) {
                        add(src)
                    }
                }
        }

        // 红果短剧原生弹幕直拉：将当前集 seriesId + vid 直发至 NAS 内置 danmu_api 的 hongguo 源，绕过剧名搜名与 SOURCE_ORDER 限制
        if (!activeDirectDanmakuUrl.isNullOrBlank()) {
            danmakuItems = emptyList()
            danmakuStatus = "正在拉取红果弹幕..."
            danmakuMatchTitle = ""
            val epLabel = episodeTag.ifBlank { "第 $activeEpisodeNum 集" }
            val displayMatchTitle = listOf(seriesTitle, epLabel).filter { it.isNotBlank() }.joinToString("  ")
            if (enabledCustom.isNotEmpty()) {
                var emptyConfirmed = false
                for (src in enabledCustom) {
                    val res = runCatching {
                        DandanplayClient(
                            appId = "",
                            appSecret = "",
                            baseUrl = src.baseUrl,
                            token = src.token,
                            sourceName = src.name,
                        ).fetchCommentsByUrl(
                            videoUrl = activeDirectDanmakuUrl,
                            animeTitle = seriesTitle,
                            episodeTitle = epLabel,
                        )
                    }.getOrNull()
                    if (manualMatchedKey != null && manualMatchedKey == activeKey) {
                        return@LaunchedEffect
                    }
                    if (res != null && res.items.isNotEmpty()) {
                        danmakuItems = res.items
                        danmakuStatus = "已加载 ${res.items.size} 条弹幕（红果）"
                        danmakuMatchTitle = displayMatchTitle
                        Log.i("AniBoxDanmaku", "direct hongguo url=${activeDirectDanmakuUrl.take(96)} -> total=${res.items.size} via=${src.name}")
                        return@LaunchedEffect
                    }
                    if (res != null && res.statusNote == "该集暂无弹幕") {
                        emptyConfirmed = true
                    }
                }
                if (emptyConfirmed) {
                    danmakuStatus = "该集暂无弹幕"
                    danmakuMatchTitle = displayMatchTitle
                    Log.i("AniBoxDanmaku", "direct hongguo url=${activeDirectDanmakuUrl.take(96)} -> empty")
                    return@LaunchedEffect
                }
            }
        }

        val queryTitle = cleanSeriesQuery(seriesTitle.ifBlank { activePlayInfo?.title.orEmpty() })
        if (queryTitle.isBlank()) return@LaunchedEffect
        danmakuItems = emptyList()
        danmakuStatus = "正在匹配弹幕..."
        danmakuMatchTitle = ""

        val (primaryRes, customResults) = coroutineScope {
            val primaryDeferred = async {
                runCatching {
                    dandanplayClient.fetchDanmakuForEpisode(
                        seriesTitle = queryTitle,
                        episodeNumber = activeEpisodeNum,
                        seasonNumber = activeSeasonNum,
                    )
                }.getOrNull()
            }
            val customDeferreds = enabledCustom.map { src ->
                async {
                    runCatching {
                        DandanplayClient(
                            appId = "",
                            appSecret = "",
                            baseUrl = src.baseUrl,
                            token = src.token,
                            sourceName = src.name,
                        ).fetchDanmakuForEpisode(
                            seriesTitle = queryTitle,
                            episodeNumber = activeEpisodeNum,
                            seasonNumber = activeSeasonNum,
                        )
                    }.getOrNull()
                }
            }
            primaryDeferred.await() to customDeferreds.awaitAll().filterNotNull()
        }

        // 若在自动匹配请求期间用户已手动选定弹幕，放弃本次自动结果，绝不覆写
        if (manualMatchedKey != null && manualMatchedKey == activeKey) {
            return@LaunchedEffect
        }

        val mergedMap = LinkedHashMap<String, DanmakuItem>()
        primaryRes?.items.orEmpty().forEach { item ->
            val key = "${(item.timeSec * 2).toInt()}|${item.text}"
            mergedMap.putIfAbsent(key, item)
        }
        var customCount = 0
        customResults.forEach { cr ->
            cr.items.forEach { item ->
                val key = "${(item.timeSec * 2).toInt()}|${item.text}"
                if (mergedMap.putIfAbsent(key, item) == null) {
                    customCount++
                }
            }
        }
        val mergedList = mergedMap.values.sortedBy { it.timeSec }
        danmakuItems = mergedList
        val primaryCount = primaryRes?.items?.size ?: 0
        danmakuStatus = when {
            mergedList.isNotEmpty() && primaryCount == 0 && customCount > 0 ->
                "已加载 ${mergedList.size} 条弹幕（自建源）"
            mergedList.isNotEmpty() && customCount > 0 ->
                "已加载 ${mergedList.size} 条弹幕（含自建源 +$customCount）"
            mergedList.isNotEmpty() ->
                "已加载 ${mergedList.size} 条弹幕"
            !activeDirectDanmakuUrl.isNullOrBlank() && enabledCustom.isEmpty() ->
                "需开启 NAS 弹幕源"
            else -> {
                val customNote = customResults.firstOrNull { it.statusNote.isNotBlank() }?.statusNote.orEmpty()
                val primaryNote = primaryRes?.statusNote.orEmpty()
                when {
                    customNote.isNotBlank() && (primaryNote.isBlank() || primaryNote == "弹幕凭据未配置") -> customNote
                    primaryNote.isNotBlank() -> primaryNote
                    else -> "未匹配到弹幕"
                }
            }
        }
        val matchSrc = primaryRes?.takeIf { it.animeTitle.isNotBlank() }
            ?: customResults.firstOrNull { it.animeTitle.isNotBlank() }
        danmakuMatchTitle = listOf(matchSrc?.animeTitle.orEmpty(), matchSrc?.episodeTitle.orEmpty())
            .filter { it.isNotBlank() }
            .joinToString("  ")
        Log.i("AniBoxDanmaku", "match query=$queryTitle S${activeSeasonNum}E${activeEpisodeNum} -> total=${mergedList.size} custom=+$customCount")
    }

    // 直链短剧播放中每 5 秒回写当前集播放进度（切后台暂停时自动停机，杜绝 cached 态唤醒写盘）
    val progressReportActive = isAppStarted || isInPipMode || playerPref.backgroundAudioEnabled
    LaunchedEffect(onlinePlayContext, activeOnlineIndex, progressReportActive) {
        val ctx = onlinePlayContext ?: return@LaunchedEffect
        if (!ctx.directStreamMode || ctx.onProgressUpdate == null || !progressReportActive) return@LaunchedEffect
        while (true) {
            delay(5_000L)
            val s = controller.state.value
            if (s.isPlaying && s.positionSec > 1.0 && activeOnlineIndex >= 0) {
                ctx.onProgressUpdate.invoke(activeOnlineIndex, s.positionSec, s.durationSec)
            }
        }
    }

    // 播放中每 10 秒自动回传进度给飞牛（仅活跃播放时触发，后台暂停态完全静默）
    LaunchedEffect(activePlayInfo?.itemGuid, activePlayInfo?.isLive, session?.token, progressReportActive) {
        val info = activePlayInfo ?: return@LaunchedEffect
        if (info.isLive || session == null || repository == null || !progressReportActive) return@LaunchedEffect
        while (true) {
            delay(10_000L)
            val s = controller.state.value
            if (s.isPlaying && s.positionSec > 1.0 && s.durationSec > 1.0) {
                MediaActionStateBus.recordProgress(info.itemGuid, s.positionSec, s.durationSec)
                repository.reportPlayProgress(session, info, s.positionSec, s.durationSec)
                    .onSuccess { onProgressReported() }
            }
        }
    }

    // 切集或退出时立刻回传最终观看进度（直播不回传）
    DisposableEffect(activePlayInfo?.itemGuid) {
        onDispose {
            val info = activePlayInfo
            val s = controller.state.value
            if (info != null && !info.isLive && session != null && repository != null && s.positionSec > 1.0 && s.durationSec > 1.0) {
                MediaActionStateBus.recordProgress(info.itemGuid, s.positionSec, s.durationSec)
                CoroutineScope(Dispatchers.IO).launch {
                    repository.reportPlayProgress(session, info, s.positionSec, s.durationSec)
                        .onSuccess { onProgressReported() }
                }
            }
        }
    }

    val currentIndex = remember(episodes, currentGuid, activePlayInfo?.itemGuid) {
        val byCurrent = episodes.indexOfFirst { it.guid == currentGuid }
        if (byCurrent >= 0) byCurrent else episodes.indexOfFirst { it.guid == activePlayInfo?.itemGuid }
    }
    val nextEpisode = remember(episodes, currentIndex) {
        if (currentIndex >= 0 && currentIndex + 1 < episodes.size) episodes[currentIndex + 1] else null
    }

    // 系统级媒体联动：音频焦点管理 + 耳机/蓝牙断开自动暂停 + MediaSession 蓝牙线控
    val systemHooks = remember(controller) {
        PlayerSystemHooks(
            context = context,
            onPlay = { controller.resume() },
            onPause = { controller.pause() },
            onSeekToSec = { sec -> controller.seekTo(sec) },
            onSkipNext = {
                if (onlinePlayContext != null) {
                    val nextIdx = activeOnlineIndex + 1
                    if (nextIdx in onlinePlayContext.episodes.indices) {
                        switchOnlineEpisode(nextIdx)
                    }
                } else {
                    nextEpisode?.let { currentGuid = it.guid }
                }
            },
            isCurrentlyPlaying = { controller.state.value.isPlaying },
        )
    }
    DisposableEffect(systemHooks) {
        systemHooks.install()
        onDispose { systemHooks.release() }
    }
    LaunchedEffect(isAppStarted, isInPipMode, playerPref.backgroundAudioEnabled) {
        val suspendHooks = !isAppStarted && !isInPipMode && !playerPref.backgroundAudioEnabled
        systemHooks.setBackgroundSuspended(suspendHooks)
        if (suspendHooks) {
            val ctx = onlinePlayContext
            if (ctx != null && ctx.directStreamMode && activeOnlineIndex >= 0) {
                val s = controller.state.value
                if (s.positionSec > 1.0) {
                    ctx.onProgressUpdate?.invoke(activeOnlineIndex, s.positionSec, s.durationSec)
                }
            }
        }
    }
    LaunchedEffect(seriesTitle, episodeTag, episodeTitle, state.durationSec, isAppStarted, isInPipMode, playerPref.backgroundAudioEnabled) {
        if (!isAppStarted && !isInPipMode && !playerPref.backgroundAudioEnabled) return@LaunchedEffect
        val title = listOf(seriesTitle, episodeTag, episodeTitle)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("  ")
        systemHooks.updateMetadata(title, state.durationSec)
    }
    LaunchedEffect(state.isPlaying, state.speed, nextEpisode?.guid, activeOnlineIndex, isAppStarted, isInPipMode, playerPref.backgroundAudioEnabled) {
        if (!isAppStarted && !isInPipMode && !playerPref.backgroundAudioEnabled) return@LaunchedEffect
        val hasNext = if (onlinePlayContext != null) {
            (activeOnlineIndex + 1) in onlinePlayContext.episodes.indices
        } else {
            nextEpisode != null
        }
        systemHooks.updatePlaybackState(
            isPlaying = state.isPlaying,
            positionSec = state.positionSec,
            speed = state.speed,
            hasNext = hasNext,
        )
    }

    // 加载当前分集/作品持久化的片头片尾 4 值配置，并优先合并 NAS 本地智能片头片尾分析结果
    LaunchedEffect(seriesTitle, currentGuid) {
        val epKey = currentGuid.orEmpty().trim()
        val seriesKey = seriesTitle.ifBlank { epKey }
        val localEpCfg = if (epKey.isNotBlank()) skipStore.load(epKey) else SkipConfig()
        val localSeriesCfg = if (seriesKey.isNotBlank() && seriesKey != epKey) skipStore.load(seriesKey) else SkipConfig()
        val localCfg = if (localEpCfg.hasIntro || localEpCfg.hasOutro) localEpCfg else localSeriesCfg
        skipConfig = localCfg

        val nasCfg = nasServiceStore.load()
        if (epKey.isNotBlank() && nasCfg.enabled && nasCfg.useSkip) {
            val seg = nasServiceStore.fetchSmartSkipSegment(epKey)
            if (seg != null && seg.found) {
                val nasIntroStart = seg.introStart.toInt().coerceAtLeast(0)
                val nasIntroEnd = seg.introEnd.toInt().coerceAtLeast(0)
                val hasNasIntro = nasIntroEnd > nasIntroStart && nasIntroEnd > 0
                val nasOutroStart = seg.creditsStart.toInt().coerceAtLeast(0)
                val nasOutroEnd = when {
                    seg.creditsEnd > seg.creditsStart && seg.creditsStart > 0.0 -> seg.creditsEnd.toInt()
                    seg.creditsStart > 0.0 && seg.duration > seg.creditsStart -> seg.duration.toInt()
                    else -> 0
                }
                val hasNasOutro = nasOutroStart > 0
                if (hasNasIntro || hasNasOutro) {
                    skipConfig = localCfg.copy(
                        enabled = true,
                        autoSkip = localCfg.autoSkip || nasCfg.autoSkipIntro,
                        introStartSec = if (hasNasIntro) nasIntroStart else localCfg.introStartSec,
                        introEndSec = if (hasNasIntro) nasIntroEnd else localCfg.introEndSec,
                        outroStartSec = if (hasNasOutro) nasOutroStart else localCfg.outroStartSec,
                        outroEndSec = if (hasNasOutro) nasOutroEnd else localCfg.outroEndSec,
                        source = seg.source.ifBlank { "nas-audio" },
                    )
                }
            }
        }
    }

    // 自动跳过提示胶囊 2.6 秒自动淡出
    LaunchedEffect(skipToast) {
        if (skipToast != null) {
            delay(2600L)
            skipToast = null
        }
    }

    // MPV 黑屏看门狗自动降级或杜比视界省力切换友好提示
    LaunchedEffect(state.fallbackNoticeTick) {
        val notice = state.fallbackNotice
        if (!notice.isNullOrBlank()) {
            skipToast = notice
        }
    }

    // 当前集自然播完（eof-reached）自动连播下一集（多版本视频自动延续选定版本；末集或电影停在片尾并呼出控制栏便于重播）
    LaunchedEffect(
        state.eofReached,
        state.isLoading,
        state.durationSec,
        currentGuid,
        loadedMediaKey,
        activeOnlineIndex,
        nextEpisode?.guid,
        isExiting,
    ) {
        if (!state.eofReached || isExiting || state.isLoading || state.durationSec < 1.0) return@LaunchedEffect
        val key = currentGuid ?: activeDirectRequest?.url ?: return@LaunchedEffect
        // 严格校验当前播放器状态确实属于本集，防止异步切集期间上一集的 eofReached=true 触发连续跳集
        if (loadedMediaKey != key) return@LaunchedEffect
        if (autoAdvancedForGuid == key) return@LaunchedEffect
        autoAdvancedForGuid = key

        if (sleepPreset == SleepTimerPreset.END_OF_EPISODE) {
            sleepPreset = SleepTimerPreset.OFF
            sleepEndElapsedMs = 0L
            controller.pause()
            handleExit()
            return@LaunchedEffect
        }

        if (!playerPref.autoPlayNext) {
            controlsVisible = true
            return@LaunchedEffect
        }

        if (onlinePlayContext != null) {
            val nextIdx = activeOnlineIndex + 1
            if (nextIdx in onlinePlayContext.episodes.indices) {
                skipToast = "本集已播完，正在连播下一集"
                loadedMediaKey = null
                controller.prepareForSwitch()
                switchOnlineEpisode(nextIdx)
            } else {
                controlsVisible = true
            }
            return@LaunchedEffect
        }

        val next = nextEpisode
        if (next != null) {
            skipToast = if (next.seasonNumber == 0) {
                "本视频已播完，即将播放：${next.title.ifBlank { "下一个视频" }}"
            } else {
                "本集已播完，即将播放第 ${next.episodeNumber} 集"
            }
            loadedMediaKey = null
            controller.prepareForSwitch()
            currentGuid = next.guid
        } else {
            controlsVisible = true
        }
    }

    // 播放中实时落实「自动跳过片头区间 [introStartSec, introEndSec]」与「自动跳过片尾区间 [outroStartSec, outroEndSec]」
    LaunchedEffect(
        state.positionSec,
        state.durationSec,
        state.isPlaying,
        skipConfig,
        currentGuid,
        loadedMediaKey,
        nextEpisode?.guid,
    ) {
        val guid = currentGuid ?: return@LaunchedEffect
        if (loadedMediaKey != guid) return@LaunchedEffect
        if (!state.isPlaying || state.durationSec < 30.0) return@LaunchedEffect
        if (!skipConfig.enabled || !skipConfig.autoSkip) return@LaunchedEffect

        if (skipConfig.hasIntro && introSkippedForGuid != guid) {
            val startIntro = maxOf(0.5, skipConfig.introStartSec.toDouble())
            val endIntro = skipConfig.introEndSec.toDouble()
            if (state.positionSec >= startIntro && state.positionSec < endIntro - 1.5 && endIntro < state.durationSec - 10.0) {
                introSkippedForGuid = guid
                controller.seekTo(endIntro)
                skipToast = "已自动跳过片头 (${formatPlayerTime(endIntro)})"
                return@LaunchedEffect
            }
        }

        if (skipConfig.hasOutro && outroSkippedForGuid != guid) {
            val startOutro = skipConfig.outroStartSec.toDouble()
            val endOutro = if (skipConfig.outroEndSec > skipConfig.outroStartSec) {
                skipConfig.outroEndSec.toDouble().coerceAtMost(state.durationSec)
            } else {
                state.durationSec
            }
            if (startOutro > 30.0 && state.positionSec >= startOutro && state.positionSec < endOutro - 1.0) {
                outroSkippedForGuid = guid
                val next = nextEpisode
                if (endOutro >= state.durationSec - 5.0 && next != null) {
                    skipToast = if (next.seasonNumber == 0) {
                        "已跳过片尾，即将播放：${next.title.ifBlank { "下一个视频" }}"
                    } else {
                        "已跳过片尾，即将播放第 ${next.episodeNumber} 集"
                    }
                    loadedMediaKey = null
                    controller.prepareForSwitch()
                    currentGuid = next.guid
                } else if (endOutro < state.durationSec - 3.0) {
                    controller.seekTo(endOutro)
                    skipToast = "已跳过片尾 (${formatPlayerTime(endOutro)})"
                } else {
                    skipToast = "已到达片尾"
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // 1. 底层渲染 Surface（退出过渡期立即移除 SurfaceView，防止硬件层晚释放残留黑洞；
        //    ExoPlayer 直通模式下按 aspectMode 与视频宽高比精确控制 SurfaceView 尺寸，支持适应/铺满/16:9/拉伸）
        if (!isExiting) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .onGloballyPositioned { coords ->
                        if (isInPipMode) return@onGloballyPositioned
                        val b = coords.boundsInWindow()
                        val rect = Rect(
                            b.left.toInt(),
                            b.top.toInt(),
                            b.right.toInt(),
                            b.bottom.toInt(),
                        )
                        if (!rect.isEmpty && rect != videoBoundsRect) {
                            videoBoundsRect = rect
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                val surfaceModifier = if (state.activeEngine == PlaybackEngineMode.EXOPLAYER) {
                    val cW = maxWidth.value.coerceAtLeast(1f)
                    val cH = maxHeight.value.coerceAtLeast(1f)
                    val containerRatio = cW / cH
                    val videoRatio = if (state.videoWidth > 0 && state.videoHeight > 0) {
                        state.videoWidth.toFloat() / state.videoHeight.toFloat()
                    } else {
                        16f / 9f
                    }
                    when (state.aspectMode) {
                        VideoAspectMode.STRETCH -> Modifier.fillMaxSize()
                        VideoAspectMode.FIT -> {
                            if (videoRatio > containerRatio) {
                                Modifier.requiredSize(width = maxWidth, height = (cW / videoRatio).dp)
                            } else {
                                Modifier.requiredSize(width = (cH * videoRatio).dp, height = maxHeight)
                            }
                        }
                        VideoAspectMode.FILL -> {
                            // 使用 requiredSize 突破父容器 maxWidth/maxHeight 限制，配合外层 clipToBounds 实现等比放大裁切铺满
                            if (videoRatio > containerRatio) {
                                Modifier.requiredSize(width = (cH * videoRatio).dp, height = maxHeight)
                            } else {
                                Modifier.requiredSize(width = maxWidth, height = (cW / videoRatio).dp)
                            }
                        }
                        VideoAspectMode.RATIO_16_9 -> {
                            val r169 = 16f / 9f
                            if (r169 > containerRatio) {
                                Modifier.requiredSize(width = maxWidth, height = (cW / r169).dp)
                            } else {
                                Modifier.requiredSize(width = (cH * r169).dp, height = maxHeight)
                            }
                        }
                        VideoAspectMode.RATIO_4_3 -> {
                            val r43 = 4f / 3f
                            if (r43 > containerRatio) {
                                Modifier.requiredSize(width = maxWidth, height = (cW / r43).dp)
                            } else {
                                Modifier.requiredSize(width = (cH * r43).dp, height = maxHeight)
                            }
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
                            surfaceViewRef = this
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    controller.attachSurface(holder.surface, width, height)
                                }

                                override fun surfaceChanged(
                                    holder: SurfaceHolder,
                                    format: Int,
                                    width: Int,
                                    height: Int,
                                ) {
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

        // 2. 弹幕覆盖层（画中画小窗模式下同步渲染，自动按小窗比例缩小字号并收敛到上半区，清爽不遮挡）
        // 屏蔽彩色改为在 DanmakuView 内统一转白色渲染，保留弹幕信息且与预览卡保持一致；
        // 关键词支持普通子串（忽略大小写）与 /regex/ 正则规则。
        val filteredDanmaku = remember(danmakuItems, danmakuConfig.blockedKeywords) {
            com.anibox.core.model.DanmakuRuleFilter(danmakuConfig.blockedKeywords).filter(danmakuItems)
        }
        val effectiveDanmakuConfig = remember(danmakuConfig, isInPipMode) {
            if (isInPipMode) {
                if (!danmakuConfig.pipEnabled) {
                    danmakuConfig.copy(enabled = false)
                } else {
                    danmakuConfig.copy(
                        fontSizeSp = danmakuConfig.pipFontSizeSp.coerceIn(7f, 16f),
                        areaRatio = danmakuConfig.pipAreaRatio.coerceIn(0.25f, 1.0f),
                        opacity = danmakuConfig.pipOpacity.coerceIn(0.2f, 1.0f),
                    )
                }
            } else {
                danmakuConfig
            }
        }
        DanmakuOverlay(
            items = filteredDanmaku,
            positionSec = state.positionSec,
            isPlaying = state.isPlaying,
            config = effectiveDanmakuConfig,
            playbackSpeed = state.speed,
            isInPipMode = isInPipMode,
            onViewReady = { danmakuViewRef = it },
            modifier = Modifier.fillMaxSize(),
        )

        // 2b. 起播信息角标（左上角：弹幕 + 着色器模式；右上角：视频格式 + 音频格式）
        val dmPlatformName = "弹幕"
        val dmSummaryText = when {
            !danmakuConfig.enabled -> "已关闭"
            danmakuItems.isNotEmpty() -> "${filteredDanmaku.size} 条"
            else -> danmakuStatus.take(12)
        }
        PlayerPlaybackHudBadges(
            visible = !isInPipMode && (hudOverlayVisible || controlsVisible) && !screenLocked && activeSheet == null,
            controlsVisible = controlsVisible,
            danmakuPlatform = dmPlatformName,
            danmakuSummary = dmSummaryText,
            shaderPreset = state.shaderPreset,
            showShaderBadge = onlinePlayContext?.directStreamMode != true,
            mediaStats = hudMediaStats,
        )

        // 3. 手势交互层（单击显隐、双击暂停、长按自定义倍速、滑动快进/亮度/音量；小窗模式下不拦截触摸）
        if (!isInPipMode) {
            PlayerGestureOverlay(
                locked = screenLocked,
                sheetOpen = activeSheet != null,
                gesturesEnabled = playerPref.gesturesEnabled,
                positionSec = state.positionSec,
                durationSec = state.durationSec,
                longPressSpeed = playerPref.longPressSpeed,
                seekStepSeconds = playerPref.seekStepSeconds,
                onSingleTap = {
                    if (activeSheet != null) {
                        activeSheet = null
                    } else {
                        controlsVisible = !controlsVisible
                        if (controlsVisible) interactionTick++
                    }
                },
                onDoubleTap = {
                    controller.togglePause()
                    interactionTick++
                },
                onDoubleTapSeek = { delta ->
                    controller.seekRelative(delta)
                    skipToast = if (delta > 0) "快进 ${delta.toInt()} 秒" else "快退 ${(-delta).toInt()} 秒"
                    interactionTick++
                },
                onLongPressSpeedStart = {
                    if (preLongPressSpeed == null) {
                        preLongPressSpeed = state.speed
                    }
                    controller.setSpeed(playerPref.longPressSpeed.toDouble())
                },
                onLongPressSpeedEnd = {
                    val restore = preLongPressSpeed ?: 1.0
                    preLongPressSpeed = null
                    controller.setSpeed(restore)
                },
                onSeekCommit = { targetSec ->
                    controller.seekTo(targetSec)
                    interactionTick++
                },
            )
        }

        // 4. 居中加载/缓冲或错误悬浮面板（小窗模式下仅保留极简转圈，避免文字/按钮挤占小窗）
        val activeError = loadErrorText ?: state.error
        if (!isInPipMode && activeError != null && !state.isLoading && !state.isBuffering) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
                    .mpvGlassPanel(cornerRadius = 18.dp, baseColor = Color(0xCC17181C))
                    .padding(horizontal = 22.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = activeError,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 3,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .clickable {
                                controller.stop()
                                onBack()
                            }
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "返回",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    if (loadErrorIsNetwork && session != null) {
                        Box(
                            modifier = Modifier
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(999.dp))
                                .background(Color(0xFF2E6BE6))
                                .clickable {
                                    val switched = connectionManager?.switchToAlternate()
                                    if (switched != null) {
                                        loadErrorText = null
                                        loadErrorIsNetwork = false
                                        retryTick++
                                    } else {
                                        showRouteConfig = true
                                    }
                                }
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "切换线路",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(999.dp))
                            .background(Color.White)
                            .clickable {
                                loadErrorText = null
                                loadErrorIsNetwork = false
                                retryTick++
                            }
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "重试",
                            color = Color(0xFF141820),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        } else if (state.isLoading || state.isBuffering || statusText != null) {
            if (isInPipMode) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(22.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
            } else {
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
                    Text(
                        text = if (state.isBuffering) "正在缓冲..." else (statusText ?: "正在加载视频..."),
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // 4b. 跳过片头/片尾轻量提示胶囊（左上角浮现，2.6s 自动淡出）
        AnimatedVisibility(
            visible = !isInPipMode && skipToast != null,
            enter = fadeIn(animationSpec = tween(durationMillis = 220)) +
                slideInVertically(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                    initialOffsetY = { -it / 3 },
                ),
            exit = fadeOut(animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .displayCutoutPadding()
                .padding(start = 20.dp, top = 68.dp),
        ) {
            skipToast?.let { toastText ->
                Row(
                    modifier = Modifier
                        .mpvGlassPanel(cornerRadius = 12.dp, baseColor = Color(0xEB12151C))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = null,
                        tint = Color(0xFF7EC8FF),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = toastText,
                        color = Color(0xFFF5F7FA),
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.2.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        }

        // 4c. 带弹幕截图完成提示胶囊（含一键分享）
        AnimatedVisibility(
            visible = !isInPipMode && screenshotToast != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .displayCutoutPadding()
                .padding(top = 72.dp),
        ) {
            screenshotToast?.let { shot ->
                Row(
                    modifier = Modifier
                        .mpvGlassPanel(cornerRadius = 999.dp, baseColor = Color(0xEB141720))
                        .padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (shot.withDanmaku) "截图已保存（含弹幕）" else "截图已保存至相册",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    shot.uri?.let { uri ->
                        Box(
                            modifier = Modifier
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(999.dp))
                                .background(PlayerGlassTokens.SeekFg.copy(alpha = 0.24f))
                                .clickable {
                                    screenshotToast = null
                                    PlayerScreenshotHelper.shareScreenshot(context, uri)
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "分享",
                                color = PlayerGlassTokens.SeekFg,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        // 5a. 中间左置（与锁屏按钮镜像对称）：画中画（PiP）按钮
        AnimatedVisibility(
            visible = !isInPipMode && controlsVisible && !screenLocked && activeSheet == null,
            enter = fadeIn(tween(140, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(110, easing = FastOutLinearInEasing)),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .displayCutoutPadding()
                .padding(start = 18.dp),
        ) {
            MpvControlButton(
                onClick = {
                    controlsVisible = false
                    activeSheet = null
                    hudOverlayVisible = false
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
                Icon(
                    imageVector = Icons.Rounded.PictureInPictureAlt,
                    contentDescription = "画中画",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        // 5b. 中间部分（居中右置）锁定/解锁按钮
        AnimatedVisibility(
            visible = !isInPipMode && controlsVisible && activeSheet == null,
            enter = fadeIn(tween(140, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(110, easing = FastOutLinearInEasing)),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .displayCutoutPadding()
                .padding(end = 18.dp),
        ) {
            MpvControlButton(
                onClick = {
                    screenLocked = !screenLocked
                    if (screenLocked) {
                        activeSheet = null
                    }
                    controlsVisible = true
                    interactionTick++
                },
                size = 42.dp,
            ) {
                Icon(
                    imageVector = if (screenLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                    contentDescription = if (screenLocked) "解锁屏幕" else "锁定屏幕",
                    tint = if (screenLocked) PlayerGlassTokens.SeekFg else Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        // 6. 顶部无框透明栏：返回 - 第几季第几集 - 集标题 | 最右：旋转屏幕 - 省略号
        AnimatedVisibility(
            visible = !isInPipMode && controlsVisible && !screenLocked && activeSheet == null,
            enter = fadeIn(tween(150, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(160, easing = FastOutSlowInEasing)) { -it / 3 },
            exit = fadeOut(tween(120, easing = FastOutLinearInEasing)) +
                slideOutVertically(tween(120, easing = FastOutLinearInEasing)) { -it / 3 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .displayCutoutPadding(),
        ) {
            val sleepBadge = when (sleepPreset) {
                SleepTimerPreset.OFF -> ""
                SleepTimerPreset.END_OF_EPISODE -> "本集"
                else -> formatSleepCountdown(sleepRemainingMs)
            }
            PlayerTopBar(
                episodeTag = episodeTag,
                episodeTitle = episodeTitle,
                shaderPreset = state.shaderPreset,
                showRotateButton = !isTabletDevice,
                sleepBadgeText = sleepBadge,
                onBack = handleExit,
                onOpenSleep = {
                    activeSheet = PlayerPanelSheet.SLEEP
                    interactionTick++
                },
                onToggleOrientation = {
                    val currentlyPortrait = when (orientationOverride) {
                        true -> true
                        false -> false
                        null -> activity?.resources?.configuration?.orientation ==
                            android.content.res.Configuration.ORIENTATION_PORTRAIT
                    }
                    orientationOverride = !currentlyPortrait
                    interactionTick++
                },
                onOpenShader = {
                    activeSheet = PlayerPanelSheet.SHADER
                    interactionTick++
                },
                onOpenStats = {
                    activeSheet = PlayerPanelSheet.STATS
                    interactionTick++
                },
            )
        }

        // 7. 底部无框透明栏：进度条 + 左(弹幕-字幕-音频) | 中(倍速-播放/暂停-下一集) | 右(超分-跳过片头片尾-选集)
        AnimatedVisibility(
            visible = !isInPipMode && controlsVisible && !screenLocked && activeSheet == null,
            enter = fadeIn(tween(150, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(160, easing = FastOutSlowInEasing)) { it / 3 },
            exit = fadeOut(tween(120, easing = FastOutLinearInEasing)) +
                slideOutVertically(tween(120, easing = FastOutLinearInEasing)) { it / 3 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .displayCutoutPadding(),
        ) {
            val activeQualityShort = remember(qualityBundle.options, activeQualityId) {
                qualityBundle.options.firstOrNull { it.id == activeQualityId }?.shortLabel ?: "原画"
            }
            val isFnVod = activePlayInfo != null && activePlayInfo?.isLive != true && activeDirectRequest == null
            val durForSeekMark = state.durationSec
            val seekIntroRange = if (durForSeekMark > 1.0 && skipConfig.hasIntro) {
                val s = (skipConfig.introStartSec / durForSeekMark).toFloat().coerceIn(0f, 1f)
                val e = (skipConfig.introEndSec / durForSeekMark).toFloat().coerceIn(0f, 1f)
                if (e > s) s..e else null
            } else {
                null
            }
            val seekOutroRange = if (durForSeekMark > 1.0 && skipConfig.hasOutro) {
                val endSec = if (skipConfig.outroEndSec > skipConfig.outroStartSec) {
                    skipConfig.outroEndSec.toDouble().coerceAtMost(durForSeekMark)
                } else {
                    durForSeekMark
                }
                val s = (skipConfig.outroStartSec / durForSeekMark).toFloat().coerceIn(0f, 1f)
                val e = (endSec / durForSeekMark).toFloat().coerceIn(0f, 1f)
                if (e > s) s..e else null
            } else {
                null
            }
            PlayerBottomPanel(
                positionSec = state.positionSec,
                durationSec = state.durationSec,
                isPlaying = state.isPlaying,
                speed = state.speed,
                shaderPreset = state.shaderPreset,
                danmakuEnabled = danmakuConfig.enabled,
                skipActive = skipConfig.isActive,
                introRange = seekIntroRange,
                outroRange = seekOutroRange,
                hasVersions = isFnVod && mediaVersions.isNotEmpty(),
                showBitrate = isFnVod,
                bitrateLabel = activeQualityShort,
                isTranscoding = activeQualityId != "original",
                showTrackAndSkipControls = onlinePlayContext?.directStreamMode != true,
                hasNextEpisode = nextEpisode != null,
                hasEpisodes = episodes.size > 1,
                activeSheet = activeSheet,
                onSeek = { controller.seekTo(it) },
                onTogglePause = { controller.togglePause() },
                onNextEpisode = {
                    if (onlinePlayContext != null) {
                        val nextIdx = activeOnlineIndex + 1
                        if (nextIdx in onlinePlayContext.episodes.indices) {
                            switchOnlineEpisode(nextIdx)
                        }
                    } else {
                        nextEpisode?.let { currentGuid = it.guid }
                    }
                },
                onOpenSheet = { sheet ->
                    if (sheet == PlayerPanelSheet.AUDIO || sheet == PlayerPanelSheet.SUBTITLE) {
                        controller.refreshTracks()
                    }
                    activeSheet = sheet
                },
                onInteraction = { interactionTick++ },
            )
        }

        // 8. 全部弹窗统一从右侧滑出展开（视频详情 / 超分 / 倍速 / 字幕 / 音轨 / 弹幕 / 选集）
        AnimatedVisibility(
            visible = !isInPipMode && activeSheet != null && !screenLocked,
            enter = fadeIn(tween(170, easing = FastOutSlowInEasing)) +
                slideInHorizontally(tween(180, easing = FastOutSlowInEasing)) { it },
            exit = fadeOut(tween(130, easing = FastOutLinearInEasing)) +
                slideOutHorizontally(tween(140, easing = FastOutLinearInEasing)) { it },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .displayCutoutPadding(),
        ) {
            activeSheet?.let { sheet ->
                PlayerSideSheet(
                    sheet = sheet,
                    controller = controller,
                    playerState = state,
                    dandanplayClient = dandanplayClient,
                    defaultDanmakuQuery = cleanSeriesQuery(seriesTitle.ifBlank { activePlayInfo?.title.orEmpty() }),
                    activeEpisodeNum = activeEpisodeNum,
                    danmakuConfig = danmakuConfig,
                    danmakuStatus = danmakuStatus,
                    danmakuMatchTitle = danmakuMatchTitle,
                    nasSubtitles = nasSubtitles,
                    activeNasSubGuid = activeNasSubGuid,
                    loadingNasSubGuid = loadingNasSubGuid,
                    mediaVersions = mediaVersions,
                    activeMediaGuid = activeMediaGuid,
                    qualityOptions = qualityBundle.options,
                    activeQualityId = activeQualityId,
                    switchingQuality = switchingQuality,
                    skipConfig = skipConfig,
                    sleepPreset = sleepPreset,
                    sleepRemainingMs = sleepRemainingMs,
                    onSelectSleepPreset = { preset ->
                        sleepPreset = preset
                        if (preset.minutes > 0) {
                            val durMs = preset.minutes * 60_000L
                            sleepEndElapsedMs = SystemClock.elapsedRealtime() + durMs
                            sleepRemainingMs = durMs
                            skipToast = "已设定 ${preset.label}后自动关闭"
                        } else {
                            sleepEndElapsedMs = 0L
                            sleepRemainingMs = 0L
                            skipToast = when (preset) {
                                SleepTimerPreset.END_OF_EPISODE -> "将在本集播完后自动关闭"
                                else -> "已关闭定时关闭"
                            }
                        }
                        activeSheet = null
                    },
                    showFavoriteButton = favoriteTargetGuid != null && session != null && repository != null,
                    isFavorite = isFavorite,
                    sleepBadgeText = when (sleepPreset) {
                        SleepTimerPreset.OFF -> ""
                        SleepTimerPreset.END_OF_EPISODE -> "本集"
                        else -> formatSleepCountdown(sleepRemainingMs)
                    },
                    backgroundAudioEnabled = playerPref.backgroundAudioEnabled,
                    onToggleFavorite = {
                        val target = favoriteTargetGuid
                        if (!togglingFavorite && !target.isNullOrBlank() && session != null && repository != null) {
                            val nextFav = !isFavorite
                            togglingFavorite = true
                            isFavorite = nextFav
                            interactionTick++
                            scope.launch {
                                repository.setItemFavorite(session, target, nextFav)
                                    .onSuccess {
                                        skipToast = if (nextFav) "已加入收藏" else "已取消收藏"
                                    }
                                    .onFailure { err ->
                                        isFavorite = !nextFav
                                        val msg = err.message ?: "收藏状态更新失败"
                                        AppErrorReporter.reportThrowable("收藏", msg, err)
                                        skipToast = msg
                                    }
                                togglingFavorite = false
                            }
                        }
                    },
                    onOpenSleep = {
                        activeSheet = PlayerPanelSheet.SLEEP
                        interactionTick++
                    },
                    onToggleBackgroundAudio = {
                        val next = playerPref.copy(backgroundAudioEnabled = !playerPref.backgroundAudioEnabled)
                        playerPref = next
                        playerPrefStore.save(next)
                        skipToast = if (next.backgroundAudioEnabled) {
                            "已开启后台纯音频播放（切后台不暂停）"
                        } else {
                            "已关闭后台纯音频播放"
                        }
                        interactionTick++
                    },
                    onTakeScreenshot = {
                        activeSheet = null
                        interactionTick++
                        scope.launch {
                            delay(160L)
                            val res = PlayerScreenshotHelper.captureAndSave(
                                context = context,
                                surfaceView = surfaceViewRef,
                                danmakuView = danmakuViewRef,
                                includeDanmaku = danmakuConfig.enabled && filteredDanmaku.isNotEmpty(),
                            )
                            if (res.uri != null) {
                                screenshotToast = res
                            } else {
                                val msg = res.error ?: "截图失败"
                                AppErrorReporter.report("截图", msg)
                                skipToast = msg
                            }
                        }
                    },
                    episodes = episodes,
                    currentGuid = currentGuid,
                    onSelectShader = {
                        manualShaderTouched = true
                        controller.applyShader(it)
                    },
                    onToggleShaderDeblur = { controller.setShaderDeblur(it) },
                    onToggleFrameInterpolation = { controller.setFrameInterpolation(it) },
                    onSelectDynamicRangePolicy = { controller.setDynamicRangePolicy(it) },
                    onSelectAspect = { controller.setAspectMode(it) },
                    onSetHwdec = { controller.setHwdec(it) },
                    onToggleDeband = { controller.setDeband(it) },
                    onSelectToneMapping = { controller.setToneMapping(it) },
                    onUpdateColorEq = { b, c, s, g -> controller.setColorEq(b, c, s, g) },
                    onResetColorEq = { controller.resetColorEq() },
                    longPressSpeed = playerPref.longPressSpeed,
                    onSelectLongPressSpeed = { lp ->
                        val next = playerPref.copy(longPressSpeed = lp)
                        playerPref = next
                        playerPrefStore.save(next)
                    },
                    onSelectSpeed = { controller.setSpeed(it) },
                    onUpdateSkipConfig = { nextCfg ->
                        skipConfig = nextCfg
                        val epKey = currentGuid.orEmpty().trim()
                        val seriesKey = seriesTitle.ifBlank { epKey }
                        if (epKey.isNotBlank()) skipStore.save(epKey, nextCfg)
                        if (seriesKey.isNotBlank() && seriesKey != epKey) skipStore.save(seriesKey, nextCfg)
                        // 手动调整区间后同步写回 NAS smart-skip 服务端，供三端共享
                        val nasCfg = nasServiceStore.load()
                        if (epKey.isNotBlank() && nasCfg.enabled && nasCfg.useSkip && nextCfg.source == "manual") {
                            scope.launch {
                                val outEnd = when {
                                    nextCfg.outroEndSec > nextCfg.outroStartSec -> nextCfg.outroEndSec.toDouble()
                                    nextCfg.outroStartSec > 0 && state.durationSec > nextCfg.outroStartSec -> state.durationSec
                                    else -> 0.0
                                }
                                nasServiceStore.updateSegment(
                                    episodeGuid = epKey,
                                    seasonGuid = "",
                                    introStart = nextCfg.introStartSec.toDouble(),
                                    introEnd = nextCfg.introEndSec.toDouble(),
                                    creditsStart = nextCfg.outroStartSec.toDouble(),
                                    creditsEnd = outEnd,
                                    applyToSeason = false,
                                )
                            }
                        }
                    },
                    onSkipIntroNow = {
                        val target = skipConfig.introEndSec.coerceAtLeast(1).toDouble()
                        controller.seekTo(target)
                        skipToast = "已跳过片头 (${formatPlayerTime(target)})"
                        activeSheet = null
                    },
                    onSelectAudio = { tid ->
                        val key = resolveTrackItemKey()
                        if (key.isNotBlank()) userTouchedAudioForKey = key
                        val idx = state.audioTracks.indexOfFirst { it.id == tid }
                        val track = state.audioTracks.getOrNull(idx)
                        controller.selectAudioTrack(tid)
                        if (track != null && key.isNotBlank()) {
                            trackMemoryStore.saveAudio(
                                itemKey = key,
                                seriesKey = resolveTrackSeriesKey(),
                                audio = SavedAudioPref(
                                    title = track.title,
                                    lang = track.lang,
                                    codec = track.codec,
                                    index = idx,
                                ),
                            )
                        }
                    },
                    onSelectSubtitle = { tid ->
                        val key = resolveTrackItemKey()
                        if (key.isNotBlank()) userTouchedSubtitleForKey = key
                        activeNasSubGuid = null
                        controller.selectSubtitleTrack(tid)
                        if (key.isNotBlank()) {
                            if (tid == null || tid <= 0) {
                                trackMemoryStore.saveSubtitle(
                                    itemKey = key,
                                    seriesKey = resolveTrackSeriesKey(),
                                    subtitle = SavedSubtitlePref(kind = SavedSubtitleKind.OFF),
                                )
                            } else {
                                val embedded = state.subtitleTracks.filterNot { it.external }
                                val idx = embedded.indexOfFirst { it.id == tid }
                                val track = state.subtitleTracks.firstOrNull { it.id == tid }
                                if (track != null) {
                                    trackMemoryStore.saveSubtitle(
                                        itemKey = key,
                                        seriesKey = resolveTrackSeriesKey(),
                                        subtitle = SavedSubtitlePref(
                                            kind = SavedSubtitleKind.MPV,
                                            title = track.title,
                                            lang = track.lang,
                                            codec = track.codec,
                                            index = idx,
                                        ),
                                    )
                                }
                            }
                        }
                    },
                    onSelectNasSubtitle = { sub ->
                        val key = resolveTrackItemKey()
                        if (key.isNotBlank()) userTouchedSubtitleForKey = key
                        scope.launch {
                            loadAndAttachNasSubtitle(sub, expectedMediaKey = key, fromUser = true)
                        }
                    },
                    onChangeSubtitleScale = { scale ->
                        controller.setSubtitleScale(scale)
                        onSubtitleScaleChanged(scale)
                    },
                    onChangeSubtitleDelay = { delaySec ->
                        controller.setSubtitleDelay(delaySec)
                    },
                    onChangeSubtitleColorPreset = { preset ->
                        controller.setSubtitleColorPreset(preset)
                    },
                    onImportLocalSubtitle = {
                        localSubPicker.launch(arrayOf("*/*"))
                    },
                    onApplyOnlineSubtitle = { imported ->
                        activeNasSubGuid = null
                        controller.addAssSubtitle(imported.filePath, select = true, title = imported.displayName)
                        skipToast = "已挂载在线字幕：${imported.displayName}"
                        activeSheet = null
                    },
                    onSelectVersion = { ver ->
                        val guid = currentGuid
                        if (guid.isNullOrBlank() || session == null || repository == null) {
                            activeSheet = null
                        } else if (ver.mediaGuid == activeMediaGuid && activeQualityId == "original") {
                            activeSheet = null
                        } else {
                            val resumePos = state.positionSec.coerceAtLeast(0.0)
                            val verIdx = mediaVersions.indexOfFirst { it.mediaGuid == ver.mediaGuid }.coerceAtLeast(0)
                            preferredVersionHint = PreferredVersionHint(
                                resolution = ver.resolution,
                                hdr = ver.hdr,
                                codec = ver.codec,
                                isStrm = ver.isStrm,
                                index = verIdx,
                            )
                            activeMediaGuid = ver.mediaGuid
                            activeQualityId = "original"
                            activeSheet = null
                            activeNasSubGuid = null
                            audioRestoredForKey = null
                            subtitleAppliedForKey = null
                            userTouchedAudioForKey = null
                            userTouchedSubtitleForKey = null
                            statusText = "正在切换版本..."
                            val oldLink = activeTranscodePlayLink
                            activeTranscodePlayLink = null
                            // 提前停止旧流释放 HTTPS/TLS 连接，防止单连接限流 STRM 网盘并发踢断新版本并污染错误日志
                            controller.prepareForSwitch()
                            scope.launch {
                                if (!oldLink.isNullOrBlank()) {
                                    repository.quitTranscodeSession(session, oldLink)
                                }
                                repository.fetchPlayInfo(session, guid, preferredMediaGuid = ver.mediaGuid)
                                    .onSuccess { info ->
                                        activePlayInfo = info
                                        statusText = null
                                        val customUa = info.headers.entries
                                            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                                            ?.value
                                        val customReferer = info.headers.entries
                                            .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                                            ?.value
                                        val filteredHeaders = info.headers.filterKeys {
                                            !it.equals("User-Agent", ignoreCase = true) && !it.equals("Referer", ignoreCase = true)
                                        }
                                        controller.load(
                                            PlaybackRequest(
                                                url = info.streamUrl,
                                                title = listOf(episodeTag, episodeTitle).filter { it.isNotBlank() }.joinToString(" "),
                                                startPositionSec = resumePos,
                                                headers = filteredHeaders,
                                                userAgent = customUa,
                                                referer = customReferer,
                                                initialShader = state.shaderPreset,
                                                hdrHint = ver.hdr.takeIf { it.isNotBlank() },
                                            ),
                                            deferStartSeek = true,
                                        )
                                        skipToast = "已切换版本：${ver.label}"
                                        qualityBundle = runCatching {
                                            repository.fetchQualityOptions(session, ver.mediaGuid)
                                        }.getOrDefault(FnQualityBundle(mediaGuid = ver.mediaGuid))
                                    }
                                    .onFailure { err ->
                                        statusText = null
                                        val msg = "切换版本失败：${err.message ?: "请重试"}"
                                        AppErrorReporter.reportThrowable("切换版本", msg, err)
                                        skipToast = msg
                                    }
                            }
                        }
                    },
                    onSelectQuality = { opt ->
                        val info = activePlayInfo
                        if (info == null || session == null || repository == null || opt.id == activeQualityId) {
                            activeSheet = null
                        } else {
                            val resumePos = state.positionSec.coerceAtLeast(0.0)
                            if (opt.isOriginal) {
                                val oldLink = activeTranscodePlayLink
                                activeTranscodePlayLink = null
                                activeQualityId = "original"
                                activeSheet = null
                                controller.suppressPendingEndError()
                                scope.launch {
                                    if (!oldLink.isNullOrBlank()) {
                                        repository.quitTranscodeSession(session, oldLink)
                                    }
                                    val customUa = info.headers.entries
                                        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                                        ?.value
                                    val customReferer = info.headers.entries
                                        .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                                        ?.value
                                    val filteredHeaders = info.headers.filterKeys {
                                        !it.equals("User-Agent", ignoreCase = true) && !it.equals("Referer", ignoreCase = true)
                                    }
                                    controller.load(
                                        PlaybackRequest(
                                            url = info.streamUrl,
                                            title = listOf(episodeTag, episodeTitle).filter { it.isNotBlank() }.joinToString(" "),
                                            startPositionSec = resumePos,
                                            headers = filteredHeaders,
                                            userAgent = customUa,
                                            referer = customReferer,
                                            initialShader = state.shaderPreset,
                                        )
                                    )
                                    skipToast = "已切换至原画"
                                }
                            } else {
                                switchingQuality = true
                                if (!activeTranscodePlayLink.isNullOrBlank()) {
                                    controller.suppressPendingEndError()
                                }
                                scope.launch {
                                    val fileGuid = qualityBundle.fileGuid.ifBlank { activeMediaGuid ?: info.mediaGuid }
                                    val videoGuid = qualityBundle.videoGuid.ifBlank { info.videoGuid }
                                    val audioGuid = qualityBundle.audioGuid.ifBlank { info.audioGuid }
                                    repository.requestTranscodeStream(
                                        session = session,
                                        fileGuid = fileGuid,
                                        videoGuid = videoGuid,
                                        audioGuid = audioGuid,
                                        resolution = opt.resolution,
                                        bitrateBps = opt.bitrateBps,
                                        startSec = resumePos,
                                        oldPlayLinkPath = activeTranscodePlayLink,
                                    ).onSuccess { tc ->
                                        activeTranscodePlayLink = tc.playLinkPath
                                        activeQualityId = opt.id
                                        activeSheet = null
                                        controller.load(
                                            PlaybackRequest(
                                                url = tc.url,
                                                title = listOf(episodeTag, episodeTitle).filter { it.isNotBlank() }.joinToString(" "),
                                                startPositionSec = resumePos,
                                                headers = tc.headers,
                                                initialShader = state.shaderPreset,
                                            )
                                        )
                                        skipToast = "已切换至 ${opt.label}"
                                    }.onFailure { err ->
                                        val msg = "切换码率失败：${err.message ?: "NAS 转码不可用"}"
                                        AppErrorReporter.reportThrowable("切换码率", msg, err)
                                        skipToast = msg
                                    }
                                    switchingQuality = false
                                }
                            }
                        }
                    },
                    onUpdateDanmakuConfig = { nextCfg ->
                        danmakuConfig = nextCfg
                        danmakuStore.save(nextCfg)
                    },
                    onApplyManualDanmaku = { res ->
                        val activeKey = currentGuid ?: directRequest?.url.orEmpty()
                        manualMatchedKey = activeKey
                        if (res.episodeId > 0L && activeKey.isNotBlank()) {
                            danmakuMatchMemoryStore.save(
                                activeKey,
                                SavedDanmakuMatch(
                                    episodeId = res.episodeId,
                                    animeTitle = res.animeTitle,
                                    episodeTitle = res.episodeTitle,
                                    sourceBaseUrl = res.sourceBaseUrl,
                                    sourceToken = res.sourceToken,
                                    sourceName = res.sourceName,
                                ),
                            )
                        }
                        // 生成全新列表引用，确保 DanmakuView 必定触发 relayout 与时间轴重同步
                        danmakuItems = res.items.toList()
                        danmakuStatus = res.statusNote
                        danmakuMatchTitle = listOf(res.animeTitle, res.episodeTitle)
                            .filter { it.isNotBlank() }
                            .joinToString("  ")
                        val nextCfg = danmakuConfig.copy(enabled = true)
                        danmakuConfig = nextCfg
                        danmakuStore.save(nextCfg)
                        skipToast = if (res.items.isNotEmpty()) "${res.statusNote}（已记住）" else res.statusNote
                        activeSheet = null
                    },
                    onReloadDanmaku = {
                        val activeKey = currentGuid ?: directRequest?.url.orEmpty()
                        danmakuMatchMemoryStore.remove(activeKey)
                        manualMatchedKey = null
                        danmakuReloadTick++
                    },
                    onSelectEpisode = { ep ->
                        if (onlinePlayContext != null && ep.guid.startsWith("online:")) {
                            val idx = ep.guid.removePrefix("online:").toIntOrNull()
                            if (idx != null) {
                                switchOnlineEpisode(idx)
                            }
                        } else {
                            currentGuid = ep.guid
                        }
                        activeSheet = null
                    },
                    onDismiss = { activeSheet = null },
                )
            }
        }

        if (showRouteConfig && session != null) {
            FnRouteConfigDialog(
                session = session,
                onSave = { lan, wan, mode ->
                    connectionManager?.updateRoutes(lan, wan, mode)
                    loadErrorText = null
                    loadErrorIsNetwork = false
                    retryTick++
                },
                onDismiss = { showRouteConfig = false },
            )
        }
    }
}

private data class PreferredVersionHint(
    val resolution: String,
    val hdr: String,
    val codec: String,
    val isStrm: Boolean,
    val index: Int,
)

/** 在多版本剧集切集/自动连播时，按用户首集所选版本的特征匹配下一集的对应版本 mediaGuid */
private fun matchPreferredMediaGuid(
    versions: List<FnMediaVersion>,
    hint: PreferredVersionHint,
): String? {
    if (versions.size <= 1) return versions.firstOrNull()?.mediaGuid
    val scored = versions.mapIndexed { idx, ver ->
        var score = 0
        if (hint.isStrm == ver.isStrm) score += 20
        if (hint.resolution.isNotBlank() && ver.resolution.equals(hint.resolution, ignoreCase = true)) score += 30
        if (hint.hdr.isNotBlank() && ver.hdr.equals(hint.hdr, ignoreCase = true)) score += 15
        if (hint.codec.isNotBlank() && ver.codec.equals(hint.codec, ignoreCase = true)) score += 10
        if (idx == hint.index) score += 5
        ver to score
    }.maxByOrNull { it.second }
    return scored?.first?.mediaGuid
}

private fun cleanSeriesQuery(raw: String): String {
    return raw.trim()
        .replace(Regex("\\s*[·•]\\s*.*$"), "")
        .replace(Regex("\\s*第\\s*\\d+\\s*[集话話].*$"), "")
        .replace(Regex("\\s*S\\d+E\\d+.*$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s*[（(]\\s*(?:19|20)\\d{2}\\s*[)）]\\s*$"), "")
        .trim()
}

private fun cleanEpisodeTitle(rawTitle: String, episodeNumber: Int): String {
    val clean = rawTitle.trim()
    if (clean.isBlank()) return ""
    val compact = clean.replace(" ", "")
    if (episodeNumber > 0 && (compact == "第${episodeNumber}集" || compact.equals("Episode$episodeNumber", true))) {
        return ""
    }
    return if (episodeNumber > 0 && compact.startsWith("第${episodeNumber}集")) {
        clean.replaceFirst(Regex("^第\\s*$episodeNumber\\s*集\\s*"), "").trim()
    } else {
        clean
    }
}
