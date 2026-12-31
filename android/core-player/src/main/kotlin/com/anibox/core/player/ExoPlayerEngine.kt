package com.anibox.core.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.MobilePlayTracer
import com.anibox.core.model.MpvMediaStats
import com.anibox.core.model.MpvTrack
import com.anibox.core.model.PlaybackRequest
import java.io.File

/**
 * Media3 ExoPlayer Surface 零拷贝直通内核：
 * - 将 MediaCodec 硬解帧直接输出至 Surface，不经 OpenGL/libplacebo 拷贝与 shader，
 *   完整保留杜比视界 (DOVI RPU) 与 HDR10+ 动态元数据，点亮硬件杜比视界且低功耗省电。
 * - 当遇到不支持的冷门音频/封装格式导致 onPlayerError 时，通过 onFallbackToMpv 通知宿主无缝回退 libmpv 软解。
 */
@OptIn(UnstableApi::class)
class ExoPlayerEngine(
    context: Context,
    private val onStateSnapshot: (ExoSnapshot) -> Unit,
    private val onFallbackToMpv: (request: PlaybackRequest, resumeSec: Double, reason: String) -> Unit,
    private val onPositionTick: (positionSec: Double, durationSec: Double) -> Unit = { _, _ -> },
    private val onSubtitleCues: (List<String>) -> Unit = {},
) {
    data class ExoSnapshot(
        val isLoading: Boolean = false,
        val isBuffering: Boolean = false,
        val isPlaying: Boolean = false,
        val eofReached: Boolean = false,
        val positionSec: Double = 0.0,
        val durationSec: Double = 0.0,
        val speed: Double = 1.0,
        val audioTracks: List<MpvTrack> = emptyList(),
        val subtitleTracks: List<MpvTrack> = emptyList(),
        val currentAid: Int = -1,
        val currentSid: Int = -1,
        val videoWidth: Int = 0,
        val videoHeight: Int = 0,
        val videoFps: Float = 0f,
        val isDolbyVision: Boolean = false,
        val hwdecCurrent: String = "ExoPlayer 直通",
        val error: String? = null,
    )

    private data class TrackRef(
        val trackId: Int,
        val type: Int,
        val group: Tracks.Group,
        val trackIndex: Int,
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var trackSelector: DefaultTrackSelector? = null
    private var currentSurface: Surface? = null
    private var currentRequest: PlaybackRequest? = null
    private var currentSnapshot = ExoSnapshot()
    private val trackRefs = mutableListOf<TrackRef>()
    private var active: Boolean = false
    private var allowFallbackToMpv: Boolean = true
    private var severeLagStreak: Int = 0
    private var droppedFramesTotal: Int = 0
    @Volatile
    private var audioPassthroughEnabled: Boolean = false

    fun setAudioPassthrough(enabled: Boolean) {
        audioPassthroughEnabled = enabled
    }

    private val progressPoller = object : Runnable {
        override fun run() {
            if (!active) return
            val p = player ?: return
            val isPlaying = p.isPlaying
            val isBuffering = p.playbackState == Player.STATE_BUFFERING
            val posSec = p.currentPosition.coerceAtLeast(0L) / 1000.0
            val durSec = p.duration.takeIf { it != C.TIME_UNSET && it > 0L }?.let { it / 1000.0 } ?: 0.0
            onPositionTick(posSec, durSec)
            emitSnapshot(
                currentSnapshot.copy(
                    durationSec = durSec,
                    isPlaying = isPlaying,
                    isBuffering = isBuffering,
                    isLoading = isBuffering && !isPlaying && posSec <= 0.1,
                    eofReached = p.playbackState == Player.STATE_ENDED,
                )
            )
            // 仅在活跃播放或缓冲态继续定时采样；暂停/结束后立即停表，避免切后台 cached 态每 250ms 空转唤醒
            if (isPlaying || isBuffering) {
                mainHandler.postDelayed(this, 250L)
            }
        }
    }

    private fun startProgressPoller() {
        if (!active) return
        mainHandler.removeCallbacks(progressPoller)
        mainHandler.post(progressPoller)
    }

    private fun stopProgressPoller() {
        mainHandler.removeCallbacks(progressPoller)
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!active) return
            val p = player ?: return
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    emitSnapshot(currentSnapshot.copy(isBuffering = true, isLoading = p.currentPosition <= 100L))
                    startProgressPoller()
                }
                Player.STATE_READY -> {
                    val durSec = p.duration.takeIf { it != C.TIME_UNSET && it > 0L }?.let { it / 1000.0 } ?: 0.0
                    emitSnapshot(
                        currentSnapshot.copy(
                            isLoading = false,
                            isBuffering = false,
                            eofReached = false,
                            isPlaying = p.isPlaying,
                            durationSec = durSec,
                            error = null,
                        )
                    )
                    if (p.isPlaying) startProgressPoller() else stopProgressPoller()
                }
                Player.STATE_ENDED -> {
                    stopProgressPoller()
                    emitSnapshot(
                        currentSnapshot.copy(
                            isLoading = false,
                            isBuffering = false,
                            isPlaying = false,
                            eofReached = true,
                        )
                    )
                }
                Player.STATE_IDLE -> {
                    stopProgressPoller()
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!active) return
            emitSnapshot(currentSnapshot.copy(isPlaying = isPlaying))
            if (isPlaying || player?.playbackState == Player.STATE_BUFFERING) {
                startProgressPoller()
            } else {
                stopProgressPoller()
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (!active) return
            val effW = if (videoSize.width > 0 && videoSize.pixelWidthHeightRatio > 0f && videoSize.pixelWidthHeightRatio != 1f) {
                (videoSize.width * videoSize.pixelWidthHeightRatio).toInt().coerceAtLeast(1)
            } else {
                videoSize.width
            }
            emitSnapshot(
                currentSnapshot.copy(
                    videoWidth = effW,
                    videoHeight = videoSize.height,
                )
            )
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (!active) return
            refreshTracks(tracks)
        }

        override fun onCues(cueGroup: CueGroup) {
            if (!active) return
            val lines = cueGroup.cues
                .mapNotNull { cue ->
                    val raw = cue.text?.toString()?.trim().orEmpty()
                    if (raw.isEmpty()) return@mapNotNull null
                    raw.replace(ASS_TAG_REGEX, "")
                        .replace("\\N", "\n", ignoreCase = true)
                        .trim()
                        .takeIf { it.isNotEmpty() }
                }
            onSubtitleCues(lines)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!active) return
            val formatted = ExoErrorFormatter.format(error)
            val reason = formatted.userMessage
            MobilePlayTracer.log(
                "EXO-E",
                "onPlayerError code=${error.errorCodeName} msg=$reason detail=${formatted.technicalDetail}",
            )
            val req = currentRequest
            val resumeSec = if (req?.isLive == true) {
                0.0
            } else {
                (player?.currentPosition ?: 0L).coerceAtLeast(0L) / 1000.0
            }
            if (allowFallbackToMpv && req != null) {
                AppErrorReporter.report(
                    category = "ExoPlayer",
                    summary = "直通内核不支持，已回退 libmpv：$reason",
                    detail = "Code: ${error.errorCodeName}\nDetail: ${formatted.technicalDetail}\nURL: ${MobilePlayTracer.briefUrl(req.url)}",
                )
                stop()
                onFallbackToMpv(req, resumeSec, reason)
                return
            }
            AppErrorReporter.report(
                category = "ExoPlayer",
                summary = "播放失败：$reason",
                detail = "Code: ${error.errorCodeName}\nDetail: ${formatted.technicalDetail}\nURL: ${MobilePlayTracer.briefUrl(req?.url.orEmpty())}",
            )
            emitSnapshot(
                currentSnapshot.copy(
                    isLoading = false,
                    isBuffering = false,
                    isPlaying = false,
                    error = "播放失败：$reason",
                )
            )
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            if (!active) return
            MobilePlayTracer.log("EXO", "videoDecoder=$decoderName initMs=$initializationDurationMs")
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long,
        ) {
            if (!active || droppedFrames <= 0) return
            droppedFramesTotal += droppedFrames
            MobilePlayTracer.log("EXO-SYNC", "dropped=$droppedFrames elapsed=${elapsedMs}ms total=$droppedFramesTotal")
            val req = currentRequest ?: return
            if (!allowFallbackToMpv || req.isLive) return
            val highRate = elapsedMs > 0L && droppedFrames >= 16 && (droppedFrames * 1000L / elapsedMs) >= 8L
            if (highRate || droppedFramesTotal >= 32) {
                triggerSyncFallback("硬件解码持续丢帧(${droppedFrames}帧/${elapsedMs}ms)")
            }
        }

        override fun onVideoFrameProcessingOffset(
            eventTime: AnalyticsListener.EventTime,
            totalProcessingOffsetUs: Long,
            frameCount: Int,
        ) {
            if (!active || frameCount <= 0) return
            val avgOffsetMs = (totalProcessingOffsetUs / frameCount) / 1000L
            // 仅对严重持续滞后计数，规避偶发单帧抖动误切换
            if (avgOffsetMs >= 260L) {
                severeLagStreak++
                MobilePlayTracer.log("EXO-SYNC", "videoLagAvg=${avgOffsetMs}ms frames=$frameCount streak=$severeLagStreak")
                val req = currentRequest ?: return
                if (allowFallbackToMpv && !req.isLive && severeLagStreak >= 3) {
                    triggerSyncFallback("视频解码持续滞后(${avgOffsetMs}ms)")
                }
            } else {
                severeLagStreak = 0
            }
        }
    }

    private fun triggerSyncFallback(reason: String) {
        val req = currentRequest ?: return
        val resumeSec = if (req.isLive) {
            0.0
        } else {
            (player?.currentPosition ?: 0L).coerceAtLeast(0L) / 1000.0
        }
        Log.w(TAG, "ExoPlayer A/V sync guard triggered ($reason), falling back to libmpv @${resumeSec}s")
        stop()
        onFallbackToMpv(req, resumeSec, reason)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun emitSnapshot(next: ExoSnapshot) {
        if (next == currentSnapshot) return
        currentSnapshot = next
        onStateSnapshot(next)
    }

    private fun ensurePlayer(request: PlaybackRequest): ExoPlayer {
        // 每次根据当前请求的 headers 重建 httpDataSourceFactory，防止不同源的鉴权头互相污染；
        // 对齐 Zerk-Play：默认 UA 统一采用标准浏览器 UA，绝不用非浏览器 UA 覆盖网盘/STRM 签名身份。
        val defaultUa =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"
        val ua = request.userAgent?.takeIf { it.isNotBlank() } ?: defaultUa
        val httpProps = buildMap {
            request.headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
            }
            if (!request.referer.isNullOrBlank()) {
                put("Referer", request.referer!!)
            }
        }
        val httpFactory = RedirectSafeOkHttpDataSourceFactory(
            userAgent = ua,
            defaultHeaders = httpProps,
        )
        // 用 DefaultDataSource.Factory 包装，确保 http/https 走安全重定向 OkHttp，file/content 离线视频与本地字幕走原生数据源
        val dataSourceFactory = DefaultDataSource.Factory(appContext, httpFactory)

        val mediaSourceFactory = DefaultMediaSourceFactory(appContext)
            .setDataSourceFactory(dataSourceFactory)

        val existing = player
        if (existing != null) {
            existing.removeAnalyticsListener(analyticsListener)
            existing.removeListener(listener)
            existing.release()
        }
        val selector = DefaultTrackSelector(appContext).apply {
            parameters = buildUponParameters()
                .setPreferredTextLanguage("zh")
                .apply {
                    if (audioPassthroughEnabled) {
                        setAllowAudioMixedMimeTypeAdaptiveness(true)
                        setExceedAudioConstraintsIfNecessary(true)
                    }
                }
                .build()
        }
        trackSelector = selector
        val renderersFactory = DefaultRenderersFactory(appContext)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)
        val budget = PlaybackBudget.resolve(appContext, isSoftwareDecode = false)
        val isUltraLowRam = budget.totalRamGb <= 1.5f || budget.isLowRamDevice
        val loadControl = when {
            request.isLive -> {
                // 直播低延迟稳态缓冲：首帧 1s 秒开 + 2.5s~15s 缓冲窗口，保证 HLS 直播音画零漂移
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(2_500, if (isUltraLowRam) 10_000 else 15_000, 1_000, 2_000)
                    .build()
            }
            request.preferDirectEngine -> {
                // 短剧/直链 MP4 快启稳态缓冲：1s 首帧秒开 + 8s~30s 平滑缓存
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        if (isUltraLowRam) 5_000 else 8_000,
                        if (isUltraLowRam) 18_000 else 30_000,
                        1_000,
                        2_000,
                    )
                    .build()
            }
            isUltraLowRam -> {
                // 1GB/低配老电视盒点播省内存缓冲，防止触发系统 LMK 杀进程
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(8_000, 22_000, 1_500, 3_000)
                    .build()
            }
            else -> {
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 50_000, 1_500, 3_000)
                    .build()
            }
        }
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val nextPlayer = ExoPlayer.Builder(appContext, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setTrackSelector(selector)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, false)
            // 严禁 ExoPlayer 自动调用 Surface.setFrameRate 在 30Hz/60Hz 间频繁横跳，
            // 刷新率匹配由宿主 AFR 控制器统一管理，避免破坏 VideoFrameReleaseHelper 同步时钟。
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .build()
        nextPlayer.addListener(listener)
        nextPlayer.addAnalyticsListener(analyticsListener)
        currentSurface?.let { nextPlayer.setVideoSurface(it) }
        player = nextPlayer
        return nextPlayer
    }

    fun attachSurface(surface: Surface) {
        runOnMain {
            currentSurface = surface
            if (active) {
                player?.setVideoSurface(surface)
            }
        }
    }

    fun detachSurface() {
        runOnMain {
            currentSurface = null
            player?.clearVideoSurface()
        }
    }

    fun load(
        request: PlaybackRequest,
        allowFallback: Boolean = true,
        deferStartSeek: Boolean = false,
    ) {
        runOnMain {
            active = true
            allowFallbackToMpv = allowFallback
            severeLagStreak = 0
            droppedFramesTotal = 0
            currentRequest = request
            trackRefs.clear()
            onSubtitleCues(emptyList())
            val startMs = (request.startPositionSec.coerceAtLeast(0.0) * 1000.0).toLong()
            val isDvHint = request.hdrHint?.contains("dolby", ignoreCase = true) == true ||
                request.hdrHint?.contains("dovi", ignoreCase = true) == true ||
                request.title.contains("dolby", ignoreCase = true) ||
                request.title.contains("dovi", ignoreCase = true) ||
                request.url.contains("dovi", ignoreCase = true) ||
                request.url.contains("dvhe", ignoreCase = true) ||
                request.url.contains("dvh1", ignoreCase = true)

            emitSnapshot(
                ExoSnapshot(
                    isLoading = true,
                    isBuffering = true,
                    isPlaying = false,
                    positionSec = request.startPositionSec.coerceAtLeast(0.0),
                    isDolbyVision = isDvHint,
                    hwdecCurrent = "ExoPlayer 直通",
                )
            )
            MobilePlayTracer.log(
                "EXO",
                "load url=${MobilePlayTracer.briefUrl(request.url)} startMs=$startMs surface=${currentSurface != null}",
            )
            val p = ensurePlayer(request)
            val mediaItemBuilder = MediaItem.Builder()
                .setUri(Uri.parse(request.url))
            val explicitMime = request.mimeType?.trim()?.takeIf { it.isNotEmpty() }
            if (explicitMime != null) {
                mediaItemBuilder.setMimeType(explicitMime)
            } else if (request.url.contains(".m3u8", ignoreCase = true)) {
                mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            val subConfigs = request.subtitlePaths.mapNotNull { path ->
                val f = File(path)
                val mime = when {
                    path.endsWith(".ass", true) || path.endsWith(".ssa", true) -> MimeTypes.TEXT_SSA
                    path.endsWith(".vtt", true) -> MimeTypes.TEXT_VTT
                    else -> MimeTypes.APPLICATION_SUBRIP
                }
                val uri = if (f.exists()) Uri.fromFile(f) else Uri.parse(path)
                MediaItem.SubtitleConfiguration.Builder(uri)
                    .setMimeType(mime)
                    .setLanguage("zh")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
            }
            if (subConfigs.isNotEmpty()) {
                mediaItemBuilder.setSubtitleConfigurations(subConfigs)
            }
            if (request.isLive) {
                // 直播流使用 C.TIME_UNSET 贴合实时边缘，切勿传 0L 强跳窗口开头导致延迟与卡顿
                p.setMediaItem(mediaItemBuilder.build())
            } else {
                p.setMediaItem(mediaItemBuilder.build(), if (!deferStartSeek && startMs > 500L) startMs else 0L)
            }
            p.prepare()
            if (!request.isLive && deferStartSeek && startMs > 500L) {
                p.seekTo(startMs)
            }
            p.playWhenReady = true
            startProgressPoller()
        }
    }

    fun togglePause() {
        runOnMain {
            val p = player ?: return@runOnMain
            if (p.playbackState == Player.STATE_ENDED) {
                p.seekTo(0L)
                p.playWhenReady = true
                emitSnapshot(currentSnapshot.copy(eofReached = false, isPlaying = true, positionSec = 0.0))
                startProgressPoller()
                return@runOnMain
            }
            val nextPlay = !p.playWhenReady
            p.playWhenReady = nextPlay
            emitSnapshot(currentSnapshot.copy(isPlaying = nextPlay))
            if (nextPlay) startProgressPoller() else stopProgressPoller()
        }
    }

    fun pause() {
        runOnMain {
            stopProgressPoller()
            player?.playWhenReady = false
            emitSnapshot(currentSnapshot.copy(isPlaying = false))
        }
    }

    fun resume() {
        runOnMain {
            player?.playWhenReady = true
            emitSnapshot(currentSnapshot.copy(isPlaying = true))
            startProgressPoller()
        }
    }

    fun seekTo(positionSec: Double) {
        runOnMain {
            val nextPos = positionSec.coerceAtLeast(0.0)
            val targetMs = (nextPos * 1000.0).toLong()
            player?.seekTo(targetMs)
            onPositionTick(nextPos, currentSnapshot.durationSec)
            emitSnapshot(currentSnapshot.copy(positionSec = nextPos))
        }
    }

    fun seekBy(deltaSec: Double) {
        runOnMain {
            val p = player ?: return@runOnMain
            val nextMs = (p.currentPosition + (deltaSec * 1000.0).toLong()).coerceAtLeast(0L)
            val durMs = p.duration
            val clamped = if (durMs != C.TIME_UNSET && durMs > 0L) nextMs.coerceAtMost(durMs) else nextMs
            p.seekTo(clamped)
            val sec = clamped / 1000.0
            onPositionTick(sec, currentSnapshot.durationSec)
            emitSnapshot(currentSnapshot.copy(positionSec = sec))
        }
    }

    fun setSpeed(speed: Double) {
        runOnMain {
            val clamped = speed.coerceIn(0.25, 4.0).toFloat()
            player?.playbackParameters = PlaybackParameters(clamped)
            emitSnapshot(currentSnapshot.copy(speed = clamped.toDouble()))
        }
    }

    fun selectAudioTrack(id: Int) {
        runOnMain {
            val p = player ?: return@runOnMain
            val ref = trackRefs.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.trackId == id } ?: return@runOnMain
            val override = TrackSelectionOverride(ref.group.mediaTrackGroup, listOf(ref.trackIndex))
            p.trackSelectionParameters = p.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .setOverrideForType(override)
                .build()
            emitSnapshot(currentSnapshot.copy(currentAid = id))
        }
    }

    fun selectSubtitleTrack(id: Int) {
        runOnMain {
            val p = player ?: return@runOnMain
            if (id <= 0) {
                p.trackSelectionParameters = p.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .build()
                onSubtitleCues(emptyList())
                emitSnapshot(currentSnapshot.copy(currentSid = -1))
                return@runOnMain
            }
            val ref = trackRefs.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.trackId == id } ?: return@runOnMain
            val override = TrackSelectionOverride(ref.group.mediaTrackGroup, listOf(ref.trackIndex))
            p.trackSelectionParameters = p.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setOverrideForType(override)
                .build()
            emitSnapshot(currentSnapshot.copy(currentSid = id))
        }
    }

    fun addExternalSubtitle(path: String, select: Boolean = true) {
        runOnMain {
            val p = player ?: return@runOnMain
            val req = currentRequest ?: return@runOnMain
            val curPosSec = p.currentPosition.coerceAtLeast(0L) / 1000.0
            val nextReq = req.copy(
                startPositionSec = curPosSec,
                subtitlePaths = (req.subtitlePaths + path).distinct(),
            )
            load(nextReq, allowFallback = allowFallbackToMpv)
            if (!select) return@runOnMain
        }
    }

    fun currentPositionSec(): Double = currentSnapshot.positionSec

    fun stop() {
        runOnMain {
            active = false
            mainHandler.removeCallbacks(progressPoller)
            trackRefs.clear()
            onSubtitleCues(emptyList())
            player?.let {
                it.playWhenReady = false
                it.stop()
                it.clearMediaItems()
                it.clearVideoSurface()
            }
            emitSnapshot(
                currentSnapshot.copy(
                    isLoading = false,
                    isBuffering = false,
                    isPlaying = false,
                    eofReached = false,
                )
            )
        }
    }

    fun release() {
        runOnMain {
            active = false
            severeLagStreak = 0
            droppedFramesTotal = 0
            mainHandler.removeCallbacks(progressPoller)
            trackRefs.clear()
            onSubtitleCues(emptyList())
            player?.let {
                it.removeAnalyticsListener(analyticsListener)
                it.removeListener(listener)
                it.release()
            }
            player = null
            trackSelector = null
            currentSurface = null
        }
    }

    fun collectStats(): MpvMediaStats {
        val p = player
        val vf: Format? = p?.videoFormat
        val af: Format? = p?.audioFormat
        val mime = vf?.sampleMimeType.orEmpty().lowercase()
        val codecs = vf?.codecs.orEmpty().lowercase()
        val isDv = currentSnapshot.isDolbyVision ||
            mime.contains("dolby-vision") ||
            codecs.contains("dvhe") ||
            codecs.contains("dvh1")
        val colorTransfer = vf?.colorInfo?.colorTransfer ?: Format.NO_VALUE
        val gamma = when (colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> if (isDv) "dolby-vision" else "pq"
            C.COLOR_TRANSFER_HLG -> "hlg"
            else -> ""
        }
        val colorSpace = vf?.colorInfo?.colorSpace ?: Format.NO_VALUE
        val primaries = when (colorSpace) {
            C.COLOR_SPACE_BT2020 -> "bt.2020"
            C.COLOR_SPACE_BT709 -> "bt.709"
            C.COLOR_SPACE_BT601 -> "bt.601"
            else -> ""
        }
        val bufMs = if (p != null) (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L) else 0L
        return MpvMediaStats(
            width = vf?.width?.takeIf { it > 0 } ?: currentSnapshot.videoWidth,
            height = vf?.height?.takeIf { it > 0 } ?: currentSnapshot.videoHeight,
            videoCodec = codecs.ifBlank { mime }.ifBlank { "-" },
            fps = vf?.frameRate?.takeIf { it > 0f }?.toDouble() ?: 0.0,
            videoBitrateBps = vf?.bitrate?.takeIf { it > 0 }?.toDouble() ?: 0.0,
            audioBitrateBps = af?.bitrate?.takeIf { it > 0 }?.toDouble() ?: 0.0,
            hwdec = "ExoPlayer 直通 (Surface)",
            pixelFormat = "Zero-Copy",
            colorPrimaries = primaries,
            colorGamma = gamma,
            colorMatrix = if (isDv) "dolbyvision" else "",
            isDolbyVision = isDv,
            bitsPerComponent = if (isDv || gamma.isNotEmpty()) 10 else 8,
            audioCodec = af?.sampleMimeType?.substringAfter('/')?.uppercase().orEmpty(),
            audioChannels = af?.channelCount?.takeIf { it > 0 } ?: 0,
            audioSampleRate = af?.sampleRate?.takeIf { it > 0 } ?: 0,
            cacheDurationSec = bufMs / 1000.0,
        )
    }

    private fun refreshTracks(tracks: Tracks) {
        trackRefs.clear()
        val audios = mutableListOf<MpvTrack>()
        val subs = mutableListOf<MpvTrack>()
        var nextAid = 1
        var nextSid = 1
        var selectedAid = -1
        var selectedSid = -1
        var detectedDv = currentSnapshot.isDolbyVision
        var detectedFps = currentSnapshot.videoFps

        for (group in tracks.groups) {
            val type = group.type
            if (type == C.TRACK_TYPE_VIDEO) {
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    val mime = fmt.sampleMimeType.orEmpty().lowercase()
                    val codecs = fmt.codecs.orEmpty().lowercase()
                    if (mime.contains("dolby-vision") || codecs.contains("dvhe") || codecs.contains("dvh1")) {
                        detectedDv = true
                    }
                    if (fmt.frameRate > 1f && (group.isTrackSelected(i) || detectedFps <= 0f)) {
                        detectedFps = fmt.frameRate
                    }
                }
                continue
            }
            if (type != C.TRACK_TYPE_AUDIO && type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                val fmt = group.getTrackFormat(i)
                val selected = group.isTrackSelected(i)
                val id = if (type == C.TRACK_TYPE_AUDIO) nextAid++ else nextSid++
                trackRefs.add(TrackRef(trackId = id, type = type, group = group, trackIndex = i))
                val track = MpvTrack(
                    id = id,
                    type = if (type == C.TRACK_TYPE_AUDIO) "audio" else "sub",
                    title = fmt.label.orEmpty(),
                    lang = fmt.language.orEmpty(),
                    codec = fmt.sampleMimeType?.substringAfter('/').orEmpty(),
                    selected = selected,
                    external = false,
                    channels = fmt.channelCount.takeIf { it > 0 } ?: 0,
                )
                if (type == C.TRACK_TYPE_AUDIO) {
                    audios.add(track)
                    if (selected) selectedAid = id
                } else {
                    subs.add(track)
                    if (selected) selectedSid = id
                }
            }
        }
        emitSnapshot(
            currentSnapshot.copy(
                audioTracks = audios,
                subtitleTracks = subs,
                currentAid = selectedAid,
                currentSid = selectedSid,
                videoFps = detectedFps,
                isDolbyVision = detectedDv,
            )
        )
    }

    companion object {
        private const val TAG = "ExoPlayerEngine"
        private val ASS_TAG_REGEX = Regex("""\{[^}]*\}""")
    }
}
