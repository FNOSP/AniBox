package com.anibox.tv.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.TvThemeTokens
import com.anibox.tv.ui.theme.rememberReducedMotion

/**
 * 统一响应遥控器确认键（DPAD_CENTER / ENTER / NUMPAD_ENTER / SPACE）与触控点击。
 */
fun Modifier.tvClickable(
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier = this
    .onKeyEvent { event ->
        if (!enabled) return@onKeyEvent false
        if (event.type == KeyEventType.KeyUp &&
            (event.key == Key.DirectionCenter ||
                event.key == Key.Enter ||
                event.key == Key.NumPadEnter ||
                event.key == Key.Spacebar)
        ) {
            onClick()
            true
        } else {
            false
        }
    }
    .clickable(enabled = enabled, onClick = onClick)

/**
 * Apple TV (tvOS) 焦点卡片原语：
 * - 聚焦时以轻微回弹 Spring 放大并抬升 Z-index，呈现高对比度纯白细光环 + 柔和深度投影；
 * - 顶部微弱漫反射高光模拟玻璃与电影海报质感。
 */
@Composable
fun TvFocusCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(TvMetrics.RadiusMd),
    focusedScale: Float = 1.055f,
    unfocusedBg: Color = TvThemeTokens.palette.surface1,
    focusedBg: Color = TvThemeTokens.palette.surface2,
    onFocusChange: (Boolean) -> Unit = {},
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (focused) focusedScale else 1f,
        animationSpec = TvMotion.focusScaleSpec(reduced),
        label = "tv_card_scale",
    )
    val elevation by animateDpAsState(
        targetValue = if (focused) 20.dp else 0.dp,
        label = "tv_card_elev",
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused) palette.focusRing else palette.glassBorder,
        animationSpec = TvMotion.colorSpec(reduced),
        label = "tv_card_border",
    )
    val bgColor by animateColorAsState(
        targetValue = if (focused) focusedBg else unfocusedBg,
        animationSpec = TvMotion.colorSpec(reduced),
        label = "tv_card_bg",
    )

    Box(
        modifier = modifier
            .zIndex(if (focused) 8f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = elevation,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.85f),
                spotColor = Color.Black.copy(alpha = 0.85f),
            )
            .clip(shape)
            .background(bgColor)
            .border(
                width = if (focused) 2.2.dp else 1.dp,
                color = borderColor,
                shape = shape,
            )
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                }
            }
            .focusable()
            .tvClickable(onClick = onClick),
    ) {
        content(focused)
        if (focused) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.14f),
                            0.28f to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                    ),
            )
        }
    }
}

/**
 * Apple TV 胶囊主/次按钮（primary 为纯白影院胶囊，次级为半透明毛玻璃胶囊）。
 */
@Composable
fun TvActionPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
    horizontalPadding: Dp = 20.dp,
    verticalPadding: Dp = 11.dp,
    onFocusChange: (Boolean) -> Unit = {},
    content: @Composable RowScope.(focused: Boolean, contentColor: Color) -> Unit,
) {
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (focused) 1.05f else 1f,
        animationSpec = TvMotion.focusScaleSpec(reduced),
        label = "tv_pill_scale",
    )
    val bg by animateColorAsState(
        targetValue = when {
            focused -> palette.primaryActionBg
            primary -> palette.primaryActionBg.copy(alpha = 0.90f)
            selected -> palette.glassFillFocused
            else -> palette.glassFill
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "tv_pill_bg",
    )
    val fg by animateColorAsState(
        targetValue = when {
            focused || primary -> palette.primaryActionOn
            selected -> palette.textPrimary
            else -> palette.textSecondary
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "tv_pill_fg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            focused -> palette.focusRing
            selected -> Color.White.copy(alpha = 0.42f)
            else -> palette.glassBorder
        },
        animationSpec = TvMotion.colorSpec(reduced),
        label = "tv_pill_border",
    )
    val shape = RoundedCornerShape(TvMetrics.RadiusPill)

    Row(
        modifier = modifier
            .zIndex(if (focused) 6f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.45f
            }
            .shadow(
                elevation = if (focused) 14.dp else 0.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.7f),
                spotColor = Color.Black.copy(alpha = 0.7f),
            )
            .clip(shape)
            .background(bg)
            .border(width = if (focused) 1.8.dp else 1.dp, color = borderColor, shape = shape)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                }
            }
            .focusable(enabled = enabled)
            .tvClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        content(focused, fg)
    }
}

/**
 * 基于 Compose Foundation 1.7+ `LocalBringIntoViewSpec` + `focusRestorer()` 的 TV 横向海报行：
 * - 替代已废弃的 `TvLazyRow`；
 * - 遥控器左右移动时平滑将焦点卡片对齐到距左侧约 8% 的舒适视区，不贴边截断。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun TvPivotRow(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(horizontal = TvMetrics.OverscanHorizontal, vertical = 14.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(18.dp),
    pivotFraction: Float = 0.08f,
    content: LazyListScope.() -> Unit,
) {
    val pivotSpec = remember(pivotFraction) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float,
            ): Float {
                val leadingEdge = containerSize * pivotFraction
                val target = if (size < containerSize) leadingEdge else 0f
                val delta = offset - target
                return if (kotlin.math.abs(delta) < 1f) 0f else delta
            }
        }
    }

    CompositionLocalProvider(LocalBringIntoViewSpec provides pivotSpec) {
        LazyRow(
            state = state,
            modifier = modifier.focusRestorer(),
            contentPadding = contentPadding,
            horizontalArrangement = horizontalArrangement,
            content = content,
        )
    }
}
