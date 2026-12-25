package com.anibox.mobile.ui.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.rememberAppStarted
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class BatteryTier {
    CHARGING,
    FULL,
    HIGH,
    MEDIUM,
    LOW,
}

private fun resolveBatteryTier(levelPct: Int, isCharging: Boolean): BatteryTier = when {
    isCharging -> BatteryTier.CHARGING
    levelPct >= 80 -> BatteryTier.FULL
    levelPct >= 55 -> BatteryTier.HIGH
    levelPct >= 25 -> BatteryTier.MEDIUM
    else -> BatteryTier.LOW
}

/**
 * 全屏播放器右上角细粒度状态指示簇：
 * - 实时系统时间（HH:mm，等宽数字防跳动）；
 * - 5 档矢量电池图标（充电中 / 满电 4 格 / 高电 3 格 / 中电 2 格 / 低电 1 格红警），几何比例对齐青空次元 SVG；
 * - 精确电量百分比。
 */
@Composable
fun PlayerStatusCluster(
    isTabletUi: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isAppStarted = rememberAppStarted()
    var batteryPct by remember { mutableIntStateOf(100) }
    var isCharging by remember { mutableStateOf(false) }
    var timeText by remember { mutableStateOf(formatClockNow()) }

    DisposableEffect(context, isAppStarted) {
        if (!isAppStarted) {
            return@DisposableEffect onDispose {}
        }
        fun readBattery(intent: Intent?) {
            if (intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (level >= 0) {
                batteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
            }
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        }

        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        readBattery(sticky)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                readBattery(intent)
            }
        }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    LaunchedEffect(isAppStarted) {
        if (!isAppStarted) return@LaunchedEffect
        while (true) {
            timeText = formatClockNow()
            delay(15_000L)
        }
    }

    val tier = resolveBatteryTier(batteryPct, isCharging)
    val batteryTint = when (tier) {
        BatteryTier.CHARGING -> Color(0xFF4ADE80)
        BatteryTier.LOW -> Color(0xFFFF6B6B)
        else -> Color.White.copy(alpha = 0.94f)
    }
    val textSize = if (isTabletUi) 13.sp else 12.sp
    val textStyle = TextStyle(
        color = Color.White.copy(alpha = 0.92f),
        fontSize = textSize,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
        shadow = Shadow(
            color = Color(0x77000000),
            offset = Offset(0f, 1f),
            blurRadius = 3f,
        ),
    )

    Row(
        modifier = modifier.padding(start = if (isTabletUi) 8.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isTabletUi) 7.dp else 5.dp),
    ) {
        Text(text = timeText, style = textStyle)
        PlayerBatteryIcon(
            tier = tier,
            tint = batteryTint,
            modifier = Modifier.size(width = if (isTabletUi) 24.dp else 21.dp, height = if (isTabletUi) 15.dp else 13.dp),
        )
        Text(
            text = "$batteryPct%",
            style = textStyle.copy(color = if (tier == BatteryTier.LOW) Color(0xFFFF8585) else textStyle.color),
        )
    }
}

@Composable
private fun PlayerBatteryIcon(
    tier: BatteryTier,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = (h * 0.13f).coerceAtLeast(1.5f)
        val bodyW = w * 0.84f
        val bodyH = h * 0.82f
        val bodyTop = (h - bodyH) / 2f
        val corner = CornerRadius(h * 0.22f, h * 0.22f)

        // 电池圆角外壳
        drawRoundRect(
            color = tint,
            topLeft = Offset(strokeW / 2f, bodyTop),
            size = Size(bodyW - strokeW, bodyH),
            cornerRadius = corner,
            style = Stroke(width = strokeW),
        )

        // 右侧正极凸点
        val capW = w * 0.10f
        val capH = bodyH * 0.42f
        drawRoundRect(
            color = tint,
            topLeft = Offset(bodyW + w * 0.03f, (h - capH) / 2f),
            size = Size(capW, capH),
            cornerRadius = CornerRadius(capW, capW),
        )

        if (tier == BatteryTier.CHARGING) {
            // 充电闪电符号（居中）
            val cx = bodyW * 0.50f
            val bolt = Path().apply {
                moveTo(cx + bodyW * 0.06f, bodyTop + bodyH * 0.16f)
                lineTo(cx - bodyW * 0.12f, bodyTop + bodyH * 0.54f)
                lineTo(cx + bodyW * 0.01f, bodyTop + bodyH * 0.54f)
                lineTo(cx - bodyW * 0.07f, bodyTop + bodyH * 0.86f)
                lineTo(cx + bodyW * 0.13f, bodyTop + bodyH * 0.46f)
                lineTo(cx, bodyTop + bodyH * 0.46f)
                close()
            }
            drawPath(path = bolt, color = tint)
        } else {
            // 1~4 格竖条（对齐 player_battery_full/high/medium/low.svg）
            val bars = when (tier) {
                BatteryTier.FULL -> 4
                BatteryTier.HIGH -> 3
                BatteryTier.MEDIUM -> 2
                BatteryTier.LOW -> 1
                BatteryTier.CHARGING -> 0
            }
            val innerLeft = strokeW * 1.65f
            val innerRight = bodyW - strokeW * 1.65f
            val innerW = (innerRight - innerLeft).coerceAtLeast(1f)
            val step = innerW / 4f
            val barStroke = (step * 0.58f).coerceAtLeast(1.6f)
            val barTop = bodyTop + bodyH * 0.28f
            val barBottom = bodyTop + bodyH * 0.72f
            for (i in 0 until bars) {
                val x = innerLeft + step * (i + 0.5f)
                drawLine(
                    color = tint,
                    start = Offset(x, barTop),
                    end = Offset(x, barBottom),
                    strokeWidth = barStroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

private fun formatClockNow(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
