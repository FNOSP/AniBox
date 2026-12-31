package com.anibox.tv.ui.duanju

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay

/**
 * TV 端短剧内嵌大屏搜索弹窗（浅灰半透玻璃 + 遥控器完整 A-Z / 0-9 键盘 + 外接/语音输入兼容）。
 */
@Composable
internal fun TvDuanjuSearchDialog(
    initialQuery: String,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    val palette = TvThemeTokens.palette
    val focusManager = LocalFocusManager.current
    var text by remember(initialQuery) { mutableStateOf(initialQuery) }
    val searchBtnFocus = remember { FocusRequester() }
    val firstKeyFocus = remember { FocusRequester() }

    val keyRows = remember {
        ("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789").map { it.toString() }.chunked(9)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        var dialogHasFocus by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            for (attempt in 0 until 8) {
                delay(if (attempt == 0) 36L else 55L)
                if (dialogHasFocus) break
                runCatching { firstKeyFocus.requestFocus() }
            }
        }

        Column(
            modifier = Modifier
                .width(740.dp)
                .tvFrostedGlass(shape = RoundedCornerShape(TvMetrics.RadiusXl), level = TvGlassLevel.PANEL)
                .onFocusChanged { dialogHasFocus = it.hasFocus }
                .focusGroup()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "搜索短剧",
                    color = palette.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )
                TvActionPill(
                    onClick = onDismiss,
                    horizontalPadding = 16.dp,
                    verticalPadding = 8.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Close, "关闭", tint = fg, modifier = Modifier.size(18.dp))
                    Text("关闭", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }

            val inputInteraction = remember { MutableInteractionSource() }
            val inputFocused by inputInteraction.collectIsFocusedAsState()
            val inputShape = RoundedCornerShape(TvMetrics.RadiusMd)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .clip(inputShape)
                        .background(if (inputFocused) palette.surface2 else palette.surface1)
                        .border(
                            width = if (inputFocused) 1.5.dp else 1.dp,
                            color = if (inputFocused) palette.focusRing else palette.glassBorder,
                            shape = inputShape,
                        )
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TvAnimatedIcon(Icons.Rounded.Search, null, tint = palette.accent, modifier = Modifier.size(20.dp))
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) {
                            Text("输入剧名、主角名或关键词", color = palette.textMuted, fontSize = 17.sp, maxLines = 1)
                        }
                        BasicTextField(
                            value = text,
                            onValueChange = { text = it },
                            singleLine = true,
                            interactionSource = inputInteraction,
                            textStyle = TextStyle(
                                color = palette.textPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            cursorBrush = SolidColor(palette.accent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (ev.key) {
                                        Key.Enter, Key.NumPadEnter -> {
                                            onSubmit(text.trim())
                                            true
                                        }
                                        Key.DirectionRight -> {
                                            runCatching { searchBtnFocus.requestFocus() }
                                            true
                                        }
                                        Key.DirectionDown -> {
                                            focusManager.moveFocus(FocusDirection.Down)
                                            true
                                        }
                                        Key.DirectionUp -> {
                                            focusManager.moveFocus(FocusDirection.Up)
                                            true
                                        }
                                        else -> false
                                    }
                                },
                        )
                    }
                }

                TvActionPill(
                    onClick = { onSubmit(text.trim()) },
                    primary = true,
                    horizontalPadding = 22.dp,
                    verticalPadding = 12.dp,
                    modifier = Modifier.focusRequester(searchBtnFocus),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Search, null, tint = fg, modifier = Modifier.size(19.dp))
                    Text("搜索", color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionPill(
                    onClick = { if (text.isNotEmpty()) text = text.dropLast(1) },
                    horizontalPadding = 18.dp,
                    verticalPadding = 9.dp,
                    modifier = Modifier.focusRequester(firstKeyFocus),
                ) { _, fg ->
                    TvAnimatedIcon(Icons.AutoMirrored.Rounded.Backspace, "退格", tint = fg, modifier = Modifier.size(18.dp))
                    Text("退格", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
                TvActionPill(
                    onClick = { text = "" },
                    horizontalPadding = 18.dp,
                    verticalPadding = 9.dp,
                ) { _, fg ->
                    TvAnimatedIcon(Icons.Rounded.Clear, "清空", tint = fg, modifier = Modifier.size(18.dp))
                    Text("清空", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                keyRows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { ch ->
                            TvFocusCard(
                                onClick = { text += ch },
                                shape = RoundedCornerShape(10.dp),
                                focusedScale = 1.07f,
                                unfocusedBg = palette.surface1,
                                focusedBg = palette.primaryActionBg,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                            ) { focused ->
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = ch,
                                        color = if (focused) palette.primaryActionOn else palette.textPrimary,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
