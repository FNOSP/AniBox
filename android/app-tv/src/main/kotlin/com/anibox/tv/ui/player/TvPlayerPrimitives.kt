package com.anibox.tv.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.tv.ui.components.TvAnimatedIcon
import kotlinx.coroutines.delay

/** 对标客厅 3 米 10-Foot 观影尺度的 TV 播放器视觉度量与色彩常量。 */
internal object TvPlayerMetrics {
    val HorizontalPad = 52.dp
    val TopScrimHeight = 224.dp
    const val TopScrimAlpha = 0.68f
    val BottomScrimHeight = 440.dp
    const val BottomScrimAlpha = 0.76f

    val PillIconSize = 19.dp
    val PillPadH = 20.dp
    val PillPadV = 11.dp
    const val PillIdleAlpha = 0.22f

    val IconButtonSize = 48.dp
    val IconSize = 26.dp
    val IconSizeCompensated = 24.dp
    val BottomRowLabelHeight = 30.dp
    val DividerHeight = 22.dp
    const val DividerAlpha = 0.35f

    val ProgressRowGap = 10.dp
    val GlassPanelCorner = 24.dp
    val GlassPanelColor = Color(0xCC484E5C)
    val GlassPanelBorder = Color.White.copy(alpha = 0.28f)
    val GlassItemColor = Color.White.copy(alpha = 0.14f)
    val GlassItemSelectedColor = Color.White.copy(alpha = 0.28f)
    const val DialogWindowDimAlpha = 0.30f

    const val AutoHideMillis = 5_000L
    const val LongPressHoldMillis = 480L
}

/**
 * Prime 风格胶囊按钮外壳（对标 izuko-tv TvPillShell）：
 * - 常态：纯白 14% 玻璃底 + 白字图标；
 * - 聚焦：反色纯白实底 + 纯黑字图标；
 * - 激活关联面板且未聚焦：1.5dp 纯白细描边画在内容之上。
 */
@Composable
internal fun TvPlayerPillShell(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    activeBorder: Boolean = false,
    onFocusChanged: (Boolean) -> Unit = {},
    content: @Composable RowScope.(focused: Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    LaunchedEffect(focused) {
        onFocusChanged(focused)
    }

    val bg = if (focused) Color.White else Color.White.copy(alpha = TvPlayerMetrics.PillIdleAlpha)
    val fg = if (focused) Color.Black else Color.White

    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        color = bg,
        contentColor = fg,
        interactionSource = interactionSource,
    ) {
        Box {
            Row(
                modifier = Modifier.padding(
                    horizontal = TvPlayerMetrics.PillPadH,
                    vertical = TvPlayerMetrics.PillPadV,
                ),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompositionLocalProvider(LocalContentColor provides fg) {
                    content(focused)
                }
            }
            if (activeBorder && !focused) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .border(BorderStroke(1.5.dp, Color.White.copy(alpha = 0.85f)), CircleShape),
                )
            }
        }
    }
}

/**
 * 图标行聚焦标签固定槽位（对标 izuko-tv TvBottomRowLabeled）：
 * 下方常驻 26dp 槽位，聚焦时完整浮现功能名（支持首尾左右对齐防越界裁切），零布局跳动、绝不削汉字底边。
 */
@Composable
internal fun TvPlayerLabeledSlot(
    label: String?,
    modifier: Modifier = Modifier,
    labelAlignment: Alignment = Alignment.TopCenter,
    content: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val horizontalAlign = when (labelAlignment) {
        Alignment.TopStart -> Alignment.Start
        Alignment.TopEnd -> Alignment.End
        else -> Alignment.CenterHorizontally
    }
    Column(
        modifier = modifier.onFocusChanged { focused = it.hasFocus },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        content()
        Box(
            modifier = Modifier
                .height(TvPlayerMetrics.BottomRowLabelHeight)
                .width(if (label != null) TvPlayerMetrics.IconButtonSize else 0.dp),
            contentAlignment = labelAlignment,
        ) {
            if (focused && !label.isNullOrBlank()) {
                Text(
                    text = label,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .wrapContentWidth(align = horizontalAlign, unbounded = true),
                    color = Color.White,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * 图标行 38dp 纯白极简圆钮（聚焦反色白底黑图标 + 下方浮现完整功能名）。
 */
@Composable
internal fun TvPlayerIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = TvPlayerMetrics.IconSize,
    activeDot: Boolean = false,
    labelAlignment: Alignment = Alignment.TopCenter,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    TvPlayerLabeledSlot(
        label = label,
        labelAlignment = labelAlignment,
        modifier = modifier,
    ) {
        Surface(
            onClick = onClick,
            modifier = Modifier.size(TvPlayerMetrics.IconButtonSize),
            shape = CircleShape,
            color = if (focused) Color.White else Color.Transparent,
            contentColor = if (focused) Color.Black else Color.White,
            interactionSource = interactionSource,
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                TvAnimatedIcon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = if (focused) Color.Black else Color.White,
                    triggerKey = focused,
                    modifier = Modifier.size(iconSize),
                )
                if (activeDot && !focused) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 5.dp)
                            .size(5.dp)
                            .background(Color.White, CircleShape),
                    )
                }
            }
        }
    }
}

