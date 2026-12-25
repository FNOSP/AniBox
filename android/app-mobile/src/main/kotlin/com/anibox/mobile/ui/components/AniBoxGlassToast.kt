package com.anibox.mobile.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

enum class AniBoxToastTone {
    INFO,
    SUCCESS,
    ERROR,
}

data class AniBoxToastEvent(
    val id: Long,
    val message: String,
    val tone: AniBoxToastTone = AniBoxToastTone.INFO,
    val durationMs: Long = 2200L,
)

/**
 * 全局顶部半透明液态玻璃提示胶囊控制器（彻底替代 Android 原生实色底部 Toast）。
 */
object AniBoxToast {
    private val seq = AtomicLong(0L)
    private val _current = MutableStateFlow<AniBoxToastEvent?>(null)
    val current: StateFlow<AniBoxToastEvent?> = _current.asStateFlow()

    fun show(
        message: String,
        tone: AniBoxToastTone? = null,
        durationMs: Long = 2200L,
    ) {
        val text = message.trim()
        if (text.isEmpty()) return
        val inferredTone = tone ?: when {
            text.contains("失败") || text.contains("错误") || text.contains("异常") || text.contains("无法") ->
                AniBoxToastTone.ERROR
            text.contains("成功") || text.contains("已保存") || text.contains("已入队") ||
                text.contains("已复制") || text.contains("已加入") || text.contains("已清除") ||
                text.contains("已清空") ->
                AniBoxToastTone.SUCCESS
            else -> AniBoxToastTone.INFO
        }
        _current.value = AniBoxToastEvent(
            id = seq.incrementAndGet(),
            message = text,
            tone = inferredTone,
            durationMs = durationMs,
        )
    }

    fun dismiss(id: Long? = null) {
        val cur = _current.value ?: return
        if (id == null || cur.id == id) {
            _current.value = null
        }
    }
}

/**
 * 挂载在 AppShell 最顶层的顶部半透明液态玻璃通知胶囊：
 * - 位于状态栏正下方，与全站液态玻璃卡片/底栏材质完全一致；
 * - Apple Spring 轻微回弹下滑入场，easeIn 180ms 上滑淡出。
 */
@Composable
fun AniBoxToastHost(
    modifier: Modifier = Modifier,
) {
    val event by AniBoxToast.current.collectAsState()
    val palette = AniBoxColors.palette

    LaunchedEffect(event?.id) {
        val cur = event ?: return@LaunchedEffect
        delay(cur.durationMs)
        AniBoxToast.dismiss(cur.id)
    }

    Box(
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 60.dp, start = 20.dp, end = 20.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = event != null,
            enter = fadeIn(tween(180)) +
                slideInVertically(
                    animationSpec = spring(
                        dampingRatio = 0.80f,
                        stiffness = Spring.StiffnessMedium,
                    ),
                    initialOffsetY = { -it },
                ) +
                scaleIn(
                    animationSpec = spring(
                        dampingRatio = 0.82f,
                        stiffness = Spring.StiffnessMedium,
                    ),
                    initialScale = 0.92f,
                ),
            exit = fadeOut(tween(180)) +
                slideOutVertically(
                    animationSpec = tween(180),
                    targetOffsetY = { -it / 2 },
                ) +
                scaleOut(
                    animationSpec = tween(180),
                    targetScale = 0.94f,
                ),
        ) {
            event?.let { cur ->
                val dotColor = when (cur.tone) {
                    AniBoxToastTone.SUCCESS -> Color(0xFF30D158)
                    AniBoxToastTone.ERROR -> Color(0xFFFF453A)
                    AniBoxToastTone.INFO -> palette.primary
                }
                val toastFill = if (palette.isDark) Color(0xF0182030) else Color(0xF7FFFFFF)
                val toastBorder = if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color(0x1E0F172A)
                Row(
                    modifier = Modifier
                        .widthIn(max = 328.dp)
                        .shadow(
                            elevation = 14.dp,
                            shape = CircleShape,
                            ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.45f else 0.14f),
                            spotColor = Color.Black.copy(alpha = if (palette.isDark) 0.50f else 0.18f),
                        )
                        .clip(CircleShape)
                        .background(toastFill)
                        .border(0.9.dp, toastBorder, CircleShape)
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = cur.message,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text0,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
