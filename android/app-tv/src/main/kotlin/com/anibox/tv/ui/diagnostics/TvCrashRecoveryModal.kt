package com.anibox.tv.ui.diagnostics

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay

/**
 * 冷启动检测到上次异常闪退或播放熔断降级后的恢复提示弹窗：
 * 使用独立窗口 [Dialog] 彻底隔绝底层页面（首页轮播/播放器等）焦点抢占与按键穿透，
 * 允许用户一步按键呼起手机扫码一键上报本次闪退日志，零 TV 打字门槛。
 */
@Composable
fun TvCrashRecoveryModal(
    title: String,
    message: String,
    onReportByQr: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = TvThemeTokens.palette
    val modalShape = RoundedCornerShape(TvMetrics.RadiusXl)
    val modalBgBrush = remember {
        Brush.verticalGradient(
            listOf(
                Color(0xFA242A36),
                Color(0xF51A1F29),
            ),
        )
    }
    val modalBorderBrush = remember {
        Brush.verticalGradient(
            listOf(
                Color(0x52FFFFFF),
                Color(0x1CFFFFFF),
            ),
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        val reportFocus = remember { FocusRequester() }
        val dismissFocus = remember { FocusRequester() }
        var modalHasFocus by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            for (attempt in 0 until 8) {
                delay(if (attempt == 0) 40L else 60L)
                if (modalHasFocus) break
                runCatching { reportFocus.requestFocus() }
            }
        }

        BackHandler(onBack = onDismiss)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xDE090C12))
                .padding(horizontal = 64.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .clip(modalShape)
                    .background(modalBgBrush)
                    .border(1.2.dp, modalBorderBrush, modalShape)
                    .onFocusChanged { modalHasFocus = it.hasFocus }
                    .focusGroup()
                    .padding(34.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = palette.warning,
                        modifier = Modifier.size(30.dp),
                    )
                    Text(
                        text = title,
                        color = palette.textPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Text(
                    text = message,
                    color = palette.textSecondary,
                    fontSize = 16.sp,
                    lineHeight = 24.sp,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvActionPill(
                        onClick = onReportByQr,
                        primary = true,
                        horizontalPadding = 24.dp,
                        verticalPadding = 12.dp,
                        modifier = Modifier
                            .focusRequester(reportFocus)
                            .focusProperties {
                                right = dismissFocus
                                left = FocusRequester.Cancel
                                up = FocusRequester.Cancel
                                down = FocusRequester.Cancel
                            },
                    ) { _, fg ->
                        TvAnimatedIcon(Icons.Rounded.QrCodeScanner, null, tint = fg, modifier = Modifier.size(20.dp))
                        Text("手机扫码上报日志", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }

                    TvActionPill(
                        onClick = onDismiss,
                        horizontalPadding = 22.dp,
                        verticalPadding = 12.dp,
                        modifier = Modifier
                            .focusRequester(dismissFocus)
                            .focusProperties {
                                left = reportFocus
                                right = FocusRequester.Cancel
                                up = FocusRequester.Cancel
                                down = FocusRequester.Cancel
                            },
                    ) { _, fg ->
                        Text("暂不上报", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}
