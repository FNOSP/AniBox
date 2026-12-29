package com.anibox.mobile.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 收紧双击判定窗口至 180ms，兼顾双击暂停与快速单击显隐控制栏防误触 */
private const val PLAYER_DOUBLE_TAP_TIMEOUT_MS = 180L
private const val PLAYER_LONG_PRESS_TIMEOUT_MS = 380L
/** 横滑进度条时，从左到右最大跨度（借鉴 animeko：刚好覆盖约 90s OP/ED） */
private const val PLAYER_SWIPE_SEEK_MAX_SECONDS = 97.0
/** 横滑快进/快退时，手指相对按下点上滑超过该距离即取消本次跳转，滑回即恢复 */
private const val PLAYER_SWIPE_SEEK_CANCEL_UP_DP = 144f

private data class GestureHud(
    val mode: PlayerDragGestureMode,
    val label: String,
    val forward: Boolean = true,
    val cancelled: Boolean = false,
)

/**
 * 播放器手势交互层（单一互斥手势状态机）：
 * - 边缘保护区：起点落在顶部 10%、底部 10%、左右各 8% 时零消费交还给系统，避免下拉通知栏/上划退出/侧滑返回误触；
 * - 互斥裁决：单击/双击、长按倍速、水平快进快退、左半屏亮度、右半屏音量在同一次触摸周期内严格互斥，
 *   一旦触发拖拽立即终止长按倍速判定，反之进入长按倍速后不再触发任何拖拽调节。
 */
