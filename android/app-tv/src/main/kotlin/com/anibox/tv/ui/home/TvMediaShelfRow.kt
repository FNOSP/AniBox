package com.anibox.tv.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.FnLibrary
import com.anibox.core.model.FnMediaItem
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvAnimatedIcon
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvGlassLevel
import com.anibox.tv.ui.components.TvPivotRow
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.components.tvFrostedGlass
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import java.util.Locale

/**
 * 2:3 电影海报墙横排（Apple TV 焦点浮起 + 白色微光外环 + 精简角标）。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvMediaShelfRow(
    library: FnLibrary,
    items: List<FnMediaItem>,
    repository: FnMediaRepository,
    session: FnSession,
    onOpenItem: (FnMediaItem) -> Unit,
    onOpenLibrary: (FnLibrary) -> Unit,
    rowFocusRequester: FocusRequester? = null,
    initialFocusIndex: Int = 0,
    onRememberFocusIndex: (Int) -> Unit = {},
    onRowFocusChanged: (Boolean) -> Unit = {},
    onMoveUp: () -> Boolean = { false },
    onMoveDown: () -> Boolean = { false },
    isLastShelf: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val palette = TvThemeTokens.palette
    val localRowFocus = remember { FocusRequester() }
    val effectiveRowFocus = rowFocusRequester ?: localRowFocus
    val firstPosterFocus = remember { FocusRequester() }
    val hasViewAllTile = library.itemCount > items.size
    val totalTiles = items.size + if (hasViewAllTile) 1 else 0
    val clampedInitial = initialFocusIndex.coerceIn(0, (totalTiles - 1).coerceAtLeast(0))
    val rowListState = rememberLazyListState(initialFirstVisibleItemIndex = clampedInitial)
    var lastFocusedIndex by remember(library.guid, totalTiles) {
        mutableIntStateOf(clampedInitial)
    }
    val safeTargetIdx = remember(lastFocusedIndex, totalTiles, rowListState.firstVisibleItemIndex) {
        val visible = rowListState.layoutInfo.visibleItemsInfo
        val clamped = lastFocusedIndex.coerceIn(0, (totalTiles - 1).coerceAtLeast(0))
        if (visible.isEmpty() || visible.any { it.index == clamped }) {
            clamped
        } else {
            rowListState.firstVisibleItemIndex.coerceIn(0, (totalTiles - 1).coerceAtLeast(0))
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvMetrics.OverscanHorizontal),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = library.name,
                color = palette.textPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
            )
            TvActionPill(
                onClick = { onOpenLibrary(library) },
                horizontalPadding = 18.dp,
                verticalPadding = 8.dp,
                modifier = Modifier
                    .focusProperties {
                        left = effectiveRowFocus
                        down = effectiveRowFocus
                        right = FocusRequester.Cancel
                    }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            Key.DirectionUp -> onMoveUp()
                            Key.DirectionDown -> {
                                runCatching { effectiveRowFocus.requestFocus() }
                                true
                            }
                            else -> false
                        }
                    },
            ) { _, fg ->
                Text(
                    text = "全部",
                    color = fg,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
                TvAnimatedIcon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        TvPivotRow(
            state = rowListState,
            modifier = Modifier
                .onFocusChanged { onRowFocusChanged(it.hasFocus) }
                .focusRestorer(fallback = firstPosterFocus)
                .focusGroup()
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        Key.DirectionUp -> onMoveUp()
                        Key.DirectionDown -> {
                            val moved = onMoveDown()
                            if (moved) true else isLastShelf
                        }
                        else -> false
                    }
                },
        ) {
            itemsIndexed(items, key = { _, it -> "${library.guid}_${it.guid}" }) { idx, item ->
                TvMediaPosterTile(
                    item = item,
                    repository = repository,
                    session = session,
                    onClick = { onOpenItem(item) },
                    onFocusChange = { focused ->
                        if (focused) {
                            lastFocusedIndex = idx
                            onRememberFocusIndex(idx)
                        }
                    },
                    cardFocusRequester = if (idx == 0) firstPosterFocus else null,
                    cardModifier = Modifier
                        .then(if (idx == safeTargetIdx) Modifier.focusRequester(effectiveRowFocus) else Modifier)
                        .focusProperties {
                            if (idx == 0) left = FocusRequester.Cancel
                            if (!hasViewAllTile && idx == items.lastIndex) right = FocusRequester.Cancel
                        },
                )
            }
            if (hasViewAllTile) {
                val viewAllIdx = items.size
                item(key = "${library.guid}_view_all_more") {
                    Column(
                        modifier = Modifier.width(184.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TvFocusCard(
                            onClick = { onOpenLibrary(library) },
                            shape = RoundedCornerShape(TvMetrics.RadiusMd),
                            focusedScale = 1.06f,
                            onFocusChange = { focused ->
                                if (focused) {
                                    lastFocusedIndex = viewAllIdx
                                    onRememberFocusIndex(viewAllIdx)
                                }
                            },
                            modifier = Modifier
                                .width(184.dp)
                                .height(272.dp)
                                .then(if (viewAllIdx == safeTargetIdx) Modifier.focusRequester(effectiveRowFocus) else Modifier)
                                .focusProperties {
                                    right = FocusRequester.Cancel
                                },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .tvFrostedGlass(
                                        level = TvGlassLevel.CARD,
                                        shape = RoundedCornerShape(TvMetrics.RadiusMd),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                ) {
                                    TvAnimatedIcon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = "查看全部",
                                        tint = Color.White,
                                        modifier = Modifier.size(40.dp),
                                    )
                                    Text(
                                        text = "查看全部",
                                        color = palette.textPrimary,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "共 ${library.itemCount} 部作品",
                                        color = palette.textSecondary,
                                        fontSize = 15.sp,
                                    )
                                }
                            }
                        }
                        Text(
                            text = "全部${library.name}",
                            color = palette.textSecondary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TvMediaPosterTile(
    item: FnMediaItem,
    repository: FnMediaRepository,
    session: FnSession?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocusChange: (Boolean) -> Unit = {},
    cardFocusRequester: FocusRequester? = null,
    cardModifier: Modifier = Modifier,
) {
    val palette = TvThemeTokens.palette
    val isFolder = item.type == "Directory" || item.type == "Folder"

    Column(
        modifier = modifier.width(184.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TvFocusCard(
            onClick = onClick,
            shape = RoundedCornerShape(TvMetrics.RadiusMd),
            focusedScale = 1.06f,
            onFocusChange = onFocusChange,
            modifier = Modifier
                .then(if (cardFocusRequester != null) Modifier.focusRequester(cardFocusRequester) else Modifier)
                .then(cardModifier)
                .width(184.dp)
                .height(272.dp),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                TvPosterImage(
                    repository = repository,
                    session = session,
                    path = item.posterPath ?: item.backdropPath,
                    width = 440,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (isFolder && item.posterPath.isNullOrBlank()) {
                    TvAnimatedIcon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(52.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(64.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.78f),
                            ),
                        ),
                )
                if (item.voteAverage > 0.0) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0x8C5D6574))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TvAnimatedIcon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = palette.gold,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f", item.voteAverage),
                            color = palette.gold,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                val tag = item.resolution.ifBlank { item.releaseYear }
                if (tag.isNotBlank()) {
                    Text(
                        text = tag,
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }

        Text(
            text = item.title,
            color = palette.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}
