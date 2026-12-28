package com.anibox.tv.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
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
import com.anibox.tv.ui.components.TvFocusCard
import com.anibox.tv.ui.components.TvPivotRow
import com.anibox.tv.ui.components.TvPosterImage
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * 媒体库快捷入口横排（对齐桌面端首页媒体库条，封面柔和透底 + 库名）。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvLibraryShortcutsRow(
    libraries: List<FnLibrary>,
    itemsByLibrary: Map<String, List<FnMediaItem>>,
    repository: FnMediaRepository,
    session: FnSession,
    onOpenLibrary: (FnLibrary) -> Unit,
    rowFocusRequester: FocusRequester? = null,
    initialFocusIndex: Int = 0,
    onRememberFocusIndex: (Int) -> Unit = {},
    onRowFocusChanged: (Boolean) -> Unit = {},
    onMoveUp: () -> Boolean = { false },
    onMoveDown: () -> Boolean = { false },
    modifier: Modifier = Modifier,
) {
    if (libraries.isEmpty()) return
    val palette = TvThemeTokens.palette
    val firstCardFocus = remember { FocusRequester() }
    val clampedInitial = initialFocusIndex.coerceIn(0, libraries.lastIndex)
    val rowListState = rememberLazyListState(initialFirstVisibleItemIndex = clampedInitial)
    var lastFocusedIndex by remember(libraries.size) {
        mutableIntStateOf(clampedInitial)
    }
    val safeTargetIdx = remember(lastFocusedIndex, libraries.size, rowListState.firstVisibleItemIndex) {
        val visible = rowListState.layoutInfo.visibleItemsInfo
        val clamped = lastFocusedIndex.coerceIn(0, libraries.lastIndex)
        if (visible.isEmpty() || visible.any { it.index == clamped }) {
            clamped
        } else {
            rowListState.firstVisibleItemIndex.coerceIn(0, libraries.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { onRowFocusChanged(it.hasFocus) }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> onMoveUp()
                    Key.DirectionDown -> onMoveDown()
                    else -> false
                }
            },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "媒体库",
            color = palette.textPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = TvMetrics.OverscanHorizontal),
        )

        TvPivotRow(
            state = rowListState,
            modifier = Modifier
                .focusRestorer(fallback = firstCardFocus)
                .focusGroup(),
        ) {
            itemsIndexed(libraries, key = { _, lib -> "lib_short_${lib.guid}" }) { idx, lib ->
                val sample = itemsByLibrary[lib.guid].orEmpty().firstOrNull {
                    !it.backdropPath.isNullOrBlank() || !it.posterPath.isNullOrBlank()
                }
                TvFocusCard(
                    onClick = { onOpenLibrary(lib) },
                    shape = RoundedCornerShape(TvMetrics.RadiusMd),
                    focusedScale = 1.055f,
                    onFocusChange = { focused ->
                        if (focused) {
                            lastFocusedIndex = idx
                            onRememberFocusIndex(idx)
                        }
                    },
                    modifier = Modifier
                        .width(252.dp)
                        .height(122.dp)
                        .then(if (rowFocusRequester != null && idx == safeTargetIdx) Modifier.focusRequester(rowFocusRequester) else Modifier)
                        .then(if (idx == 0) Modifier.focusRequester(firstCardFocus) else Modifier)
                        .focusProperties {
                            if (idx == 0) left = FocusRequester.Cancel
                            if (idx == libraries.lastIndex) right = FocusRequester.Cancel
                        },
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (sample != null) {
                            TvPosterImage(
                                repository = repository,
                                session = session,
                                path = sample.backdropPath ?: sample.posterPath,
                                width = 520,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            Color(0x88353B47),
                                            Color(0x3D525A6B),
                                        ),
                                    ),
                                ),
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = lib.name,
                                color = palette.textPrimary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val count = lib.itemCount.takeIf { it > 0 } ?: itemsByLibrary[lib.guid]?.size ?: 0
                            if (count > 0) {
                                Text(
                                    text = "$count 部作品",
                                    color = palette.textSecondary,
                                    fontSize = 15.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
