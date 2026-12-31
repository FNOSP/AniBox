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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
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
import com.anibox.mobile.app.AppBackgroundScope
import com.anibox.mobile.device.DeviceFormFactor
import com.anibox.mobile.device.DeviceShellPrefStore
import com.anibox.mobile.device.SystemBarsController
import com.anibox.mobile.player.BackgroundAudioService
import com.anibox.mobile.player.DanmakuOverlay
import com.anibox.mobile.player.DanmakuView
import com.anibox.core.tvbox.OnlinePlayContext
import com.anibox.core.tvbox.OnlineSourceSessionCache
import com.anibox.core.tvbox.TvboxRuntimeEngine
import androidx.compose.runtime.rememberUpdatedState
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
    initialSeriesTitle: String = "",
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
    var seriesTitle by remember(initialSeriesTitle, onlinePlayContext) {
        mutableStateOf(
            initialSeriesTitle.ifBlank { onlinePlayContext?.workTitle.orEmpty() },
        )
    }
    var activeSeasonNum by remember(initialGuid, initialEpisodes) {
        val hit = initialEpisodes.firstOrNull { it.guid == initialGuid }
        mutableIntStateOf(hit?.seasonNumber?.coerceAtLeast(1) ?: 1)
    }
    var activeEpisodeNum by remember(initialGuid, initialEpisodes, onlinePlayContext) {
        val initEp = when {
            onlinePlayContext != null -> (onlinePlayContext.currentIndex + 1).coerceAtLeast(1)
            initialEpisodes.isNotEmpty() ->
                initialEpisodes.firstOrNull { it.guid == initialGuid }?.episodeNumber?.coerceAtLeast(1) ?: 0
            initialGuid.isNullOrBlank() -> 1
            else -> 0 // 飞牛直入续播先待元数据/playInfo 确定集号，防止抢跑误匹配第 1 集弹幕
        }
        mutableIntStateOf(initEp)
    }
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
    var runtimeFallbackTriedKey by remember { mutableStateOf<String?>(null) }
    var runtimeFallbackInProgress by remember { mutableStateOf(false) }
    var diagnosticErrorText by remember { mutableStateOf<String?>(null) }
    var manualShaderTouched by remember { mutableStateOf(false) }
    var isExiting by remember { mutableStateOf(false) }
    // null = 跟随「播放时自动横屏」设置与视频宽高比自动匹配，true = 手动竖屏，false = 手动横屏
    var orientationOverride by remember { mutableStateOf<Boolean?>(null) }
    var videoBoundsRect by remember { mutableStateOf<Rect?>(null) }
    val shellConfig by DeviceShellPrefStore.state.collectAsState()
    val formFactor = remember(activity) {
        activity?.let { SystemBarsController.resolveFormFactor(it) } ?: DeviceFormFactor.PHONE
    }
    val preferPortraitInitial = onlinePlayContext?.directStreamMode == true

    fun restoreHostWindowOnExit(act: Activity) {
        SystemBarsController.restoreHostWindowAfterPlayer(act, resetBrightness = true)
    }

    val handleExit: () -> Unit = {
        if (!isExiting) {
            isExiting = true
            // 1. 停止解码器前先快照最新播放进度并立即写入进程总线 + 异步上报飞牛，
            //    避免 stopIfGeneration 先把 positionSec 清零导致退出进度丢失。
            val exitInfo = activePlayInfo
            val exitState = controller.state.value
            val exitPos = controller.currentPositionSec
            val exitDur = exitState.durationSec
            if (exitInfo != null && !exitInfo.isLive && exitPos > 1.0 && exitDur > 1.0) {
                MediaActionStateBus.recordProgress(exitInfo.itemGuid, exitPos, exitDur)
                if (session != null && repository != null) {
                    AppBackgroundScope.launchIo {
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
            AppBackgroundScope.launchIo {
                runCatching { controller.stopIfGeneration(exitGen) }
                if (!quitLink.isNullOrBlank() && session != null && repository != null) {
                    repository.quitTranscodeSession(session, quitLink)
                }
            }
            // 2. 在黑幕遮挡下提前恢复宿主方向与系统栏，避免车机被强拗竖屏或破坏全局沉浸态
            if (activity != null) {
                restoreHostWindowOnExit(activity)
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

    // 进入时开启常亮与原生沉浸式系统栏隐藏；从 PiP 恢复全屏时自动重新隐藏系统栏
    LaunchedEffect(activity, isInPipMode) {
        val win = activity?.window
        if (activity != null && win != null && !isExiting && !isInPipMode) {
            win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            SystemBarsController.applySystemBars(
                activity = activity,
                immersive = true,
                lightStatusBarIcons = false,
                lightNavBarIcons = false,
            )
        }
    }

    // 切集/换片时恢复自动方向匹配
    LaunchedEffect(currentGuid, activeDirectRequest) {
        orientationOverride = null
    }

    // 三端统一播放方向策略：
    // - 手机与平板开启「播放时自动横屏」(默认开) 时，普通影视一进播放器立即横屏，竖屏视频/短剧自动切竖屏；
    // - 车机保持横屏不扭转；关闭开关时跟随当前方向；手动旋转按钮随时覆盖。
    LaunchedEffect(
        activity,
        formFactor,
        shellConfig.forceLandscapeInPlayer,
        preferPortraitInitial,
        state.videoWidth,
        state.videoHeight,
        orientationOverride,
        isInPipMode,
        isExiting,
    ) {
        if (activity == null || isExiting || isInPipMode) return@LaunchedEffect
        val targetOrientation = SystemBarsController.resolvePlayerOrientation(
            formFactor = formFactor,
            autoLandscape = shellConfig.forceLandscapeInPlayer,
            manualPortraitOverride = orientationOverride,
            preferPortraitInitial = preferPortraitInitial,
            videoWidth = state.videoWidth,
            videoHeight = state.videoHeight,
            isLive = activeDirectRequest?.isLive == true || activePlayInfo?.isLive == true,
        )
        if (activity.requestedOrientation != targetOrientation) {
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
                AppBackgroundScope.launchIo {
                    runCatching { controller.stopIfGeneration(exitGen) }
                }
                if (activity != null) {
                    restoreHostWindowOnExit(activity)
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
            ctx.onProgressUpdate?.invoke(activeOnlineIndex, controller.currentPositionSec, prevSt.durationSec)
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
            TvboxRuntimeEngine.get(context).resolvePlayUrl(ctx.source, targetEp.url).fold(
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
        runtimeFallbackTriedKey = null
        runtimeFallbackInProgress = false
        diagnosticErrorText = null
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

        // 先从传入的 episodes 解析「第几季第几集 + 集标题」或个人文件夹视频序号；
        // 若从首页直接续播进入（episodes 为空），将 fetchItemDetail/同季选集放进后台并发协程，
        // 绝不阻塞后续 fetchPlayInfo 视频起播建连。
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
            activeEpisodeNum = 0
            launch {
                runCatching { repository.fetchItemDetail(session, guid) }.getOrNull()?.let { item ->
                    if (currentGuid != guid) return@launch
                    if (item.title.isNotBlank()) seriesTitle = cleanSeriesQuery(item.title)
                    if (item.episodeNumber > 0) {
                        activeSeasonNum = item.seasonNumber.coerceAtLeast(1)
                        activeEpisodeNum = item.episodeNumber
                        episodeTag = "第${activeSeasonNum}季 第${activeEpisodeNum}集"
                    } else {
                        if (activeEpisodeNum <= 0) activeEpisodeNum = 1
                        episodeTag = ""
                    }
                    episodeTitle = cleanEpisodeTitle(item.episodeTitle.ifBlank { item.title }, item.episodeNumber)
                    if (episodes.isEmpty() && item.parentGuid.isNotBlank()) {
                        if (item.type == "Video") {
                            val folderVideos = runCatching { repository.fetchFolderVideos(session, item.parentGuid) }
                                .getOrDefault(emptyList())
                            if (currentGuid == guid && folderVideos.isNotEmpty()) {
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
                            if (currentGuid == guid && siblingEps.isNotEmpty()) {
                                episodes = siblingEps
                            }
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
                if (info.transcodePlayLink.isNotBlank()) {
                    activeTranscodePlayLink = info.transcodePlayLink
                }
                if (info.fallbackNotice.isNotBlank()) {
                    skipToast = info.fallbackNotice
                }
                if (seriesTitle.isBlank() && info.title.isNotBlank()) {
                    seriesTitle = cleanSeriesQuery(info.title)
                }
                if (activeEpisodeNum <= 0) {
                    activeEpisodeNum = extractEpisodeNumberFromTitle(info.title) ?: 1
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
                        mimeType = info.mimeType,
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

    // 真实弹幕自动匹配：委派给独立领域服务 DanmakuAutoMatcher（离线缓存 -> 记忆 -> 红果原生 -> 多源并发秒现）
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
        // 等真实集号解析就绪（红果原生直拉与本地离线缓存无需等集号）
        val isLocalOffline = activeDirectRequest?.url?.let { it.startsWith("file://") || it.startsWith("/") } == true
        if (activeEpisodeNum <= 0 && activeDirectDanmakuUrl.isNullOrBlank() && !isLocalOffline) {
            danmakuItems = emptyList()
            danmakuStatus = "正在匹配弹幕..."
            danmakuMatchTitle = ""
            return@LaunchedEffect
        }
        val queryTitle = cleanSeriesQuery(seriesTitle.ifBlank { activePlayInfo?.title.orEmpty() })
        if (queryTitle.isBlank() && activeDirectDanmakuUrl.isNullOrBlank() && !isLocalOffline) {
            return@LaunchedEffect
        }
        val outcome = com.anibox.mobile.player.DanmakuAutoMatcher.match(
            context = context,
            request = com.anibox.mobile.player.DanmakuAutoMatchRequest(
                activeKey = activeKey,
                directUrl = activeDirectRequest?.url.orEmpty(),
                directTitle = activeDirectRequest?.title.orEmpty(),
                directDanmakuUrl = activeDirectDanmakuUrl,
                queryTitle = queryTitle,
                seriesTitle = seriesTitle,
                episodeTag = episodeTag,
                seasonNum = activeSeasonNum.coerceAtLeast(1),
                episodeNum = activeEpisodeNum.coerceAtLeast(1),
            ),
            dandanplayClient = dandanplayClient,
            matchMemoryStore = danmakuMatchMemoryStore,
            nasServiceStore = nasServiceStore,
            danmakuSourceSettings = danmakuSourceSettings,
            onStageStatus = { st, title ->
                danmakuItems = emptyList()
                danmakuStatus = st
                danmakuMatchTitle = title
            },
            onPartial = { partial ->
                if (manualMatchedKey == null || manualMatchedKey != activeKey) {
                    danmakuItems = partial.items
                    danmakuStatus = partial.statusText
                    danmakuMatchTitle = partial.matchTitle
                }
            },
            bypassCircuitBreaker = danmakuReloadTick > 0,
        ) ?: return@LaunchedEffect

        // 若在自动匹配请求期间用户已手动选定弹幕，放弃本次自动结果，绝不覆写
        if (manualMatchedKey != null && manualMatchedKey == activeKey) {
            return@LaunchedEffect
        }
        if (outcome.lockManualKey) {
            manualMatchedKey = activeKey
        }
        danmakuItems = outcome.items
        danmakuStatus = outcome.statusText
        danmakuMatchTitle = outcome.matchTitle
    }

    // 直链短剧播放中每 5 秒回写当前集播放进度（切后台暂停时自动停机，杜绝 cached 态唤醒写盘）
    val progressReportActive = isAppStarted || isInPipMode || playerPref.backgroundAudioEnabled
    LaunchedEffect(onlinePlayContext, activeOnlineIndex, progressReportActive) {
        val ctx = onlinePlayContext ?: return@LaunchedEffect
        val onProgress = ctx.onProgressUpdate ?: return@LaunchedEffect
        if (!ctx.directStreamMode || !progressReportActive) return@LaunchedEffect
        while (true) {
            delay(5_000L)
            val s = controller.state.value
            val pos = controller.currentPositionSec
            if (s.isPlaying && pos > 1.0 && activeOnlineIndex >= 0) {
                onProgress(activeOnlineIndex, pos, s.durationSec)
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
            val pos = controller.currentPositionSec
            if (s.isPlaying && pos > 1.0 && s.durationSec > 1.0) {
                MediaActionStateBus.recordProgress(info.itemGuid, pos, s.durationSec)
                repository.reportPlayProgress(session, info, pos, s.durationSec)
                    .onSuccess { onProgressReported() }
            }
        }
    }

    // 切集或退出时立刻回传最终观看进度（直播不回传）
    DisposableEffect(activePlayInfo?.itemGuid) {
        onDispose {
            val info = activePlayInfo
            val s = controller.state.value
            val pos = controller.currentPositionSec
            if (info != null && !info.isLive && session != null && repository != null && pos > 1.0 && s.durationSec > 1.0) {
                MediaActionStateBus.recordProgress(info.itemGuid, pos, s.durationSec)
                AppBackgroundScope.launchIo {
                    repository.reportPlayProgress(session, info, pos, s.durationSec)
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
    val latestNextEpisode by rememberUpdatedState(nextEpisode)
    val latestOnlinePlayContext by rememberUpdatedState(onlinePlayContext)
    val latestActiveOnlineIndex by rememberUpdatedState(activeOnlineIndex)

    // 系统级媒体联动：音频焦点管理 + 耳机/蓝牙断开自动暂停 + MediaSession 蓝牙线控
    val systemHooks = remember(controller) {
        PlayerSystemHooks(
            context = context,
            onPlay = { controller.resume() },
            onPause = { controller.pause() },
            onSeekToSec = { sec -> controller.seekTo(sec) },
            onSkipNext = {
                val ctx = latestOnlinePlayContext
                if (ctx != null) {
                    val nextIdx = latestActiveOnlineIndex + 1
                    if (nextIdx in ctx.episodes.indices) {
                        switchOnlineEpisode(nextIdx)
                    }
                } else {
                    latestNextEpisode?.let { currentGuid = it.guid }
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
                val pos = controller.currentPositionSec
                if (pos > 1.0) {
                    ctx.onProgressUpdate?.invoke(activeOnlineIndex, pos, s.durationSec)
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
            positionSec = controller.currentPositionSec,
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

    // 播放中实时落实「自动跳过片头/片尾区间」：单协程订阅节流后的 playbackPositionSec，彻底避免每帧取消重建 LaunchedEffect
    LaunchedEffect(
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
        if (!skipConfig.hasIntro && !skipConfig.hasOutro) return@LaunchedEffect

        controller.playbackPositionSec.collect { posSec ->
            if (skipConfig.hasIntro && introSkippedForGuid != guid) {
                val startIntro = maxOf(0.5, skipConfig.introStartSec.toDouble())
                val endIntro = skipConfig.introEndSec.toDouble()
                if (posSec >= startIntro && posSec < endIntro - 1.5 && endIntro < state.durationSec - 10.0) {
                    introSkippedForGuid = guid
                    controller.seekTo(endIntro)
                    skipToast = "已自动跳过片头 (${formatPlayerTime(endIntro)})"
                    return@collect
                }
            }

            if (skipConfig.hasOutro && outroSkippedForGuid != guid) {
                val startOutro = skipConfig.outroStartSec.toDouble()
                val endOutro = if (skipConfig.outroEndSec > skipConfig.outroStartSec) {
                    skipConfig.outroEndSec.toDouble().coerceAtMost(state.durationSec)
                } else {
                    state.durationSec
                }
                if (startOutro > 30.0 && posSec >= startOutro && posSec < endOutro - 1.0) {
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
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // 1. 底层渲染 Surface（独立子组件，隔离高频进度状态）
        if (!isExiting) {
            PlayerVideoSurface(
                controller = controller,
                activeEngine = state.activeEngine,
                aspectMode = state.aspectMode,
                videoWidth = state.videoWidth,
                videoHeight = state.videoHeight,
                isInPipMode = isInPipMode,
                onSurfaceRef = { surfaceViewRef = it },
                onVideoBoundsChanged = { rect ->
                    if (rect != videoBoundsRect) {
                        videoBoundsRect = rect
                    }
                },
            )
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
            positionFlow = controller.playbackPositionSec,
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
                positionProvider = { controller.currentPositionSec },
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

        // 外部 STRM / 网盘直链运行时阶梯兜底（对齐 Zerk-Play + 极端 play/play 兜底 + 32 字节诊断）：
        // 1) 直连失败 → 自动切飞牛 NAS media/range?direct_link_quality_index + X-Wp-Header（带 #EXTM3U 嗅探）；
        // 2) NAS 中转仍失败 → 自动切飞牛服务端 play/play 转码兜底；
        // 3) 全部自动回退均失败 → 采集前 32 字节头诊断详情直接提示给用户。
        LaunchedEffect(state.error, activePlayInfo?.itemGuid, activePlayInfo?.streamUrl, activePlayInfo?.transportTag, loadedMediaKey) {
            val err = state.error ?: run {
                diagnosticErrorText = null
                return@LaunchedEffect
            }
            if (loadErrorText != null || activeDirectRequest != null || isExiting) return@LaunchedEffect
            val activeSession = session ?: return@LaunchedEffect
            val activeRepo = repository ?: return@LaunchedEffect
            val info = activePlayInfo ?: return@LaunchedEffect
            if (info.isLive) return@LaunchedEffect
            val attemptKey = "${loadedMediaKey.orEmpty()}|${info.mediaGuid}|${info.transportTag}|${info.streamUrl}"
            if (runtimeFallbackTriedKey == attemptKey) return@LaunchedEffect
            runtimeFallbackTriedKey = attemptKey

            val canAutoFallback = info.transcodePlayLink.isBlank() &&
                info.transportTag != "transcode" &&
                (info.isDirectExternal || info.cloudStorageType != 0)
            if (canAutoFallback) {
                runtimeFallbackInProgress = true
                statusText = if (info.transportTag == "nas") {
                    "中转播放异常，正在自动回退服务端转码..."
                } else {
                    "直链播放异常，正在自动切换飞牛中转..."
                }
                val resumeSec = controller.currentPositionSec.takeIf { it > 0.5 } ?: info.resumeSec
                Log.w("AniBoxPlay", "Playback failed [${info.transportTag}] ($err), trying runtime fallback @${resumeSec}s")
                val fallbackInfo = runCatching {
                    activeRepo.resolveRuntimeFallbackPlayInfo(activeSession, info, resumeSec)
                }.getOrNull()
                runtimeFallbackInProgress = false
                if (fallbackInfo != null && fallbackInfo.streamUrl.isNotBlank() && !isExiting) {
                    activePlayInfo = fallbackInfo
                    diagnosticErrorText = null
                    if (fallbackInfo.transcodePlayLink.isNotBlank()) {
                        activeTranscodePlayLink = fallbackInfo.transcodePlayLink
                    }
                    statusText = null
                    skipToast = fallbackInfo.fallbackNotice.ifBlank { "已自动切换飞牛中转播放" }
                    val customUa = fallbackInfo.headers.entries
                        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                        ?.value
                    val customReferer = fallbackInfo.headers.entries
                        .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                        ?.value
                    val filteredHeaders = fallbackInfo.headers.filterKeys {
                        !it.equals("User-Agent", ignoreCase = true) && !it.equals("Referer", ignoreCase = true)
                    }
                    controller.prepareForSwitch()
                    controller.load(
                        PlaybackRequest(
                            url = fallbackInfo.streamUrl,
                            title = listOf(episodeTag, episodeTitle).filter { it.isNotBlank() }.joinToString(" "),
                            startPositionSec = resumeSec,
                            headers = filteredHeaders,
                            userAgent = customUa,
                            referer = customReferer,
                            initialShader = state.shaderPreset,
                            mimeType = fallbackInfo.mimeType,
                        ),
                        deferStartSeek = true,
                    )
                    return@LaunchedEffect
                }
                statusText = null
            }
            // 所有自动回退均不可行或失败 → 采集前 32 字节响应头诊断详情直接呈现给用户
            val diag = runCatching {
                activeRepo.diagnosePlaybackFailure(info, err)
            }.getOrNull()
            if (!isExiting && !diag.isNullOrBlank()) {
                diagnosticErrorText = diag
            }
        }

        // 4. 加载/缓冲/错误居中悬浮面板
        val canShowManualTranscode = !runtimeFallbackInProgress &&
            session != null &&
            repository != null &&
            activePlayInfo != null &&
            activePlayInfo?.isLive != true &&
            activePlayInfo?.transcodePlayLink.isNullOrBlank() &&
            activePlayInfo?.transportTag != "transcode"
        PlayerCenterStatusOverlay(
            isInPipMode = isInPipMode,
            activeError = if (runtimeFallbackInProgress) null else (loadErrorText ?: diagnosticErrorText ?: state.error),
            isLoading = state.isLoading || runtimeFallbackInProgress,
            isBuffering = state.isBuffering,
            statusText = statusText,
            showSwitchRoute = loadErrorIsNetwork && session != null,
            showManualTranscode = canShowManualTranscode,
            onBack = {
                controller.stop()
                onBack()
            },
            onSwitchRoute = {
                val switched = connectionManager?.switchToAlternate()
                if (switched != null) {
                    loadErrorText = null
                    diagnosticErrorText = null
                    loadErrorIsNetwork = false
                    retryTick++
                } else {
                    showRouteConfig = true
                }
            },
            onManualTranscode = {
                val activeSession = session ?: return@PlayerCenterStatusOverlay
                val activeRepo = repository ?: return@PlayerCenterStatusOverlay
                val info = activePlayInfo ?: return@PlayerCenterStatusOverlay
                scope.launch {
                    runtimeFallbackInProgress = true
                    diagnosticErrorText = null
                    loadErrorText = null
                    statusText = "正在切换飞牛服务端转码..."
                    val resumeSec = controller.currentPositionSec.takeIf { it > 0.5 } ?: info.resumeSec
                    activeRepo.requestManualTranscodePlayInfo(activeSession, info, resumeSec)
                        .onSuccess { tcInfo ->
                            runtimeFallbackInProgress = false
                            activePlayInfo = tcInfo
                            activeTranscodePlayLink = tcInfo.transcodePlayLink
                            statusText = null
                            skipToast = tcInfo.fallbackNotice.ifBlank { "已切换飞牛服务端转码" }
                            controller.prepareForSwitch()
                            controller.load(
                                PlaybackRequest(
                                    url = tcInfo.streamUrl,
                                    title = listOf(episodeTag, episodeTitle).filter { it.isNotBlank() }.joinToString(" "),
                                    startPositionSec = resumeSec,
                                    headers = tcInfo.headers,
                                    initialShader = state.shaderPreset,
                                    mimeType = tcInfo.mimeType,
                                ),
                                deferStartSeek = true,
                            )
                        }
                        .onFailure { err ->
                            runtimeFallbackInProgress = false
                            statusText = null
                            diagnosticErrorText = "[transcode] ${err.message ?: "飞牛服务端转码不可用"}"
                        }
                }
            },
            onRetry = {
                loadErrorText = null
                diagnosticErrorText = null
                loadErrorIsNetwork = false
                retryTick++
            },
        )

        // 4b~5b. 跳过提示 / 截图分享 / 左置画中画 / 右置锁屏按钮
        PlayerFloatingToastsAndSideButtons(
            context = context,
            isInPipMode = isInPipMode,
            controlsVisible = controlsVisible,
            screenLocked = screenLocked,
            hasActiveSheet = activeSheet != null,
            skipToast = skipToast,
            screenshotToast = screenshotToast,
            onDismissScreenshotToast = { screenshotToast = null },
            onEnterPip = {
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
            onToggleLock = {
                screenLocked = !screenLocked
                if (screenLocked) {
                    activeSheet = null
                }
                controlsVisible = true
                interactionTick++
            },
        )

        // 6. 顶部无框透明栏：返回 - 第几季第几集 - 集标题 | 最右：旋转屏幕 - 省略号（系统栏强锁可见时自动避让防裁剪）
        AnimatedVisibility(
            visible = !isInPipMode && controlsVisible && !screenLocked && activeSheet == null,
            enter = fadeIn(tween(150, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(160, easing = FastOutSlowInEasing)) { -it / 3 },
            exit = fadeOut(tween(120, easing = FastOutLinearInEasing)) +
                slideOutVertically(tween(120, easing = FastOutLinearInEasing)) { -it / 3 },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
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
                showRotateButton = formFactor != DeviceFormFactor.CAR,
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
        // 自动避让车机常驻底部/侧边导航栏与异形屏，全屏沉浸隐藏系统栏时自动归零不留黑边
        AnimatedVisibility(
            visible = !isInPipMode && controlsVisible && !screenLocked && activeSheet == null,
            enter = fadeIn(tween(150, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(160, easing = FastOutSlowInEasing)) { it / 3 },
            exit = fadeOut(tween(120, easing = FastOutLinearInEasing)) +
                slideOutVertically(tween(120, easing = FastOutLinearInEasing)) { it / 3 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .displayCutoutPadding(),
        ) {
            val activeQualityShort = remember(qualityBundle.options, activeQualityId) {
                qualityBundle.options.firstOrNull { it.id == activeQualityId }?.shortLabel ?: "原画"
            }
            val isFnVod = activePlayInfo != null && activePlayInfo?.isLive != true && activeDirectRequest == null
            val skipRanges = remember(state.durationSec, skipConfig) {
                computeSkipRanges(state.durationSec, skipConfig)
            }
            PlayerBottomPanel(
                positionFlow = controller.playbackPositionSec,
                durationSec = state.durationSec,
                isPlaying = state.isPlaying,
                speed = state.speed,
                shaderPreset = state.shaderPreset,
                danmakuEnabled = danmakuConfig.enabled,
                skipActive = skipConfig.isActive,
                introRange = skipRanges.introRange,
                outroRange = skipRanges.outroRange,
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
                .systemBarsPadding()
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
                            val resumePos = controller.currentPositionSec.coerceAtLeast(0.0)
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
                                        runtimeFallbackTriedKey = null
                                        if (info.transcodePlayLink.isNotBlank()) {
                                            activeTranscodePlayLink = info.transcodePlayLink
                                        }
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
                                                mimeType = info.mimeType,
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
                            val resumePos = controller.currentPositionSec.coerceAtLeast(0.0)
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
                                            mimeType = info.mimeType,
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
                                                mimeType = com.anibox.core.network.FnStreamRoutingPolicy.MIME_HLS,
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
