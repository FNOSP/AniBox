package com.anibox.core.player

import android.content.Context
import android.os.Build
import android.system.Os
import android.util.Log
import android.view.Surface
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.MobilePlayTracer
import com.anibox.core.model.MpvMediaStats
import com.anibox.core.model.MpvTrack
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.model.VideoAspectMode
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class PlayerUiState(
    val isReady: Boolean = false,
    val isLoading: Boolean = false,
    val isBuffering: Boolean = false,
    val isPlaying: Boolean = false,
    val eofReached: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val speed: Double = 1.0,
    val aspectMode: VideoAspectMode = VideoAspectMode.FIT,
    val audioTracks: List<MpvTrack> = emptyList(),
    val subtitleTracks: List<MpvTrack> = emptyList(),
    val currentAid: Int = -1,
    val currentSid: Int = -1,
    val subtitleScale: Float = 1.18f,
    val subtitleDelaySec: Double = 0.0,
    val subtitleColorPreset: String = "default",
    val backend: MpvRenderBackend = MpvRenderBackend.OPENGL,
    val shaderPreset: ShaderPreset = ShaderPreset.OFF,
    val shaderDeblurEnabled: Boolean = false,
    val hwdecCurrent: String = "",
    val debandEnabled: Boolean = false,
    val frameInterpolationEnabled: Boolean = false,
    val dynamicRangePolicy: String = "auto", // auto | soft_tm | passthrough
    val toneMapping: String = "auto",
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val gamma: Int = 0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val videoFps: Float = 0f,
    val isDolbyVision: Boolean = false,
    val audioPassthroughEnabled: Boolean = false,
    val activeEngine: PlaybackEngineMode = PlaybackEngineMode.MPV,
    val preferredEngineMode: PlaybackEngineMode = PlaybackEngineMode.AUTO,
    val fallbackNotice: String? = null,
    val fallbackNoticeTick: Int = 0,
    val lastLog: String = "",
    val error: String? = null,
) {
    val isPortraitVideo: Boolean
        get() = videoWidth > 0 && videoHeight > 0 && videoHeight > videoWidth
}

/**
 * libmpv 1.0.0 播放器核心控制器（含完整 fontconfig / libass 字幕后端、精准断点续播、音轨/字幕切换与 Anime4K）。
 */