@Composable
fun PlayerGestureOverlay(
    locked: Boolean,
    sheetOpen: Boolean = false,
    gesturesEnabled: Boolean = true,
    positionProvider: () -> Double,
    durationSec: Double,
    longPressSpeed: Float = 2.0f,
    seekStepSeconds: Int = 10,
    onSingleTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onDoubleTapSeek: (Double) -> Unit = {},
    onLongPressSpeedStart: () -> Unit = {},
    onLongPressSpeedEnd: () -> Unit = {},
    onSeekCommit: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = context as? Activity
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var hud by remember { mutableStateOf<GestureHud?>(null) }
    var longPressActive by remember { mutableStateOf(false) }
    // 票据保护：防止快速连按/取消边界下旧的结束回调误关新一轮长按倍速
    val longPressTicketRef = remember { intArrayOf(0) }

    val latestPositionProvider by rememberUpdatedState(positionProvider)
    val latestDurationSec by rememberUpdatedState(durationSec)
    val latestLocked by rememberUpdatedState(locked)
    val latestSheetOpen by rememberUpdatedState(sheetOpen)
    val latestGesturesEnabled by rememberUpdatedState(gesturesEnabled)
    val latestLongPressSpeed by rememberUpdatedState(longPressSpeed)
    val latestSeekStep by rememberUpdatedState(seekStepSeconds)
    val latestOnSingleTap by rememberUpdatedState(onSingleTap)
    val latestOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val latestOnDoubleTapSeek by rememberUpdatedState(onDoubleTapSeek)
    val latestOnLongPressStart by rememberUpdatedState(onLongPressSpeedStart)
    val latestOnLongPressEnd by rememberUpdatedState(onLongPressSpeedEnd)
    val latestOnSeekCommit by rememberUpdatedState(onSeekCommit)

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(Unit) {
                val maxDoubleTapDistancePx = 48.dp.toPx()
                val dragSlopPx = maxOf(viewConfiguration.touchSlop, 10.dp.toPx())
                val cancelUpDistancePx = PLAYER_SWIPE_SEEK_CANCEL_UP_DP * density

                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    if (firstDown.isConsumed) return@awaitEachGesture

                    val w = boxSize.width.toFloat()
                    val h = boxSize.height.toFloat()
                    val inEdgeZone = PlayerGesturePolicy.isInSystemEdgeExclusionZone(
                        x = firstDown.position.x,
                        y = firstDown.position.y,
                        width = w,
                        height = h,
                    )

                    // 1. 系统手势边缘保护区（顶部 10%、底部 10%、左右各 8%）：
                    //    正常播放态直接交还系统（绝不消费事件）；锁屏/侧栏态下仅允许原地轻点唤出解锁或关闭侧栏。
                    if (inEdgeZone) {
                        if (!latestLocked && !latestSheetOpen) {
                            return@awaitEachGesture
                        }
                        while (true) {
                            val ev = awaitPointerEvent()
                            if (ev.changes.any { it.isConsumed } || ev.changes.count { it.pressed } > 1) {
                                return@awaitEachGesture
                            }
                            val ch = ev.changes.firstOrNull { it.id == firstDown.id } ?: return@awaitEachGesture
                            if (PlayerGesturePolicy.hasExceededSlop(
                                    dx = ch.position.x - firstDown.position.x,
                                    dy = ch.position.y - firstDown.position.y,
                                    slopPx = dragSlopPx,
                                )
                            ) {
                                return@awaitEachGesture
                            }
                            if (!ch.pressed) {
                                if (ch.changedToUp()) {
                                    latestOnSingleTap()
                                }
                                return@awaitEachGesture
                            }
                        }
                    }

                    // 2. 锁屏或侧栏打开（非边缘区）：0ms 响应单击，不进入长按倍速或拖拽
                    if (latestLocked || latestSheetOpen) {
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            latestOnSingleTap()
                        }
                        return@awaitEachGesture
                    }

                    // 3. 正常播放态待裁决期：统一监控「抬起 / 移动超 slop / 满 380ms 长按」三个互斥出口
                    val pointerId = firstDown.id
                    val startPosPx = firstDown.position
                    val longPressDeadlineMs = SystemClock.uptimeMillis() + PLAYER_LONG_PRESS_TIMEOUT_MS

                    var dragMode = PlayerDragGestureMode.NONE
                    var dragAnchorPos = startPosPx
                    var firstUpChange: PointerInputChange? = null
                    var triggeredLongPress = false

                    while (true) {
                        val remainingMs = longPressDeadlineMs - SystemClock.uptimeMillis()
                        if (remainingMs <= 0L) {
                            triggeredLongPress = true
                            break
                        }
                        val ev = withTimeoutOrNull(remainingMs) {
                            awaitPointerEvent()
                        }
                        if (ev == null) {
                            // 真正达到长按超时（区别于指针事件被消费/取消）
                            triggeredLongPress = true
                            break
                        }
                        if (ev.changes.any { it.isConsumed } || ev.changes.count { it.pressed } > 1) {
                            return@awaitEachGesture
                        }
                        val ch = ev.changes.firstOrNull { it.id == pointerId } ?: return@awaitEachGesture
                        if (!ch.pressed) {
                            if (ch.changedToUp()) {
                                firstUpChange = ch
                            }
                            break
                        }
                        val dx = ch.position.x - startPosPx.x
                        val dy = ch.position.y - startPosPx.y
                        if (PlayerGesturePolicy.hasExceededSlop(dx, dy, dragSlopPx)) {
                            // 手指移动超过阈值：立刻终止长按倍速判定，切换至唯一拖拽模式
                            if (!latestGesturesEnabled) {
                                return@awaitEachGesture
                            }
                            val safeW = boxSize.width.toFloat().coerceAtLeast(1f)
                            dragMode = PlayerGesturePolicy.resolveDragMode(
                                startX = startPosPx.x,
                                dx = dx,
                                dy = dy,
                                width = safeW,
                            )
                            dragAnchorPos = ch.position
                            ch.consume()
                            break
                        }
                    }

                    // 出口 A：长按倍速模式（与进度/亮度/音量拖拽严格互斥）
                    if (triggeredLongPress) {
                        val stillPressed = currentEvent.changes.any {
                            it.id == pointerId && it.pressed && !it.isConsumed
                        }
                        val singleFinger = currentEvent.changes.count { it.pressed } == 1
                        if (stillPressed && singleFinger && !latestLocked && !latestSheetOpen) {
                            val myTicket = ++longPressTicketRef[0]
                            longPressActive = true
                            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                            latestOnLongPressStart()
                            try {
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    ev.changes.forEach { it.consume() }
                                    if (ev.changes.none { it.pressed } || latestLocked || latestSheetOpen) break
                                }
                            } finally {
                                if (longPressTicketRef[0] == myTicket) {
                                    longPressActive = false
                                    latestOnLongPressEnd()
                                }
                            }
                        }
                        return@awaitEachGesture
                    }

                    // 出口 B：滑动拖拽模式（快进快退 / 亮度 / 音量，与长按倍速严格互斥）
                    if (dragMode != PlayerDragGestureMode.NONE) {
                        val startPlayPos = latestPositionProvider()
                        val curB = activity?.window?.attributes?.screenBrightness ?: -1f
                        val startBrightness = if (curB < 0f) 0.5f else curB.coerceIn(0.05f, 1f)
                        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        val startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        var seekCancelled = false
                        var totalDx = 0f
                        var totalDy = 0f

                        fun applyDragUpdate(curPos: Offset) {
                            totalDx = curPos.x - dragAnchorPos.x
                            totalDy = curPos.y - dragAnchorPos.y
                            val safeW = boxSize.width.toFloat().coerceAtLeast(1f)
                            val safeH = boxSize.height.toFloat().coerceAtLeast(1f)
                            when (dragMode) {
                                PlayerDragGestureMode.SEEK -> {
                                    val dur = latestDurationSec
                                    if (dur > 1.0) {
                                        // 取消手势相对按下点计算，避免 touch slop 吞掉上滑距离
                                        seekCancelled = (startPosPx.y - curPos.y) > cancelUpDistancePx
                                        if (seekCancelled) {
                                            hud = GestureHud(
                                                mode = PlayerDragGestureMode.SEEK,
                                                label = "松手取消跳转",
                                                cancelled = true,
                                            )
                                        } else {
                                            val deltaSec = (totalDx / safeW) * PLAYER_SWIPE_SEEK_MAX_SECONDS
                                            val target = (startPlayPos + deltaSec).coerceIn(0.0, dur)
                                            val sign = if (deltaSec >= 0) "+" else ""
                                            hud = GestureHud(
                                                mode = PlayerDragGestureMode.SEEK,
                                                label = "${formatPlayerTime(target)} / ${formatPlayerTime(dur)}  (${sign}${deltaSec.roundToInt()}s)",
                                                forward = deltaSec >= 0,
                                                cancelled = false,
                                            )
                                        }
                                    }
                                }

                                PlayerDragGestureMode.BRIGHTNESS -> {
                                    val delta = -totalDy / (safeH * 0.75f)
                                    val next = (startBrightness + delta).coerceIn(0.05f, 1f)
                                    activity?.window?.let { win ->
                                        val lp = win.attributes
                                        lp.screenBrightness = next
                                        win.attributes = lp
                                    }
                                    hud = GestureHud(
                                        mode = PlayerDragGestureMode.BRIGHTNESS,
                                        label = "亮度 ${(next * 100).roundToInt()}%",
                                    )
                                }

                                PlayerDragGestureMode.VOLUME -> {
                                    val delta = -totalDy / (safeH * 0.75f)
                                    val nextVol = (startVolume + (delta * maxVolume))
                                        .roundToInt()
                                        .coerceIn(0, maxVolume)
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                                    val pct = ((nextVol.toFloat() / maxVolume) * 100f).roundToInt()
                                    hud = GestureHud(
                                        mode = PlayerDragGestureMode.VOLUME,
                                        label = "音量 $pct%",
                                    )
                                }

                                PlayerDragGestureMode.NONE -> Unit
                            }
                        }

                        try {
                            applyDragUpdate(dragAnchorPos)
                            var committedNormally = false
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!ch.pressed) {
                                    committedNormally = ch.changedToUp()
                                    ch.consume()
                                    break
                                }
                                if (ch.isConsumed || latestLocked || latestSheetOpen || !latestGesturesEnabled) {
                                    break
                                }
                                ch.consume()
                                applyDragUpdate(ch.position)
                            }
                            val dur = latestDurationSec
                            if (committedNormally && dragMode == PlayerDragGestureMode.SEEK && !seekCancelled && dur > 1.0) {
                                val safeW = boxSize.width.toFloat().coerceAtLeast(1f)
                                val deltaSec = (totalDx / safeW) * PLAYER_SWIPE_SEEK_MAX_SECONDS
                                val target = (startPlayPos + deltaSec).coerceIn(0.0, dur)
                                latestOnSeekCommit(target)
                            }
                        } finally {
                            hud = null
                        }
                        return@awaitEachGesture
                    }

                    // 出口 C：单指正常抬起 → 180ms 窗口内裁决单击 / 双击
                    val upChange = firstUpChange ?: return@awaitEachGesture
                    val secondDown = withTimeoutOrNull(PLAYER_DOUBLE_TAP_TIMEOUT_MS) {
                        awaitFirstDown(requireUnconsumed = false)
                    }
                    if (secondDown == null) {
                        latestOnSingleTap()
                        return@awaitEachGesture
                    }
                    if (secondDown.isConsumed) return@awaitEachGesture

                    val dist = hypot(
                        (secondDown.position.x - upChange.position.x).toDouble(),
                        (secondDown.position.y - upChange.position.y).toDouble(),
                    )
                    val secondInEdge = PlayerGesturePolicy.isInSystemEdgeExclusionZone(
                        x = secondDown.position.x,
                        y = secondDown.position.y,
                        width = boxSize.width.toFloat(),
                        height = boxSize.height.toFloat(),
                    )
                    if (dist > maxDoubleTapDistancePx || secondInEdge) {
                        latestOnSingleTap()
                        return@awaitEachGesture
                    }

                    while (true) {
                        val ev = awaitPointerEvent()
                        if (ev.changes.any { it.isConsumed } || ev.changes.count { it.pressed } > 1) {
                            return@awaitEachGesture
                        }
                        val ch = ev.changes.firstOrNull { it.id == secondDown.id } ?: return@awaitEachGesture
                        if (PlayerGesturePolicy.hasExceededSlop(
                                dx = ch.position.x - secondDown.position.x,
                                dy = ch.position.y - secondDown.position.y,
                                slopPx = dragSlopPx,
                            )
                        ) {
                            return@awaitEachGesture
                        }
                        if (!ch.pressed) {
                            if (ch.changedToUp()) {
                                when (PlayerGesturePolicy.resolveDoubleTapAction(
                                    tapX = secondDown.position.x,
                                    width = boxSize.width.toFloat(),
                                )) {
                                    PlayerDoubleTapAction.SEEK_BACKWARD ->
                                        latestOnDoubleTapSeek(-latestSeekStep.toDouble())
                                    PlayerDoubleTapAction.SEEK_FORWARD ->
                                        latestOnDoubleTapSeek(latestSeekStep.toDouble())
                                    PlayerDoubleTapAction.TOGGLE_PAUSE ->
                                        latestOnDoubleTap()
                                }
                            }
                            return@awaitEachGesture
                        }
                    }
                }
            },
    ) {
        if (longPressActive) {
            val speedStr = if (latestLongPressSpeed % 1f == 0f) {
                "${latestLongPressSpeed.toInt()}.0x"
            } else {
                String.format(java.util.Locale.US, "%.1fx", latestLongPressSpeed)
            }
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp)
                    .mpvGlassPanel(cornerRadius = 999.dp, baseColor = Color(0xCC17181C))
                    .padding(horizontal = 16.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.FastForward,
                    contentDescription = null,
                    tint = PlayerGlassTokens.SeekFg,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "长按倍速中 $speedStr",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        hud?.let { h ->
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .mpvGlassPanel(cornerRadius = 18.dp, baseColor = Color(0xBA17181C))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val icon = when (h.mode) {
                    PlayerDragGestureMode.SEEK -> when {
                        h.cancelled -> Icons.Rounded.Close
                        h.forward -> Icons.Rounded.FastForward
                        else -> Icons.Rounded.FastRewind
                    }
                    PlayerDragGestureMode.BRIGHTNESS -> Icons.Rounded.Brightness6
                    PlayerDragGestureMode.VOLUME -> Icons.AutoMirrored.Rounded.VolumeUp
                    PlayerDragGestureMode.NONE -> Icons.Rounded.FastForward
                }
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (h.cancelled) Color(0xFFFF8E8E) else PlayerGlassTokens.SeekFg,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = h.label,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}
