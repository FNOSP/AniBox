package com.anibox.mobile.ui.music.player.namida

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.music.playback.DefaultMusicEqFrequencies
import com.anibox.mobile.music.playback.DefaultMusicEqPresets
import com.anibox.mobile.music.playback.MusicPlaybackEngine
import com.anibox.mobile.music.playback.MusicPlaybackState
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import java.util.Locale
import kotlin.math.abs

/**
 * 1:1 复刻 Namida `collection_dark_1.webp` 右侧 `Sound Control` 全屏音效与参数均衡页面：
 * - Speed / Pitch 切换调节滑块（带左右 `< >` 步进与重置按钮）
 * - Volume 独立轨道音量（0~100%）
 * - Loudness Enhancer (PreAmp) 响度增强开关与 0~12dB 滑块
 * - 可视化 10 段参量均衡曲线图（+12 ~ -12 dB 坐标网格 + 平滑曲线 + 1~10 编号圆点节点）
 * - 10 频段横向卡片（31Hz ~ 16kHz）+ 选中频段精细增益滑块
 * - 预设胶囊栏（Custom / Flat / Bass Boost / Treble Boost / Rock / Pop / Vocal / Jazz）
 * - 睡眠定时快捷设置
 */
@Composable
fun NamidaSoundControlSheet(
    state: MusicPlaybackState,
    colors: NamidaColorScheme,
    engine: MusicPlaybackEngine,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler { onClose() }

    var showPitchMode by remember { mutableStateOf(false) }
    var selectedBandIndex by remember { mutableIntStateOf(0) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.scaffold)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 顶栏（对齐 collection_dark_1.webp 右侧 `←  |||  Configure`）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .yumaClickable(pressedScale = 0.90f, onClick = onClose)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = colors.onSurface, modifier = Modifier.size(22.dp))
            }
            Spacer(modifier = Modifier.width(6.dp))
            Icon(Icons.Rounded.GraphicEq, null, tint = colors.primary, modifier = Modifier.size(22.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "声音与均衡",
                fontFamily = NamidaLexendFont,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = colors.textLarge,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .yumaClickable(pressedScale = 0.92f) {
                        engine.resetSpeedAndPitch()
                        engine.setTrackVolume(1f)
                        engine.setLoudnessEnabled(false)
                        engine.setLoudnessGainDb(0f)
                        engine.applyEqPreset(DefaultMusicEqPresets.first())
                        engine.setEqEnabled(false)
                        AniBoxToast.show("已重置全部声音参数")
                    }
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.card)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text("全部重置", fontFamily = NamidaLexendFont, fontSize = 11.5.sp, color = colors.textMedium)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Speed / Pitch 滑块（1:1 对齐 collection_dark_1.webp 顶排）
            NamidaSoundSliderBlock(
                icon = Icons.Rounded.Speed,
                title = if (showPitchMode) "音调 Pitch" else "速度 Speed",
                valueLabel = String.format(Locale.US, "%.2fx", if (showPitchMode) state.playbackPitch else state.playbackSpeed),
                value = if (showPitchMode) state.playbackPitch else state.playbackSpeed,
                valueRange = 0.5f..2.0f,
                colors = colors,
                extraChip = if (showPitchMode) "切速度" else "Pitch",
                onExtraChipClick = { showPitchMode = !showPitchMode },
                onStepMinus = {
                    if (showPitchMode) engine.setPlaybackPitch(state.playbackPitch - 0.05f)
                    else engine.setPlaybackSpeed(state.playbackSpeed - 0.05f)
                },
                onStepPlus = {
                    if (showPitchMode) engine.setPlaybackPitch(state.playbackPitch + 0.05f)
                    else engine.setPlaybackSpeed(state.playbackSpeed + 0.05f)
                },
                onReset = {
                    if (showPitchMode) engine.setPlaybackPitch(1f) else engine.setPlaybackSpeed(1f)
                },
                onValueChange = { v ->
                    val snapped = (v * 20f).toInt() / 20f
                    if (showPitchMode) engine.setPlaybackPitch(snapped) else engine.setPlaybackSpeed(snapped)
                },
            )

            // 2. Volume 滑块
            NamidaSoundSliderBlock(
                icon = Icons.AutoMirrored.Rounded.VolumeUp,
                title = "音量 Volume",
                valueLabel = "${(state.trackVolume * 100).toInt()}%",
                value = state.trackVolume,
                valueRange = 0f..1f,
                colors = colors,
                onStepMinus = { engine.setTrackVolume(state.trackVolume - 0.05f) },
                onStepPlus = { engine.setTrackVolume(state.trackVolume + 0.05f) },
                onReset = { engine.setTrackVolume(1f) },
                onValueChange = { engine.setTrackVolume(it) },
            )

            // 3. Loudness Enhancer (PreAmp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.card)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Hearing, null, tint = colors.iconTinted, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Loudness Enhancer (PreAmp)",
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp,
                            color = colors.textLarge,
                        )
                        Text(
                            text = String.format(Locale.US, "+%.1f dB", state.loudnessGainDb),
                            fontFamily = NamidaLexendFont,
                            fontSize = 11.5.sp,
                            color = colors.primary,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .yumaClickable { engine.setLoudnessGainDb(0f); engine.setLoudnessEnabled(false) }
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Refresh, "重置响度", tint = colors.icon, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Switch(
                        checked = state.loudnessEnabled,
                        onCheckedChange = { engine.setLoudnessEnabled(it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = colors.primary, checkedThumbColor = colors.onPrimary),
                    )
                }
                Slider(
                    value = state.loudnessGainDb,
                    onValueChange = { engine.setLoudnessGainDb(it) },
                    valueRange = 0f..12f,
                    colors = SliderDefaults.colors(thumbColor = colors.primary, activeTrackColor = colors.primary),
                )
            }

            // 4. 10 段参量均衡器卡片（1:1 复刻 collection_dark_1.webp 中部 1~10 节点曲线图 + 频段卡片 + 预设栏）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.card)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Tune, null, tint = colors.iconTinted, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Equalizer 均衡器",
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = colors.textLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = state.eqEnabled,
                        onCheckedChange = { engine.setEqEnabled(it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = colors.primary, checkedThumbColor = colors.onPrimary),
                    )
                }

                // 10 节点可视化曲线画布（点击任意频段列可直接选中调节）
                NamidaEqCurveCanvas(
                    bandsDb = state.eqBandsDb,
                    selectedBand = selectedBandIndex,
                    enabled = state.eqEnabled,
                    colors = colors,
                    onSelectBand = { selectedBandIndex = it },
                )

                // 频段编号滑块与精细增益控制
                val curFreq = DefaultMusicEqFrequencies.getOrElse(selectedBandIndex) { "1kHz" }
                val curGain = state.eqBandsDb.getOrElse(selectedBandIndex) { 0f }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "频段 ${selectedBandIndex + 1} ($curFreq)",
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.5.sp,
                        color = colors.textMedium,
                    )
                    Text(
                        text = String.format(Locale.US, "%+.1f dB", curGain),
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp,
                        color = colors.primary,
                    )
                }
                Slider(
                    value = curGain,
                    onValueChange = { engine.setEqBandDb(selectedBandIndex, (it * 2f).toInt() / 2f) },
                    valueRange = -12f..12f,
                    colors = SliderDefaults.colors(thumbColor = colors.primary, activeTrackColor = colors.primary),
                )

                // 横向 10 个频段状态卡片（1:1 复刻 collection_dark_1.webp 曲线下方频段芯片行）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DefaultMusicEqFrequencies.forEachIndexed { idx, freq ->
                        val active = idx == selectedBandIndex
                        val db = state.eqBandsDb.getOrElse(idx) { 0f }
                        Column(
                            modifier = Modifier
                                .yumaClickable(pressedScale = 0.94f) { selectedBandIndex = idx }
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) colors.primary.copy(alpha = 0.22f) else colors.scaffold.copy(alpha = 0.72f))
                                .border(
                                    0.8.dp,
                                    if (active) colors.primary.copy(alpha = 0.65f) else colors.divider.copy(alpha = 0.35f),
                                    RoundedCornerShape(10.dp),
                                )
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "${idx + 1}  $freq",
                                fontFamily = NamidaLexendFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp,
                                color = if (active) colors.primary else colors.textLarge,
                            )
                            Text(
                                text = String.format(Locale.US, "%+.1f dB", db),
                                fontFamily = NamidaLexendFont,
                                fontSize = 10.sp,
                                color = colors.textSmall,
                            )
                        }
                    }
                }

                // 预设胶囊栏（Flat / Bass Boost / Treble Boost / Rock / Pop / Vocal / Jazz）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DefaultMusicEqPresets.forEach { preset ->
                        val active = state.eqPresetName == preset.name
                        Box(
                            modifier = Modifier
                                .yumaClickable(pressedScale = 0.94f) {
                                    engine.setEqEnabled(true)
                                    engine.applyEqPreset(preset)
                                }
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) colors.primary else colors.scaffold.copy(alpha = 0.75f))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = preset.name,
                                fontFamily = NamidaLexendFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.5.sp,
                                color = if (active) colors.onPrimary else colors.textMedium,
                            )
                        }
                    }
                }
            }

            // 5. 睡眠定时快捷卡片
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.card)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Bedtime, null, tint = colors.iconTinted, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "睡眠定时",
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = colors.textLarge,
                        modifier = Modifier.weight(1f),
                    )
                    val timerLabel = when {
                        state.sleepTimerRemainingSeconds != null && state.sleepTimerRemainingSeconds > 0 ->
                            "%02d:%02d".format(state.sleepTimerRemainingSeconds / 60, state.sleepTimerRemainingSeconds % 60)
                        state.sleepAfterCurrentTrack -> "播完本首"
                        else -> "未开启"
                    }
                    Text(timerLabel, fontFamily = NamidaLexendFont, fontSize = 12.sp, color = colors.primary)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("15分" to 15, "30分" to 30, "60分" to 60, "关闭" to 0).forEach { (lbl, mins) ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .yumaClickable(pressedScale = 0.94f) {
                                    engine.setSleepTimerMinutes(mins)
                                    AniBoxToast.show(if (mins > 0) "已定时 $mins 分钟" else "已关闭睡眠定时")
                                }
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.scaffold.copy(alpha = 0.72f))
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(lbl, fontFamily = NamidaLexendFont, fontSize = 12.sp, color = colors.textMedium)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@Composable
private fun NamidaSoundSliderBlock(
    icon: ImageVector,
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    colors: NamidaColorScheme,
    extraChip: String? = null,
    onExtraChipClick: (() -> Unit)? = null,
    onStepMinus: () -> Unit,
    onStepPlus: () -> Unit,
    onReset: () -> Unit,
    onValueChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.card)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Icon(icon, null, tint = colors.iconTinted, modifier = Modifier.size(19.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                fontFamily = NamidaLexendFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.5.sp,
                color = colors.textLarge,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = valueLabel,
                fontFamily = NamidaLexendFont,
                fontSize = 12.5.sp,
                color = colors.primary,
                modifier = Modifier.weight(1f),
            )
            if (extraChip != null && onExtraChipClick != null) {
                Box(
                    modifier = Modifier
                        .yumaClickable(pressedScale = 0.94f, onClick = onExtraChipClick)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.scaffold.copy(alpha = 0.72f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(extraChip, fontFamily = NamidaLexendFont, fontSize = 11.sp, color = colors.textMedium)
                }
                Spacer(modifier = Modifier.width(6.dp))
            }
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .yumaClickable(pressedScale = 0.88f, onClick = onReset)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Refresh, "重置", tint = colors.icon, modifier = Modifier.size(16.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Icon(
                imageVector = Icons.Rounded.ChevronLeft,
                contentDescription = "减小",
                tint = colors.icon,
                modifier = Modifier
                    .size(26.dp)
                    .yumaClickable(onClick = onStepMinus),
            )
            Slider(
                value = value,
                onValueChange = onValueChange,
                valueRange = valueRange,
                colors = SliderDefaults.colors(
                    thumbColor = colors.primary,
                    activeTrackColor = colors.primary.copy(alpha = 0.85f),
                    inactiveTrackColor = colors.onSurface.copy(alpha = 0.14f),
                ),
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "增大",
                tint = colors.icon,
                modifier = Modifier
                    .size(26.dp)
                    .yumaClickable(onClick = onStepPlus),
            )
        }
    }
}

