package com.anibox.mobile.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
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
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 收紧双击判定窗口至 180ms，兼顾双击暂停与快速单击显隐控制栏防误触 */
private const val PLAYER_DOUBLE_TAP_TIMEOUT_MS = 180L
private const val PLAYER_LONG_PRESS_TIMEOUT_MS = 380L
/** 横滑进度条时，从左到右最大跨度（借鉴 animeko：刚好覆盖约 90s OP/ED） */
private const val PLAYER_SWIPE_SEEK_MAX_SECONDS = 97.0
/** 横滑快进/快退时，手指相对按下点上滑超过该距离即取消本次跳转，滑回即恢复 */
private const val PLAYER_SWIPE_SEEK_CANCEL_UP_DP = 144f

private enum class GestureMode { NONE, SEEK, BRIGHTNESS, VOLUME }

private data class GestureHud(
    val mode: GestureMode,
    val label: String,
    val forward: Boolean = true,
    val cancelled: Boolean = false,
)

/**
 * 播放器手势交互层：
 * - 单击：显隐上下玻璃控件栏；
 * - 双击：播放/暂停；
 * - 长按：临时切换至自定义倍速（松手自动恢复原倍速）；
 * - 水平滑动：快进/快退并弹出居中液态玻璃时间胶囊；
 * - 左半屏上下滑：调节亮度；右半屏上下滑：调节媒体音量。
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
                val longPressSlopPx = 20.dp.toPx()
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    // 在长按阈值时间内等待抬起：未抬起且未拖动则进入长按倍速模式
                    val firstUp = withTimeoutOrNull(PLAYER_LONG_PRESS_TIMEOUT_MS) {
                        waitForUpOrCancellation()
                    }
                    if (firstUp == null) {
                        val moved = currentEvent.changes.any { ch ->
                            hypot(
                                (ch.position.x - firstDown.position.x).toDouble(),
                                (ch.position.y - firstDown.position.y).toDouble(),
                            ) > longPressSlopPx
                        }
                        val stillPressed = currentEvent.changes.any { it.pressed }
                        if (!moved && stillPressed && !latestLocked && !latestSheetOpen) {
                            val myTicket = ++longPressTicketRef[0]
                            longPressActive = true
                            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                            latestOnLongPressStart()
                            try {
                                // 持续等待直到全部手指抬起或手势被取消
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    ev.changes.forEach { it.consume() }
                                    if (ev.changes.none { it.pressed }) break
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
                    // 锁屏或侧栏打开时直接 0ms 响应单击，不等待双击判定
                    if (latestLocked || latestSheetOpen) {
                        latestOnSingleTap()
                        return@awaitEachGesture
                    }
                    val secondDown = withTimeoutOrNull(PLAYER_DOUBLE_TAP_TIMEOUT_MS) {
                        awaitFirstDown(requireUnconsumed = false)
                    }
                    if (secondDown == null) {
                        latestOnSingleTap()
                    } else {
                        val secondUp = waitForUpOrCancellation()
                        if (secondUp != null) {
                            val dist = hypot(
                                (secondDown.position.x - firstUp.position.x).toDouble(),
                                (secondDown.position.y - firstUp.position.y).toDouble(),
                            )
                            if (dist <= maxDoubleTapDistancePx) {
                                val w = boxSize.width.toFloat()
                                val tapX = secondDown.position.x
                                when {
                                    w > 0f && tapX < w * 0.25f -> latestOnDoubleTapSeek(-latestSeekStep.toDouble())
                                    w > 0f && tapX > w * 0.75f -> latestOnDoubleTapSeek(latestSeekStep.toDouble())
                                    else -> latestOnDoubleTap()
                                }
                            } else {
                                latestOnSingleTap()
                            }
                        }
                    }
                }
            }
            .pointerInput(locked, gesturesEnabled) {
                if (locked || !gesturesEnabled) return@pointerInput
                val cancelUpDistancePx = PLAYER_SWIPE_SEEK_CANCEL_UP_DP * density
                var mode = GestureMode.NONE
                var startX = 0f
                var startY = 0f
                var totalDx = 0f
                var totalDy = 0f
                var seekCancelled = false
                var startPos = 0.0
                var startBrightness = 0.5f
                var startVolume = 0
                var maxVolume = 15

                detectDragGestures(
                    onDragStart = { offset ->
                        mode = GestureMode.NONE
                        startX = offset.x
                        startY = offset.y
                        totalDx = 0f
                        totalDy = 0f
                        seekCancelled = false
                        startPos = latestPositionProvider()
                        val curB = activity?.window?.attributes?.screenBrightness ?: -1f
                        startBrightness = if (curB < 0f) 0.5f else curB.coerceIn(0.05f, 1f)
                        maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        totalDx += dragAmount.x
                        totalDy += dragAmount.y
                        val w = boxSize.width.toFloat().coerceAtLeast(1f)
                        val h = boxSize.height.toFloat().coerceAtLeast(1f)

                        if (mode == GestureMode.NONE) {
                            if (abs(totalDx) > 22f || abs(totalDy) > 22f) {
                                mode = if (abs(totalDx) > abs(totalDy)) {
                                    GestureMode.SEEK
                                } else if (startX < w / 2f) {
                                    GestureMode.BRIGHTNESS
                                } else {
                                    GestureMode.VOLUME
                                }
                            } else {
                                return@detectDragGestures
                            }
                        }

                        when (mode) {
                            GestureMode.SEEK -> {
                                val dur = latestDurationSec
                                if (dur > 1.0) {
                                    // 基准线取手指按下点 startY，避免 touch slop 吃掉垂直偏移
                                    seekCancelled = (startY - change.position.y) > cancelUpDistancePx
                                    if (seekCancelled) {
                                        hud = GestureHud(
                                            mode = GestureMode.SEEK,
                                            label = "松手取消跳转",
                                            cancelled = true,
                                        )
                                    } else {
                                        val deltaSec = (totalDx / w) * PLAYER_SWIPE_SEEK_MAX_SECONDS
                                        val target = (startPos + deltaSec).coerceIn(0.0, dur)
                                        val sign = if (deltaSec >= 0) "+" else ""
                                        hud = GestureHud(
                                            mode = GestureMode.SEEK,
                                            label = "${formatPlayerTime(target)} / ${formatPlayerTime(dur)}  (${sign}${deltaSec.roundToInt()}s)",
                                            forward = deltaSec >= 0,
                                            cancelled = false,
                                        )
                                    }
                                }
                            }

                            GestureMode.BRIGHTNESS -> {
                                val delta = -totalDy / (h * 0.75f)
                                val next = (startBrightness + delta).coerceIn(0.05f, 1f)
                                activity?.window?.let { win ->
                                    val lp = win.attributes
                                    lp.screenBrightness = next
                                    win.attributes = lp
                                }
                                hud = GestureHud(
                                    mode = GestureMode.BRIGHTNESS,
                                    label = "亮度 ${(next * 100).roundToInt()}%",
                                )
                            }

                            GestureMode.VOLUME -> {
                                val delta = -totalDy / (h * 0.75f)
                                val nextVol = (startVolume + (delta * maxVolume)).roundToInt().coerceIn(0, maxVolume)
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                                val pct = ((nextVol.toFloat() / maxVolume) * 100f).roundToInt()
                                hud = GestureHud(
                                    mode = GestureMode.VOLUME,
                                    label = "音量 $pct%",
                                )
                            }

                            GestureMode.NONE -> Unit
                        }
                    },
                    onDragEnd = {
                        val dur = latestDurationSec
                        if (mode == GestureMode.SEEK && !seekCancelled && dur > 1.0) {
                            val w = boxSize.width.toFloat().coerceAtLeast(1f)
                            val deltaSec = (totalDx / w) * PLAYER_SWIPE_SEEK_MAX_SECONDS
                            val target = (startPos + deltaSec).coerceIn(0.0, dur)
                            latestOnSeekCommit(target)
                        }
                        seekCancelled = false
                        hud = null
                        mode = GestureMode.NONE
                    },
                    onDragCancel = {
                        seekCancelled = false
                        hud = null
                        mode = GestureMode.NONE
                    },
                )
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
                    GestureMode.SEEK -> when {
                        h.cancelled -> Icons.Rounded.Close
                        h.forward -> Icons.Rounded.FastForward
                        else -> Icons.Rounded.FastRewind
                    }
                    GestureMode.BRIGHTNESS -> Icons.Rounded.Brightness6
                    GestureMode.VOLUME -> Icons.AutoMirrored.Rounded.VolumeUp
                    GestureMode.NONE -> Icons.Rounded.FastForward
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
