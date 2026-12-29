package com.anibox.tv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Indication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import com.anibox.tv.ui.theme.rememberReducedMotion

/**
 * 全局低配电视盒子轻量视觉开关（2GB 盒子自动开启）：
 * 开启后自动禁用外光晕与额外叠加高光层，保留高对比纯白描边焦点，确保 60fps 流畅滚动不掉帧。
 */
val LocalTvLitePerformance = compositionLocalOf { false }

/**
 * 统一响应遥控器确认键（DPAD_CENTER / ENTER / NUMPAD_ENTER / SPACE）与触控点击。
 */
fun Modifier.tvClickable(
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    indication: Indication? = null,
    useExplicitIndication: Boolean = false,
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
    .then(
        if (interactionSource != null && useExplicitIndication) {
            Modifier.clickable(
                interactionSource = interactionSource,
                indication = indication,
                enabled = enabled,
                onClick = onClick,
            )
        } else {
            Modifier.clickable(enabled = enabled, onClick = onClick)
        },
    )

/**
 * Apple TV (tvOS) 焦点卡片原语（底层正式接入 Google 官方 `androidx.tv:tv-material:1.1.0` Surface）：
 * - 聚焦时原生处理 D-Pad 确认、长按、微放大、高对比度纯白细光环与柔和外光晕（低配模式自动降载免发光）；
 * - 聚焦卡片自动抬升 Z-index，避免放大边缘被相邻海报裁切。
 */
@Composable
fun TvFocusCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(TvMetrics.RadiusMd),
    focusedScale: Float = 1.055f,
    unfocusedBg: Color = TvThemeTokens.palette.surface1,
    focusedBg: Color = TvThemeTokens.palette.surface2,
    onLongClick: (() -> Unit)? = null,
    onFocusChange: (Boolean) -> Unit = {},
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    val lite = LocalTvLitePerformance.current
    var focused by remember { mutableStateOf(false) }

    val effectiveScale = if (reduced || lite) 1.02f else focusedScale
    val focusedGlow = if (lite) {
        Glow.None
    } else {
        Glow(elevationColor = palette.focusHalo, elevation = 14.dp)
    }

    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier
            .zIndex(if (focused) 8f else 0f)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                }
            },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = unfocusedBg,
            focusedContainerColor = focusedBg,
            pressedContainerColor = focusedBg,
            contentColor = palette.textPrimary,
            focusedContentColor = palette.textPrimary,
        ),
        scale = ClickableSurfaceDefaults.scale(
            focusedScale = effectiveScale,
            pressedScale = 1.01f,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, palette.glassBorder), shape = shape),
            focusedBorder = Border(border = BorderStroke(2.2.dp, palette.focusRing), shape = shape),
            pressedBorder = Border(border = BorderStroke(2.dp, palette.focusRing), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(
            glow = Glow.None,
            focusedGlow = focusedGlow,
            pressedGlow = Glow.None,
        ),
    ) {
        Box {
            content(focused)
            if (focused && !lite) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.White.copy(alpha = 0.12f),
                                0.28f to Color.Transparent,
                                1f to Color.Transparent,
                            ),
                        ),
                )
            }
        }
    }
}

/**
 * Apple TV 胶囊主/次按钮（底层采用官方 `androidx.tv:tv-material:1.1.0` Surface，支持遥控确认/长按与焦点外光晕）。
 */
@Composable
fun TvActionPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
    horizontalPadding: Dp = 24.dp,
    verticalPadding: Dp = 13.dp,
    onFocusChange: (Boolean) -> Unit = {},
    content: @Composable RowScope.(focused: Boolean, contentColor: Color) -> Unit,
) {
    val palette = TvThemeTokens.palette
    val reduced = rememberReducedMotion()
    val lite = LocalTvLitePerformance.current
    var focused by remember { mutableStateOf(false) }

    val shape = RoundedCornerShape(TvMetrics.RadiusPill)
    val baseBg = when {
        primary -> palette.primaryActionBg.copy(alpha = 0.90f)
        selected -> palette.glassFillFocused
        else -> palette.glassFill
    }
    val baseFg = when {
        primary -> palette.primaryActionOn
        selected -> palette.textPrimary
        else -> palette.textSecondary
    }
    val fgNow = if (focused) palette.primaryActionOn else baseFg
    val baseBorderColor = if (selected) Color.White.copy(alpha = 0.42f) else palette.glassBorder
    val pillGlow = if (lite) Glow.None else Glow(elevationColor = palette.focusHalo, elevation = 10.dp)

    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .zIndex(if (focused) 6f else 0f)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                }
            },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = baseBg,
            focusedContainerColor = palette.primaryActionBg,
            pressedContainerColor = palette.primaryActionBg,
            disabledContainerColor = baseBg.copy(alpha = 0.45f),
            contentColor = baseFg,
            focusedContentColor = palette.primaryActionOn,
            pressedContentColor = palette.primaryActionOn,
            disabledContentColor = baseFg.copy(alpha = 0.45f),
        ),
        scale = ClickableSurfaceDefaults.scale(
            focusedScale = if (reduced || lite) 1.02f else 1.05f,
            pressedScale = 1.01f,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, baseBorderColor), shape = shape),
            focusedBorder = Border(border = BorderStroke(1.8.dp, palette.focusRing), shape = shape),
            pressedBorder = Border(border = BorderStroke(1.8.dp, palette.focusRing), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(
            glow = Glow.None,
            focusedGlow = pillGlow,
            pressedGlow = Glow.None,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = verticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            content(focused, fgNow)
        }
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
