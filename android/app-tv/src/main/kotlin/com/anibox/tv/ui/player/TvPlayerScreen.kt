package com.anibox.tv.ui.player

import android.app.Activity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnPlayInfo
import com.anibox.core.model.FnSession
import com.anibox.core.model.FnTrackItem
import com.anibox.core.model.MpvMediaStats
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.model.VideoAspectMode
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.core.player.PlayerEngineCapabilities
import com.anibox.core.tvbox.OnlineSourceSessionCache
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.app.TvImageCache
import com.anibox.tv.data.TvDanmakuAutoMatcher
import com.anibox.tv.data.TvPerformanceMode
import com.anibox.tv.data.TvSmartSkipSegment
import com.anibox.tv.data.TvWatchRecord
import com.anibox.tv.diagnostics.TvPlayerCrashGuard
import com.anibox.tv.player.TvDisplayRefreshController
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.diagnostics.TvLogReportBus
import com.anibox.tv.ui.navigation.TvOnlinePlayRoute
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val UP_NEXT_LEAD_SEC = 10.0

/**
 * 大屏全功能点播播放器（对标 izuko-tv Prime Video 风格单状态机 + 唯一根按键路由）：
 * - 纯视频态（HIDDEN）：贴底 2dp 极细进度条 + 中央双竖杠暂停 / 圆弧快进退渐隐反馈 + 长按确认键 2.0x 顶部药丸；
 *   短按左右不唤出控制层，连按或长按左右平滑升级进入拖拽预览态（圆点脱离加速滑行 + 上方时间气泡）；
 * - 控制层（CONTROLS）：180dp 顶栏（透明 Logo/大标题 + 集副标题 + 轻规格行 + 右上实时时钟）+
 *   380dp 底栏三层结构（胶囊行与 L2 吸底面板 + 独立可聚焦精细进度条 + 可收起纯白极简图标行）；
 * - 底部选集条（16:9 四卡横排）：图标行按下键无缝切换展开，并直接承载片尾「接下来播放」顺时针倒计时描边环；
 * - 轻透玻璃居中弹窗：字幕（含 NAS 外挂字幕）/ 音轨透传 / 倍速 / 画面比例 / 内核超分 AFR / 弹幕设置 + 左上紧凑等宽统计层。
 */
