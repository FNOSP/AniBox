package com.anibox.tv.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.LocalTvLitePerformance
import com.anibox.tv.ui.components.TvPivotRow
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.rememberReducedMotion
import kotlin.math.roundToInt

/**
 * 桌面端放映厅同款首屏底部「继续观看控制台」（1:1 复刻 `54-spotlight-home.css:1615-1822` + `ContinueCard.tsx`）：
 * - 顶部多段光滑暗透台座渐变（`rgba(10,10,14, 0 → 0.12 → 0.32 → 0.56 → 0.72)`）；
 * - 区块标题「继续观看」+ 半透明数字计数胶囊；
 * - 一屏精确铺排 5 张纯净 16:9 剧照卡（圆角 12dp、细白内描边、右上角 `S1E12` 胶囊、无进度条遮挡画面）；
 * - 图外无底透明双行文字：片名（白字粗体）+ 左集数集名 / 右剩余分钟。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TvSpotlightContinueConsole(
    items: List<FnMediaItem>,
    repository: FnMediaRepository,
    session: FnSession,
    interactive: Boolean,
    rowFocusRequester: FocusRequester,
    firstCardFocusRequester: FocusRequester,
    initialFocusIndex: Int = 0,
    onRememberFocusIndex: (Int) -> Unit = {},
    onResume: (FnMediaItem) -> Unit,
    onMoveUpToHero: () -> Boolean,
    onMoveDownToBelow: () -> Boolean,
    onFocusWithinRow: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val reduced = rememberReducedMotion()
    val lite = LocalTvLitePerformance.current
    val horizontalPad = TvMetrics.OverscanHorizontal
    val cardGap = 16.dp
    val clampedInitial = initialFocusIndex.coerceIn(0, items.lastIndex)
    val rowListState = rememberLazyListState(initialFirstVisibleItemIndex = clampedInitial)
    var lastFocusedIndex by remember(items.size) { mutableIntStateOf(clampedInitial) }
    val safeTargetIdx = remember(lastFocusedIndex, items.size, rowListState.firstVisibleItemIndex) {
        val visible = rowListState.layoutInfo.visibleItemsInfo
        val clamped = lastFocusedIndex.coerceIn(0, items.lastIndex)
        if (visible.isEmpty() || visible.any { it.index == clamped }) {
            clamped
        } else {
            rowListState.firstVisibleItemIndex.coerceIn(0, items.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0.00f to Color(0x001C1F26),
                    0.12f to Color(0x1F1C1F26),
                    0.30f to Color(0x521C1F26),
                    0.58f to Color(0x8F1C1F26),
                    1.00f to Color(0xC21C1F26),
                ),
            )
            .padding(top = 14.dp, bottom = 14.dp)
            .onFocusChanged { onFocusWithinRow(it.hasFocus) }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> onMoveUpToHero()
                    Key.DirectionDown -> onMoveDownToBelow()
                    else -> false
                }
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 区块标题 + 计数胶囊（客厅大屏 20sp 标题）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "继续观看",
                color = Color.White.copy(alpha = 0.94f),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                style = TextStyle(
                    shadow = Shadow(
                        color = Color.Black.copy(alpha = 0.5f),
                        offset = Offset(0f, 2f),
                        blurRadius = 10f,
                    ),
                ),
            )
            Text(
                text = items.size.toString(),
                color = Color.White.copy(alpha = 0.70f),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(TvMetrics.RadiusPill))
                    .background(Color.White.copy(alpha = 0.12f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(TvMetrics.RadiusPill))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }

        // 一屏精准 4 张客厅大卡横向铺排（单卡宽 ~204dp，客厅 3 米清晰可读）
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val usableWidth = (maxWidth - horizontalPad * 2).coerceAtLeast(320.dp)
            val cardWidth = ((usableWidth - cardGap * 3) / 4f).coerceIn(176.dp, 280.dp)

            TvPivotRow(
                state = rowListState,
                modifier = Modifier
                    .focusRestorer(fallback = firstCardFocusRequester)
                    .focusGroup(),
                contentPadding = PaddingValues(horizontal = horizontalPad, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(cardGap),
                pivotFraction = 0.04f,
            ) {
                itemsIndexed(items, key = { _, it -> "sphot_cont_${it.guid}" }) { index, item ->
                    val attachRowReq = index == safeTargetIdx
                    val attachFirstReq = index == 0
                    TvSpotlightContinueCard(
                        item = item,
                        cardWidth = cardWidth,
                        repository = repository,
                        session = session,
                        interactive = interactive,
                        isFirst = index == 0,
                        isLast = index == items.lastIndex,
                        reduced = reduced,
                        lite = lite,
                        onClick = { onResume(item) },
                        onCardFocused = {
                            lastFocusedIndex = index
                            onRememberFocusIndex(index)
                        },
                        rowFocusRequester = if (attachRowReq) rowFocusRequester else null,
                        cardFocusRequester = if (attachFirstReq) firstCardFocusRequester else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvSpotlightContinueCard(
    item: FnMediaItem,
    cardWidth: androidx.compose.ui.unit.Dp,
    repository: FnMediaRepository,
    session: FnSession,
    interactive: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    reduced: Boolean,
    lite: Boolean,
    onClick: () -> Unit,
    onCardFocused: () -> Unit = {},
    rowFocusRequester: FocusRequester? = null,
    cardFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val posterShape = RoundedCornerShape(12.dp)
    val badgeShape = RoundedCornerShape(6.dp)
    val textShadow = Shadow(
        color = Color.Black.copy(alpha = 0.45f),
        offset = Offset(0f, 1f),
        blurRadius = 6f,
    )

    val isEpisode = item.type.equals("Episode", ignoreCase = true) ||
        (item.type.equals("TV", ignoreCase = true) && item.episodeNumber > 0) ||
        item.episodeNumber > 0
    val epBadge = if (isEpisode && item.episodeNumber > 0) {
        val sn = if (item.seasonNumber > 0) item.seasonNumber else 1
        "S${sn}E${item.episodeNumber}"
    } else {
        ""
    }
    val epLabel = if (isEpisode && item.episodeNumber > 0) "第 ${item.episodeNumber} 集" else ""
    val cleanEpTitle = item.episodeTitle
        .replace(Regex("[♪♫♬♩🎵🎶]"), "")
        .trim()
        .takeIf { it.isNotEmpty() && it != item.title && it != epLabel }
        .orEmpty()
    val epCombined = listOf(epLabel, cleanEpTitle).filter { it.isNotEmpty() }.joinToString(" ")
        .ifBlank { if (item.type.equals("Movie", ignoreCase = true)) "电影" else "" }
    val remainLabel = when {
        item.watched || (item.durationSec > 0.0 && item.watchedSec >= item.durationSec) -> "已看完"
        item.durationSec > 0.0 && item.watchedSec > 0.0 -> {
            val min = ((item.durationSec - item.watchedSec) / 60.0).roundToInt().coerceAtLeast(1)
            "剩余 $min 分钟"
        }
        item.durationSec == 0.0 && item.watchedSec > 0.0 -> {
            val min = (item.watchedSec / 60.0).roundToInt().coerceAtLeast(1)
            "已看 $min 分钟"
        }
        else -> ""
    }

    Column(
        modifier = modifier
            .width(cardWidth)
            .zIndex(if (focused) 8f else 0f),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        // 纯净 16:9 剧照封面（无底部进度条，仅右上 SxEx 胶囊 + 细白内描边）
        Surface(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .then(if (rowFocusRequester != null) Modifier.focusRequester(rowFocusRequester) else Modifier)
                .then(if (cardFocusRequester != null) Modifier.focusRequester(cardFocusRequester) else Modifier)
                .focusProperties {
                    canFocus = interactive
                    if (isFirst) left = FocusRequester.Cancel
                    if (isLast) right = FocusRequester.Cancel
                }
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onCardFocused()
                },
            shape = ClickableSurfaceDefaults.shape(shape = posterShape),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = Color(0x33DCE3EE),
                focusedContainerColor = Color(0x45E6ECF5),
                pressedContainerColor = Color(0x45E6ECF5),
            ),
            scale = ClickableSurfaceDefaults.scale(
                focusedScale = if (reduced || lite) 1.02f else 1.055f,
                pressedScale = 1.01f,
            ),
            border = ClickableSurfaceDefaults.border(
                border = Border(border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)), shape = posterShape),
                focusedBorder = Border(border = BorderStroke(2.2.dp, Color.White), shape = posterShape),
                pressedBorder = Border(border = BorderStroke(2.dp, Color.White), shape = posterShape),
            ),
            glow = ClickableSurfaceDefaults.glow(
                glow = Glow.None,
                focusedGlow = if (lite) Glow.None else Glow(Color.White.copy(alpha = 0.24f), 12.dp),
                pressedGlow = Glow.None,
            ),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                TvPosterImage(
                    repository = repository,
                    session = session,
                    path = item.backdropPath ?: item.posterPath,
                    width = 520,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (epBadge.isNotEmpty()) {
                    Text(
                        text = epBadge,
                        color = Color.White.copy(alpha = 0.96f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 8.dp)
                            .clip(badgeShape)
                            .background(Color(0x885D6574))
                            .border(0.8.dp, Color.White.copy(alpha = 0.36f), badgeShape)
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
            }
        }

        // 图外无底透明双行大字
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = item.title,
                color = Color.White.copy(alpha = if (focused) 1f else 0.95f),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 20.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(shadow = textShadow),
            )
            if (epCombined.isNotEmpty() || remainLabel.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = epCombined,
                        color = Color(0xC2EBF0F8),
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(shadow = textShadow),
                        modifier = Modifier.weight(1f),
                    )
                    if (remainLabel.isNotEmpty()) {
                        Text(
                            text = remainLabel,
                            color = Color(0x9AEBF0F8),
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            maxLines = 1,
                            style = TextStyle(shadow = textShadow),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        }
    }
}
