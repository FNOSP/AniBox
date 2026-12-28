package com.anibox.tv.ui.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * TV 播放器覆盖层顶层层级（对标 izuko-tv Prime Video 单一状态机）：
 * - HIDDEN：纯视频态（仅贴底极细进度条、弹幕、中央瞬时反馈、跳过片头浮标）
 * - CONTROLS：控制层（顶栏标题/时钟 + 胶囊行/浮出面板 + 进度条行 + 图标行 / 底部展开选集条）
 */
enum class TvPlayerLayer {
    HIDDEN,
    CONTROLS,
}

/**
 * 焦点当前所在的逻辑区域（仅在获焦时写入，失焦不清空，避免交接瞬间抖动）。
 */
enum class TvPlayerFocusRegion {
    NONE,
    PANEL,
    PILLS,
    PROGRESS,
    BOTTOM_ROW,
    EPISODES,
}

/**
 * 胶囊行触发的 L2 吸底浮出面板。
 */
enum class TvPlayerPanel {
    DANMAKU_LIST,
    EPISODE_INFO,
}

/**
 * 图标行 / 菜单触发的轻透玻璃居中弹窗（替代生硬侧栏，焦点居中、返回原路归还）。
 */
enum class TvPlayerDialog {
    SUBTITLE,
    AUDIO,
    SPEED,
    ASPECT,
    ENGINE_SHADER,
    DANMAKU_SETTINGS,
}

/**
 * 播放器覆盖层单一状态机。
 * 所有层切换、拖拽预览、选集条展开、片尾倒计时与自动隐藏看门狗均收口于此。
 */
@Stable
class TvPlayerOverlayState {
    var layer: TvPlayerLayer by mutableStateOf(TvPlayerLayer.HIDDEN)
        private set

    var focusRegion: TvPlayerFocusRegion by mutableStateOf(TvPlayerFocusRegion.NONE)

    /** 胶囊行聚焦时在上方吸底浮出的轻量面板；焦点回到进度条/图标行时自动收起。 */
    var activePanel: TvPlayerPanel? by mutableStateOf(null)

    /** 轻透玻璃居中设置弹窗（null = 未打开）。 */
    var activeDialog: TvPlayerDialog? by mutableStateOf(null)
        private set

    /** 左上角紧凑实时媒体统计悬浮层开关。 */
    var showPlayerStats: Boolean by mutableStateOf(false)

    /** 底部 Prime 16:9 选集条是否展开（展开时上方控制行平滑隐去，避免与选集卡叠压）。 */
    var episodeStripExpanded: Boolean by mutableStateOf(false)
        private set

    /** 片尾「接下来播放」倒计时态：作为选集条展开态的一层视觉装饰，而非平行层级。 */
    var upNextCountdown: Boolean by mutableStateOf(false)
        private set

    /** 片尾倒计时剩余秒数（仅文字行按秒订阅）。 */
    var upNextSecondsLeft: Int by mutableIntStateOf(0)

    /** 片尾倒计时顺时针描边环进度（0f..1f）。 */
    var upNextProgress: Float by mutableFloatStateOf(0f)

    /** 当前这一集是否已由用户手动按返回取消片尾提示（拖回片尾前或切集时重新武装）。 */
    var upNextDismissed: Boolean by mutableStateOf(false)

    /** 自动隐藏计时锚：每次按键交互递增以重启 5 秒看门狗。 */
    var interactionTick: Int by mutableIntStateOf(0)
        private set

    /** 拖拽预览态（圆点脱离白色已播段自由滑动，上方浮出时间气泡）。 */
    var isScrubbing: Boolean by mutableStateOf(false)
        private set

    /** 拖拽预览目标位置（秒）。 */
    var scrubTargetSec: Double by mutableDoubleStateOf(0.0)
        private set

    /** 拖拽预览开始前是否由状态机自动暂停了播放，用于取消时精确恢复。 */
    private var pausedByScrub: Boolean = false

    /** 记录从哪个弹窗关闭，便于关闭后触发聚焦归还。 */
    var dialogDismissTick: Int by mutableIntStateOf(0)
        private set

    /** 焦点请求代号：驱动控制层落焦到进度条 / 选集条 / 图标行 / 根节点。 */
    var focusRequestTarget: TvPlayerFocusTarget by mutableStateOf(TvPlayerFocusTarget.ROOT)
        private set
    var focusRequestTick: Int by mutableIntStateOf(0)
        private set

    /** 中央瞬时反馈（暂停双竖杠 / 快进退圆弧图标）。 */
    var centerFlashKind: TvCenterFlashKind? by mutableStateOf(null)
        private set
    var centerFlashTick: Int by mutableIntStateOf(0)
        private set

    /** 长按确认键临时倍速快播标志。 */
    var fastForwarding: Boolean by mutableStateOf(false)

    /** 当前是否有阻止 5 秒自动隐藏的活动态。 */
    val blocksAutoHide: Boolean
        get() = activePanel != null ||
            activeDialog != null ||
            episodeStripExpanded ||
            isScrubbing ||
            fastForwarding

    fun markInteraction() {
        interactionTick++
    }

    fun requestFocusTarget(target: TvPlayerFocusTarget) {
        focusRequestTarget = target
        focusRequestTick++
    }

    fun flashCenter(kind: TvCenterFlashKind) {
        centerFlashKind = kind
        centerFlashTick++
    }

    fun clearCenterFlash() {
        centerFlashKind = null
    }

