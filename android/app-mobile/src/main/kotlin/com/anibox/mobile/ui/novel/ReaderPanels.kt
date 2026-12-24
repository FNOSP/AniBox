package com.anibox.mobile.ui.novel

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatAlignLeft
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.TextFormat
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 1:1 复刻 Wenku8_Flutter `reader_catalogue.dart`：
 * 目录抽屉（搜索目录、正序/倒序切换、按章号或关键词过滤、当前章高亮与自动定位）。
 */
@Composable
fun ReaderCatalogueSheet(
    chapters: List<NovelChapter>,
    currentChapterIndex: Int,
    reversed: Boolean,
    glassBg: Color,
    surfaceRaised: Color,
    borderColor: Color,
    inkColor: Color,
    mutedColor: Color,
    onToggleReversed: () -> Unit,
    onSelectChapter: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val indexed = remember(chapters, reversed, query) {
        val q = query.trim().lowercase()
        val base = chapters.mapIndexed { idx, ch -> idx to ch }
        val filtered = when {
            q.isEmpty() -> base
            q.toIntOrNull() != null -> {
                val n = q.toInt()
                base.filter { it.first + 1 == n || it.second.title.lowercase().contains(q) }
            }
            else -> base.filter { it.second.title.lowercase().contains(q) }
        }
        if (reversed) filtered.reversed() else filtered
    }

    LaunchedEffect(Unit) {
        val pos = indexed.indexOfFirst { it.first == currentChapterIndex }
        if (pos > 0) listState.scrollToItem((pos - 2).coerceAtLeast(0))
    }

    ReaderSheetDialog(glassBg, borderColor, onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(from = 18.dp, top = 14.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "目录 (${chapters.size})",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkColor,
                    modifier = Modifier.weight(1f),
                )
                SheetPillButton(
                    label = if (searchOpen) "收起" else "搜索",
                    selected = searchOpen,
                    surfaceRaised = surfaceRaised,
                    inkColor = inkColor,
                    onClick = {
                        searchOpen = !searchOpen
                        if (!searchOpen) query = ""
                    },
                )
                SheetPillButton(
                    label = if (reversed) "倒序" else "正序",
                    selected = reversed,
                    surfaceRaised = surfaceRaised,
                    inkColor = inkColor,
                    onClick = onToggleReversed,
                )
                JellyTapSurface(onClick = onDismiss) {
                    Box(modifier = Modifier.size(34.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭目录", tint = inkColor, modifier = Modifier.size(18.dp))
                    }
                }
            }

            AnimatedVisibility(visible = searchOpen) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("输入章名或章节号…", fontSize = 13.sp, color = mutedColor) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = inkColor,
                        unfocusedTextColor = inkColor,
                        focusedBorderColor = inkColor.copy(alpha = 0.55f),
                        unfocusedBorderColor = borderColor,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = borderColor)
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
            ) {
                itemsIndexed(indexed, key = { _, pair -> pair.first }) { _, (origIdx, ch) ->
                    val current = origIdx == currentChapterIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (current) surfaceRaised else Color.Transparent)
                            .clickable {
                                onSelectChapter(origIdx)
                                onDismiss()
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = ch.title,
                            fontSize = 14.sp,
                            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (current) inkColor else inkColor.copy(alpha = 0.82f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (current) {
                            Text("当前", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = mutedColor)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 1:1 复刻 Wenku8_Flutter `reader_tools.dart:1009-1550` 外观抽屉：
 * - 根层：2 列圆角 18dp 分类卡片网格（字体 / 段落 / 屏幕 / 主题）带果冻按压；
 * - 详情层：320ms `easeOutCubic` 过渡，顶部返回箭头 + 分类名 + 全部精细排版与配色参数。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReaderAppearanceSheet(
    prefs: WenkuReaderPreferences,
    isDarkPaper: Boolean,
    glassBg: Color,
    surfaceRaised: Color,
    borderColor: Color,
    inkColor: Color,
    mutedColor: Color,
    onUpdatePrefs: ((WenkuReaderPreferences) -> WenkuReaderPreferences) -> Unit,
    onDismiss: () -> Unit,
) {
    var category by remember { mutableStateOf<String?>(null) }
    var marginEdge by remember { mutableStateOf("左右") }

    val title = when (category) {
        "font" -> "字体"
        "paragraph" -> "段落"
        "page" -> "屏幕"
        "theme" -> "主题"
        else -> "外观"
    }

    ReaderSheetDialog(glassBg, borderColor, onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(tween(NovelMotion.CATEGORY_EXPAND_MS, easing = NovelMotion.Ease))
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (category != null) {
                    JellyTapSurface(onClick = { category = null }) {
                        Box(modifier = Modifier.size(34.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.ChevronLeft, contentDescription = "返回外观分类", tint = inkColor, modifier = Modifier.size(22.dp))
                        }
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkColor,
                    modifier = Modifier.weight(1f),
                )
                JellyTapSurface(onClick = onDismiss) {
                    Box(modifier = Modifier.size(34.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = inkColor, modifier = Modifier.size(18.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            AnimatedContent(
                targetState = category,
                transitionSpec = {
                    fadeIn(tween(NovelMotion.CATEGORY_EXPAND_MS, easing = NovelMotion.Ease)) togetherWith
                        fadeOut(tween(180))
                },
                label = "appearanceCategory",
            ) { cat ->
                if (cat == null) {
                    // 2 列 104dp 卡片网格（严格对照 reader_tools.dart:1009-1155）
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            AppearanceCategoryTile(
                                icon = Icons.Rounded.TextFormat,
                                title = "字体",
                                summary = "${prefs.fontSizePt.roundToInt()} pt · ${prefs.textWeight.label}",
                                surfaceRaised = surfaceRaised,
                                inkColor = inkColor,
                                mutedColor = mutedColor,
                                onClick = { category = "font" },
                                modifier = Modifier.weight(1f),
                            )
                            AppearanceCategoryTile(
                                icon = Icons.AutoMirrored.Rounded.FormatAlignLeft,
                                title = "段落",
                                summary = "${String.format(Locale.US, "%.2f", prefs.lineHeight)} 倍行距",
                                surfaceRaised = surfaceRaised,
                                inkColor = inkColor,
                                mutedColor = mutedColor,
                                onClick = { category = "paragraph" },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            AppearanceCategoryTile(
                                icon = Icons.Rounded.Smartphone,
                                title = "屏幕",
                                summary = "页边距 · 状态栏 · 阅读信息",
                                surfaceRaised = surfaceRaised,
                                inkColor = inkColor,
                                mutedColor = mutedColor,
                                onClick = { category = "page" },
                                modifier = Modifier.weight(1f),
                            )
                            AppearanceCategoryTile(
                                icon = Icons.Rounded.Palette,
                                title = "主题",
                                summary = prefs.paper.label,
                                surfaceRaised = surfaceRaised,
                                inkColor = inkColor,
                                mutedColor = mutedColor,
                                onClick = { category = "theme" },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        when (cat) {
                            "font" -> {
                                SheetSliderRow(
                                    label = "字体大小",
                                    valueText = "${prefs.fontSizePt.roundToInt()} pt",
                                    value = prefs.fontSizePt,
                                    range = MINIMUM_READER_FONT_SIZE..MAXIMUM_READER_FONT_SIZE,
                                    inkColor = inkColor,
                                    mutedColor = mutedColor,
                                    onValueChange = { v -> onUpdatePrefs { it.copy(fontSizePt = v.roundToInt().toFloat()) } },
                                )
                                ChoiceChipSection(
                                    label = "字重",
                                    options = ReaderTextWeight.entries,
                                    selected = prefs.textWeight,
                                    labelOf = { it.label },
                                    surfaceRaised = surfaceRaised,
                                    inkColor = inkColor,
                                    onSelect = { w -> onUpdatePrefs { it.copy(textWeight = w) } },
                                )
                                SheetSliderRow(
                                    label = "字间距",
                                    valueText = String.format(Locale.US, "%.1f", prefs.letterSpacing),
                                    value = prefs.letterSpacing,
                                    range = 0f..3f,
                                    inkColor = inkColor,
                                    mutedColor = mutedColor,
                                    onValueChange = { v -> onUpdatePrefs { it.copy(letterSpacing = (v * 10f).roundToInt() / 10f) } },
                                )
                            }

                            "paragraph" -> {
                                SheetSliderRow(
                                    label = "行距",
                                    valueText = "${String.format(Locale.US, "%.2f", prefs.lineHeight)} 倍",
                                    value = prefs.lineHeight,
                                    range = 1.3f..2.2f,
                                    inkColor = inkColor,
                                    mutedColor = mutedColor,
                                    onValueChange = { v -> onUpdatePrefs { it.copy(lineHeight = (v * 20f).roundToInt() / 20f) } },
                                )
                                SheetSliderRow(
                                    label = "段落间距",
                                    valueText = if (prefs.paragraphGapOverride) "${prefs.paragraphGap.roundToInt()} px" else "原书",
                                    value = prefs.paragraphGap,
                                    range = 0f..32f,
                                    inkColor = inkColor,
                                    mutedColor = mutedColor,
                                    onValueChange = { v ->
                                        onUpdatePrefs { it.copy(paragraphGap = v.roundToInt().toFloat(), paragraphGapOverride = true) }
                                    },
                                )
                                if (prefs.paragraphGapOverride) {
                                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                                        SheetPillButton(
                                            label = "恢复原书段距",
                                            selected = false,
                                            surfaceRaised = surfaceRaised,
                                            inkColor = inkColor,
                                            onClick = { onUpdatePrefs { it.copy(paragraphGap = 12f, paragraphGapOverride = false) } },
                                        )
                                    }
                                }
                                SheetSwitchRow("首行缩进", prefs.indent, inkColor) { on ->
                                    onUpdatePrefs { it.copy(indent = on) }
                                }
                                SheetSwitchRow("两端对齐", prefs.justify, inkColor) { on ->
                                    onUpdatePrefs { it.copy(justify = on) }
                                }
                            }

                            "page" -> {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf("左右", "左", "右", "上", "下").forEach { edge ->
                                        SheetPillButton(
                                            label = edge,
                                            selected = marginEdge == edge,
                                            surfaceRaised = surfaceRaised,
                                            inkColor = inkColor,
                                            onClick = { marginEdge = edge },
                                        )
                                    }
                                }
                                val curMargin = when (marginEdge) {
                                    "左" -> prefs.marginLeft
                                    "右" -> prefs.marginRight
                                    "上" -> prefs.marginTop
                                    "下" -> prefs.marginBottom
                                    else -> prefs.marginLeft
                                }
                                SheetSliderRow(
                                    label = "页边距 · $marginEdge",
                                    valueText = "${curMargin.roundToInt()} px",
                                    value = curMargin,
                                    range = 0f..80f,
                                    inkColor = inkColor,
                                    mutedColor = mutedColor,
                                    onValueChange = { v ->
                                        val r = v.roundToInt().toFloat()
                                        onUpdatePrefs {
                                            when (marginEdge) {
                                                "左" -> it.copy(marginLeft = r)
                                                "右" -> it.copy(marginRight = r)
                                                "上" -> it.copy(marginTop = r)
                                                "下" -> it.copy(marginBottom = r)
                                                else -> it.copy(marginLeft = r, marginRight = r)
                                            }
                                        }
                                    },
                                )
                                SheetSwitchRow("隐藏系统状态栏", prefs.hideSystemStatus, inkColor) { on ->
                                    onUpdatePrefs { it.copy(hideSystemStatus = on) }
                                }
                                SheetSwitchRow("显示阅读信息（时间/电量/进度）", prefs.showStatusInfo, inkColor) { on ->
                                    onUpdatePrefs { it.copy(showStatusInfo = on) }
                                }
                            }

                            "theme" -> {
                                ChoiceChipSection(
                                    label = "阅读配色",
                                    options = ReaderPaper.entries,
                                    selected = prefs.paper,
                                    labelOf = { it.label },
                                    surfaceRaised = surfaceRaised,
                                    inkColor = inkColor,
                                    onSelect = { paper -> onUpdatePrefs { it.copy(paper = paper) } },
                                )
                                AnimatedVisibility(visible = isDarkPaper, enter = expandVertically(), exit = shrinkVertically()) {
                                    SheetSliderRow(
                                        label = "夜读文字亮度",
                                        valueText = "${(prefs.nightTextBrightness * 100f).roundToInt()}%",
                                        value = prefs.nightTextBrightness,
                                        range = 0.35f..1f,
                                        inkColor = inkColor,
                                        mutedColor = mutedColor,
                                        onValueChange = { v -> onUpdatePrefs { it.copy(nightTextBrightness = v) } },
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

/**
 * 1:1 复刻 Wenku8_Flutter 「操作」抽屉：阅读方式、6 种翻页效果、3 档速度、触控布局、自动滚动控制。
 */
@Composable
fun ReaderOperationsSheet(
    prefs: WenkuReaderPreferences,
    autoScrolling: Boolean,
    glassBg: Color,
    surfaceRaised: Color,
    borderColor: Color,
    inkColor: Color,
    mutedColor: Color,
    onUpdatePrefs: ((WenkuReaderPreferences) -> WenkuReaderPreferences) -> Unit,
    onToggleAutoScroll: () -> Unit,
    onDismiss: () -> Unit,
) {
    ReaderSheetDialog(glassBg, borderColor, onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 440.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("操作", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = inkColor, modifier = Modifier.weight(1f))
                JellyTapSurface(onClick = onDismiss) {
                    Box(modifier = Modifier.size(34.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = inkColor, modifier = Modifier.size(18.dp))
                    }
                }
            }

            ChoiceChipSection(
                label = "阅读方式",
                options = ReaderMode.entries,
                selected = prefs.mode,
                labelOf = { it.label },
                surfaceRaised = surfaceRaised,
                inkColor = inkColor,
                onSelect = { m -> onUpdatePrefs { it.copy(mode = m) } },
            )

            AnimatedVisibility(visible = prefs.mode.paginated) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChoiceChipSection(
                        label = "翻页效果",
                        options = ReaderPageEffect.entries,
                        selected = prefs.pageEffect,
                        labelOf = { it.label },
                        surfaceRaised = surfaceRaised,
                        inkColor = inkColor,
                        onSelect = { e -> onUpdatePrefs { it.copy(pageEffect = e) } },
                    )
                    if (prefs.pageEffect != ReaderPageEffect.NONE) {
                        ChoiceChipSection(
                            label = "翻页速度",
                            options = ReaderPageSpeed.entries,
                            selected = prefs.pageSpeed,
                            labelOf = { it.label },
                            surfaceRaised = surfaceRaised,
                            inkColor = inkColor,
                            onSelect = { s -> onUpdatePrefs { it.copy(pageSpeed = s) } },
                        )
                    }
                }
            }

            SheetSwitchRow("点击边缘翻页", prefs.tapPaging, inkColor) { on ->
                onUpdatePrefs { it.copy(tapPaging = on) }
            }
            AnimatedVisibility(visible = prefs.tapPaging) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ChoiceChipSection(
                        label = "触控布局",
                        options = ReaderTapLayout.entries,
                        selected = prefs.tapLayout,
                        labelOf = { it.label },
                        surfaceRaised = surfaceRaised,
                        inkColor = inkColor,
                        onSelect = { l -> onUpdatePrefs { it.copy(tapLayout = l) } },
                    )
                    SheetSwitchRow("点击左右两侧均翻下一页", prefs.tapBothSidesNext, inkColor) { on ->
                        onUpdatePrefs { it.copy(tapBothSidesNext = on) }
                    }
                }
            }

            HorizontalDivider(color = borderColor)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (prefs.mode.paginated) "自动翻页" else "自动滚动",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkColor,
                    modifier = Modifier.weight(1f),
                )
                SheetPillButton(
                    label = if (autoScrolling) "停止" else "开始",
                    selected = autoScrolling,
                    surfaceRaised = surfaceRaised,
                    inkColor = inkColor,
                    onClick = {
                        onToggleAutoScroll()
                        onDismiss()
                    },
                )
            }
            SheetSliderRow(
                label = if (prefs.mode.paginated) "翻页间隔速度" else "自动滚动速度",
                valueText = "${prefs.autoScrollSpeed.roundToInt()} dp/s",
                value = prefs.autoScrollSpeed,
                range = 8f..96f,
                inkColor = inkColor,
                mutedColor = mutedColor,
                onValueChange = { v -> onUpdatePrefs { it.copy(autoScrollSpeed = v.roundToInt().toFloat()) } },
            )
        }
    }
}

/**
 * 1:1 复刻 Wenku8_Flutter 书签抽屉。
 */
@Composable
fun ReaderBookmarksSheet(
    bookmarks: List<WenkuReaderBookmark>,
    glassBg: Color,
    surfaceRaised: Color,
    borderColor: Color,
    inkColor: Color,
    mutedColor: Color,
    onAddCurrentBookmark: () -> Unit,
    onJumpBookmark: (WenkuReaderBookmark) -> Unit,
    onRemoveBookmark: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val dateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    ReaderSheetDialog(glassBg, borderColor, onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("书签 (${bookmarks.size})", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = inkColor, modifier = Modifier.weight(1f))
                JellyTapSurface(onClick = onAddCurrentBookmark) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(surfaceRaised)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = inkColor, modifier = Modifier.size(16.dp))
                        Text("添加书签", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = inkColor)
                    }
                }
                JellyTapSurface(onClick = onDismiss) {
                    Box(modifier = Modifier.size(34.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = inkColor, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = borderColor)
            if (bookmarks.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp), contentAlignment = Alignment.Center) {
                    Text("还没有保存书签，点击右上角即可记录当前章节", fontSize = 13.sp, color = mutedColor)
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    itemsIndexed(bookmarks, key = { _, b -> b.id }) { _, mark ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onJumpBookmark(mark)
                                    onDismiss()
                                }
                                .padding(vertical = 11.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(mark.chapterTitle, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = inkColor, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                    Text(dateFmt.format(Date(mark.createdAtMs)), fontSize = 11.sp, color = mutedColor)
                                }
                                if (mark.excerpt.isNotBlank()) {
                                    Text(mark.excerpt, fontSize = 12.sp, color = mutedColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            JellyTapSurface(onClick = { onRemoveBookmark(mark.id) }) {
                                Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除书签", tint = mutedColor, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        HorizontalDivider(color = borderColor.copy(alpha = 0.5f))
                    }
                }
            }
        }
    }
}

/**
 * 1:1 复刻章内查找浮条（输入关键词 + 命中计数 + 上一处/下一处跳转）。
 */
@Composable
fun ReaderFindBar(
    query: String,
    matchCount: Int,
    currentMatchIndex: Int,
    glassBg: Color,
    borderColor: Color,
    inkColor: Color,
    mutedColor: Color,
    onQueryChange: (String) -> Unit,
    onPrevMatch: () -> Unit,
    onNextMatch: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(glassBg)
            .border(0.8.dp, borderColor, RoundedCornerShape(22.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = mutedColor, modifier = Modifier.size(18.dp))
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text("在当前章节中查找…", fontSize = 13.sp, color = mutedColor) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = inkColor,
                unfocusedTextColor = inkColor,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
            ),
            modifier = Modifier.weight(1f),
        )
        if (query.isNotBlank()) {
            Text(
                text = if (matchCount == 0) "0/0" else "${currentMatchIndex + 1}/$matchCount",
                fontSize = 12.sp,
                color = mutedColor,
            )
            JellyTapSurface(onClick = if (matchCount > 0) onPrevMatch else null) {
                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "上一处", tint = inkColor, modifier = Modifier.size(22.dp))
            }
            JellyTapSurface(onClick = if (matchCount > 0) onNextMatch else null) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "下一处", tint = inkColor, modifier = Modifier.size(22.dp))
            }
        }
        JellyTapSurface(onClick = onClose) {
            Icon(Icons.Rounded.Close, contentDescription = "关闭查找", tint = inkColor, modifier = Modifier.size(19.dp))
        }
    }
}

@Composable
private fun ReaderSheetDialog(
    glassBg: Color,
    borderColor: Color,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 18.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(glassBg)
                    .border(0.8.dp, borderColor, RoundedCornerShape(24.dp)),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun AppearanceCategoryTile(
    icon: ImageVector,
    title: String,
    summary: String,
    surfaceRaised: Color,
    inkColor: Color,
    mutedColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    JellyTapSurface(onClick = onClick, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(surfaceRaised)
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, contentDescription = null, tint = inkColor, modifier = Modifier.size(20.dp))
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = inkColor)
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(summary, fontSize = 12.sp, color = mutedColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceChipSection(
    label: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    surfaceRaised: Color,
    inkColor: Color,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = inkColor)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { opt ->
                SheetPillButton(
                    label = labelOf(opt),
                    selected = opt == selected,
                    surfaceRaised = surfaceRaised,
                    inkColor = inkColor,
                    onClick = { onSelect(opt) },
                )
            }
        }
    }
}

@Composable
private fun SheetPillButton(
    label: String,
    selected: Boolean,
    surfaceRaised: Color,
    inkColor: Color,
    onClick: () -> Unit,
) {
    val bg = if (selected) inkColor else surfaceRaised
    val fg = if (selected) {
        if (inkColor.red + inkColor.green + inkColor.blue > 1.5f) Color(0xFF141413) else Color(0xFFF7F7F2)
    } else {
        inkColor
    }
    JellyTapSurface(onClick = onClick) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(bg)
                .padding(horizontal = 13.dp, vertical = 7.dp),
        ) {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = fg)
        }
    }
}

@Composable
private fun SheetSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    inkColor: Color,
    mutedColor: Color,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = inkColor, modifier = Modifier.weight(1f))
            Text(valueText, fontSize = 12.sp, color = mutedColor)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = inkColor,
                activeTrackColor = inkColor,
                inactiveTrackColor = inkColor.copy(alpha = 0.22f),
            ),
        )
    }
}

@Composable
private fun SheetSwitchRow(
    label: String,
    checked: Boolean,
    inkColor: Color,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = inkColor, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = inkColor,
                checkedThumbColor = if (inkColor.red + inkColor.green + inkColor.blue > 1.5f) Color(0xFF141413) else Color.White,
            ),
        )
    }
}

private fun Modifier.padding(from: androidx.compose.ui.unit.Dp, top: androidx.compose.ui.unit.Dp, bottom: androidx.compose.ui.unit.Dp) =
    this.padding(start = from, end = from, top = top, bottom = bottom)