@Composable
fun TvPlayerScreen(
    initialTargetGuid: String,
    initialTitle: String,
    seriesTitle: String,
    episodes: List<FnEpisode>,
    preferredMediaGuid: String?,
    fromStart: Boolean,
    session: FnSession?,
    onBack: () -> Unit,
    logoUrl: String? = null,
    fallbackBackdrop: String? = null,
    onlinePlay: TvOnlinePlayRoute? = null,
) {
    val context = LocalContext.current
    val container = LocalTvContainer.current
    val controller = container.playerController
    val palette = TvThemeTokens.palette
    val scope = rememberCoroutineScope()

    val playerState by controller.state.collectAsState()
    val positionSec by controller.playbackPositionSec.collectAsState()
    val exoSubtitleCues by controller.exoSubtitleCues.collectAsState()
    val playerPrefs by container.prefStore.playerPrefs.collectAsState()
    val danmakuPrefs by container.prefStore.danmakuPrefs.collectAsState()
    val nasPrefs by container.prefStore.nasIptvPrefs.collectAsState()

    val afrController = remember(context) { TvDisplayRefreshController(context as? Activity) }
    val overlay = remember { TvPlayerOverlayState() }

    val initialMappedEpisodes = remember(onlinePlay, episodes) {
        if (onlinePlay != null) {
            val inferredSeason = TvPlayerTitleFormatter.extractSeasonNumber(onlinePlay.context.workTitle) ?: 1
            val isMultiEp = onlinePlay.context.episodes.size > 1
            onlinePlay.context.episodes.mapIndexed { idx, ep ->
                val epNum = TvPlayerTitleFormatter.extractEpisodeNumber(ep.name)
                    ?: if (isMultiEp) idx + 1 else 0
                val epSeason = TvPlayerTitleFormatter.extractSeasonNumber(ep.name) ?: inferredSeason
                FnEpisode(
                    guid = "online:$idx",
                    title = ep.name,
                    episodeNumber = epNum,
                    seasonNumber = if (epNum > 0) epSeason else 0,
                )
            }
        } else {
            episodes
        }
    }

    var currentGuid by remember(initialTargetGuid) { mutableStateOf(initialTargetGuid) }
    var currentTitle by remember(initialTargetGuid) { mutableStateOf(initialTitle) }
    var resolvedSeriesTitle by remember(initialTargetGuid, seriesTitle) { mutableStateOf(seriesTitle) }
    var resolvedSeasonNum by remember(initialTargetGuid) { mutableIntStateOf(1) }
    var resolvedEpisodeNum by remember(initialTargetGuid) { mutableIntStateOf(0) }
    var resolvedEpisodeTitle by remember(initialTargetGuid) { mutableStateOf("") }
    var resolvedIsMovie by remember(initialTargetGuid) { mutableStateOf(false) }
    var resolvedIsPersonalVideo by remember(initialTargetGuid) { mutableStateOf(false) }
    var resolvedReleaseYear by remember(initialTargetGuid) { mutableStateOf("") }
    var danmakuReloadTick by remember { mutableIntStateOf(0) }
    var reloadAttempt by remember { mutableIntStateOf(0) }
    var resolvedEpisodes by remember(initialTargetGuid, initialMappedEpisodes) { mutableStateOf(initialMappedEpisodes) }
    var resolvedLogoUrl by remember(initialTargetGuid, logoUrl) { mutableStateOf(logoUrl) }
    var resolvedFallbackBackdrop by remember(initialTargetGuid, fallbackBackdrop) { mutableStateOf(fallbackBackdrop) }
    var activePlayInfo by remember { mutableStateOf<FnPlayInfo?>(null) }
    var initialOnlineReqConsumed by remember(onlinePlay) { mutableStateOf(false) }
    var nasSubtitles by remember { mutableStateOf<List<FnTrackItem>>(emptyList()) }
    var danmakuItems by remember { mutableStateOf<List<DanmakuItem>>(emptyList()) }
    var danmakuStatus by remember { mutableStateOf("") }
    var smartSkipSegment by remember { mutableStateOf<TvSmartSkipSegment?>(null) }
    var mediaStats by remember { mutableStateOf(MpvMediaStats()) }
    var loadError by remember { mutableStateOf<String?>(null) }

    var introSkippedForGuid by remember { mutableStateOf("") }
    var introPromptDismissedForGuid by remember { mutableStateOf("") }
    var outroSkippedForGuid by remember { mutableStateOf("") }
    var outroPromptDismissedForGuid by remember { mutableStateOf("") }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    var skipTipFocused by remember { mutableStateOf(false) }

    // 根路由按键追踪状态（全部局部维护，不触发外层无效重组）
    var confirmKeyHeld by remember { mutableStateOf(false) }
    var confirmHoldTick by remember { mutableIntStateOf(0) }
    var savedSpeedBeforeHold by remember { mutableDoubleStateOf(1.0) }
    var confirmDownOnSkipTip by remember { mutableStateOf(false) }
    var downKeyLatched by remember { mutableStateOf(false) }
    var scrubHoldKey by remember { mutableStateOf<Key?>(null) }
    var scrubHoldRepeats by remember { mutableIntStateOf(0) }

    val rootFocus = remember { FocusRequester() }
    val progressFocus = remember { FocusRequester() }
    val bottomRowFirstFocus = remember { FocusRequester() }
    val skipTipFocus = remember { FocusRequester() }
    val ownedGenRef = remember { AtomicLong(-1L) }
    val stoppedRef = remember { AtomicBoolean(false) }

    val activeLogReportReq by TvLogReportBus.activeRequest.collectAsState()
    val hasPlaybackError = loadError != null || !playerState.error.isNullOrBlank()

    // 播放或加载出错时自动记入 TV 报错日志仓库，供扫码一键发工单时自动置顶
    LaunchedEffect(loadError, playerState.error) {
        val errText = loadError?.takeIf { it.isNotBlank() } ?: playerState.error?.takeIf { it.isNotBlank() }
        if (!errText.isNullOrBlank()) {
            AppErrorReporter.report(
                category = "TV播放",
                summary = "${currentTitle.ifBlank { seriesTitle }}：$errText",
                detail = "Engine=${playerState.activeEngine.key} Hwdec=${playerPrefs.hwdecMode} Shader=${playerPrefs.defaultShader.key} Online=${onlinePlay != null}",
            )
        }
    }

    // 每次进入/切换片源时同步落盘播放熔断标记，原生闪退后下次启动自动安全降级并引导扫码发日志
    LaunchedEffect(currentGuid, playerPrefs.engineMode, playerPrefs.defaultShader, playerPrefs.hwdecMode) {
        TvPlayerCrashGuard.markPlaybackEntered(
            context = context,
            engineMode = playerPrefs.engineMode,
            shader = playerPrefs.defaultShader,
            hwdecMode = playerPrefs.hwdecMode,
            title = currentTitle.ifBlank { seriesTitle },
        )
    }

    val activeEpisodeGuid = remember(activePlayInfo?.itemGuid, currentGuid) {
        activePlayInfo?.itemGuid?.takeIf { it.isNotBlank() } ?: currentGuid
    }
    val currentEpIdx = remember(resolvedEpisodes, activeEpisodeGuid, currentGuid) {
        resolvedEpisodes.indexOfFirst { it.guid == activeEpisodeGuid }
            .takeIf { it >= 0 }
            ?: resolvedEpisodes.indexOfFirst { it.guid == currentGuid }
    }
    val currentEpisode = remember(resolvedEpisodes, currentEpIdx) {
        resolvedEpisodes.getOrNull(currentEpIdx)
    }
    val nextEpisode = remember(resolvedEpisodes, currentEpIdx) {
        if (currentEpIdx in 0 until resolvedEpisodes.lastIndex) resolvedEpisodes[currentEpIdx + 1] else null
    }

    val effectiveSeriesTitle = remember(resolvedSeriesTitle, seriesTitle) {
        resolvedSeriesTitle.ifBlank { seriesTitle }
    }
    val episodeSubtitle = remember(
        currentEpisode,
        resolvedSeasonNum,
        resolvedEpisodeNum,
        resolvedEpisodeTitle,
        currentTitle,
        effectiveSeriesTitle,
        resolvedIsMovie,
        resolvedIsPersonalVideo,
    ) {
        val epSeason = currentEpisode?.seasonNumber?.takeIf { it > 0 }
            ?: if (resolvedIsPersonalVideo) 0 else resolvedSeasonNum
        val epNum = currentEpisode?.episodeNumber?.takeIf { it > 0 } ?: resolvedEpisodeNum
        val rawEpTitle = currentEpisode?.title?.takeIf { it.isNotBlank() }
            ?: resolvedEpisodeTitle.takeIf { it.isNotBlank() }
        val isPersonal = resolvedIsPersonalVideo || (currentEpisode != null && currentEpisode.seasonNumber == 0 && epNum > 0)
        TvPlayerTitleFormatter.formatTopSubtitle(
            seriesTitle = effectiveSeriesTitle,
            seasonNumber = epSeason,
            episodeNumber = epNum,
            rawEpisodeTitle = rawEpTitle,
            fallbackTitle = currentTitle,
            isMovie = resolvedIsMovie,
            isPersonalVideo = isPersonal,
        )
    }

    // 片头跳过区间（优先 NAS 音频指纹智能分段，其次本地手动设置）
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
        positionSec < effectiveIntroEnd - 1.5 &&
        !overlay.upNextCountdown

    // 片尾跳过区间（优先 NAS 音频指纹片尾起点，其次手动设定片尾秒数，需存在下一集）
    val explicitOutroStart = remember(smartSkipSegment, playerState.durationSec, playerPrefs.skipOutroSec) {
        val dur = playerState.durationSec
        if (dur <= 30.0) return@remember 0.0
        val nasCredits = smartSkipSegment?.takeIf { it.hasCredits }?.creditsStart ?: 0.0
        val manualOutro = playerPrefs.skipOutroSec.toDouble()
        when {
            nasCredits > 30.0 && dur - nasCredits <= 210.0 -> nasCredits
            manualOutro > 5.0 && dur > manualOutro + 30.0 -> dur - manualOutro
            else -> 0.0
        }
    }
    val inOutroWindow = nextEpisode != null &&
        explicitOutroStart > 30.0 &&
        outroSkippedForGuid != currentGuid &&
        outroPromptDismissedForGuid != currentGuid &&
        positionSec >= explicitOutroStart &&
        !playerState.eofReached

    val showAnySkipTip = (inIntroWindow || inOutroWindow) && overlay.activeDialog == null
    val activeSkipLabel = when {
        inIntroWindow -> "按 OK 跳过片头"
        inOutroWindow -> "按 OK 跳过片尾"
        else -> "跳过片头"
    }

    // 进度条章节圆点比例（智能片头/片尾分段起止点）
    val chapterRatios = remember(smartSkipSegment, playerState.durationSec, playerPrefs.skipIntroSec, playerPrefs.skipOutroSec) {
        val dur = playerState.durationSec
        if (dur <= 30.0) {
            emptyList()
        } else {
            buildList {
                smartSkipSegment?.let { seg ->
                    if (seg.hasIntro) {
                        if (seg.introStart > 2.0) add((seg.introStart / dur).toFloat())
                        add((seg.introEnd / dur).toFloat())
                    }
                    if (seg.hasCredits) {
                        add((seg.creditsStart / dur).toFloat())
                    }
                } ?: run {
                    if (playerPrefs.skipIntroSec in 10 until dur.toInt()) {
                        add((playerPrefs.skipIntroSec / dur).toFloat())
                    }
                    if (playerPrefs.skipOutroSec in 10 until dur.toInt()) {
                        add(((dur - playerPrefs.skipOutroSec) / dur).toFloat())
                    }
                }
            }.filter { it in 0.01f..0.99f }
        }
    }

    fun persistAndReportProgressSnapshot(
        infoSnapshot: FnPlayInfo?,
        pos: Double,
        dur: Double,
        guidSnapshot: String,
    ) {
        if (pos <= 1.0 || dur <= 5.0) return
        val onlineCb = onlinePlay?.context?.onProgressUpdate
        if (onlineCb != null) {
            val idx = guidSnapshot.removePrefix("online:").toIntOrNull()
                ?: onlinePlay.context.currentIndex
            runCatching { onlineCb(idx, pos, dur) }
            return
        }
        if (infoSnapshot == null || infoSnapshot.isLive || onlinePlay != null || session == null) return
        val epHit = resolvedEpisodes.firstOrNull { it.guid == infoSnapshot.itemGuid || it.guid == guidSnapshot }
        val seasonNum = epHit?.seasonNumber?.takeIf { it > 0 } ?: resolvedSeasonNum
        val epNum = epHit?.episodeNumber?.takeIf { it > 0 } ?: resolvedEpisodeNum
        val epTitle = epHit?.title?.takeIf { it.isNotBlank() } ?: resolvedEpisodeTitle
        val seriesName = effectiveSeriesTitle.ifBlank { seriesTitle }

        // 1) 同步 0ms 写入跨页进度总线 + 本地最近观看记录，确保退回详情页/首页首帧即为最新进度
        container.playbackSyncBus.recordLocalProgress(
            itemGuid = infoSnapshot.itemGuid,
            seriesTitle = seriesName,
            seasonNumber = seasonNum,
            episodeNumber = epNum,
            episodeTitle = epTitle,
            positionSec = pos,
            durationSec = dur,
        )
        container.prefStore.recordWatch(
            TvWatchRecord(
                guid = infoSnapshot.itemGuid,
                title = currentTitle.ifBlank { infoSnapshot.title },
                subtitle = formatClock(pos),
                positionSec = pos,
                durationSec = dur,
            ),
        )
        // 2) 通过应用级 appScope 后台上报飞牛服务器（绝不随 TvPlayerScreen 销毁而被 cancel），
        //    上报落库成功后触发全站 syncTick 通知详情页与首页拉取飞牛权威进度。
        container.appScope.launch {
            container.mediaRepository.reportPlayProgress(session, infoSnapshot, pos, dur)
                .onSuccess { container.playbackSyncBus.notifyServerSynced() }
        }
    }

    fun triggerSkipIntro() {
        if (effectiveIntroEnd <= 1.0) return
        introSkippedForGuid = currentGuid
        controller.seekTo(effectiveIntroEnd)
        val label = if (smartSkipSegment?.hasIntro == true) "已智能跳过片头" else "已跳过片头"
        TvToastBus.show(label)
    }

    fun switchToEpisode(ep: FnEpisode) {
        if (ep.guid == currentGuid) {
            overlay.hideAll()
            return
        }
        // 切集前立即落盘并上报当前集最终进度，避免最后不足 8 秒的播放记录丢失
        persistAndReportProgressSnapshot(
            infoSnapshot = activePlayInfo,
            pos = controller.currentPositionSec,
            dur = controller.state.value.durationSec,
            guidSnapshot = currentGuid,
        )
        overlay.resetForNewEpisode()
        overlay.hideAll()
        currentGuid = ep.guid
        resolvedSeasonNum = if (ep.seasonNumber > 0) ep.seasonNumber else 0
        resolvedEpisodeNum = ep.episodeNumber.coerceAtLeast(0)
        resolvedEpisodeTitle = ep.title
        resolvedIsPersonalVideo = ep.seasonNumber == 0 && ep.episodeNumber > 0
        currentTitle = if (ep.episodeNumber > 0 && effectiveSeriesTitle.isNotBlank()) {
            "$effectiveSeriesTitle 第 ${ep.episodeNumber} 集"
        } else {
            ep.title
        }
    }

    fun triggerSkipOutro() {
        val next = nextEpisode ?: return
        outroSkippedForGuid = currentGuid
        val label = if (smartSkipSegment?.hasCredits == true) "已智能跳过片尾，连播下一集" else "已跳过片尾，连播下一集"
        TvToastBus.show(label)
        switchToEpisode(next)
    }

    fun triggerActiveSkip() {
        when {
            inIntroWindow -> triggerSkipIntro()
            inOutroWindow -> triggerSkipOutro()
        }
    }

    // 1. 拉取播放直链、外挂字幕、NAS 智能分段与弹幕并起播
    LaunchedEffect(currentGuid, preferredMediaGuid, reloadAttempt) {
        loadError = null
        nasSubtitles = emptyList()
        danmakuItems = emptyList()
        danmakuStatus = ""
        smartSkipSegment = null
        overlay.resetForNewEpisode()
        controller.prepareForSwitch()

        controller.setPreferredEngineMode(playerPrefs.engineMode)
        controller.setHwdec(playerPrefs.hwdecMode)
        controller.setSubtitleScale(playerPrefs.subtitleScale)
        controller.setAudioPassthrough(playerPrefs.audioPassthrough)

        // 1A. 在线源直链播放模式（免飞牛登录直连播放，支持选集条无缝切集、透明 Logo 补拉与多源弹幕自动匹配）
        if (onlinePlay != null) {
            val ctx = onlinePlay.context
            val targetIdx = currentGuid.removePrefix("online:").toIntOrNull() ?: ctx.currentIndex
            val targetEp = ctx.episodes.getOrNull(targetIdx)
            if (targetEp == null) {
                loadError = "无效的在线分集"
                return@LaunchedEffect
            }
            val isMultiEp = ctx.episodes.size > 1
            val parsedSeason = TvPlayerTitleFormatter.extractSeasonNumber(targetEp.name)
                ?: TvPlayerTitleFormatter.extractSeasonNumber(ctx.workTitle)
                ?: 1
            val parsedEpNum = TvPlayerTitleFormatter.extractEpisodeNumber(targetEp.name)
                ?: if (isMultiEp) targetIdx + 1 else 0
            resolvedSeriesTitle = ctx.workTitle.ifBlank { seriesTitle }
            resolvedSeasonNum = if (parsedEpNum > 0) parsedSeason else 0
            resolvedEpisodeNum = parsedEpNum
            resolvedEpisodeTitle = targetEp.name
            resolvedIsMovie = !isMultiEp && parsedEpNum <= 0
            resolvedIsPersonalVideo = false
            currentTitle = "${ctx.workTitle} ${targetEp.name}".trim()
            OnlineSourceSessionCache.updateLastPlayed(ctx.workTitle, targetEp.url)

            // 后台异步补齐在线源作品透明 Logo（直链短剧模式不额外请求 TMDB，避免无效网络与误配）
            if (resolvedLogoUrl.isNullOrBlank() && !ctx.directStreamMode) {
                launch {
                    val workName = resolvedSeriesTitle.ifBlank { seriesTitle }
                    val isMovieHint = resolvedIsMovie
                    val cached = TvImageCache.getCachedLogo(context, title = workName, isMovie = isMovieHint)
                    if (!cached.isNullOrBlank()) {
                        resolvedLogoUrl = cached
                    } else if (container.tmdbLogoClient.isConfigured && workName.isNotBlank()) {
                        val fetched = runCatching {
                            container.tmdbLogoClient.findTitleLogoUrl(title = workName, isMovie = isMovieHint)
                        }.getOrNull()
                        if (!fetched.isNullOrBlank()) {
                            TvImageCache.putCachedLogo(context, fetched, title = workName, isMovie = isMovieHint)
                            resolvedLogoUrl = fetched
                        }
                    }
                }
            }

            val requestRes = if (!initialOnlineReqConsumed && reloadAttempt == 0 && targetIdx == ctx.currentIndex) {
                initialOnlineReqConsumed = true
                Result.success(onlinePlay.initialRequest)
            } else if (ctx.directStreamMode) {
                Result.success(
                    PlaybackRequest(
                        url = targetEp.url,
                        title = currentTitle,
                        initialShader = ShaderPreset.OFF,
                        preferDirectEngine = ctx.preferDirectEngine,
                    ),
                )
            } else {
                container.tvboxEngine.resolvePlayUrl(ctx.source, targetEp.url).map { play ->
                    PlaybackRequest(
                        url = play.url,
                        title = currentTitle,
                        userAgent = play.userAgent.takeIf { it.isNotBlank() },
                        referer = play.referer.takeIf { it.isNotBlank() },
                        preferDirectEngine = ctx.preferDirectEngine,
                    )
                }
            }
            requestRes.onFailure { err ->
                loadError = err.message.orEmpty().ifBlank { "解析在线播放地址失败" }
            }.onSuccess { req ->
                if (stoppedRef.get()) return@onSuccess
                val shader = if (ctx.directStreamMode) {
                    ShaderPreset.OFF
                } else if (playerPrefs.autoAnimeShader && playerPrefs.defaultShader == ShaderPreset.OFF) {
                    ShaderPreset.A4K_FAST_A
                } else {
                    playerPrefs.defaultShader
                }
                activePlayInfo = FnPlayInfo(
                    itemGuid = currentGuid,
                    mediaGuid = currentGuid,
                    title = currentTitle,
                    streamUrl = req.url,
                    isLive = false,
                )
                controller.load(
                    req.copy(
                        title = currentTitle,
                        initialShader = shader,
                        preferDirectEngine = req.preferDirectEngine || ctx.preferDirectEngine,
                    ),
                )
                ownedGenRef.set(controller.currentGeneration())
                ctx.onEpisodeSwitched?.invoke(targetIdx)
                if (targetIdx + 1 in ctx.episodes.indices) {
                    ctx.onPrewarmNext?.invoke(targetIdx + 1)
                }
            }
            return@LaunchedEffect
        }

        val activeSession = session ?: run {
            loadError = "请先连接飞牛服务器"
            return@LaunchedEffect
        }

        // 仅首集允许透传详情页选中的 preferredMediaGuid，切集/自动连播绝不沿用上一集的 mediaGuid
        val effectivePreferredMediaGuid = if (currentGuid == initialTargetGuid) preferredMediaGuid else null
        val playRes = container.mediaRepository.fetchPlayInfo(
            session = activeSession,
            targetGuid = currentGuid,
            preferredMediaGuid = effectivePreferredMediaGuid,
        )
        playRes.onFailure { err ->
            loadError = err.message.orEmpty().ifBlank { "获取播放地址失败" }
        }.onSuccess { info ->
            activePlayInfo = info
            if (currentTitle.isBlank()) currentTitle = info.title
            val startPos = if (fromStart && currentGuid == initialTargetGuid) 0.0 else info.resumeSec
            val isAnime = runCatching { container.mediaRepository.detectIsAnimeItem(activeSession, info.itemGuid) }
                .getOrDefault(false)
            val shader = if (playerPrefs.autoAnimeShader && isAnime && playerPrefs.defaultShader == ShaderPreset.OFF) {
                ShaderPreset.A4K_FAST_A
            } else {
                playerPrefs.defaultShader
            }
            if (stoppedRef.get()) return@onSuccess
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
            ownedGenRef.set(controller.currentGeneration())

            // 并发拉取飞牛外挂字幕
            launch {
                val streamInfo = runCatching {
                    container.mediaRepository.fetchStreamInfo(activeSession, info.itemGuid)
                }.getOrNull()
                nasSubtitles = streamInfo?.subtitleTracks?.filter { it.isExternal }.orEmpty()
            }

            // 并发查询 NAS 音频指纹智能分段
            if (playerPrefs.useNasSmartSkip && nasPrefs.nasBaseUrl.isNotBlank() && nasPrefs.nasAuthCode.isNotBlank()) {
                launch {
                    smartSkipSegment = container.nasServiceClient.fetchSmartSkipSegment(nasPrefs, info.itemGuid)
                }
            }

            // 并发补全分集列表、真实剧名/季集号/详情集标题与透明 Logo（含 TMDB 异步补拉，确保全入口顶栏皆出 Logo）
            launch {
                val existingEp = resolvedEpisodes.firstOrNull { it.guid == info.itemGuid || it.guid == currentGuid }
                if (existingEp != null && existingEp.episodeNumber > 0) {
                    resolvedSeasonNum = if (existingEp.seasonNumber > 0) existingEp.seasonNumber else 0
                    resolvedEpisodeNum = existingEp.episodeNumber
                    resolvedEpisodeTitle = existingEp.title
                    resolvedIsPersonalVideo = existingEp.seasonNumber == 0
                }
                val needDetail = resolvedEpisodes.isEmpty() ||
                    resolvedLogoUrl.isNullOrBlank() ||
                    resolvedEpisodeNum <= 0 ||
                    resolvedEpisodeTitle.isBlank() ||
                    resolvedSeriesTitle.isBlank()
                if (needDetail) {
                    val detail = runCatching { container.mediaRepository.fetchItemDetail(activeSession, info.itemGuid) }.getOrNull()
                    if (detail != null) {
                        val isMovie = detail.type.equals("Movie", ignoreCase = true)
                        val isVideo = detail.type.equals("Video", ignoreCase = true)
                        resolvedIsMovie = isMovie
                        resolvedIsPersonalVideo = isVideo
                        if (detail.releaseYear.isNotBlank()) {
                            resolvedReleaseYear = detail.releaseYear
                        }
                        if (detail.title.isNotBlank() && !Regex("^第\\s*\\d+\\s*[集话話]").matches(detail.title.trim())) {
                            resolvedSeriesTitle = detail.title
                        }
                        if (detail.episodeTitle.isNotBlank()) {
                            resolvedEpisodeTitle = detail.episodeTitle
                        }
                        if (detail.episodeNumber > 0) {
                            resolvedSeasonNum = if (isVideo) 0 else detail.seasonNumber.coerceAtLeast(1)
                            resolvedEpisodeNum = detail.episodeNumber
                        } else if (!isMovie && resolvedEpisodeNum <= 0) {
                            resolvedEpisodeNum = 1
                        }
                        if (resolvedFallbackBackdrop.isNullOrBlank()) {
                            resolvedFallbackBackdrop = detail.backdropPath ?: detail.posterPath
                        }
                        if (resolvedLogoUrl.isNullOrBlank()) {
                            val lookupTitle = resolvedSeriesTitle.ifBlank { detail.title }
                            val localLogo = detail.logoPath?.takeIf { it.isNotBlank() }
                                ?: TvImageCache.getCachedLogo(
                                    context,
                                    detail.guid,
                                    lookupTitle,
                                    isMovie,
                                    detail.releaseYear,
                                )
                            if (!localLogo.isNullOrBlank()) {
                                resolvedLogoUrl = localLogo
                            } else if (!isVideo && container.tmdbLogoClient.isConfigured && lookupTitle.isNotBlank()) {
                                val tmdbLogo = runCatching {
                                    container.tmdbLogoClient.findTitleLogoUrl(
                                        title = lookupTitle,
                                        isMovie = isMovie,
                                        year = detail.releaseYear,
                                    )
                                }.getOrNull()
                                if (!tmdbLogo.isNullOrBlank()) {
                                    TvImageCache.putCachedLogo(
                                        context,
                                        tmdbLogo,
                                        detail.guid,
                                        lookupTitle,
                                        isMovie,
                                        detail.releaseYear,
                                    )
                                    resolvedLogoUrl = tmdbLogo
                                }
                            }
                        }
                        if (resolvedEpisodes.isEmpty()) {
                            val fetchedEps = when {
                                detail.type.equals("Episode", ignoreCase = true) && detail.parentGuid.isNotBlank() ->
                                    runCatching { container.mediaRepository.fetchEpisodes(activeSession, detail.parentGuid) }
                                        .getOrDefault(emptyList())
                                detail.type.equals("Season", ignoreCase = true) ->
                                    runCatching { container.mediaRepository.fetchEpisodes(activeSession, detail.guid) }
                                        .getOrDefault(emptyList())
                                detail.type.equals("TV", ignoreCase = true) || detail.type.equals("Series", ignoreCase = true) -> {
                                    val seasons = runCatching { container.mediaRepository.fetchSeasons(activeSession, detail.guid) }
                                        .getOrDefault(emptyList())
                                    val firstSeason = seasons.firstOrNull()
                                    if (firstSeason != null) {
                                        runCatching { container.mediaRepository.fetchEpisodes(activeSession, firstSeason.guid) }
                                            .getOrDefault(emptyList())
                                    } else {
                                        emptyList()
                                    }
                                }
                                else -> emptyList()
                            }
                            if (fetchedEps.isNotEmpty()) {
                                resolvedEpisodes = fetchedEps
                                fetchedEps.firstOrNull { it.guid == info.itemGuid || it.guid == currentGuid }?.let { hit ->
                                    if (hit.episodeNumber > 0) {
                                        resolvedSeasonNum = if (hit.seasonNumber > 0) hit.seasonNumber else 0
                                        resolvedEpisodeNum = hit.episodeNumber
                                    }
                                    if (hit.title.isNotBlank()) {
                                        resolvedEpisodeTitle = hit.title
                                    }
                                }
                            }
                        }
                    } else if (resolvedEpisodeNum <= 0) {
                        resolvedEpisodeNum = 1
                    }
                }
            }
        }
    }

    // 1.5 多源并发弹幕匹配（等待真实剧名与集号就绪后触发：官方弹弹play + NAS /danmu-api + 自定义源并发去重合并）
    LaunchedEffect(
        activePlayInfo?.itemGuid,
        activePlayInfo?.isLive,
        resolvedSeriesTitle,
        resolvedSeasonNum,
        resolvedEpisodeNum,
        resolvedIsMovie,
        danmakuReloadTick,
    ) {
        val info = activePlayInfo ?: return@LaunchedEffect
        if (info.isLive) {
            danmakuItems = emptyList()
            danmakuStatus = ""
            return@LaunchedEffect
        }
        // 剧集需等真实集号解析就绪（防默认 1 集抢跑误匹配）；电影无分集号直接按 S1E1 触发匹配
        if (!resolvedIsMovie && resolvedEpisodeNum <= 0) return@LaunchedEffect
        val qTitle = resolvedSeriesTitle.ifBlank { seriesTitle }.ifBlank { info.title }
        if (qTitle.isBlank()) return@LaunchedEffect
        val targetSeason = if (resolvedIsMovie) 1 else resolvedSeasonNum
        val targetEpisode = if (resolvedIsMovie) 1 else resolvedEpisodeNum

        danmakuStatus = "正在匹配弹幕"
        val outcome = TvDanmakuAutoMatcher.match(
            rawTitle = qTitle,
            episodeNumber = targetEpisode,
            seasonNumber = targetSeason,
            officialClient = container.dandanplayClient,
            nasPrefs = nasPrefs,
            danmakuPrefs = danmakuPrefs,
            onPartial = { partial ->
                danmakuItems = partial.items
                danmakuStatus = partial.statusText
            },
            bypassCircuitBreaker = danmakuReloadTick > 0,
        )
        danmakuItems = outcome.items
        danmakuStatus = outcome.statusText
    }

    // 2. AFR 自动帧率匹配
    LaunchedEffect(playerState.videoFps, playerPrefs.afrMode) {
        if (playerState.videoFps > 10f) {
            val res = afrController.applyForVideo(playerState.videoFps, playerPrefs.afrMode)
            if (res.switched && res.summary.isNotBlank()) {
                TvToastBus.show(res.summary)
            }
        }
    }

    // 3. 定时上报播放进度（同时兼容飞牛点播与短剧直链断点回写）
    LaunchedEffect(activePlayInfo?.itemGuid) {
        val info = activePlayInfo ?: return@LaunchedEffect
        while (true) {
            delay(8_000L)
            val pos = controller.currentPositionSec
            val dur = controller.state.value.durationSec
            if (pos > 2.0 && dur > 5.0) {
                persistAndReportProgressSnapshot(
                    infoSnapshot = info,
                    pos = pos,
                    dur = dur,
                    guidSnapshot = currentGuid,
                )
            }
        }
    }

    // 4. 监听播放 -> 暂停切换，中央浮现 Prime 双竖杠反馈（与触发方式无关）
    LaunchedEffect(Unit) {
        var prevPlaying: Boolean? = null
        snapshotFlow { playerState.isPlaying }.collect { playing ->
            if (prevPlaying == true && !playing && !playerState.isLoading && !playerState.isBuffering && !overlay.isScrubbing) {
                overlay.flashCenter(TvCenterFlashKind.PAUSE)
            }
            prevPlaying = playing
        }
    }

    // 5. 智能跳过片头片尾（自动跳过 / 按 OK 键跳过）与片尾 Prime「接下来播放」顺时针倒计时环联动
    LaunchedEffect(
        positionSec,
        playerState.durationSec,
        playerState.eofReached,
        smartSkipSegment,
        playerPrefs.skipIntroSec,
        playerPrefs.skipOutroSec,
        playerPrefs.autoSkipIntro,
        playerPrefs.autoSkipOutro,
        playerPrefs.autoPlayNext,
        nextEpisode?.guid,
    ) {
        // 5.1 片头自动跳过（进入片头 0.4s 即精准跳至片头结尾）
        if (inIntroWindow && playerPrefs.autoSkipIntro && positionSec >= effectiveIntroStart + 0.4) {
            triggerSkipIntro()
            return@LaunchedEffect
        }

        val next = nextEpisode ?: return@LaunchedEffect
        if (playerState.eofReached && playerPrefs.autoPlayNext) {
            switchToEpisode(next)
            return@LaunchedEffect
        }
        val dur = playerState.durationSec
        if (dur <= 30.0) return@LaunchedEffect

        // 5.2 片尾自动跳过（NAS 智能识别到片尾起点或用户设置了手动片尾秒数，进入 1.0s 自动无缝切播下一集）
        if (inOutroWindow && playerPrefs.autoSkipOutro && playerPrefs.autoPlayNext &&
            positionSec >= explicitOutroStart + 1.0 &&
            overlay.activeDialog == null &&
            !overlay.isScrubbing
        ) {
            triggerSkipOutro()
            return@LaunchedEffect
        }

        val triggerStart = when {
            explicitOutroStart > 30.0 -> explicitOutroStart
            else -> dur - UP_NEXT_LEAD_SEC
        }
        val inUpNextWindow = positionSec >= triggerStart || playerState.eofReached
        if (!inUpNextWindow) {
            // 拖回片尾前重新武装，允许再放过来时照常提示或自动跳过
            if (overlay.upNextDismissed) overlay.upNextDismissed = false
            if (outroSkippedForGuid == currentGuid) outroSkippedForGuid = ""
            if (overlay.upNextCountdown) overlay.exitUpNextCountdown()
            return@LaunchedEffect
        }

        if (playerState.eofReached && playerPrefs.autoPlayNext) {
            switchToEpisode(next)
            return@LaunchedEffect
        }

        // 未开启自动跳过片尾时，在片尾倒计时阶段展开「接下来播放」并支持按 OK 直接切下一集
        if (!overlay.upNextDismissed && (!inOutroWindow || !playerPrefs.autoSkipOutro)) {
            val windowLen = (dur - triggerStart).coerceAtLeast(1.0)
            val remaining = (dur - positionSec).coerceAtLeast(0.0)
            val secsLeft = if (playerPrefs.autoPlayNext) kotlin.math.ceil(remaining).toInt().coerceAtLeast(1) else 0
            val frac = ((windowLen - remaining) / windowLen).toFloat().coerceIn(0f, 1f)
            overlay.upNextSecondsLeft = secsLeft
            overlay.upNextProgress = frac

            // 仅在纯视频态且无居中弹窗时自动展开选集条进入「接下来播放」倒计时态，不打断用户当前操作
            if (overlay.layer == TvPlayerLayer.HIDDEN && overlay.activeDialog == null && !overlay.upNextCountdown) {
                overlay.enterUpNextCountdown(secsLeft, frac)
            }
        }
    }

    // 6. 长按确认键 2.0x 临时倍速协程（对标 izuko-tv TV_FAST_FORWARD_HOLD_MILLIS）
    LaunchedEffect(Unit) {
        snapshotFlow { confirmHoldTick }.collectLatest { tick ->
            if (tick == 0) return@collectLatest
            delay(TvPlayerMetrics.LongPressHoldMillis)
            if (!confirmKeyHeld || overlay.layer != TvPlayerLayer.HIDDEN || overlay.activeDialog != null) {
                return@collectLatest
            }
            val orig = playerState.speed.takeIf { it > 0.2 } ?: 1.0
            savedSpeedBeforeHold = orig
            overlay.fastForwarding = true
            try {
                controller.setSpeed(2.0)
                snapshotFlow { confirmKeyHeld && overlay.layer == TvPlayerLayer.HIDDEN }.collectLatest { stillHolding ->
                    if (!stillHolding) throw kotlinx.coroutines.CancellationException()
                }
            } finally {
                controller.setSpeed(savedSpeedBeforeHold)
                overlay.fastForwarding = false
            }
        }
    }

    // 7. 控制层 5 秒自动隐退看门狗（暂停、有面板、有弹窗、展开选集条、拖拽中、长按倍速时全部暂停计时）
    LaunchedEffect(
        overlay.layer,
        overlay.interactionTick,
        overlay.blocksAutoHide,
        playerState.isPlaying,
    ) {
        if (overlay.layer != TvPlayerLayer.CONTROLS) return@LaunchedEffect
        if (overlay.blocksAutoHide || !playerState.isPlaying) return@LaunchedEffect
        delay(TvPlayerMetrics.AutoHideMillis)
        if (overlay.layer == TvPlayerLayer.CONTROLS && !overlay.blocksAutoHide && controller.state.value.isPlaying) {
            overlay.hideAll()
        }
    }

    // 8. 统一焦点调度器（报错弹窗独立 Dialog 隔离、全局日志弹窗关闭归还、层切换落点、纯视频态跳过片头/片尾焦点改派）
    LaunchedEffect(
        hasPlaybackError,
        activeLogReportReq != null,
        overlay.layer,
        overlay.focusRequestTick,
        overlay.dialogDismissTick,
        showAnySkipTip,
    ) {
        if (activeLogReportReq != null) return@LaunchedEffect
        if (hasPlaybackError) {
            if (overlay.layer != TvPlayerLayer.HIDDEN || overlay.activeDialog != null) {
                overlay.hideAll()
            }
            return@LaunchedEffect
        }
        if (overlay.activeDialog != null) return@LaunchedEffect
        when (overlay.layer) {
            TvPlayerLayer.HIDDEN -> {
                if (showAnySkipTip) {
                    runCatching { skipTipFocus.requestFocus() }
                } else {
                    runCatching { rootFocus.requestFocus() }
                }
            }
            TvPlayerLayer.CONTROLS -> {
                when (overlay.focusRequestTarget) {
                    TvPlayerFocusTarget.PROGRESS -> runCatching { progressFocus.requestFocus() }
                    TvPlayerFocusTarget.BOTTOM_ROW -> runCatching { bottomRowFirstFocus.requestFocus() }
                    TvPlayerFocusTarget.ROOT -> runCatching { rootFocus.requestFocus() }
                    TvPlayerFocusTarget.EPISODE_STRIP, TvPlayerFocusTarget.PANEL -> Unit
                }
            }
        }
    }

    // 9. 左上角实时统计悬浮层每秒刷新
    LaunchedEffect(overlay.showPlayerStats) {
        while (overlay.showPlayerStats) {
            mediaStats = controller.readMediaStats()
            delay(1000L)
        }
    }

    // 10. 引擎自动回退提示
    LaunchedEffect(playerState.fallbackNoticeTick) {
        val msg = playerState.fallbackNotice
        if (!msg.isNullOrBlank()) {
            TvToastBus.show(msg)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            TvPlayerCrashGuard.markPlaybackExitedCleanly(context)
            val needFinalPersist = stoppedRef.compareAndSet(false, true)
            if (overlay.fastForwarding) {
                controller.setSpeed(savedSpeedBeforeHold)
            }
            afrController.restore()
            if (needFinalPersist) {
                persistAndReportProgressSnapshot(
                    infoSnapshot = activePlayInfo,
                    pos = controller.currentPositionSec,
                    dur = controller.state.value.durationSec,
                    guidSnapshot = currentGuid,
                )
            }
            val owned = ownedGenRef.get()
            if (owned < 0L) {
                controller.stop()
            } else {
                controller.stopIfGeneration(owned)
            }
            controller.detachSurface()
        }
    }

    fun exitPlayerImmediately() {
        TvPlayerCrashGuard.markPlaybackExitedCleanly(context)
        if (stoppedRef.compareAndSet(false, true)) {
            if (overlay.fastForwarding) {
                controller.setSpeed(savedSpeedBeforeHold)
            }
            afrController.restore()
            // 必须在 controller.stop() 清零播放位置之前快照进度并提交至应用级协程上报
            persistAndReportProgressSnapshot(
                infoSnapshot = activePlayInfo,
                pos = controller.currentPositionSec,
                dur = controller.state.value.durationSec,
                guidSnapshot = currentGuid,
            )
            controller.stop()
            controller.detachSurface()
        }
        onBack()
    }

    fun handleLayeredBack() {
        when {
            hasPlaybackError -> exitPlayerImmediately()
            overlay.activeDialog != null -> overlay.dismissDialog()
            overlay.isScrubbing -> overlay.finishScrub(
                commit = false,
                seekTo = controller::seekTo,
                resumePlayer = controller::resume,
            )
            overlay.upNextCountdown -> overlay.dismissUpNextAndHide()
            overlay.layer == TvPlayerLayer.CONTROLS && overlay.focusRegion == TvPlayerFocusRegion.PANEL -> {
                overlay.activePanel = null
                overlay.requestFocusTarget(TvPlayerFocusTarget.PROGRESS)
            }
            overlay.layer == TvPlayerLayer.CONTROLS && overlay.episodeStripExpanded -> {
                overlay.collapseEpisodeStrip()
            }
            overlay.layer == TvPlayerLayer.CONTROLS -> {
                overlay.hideAll()
            }
            inIntroWindow -> {
                introPromptDismissedForGuid = currentGuid
                runCatching { rootFocus.requestFocus() }
            }
            inOutroWindow -> {
                outroPromptDismissedForGuid = currentGuid
                runCatching { rootFocus.requestFocus() }
            }
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 2000L) {
                    exitPlayerImmediately()
                } else {
                    lastBackPressMs = now
                    TvToastBus.show("再按一次返回键退出播放")
                }
            }
        }
    }

    // 系统 Back 兜底（弹窗自身消化 Back，此处与根路由统一走 handleLayeredBack）
    BackHandler { handleLayeredBack() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (activeLogReportReq != null || overlay.activeDialog != null) return@onPreviewKeyEvent false

                val key = ev.key
                val isDown = ev.type == KeyEventType.KeyDown
                val isUp = ev.type == KeyEventType.KeyUp
                val isBack = key == Key.Back || key == Key.Escape

                // 播放失败错误卡片显示时：放行方向键与确认键给「切换内核重试 / 返回」按钮，绝不抢占为底层快进或暂停；
                // 按一次返回键直接退出播放器。
                if (hasPlaybackError) {
                    if (isBack) {
                        if (isUp) exitPlayerImmediately()
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }

                val repeat = ev.nativeKeyEvent.repeatCount
                val isConfirm = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

                // 统一在根路由直接消费 Back/Escape（抬起触发，彻底规避焦点子节点吞掉 BackHandler）
                if (isBack) {
                    if (isUp) handleLayeredBack()
                    return@onPreviewKeyEvent true
                }

                // 下键换层防连发解锁
                if (key == Key.DirectionDown) {
                    if (isUp) {
                        downKeyLatched = false
                    } else if (isDown && downKeyLatched) {
                        return@onPreviewKeyEvent true
                    }
                }

                // 左右键连发计数追踪（供拖拽加速使用）
                val repeatsAtRelease = scrubHoldRepeats
                if (key == Key.DirectionLeft || key == Key.DirectionRight) {
                    when {
                        isUp -> {
                            scrubHoldKey = null
                            scrubHoldRepeats = 0
                        }
                        isDown -> {
                            if (scrubHoldKey != key) {
                                scrubHoldKey = key
                                scrubHoldRepeats = 0
                            }
                            scrubHoldRepeats++
                        }
                    }
                }

                // 专用播放/暂停媒体键：全层级一致响应
                if (key == Key.MediaPlayPause || key == Key.MediaPlay || key == Key.MediaPause || key == Key.Spacebar) {
                    if (isDown && repeat == 0) {
                        if (overlay.isScrubbing) {
                            overlay.finishScrub(
                                commit = true,
                                seekTo = controller::seekTo,
                                resumePlayer = controller::resume,
                            )
                        } else {
                            val resuming = !controller.state.value.isPlaying
                            controller.togglePause()
                            if (!resuming) overlay.showControls()
                        }
                    }
                    return@onPreviewKeyEvent true
                }

                // 菜单键：直接呼出轻透居中「内核与画质」面板
                if (key == Key.Menu) {
                    if (isDown && repeat == 0) {
                        overlay.openDialog(TvPlayerDialog.ENGINE_SHADER)
                    }
                    return@onPreviewKeyEvent true
                }

                // 片尾「接下来播放」倒计时态：按任意方向键立即退出倒计时变回普通挑集
                if (overlay.upNextCountdown && isDown &&
                    (key == Key.DirectionLeft || key == Key.DirectionRight || key == Key.DirectionUp || key == Key.DirectionDown)
                ) {
                    overlay.exitUpNextCountdown()
                }

                // 跳过片头/片尾胶囊持焦时的确认键归属保护
                if (showAnySkipTip && skipTipFocused && isConfirm) {
                    if (isDown && repeat == 0) confirmDownOnSkipTip = true
                    if (confirmDownOnSkipTip) {
                        if (isUp) confirmDownOnSkipTip = false
                        return@onPreviewKeyEvent false
                    }
                }

                when (overlay.layer) {
                    TvPlayerLayer.HIDDEN -> {
                        // 确认键（OK）：
                        // · 处于片头/片尾跳过窗口内短按 OK → 直接一键跳过片头/片尾（即使焦点不在胶囊上也直跳，绝不误暂停）；
                        // · 普通观影短按 OK → 切播放/暂停（暂停唤出控制层，恢复不唤出）；长按 480ms 临时 2.0x 倍速。
                        if (isConfirm) {
                            if (isDown) {
                                if (!confirmKeyHeld && repeat == 0) {
                                    confirmKeyHeld = true
                                    confirmHoldTick++
                                }
                            } else if (isUp) {
                                val pressedHere = confirmKeyHeld
                                confirmKeyHeld = false
                                if (pressedHere && !overlay.fastForwarding) {
                                    if (inIntroWindow) {
                                        triggerSkipIntro()
                                    } else if (inOutroWindow) {
                                        triggerSkipOutro()
                                    } else {
                                        val resuming = !controller.state.value.isPlaying
                                        controller.togglePause()
                                        if (!resuming) overlay.showControls()
                                    }
                                }
                            }
                            return@onPreviewKeyEvent true
                        }

                        // 左右键：单按抬起直接步进快进退（不唤控制层，中央浮现圆弧图标）；
                        // 连按（中央图标还在）或长按（repeat >= 1）升级进入拖拽预览态！
                        if (key == Key.DirectionLeft || key == Key.DirectionRight) {
                            val forward = key == Key.DirectionRight
                            if (isDown) {
                                val centerStillShowing = overlay.centerFlashKind == TvCenterFlashKind.SEEK_FORWARD ||
                                    overlay.centerFlashKind == TvCenterFlashKind.SEEK_BACKWARD
                                if (centerStillShowing || scrubHoldRepeats > 1) {
                                    overlay.scrubStep(
                                        forward = forward,
                                        repeats = scrubHoldRepeats,
                                        baseStepSec = playerPrefs.seekStepSec,
                                        currentPosSec = controller.currentPositionSec,
                                        durationSec = playerState.durationSec,
                                        isCurrentlyPlaying = playerState.isPlaying,
                                        pausePlayer = controller::pause,
                                    )
                                }
                            } else if (isUp) {
                                if (repeatsAtRelease <= 1 && !overlay.isScrubbing) {
                                    val step = playerPrefs.seekStepSec.toDouble()
                                    controller.seekRelative(if (forward) step else -step)
                                    overlay.flashCenter(
                                        if (forward) TvCenterFlashKind.SEEK_FORWARD else TvCenterFlashKind.SEEK_BACKWARD,
                                    )
                                }
                            }
                            return@onPreviewKeyEvent true
                        }

                        if (!isDown) return@onPreviewKeyEvent false

                        when (key) {
                            Key.DirectionDown -> {
                                overlay.showControls(focusProgress = true)
                                true
                            }
                            Key.DirectionUp -> {
                                if (resolvedEpisodes.isNotEmpty()) {
                                    overlay.expandEpisodeStrip()
                                } else {
                                    overlay.showControls(focusProgress = true)
                                }
                                true
                            }
                            else -> false
                        }
                    }

                    TvPlayerLayer.CONTROLS -> {
                        overlay.markInteraction()

                        // 拖拽预览态：左右推圆点、确认提交并播、上下吞掉不跑焦
                        if (overlay.isScrubbing) {
                            when (key) {
                                Key.DirectionUp, Key.DirectionDown -> return@onPreviewKeyEvent true
                                Key.DirectionLeft, Key.DirectionRight -> {
                                    if (isDown) {
                                        overlay.scrubStep(
                                            forward = key == Key.DirectionRight,
                                            repeats = scrubHoldRepeats,
                                            baseStepSec = playerPrefs.seekStepSec,
                                            currentPosSec = controller.currentPositionSec,
                                            durationSec = playerState.durationSec,
                                            isCurrentlyPlaying = playerState.isPlaying,
                                            pausePlayer = controller::pause,
                                        )
                                    }
                                    return@onPreviewKeyEvent true
                                }
                                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                    if (isDown && repeat == 0) {
                                        overlay.finishScrub(
                                            commit = true,
                                            seekTo = controller::seekTo,
                                            resumePlayer = controller::resume,
                                        )
                                    }
                                    return@onPreviewKeyEvent true
                                }
                                else -> return@onPreviewKeyEvent false
                            }
                        }

                        if (!isDown) return@onPreviewKeyEvent false

                        when (key) {
                            // 进度条行左右键直接进入拖拽预览态
                            Key.DirectionLeft, Key.DirectionRight -> {
                                if (overlay.focusRegion == TvPlayerFocusRegion.PROGRESS) {
                                    overlay.scrubStep(
                                        forward = key == Key.DirectionRight,
                                        repeats = scrubHoldRepeats,
                                        baseStepSec = playerPrefs.seekStepSec,
                                        currentPosSec = controller.currentPositionSec,
                                        durationSec = playerState.durationSec,
                                        isCurrentlyPlaying = playerState.isPlaying,
                                        pausePlayer = controller::pause,
                                    )
                                    true
                                } else {
                                    false
                                }
                            }

                            // 进度条行按确定直接切播放/暂停
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                if (overlay.focusRegion == TvPlayerFocusRegion.PROGRESS && repeat == 0) {
                                    controller.togglePause()
                                    true
                                } else {
                                    false
                                }
                            }

                            // 图标行再按下键：平滑展开底部 16:9 选集条（带防连发闩锁）
                            Key.DirectionDown -> {
                                if (overlay.focusRegion == TvPlayerFocusRegion.BOTTOM_ROW && resolvedEpisodes.isNotEmpty()) {
                                    downKeyLatched = true
                                    overlay.expandEpisodeStrip()
                                    true
                                } else if (overlay.focusRegion == TvPlayerFocusRegion.EPISODES) {
                                    true
                                } else {
                                    false
                                }
                            }

                            // 选集条按上键：平滑收起回图标行
                            Key.DirectionUp -> {
                                if (overlay.focusRegion == TvPlayerFocusRegion.EPISODES) {
                                    overlay.collapseEpisodeStrip()
                                    true
                                } else {
                                    false
                                }
                            }

                            else -> false
                        }
                    }
                }
            },
    ) {
        // 1. 视频渲染 Surface（与 AFR 自动帧率同步绑定）
        TvVideoSurface(
            controller = controller,
            activeEngine = playerState.activeEngine,
            aspectMode = playerState.aspectMode,
            videoWidth = playerState.videoWidth,
            videoHeight = playerState.videoHeight,
            onSurfaceChange = { surface -> afrController.attachSurface(surface) },
        )

        // 1.5 ExoPlayer 直通模式文字字幕叠加层（兼容 Android 5.0–7.1 与杜比视界直通）
        if (playerState.activeEngine == PlaybackEngineMode.EXOPLAYER && exoSubtitleCues.isNotEmpty()) {
            TvExoSubtitleOverlay(
                cues = exoSubtitleCues,
                subtitleScale = playerState.subtitleScale,
                bottomPaddingDp = if (overlay.layer == TvPlayerLayer.CONTROLS) 196 else 52,
            )
        }

        // 2. 高性能原生弹幕层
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

        // 3. 纯视频态贴底 3dp 极细进度条（无任何叠层且无跳过提示时才显示）
        if (overlay.layer == TvPlayerLayer.HIDDEN && !showAnySkipTip && overlay.activeDialog == null && playerState.durationSec > 1.0) {
            TvIdleProgressBar(
                positionSec = positionSec,
                durationSec = playerState.durationSec,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        // 4. 加载/缓冲指示（中央有快进反馈时暂隐避让）或独立窗口一键切核重试错误弹窗
        if (hasPlaybackError && activeLogReportReq == null) {
            val isParseError = loadError != null && activePlayInfo == null
            val canSwitchEngine = !isParseError && PlayerEngineCapabilities.isLibmpvSupported
            val errDisplayText = loadError ?: playerState.error.orEmpty()
            Dialog(
                onDismissRequest = ::exitPlayerImmediately,
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                ),
            ) {
                val errorRetryFocus = remember { FocusRequester() }
                val errorReportFocus = remember { FocusRequester() }
                val errorBackFocus = remember { FocusRequester() }
                var dialogHasFocus by remember { mutableStateOf(false) }

                LaunchedEffect(errDisplayText) {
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
                        .padding(horizontal = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(TvPlayerMetrics.GlassPanelColor)
                            .border(0.8.dp, TvPlayerMetrics.GlassPanelBorder, RoundedCornerShape(22.dp))
                            .onFocusChanged { dialogHasFocus = it.hasFocus }
                            .focusGroup()
                            .padding(horizontal = 36.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Text(
                            text = errDisplayText,
                            color = palette.danger,
                            fontSize = 17.sp,
                            lineHeight = 24.sp,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            TvActionPill(
                                onClick = {
                                    if (!canSwitchEngine) {
                                        loadError = null
                                        reloadAttempt++
                                        TvToastBus.show(if (isParseError) "正在重新获取播放地址" else "正在重新加载播放")
                                    } else {
                                        val alt = if (playerState.activeEngine == PlaybackEngineMode.EXOPLAYER) {
                                            PlaybackEngineMode.MPV
                                        } else {
                                            PlaybackEngineMode.EXOPLAYER
                                        }
                                        loadError = null
                                        controller.switchEngine(alt)
                                        ownedGenRef.set(controller.currentGeneration())
                                        TvToastBus.show("已切换至 ${alt.displayName} 重试")
                                    }
                                },
                                primary = true,
                                modifier = Modifier
                                    .focusRequester(errorRetryFocus)
                                    .focusProperties {
                                        right = errorReportFocus
                                        left = FocusRequester.Cancel
                                        up = FocusRequester.Cancel
                                        down = FocusRequester.Cancel
                                    },
                            ) { _, fg ->
                                Text(
                                    text = if (canSwitchEngine) "切换内核重试" else "重新加载",
                                    color = fg,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            TvActionPill(
                                onClick = {
                                    TvLogReportBus.open(
                                        triggerSource = "点播播放报错",
                                        errorSummary = "${currentTitle.ifBlank { seriesTitle }}：$errDisplayText",
                                        extraContext = "PlayTitle=${currentTitle.ifBlank { seriesTitle }}\nEngine=${playerState.activeEngine.key}\nHwdec=${playerPrefs.hwdecMode}\nShader=${playerPrefs.defaultShader.key}\nOnlineMode=${onlinePlay != null}\nError=$errDisplayText",
                                    )
                                },
                                modifier = Modifier
                                    .focusRequester(errorReportFocus)
                                    .focusProperties {
                                        left = errorRetryFocus
                                        right = errorBackFocus
                                        up = FocusRequester.Cancel
                                        down = FocusRequester.Cancel
                                    },
                            ) { _, fg ->
                                TvAnimatedIcon(Icons.Rounded.QrCodeScanner, null, tint = fg, modifier = Modifier.size(18.dp))
                                Text("扫码上报日志", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            }
                            TvActionPill(
                                onClick = ::exitPlayerImmediately,
                                modifier = Modifier
                                    .focusRequester(errorBackFocus)
                                    .focusProperties {
                                        left = errorReportFocus
                                        right = FocusRequester.Cancel
                                        up = FocusRequester.Cancel
                                        down = FocusRequester.Cancel
                                    },
                            ) { _, fg ->
                                Text("返回", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        } else if (!hasPlaybackError && (playerState.isLoading || playerState.isBuffering)) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .graphicsLayer { alpha = if (overlay.centerFlashKind != null || overlay.isScrubbing) 0f else 1f },
            )
        }

        // 5. 画面中央 Prime 双竖杠暂停 / 圆弧快进退渐隐反馈
        TvPlayerCenterFlash(
            kind = overlay.centerFlashKind,
            tick = overlay.centerFlashTick,
            seekStepSec = playerPrefs.seekStepSec,
            onFinished = { overlay.clearCenterFlash() },
            modifier = Modifier.align(Alignment.Center),
        )

        // 6. 顶部居中 2.0x 临时倍速快播常显药丸
        TvFastForwardPill(
            speedText = "2.0x",
            visible = overlay.fastForwarding,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 28.dp),
        )

        // 7. Prime 控制层（顶栏 + L2 吸底面板 + 胶囊行含跳过片头 + 精细进度条 + 极简图标行 + 底部 16:9 选集条）
        TvPlayerOsdOverlay(
            overlay = overlay,
            seriesTitle = effectiveSeriesTitle.ifBlank { currentTitle },
            episodeSubtitle = episodeSubtitle,
            logoUrl = resolvedLogoUrl,
            fallbackBackdrop = resolvedFallbackBackdrop,
            currentEpisode = currentEpisode,
            episodes = resolvedEpisodes,
            currentEpisodeGuid = activeEpisodeGuid,
            nextEpisodeGuid = nextEpisode?.guid,
            danmakuItems = danmakuItems,
            danmakuStatus = danmakuStatus,
            danmakuEnabled = danmakuPrefs.enabled,
            showSkipIntroTip = showAnySkipTip,
            skipIntroLabel = activeSkipLabel,
            skipOpStepSec = 85,
            chapterRatios = chapterRatios,
            playerState = playerState,
            positionSec = positionSec,
            repository = container.mediaRepository,
            session = session,
            progressFocus = progressFocus,
            bottomRowFirstFocus = bottomRowFirstFocus,
            skipTipFocus = skipTipFocus,
            onSkipTipFocusedChanged = { focused ->
                skipTipFocused = focused
                if (focused) overlay.markInteraction()
            },
            onTriggerSkipIntro = ::triggerActiveSkip,
            onSeekTo = { sec ->
                controller.seekTo(sec)
                overlay.markInteraction()
            },
            onRestart = {
                introSkippedForGuid = ""
                introPromptDismissedForGuid = ""
                outroSkippedForGuid = ""
                outroPromptDismissedForGuid = ""
                controller.seekTo(0.0)
                TvToastBus.show("已从头开始播放")
                overlay.markInteraction()
            },
            onNextEpisode = { nextEpisode?.let(::switchToEpisode) },
            onSkipOpForward = {
                controller.seekRelative(85.0)
                TvToastBus.show("已快进 85 秒")
                overlay.markInteraction()
            },
            onSelectEpisode = ::switchToEpisode,
            onToggleDanmaku = {
                container.prefStore.updateDanmakuPrefs { it.copy(enabled = !it.enabled) }
                overlay.markInteraction()
            },
            onOpenDialog = { dialog -> overlay.openDialog(dialog) },
            onToggleStats = {
                overlay.showPlayerStats = !overlay.showPlayerStats
                overlay.markInteraction()
            },
        )

        // 8. 左上角紧凑实时媒体统计悬浮层（控制层显示时避开顶栏，纯视频态贴左上角）
        TvPlayerStatsOverlay(
            visible = overlay.showPlayerStats,
            playerState = playerState,
            mediaStats = mediaStats,
            positionSec = positionSec,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(
                    start = TvPlayerMetrics.HorizontalPad,
                    top = if (overlay.layer == TvPlayerLayer.CONTROLS) 136.dp else 28.dp,
                ),
        )

        // 9. 轻透玻璃居中设置弹窗（字幕/音轨/倍速/画面比例/内核超分/弹幕设置）
        TvPlayerCenterDialogHost(
            activeDialog = overlay.activeDialog,
            nasSubtitles = nasSubtitles,
            playerState = playerState,
            playerPrefs = playerPrefs,
            danmakuPrefs = danmakuPrefs,
            danmakuStatus = danmakuStatus,
            onReloadDanmaku = {
                danmakuItems = emptyList()
                danmakuReloadTick++
                TvToastBus.show("正在重新匹配多源弹幕")
            },
            onDismiss = { overlay.dismissDialog() },
            onTogglePlayPause = { controller.togglePause() },
            onSelectAudio = { aid ->
                controller.selectAudioTrack(aid)
                TvToastBus.show("已切换音轨")
            },
            onTogglePassthrough = { enabled ->
                container.prefStore.updatePlayerPrefs { it.copy(audioPassthrough = enabled) }
                controller.setAudioPassthrough(enabled)
                TvToastBus.show(if (enabled) "已开启 HDMI 源码透传" else "已关闭 HDMI 源码透传")
            },
            onSelectSubtitle = { sid ->
                controller.selectSubtitleTrack(sid)
                TvToastBus.show(if (sid == null) "已关闭字幕" else "已切换字幕")
            },
            onLoadNasSubtitle = { sub ->
                val activeSession = session ?: return@TvPlayerCenterDialogHost
                scope.launch {
                    TvToastBus.show("正在下载字幕：${sub.title}")
                    val ext = sub.codec.lowercase().takeIf { it in setOf("ass", "ssa", "srt", "vtt") } ?: "ass"
                    val outFile = File(context.cacheDir, "subs/${sub.guid}.$ext")
                    container.mediaRepository.downloadSubtitle(activeSession, sub.guid, outFile)
                        .onSuccess { file ->
                            controller.addAssSubtitle(file.absolutePath, select = true, title = sub.title)
                            TvToastBus.show("已挂载字幕：${sub.title}")
                        }
                        .onFailure { err ->
                            TvToastBus.show(err.message ?: "字幕下载失败")
                        }
                }
            },
            onSelectSubtitleScale = { scale ->
                container.prefStore.updatePlayerPrefs { it.copy(subtitleScale = scale) }
                controller.setSubtitleScale(scale)
                TvToastBus.show("字幕缩放 ${(scale * 100).toInt()}%")
            },
            onSelectSubtitleDelay = { delaySec ->
                controller.setSubtitleDelay(delaySec)
                TvToastBus.show(String.format(Locale.US, "字幕偏移 %.1fs", delaySec))
            },
            onSelectSpeed = { spd ->
                controller.setSpeed(spd)
                TvToastBus.show(String.format(Locale.US, "播放倍速 %.2gx", spd))
            },
            onSelectAspect = { mode ->
                controller.setAspectMode(mode)
                TvToastBus.show("画面比例：${mode.label}")
            },
            onSelectEngine = { mode ->
                container.prefStore.updatePlayerPrefs { it.copy(engineMode = mode) }
                controller.switchEngine(mode)
                ownedGenRef.set(controller.currentGeneration())
                TvToastBus.show("已切换内核：${mode.displayName}")
            },
            onSelectHwdec = { hwdec ->
                container.prefStore.updatePlayerPrefs { it.copy(hwdecMode = hwdec) }
                controller.setHwdec(hwdec)
                TvToastBus.show("硬解模式：$hwdec")
            },
            onSelectShader = { preset ->
                container.prefStore.updatePlayerPrefs { it.copy(defaultShader = preset) }
                controller.applyShader(preset)
                TvToastBus.show("超分模式：${preset.displayName}")
            },
            onSelectAfr = { mode ->
                container.prefStore.updatePlayerPrefs { it.copy(afrMode = mode) }
                TvToastBus.show("AFR 帧率匹配：${mode.label}")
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