class MpvPlayerController(
    context: Context,
    private val isTv: Boolean = false,
) {
    private val appContext = context.applicationContext
    private val shaderDir: File by lazy { ShaderInstaller.ensureInstalled(appContext) }
    private val fontInfo by lazy { SubtitleFontProvider.ensureFontReady(appContext) }
    val subtitleFontFamily: String get() = fontInfo.fontFamily

    private var mpv: MPVLib? = null
    private var currentSurface: Surface? = null
    @Volatile
    private var lastSurfaceWidth: Int = 0
    @Volatile
    private var lastSurfaceHeight: Int = 0
    private var pendingRequest: PlaybackRequest? = null
    @Volatile
    private var currentRequest: PlaybackRequest? = null
    @Volatile
    private var tlsRetryAttempted: Boolean = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingRetryRunnable: Runnable? = null
    private var videoWatchdogRunnable: Runnable? = null
    private var avSyncWatchdogRunnable: Runnable? = null
    @Volatile
    private var avSyncDriftStreak: Int = 0
    @Volatile
    private var avSyncResyncCountForFile: Int = 0
    @Volatile
    private var avSyncTelemetryLoggedForFile: Boolean = false
    @Volatile
    private var avSyncHwFallbackTriedForFile: Boolean = false
    @Volatile
    private var lastAvSyncResyncElapsedMs: Long = 0L
    @Volatile
    private var pausedBySurfaceDetach: Boolean = false
    @Volatile
    private var allowBackgroundAudio: Boolean = false
    @Volatile
    private var softDecodeFallbackTried: Boolean = false
    @Volatile
    private var legacyVoFallbackTried: Boolean = false
    @Volatile
    private var forcedLegacyBackend: Boolean = false
    @Volatile
    private var pendingResumeSec: Double = 0.0
    @Volatile
    private var loadedCurrentFile: Boolean = false
    @Volatile
    private var stopRequested: Boolean = false
    @Volatile
    private var playerActive: Boolean = false
    @Volatile
    private var pausedWaitingSurface: Boolean = false
    private val playbackGen = AtomicLong(0L)
    @Volatile
    private var preferredHwdec: String = "mediacodec-copy"
    @Volatile
    private var preferredEngineMode: PlaybackEngineMode =
        if (PlayerEngineCapabilities.isLibmpvSupported) PlaybackEngineMode.AUTO else PlaybackEngineMode.EXOPLAYER
    @Volatile
    private var activeEngine: PlaybackEngineMode =
        if (PlayerEngineCapabilities.isLibmpvSupported) PlaybackEngineMode.MPV else PlaybackEngineMode.EXOPLAYER
    @Volatile
    private var skipExoForCurrentLoad: Boolean = false
    @Volatile
    private var mpvAutoFallbackToExoTried: Boolean = false
    @Volatile
    private var preferredSubtitleScale: Float = 1.18f
    @Volatile
    private var audioPassthroughEnabled: Boolean = false

    private val exoEngine = ExoPlayerEngine(
        context = appContext,
        onStateSnapshot = { snap ->
            if (activeEngine != PlaybackEngineMode.EXOPLAYER) return@ExoPlayerEngine
            val cur = _state.value
            val next = cur.copy(
                isReady = true,
                isLoading = snap.isLoading,
                isBuffering = snap.isBuffering,
                isPlaying = snap.isPlaying,
                eofReached = snap.eofReached,
                durationSec = snap.durationSec,
                speed = snap.speed,
                audioTracks = snap.audioTracks,
                subtitleTracks = snap.subtitleTracks,
                currentAid = snap.currentAid,
                currentSid = snap.currentSid,
                videoWidth = snap.videoWidth,
                videoHeight = snap.videoHeight,
                videoFps = snap.videoFps,
                isDolbyVision = snap.isDolbyVision,
                audioPassthroughEnabled = audioPassthroughEnabled,
                hwdecCurrent = snap.hwdecCurrent,
                activeEngine = PlaybackEngineMode.EXOPLAYER,
                preferredEngineMode = preferredEngineMode,
                error = snap.error,
            )
            if (next != cur) {
                _state.value = next
            }
        },
        onFallbackToMpv = { req, resumeSec, reason ->
            if (!playerActive) return@ExoPlayerEngine
            if (!PlayerEngineCapabilities.isLibmpvSupported) {
                Log.w(TAG, "ExoPlayer fallback skipped on API ${Build.VERSION.SDK_INT}: $reason")
                _state.value = _state.value.copy(
                    isLoading = false,
                    isBuffering = false,
                    isPlaying = false,
                    error = "播放失败：$reason（${PlayerEngineCapabilities.unavailableReason()}）",
                )
                return@ExoPlayerEngine
            }
            Log.w(TAG, "ExoPlayer fallback to libmpv software decode: $reason")
            activeEngine = PlaybackEngineMode.MPV
            _exoSubtitleCues.value = emptyList()
            skipExoForCurrentLoad = true
            // ExoPlayer 硬解异常或音画滞后回退时，同步强制 libmpv 使用 FFmpeg 多线程软解，避免落回同一故障硬解器
            forceSoftForSyncFallback = true
            _state.value = _state.value.copy(activeEngine = PlaybackEngineMode.MPV)
            emitFallbackNotice("直通内核已自动切换 libmpv 精准同步播放")
            val retryReq = if (resumeSec > 0.5) req.copy(startPositionSec = resumeSec) else req
            currentSurface?.let { s ->
                mpv?.attachSurface(s)
                mpv?.setPropertyString("vo", _state.value.backend.vo)
                mpv?.setPropertyString("force-window", "yes")
            }
            loadInternal(retryReq, deferStartSeek = true, isRetry = true)
        },
        onPositionTick = { posSec, _ ->
            if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
                updatePlaybackPosition(posSec, forceEmit = false)
            }
        },
        onSubtitleCues = { cues ->
            if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
                _exoSubtitleCues.value = cues
            }
        },
    )
    @Volatile
    private var lastAddedExternalSid: Int = -1
    @Volatile
    private var lastAddedExternalAssPath: String? = null
    private val assStyleLock = Any()
    private var lastAppliedAssStyleOverrides: String = ""
    private val pendingAssScaleRechecks = mutableListOf<Runnable>()
    @Volatile
    private var autoSoftForColorSpace: Boolean = false
    @Volatile
    private var forceSoftForSyncFallback: Boolean = false
    @Volatile
    private var isCurrentDuanjuStream: Boolean = false
    @Volatile
    private var userLockedHwdecForCurrentFile: Boolean = false
    @Volatile
    private var currentRequestHintsDv: Boolean = false
    @Volatile
    private var currentRequestHintsHdr: Boolean = false
    @Volatile
    private var awaitingNewStartFile: Boolean = false
    private val recentErrorLogs = java.util.ArrayDeque<String>()

    private fun recordErrorLog(entry: String) {
        synchronized(recentErrorLogs) {
            if (recentErrorLogs.size >= 8) {
                recentErrorLogs.removeFirst()
            }
            recentErrorLogs.addLast(entry)
        }
    }

    private fun clearErrorLogs() {
        synchronized(recentErrorLogs) {
            recentErrorLogs.clear()
        }
    }

    private fun snapshotErrorLogs(): List<String> = synchronized(recentErrorLogs) {
        recentErrorLogs.toList()
    }

    private fun resolveEffectiveErrorLog(fallback: String): String {
        val logs = snapshotErrorLogs()
        val specific = logs.lastOrNull {
            !it.contains("avformat_open_input() failed", ignoreCase = true)
        }
        return specific ?: logs.lastOrNull() ?: fallback
    }

    fun currentGeneration(): Long = playbackGen.get()

    private val _state = MutableStateFlow(
        PlayerUiState(
            backend = MpvRenderBackend.detectPreferred(appContext),
            shaderPreset = ShaderPreset.OFF,
            activeEngine = if (PlayerEngineCapabilities.isLibmpvSupported) {
                PlaybackEngineMode.MPV
            } else {
                PlaybackEngineMode.EXOPLAYER
            },
            preferredEngineMode = if (PlayerEngineCapabilities.isLibmpvSupported) {
                PlaybackEngineMode.AUTO
            } else {
                PlaybackEngineMode.EXOPLAYER
            },
        )
    )
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val _exoSubtitleCues = MutableStateFlow<List<String>>(emptyList())
    /** ExoPlayer 直通模式下的实时文字字幕行（供 TV/手机叠加字幕层显示）。 */
    val exoSubtitleCues: StateFlow<List<String>> = _exoSubtitleCues.asStateFlow()

    private val _playbackPositionSec = MutableStateFlow(0.0)
    /** 高频播放进度流（200ms 节流），由进度条/弹幕/片头跳过单独订阅，避免驱动整棵播放器 UI 树高频重组。 */
    val playbackPositionSec: StateFlow<Double> = _playbackPositionSec.asStateFlow()

    /** 无节流的最新播放秒数，供手势起手、退出进度上报、切引擎等即时读取。 */
    @Volatile
    var currentPositionSec: Double = 0.0
        private set

    @Volatile
    private var lastPositionEmitElapsedMs: Long = 0L

    private fun updatePlaybackPosition(posSec: Double, forceEmit: Boolean = false) {
        val clamped = posSec.coerceAtLeast(0.0)
        currentPositionSec = clamped
        val now = android.os.SystemClock.elapsedRealtime()
        val delta = kotlin.math.abs(clamped - _playbackPositionSec.value)
        if (forceEmit || now - lastPositionEmitElapsedMs >= 200L || delta >= 0.8) {
            lastPositionEmitElapsedMs = now
            _playbackPositionSec.value = clamped
        }
    }

    private val eventObserver: MPVLib.EventObserver by lazy {
        object : MPVLib.EventObserver {
        override fun event(eventId: Int) {
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_START_FILE -> {
                    awaitingNewStartFile = false
                }

                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                    awaitingNewStartFile = false
                    if (!playerActive && currentSurface == null) {
                        // 仅在播放器已显式退出且无 Surface 时才拦截停止，避免新进播时 Surface 尚未回调就误杀新视频
                        stop()
                        return
                    }
                    loadedCurrentFile = true
                    val resumeTarget = pendingResumeSec
                    pendingResumeSec = 0.0
                    if (resumeTarget > 0.5) {
                        val currentPos = runCatching { mpv?.getPropertyDouble("time-pos") }.getOrNull() ?: 0.0
                        if (kotlin.math.abs(currentPos - resumeTarget) > 2.0) {
                            runCatching {
                                mpv?.command(arrayOf("seek", resumeTarget.toString(), "absolute"))
                            }
                        }
                    }
                    if (currentSurface == null && playerActive) {
                        // Surface 尚在创建中，先暂挂等待 attachSurface 后立即恢复出画
                        pausedWaitingSurface = true
                        runCatching { mpv?.setPropertyBoolean("pause", true) }
                    } else if (playerActive && !stopRequested) {
                        // keep-open=yes 播完片尾会自动把 pause 锁为 true，且 loadfile 前设 pause=false 会被 mpv 弹回；
                        // 新文件加载完成后必须显式解除暂停，确保自动切下一集无需手动点播放即可起播。
                        pausedWaitingSurface = false
                        runCatching { mpv?.setPropertyBoolean("pause", false) }
                    }
                    refreshTracks()
                    refreshVideoDimensions()
                    bypassHeavyShaderOn4kIfNeeded()
                    reapplyVisualAdjustmentsToMpv()
                    checkAndHandleDolbyVision()
                    scheduleVideoWatchdog(playbackGen.get())
                    scheduleAvSyncWatchdog(playbackGen.get())
                    MobilePlayTracer.log(
                        "MPV",
                        "FILE_LOADED surface=${currentSurface != null} w=${_state.value.videoWidth} h=${_state.value.videoHeight} hwdec=${mpv?.getPropertyString("hwdec-current").orEmpty()}",
                    )
                    _state.value = _state.value.copy(
                        isLoading = false,
                        isBuffering = false,
                        eofReached = false,
                        isPlaying = !(mpv?.getPropertyBoolean("pause") ?: false),
                        error = null,
                        hwdecCurrent = mpv?.getPropertyString("hwdec-current").orEmpty(),
                    )
                }

                MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> {
                    refreshVideoDimensions()
                    if (_state.value.videoWidth > 0 && _state.value.videoHeight > 0) {
                        cancelVideoWatchdog()
                    }
                    checkAndHandleDolbyVision()
                }

                MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                    refreshVideoDimensions()
                    checkAndHandleDolbyVision()
                    syncAssSubtitleScaling()
                    _state.value = _state.value.copy(
                        isLoading = false,
                        isBuffering = false,
                        hwdecCurrent = mpv?.getPropertyString("hwdec-current").orEmpty(),
                    )
                }

                MPVLib.MpvEvent.MPV_EVENT_END_FILE -> {
                    // loadfile ... replace 切换码率/版本/集数时，libmpv 会先为旧流发一次 END_FILE，再为新流发 START_FILE；
                    // 在新流 START_FILE 到达前收到的 END_FILE 属于旧流正常替换，绝不能误判为新流加载失败。
                    if (awaitingNewStartFile) {
                        return
                    }
                    val wasLoading = _state.value.isLoading
                    val failedBeforeLoad = !loadedCurrentFile && !stopRequested && wasLoading
                    val last = _state.value.lastLog
                    val errorLogs = snapshotErrorLogs()
                    val effectiveErr = resolveEffectiveErrorLog(last)
                    MobilePlayTracer.log(
                        "MPV",
                        "END_FILE loaded=$loadedCurrentFile wasLoading=$wasLoading stop=$stopRequested lastLog=$last effectiveErr=$effectiveErr",
                    )
                    val retryReq = currentRequest
                    val isGenericOpenFailed = errorLogs.any {
                        it.contains("avformat_open_input() failed", ignoreCase = true)
                    } || last.contains("avformat_open_input() failed", ignoreCase = true)
                    val isTransientTlsError = failedBeforeLoad && errorLogs.plus(last).any { msg ->
                        msg.contains("mbedtls", ignoreCase = true) ||
                            msg.contains("tls:", ignoreCase = true) ||
                            msg.contains("ssl", ignoreCase = true) ||
                            msg.contains("Connection reset", ignoreCase = true) ||
                            msg.contains("End of file", ignoreCase = true)
                    }
                    val shouldRetryWithDeferSeek = failedBeforeLoad &&
                        isGenericOpenFailed &&
                        retryReq != null &&
                        retryReq.startPositionSec > 0.5
                    if ((isTransientTlsError || shouldRetryWithDeferSeek) && !tlsRetryAttempted && retryReq != null && playerActive) {
                        // STRM / 网盘 HTTPS 直链在切版本或带 start 续播建连时，上游 CDN 偶发提前关闭 TLS 连接或拒绝开播 Range；
                        // 退避 350ms 后自动重试一次，且改由 FILE_LOADED 后再 seek，避免开播阶段连续 Range 触发断连。
                        tlsRetryAttempted = true
                        val retryGen = playbackGen.get()
                        Log.w(TAG, "Transient open/TLS error before load (effective=$effectiveErr), scheduling automatic retry...")
                        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        val runnable = Runnable {
                            if (playbackGen.get() == retryGen && playerActive && !stopRequested) {
                                loadInternal(retryReq, deferStartSeek = true, isRetry = true)
                            }
                        }
                        pendingRetryRunnable = runnable
                        mainHandler.postDelayed(runnable, 350L)
                        return
                    }
                    // 自动模式下若 libmpv 首帧打开外链流失败（例如采集站 HLS m3u8 握手或协议限制），
                    // 自动无感切至 ExoPlayer 直通重试一次，避免用户卡在报错框手动切换内核。
                    if (failedBeforeLoad &&
                        preferredEngineMode == PlaybackEngineMode.AUTO &&
                        !skipExoForCurrentLoad &&
                        !mpvAutoFallbackToExoTried &&
                        retryReq != null &&
                        playerActive &&
                        !stopRequested
                    ) {
                        mpvAutoFallbackToExoTried = true
                        val fallbackGen = playbackGen.get()
                        Log.w(TAG, "libmpv failed before load ($effectiveErr), auto-falling back to ExoPlayer...")
                        emitFallbackNotice("libmpv 打开失败，已自动切换 ExoPlayer 直通重试")
                        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        val runnable = Runnable {
                            if (playbackGen.get() == fallbackGen && playerActive && !stopRequested) {
                                loadWithExoDirect(retryReq, deferStartSeek = true, allowFallbackToMpv = false)
                            }
                        }
                        pendingRetryRunnable = runnable
                        mainHandler.post(runnable)
                        return
                    }
                    val errMsg = if (failedBeforeLoad) {
                        when {
                            effectiveErr.contains("Failed to recognize file format", ignoreCase = true) ->
                                "无法识别媒体格式，该播放源可能已失效"
                            effectiveErr.contains("timeout", ignoreCase = true) ->
                                "连接视频流超时，请稍后重试"
                            effectiveErr.isNotBlank() -> "播放失败：$effectiveErr"
                            else -> "视频流加载失败，请检查线路或网络"
                        }
                    } else {
                        _state.value.error
                    }
                    if (failedBeforeLoad && !errMsg.isNullOrBlank()) {
                        AppErrorReporter.report(
                            category = "播放器",
                            summary = errMsg,
                            detail = buildString {
                                retryReq?.let {
                                    appendLine("URL: ${MobilePlayTracer.briefUrl(it.url)}")
                                    appendLine("Title: ${it.title}")
                                    appendLine("StartPos: ${it.startPositionSec}s  Retried: $tlsRetryAttempted")
                                }
                                appendLine("Backend: ${_state.value.backend.displayName}  Hwdec: ${mpv?.getPropertyString("hwdec-current").orEmpty()}")
                                if (errorLogs.isNotEmpty()) {
                                    appendLine("--- MPV Errors ---")
                                    errorLogs.forEach { appendLine(it) }
                                }
                            },
                        )
                    }
                    _state.value = _state.value.copy(
                        isLoading = false,
                        isBuffering = false,
                        isPlaying = false,
                        error = errMsg,
                    )
                }
            }
        }

        override fun eventProperty(property: String) = Unit

        override fun eventProperty(property: String, value: Long) {
            when (property) {
                "video-out-params/dw", "video-out-params/dh" -> refreshVideoDimensions()
            }
        }

        override fun eventProperty(property: String, value: Double) {
            when (property) {
                "time-pos" -> updatePlaybackPosition(value, forceEmit = false)
                "duration" -> if (kotlin.math.abs(_state.value.durationSec - value) > 0.05) {
                    _state.value = _state.value.copy(durationSec = value)
                }
                "speed" -> if (_state.value.speed != value) {
                    _state.value = _state.value.copy(speed = value)
                }
                "container-fps" -> if (value > 1.0 && kotlin.math.abs(_state.value.videoFps - value.toFloat()) > 0.05f) {
                    _state.value = _state.value.copy(videoFps = value.toFloat())
                }
            }
        }

        override fun eventProperty(property: String, value: Boolean) {
            when (property) {
                "pause" -> _state.value = _state.value.copy(isPlaying = !value)
                "paused-for-cache" -> _state.value = _state.value.copy(isBuffering = value)
                "eof-reached" -> _state.value = _state.value.copy(eofReached = value)
            }
        }

        override fun eventProperty(property: String, value: String) {
            when (property) {
                "hwdec-current" -> _state.value = _state.value.copy(hwdecCurrent = value)
                "sid" -> {
                    syncAssSubtitleScaling()
                    scheduleAssScaleRechecks()
                }
                "sub-ass-extradata" -> syncAssSubtitleScaling(extradataOverride = value)
                "video-params/colormatrix",
                "video-params/gamma",
                "video-params/primaries",
                "video-params/pixelformat",
                "video-params/hw-pixelformat",
                "video-format",
                -> checkAndHandleDolbyVision()
            }
        }
        }
    }

    private val logObserver: MPVLib.LogObserver by lazy {
        object : MPVLib.LogObserver {
        override fun logMessage(prefix: String, level: Int, text: String) {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return
            if (level <= MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR) {
                val entry = "[$prefix] $trimmed"
                Log.e(TAG, entry)
                MobilePlayTracer.log("MPV-E", entry)
                recordErrorLog(entry)
                _state.value = _state.value.copy(lastLog = entry)
            } else if (level <= MPVLib.MpvLogLevel.MPV_LOG_LEVEL_WARN) {
                Log.w(TAG, "[$prefix] $trimmed")
                MobilePlayTracer.log("MPV-W", "[$prefix] $trimmed")
            }
        }
        }
    }

    fun initialize(backend: MpvRenderBackend = _state.value.backend) {
        if (!PlayerEngineCapabilities.isLibmpvSupported) {
            Log.i(TAG, "skip libmpv init on API ${Build.VERSION.SDK_INT} (< 26), locked to ExoPlayer")
            return
        }
        if (mpv != null) return
        val effectiveBackend = if (forcedLegacyBackend) MpvRenderBackend.OPENGL_LEGACY else backend
        val budget = PlaybackBudget.resolve(
            context = appContext,
            isSoftwareDecode = preferredHwdec.equals("no", ignoreCase = true),
        )
        Log.i(
            TAG,
            "init mpv backend=${effectiveBackend.displayName} ram=${String.format(java.util.Locale.US, "%.1fGB", budget.totalRamGb)} demuxerMax=${budget.maxMiB}MiB readahead=${budget.readaheadSecs}s",
        )
        runCatching {
            Os.setenv("FONTCONFIG_FILE", fontInfo.fontsConf.absolutePath, true)
            Os.setenv("FONTCONFIG_PATH", fontInfo.configDir.absolutePath, true)
        }
        val instance = MPVLib.create(appContext) ?: error("MPVLib.create returned null")
        instance.setOptionString("config", "no")
        instance.setOptionString("config-dir", fontInfo.configDir.absolutePath)
        instance.setOptionString("sub-fonts-dir", fontInfo.fontsDir.absolutePath)
        instance.setOptionString("sub-font", fontInfo.fontFamily)
        instance.setOptionString("sub-font-provider", "fontconfig")
        instance.setOptionString("sub-visibility", "yes")
        // 使用 scale 模式：保留 ASS 原生字体/配色/特效且跳过 \pos 绝对定位，同时允许 sub-scale 与 Margin 覆盖生效
        instance.setOptionString("sub-ass-override", "scale")
        // SRT / 纯文本字幕默认字号放大并加强描边与阴影；ASS 由 sub-scale + 每样式 Margin 等比缩放控制
        instance.setOptionString("sub-font-size", "64")
        instance.setOptionString("sub-scale", String.format(java.util.Locale.US, "%.2f", preferredSubtitleScale))
        instance.setOptionString("sub-bold", "yes")
        instance.setOptionString("sub-border-size", "2.6")
        instance.setOptionString("sub-shadow-offset", "1.5")
        instance.setOptionString("sub-margin-y", "34")
        instance.setOptionString("embeddedfonts", "yes")
        instance.setOptionString("blend-subtitles", "yes")
        // profile=fast 必须在自定义渲染/HDR 参数之前应用，避免覆盖 tone-mapping / fbo-format 等设置
        instance.setOptionString("profile", "fast")
        instance.setOptionString("osd-level", "0")
        instance.setOptionString("vo", effectiveBackend.vo)
        instance.setOptionString("gpu-context", "android")
        instance.setOptionString("gpu-api", effectiveBackend.gpuApi)
        // 默认 8bit FBO 减轻普通 SDR 短剧/片源 mediacodec-copy 带宽开销；检测到 HDR/10bit/DV 时自动升至 rgba16f
        instance.setOptionString("fbo-format", "rgba8")
        instance.setOptionString("tone-mapping", "bt.2446a")
        // Android OpenGL ES 下关闭动态 compute-peak 并禁用 EGL colorspace 直通，由 libplacebo 统一完成 DV/HDR 色调映射，防止发绿/偏色
        instance.setOptionString("hdr-compute-peak", "no")
        instance.setOptionString("gamut-mapping-mode", "perceptual")
        instance.setOptionString("target-colorspace-hint", "no")
        instance.setOptionString("opengl-pbo", "no")
        instance.setOptionString("hwdec", normalizeHwdecForGpuNext(preferredHwdec))
        instance.setOptionString("hwdec-codecs", "all")
        // 音频输出与时钟同步策略统一由 MpvSyncProfile 提供：
        // - 优先 AudioTrack（失败回退 OpenSL ES），给予 0.5s 软缓冲避免起播首帧即触发 AudioTrack underrun 重启；
        // - 启用 autosync=30 平滑吸收 Android AudioFlinger / 蓝牙 / HDMI 延迟上报抖动；
        // - 采用官方推荐 framedrop=vo，禁用 decoder+vo 启发式丢解码帧破坏 PTS 连续性。
        val initSync = MpvSyncProfile.resolve(
            isLive = false,
            isDuanju = false,
            frameInterpolationEnabled = _state.value.frameInterpolationEnabled,
        )
        instance.setOptionString("ao", initSync.audioOutput)
        instance.setOptionString("video-sync", initSync.videoSync)
        instance.setOptionString("initial-audio-sync", initSync.initialAudioSync)
        instance.setOptionString("audio-stream-silence", initSync.audioStreamSilence)
        instance.setOptionString("hr-seek-framedrop", initSync.hrSeekFramedrop)
        // 自动多线程 FFmpeg 软解，保障 4K 杜比视界 / HDR10 / 10bit 软解流畅播放
        instance.setOptionString("vd-lavc-threads", "0")
        instance.setOptionString("framedrop", initSync.framedrop)
        instance.setOptionString("audio-buffer", initSync.audioBufferSec)
        instance.setOptionString("autosync", initSync.autosync)
        instance.setOptionString("correct-downscaling", "no")
        instance.setOptionString("sigmoid-upscaling", "no")
        instance.setOptionString("keep-open", "yes")
        instance.setOptionString("cache", "yes")
        instance.setOptionString("demuxer-max-bytes", budget.maxBytes.toString())
        instance.setOptionString("demuxer-max-back-bytes", budget.maxBackBytes.toString())
        instance.setOptionString("demuxer-readahead-secs", budget.readaheadSecs.toString())
        instance.setOptionString("cache-pause-wait", "0.5")
        instance.setOptionString("network-timeout", "20")
        // multiple_requests=0 禁止 FFmpeg 复用可能已被 STRM/网盘 CDN 关闭的 HTTPS 持久连接，避免 mbedtls_ssl_read -0x0
        instance.setOptionString(
            "stream-lavf-o",
            "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5,multiple_requests=0",
        )
        instance.setOptionString("sub-auto", "fuzzy")
        instance.setOptionString("tls-verify", "no")
        instance.setOptionString("ytdl", "no")

        val initialChain = ShaderChainBuilder.buildChain(
            shaderDir = shaderDir,
            preset = _state.value.shaderPreset,
            appendDeblur = _state.value.shaderDeblurEnabled,
        )
        if (initialChain.isNotEmpty()) {
            instance.setOptionString("glsl-shaders", initialChain)
        }

        instance.init()
        instance.addObserver(eventObserver)
        instance.addLogObserver(logObserver)
        instance.observeProperty("time-pos", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("duration", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("speed", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("hwdec-current", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("video-out-params/dw", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("video-out-params/dh", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("video-params/colormatrix", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("video-params/gamma", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("video-params/primaries", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("video-params/pixelformat", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("video-params/hw-pixelformat", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("video-format", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("container-fps", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("sid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("sub-ass-extradata", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        if (audioPassthroughEnabled) {
            runCatching { instance.setPropertyString("audio-spdif", SPDIF_CODECS) }
        }

        synchronized(assStyleLock) {
            lastAppliedAssStyleOverrides = ""
        }
        lastAddedExternalAssPath = null
        mpv = instance
        _state.value = _state.value.copy(isReady = true, backend = effectiveBackend, error = null)

        currentSurface?.let { instance.attachSurface(it) }
        pendingRequest?.let {
            pendingRequest = null
            load(it)
        }
    }

    fun attachSurface(surface: Surface, width: Int = 0, height: Int = 0) {
        currentSurface = surface
        if (width > 0 && height > 0) {
            lastSurfaceWidth = width
            lastSurfaceHeight = height
        }
        if (!PlayerEngineCapabilities.isLibmpvSupported || activeEngine == PlaybackEngineMode.EXOPLAYER) {
            activeEngine = PlaybackEngineMode.EXOPLAYER
            exoEngine.attachSurface(surface)
            return
        }
        val instance = mpv ?: run {
            initialize()
            mpv
        } ?: return
        instance.attachSurface(surface)
        if (lastSurfaceWidth > 0 && lastSurfaceHeight > 0) {
            runCatching {
                instance.setPropertyString("android-surface-size", "${lastSurfaceWidth}x${lastSurfaceHeight}")
            }
        }
        instance.setPropertyString("vo", _state.value.backend.vo)
        instance.setPropertyString("force-window", "yes")
        reapplyVisualAdjustmentsToMpv()
        if ((pausedWaitingSurface || pausedBySurfaceDetach) && playerActive && !stopRequested) {
            val needResync = pausedBySurfaceDetach && loadedCurrentFile
            pausedWaitingSurface = false
            pausedBySurfaceDetach = false
            if (needResync) {
                // 横竖屏旋转或 Surface 重建后即时精准重对齐音画时间戳，使用 exact 避免关键帧回跳
                runCatching { instance.command(arrayOf("seek", "0", "relative+exact")) }
            }
            runCatching { instance.setPropertyBoolean("pause", false) }
        }
    }

    fun setBackgroundAudioEnabled(enabled: Boolean) {
        allowBackgroundAudio = enabled
    }

    /**
     * 同步 Android SurfaceView 真实像素尺寸给 libmpv：
     * 进入/退出画中画（PiP）、横竖屏旋转或分屏缩放时 Surface 不一定会重建，
     * 必须在 surfaceChanged 中更新 android-surface-size，否则 gpu-next 视口会停留在旧尺寸导致画面拉伸/裁切。
     */
    fun setSurfaceSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        lastSurfaceWidth = width
        lastSurfaceHeight = height
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) return
        val instance = mpv ?: return
        runCatching {
            instance.setPropertyString("android-surface-size", "${width}x${height}")
        }
        if (_state.value.aspectMode == VideoAspectMode.STRETCH) {
            applyAspectModeToMpv(VideoAspectMode.STRETCH)
        }
    }

    /**
     * 退出小窗（PiP）返回全屏或窗口尺寸突变后，同步最新 Surface 尺寸并重放当前画面比例参数，
     * 强制 libmpv VO 重新计算输出视口，避免必须手动切换画面比例才能恢复正常。
     */
    fun reapplyViewportAfterResize(width: Int = 0, height: Int = 0) {
        val targetW = if (width > 0) width else lastSurfaceWidth
        val targetH = if (height > 0) height else lastSurfaceHeight
        if (targetW > 0 && targetH > 0) {
            setSurfaceSize(targetW, targetH)
        }
        setAspectMode(_state.value.aspectMode)
    }

    fun detachSurface() {
        currentSurface = null
        exoEngine.detachSurface()
        mpv?.let {
            if (activeEngine == PlaybackEngineMode.MPV && playerActive && !stopRequested && !allowBackgroundAudio) {
                val isPausedNow = runCatching { it.getPropertyBoolean("pause") }.getOrNull() ?: true
                if (!isPausedNow) {
                    pausedBySurfaceDetach = true
                    runCatching { it.setPropertyBoolean("pause", true) }
                }
            }
            it.setPropertyString("vo", "null")
            it.setPropertyString("force-window", "no")
            it.detachSurface()
        }
    }

    fun setPreferredEngineMode(mode: PlaybackEngineMode) {
        val resolved = PlayerEngineCapabilities.resolveEffectiveMode(mode)
        preferredEngineMode = resolved
        _state.value = _state.value.copy(preferredEngineMode = resolved)
    }

    /**
     * HDMI 音频源码透传开关（功放/回音壁 AC3/EAC3/DTS/TrueHD 直通）：
     * - libmpv：动态设置 `audio-spdif`；
     * - ExoPlayer：同步启用直通偏好。
     */
    fun setAudioPassthrough(enabled: Boolean) {
        audioPassthroughEnabled = enabled
        exoEngine.setAudioPassthrough(enabled)
        runCatching {
            mpv?.setPropertyString("audio-spdif", if (enabled) SPDIF_CODECS else "")
        }
        _state.value = _state.value.copy(audioPassthroughEnabled = enabled)
    }

    /** 在播放过程中手动切换播放内核（libmpv / ExoPlayer 直通），保留当前播放进度 */
    fun switchEngine(mode: PlaybackEngineMode) {
        if (!PlayerEngineCapabilities.isLibmpvSupported && mode == PlaybackEngineMode.MPV) {
            emitFallbackNotice(PlayerEngineCapabilities.unavailableReason())
            val req = currentRequest ?: return
            val resumePos = currentPositionSec.coerceAtLeast(0.0)
            prepareForSwitch()
            load(req.copy(startPositionSec = resumePos), deferStartSeek = true)
            return
        }
        val effective = PlayerEngineCapabilities.resolveEffectiveMode(mode)
        setPreferredEngineMode(effective)
        val req = currentRequest ?: return
        val resumePos = currentPositionSec.coerceAtLeast(0.0)
        skipExoForCurrentLoad = (effective == PlaybackEngineMode.MPV)
        prepareForSwitch()
        load(req.copy(startPositionSec = resumePos), deferStartSeek = true)
    }

    fun load(request: PlaybackRequest, deferStartSeek: Boolean = false) {
        loadInternal(request, deferStartSeek = deferStartSeek, isRetry = false)
    }

    private fun loadWithExoDirect(
        request: PlaybackRequest,
        deferStartSeek: Boolean,
        allowFallbackToMpv: Boolean,
        preHint: ColorSpacePreHint = inspectRequestColorHints(request),
        tvHdrDirect: Boolean = false,
        tvPassthroughDirect: Boolean = false,
    ) {
        activeEngine = PlaybackEngineMode.EXOPLAYER
        mpv?.let {
            runCatching {
                it.setPropertyBoolean("pause", true)
                it.command(arrayOf("stop"))
                it.setPropertyString("vo", "null")
                it.setPropertyString("force-window", "no")
                it.detachSurface()
            }
        }
        currentSurface?.let { exoEngine.attachSurface(it) }
        _state.value = _state.value.copy(
            activeEngine = PlaybackEngineMode.EXOPLAYER,
            preferredEngineMode = preferredEngineMode,
            isDolbyVision = preHint.isDolbyVision,
            audioPassthroughEnabled = audioPassthroughEnabled,
            isLoading = true,
            error = null,
        )
        if (preferredEngineMode == PlaybackEngineMode.AUTO && allowFallbackToMpv) {
            when {
                preHint.isDolbyVision -> emitFallbackNotice("杜比视界已启用 ExoPlayer 直通硬解")
                tvHdrDirect -> emitFallbackNotice("HDR 视频已自动启用 ExoPlayer 硬件直通")
                tvPassthroughDirect && !request.isLive -> emitFallbackNotice("音频源码透传已启用 ExoPlayer 直通")
            }
        }
        exoEngine.load(
            request = request,
            allowFallback = allowFallbackToMpv,
            deferStartSeek = deferStartSeek,
        )
    }

    private fun loadInternal(
        request: PlaybackRequest,
        deferStartSeek: Boolean,
        isRetry: Boolean,
    ) {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
        playbackGen.incrementAndGet()
        playerActive = true
        pausedWaitingSurface = false
        currentRequest = request
        if (!isRetry) {
            tlsRetryAttempted = false
            skipExoForCurrentLoad = false
            mpvAutoFallbackToExoTried = false
            forceSoftForSyncFallback = false
        }
        val duanjuStream = request.url.contains("/duanju/stream", ignoreCase = true) ||
            request.url.contains("/duanju-api/stream", ignoreCase = true)
        isCurrentDuanjuStream = duanjuStream
        val preHint = inspectRequestColorHints(request)
        val hasAssExternal = request.subtitlePaths.any {
            it.endsWith(".ass", ignoreCase = true) || it.endsWith(".ssa", ignoreCase = true)
        }
        val tvHdrDirect = isTv && preHint.isHdrOr10Bit && request.initialShader == ShaderPreset.OFF && !hasAssExternal
        val tvPassthroughDirect = isTv && audioPassthroughEnabled && request.initialShader == ShaderPreset.OFF && !hasAssExternal
        val libmpvAllowed = PlayerEngineCapabilities.isLibmpvSupported
        val shouldUseExo = !libmpvAllowed || (!skipExoForCurrentLoad && (
            preferredEngineMode == PlaybackEngineMode.EXOPLAYER ||
                (preferredEngineMode == PlaybackEngineMode.AUTO && (
                    preHint.isDolbyVision ||
                        tvHdrDirect ||
                        tvPassthroughDirect ||
                        request.isLive ||
                        (request.preferDirectEngine && request.initialShader == ShaderPreset.OFF)
                    ))
            ))
        val startPos = if (request.isLive) 0.0 else request.startPositionSec.coerceAtLeast(0.0)
        updatePlaybackPosition(startPos, forceEmit = true)
        _state.value = _state.value.copy(videoFps = 0f)
        if (shouldUseExo) {
            loadWithExoDirect(
                request = request,
                deferStartSeek = deferStartSeek,
                allowFallbackToMpv = libmpvAllowed && preferredEngineMode == PlaybackEngineMode.AUTO,
                preHint = preHint,
                tvHdrDirect = tvHdrDirect,
                tvPassthroughDirect = tvPassthroughDirect,
            )
            return
        }
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.stop()
            _exoSubtitleCues.value = emptyList()
            activeEngine = PlaybackEngineMode.MPV
            _state.value = _state.value.copy(activeEngine = PlaybackEngineMode.MPV)
            currentSurface?.let { s ->
                mpv?.attachSurface(s)
            }
        }
        val instance = mpv ?: run {
            pendingRequest = request
            initialize()
            return
        }
        applyShader(request.initialShader)

        // 若此前 Surface 已就绪，确保 vo 已从 null 恢复，避免二次进播或重播黑屏无画面
        if (currentSurface != null) {
            instance.setPropertyString("vo", _state.value.backend.vo)
            instance.setPropertyString("force-window", "yes")
        }

        // 每次加载前重置 HTTP 头，防止上次飞牛内网鉴权头污染 STRM / 外部 CDN 直链；
        // 对未显式指定 UA 的外链（特别是第三方 HLS m3u8 在线源），采用标准桌面浏览器 UA 降低 CDN 拦截概率。
        val defaultUa = if (request.headers.isEmpty()) {
            DEFAULT_BROWSER_USER_AGENT
        } else {
            "AniBox-Mobile/1.0"
        }
        instance.setPropertyString("user-agent", request.userAgent?.takeIf { it.isNotBlank() } ?: defaultUa)
        instance.setPropertyString("referrer", request.referer.orEmpty())
        val safeHeaders = request.headers.entries.mapNotNull { (rawKey, rawVal) ->
            val k = rawKey.trim()
            if (k.isBlank() || k.contains(',') ||
                k.equals("User-Agent", ignoreCase = true) || k.equals("Referer", ignoreCase = true)
            ) {
                return@mapNotNull null
            }
            val cleanedVal = if (k.equals("Cookie", ignoreCase = true) && rawVal.contains(',')) {
                rawVal.split(';')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.contains(',') }
                    .joinToString("; ")
            } else {
                rawVal.trim()
            }
            if (cleanedVal.isBlank() || cleanedVal.contains(',')) null else (k to cleanedVal)
        }
        val headerValue = if (safeHeaders.isNotEmpty()) {
            safeHeaders.joinToString(",") { "${it.first}: ${it.second}" }
        } else {
            ""
        }
        instance.setPropertyString("http-header-fields", headerValue)
        // 直播流、短剧流与点播流统一由 MpvSyncProfile 输出稳健音频缓冲与时钟平滑参数，
        // 兼顾充足 AudioTrack 缓冲余量防 underrun 重启与 autosync=30 抖动平滑吸收。
        val syncProfile = MpvSyncProfile.resolve(
            isLive = request.isLive,
            isDuanju = duanjuStream,
            frameInterpolationEnabled = _state.value.frameInterpolationEnabled,
        )
        instance.setPropertyString("audio-buffer", syncProfile.audioBufferSec)
        instance.setPropertyString("autosync", syncProfile.autosync)
        instance.setPropertyString("initial-audio-sync", syncProfile.initialAudioSync)
        instance.setPropertyString("video-sync", syncProfile.videoSync)
        instance.setPropertyString("framedrop", syncProfile.framedrop)
        if (request.isLive) {
            instance.setPropertyString("demuxer-readahead-secs", "4")
            instance.setPropertyString("cache-pause-wait", "0.2")
            instance.setPropertyString("demuxer-lavf-o", "http_persistent=0")
        } else if (duanjuStream) {
            instance.setPropertyString("demuxer-readahead-secs", "20")
            instance.setPropertyString("cache-pause-wait", "0.25")
            instance.setPropertyString("demuxer-lavf-o", "")
        } else {
            val budget = PlaybackBudget.resolve(
                context = appContext,
                isSoftwareDecode = preferredHwdec.equals("no", ignoreCase = true),
            )
            instance.setPropertyString("demuxer-readahead-secs", budget.readaheadSecs.toString())
            instance.setPropertyString("cache-pause-wait", "0.4")
            instance.setPropertyString("demuxer-lavf-o", "")
        }
        // SDR 普通片源使用 rgba8 降低 mediacodec-copy 带宽占用；HDR/10bit/DV 启用 rgba16f 保色彩精度
        instance.setPropertyString(
            "fbo-format",
            if (preHint.isDolbyVision || preHint.isHdrOr10Bit) "rgba16f" else "rgba8",
        )
        val resumeSec = if (request.isLive) 0.0 else request.startPositionSec.coerceAtLeast(0.0)
        // 仅当 deferStartSeek=true（start=none）时才由 FILE_LOADED 补发 seek；
        // 已设置 start=<sec> 时清零 pendingResumeSec，彻底消除起播双重 seek 打断初始音画对齐。
        pendingResumeSec = MpvSyncProfile.resolvePendingFileLoadedSeekSec(
            isLive = request.isLive,
            deferStartSeek = deferStartSeek,
            startPositionSec = resumeSec,
        )
        instance.setPropertyString(
            "start",
            if (!deferStartSeek && resumeSec > 0.5) resumeSec.toString() else "none",
        )
        loadedCurrentFile = false
        stopRequested = false
        awaitingNewStartFile = true
        avSyncResyncCountForFile = 0
        avSyncTelemetryLoggedForFile = false
        avSyncHwFallbackTriedForFile = false
        clearErrorLogs()
        cancelPendingAssScaleRechecks()
        userLockedHwdecForCurrentFile = false
        lastAddedExternalSid = -1
        lastAddedExternalAssPath = null
        applyAssStyleOverridesIfChanged(instance, "")
        currentRequestHintsDv = preHint.isDolbyVision
        currentRequestHintsHdr = preHint.isHdrOr10Bit
        if ((preHint.isDolbyVision || preHint.isHdrOr10Bit) && preferredHwdec.contains("mediacodec", ignoreCase = true)) {
            // 起播前即识别为杜比视界 / HDR / 10bit：直接先切 FFmpeg 软解，避免 MediaCodec 丢弃 RPU/HDR 元数据导致首帧发绿或退化为 SDR
            autoSoftForColorSpace = true
            Log.i(
                TAG,
                "Pre-load DV/HDR hint detected (dv=${preHint.isDolbyVision} hdr=${preHint.isHdrOr10Bit}), using hwdec=no for accurate libplacebo tone-mapping",
            )
            instance.setPropertyString("hwdec", "no")
        } else if (duanjuStream || forceSoftForSyncFallback) {
            // 红果短剧 16 帧深度 B 帧金字塔 HEVC 在部分硬解（8 帧 DPB）上会产生 600ms~2s 解码延迟与 PTS 错位；
            // 采用 FFmpeg 多线程参考级软解完整支持 16 帧 DPB 重排与 elst 裁剪，死保毫秒级音画同步。
            autoSoftForColorSpace = true
            Log.i(
                TAG,
                "Using FFmpeg multithreaded software decode (hwdec=no) for A/V sync (duanju=$duanjuStream syncFallback=$forceSoftForSyncFallback)",
            )
            instance.setPropertyString("hwdec", "no")
        } else if (autoSoftForColorSpace) {
            autoSoftForColorSpace = false
            instance.setPropertyString("hwdec", normalizeHwdecForGpuNext(preferredHwdec))
        }
        instance.setPropertyBoolean("pause", false)

        _state.value = _state.value.copy(
            isLoading = true,
            isBuffering = false,
            eofReached = false,
            positionSec = resumeSec,
            durationSec = 0.0,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            videoWidth = 0,
            videoHeight = 0,
            isDolbyVision = preHint.isDolbyVision,
            lastLog = "",
            error = null,
        )
        MobilePlayTracer.log(
            "MPV",
            "loadfile url=${MobilePlayTracer.briefUrl(request.url)} ua=${request.userAgent?.take(28).orEmpty()} ref=${request.referer.orEmpty()} hdrKeys=${safeHeaders.map { it.first }} start=$resumeSec deferSeek=$deferStartSeek sync=${syncProfile.audioBufferSec}/${syncProfile.autosync}/${syncProfile.framedrop} surface=${currentSurface != null}",
        )
        instance.command(arrayOf("loadfile", request.url, "replace"))
        // loadfile 之后再次显式解除暂停，避免上一集处于 keep-open 片尾时前置 pause=false 被弹回
        instance.setPropertyBoolean("pause", false)

        request.subtitlePaths.forEach { path ->
            instance.command(arrayOf("sub-add", path, "auto"))
        }
        request.danmakuAssPath?.takeIf { it.isNotBlank() }?.let { path ->
            instance.command(arrayOf("sub-add", path, "select", "Danmaku"))
        }
    }

    fun refreshTracks() {
        val instance = mpv ?: return
        val raw = runCatching { instance.getPropertyString("track-list") }.getOrNull() ?: return
        runCatching {
            val arr = JSONArray(raw)
            val audios = mutableListOf<MpvTrack>()
            val subs = mutableListOf<MpvTrack>()
            var activeAid = -1
            var activeSid = -1
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val type = obj.optString("type")
                val id = obj.optInt("id", -1)
                if (id <= 0) continue
                val selected = obj.optBoolean("selected", false)
                val track = MpvTrack(
                    id = id,
                    type = type,
                    title = obj.optString("title", ""),
                    lang = obj.optString("lang", ""),
                    codec = obj.optString("codec", ""),
                    selected = selected,
                    external = obj.optBoolean("external", false),
                    channels = obj.optInt("demux-channel-count", 0),
                )
                when (type) {
                    "audio" -> {
                        audios += track
                        if (selected) activeAid = id
                    }
                    "sub" -> {
                        subs += track
                        if (selected) activeSid = id
                    }
                }
            }
            _state.value = _state.value.copy(
                audioTracks = audios,
                subtitleTracks = subs,
                currentAid = activeAid,
                currentSid = activeSid,
            )
            syncAssSubtitleScaling()
        }
    }

    fun selectAudioTrack(trackId: Int) {
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.selectAudioTrack(trackId)
            return
        }
        val instance = mpv ?: return
        instance.setPropertyString("aid", trackId.toString())
        refreshTracks()
    }

    fun selectSubtitleTrack(trackId: Int?) {
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.selectSubtitleTrack(trackId ?: -1)
            return
        }
        val instance = mpv ?: return
        if (trackId == null || trackId <= 0) {
            instance.setPropertyString("sid", "no")
            instance.setPropertyBoolean("sub-visibility", false)
            _state.value = _state.value.copy(currentSid = -1)
            applyAssStyleOverridesIfChanged(instance, "")
        } else {
            instance.setPropertyString("sid", trackId.toString())
            instance.setPropertyBoolean("sub-visibility", true)
        }
        refreshTracks()
        if (trackId != null && trackId > 0) {
            scheduleAssScaleRechecks()
        }
    }

    fun setSubtitleScale(scale: Float) {
        val clamped = (kotlin.math.round(scale.coerceIn(0.5f, 2.5f) * 20f) / 20f)
        preferredSubtitleScale = clamped
        mpv?.setPropertyDouble("sub-scale", clamped.toDouble())
        _state.value = _state.value.copy(subtitleScale = clamped)
        syncAssSubtitleScaling()
    }

    /** 控制栏弹出时抬升字幕，收起时落回默认位置（MPV sub-pos：0 顶 ~ 100 底） */
    fun setSubtitlePos(pos: Int) {
        val clamped = pos.coerceIn(60, 100)
        mpv?.setPropertyInt("sub-pos", clamped)
    }

    /** 字幕时间轴偏移（秒），正值延后、负值提前 */
    fun setSubtitleDelay(delaySec: Double) {
        val snapped = (kotlin.math.round(delaySec.coerceIn(-30.0, 30.0) * 10.0) / 10.0)
        mpv?.setPropertyDouble("sub-delay", snapped)
        _state.value = _state.value.copy(subtitleDelaySec = snapped)
    }

    /** 字幕颜色预设：default（原色）/ white（统一白色）/ gold（统一金色） */
    fun setSubtitleColorPreset(preset: String) {
        val instance = mpv
        val normalized = when (preset) {
            "white", "gold" -> preset
            else -> "default"
        }
        when (normalized) {
            "white" -> {
                instance?.setPropertyString("sub-ass-override", "force")
                instance?.setPropertyString("sub-color", "#FFFFFFFF")
                if (instance != null) applyAssStyleOverridesIfChanged(instance, "")
            }
            "gold" -> {
                instance?.setPropertyString("sub-ass-override", "force")
                instance?.setPropertyString("sub-color", "#FFFFD54F")
                if (instance != null) applyAssStyleOverridesIfChanged(instance, "")
            }
            else -> {
                instance?.setPropertyString("sub-ass-override", "scale")
                instance?.setPropertyString("sub-color", "#FFFFFFFF")
            }
        }
        _state.value = _state.value.copy(subtitleColorPreset = normalized)
        if (normalized == "default") {
            syncAssSubtitleScaling()
        }
    }

    /**
     * 同步 ASS/SSA 字幕样式的边距缩放（`sub-ass-style-overrides`）：
     * - 配合 `sub-ass-override=scale` + `sub-scale`，使字形与每样式 MarginL/MarginR/MarginV 等比放大，
     *   解决双语字幕（如 TextCN/TextJP）叠字，同时保留 `\pos` 歌词原位不跑偏；
     * - 非 ASS 字幕、关闭字幕、强制颜色模式或 100% 倍率自动清空 overrides 回退原逻辑。
     */
    private fun syncAssSubtitleScaling(extradataOverride: String? = null) {
        val instance = mpv ?: return
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) return

        val st = _state.value
        if (st.subtitleColorPreset != "default") {
            applyAssStyleOverridesIfChanged(instance, "")
            return
        }

        val activeTrack = st.subtitleTracks.firstOrNull { it.id == st.currentSid }
            ?: st.subtitleTracks.firstOrNull { it.selected }
        if (activeTrack != null && AssSubtitleScaleHelper.isExplicitlyNonAssCodec(activeTrack.codec)) {
            applyAssStyleOverridesIfChanged(instance, "")
            return
        }
        if (activeTrack == null && st.currentSid <= 0 && extradataOverride.isNullOrBlank()) {
            // 尚未有活跃字幕轨时先查 mpv 当前 sid，避免关闭字幕后残留上一轨的 overrides
            val rawSid = runCatching { instance.getPropertyString("sid") }.getOrNull()?.trim().orEmpty()
            if (rawSid.isEmpty() || rawSid.equals("no", ignoreCase = true) || rawSid == "0") {
                applyAssStyleOverridesIfChanged(instance, "")
                return
            }
        }

        val scale = preferredSubtitleScale
        if (kotlin.math.abs(scale - 1.0f) < 0.005f) {
            applyAssStyleOverridesIfChanged(instance, "")
            return
        }

        val extradata = extradataOverride?.takeIf { it.isNotBlank() }
            ?: runCatching { instance.getPropertyString("sub-ass-extradata") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: run {
                val activeId = activeTrack?.id ?: st.currentSid
                if (activeId > 0 && activeId == lastAddedExternalSid) {
                    AssSubtitleScaleHelper.readLocalAssHeader(lastAddedExternalAssPath)
                } else {
                    null
                }
            }

        val overrides = AssSubtitleScaleHelper.buildStyleOverrides(extradata, scale)
        applyAssStyleOverridesIfChanged(instance, overrides)
    }

    private fun applyAssStyleOverridesIfChanged(instance: MPVLib, overrides: String) {
        synchronized(assStyleLock) {
            if (overrides == lastAppliedAssStyleOverrides) return
            runCatching {
                instance.setPropertyString("sub-ass-style-overrides", overrides)
            }.onSuccess {
                lastAppliedAssStyleOverrides = overrides
                Log.d(
                    TAG,
                    "ASS margin overrides updated (scale=${String.format(java.util.Locale.US, "%.2f", preferredSubtitleScale)}, len=${overrides.length})",
                )
            }
        }
    }

    private fun cancelPendingAssScaleRechecks() {
        synchronized(pendingAssScaleRechecks) {
            pendingAssScaleRechecks.forEach { mainHandler.removeCallbacks(it) }
            pendingAssScaleRechecks.clear()
        }
    }

    /** 切轨或加载外挂字幕后异步复检，覆盖 libmpv 延迟填充 `sub-ass-extradata` 的时间窗（幂等无闪烁）。 */
    private fun scheduleAssScaleRechecks() {
        cancelPendingAssScaleRechecks()
        val gen = playbackGen.get()
        val delaysMs = longArrayOf(150L, 450L)
        synchronized(pendingAssScaleRechecks) {
            for (delayMs in delaysMs) {
                val task = Runnable {
                    if (playbackGen.get() == gen && playerActive && !stopRequested) {
                        syncAssSubtitleScaling()
                    }
                }
                pendingAssScaleRechecks += task
                mainHandler.postDelayed(task, delayMs)
            }
        }
    }

    fun setAspectMode(mode: VideoAspectMode) {
        _state.value = _state.value.copy(aspectMode = mode)
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            Log.i(TAG, "setAspectMode=$mode (EXOPLAYER surface=${lastSurfaceWidth}x${lastSurfaceHeight})")
            return
        }
        applyAspectModeToMpv(mode)
    }

    private fun applyAspectModeToMpv(mode: VideoAspectMode) {
        val instance = mpv ?: return
        if (lastSurfaceWidth > 0 && lastSurfaceHeight > 0) {
            runCatching {
                instance.setPropertyString("android-surface-size", "${lastSurfaceWidth}x${lastSurfaceHeight}")
            }
        }
        runCatching { instance.setPropertyDouble("video-zoom", 0.0) }
        when (mode) {
            VideoAspectMode.FIT -> {
                runCatching { instance.setPropertyBoolean("keepaspect", true) }
                runCatching { instance.setPropertyDouble("panscan", 0.0) }
                runCatching { instance.setPropertyString("video-aspect-override", "no") }
            }
            VideoAspectMode.FILL -> {
                runCatching { instance.setPropertyBoolean("keepaspect", true) }
                runCatching { instance.setPropertyString("video-aspect-override", "no") }
                runCatching { instance.setPropertyDouble("panscan", 1.0) }
            }
            VideoAspectMode.RATIO_16_9 -> {
                runCatching { instance.setPropertyBoolean("keepaspect", true) }
                runCatching { instance.setPropertyDouble("panscan", 0.0) }
                runCatching { instance.setPropertyString("video-aspect-override", "16:9") }
            }
            VideoAspectMode.RATIO_4_3 -> {
                runCatching { instance.setPropertyBoolean("keepaspect", true) }
                runCatching { instance.setPropertyDouble("panscan", 0.0) }
                runCatching { instance.setPropertyString("video-aspect-override", "4:3") }
            }
            VideoAspectMode.STRETCH -> {
                // Android vo=gpu-next 在 gpu-context=android 下常会忽略 keepaspect=no，
                // 因此同时将 video-aspect-override 设为当前容器真实像素宽高比，强制铺满全屏不裁切。
                runCatching { instance.setPropertyDouble("panscan", 0.0) }
                if (lastSurfaceWidth > 0 && lastSurfaceHeight > 0) {
                    runCatching { instance.setPropertyBoolean("keepaspect", true) }
                    runCatching {
                        instance.setPropertyString("video-aspect-override", "${lastSurfaceWidth}:${lastSurfaceHeight}")
                    }
                } else {
                    runCatching { instance.setPropertyString("video-aspect-override", "no") }
                    runCatching { instance.setPropertyBoolean("keepaspect", false) }
                }
            }
        }
        Log.i(
            TAG,
            "applyAspectModeToMpv=$mode surface=${lastSurfaceWidth}x${lastSurfaceHeight} " +
                "keepaspect=${runCatching { instance.getPropertyString("keepaspect") }.getOrNull()} " +
                "panscan=${runCatching { instance.getPropertyDouble("panscan") }.getOrNull()} " +
                "aspect=${runCatching { instance.getPropertyString("video-aspect-override") }.getOrNull()}",
        )
    }

    fun togglePause() {
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.togglePause()
            return
        }
        val instance = mpv ?: return
        val atEof = runCatching { instance.getPropertyBoolean("eof-reached") }.getOrNull() == true ||
            (_state.value.durationSec > 1.0 && currentPositionSec >= _state.value.durationSec - 0.5)
        if (atEof) {
            // keep-open=yes 到达片尾后直接设 pause=false 会被 mpv 弹回，必须先 seek 到 0 再恢复播放
            runCatching { instance.command(arrayOf("seek", "0", "absolute")) }
            instance.setPropertyBoolean("pause", false)
            updatePlaybackPosition(0.0, forceEmit = true)
            _state.value = _state.value.copy(eofReached = false, isPlaying = true, positionSec = 0.0)
            return
        }
        val paused = instance.getPropertyBoolean("pause") ?: false
        val nextPaused = !paused
        instance.setPropertyBoolean("pause", nextPaused)
        _state.value = _state.value.copy(isPlaying = !nextPaused)
    }

    fun pause() {
        cancelAvSyncWatchdog()
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.pause()
            return
        }
        mpv?.setPropertyBoolean("pause", true)
        _state.value = _state.value.copy(isPlaying = false)
    }

    fun resume() {
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.resume()
            return
        }
        mpv?.setPropertyBoolean("pause", false)
        _state.value = _state.value.copy(isPlaying = true)
        if (playerActive && !stopRequested && loadedCurrentFile) {
            scheduleAvSyncWatchdog(playbackGen.get())
        }
    }

    /**
     * 切集 / 切换版本 / 异步解析下一条播放链前立刻中止旧流并释放其 HTTPS/TLS 连接
     * （避免单连接/限流 STRM 网盘并发踢断新流），同时清零上一集的播放、片尾与错误日志状态。
     */
    fun prepareForSwitch() {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
        cancelPendingAssScaleRechecks()
        cancelVideoWatchdog()
        cancelAvSyncWatchdog()
        lastAddedExternalAssPath = null
        pausedBySurfaceDetach = false
        softDecodeFallbackTried = false
        legacyVoFallbackTried = false
        loadedCurrentFile = false
        stopRequested = true
        awaitingNewStartFile = true
        clearErrorLogs()
        exoEngine.stop()
        mpv?.let {
            runCatching {
                it.setPropertyBoolean("pause", true)
                it.command(arrayOf("stop"))
            }
        }
        updatePlaybackPosition(0.0, forceEmit = true)
        _state.value = _state.value.copy(
            isLoading = true,
            isBuffering = false,
            isPlaying = false,
            eofReached = false,
            positionSec = 0.0,
            durationSec = 0.0,
            lastLog = "",
            error = null,
        )
    }

    /** 切换码率等场景下，提前屏蔽旧转码会话被服务端关闭时触发的瞬时 END_FILE 误报错 */
    fun suppressPendingEndError() {
        stopRequested = true
    }

    /** 仅当期间未开启新播放会话时才执行异步停止，防止退出旧播放器的异步 stop() 误杀新起播视频 */
    fun stopIfGeneration(expectedGen: Long) {
        if (playbackGen.get() != expectedGen) return
        stop()
    }

    fun stop() {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
        cancelPendingAssScaleRechecks()
        cancelVideoWatchdog()
        cancelAvSyncWatchdog()
        pausedBySurfaceDetach = false
        softDecodeFallbackTried = false
        legacyVoFallbackTried = false
        playbackGen.incrementAndGet()
        playerActive = false
        pausedWaitingSurface = false
        stopRequested = true
        awaitingNewStartFile = false
        pendingRequest = null
        currentRequest = null
        pendingResumeSec = 0.0
        lastAddedExternalSid = -1
        lastAddedExternalAssPath = null
        _exoSubtitleCues.value = emptyList()
        exoEngine.stop()
        mpv?.let {
            it.setPropertyBoolean("pause", true)
            it.command(arrayOf("stop"))
        }
        _state.value = _state.value.copy(
            isLoading = false,
            isBuffering = false,
            isPlaying = false,
            eofReached = false,
            error = null,
        )
    }

    fun seekTo(positionSec: Double) {
        val clamped = positionSec.coerceAtLeast(0.0)
        updatePlaybackPosition(clamped, forceEmit = true)
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.seekTo(clamped)
            return
        }
        mpv?.command(arrayOf("seek", clamped.toString(), "absolute"))
        _state.value = _state.value.copy(positionSec = clamped)
    }

    fun seekRelative(deltaSec: Double) {
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.seekBy(deltaSec)
            return
        }
        val target = (currentPositionSec + deltaSec).coerceAtLeast(0.0)
        updatePlaybackPosition(target, forceEmit = true)
        mpv?.command(arrayOf("seek", deltaSec.toString(), "relative"))
    }

    fun setSpeed(speed: Double) {
        val clamped = speed.coerceIn(0.25, 4.0)
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.setSpeed(clamped)
            return
        }
        mpv?.setPropertyDouble("speed", clamped)
        _state.value = _state.value.copy(speed = clamped)
    }

    /**
     * vo=gpu-next 在 Android 上使用 auto / auto-safe 会先尝试零拷贝 mediacodec，
     * 因无独立 MediaCodec Surface 会触发 Both surface and native_window are NULL 崩溃重开并引发音画失步；
     * 统一映射为 auto-copy（优先 mediacodec-copy，失败平滑回退软解）。
     */
    private fun normalizeHwdecForGpuNext(mode: String): String {
        val m = mode.trim().lowercase()
        return if (m == "auto" || m == "auto-safe") "auto-copy" else mode
    }

    /**
     * 4K 原生片源无需再叠加 Anime4K 超分着色器，否则移动 GPU 渲染管线严重过载并引发音画不同步。
     */
    private fun bypassHeavyShaderOn4kIfNeeded() {
        val st = _state.value
        if ((st.videoWidth >= 3200 || st.videoHeight >= 1800) && st.shaderPreset != ShaderPreset.OFF) {
            mpv?.setPropertyString("glsl-shaders", "")
            _state.value = st.copy(shaderPreset = ShaderPreset.OFF)
            Log.i(TAG, "4K source (${st.videoWidth}x${st.videoHeight}) bypassed shader ${st.shaderPreset.key} for A/V sync")
            emitFallbackNotice("4K 片源已自动关闭超分着色器以保障音画同步")
        }
    }

    fun setHwdec(mode: String) {
        val normalized = normalizeHwdecForGpuNext(mode)
        preferredHwdec = normalized
        autoSoftForColorSpace = false
        userLockedHwdecForCurrentFile = true
        val instance = mpv ?: return
        instance.setPropertyString("hwdec", normalized)
        _state.value = _state.value.copy(hwdecCurrent = instance.getPropertyString("hwdec-current").orEmpty())
    }

    private fun refreshVideoDimensions() {
        val instance = mpv ?: return
        var dw = runCatching { instance.getPropertyInt("video-out-params/dw") }.getOrNull() ?: 0
        var dh = runCatching { instance.getPropertyInt("video-out-params/dh") }.getOrNull() ?: 0
        if (dw <= 0 || dh <= 0) {
            dw = runCatching { instance.getPropertyInt("video-params/dw") }.getOrNull() ?: 0
            dh = runCatching { instance.getPropertyInt("video-params/dh") }.getOrNull() ?: 0
        }
        if (dw <= 0 || dh <= 0) {
            val rawW = runCatching { instance.getPropertyInt("video-params/w") }.getOrNull() ?: 0
            val rawH = runCatching { instance.getPropertyInt("video-params/h") }.getOrNull() ?: 0
            val rotate = (runCatching { instance.getPropertyInt("video-params/rotate") }.getOrNull() ?: 0) % 360
            val swapped = rotate == 90 || rotate == 270 || rotate == -90 || rotate == -270
            dw = if (swapped) rawH else rawW
            dh = if (swapped) rawW else rawH
        }
        if (dw > 0 && dh > 0 && (_state.value.videoWidth != dw || _state.value.videoHeight != dh)) {
            _state.value = _state.value.copy(videoWidth = dw, videoHeight = dh)
        }
    }

    private data class ColorSpacePreHint(
        val isDolbyVision: Boolean,
        val isHdrOr10Bit: Boolean,
    )

    private fun inspectRequestColorHints(request: PlaybackRequest): ColorSpacePreHint {
        val decodedUrl = runCatching {
            java.net.URLDecoder.decode(request.url, "UTF-8")
        }.getOrDefault(request.url)
        val combined = listOfNotNull(request.hdrHint, request.title, decodedUrl)
            .joinToString(" ")
            .lowercase()
        val isDv = combined.contains("dolby") ||
            combined.contains("dovi") ||
            combined.contains("dvhe") ||
            combined.contains("dvh1") ||
            combined.contains("杜比视界") ||
            combined.contains("杜比世界") ||
            DV_TOKEN_REGEX.containsMatchIn(combined)
        val isHdr = isDv ||
            combined.contains("hdr10") ||
            combined.contains("hdr+") ||
            combined.contains("smpte2084") ||
            combined.contains("bt2020") ||
            combined.contains("bt.2020") ||
            combined.contains("hi10p") ||
            HDR_TOKEN_REGEX.containsMatchIn(combined)
        return ColorSpacePreHint(isDolbyVision = isDv, isHdrOr10Bit = isHdr)
    }

    /**
     * 检测杜比视界（Dolby Vision）、HDR10 / HLG / BT.2020 及 10bit/12bit 视频流：
     * Android MediaCodec 的 mediacodec-copy 会丢弃 DOVI RPU 元数据导致 Profile 5/7/8 发绿/偏紫，
     * 且在部分机型/模拟器上会将 10bit HDR10 / HLG / Hi10P 退化为 8bit SDR 或出现色彩异常；
     * 检测到上述格式时自动切换 FFmpeg 多线程软解（hwdec=no），由 gpu-next (libplacebo) 完整执行 RPU 与色调映射。
     */
    private fun checkAndHandleDolbyVision() {
        val instance = mpv ?: return
        val matrix = runCatching { instance.getPropertyString("video-params/colormatrix") }.getOrNull().orEmpty().lowercase()
        val gamma = runCatching { instance.getPropertyString("video-params/gamma") }.getOrNull().orEmpty().lowercase()
        val primaries = runCatching { instance.getPropertyString("video-params/primaries") }.getOrNull().orEmpty().lowercase()
        val pixFmt = runCatching { instance.getPropertyString("video-params/pixelformat") }.getOrNull().orEmpty().lowercase()
        val hwPixFmt = runCatching { instance.getPropertyString("video-params/hw-pixelformat") }.getOrNull().orEmpty().lowercase()
        val format = runCatching { instance.getPropertyString("video-format") }.getOrNull().orEmpty().lowercase()
        val codec = runCatching { instance.getPropertyString("video-codec") }.getOrNull().orEmpty().lowercase()
        val bits = runCatching { instance.getPropertyInt("video-params/bits-per-component") }.getOrNull() ?: 0

        // 同时读取 demuxer 层的 track-list（不受 MediaCodec 丢帧元数据影响）
        var trackIndicatesDv = false
        val trackRaw = runCatching { instance.getPropertyString("track-list") }.getOrNull()
        if (!trackRaw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(trackRaw)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optString("type") != "video" || !obj.optBoolean("selected", false)) continue
                    if (obj.optBoolean("dolby-vision", false)) {
                        trackIndicatesDv = true
                        break
                    }
                    val desc = (obj.optString("codec-desc") + " " + obj.optString("title")).lowercase()
                    if (desc.contains("dolby") || desc.contains("dovi") || desc.contains("dvhe") || desc.contains("dvh1")) {
                        trackIndicatesDv = true
                        break
                    }
                }
            }
        }

        val isDv = currentRequestHintsDv ||
            trackIndicatesDv ||
            matrix.contains("dolby") ||
            gamma.contains("dolby") ||
            gamma.contains("dovi") ||
            format.contains("dvhe") ||
            format.contains("dvh1") ||
            format.contains("dovi") ||
            codec.contains("dolby") ||
            codec.contains("dvhe") ||
            codec.contains("dvh1")

        val isHdrOrHighBit = isDv ||
            currentRequestHintsHdr ||
            gamma == "pq" ||
            gamma.contains("smpte2084") ||
            gamma == "hlg" ||
            primaries.contains("bt.2020") ||
            matrix.contains("bt.2020") ||
            bits >= 10 ||
            pixFmt.contains("p10") ||
            pixFmt.contains("p12") ||
            pixFmt.contains("p010") ||
            hwPixFmt.contains("p10") ||
            hwPixFmt.contains("p12") ||
            hwPixFmt.contains("p010")

        if (isDv && !_state.value.isDolbyVision) {
            _state.value = _state.value.copy(isDolbyVision = true)
        }
        if (_state.value.dynamicRangePolicy == "passthrough") return
        if (!isHdrOrHighBit || userLockedHwdecForCurrentFile) return

        val currentHw = runCatching { instance.getPropertyString("hwdec-current") }.getOrNull().orEmpty().lowercase()
        val configuredHw = runCatching { instance.getPropertyString("hwdec") }.getOrNull().orEmpty().lowercase()
        if (!autoSoftForColorSpace && (currentHw.contains("mediacodec") || configuredHw.contains("mediacodec"))) {
            autoSoftForColorSpace = true
            Log.i(
                TAG,
                "DV/HDR/10bit detected (dv=$isDv matrix=$matrix gamma=$gamma primaries=$primaries bits=$bits fmt=$pixFmt/$hwPixFmt), switching hwdec -> no",
            )
            runCatching {
                instance.setPropertyString("fbo-format", "rgba16f")
                instance.setPropertyString("hwdec", "no")
                instance.setPropertyString("vd-lavc-fast", "yes")
                instance.setPropertyString("framedrop", MpvSyncProfile.RECOMMENDED_FRAMEDROP)
                val softBudget = PlaybackBudget.resolve(appContext, isSoftwareDecode = true)
                instance.setPropertyString("demuxer-max-bytes", softBudget.maxBytes.toString())
                instance.setPropertyString("demuxer-max-back-bytes", softBudget.maxBackBytes.toString())
                instance.setPropertyString("demuxer-readahead-secs", softBudget.readaheadSecs.toString())
                if (isDv && softBudget.totalRamGb <= 6.5f) {
                    instance.setPropertyBoolean("deband", false)
                }
            }
            val lowRamDv = isDv && PlaybackBudget.resolve(appContext, isSoftwareDecode = true).totalRamGb <= 6.5f
            _state.value = _state.value.copy(
                hwdecCurrent = runCatching { instance.getPropertyString("hwdec-current") }.getOrNull().orEmpty(),
                debandEnabled = if (lowRamDv) false else _state.value.debandEnabled,
            )
            if (isDv) {
                emitFallbackNotice("杜比视界片源，已启用软件色调映射与省力缓冲")
            }
        }
    }

    private fun cancelVideoWatchdog() {
        videoWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        videoWatchdogRunnable = null
    }

    private fun cancelAvSyncWatchdog() {
        avSyncWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        avSyncWatchdogRunnable = null
        avSyncDriftStreak = 0
    }

    /**
     * 轻量音画同步自愈守护与基线遥测：
     * - 稳定播放后采样一次基线指标（ao/hwdec/avsync/drops）供诊断核验；
     * - 普通片源每 3s 采样，连续 2 次 |avsync| > 0.18s 触发 `seek 0 relative+exact` 精准重锁；
     * - 短剧片源每 2.5s 采样，连续 2 次 |avsync| > 0.14s 立即精准重锁；
     * - 若在未锁定硬解的 `mediacodec` 模式下连续 2 次重锁仍反复失步，自动平滑降级 FFmpeg 多线程软解保同步。
     */
    private fun scheduleAvSyncWatchdog(expectedGen: Long) {
        cancelAvSyncWatchdog()
        val profile = MpvSyncProfile.resolve(
            isLive = currentRequest?.isLive == true,
            isDuanju = isCurrentDuanjuStream,
            frameInterpolationEnabled = _state.value.frameInterpolationEnabled,
        )
        val pollMs = profile.watchdogPollMs
        val thresholdSec = profile.watchdogDriftThresholdSec
        val cooldownMs = profile.watchdogCooldownMs
        val runnable = object : Runnable {
            override fun run() {
                if (playbackGen.get() != expectedGen || !playerActive || stopRequested || activeEngine != PlaybackEngineMode.MPV) {
                    return
                }
                val instance = mpv ?: return
                val st = _state.value
                if (st.isPlaying && !st.isLoading && !st.isBuffering && !st.eofReached && currentPositionSec > 1.0) {
                    val avsync = runCatching { instance.getPropertyDouble("avsync") }.getOrNull() ?: 0.0
                    if (!avSyncTelemetryLoggedForFile) {
                        avSyncTelemetryLoggedForFile = true
                        val aoCur = runCatching { instance.getPropertyString("current-ao") }.getOrNull().orEmpty()
                        val hwCur = runCatching { instance.getPropertyString("hwdec-current") }.getOrNull().orEmpty()
                        val voDrops = runCatching { instance.getPropertyInt("frame-drop-count") }.getOrNull() ?: 0
                        val decDrops = runCatching { instance.getPropertyInt("decoder-frame-drop-count") }.getOrNull() ?: 0
                        val summary = "baseline ao=$aoCur hwdec=${hwCur.ifBlank { "no" }} avsync=${String.format(java.util.Locale.US, "%.3f", avsync)}s drops=$voDrops/$decDrops buf=${profile.audioBufferSec} autosync=${profile.autosync}"
                        Log.i(TAG, "[MPV-SYNC] $summary")
                        MobilePlayTracer.log("MPV-SYNC", summary)
                    }
                    if (kotlin.math.abs(avsync) > thresholdSec) {
                        avSyncDriftStreak++
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (avSyncDriftStreak >= 2 && now - lastAvSyncResyncElapsedMs > cooldownMs) {
                            avSyncDriftStreak = 0
                            lastAvSyncResyncElapsedMs = now
                            avSyncResyncCountForFile++
                            val curHw = runCatching { instance.getPropertyString("hwdec-current") }.getOrNull().orEmpty()
                            if (MpvSyncProfile.shouldFallbackHwdecToSoftware(
                                    currentHwdec = curHw,
                                    userLockedHwdec = userLockedHwdecForCurrentFile,
                                    alreadyFellBack = avSyncHwFallbackTriedForFile,
                                    resyncCount = avSyncResyncCountForFile,
                                )
                            ) {
                                avSyncHwFallbackTriedForFile = true
                                autoSoftForColorSpace = true
                                Log.w(TAG, "Persistent A/V drift on $curHw (avsync=${String.format(java.util.Locale.US, "%.3f", avsync)}s), switching hwdec -> no")
                                MobilePlayTracer.log("MPV-SYNC", "hwdec fallback -> no avsync=${String.format(java.util.Locale.US, "%.3f", avsync)}s")
                                runCatching {
                                    instance.setPropertyString("hwdec", "no")
                                    instance.command(arrayOf("seek", "0", "relative+exact"))
                                }
                                _state.value = _state.value.copy(
                                    hwdecCurrent = runCatching { instance.getPropertyString("hwdec-current") }.getOrNull().orEmpty(),
                                )
                                emitFallbackNotice("检测到硬解音画偏移，已自动切换软解同步播放")
                            } else {
                                Log.w(TAG, "A/V drift detected (avsync=${String.format(java.util.Locale.US, "%.3f", avsync)}s), forcing exact resync #$avSyncResyncCountForFile")
                                MobilePlayTracer.log("MPV-SYNC", "auto resync #$avSyncResyncCountForFile avsync=${String.format(java.util.Locale.US, "%.3f", avsync)}s")
                                runCatching { instance.command(arrayOf("seek", "0", "relative+exact")) }
                            }
                        }
                    } else {
                        avSyncDriftStreak = 0
                    }
                } else {
                    avSyncDriftStreak = 0
                }
                mainHandler.postDelayed(this, pollMs)
            }
        }
        avSyncWatchdogRunnable = runnable
        mainHandler.postDelayed(runnable, pollMs)
    }

    private fun emitFallbackNotice(message: String) {
        val prev = _state.value
        _state.value = prev.copy(
            fallbackNotice = message,
            fallbackNoticeTick = prev.fallbackNoticeTick + 1,
        )
    }

    /**
     * 起播首帧出画看门狗：
     * 加载完成后 5.5 秒内若仍无有效视频画面（vo-configured=false 或输出宽高为 0 且帧率为 0），
     * 自动按「硬解 -> 软解 -> 兼容渲染后端 (vo=gpu)」逐级降级恢复，避免特定机型黑屏有声无画。
     */
    private fun scheduleVideoWatchdog(expectedGen: Long) {
        cancelVideoWatchdog()
        val runnable = Runnable {
            if (playbackGen.get() != expectedGen || !playerActive || stopRequested || currentSurface == null) {
                return@Runnable
            }
            val instance = mpv ?: return@Runnable
            val isPaused = runCatching { instance.getPropertyBoolean("pause") }.getOrNull() == true
            if (isPaused) return@Runnable

            val hasVideoTrack = runCatching { instance.getPropertyString("vid") }.getOrNull()
                ?.let { it.isNotBlank() && it != "no" && it != "false" } ?: false
            if (!hasVideoTrack) return@Runnable

            val voConfigured = runCatching { instance.getPropertyBoolean("vo-configured") }.getOrNull() ?: false
            val outW = runCatching { instance.getPropertyInt("video-out-params/dw") }.getOrNull() ?: 0
            val outH = runCatching { instance.getPropertyInt("video-out-params/dh") }.getOrNull() ?: 0
            val vfFps = runCatching { instance.getPropertyDouble("estimated-vf-fps") }.getOrNull() ?: 0.0
            val videoShowing = voConfigured && (outW > 0 && outH > 0 || vfFps > 0.5)
            if (videoShowing) return@Runnable

            val curHw = runCatching { instance.getPropertyString("hwdec-current") }.getOrNull().orEmpty().lowercase()
            val confHw = runCatching { instance.getPropertyString("hwdec") }.getOrNull().orEmpty().lowercase()
            val usingHw = (curHw.isNotBlank() && curHw != "no") || (confHw.isNotBlank() && confHw != "no")

            if (!softDecodeFallbackTried && usingHw) {
                softDecodeFallbackTried = true
                Log.w(TAG, "Video watchdog triggered (vo=$voConfigured out=${outW}x$outH fps=$vfFps): switching to software decode")
                MobilePlayTracer.log("MPV-WD", "blackscreen fallback -> hwdec=no")
                runCatching {
                    instance.setPropertyString("hwdec", "no")
                    val softBudget = PlaybackBudget.resolve(appContext, isSoftwareDecode = true)
                    instance.setPropertyString("demuxer-max-bytes", softBudget.maxBytes.toString())
                    instance.setPropertyString("demuxer-max-back-bytes", softBudget.maxBackBytes.toString())
                    val pos = _state.value.positionSec.coerceAtLeast(0.0)
                    if (pos > 0.5) {
                        instance.command(arrayOf("seek", pos.toString(), "absolute"))
                    }
                }
                _state.value = _state.value.copy(
                    hwdecCurrent = runCatching { instance.getPropertyString("hwdec-current") }.getOrNull().orEmpty(),
                )
                emitFallbackNotice("检测到画面异常，已自动切换软件解码重试")
                scheduleVideoWatchdog(expectedGen)
            } else if (!legacyVoFallbackTried && _state.value.backend != MpvRenderBackend.OPENGL_LEGACY) {
                legacyVoFallbackTried = true
                forcedLegacyBackend = true
                val req = currentRequest ?: return@Runnable
                val resumePos = _state.value.positionSec.coerceAtLeast(req.startPositionSec)
                Log.w(TAG, "Video watchdog stage-2 triggered: rebuilding MPV with OPENGL_LEGACY (vo=gpu)")
                MobilePlayTracer.log("MPV-WD", "blackscreen fallback -> vo=gpu @${resumePos.toInt()}s")
                emitFallbackNotice("当前渲染模式异常，已自动切换兼容模式播放")
                rebuildWithLegacyBackend(req.copy(startPositionSec = resumePos))
            }
        }
        videoWatchdogRunnable = runnable
        mainHandler.postDelayed(runnable, 5_500L)
    }

    private fun rebuildWithLegacyBackend(resumeRequest: PlaybackRequest) {
        val surface = currentSurface
        runCatching {
            mpv?.let { old ->
                old.removeObserver(eventObserver)
                old.removeLogObserver(logObserver)
                old.detachSurface()
                old.destroy()
            }
        }
        mpv = null
        preferredHwdec = "no"
        initialize(MpvRenderBackend.OPENGL_LEGACY)
        if (surface != null) {
            attachSurface(surface, lastSurfaceWidth, lastSurfaceHeight)
        }
        load(resumeRequest)
    }

    fun setDeband(enabled: Boolean) {
        val instance = mpv ?: return
        instance.setPropertyBoolean("deband", enabled)
        _state.value = _state.value.copy(debandEnabled = enabled)
    }

    fun setToneMapping(mode: String) {
        val instance = mpv ?: return
        instance.setPropertyString("tone-mapping", mode)
        _state.value = _state.value.copy(toneMapping = mode)
    }

    /** 智能补帧（对齐竞品稳健方案：轻量 oversample + display-resample + framedrop=vo 保音画同步） */
    fun setFrameInterpolation(enabled: Boolean) {
        val instance = mpv
        val syncProfile = MpvSyncProfile.resolve(
            isLive = currentRequest?.isLive == true,
            isDuanju = isCurrentDuanjuStream,
            frameInterpolationEnabled = enabled,
        )
        if (enabled) {
            instance?.setPropertyString("framedrop", syncProfile.framedrop)
            instance?.setPropertyString("autosync", syncProfile.autosync)
            instance?.setPropertyString("video-sync", syncProfile.videoSync)
            instance?.setPropertyString("tscale", "oversample")
            instance?.setPropertyBoolean("interpolation", true)
            Log.i(TAG, "frameInterpolation=ON video-sync=${syncProfile.videoSync} autosync=${syncProfile.autosync} tscale=oversample")
        } else {
            instance?.setPropertyBoolean("interpolation", false)
            instance?.setPropertyString("video-sync", syncProfile.videoSync)
            instance?.setPropertyString("autosync", syncProfile.autosync)
            instance?.setPropertyString("framedrop", syncProfile.framedrop)
            Log.i(TAG, "frameInterpolation=OFF video-sync=${syncProfile.videoSync} autosync=${syncProfile.autosync}")
        }
        // 切换同步模式后在当前位置精准校准时钟，防止瞬时音画漂移
        if (instance != null && loadedCurrentFile && currentPositionSec > 0.5) {
            runCatching { instance.command(arrayOf("seek", "0", "relative+exact")) }
        }
        _state.value = _state.value.copy(frameInterpolationEnabled = enabled)
        emitFallbackNotice(if (enabled) "已开启智能补帧" else "已关闭智能补帧")
    }

    /** 读取补帧状态供「更多与详情」展示 */
    fun readInterpolationStatus(): String {
        return if (_state.value.frameInterpolationEnabled) "已开启 (流畅重采样)" else "未开启"
    }

    /** 动态范围 / 杜比视界策略：auto（自动）/ soft_tm（软件色调映射）/ passthrough（原样直连） */
    fun setDynamicRangePolicy(policy: String) {
        val normalized = when (policy) {
            "soft_tm", "passthrough" -> policy
            else -> "auto"
        }
        val instance = mpv
        when (normalized) {
            "soft_tm" -> {
                userLockedHwdecForCurrentFile = false
                instance?.setPropertyString("target-colorspace-hint", "no")
                instance?.setPropertyString("hwdec", "no")
                val softBudget = PlaybackBudget.resolve(appContext, isSoftwareDecode = true)
                instance?.setPropertyString("demuxer-max-bytes", softBudget.maxBytes.toString())
                instance?.setPropertyString("demuxer-max-back-bytes", softBudget.maxBackBytes.toString())
                emitFallbackNotice("动态范围：已切换软件色调映射")
            }
            "passthrough" -> {
                userLockedHwdecForCurrentFile = false
                instance?.setPropertyString("target-colorspace-hint", "yes")
                instance?.setPropertyString("hwdec", preferredHwdec)
                emitFallbackNotice("动态范围：已切换原样直连")
            }
            else -> {
                userLockedHwdecForCurrentFile = false
                autoSoftForColorSpace = false
                instance?.setPropertyString("target-colorspace-hint", "no")
                instance?.setPropertyString("hwdec", preferredHwdec)
                checkAndHandleDolbyVision()
                emitFallbackNotice("动态范围：已切回自动匹配")
            }
        }
        _state.value = _state.value.copy(
            dynamicRangePolicy = normalized,
            hwdecCurrent = runCatching { instance?.getPropertyString("hwdec-current") }.getOrNull().orEmpty(),
        )
    }

    /** 超分附加线条锐化 / 去模糊开关 */
    fun setShaderDeblur(enabled: Boolean) {
        val preset = _state.value.shaderPreset
        val chain = ShaderChainBuilder.buildChain(shaderDir, preset, appendDeblur = enabled)
        mpv?.setPropertyString("glsl-shaders", chain)
        _state.value = _state.value.copy(shaderDeblurEnabled = enabled)
    }

    fun setColorEq(
        brightness: Int = _state.value.brightness,
        contrast: Int = _state.value.contrast,
        saturation: Int = _state.value.saturation,
        gamma: Int = _state.value.gamma,
    ) {
        val b = brightness.coerceIn(-50, 50)
        val c = contrast.coerceIn(-50, 50)
        val s = saturation.coerceIn(-50, 50)
        val g = gamma.coerceIn(-50, 50)
        _state.value = _state.value.copy(brightness = b, contrast = c, saturation = s, gamma = g)
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            if (b != 0 || c != 0 || s != 0 || g != 0) {
                emitFallbackNotice("当前为 ExoPlayer 直通内核，色彩调节需切至 libmpv 生效")
            }
            return
        }
        applyColorEqToMpv(b, c, s, g)
    }

    private fun applyColorEqToMpv(b: Int, c: Int, s: Int, g: Int) {
        val instance = mpv ?: return
        // libmpv 的 brightness/contrast/saturation/gamma 为浮点选项，优先走 setPropertyDouble，
        // 避免部分构建下 MPV_FORMAT_INT64 类型不匹配导致静默失效。
        runCatching { instance.setPropertyDouble("brightness", b.toDouble()) }
            .onFailure { runCatching { instance.setPropertyString("brightness", b.toString()) } }
        runCatching { instance.setPropertyDouble("contrast", c.toDouble()) }
            .onFailure { runCatching { instance.setPropertyString("contrast", c.toString()) } }
        runCatching { instance.setPropertyDouble("saturation", s.toDouble()) }
            .onFailure { runCatching { instance.setPropertyString("saturation", s.toString()) } }
        runCatching { instance.setPropertyDouble("gamma", g.toDouble()) }
            .onFailure { runCatching { instance.setPropertyString("gamma", g.toString()) } }
    }

    private fun reapplyVisualAdjustmentsToMpv() {
        val st = _state.value
        if (st.aspectMode != VideoAspectMode.FIT) {
            applyAspectModeToMpv(st.aspectMode)
        }
        if (st.brightness != 0 || st.contrast != 0 || st.saturation != 0 || st.gamma != 0) {
            applyColorEqToMpv(st.brightness, st.contrast, st.saturation, st.gamma)
        }
    }

    fun resetColorEq() = setColorEq(0, 0, 0, 0)

    fun applyShader(preset: ShaderPreset) {
        val chain = ShaderChainBuilder.buildChain(
            shaderDir = shaderDir,
            preset = preset,
            appendDeblur = _state.value.shaderDeblurEnabled,
        )
        mpv?.setPropertyString("glsl-shaders", chain)
        _state.value = _state.value.copy(shaderPreset = preset)
        Log.i(TAG, "applyShader=${preset.key} deblur=${_state.value.shaderDeblurEnabled} files=${preset.shaderFiles.size}")
    }

    fun addAssSubtitle(path: String, select: Boolean = true, title: String = "外挂字幕") {
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            exoEngine.addExternalSubtitle(path, select = select)
            return
        }
        val instance = mpv ?: return
        val mode = if (select) "select" else "auto"
        val prevExtSid = lastAddedExternalSid
        if (prevExtSid > 0) {
            runCatching {
                instance.command(arrayOf("sub-remove", prevExtSid.toString()))
            }
            lastAddedExternalSid = -1
            lastAddedExternalAssPath = null
        }
        val cleanTitle = title.trim().ifBlank { "外挂字幕" }
        instance.command(arrayOf("sub-add", path, mode, cleanTitle))
        if (select) {
            instance.setPropertyBoolean("sub-visibility", true)
        }
        lastAddedExternalAssPath = path
        refreshTracks()
        val added = _state.value.subtitleTracks.lastOrNull { it.external }
        if (added != null) {
            lastAddedExternalSid = added.id
        }
        syncAssSubtitleScaling()
        scheduleAssScaleRechecks()
    }

    fun readMediaStats(): MpvMediaStats {
        if (activeEngine == PlaybackEngineMode.EXOPLAYER) {
            return exoEngine.collectStats()
        }
        val instance = mpv ?: return MpvMediaStats()
        fun str(prop: String) = runCatching { instance.getPropertyString(prop) }.getOrNull().orEmpty()
        fun dbl(prop: String) = runCatching { instance.getPropertyDouble(prop) }.getOrNull() ?: 0.0
        fun lng(prop: String) = runCatching { instance.getPropertyInt(prop)?.toLong() }.getOrNull() ?: 0L

        val fps = dbl("estimated-vf-fps").takeIf { it > 0.1 } ?: dbl("container-fps")
        val colorMatrix = str("video-params/colormatrix")
        val colorGamma = str("video-params/gamma")
        val isDv = _state.value.isDolbyVision ||
            colorMatrix.contains("dolby", ignoreCase = true) ||
            colorGamma.contains("dolby", ignoreCase = true)
        return MpvMediaStats(
            width = lng("video-params/w").toInt(),
            height = lng("video-params/h").toInt(),
            videoCodec = str("video-format").ifBlank { str("video-codec") },
            fps = fps,
            videoBitrateBps = dbl("video-bitrate"),
            audioBitrateBps = dbl("audio-bitrate"),
            hwdec = str("hwdec-current").ifBlank { "软件" },
            pixelFormat = str("video-params/hw-pixelformat").ifBlank { str("video-params/pixelformat") },
            colorPrimaries = str("video-params/primaries"),
            colorGamma = colorGamma,
            colorMatrix = colorMatrix,
            isDolbyVision = isDv,
            bitsPerComponent = lng("video-params/bits-per-component").toInt(),
            droppedFrames = lng("frame-drop-count"),
            decoderDroppedFrames = lng("decoder-frame-drop-count"),
            audioCodec = str("audio-codec-name"),
            audioChannels = lng("audio-params/channel-count").toInt(),
            audioSampleRate = lng("audio-params/samplerate").toInt(),
            cacheSpeedBytesPerSec = dbl("cache-speed"),
            cacheDurationSec = dbl("demuxer-cache-duration"),
            avSyncSec = dbl("avsync"),
        )
    }

    fun destroy() {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
        cancelPendingAssScaleRechecks()
        cancelVideoWatchdog()
        cancelAvSyncWatchdog()
        lastAddedExternalAssPath = null
        synchronized(assStyleLock) {
            lastAppliedAssStyleOverrides = ""
        }
        detachSurface()
        _exoSubtitleCues.value = emptyList()
        exoEngine.release()
        mpv?.let {
            it.removeObserver(eventObserver)
            it.removeLogObserver(logObserver)
            it.destroy()
        }
        mpv = null
        _state.value = _state.value.copy(isReady = false, isPlaying = false)
    }

    private companion object {
        const val TAG = "AniBoxPlayer"
        const val SPDIF_CODECS = "ac3,eac3,dts,dts-hd,truehd"
        const val DEFAULT_BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        val DV_TOKEN_REGEX = Regex("""(?:^|[^a-z0-9])dv(?:[^a-z0-9]|$)""")
        val HDR_TOKEN_REGEX = Regex("""(?:^|[^a-z0-9])(hdr|hlg|10bit|10-bit)(?:[^a-z0-9]|$)""")
    }
}