/**
 * 图标行自描述文字按钮（字幕 / 音轨 / 倍速 / 画面比例）：
 * 与圆钮同高 38dp、同样带底部 18dp 占位槽位保证行内中线绝对对齐，聚焦白底黑字。
 */
@Composable
internal fun TvPlayerTextOptionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    TvPlayerLabeledSlot(label = null, modifier = modifier) {
        Surface(
            onClick = onClick,
            modifier = Modifier.height(TvPlayerMetrics.IconButtonSize),
            shape = CircleShape,
            color = when {
                focused -> Color.White
                highlighted -> Color.White.copy(alpha = 0.14f)
                else -> Color.Transparent
            },
            contentColor = if (focused) Color.Black else Color.White,
            interactionSource = interactionSource,
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    color = if (focused) Color.Black else Color.White,
                    fontSize = 17.sp,
                    fontWeight = if (focused || highlighted) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 图标行分组细竖线（1dp × 16dp，白 35%，与按钮列同构对齐）。
 */
@Composable
internal fun TvPlayerRowDivider(modifier: Modifier = Modifier) {
    TvPlayerLabeledSlot(label = null, modifier = modifier.padding(horizontal = 6.dp)) {
        Box(
            modifier = Modifier
                .height(TvPlayerMetrics.IconButtonSize)
                .width(1.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(TvPlayerMetrics.DividerHeight)
                    .background(Color.White.copy(alpha = TvPlayerMetrics.DividerAlpha)),
            )
        }
    }
}

/**
 * 画面中央瞬时渐隐反馈（暂停双竖杠 / 圆弧快进退图标，对标 izuko-tv TvCenterFlash）：
 * 先画偏移黑投影再画纯白本体，无底框，亮暗画面均清晰通透。
 */
@Composable
internal fun TvPlayerCenterFlash(
    kind: TvCenterFlashKind?,
    tick: Int,
    seekStepSec: Int,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (kind == null) return
    key(tick) {
        val alpha = remember { Animatable(1f) }
        LaunchedEffect(Unit) {
            alpha.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 500, delayMillis = 120),
            )
            onFinished()
        }
        Box(modifier = modifier.graphicsLayer { this.alpha = alpha.value }) {
            CenterFlashGlyph(
                kind = kind,
                seekStepSec = seekStepSec,
                color = Color.Black.copy(alpha = 0.55f),
                modifier = Modifier.offset(x = 1.dp, y = 1.5.dp),
            )
            CenterFlashGlyph(
                kind = kind,
                seekStepSec = seekStepSec,
                color = Color.White,
                modifier = Modifier,
            )
        }
    }
}

@Composable
private fun CenterFlashGlyph(
    kind: TvCenterFlashKind,
    seekStepSec: Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    when (kind) {
        TvCenterFlashKind.PAUSE -> {
            // 客厅大屏双竖杠暂停反馈
            Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                repeat(2) {
                    Box(
                        modifier = Modifier
                            .size(width = 6.dp, height = 36.dp)
                            .background(color, CircleShape),
                    )
                }
            }
        }
        TvCenterFlashKind.SEEK_FORWARD -> {
            val icon = if (seekStepSec <= 7) Icons.Rounded.Forward5 else Icons.Rounded.Forward10
            TvAnimatedIcon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = modifier.size(52.dp),
            )
        }
        TvCenterFlashKind.SEEK_BACKWARD -> {
            val icon = if (seekStepSec <= 7) Icons.Rounded.Replay5 else Icons.Rounded.Replay10
            TvAnimatedIcon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = modifier.size(52.dp),
            )
        }
    }
}