    fun showControls(focusProgress: Boolean = true) {
        layer = TvPlayerLayer.CONTROLS
        episodeStripExpanded = false
        upNextCountdown = false
        activePanel = null
        focusRegion = TvPlayerFocusRegion.NONE
        markInteraction()
        if (focusProgress) {
            requestFocusTarget(TvPlayerFocusTarget.PROGRESS)
        }
    }

    fun hideAll() {
        layer = TvPlayerLayer.HIDDEN
        activePanel = null
        episodeStripExpanded = false
        upNextCountdown = false
        focusRegion = TvPlayerFocusRegion.NONE
        requestFocusTarget(TvPlayerFocusTarget.ROOT)
    }

    fun expandEpisodeStrip() {
        layer = TvPlayerLayer.CONTROLS
        activePanel = null
        episodeStripExpanded = true
        upNextCountdown = false
        focusRegion = TvPlayerFocusRegion.NONE
        markInteraction()
        requestFocusTarget(TvPlayerFocusTarget.EPISODE_STRIP)
    }

    fun collapseEpisodeStrip() {
        episodeStripExpanded = false
        upNextCountdown = false
        markInteraction()
        requestFocusTarget(TvPlayerFocusTarget.BOTTOM_ROW)
    }

    fun enterUpNextCountdown(secondsLeft: Int, fraction: Float) {
        layer = TvPlayerLayer.CONTROLS
        activePanel = null
        episodeStripExpanded = true
        upNextCountdown = true
        upNextSecondsLeft = secondsLeft
        upNextProgress = fraction.coerceIn(0f, 1f)
        focusRegion = TvPlayerFocusRegion.EPISODES
        markInteraction()
        requestFocusTarget(TvPlayerFocusTarget.EPISODE_STRIP)
    }

    fun exitUpNextCountdown() {
        if (!upNextCountdown) return
        upNextCountdown = false
        markInteraction()
    }

    fun dismissUpNextAndHide() {
        upNextDismissed = true
        upNextCountdown = false
        hideAll()
    }

    fun openDialog(dialog: TvPlayerDialog) {
        activePanel = null
        activeDialog = dialog
        markInteraction()
    }

    fun dismissDialog() {
        if (activeDialog == null) return
        activeDialog = null
        if (layer == TvPlayerLayer.CONTROLS && !episodeStripExpanded) {
            focusRequestTarget = TvPlayerFocusTarget.BOTTOM_ROW
            focusRequestTick++
        }
        dialogDismissTick++
        markInteraction()
    }

    /**
     * 进入或推进拖拽预览（对标 izuko-tv scrubStepMillis）：
     * - 首次进入时以当前播放位置为锚，并在播放中自动暂停画面；
     * - 长按连发时按连发次数线性加速（1x -> 12x），并按总时长/60 夹紧避免短片飞过头。
     */
    fun scrubStep(
        forward: Boolean,
        repeats: Int,
        baseStepSec: Int,
        currentPosSec: Double,
        durationSec: Double,
        isCurrentlyPlaying: Boolean,
        pausePlayer: () -> Unit,
    ) {
        if (durationSec <= 1.0) return
        if (!isScrubbing) {
            isScrubbing = true
            scrubTargetSec = currentPosSec.coerceIn(0.0, durationSec)
            pausedByScrub = isCurrentlyPlaying
            if (isCurrentlyPlaying) {
                pausePlayer()
            }
            if (layer != TvPlayerLayer.CONTROLS) {
                layer = TvPlayerLayer.CONTROLS
                episodeStripExpanded = false
                upNextCountdown = false
                activePanel = null
                requestFocusTarget(TvPlayerFocusTarget.PROGRESS)
            }
            clearCenterFlash()
        }
        val base = baseStepSec.coerceIn(5, 30).toDouble()
        val speedup = (1.0 + (repeats - 1).coerceAtLeast(0) / 8.0).coerceAtMost(12.0)
        val cap = (durationSec / 60.0).coerceAtLeast(base)
        val delta = (base * speedup).coerceAtMost(cap)
        val next = scrubTargetSec + if (forward) delta else -delta
        scrubTargetSec = next.coerceIn(0.0, durationSec)
        markInteraction()
    }

    /**
     * 结束拖拽预览：
     * - commit = true：跳到目标时间并恢复播放，控制层留着（5 秒后自动隐退）；
     * - commit = false：放弃预览位置，如进入前自动暂停过则恢复播放，并收起控制层。
     */
    fun finishScrub(
        commit: Boolean,
        seekTo: (Double) -> Unit,
        resumePlayer: () -> Unit,
    ) {
        val wasScrubbing = isScrubbing
        val target = scrubTargetSec
        val shouldRestorePlay = pausedByScrub
        isScrubbing = false
        pausedByScrub = false
        if (commit) {
            if (wasScrubbing) {
                seekTo(target)
                resumePlayer()
            }
            markInteraction()
        } else {
            if (wasScrubbing && shouldRestorePlay) {
                resumePlayer()
            }
            hideAll()
        }
    }

    fun cancelScrubSilently() {
        isScrubbing = false
        pausedByScrub = false
    }

    fun resetForNewEpisode() {
        activePanel = null
        episodeStripExpanded = false
        upNextCountdown = false
        upNextDismissed = false
        upNextSecondsLeft = 0
        upNextProgress = 0f
        cancelScrubSilently()
    }
}

enum class TvPlayerFocusTarget {
    ROOT,
    PROGRESS,
    BOTTOM_ROW,
    EPISODE_STRIP,
    PANEL,
}

enum class TvCenterFlashKind {
    PAUSE,
    SEEK_FORWARD,
    SEEK_BACKWARD,
}
