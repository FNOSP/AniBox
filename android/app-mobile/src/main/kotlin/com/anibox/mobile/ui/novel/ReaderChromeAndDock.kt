package com.anibox.mobile.ui.novel

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.TextFormat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.rememberAppStarted
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 1:1 复刻 `reader_status.dart:11-14`：顶部/底部极简阅读信息栏（章名、实时时间、电量、页码/进度）。
 */
@Composable
fun ReaderStatusFooterBar(
    chapterTitle: String,
    chapterNumber: Int,
    progressText: String,
    inkColor: Color,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isAppStarted = rememberAppStarted()
    var clockText by remember { mutableStateOf("") }
    var batteryPct by remember { mutableIntStateOf(-1) }

    LaunchedEffect(isAppStarted) {
        if (!isAppStarted) return@LaunchedEffect
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = fmt.format(Date())
            batteryPct = readBatteryPercent(context)
            delay(15_000L)
        }
    }

    val displayTitle = remember(chapterTitle, chapterNumber) {
        val trimmed = chapterTitle.trimStart()
        val hasPrefix = Regex("^第[零〇一二三四五六七八九十百千万两0-9]+[章话回节]").containsMatchIn(trimmed)
        if (hasPrefix || trimmed.isEmpty()) trimmed else "第${chapterNumber}话 · $trimmed"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = displayTitle,
            fontSize = 11.sp,
            color = inkColor.copy(alpha = 0.62f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = buildString {
                if (progressText.isNotBlank()) append(progressText).append("  ")
                append(clockText)
                if (batteryPct in 0..100) append("  ").append(batteryPct).append("%")
            },
            fontSize = 11.sp,
            color = inkColor.copy(alpha = 0.62f),
            maxLines = 1,
        )
    }
}

private fun readBatteryPercent(context: Context): Int {
    return runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) ((level * 100f) / scale).roundToInt() else -1
    }.getOrDefault(-1)
}

/**
 * 1:1 复刻 `pages.dart` 顶部悬浮玻璃条（返回 + 书名/章节名 + 书签状态）。
 */