/**
 * 长按确认键 2.0x 倍速快播顶部常显药丸（对标 izuko-tv TvFastForwardIndicator）。
 */
@Composable
internal fun TvFastForwardPill(
    speedText: String,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    Row(
        modifier = modifier
            .background(Color(0x885A6170), CircleShape)
            .border(0.8.dp, Color.White.copy(alpha = 0.32f), CircleShape)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvAnimatedIcon(
            imageVector = Icons.Rounded.FastForward,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(26.dp),
        )
        Text(
            text = speedText,
            color = Color.White,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * 轻透玻璃居中面板弹窗（对标 izuko-tv AniCenteredPanelDialog + AniGlass）：
 * - 圆角 24dp、中性深灰 88% + 0.5dp 白色细描边；
 * - 窗外仅轻压暗 35%，保留底层视频穿透感；
 * - 弹窗打开时遥控器播放/暂停媒体键依然可穿透控制播放。
 */
@Composable
internal fun TvPlayerGlassDialog(
    title: String,
    subtitle: String = "",
    widthFraction: Float = 0.54f,
    maxWidth: Dp = 540.dp,
    entryFocusRequester: FocusRequester? = null,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        var panelHasFocus by remember { mutableStateOf(false) }

        // 在独立 Dialog 窗口内异步等待首帧附着后再稳健聚焦，杜绝外层提前 requestFocus 静默失败
        LaunchedEffect(title, entryFocusRequester) {
            val target = entryFocusRequester ?: return@LaunchedEffect
            for (attempt in 0 until 8) {
                delay(if (attempt == 0) 32L else 55L)
                if (panelHasFocus) break
                runCatching { target.requestFocus() }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = TvPlayerMetrics.DialogWindowDimAlpha))
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown &&
                        (ev.key == Key.MediaPlayPause || ev.key == Key.MediaPlay || ev.key == Key.MediaPause)
                    ) {
                        onTogglePlayPause()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(widthFraction)
                    .widthIn(min = 420.dp, max = maxWidth)
                    .heightIn(max = 580.dp)
                    .onFocusChanged { panelHasFocus = it.hasFocus }
                    .focusGroup(),
                shape = RoundedCornerShape(TvPlayerMetrics.GlassPanelCorner),
                color = TvPlayerMetrics.GlassPanelColor,
                contentColor = Color.White,
                border = BorderStroke(0.5.dp, TvPlayerMetrics.GlassPanelBorder),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 26.dp, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = title,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                color = Color.White.copy(alpha = 0.68f),
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    content()
                }
            }
        }
    }
}

/**
 * 轻透玻璃弹窗内的单行选项（纯黑白高对比度，聚焦白底黑字，当前选中项带勾号）。
 */
@Composable
internal fun TvGlassOptionRow(
    title: String,
    subtitle: String = "",
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    val bg = when {
        focused -> Color.White
        selected -> TvPlayerMetrics.GlassItemSelectedColor
        else -> TvPlayerMetrics.GlassItemColor
    }
    val primaryFg = if (focused) Color.Black else Color.White
    val secondaryFg = if (focused) Color.Black.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.68f)

    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = bg,
        contentColor = primaryFg,
        interactionSource = interactionSource,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    color = primaryFg,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = secondaryFg,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        maxLines = 2,
                    )
                }
            }
            if (selected) {
                TvAnimatedIcon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "已选中",
                    tint = primaryFg,
                    modifier = Modifier
                        .padding(start = 12.dp)
                        .size(22.dp),
                )
            }
        }
    }
}

/**
 * 轻透玻璃弹窗内的横向选择格（居中单行无省略截断，选中态白细描边+提亮，聚焦纯白底黑字）。
 */
@Composable
internal fun TvGlassChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    val bg = when {
        focused -> Color.White
        selected -> TvPlayerMetrics.GlassItemSelectedColor
        else -> TvPlayerMetrics.GlassItemColor
    }
    val fg = if (focused) Color.Black else Color.White
    val borderStroke = when {
        focused -> null
        selected -> BorderStroke(1.dp, Color.White.copy(alpha = 0.52f))
        else -> null
    }

    Surface(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minWidth = 86.dp),
        shape = RoundedCornerShape(14.dp),
        color = bg,
        contentColor = fg,
        border = borderStroke,
        interactionSource = interactionSource,
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = 16.sp,
                fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * 轻透玻璃弹窗内的分组小标题。
 */
@Composable
internal fun TvGlassSectionTitle(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.68f),
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
    )
}
