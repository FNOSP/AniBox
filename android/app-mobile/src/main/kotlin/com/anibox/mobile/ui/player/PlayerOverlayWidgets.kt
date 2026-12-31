package com.anibox.mobile.ui.player

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 播放器覆盖提示与左右快捷悬浮控件集合（从 PlayerScreen 拆出）：
 * - 加载/缓冲/错误居中悬浮面板；
 * - 跳过片头/片尾轻量提示胶囊；
 * - 带弹幕截图完成提示与分享胶囊；
 * - 居中左置画中画按钮 & 居中右置锁屏按钮。
 */
@Composable
internal fun BoxScope.PlayerCenterStatusOverlay(
    isInPipMode: Boolean,
    activeError: String?,
    isLoading: Boolean,
    isBuffering: Boolean,
    statusText: String?,
    showSwitchRoute: Boolean,
    showManualTranscode: Boolean = false,
    onBack: () -> Unit,
    onSwitchRoute: () -> Unit,
    onManualTranscode: () -> Unit = {},
    onRetry: () -> Unit,
) {
    if (!isInPipMode && activeError != null && !isLoading && !isBuffering) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 28.dp)
                .mpvGlassPanel(cornerRadius = 18.dp, baseColor = Color(0xCC17181C))
                .padding(horizontal = 22.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = activeError,
                color = Color.White,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.16f))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "返回",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (showSwitchRoute) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xFF2E6BE6))
                            .clickable(onClick = onSwitchRoute)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "切换线路",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (showManualTranscode) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.20f))
                            .clickable(onClick = onManualTranscode)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "服务端转码",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White)
                        .clickable(onClick = onRetry)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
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
    } else if (isLoading || isBuffering || statusText != null) {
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
                    text = if (isBuffering) "正在缓冲..." else (statusText ?: "正在加载视频..."),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.PlayerFloatingToastsAndSideButtons(
    context: Context,
    isInPipMode: Boolean,
    controlsVisible: Boolean,
    screenLocked: Boolean,
    hasActiveSheet: Boolean,
    skipToast: String?,
    screenshotToast: PlayerScreenshotResult?,
    onDismissScreenshotToast: () -> Unit,
    onEnterPip: () -> Unit,
    onToggleLock: () -> Unit,
) {
    // 跳过片头/片尾轻量提示胶囊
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
            .statusBarsPadding()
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

    // 带弹幕截图完成提示胶囊
    AnimatedVisibility(
        visible = !isInPipMode && screenshotToast != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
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
                            .clip(RoundedCornerShape(999.dp))
                            .background(PlayerGlassTokens.SeekFg.copy(alpha = 0.24f))
                            .clickable {
                                onDismissScreenshotToast()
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

    // 居中左置：画中画（PiP）按钮
    AnimatedVisibility(
        visible = !isInPipMode && controlsVisible && !screenLocked && !hasActiveSheet,
        enter = fadeIn(tween(140, easing = FastOutSlowInEasing)),
        exit = fadeOut(tween(110, easing = FastOutLinearInEasing)),
        modifier = Modifier
            .align(Alignment.CenterStart)
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(start = 18.dp),
    ) {
        MpvControlButton(
            onClick = onEnterPip,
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

    // 居中右置：锁定/解锁屏幕按钮
    AnimatedVisibility(
        visible = !isInPipMode && controlsVisible && !hasActiveSheet,
        enter = fadeIn(tween(140, easing = FastOutSlowInEasing)),
        exit = fadeOut(tween(110, easing = FastOutLinearInEasing)),
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(end = 18.dp),
    ) {
        MpvControlButton(
            onClick = onToggleLock,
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
}