@Composable
fun ReaderTopGlassBar(
    visible: Boolean,
    bookTitle: String,
    chapterTitle: String,
    glassBg: Color,
    borderColor: Color,
    inkColor: Color,
    mutedColor: Color,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ReaderChromeLayer(
        visible = visible,
        slideFractionY = -1f,
        scaleFrom = 0.97f,
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(8.dp, RoundedCornerShape(24.dp), ambientColor = Color.Black.copy(alpha = 0.12f))
                .clip(RoundedCornerShape(24.dp))
                .background(glassBg)
                .border(0.8.dp, borderColor, RoundedCornerShape(24.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            JellyTapSurface(onClick = onBack) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = inkColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = bookTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = chapterTitle,
                    fontSize = 11.sp,
                    color = mutedColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 1:1 复刻 `pages.dart:9720-9885` + `reader_tools.dart:145-238` 底部双层液态玻璃控制区：
 * - 可选「继续自动滚动」恢复胶囊；
 * - 上层：进度胶囊（上一章 + 本章进度滑块 + 拖动悬浮百分比气泡 + 下一章）；
 * - 下层：6 键液态玻璃主 Dock（目录 / 书签 / 外观 / 操作 / 查找 / 夜读）。
 */
@Composable
fun ReaderBottomLiquidDock(
    visible: Boolean,
    chapterLabel: String,
    progressFraction: Float,
    canPrevious: Boolean,
    canNext: Boolean,
    isDarkPaper: Boolean,
    autoScrollPaused: Boolean,
    isPaginated: Boolean,
    glassBg: Color,
    borderColor: Color,
    inkColor: Color,
    mutedColor: Color,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSeekCommit: (Float) -> Unit,
    onResumeAutoScroll: () -> Unit,
    onOpenCatalogue: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenOperations: () -> Unit,
    onOpenFind: () -> Unit,
    onToggleNight: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember(progressFraction) { mutableFloatStateOf(progressFraction.coerceIn(0f, 1f)) }
    val displayFraction = if (dragging) dragValue else progressFraction.coerceIn(0f, 1f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 拖动进度时的上方悬浮玻璃气泡（1:1 对齐 reader_tools.dart:118-159）
        AnimatedVisibility(
            visible = visible && dragging,
            enter = fadeIn(NovelMotion.contactSpec()),
            exit = fadeOut(NovelMotion.contactSpec()),
        ) {
            Box(
                modifier = Modifier
                    .padding(bottom = 10.dp)
                    .shadow(8.dp, RoundedCornerShape(24.dp), ambientColor = Color.Black.copy(alpha = 0.14f))
                    .clip(RoundedCornerShape(24.dp))
                    .background(glassBg)
                    .border(0.8.dp, borderColor, RoundedCornerShape(24.dp))
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text(
                    text = "$chapterLabel · ${(displayFraction * 100f).roundToInt()}%",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkColor,
                    maxLines = 1,
                )
            }
        }

        // 自动滚动暂停恢复胶囊（对齐 pages.dart:9725-9733）
        AnimatedVisibility(
            visible = visible && autoScrollPaused && !dragging,
            enter = fadeIn(NovelMotion.contactSpec()),
            exit = fadeOut(NovelMotion.contactSpec()),
        ) {
            JellyTapSurface(onClick = onResumeAutoScroll) {
                Row(
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(glassBg)
                        .border(0.8.dp, borderColor, RoundedCornerShape(24.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = inkColor, modifier = Modifier.size(16.dp))
                    Text(
                        text = if (isPaginated) "继续自动翻页" else "继续自动滚动",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkColor,
                    )
                }
            }
        }

        // 上层：进度条胶囊（slide 1.28, scaleFrom 0.90，对齐 pages.dart:9735-9742）
        ReaderChromeLayer(
            visible = visible,
            slideFractionY = 1.28f,
            scaleFrom = 0.90f,
            paintPadding = PaddingValues(bottom = 10.dp),
            modifier = Modifier.widthIn(max = 560.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(8.dp, RoundedCornerShape(24.dp), ambientColor = Color.Black.copy(alpha = 0.12f))
                    .clip(RoundedCornerShape(24.dp))
                    .background(glassBg)
                    .border(0.8.dp, borderColor, RoundedCornerShape(24.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JellyTapSurface(onClick = if (canPrevious) onPreviousChapter else null) {
                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "上一章",
                            tint = if (canPrevious) inkColor else mutedColor.copy(alpha = 0.35f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Slider(
                    value = displayFraction,
                    onValueChange = { v ->
                        dragging = true
                        dragValue = v
                    },
                    onValueChangeFinished = {
                        dragging = false
                        onSeekCommit(dragValue)
                    },
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = inkColor,
                        activeTrackColor = inkColor,
                        inactiveTrackColor = inkColor.copy(alpha = 0.22f),
                    ),
                    modifier = Modifier.weight(1f),
                )
                JellyTapSurface(onClick = if (canNext) onNextChapter else null) {
                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "下一章",
                            tint = if (canNext) inkColor else mutedColor.copy(alpha = 0.35f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        // 下层：6 键液态玻璃主 Dock（slide 1.0, scaleFrom 0.96，严格按 pages.dart:9830-9883 顺序）
        ReaderChromeLayer(
            visible = visible,
            slideFractionY = 1.0f,
            scaleFrom = 0.96f,
            modifier = Modifier.widthIn(max = 620.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(10.dp, RoundedCornerShape(32.dp), ambientColor = Color.Black.copy(alpha = 0.14f))
                    .clip(RoundedCornerShape(32.dp))
                    .background(glassBg)
                    .border(0.8.dp, borderColor, RoundedCornerShape(32.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ReaderDockAction(Icons.AutoMirrored.Rounded.FormatListBulleted, "目录", inkColor, onOpenCatalogue, Modifier.weight(1f))
                ReaderDockAction(Icons.Rounded.BookmarkBorder, "书签", inkColor, onOpenBookmarks, Modifier.weight(1f))
                ReaderDockAction(Icons.Rounded.TextFormat, "外观", inkColor, onOpenAppearance, Modifier.weight(1f))
                ReaderDockAction(Icons.Rounded.Tune, "操作", inkColor, onOpenOperations, Modifier.weight(1f))
                ReaderDockAction(Icons.Rounded.Search, "查找", inkColor, onOpenFind, Modifier.weight(1f))
                ReaderDockAction(
                    icon = if (isDarkPaper) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    label = if (isDarkPaper) "日间" else "夜读",
                    inkColor = inkColor,
                    onClick = onToggleNight,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ReaderDockAction(
    icon: ImageVector,
    label: String,
    inkColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    JellyTapSurface(onClick = onClick, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = inkColor,
                modifier = Modifier.size(19.dp),
            )
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = inkColor.copy(alpha = 0.86f),
                maxLines = 1,
            )
        }
    }
}