@Composable
private fun NamidaEqCurveCanvas(
    bandsDb: List<Float>,
    selectedBand: Int,
    enabled: Boolean,
    colors: NamidaColorScheme,
    onSelectBand: (Int) -> Unit,
) {
    val lineColor = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.35f)
    val gridColor = colors.onSurface.copy(alpha = 0.10f)
    val zeroLineColor = colors.onSurface.copy(alpha = 0.24f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(156.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.scaffold.copy(alpha = 0.65f))
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(bandsDb.size) {
                    detectTapGestures { offset ->
                        val count = bandsDb.size.coerceAtLeast(1)
                        val idx = ((offset.x / size.width.toFloat().coerceAtLeast(1f)) * count)
                            .toInt()
                            .coerceIn(0, count - 1)
                        onSelectBand(idx)
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            val padX = 14.dp.toPx()
            val padY = 12.dp.toPx()
            val innerW = (w - padX * 2).coerceAtLeast(1f)
            val innerH = (h - padY * 2).coerceAtLeast(1f)

            // 5 条水平 dB 网格线 (+12, +6, 0, -6, -12)
            for (g in 0..4) {
                val y = padY + innerH * (g / 4f)
                drawLine(
                    color = if (g == 2) zeroLineColor else gridColor,
                    start = Offset(padX, y),
                    end = Offset(w - padX, y),
                    strokeWidth = if (g == 2) 1.5f else 1f,
                )
            }

            val count = bandsDb.size.coerceAtLeast(2)
            val points = List(count) { i ->
                val x = padX + innerW * (i.toFloat() / (count - 1))
                val db = bandsDb[i].coerceIn(-12f, 12f)
                val y = padY + innerH * (1f - (db + 12f) / 24f)
                Offset(x, y)
            }

            // 垂直频段线
            points.forEach { pt ->
                drawLine(color = gridColor, start = Offset(pt.x, padY), end = Offset(pt.x, h - padY), strokeWidth = 1f)
            }

            // 平滑贝塞尔响应曲线
            val path = Path().apply {
                moveTo(points.first().x, points.first().y)
                for (i in 0 until points.lastIndex) {
                    val p0 = points[i]
                    val p1 = points[i + 1]
                    val midX = (p0.x + p1.x) * 0.5f
                    cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                }
            }
            drawPath(
                path = path,
                color = lineColor,
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
            )

            // 10 个节点圆点（选中项高亮放大外圈）
            points.forEachIndexed { idx, pt ->
                val sel = idx == selectedBand
                if (sel) {
                    drawCircle(color = lineColor.copy(alpha = 0.28f), radius = 12.dp.toPx(), center = pt)
                }
                drawCircle(color = lineColor, radius = if (sel) 7.5.dp.toPx() else 5.5.dp.toPx(), center = pt)
                drawCircle(color = colors.onPrimary, radius = if (sel) 3.dp.toPx() else 2.dp.toPx(), center = pt)
            }
        }
    }
}
