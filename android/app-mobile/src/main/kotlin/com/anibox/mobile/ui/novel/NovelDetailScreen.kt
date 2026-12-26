package com.anibox.mobile.ui.novel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.ui.theme.glasmioPressScale
import kotlinx.coroutines.launch

/**
 * 1:1 复刻 Wenku8_Flutter `DetailPage` 档案风书籍详情页（融合 AniBox 原项目色调）：
 * - 实时加载真实书籍详情与分卷章节目录
 * - 支持收藏/移出书架、开始/继续阅读、分卷折叠展开、目录正/倒序切换
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NovelDetailScreen(
    initialBook: ArchiveNovel,
    onBack: () -> Unit,
    onStartRead: (book: ArchiveNovel, volumes: List<NovelVolume>, chapterIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val colors = rememberArchiveColors()
    val scope = rememberCoroutineScope()

    val archiveState by NovelLibraryStore.state.collectAsState()
    val sourceState by NovelSourceEngine.state.collectAsState()
    val savedBook = archiveState.savedBooks.firstOrNull { it.id == initialBook.id }
    val isSaved = savedBook != null

    var book by remember(initialBook.id) { mutableStateOf(savedBook ?: initialBook) }
    var volumes by remember(initialBook.id) { mutableStateOf<List<NovelVolume>>(emptyList()) }
    var loadingToc by remember(initialBook.id) { mutableStateOf(true) }
    var tocError by remember(initialBook.id) { mutableStateOf<String?>(null) }
    var summaryExpanded by remember(initialBook.id) { mutableStateOf(false) }
    var reversed by remember(initialBook.id) { mutableStateOf(false) }
    val expandedVolumes = remember(initialBook.id) { mutableStateMapOf<String, Boolean>() }

    fun loadAll(force: Boolean = false) {
        scope.launch {
            loadingToc = true
            tocError = null
            val activeSource = sourceState.activeSource
            // 若是线上书且信息不完整，顺带补齐详情（同时支持 Legado 与 Wenku8）
            if (!book.isLocal && (book.summary.isBlank() || book.tocUrl.isBlank() || force)) {
                NovelSourceEngine.fetchBookDetail(book, forceRefresh = force)
                    .onSuccess { fresh ->
                        book = fresh.copy(
                            progressFraction = savedBook?.progressFraction ?: book.progressFraction,
                            currentChapterIndex = savedBook?.currentChapterIndex ?: book.currentChapterIndex,
                            currentChapterTitle = savedBook?.currentChapterTitle ?: book.currentChapterTitle,
                        )
                    }
            }
            NovelSourceEngine.fetchVolumes(activeSource, book, forceRefresh = force)
                .onSuccess { list ->
                    volumes = list
                    val total = list.sumOf { it.chapters.size }
                    if (total > 0 && book.chapterCount != total) {
                        book = book.copy(chapterCount = total)
                    }
                    if (list.isNotEmpty() && expandedVolumes.isEmpty()) {
                        expandedVolumes[list.first().name] = true
                    }
                }
                .onFailure { err ->
                    tocError = err.message ?: "目录加载失败"
                }
            loadingToc = false
        }
    }

    LaunchedEffect(initialBook.id) {
        NovelLibraryStore.ensureLoaded(context)
        NovelSourceEngine.ensureLoaded(context)
        loadAll(force = false)
    }

    val displayVolumes = remember(volumes, reversed) {
        if (reversed) {
            volumes.reversed().map { v -> v.copy(chapters = v.chapters.reversed()) }
        } else {
            volumes
        }
    }
    val totalChapters = remember(volumes) { volumes.sumOf { it.chapters.size } }
    val resumeChapterIdx = (savedBook?.currentChapterIndex ?: 0).coerceIn(0, (totalChapters - 1).coerceAtLeast(0))

    Box(modifier = modifier.fillMaxSize()) {
        ArchiveBackdrop(modifier = Modifier.align(Alignment.TopCenter))

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 66.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // 1. 封面与基础元数据
            item(key = "detail_hero") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    ArchiveNovelCover(
                        book = book,
                        modifier = Modifier
                            .width(106.dp)
                            .height(148.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ArchiveCode(text = ArchiveDesign.fileCode(book.id))
                        Text(
                            text = book.title,
                            fontSize = 19.sp,
                            lineHeight = 25.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.ink,
                        )
                        if (book.author.isNotBlank()) {
                            Text(
                                text = book.author,
                                fontSize = 13.sp,
                                color = colors.muted,
                            )
                        }
                        val metaLine = listOfNotNull(
                            book.genre.takeIf { it.isNotBlank() },
                            if (book.isComplete) "已完结" else "连载中",
                            book.wordCount.takeIf { it.isNotBlank() },
                        ).joinToString("  ")
                        if (metaLine.isNotBlank()) {
                            Text(
                                text = metaLine,
                                fontSize = 12.sp,
                                color = colors.muted,
                            )
                        }
                        if (book.lastUpdate.isNotBlank()) {
                            Text(
                                text = "更新 ${book.lastUpdate}",
                                fontSize = 11.5.sp,
                                color = colors.muted,
                            )
                        }
                    }
                }
            }

            // 2. 操作按钮行（开始阅读 + 加入书架）
            item(key = "detail_actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .glasmioPressScale(0.97f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(colors.accent)
                            .clickable(
                                enabled = totalChapters > 0,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                onStartRead(book, volumes, resumeChapterIdx)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if ((savedBook?.progressFraction ?: 0f) > 0f) "继续阅读" else "开始阅读",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(0.8f)
                            .height(44.dp)
                            .glasmioPressScale(0.97f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (isSaved) colors.accent.copy(alpha = 0.14f) else colors.glassBg)
                            .border(
                                width = 0.8.dp,
                                color = if (isSaved) colors.accent.copy(alpha = 0.5f) else colors.outline,
                                shape = RoundedCornerShape(999.dp),
                            )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                AniBoxHaptics.trigger(context, HapticEvent.TOGGLE, view)
                                NovelLibraryStore.toggleSaved(context, book)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = if (isSaved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                contentDescription = null,
                                tint = if (isSaved) colors.accent else colors.ink,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = if (isSaved) "已在书架" else "加入书架",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (isSaved) colors.accent else colors.ink,
                            )
                        }
                    }
                }
            }

            // 3. 标签胶囊
            if (book.tags.isNotEmpty()) {
                item(key = "detail_tags") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        book.tags.take(10).forEach { tag ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(ArchiveDesign.panelRadius))
                                    .background(colors.glassBg)
                                    .border(0.7.dp, colors.outline, RoundedCornerShape(ArchiveDesign.panelRadius))
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = tag,
                                    fontSize = 11.5.sp,
                                    color = colors.muted,
                                )
                            }
                        }
                    }
                }
            }

            // 4. 简介
            if (book.summary.isNotBlank()) {
                item(key = "detail_summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ArchiveSection(title = "内容简介", code = "ARCHIVE / SYNOPSIS")
                        Text(
                            text = book.summary,
                            fontSize = 13.5.sp,
                            lineHeight = 22.sp,
                            color = colors.ink.copy(alpha = 0.88f),
                            maxLines = if (summaryExpanded) Int.MAX_VALUE else 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { summaryExpanded = !summaryExpanded },
                        )
                    }
                }
            }

            // 5. 分卷目录标题栏
            item(key = "detail_toc_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    ArchiveSection(
                        title = if (totalChapters > 0) "目录  $totalChapters 章" else "目录",
                        code = "ARCHIVE / CATALOGUE",
                        modifier = Modifier.weight(1f),
                    )
                    ArchiveGlassIconButton(
                        icon = Icons.Rounded.SwapVert,
                        contentDescription = if (reversed) "切换正序" else "切换倒序",
                        active = reversed,
                        onClick = {
                            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                            reversed = !reversed
                        },
                    )
                }
            }

            // 6. 目录加载态 / 错误态 / 分卷章节列表
            if (loadingToc) {
                item(key = "detail_toc_loading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = colors.accent,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("正在加载真实章节目录", fontSize = 13.sp, color = colors.muted)
                    }
                }
            } else if (tocError != null) {
                item(key = "detail_toc_error") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(tocError.orEmpty(), fontSize = 13.sp, color = colors.muted)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(colors.glassBg)
                                .border(0.8.dp, colors.outline, RoundedCornerShape(999.dp))
                                .clickable { loadAll(force = true) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = colors.ink, modifier = Modifier.size(15.dp))
                                Text("重新加载目录", fontSize = 13.sp, color = colors.ink)
                            }
                        }
                    }
                }
            } else {
                displayVolumes.forEach { volume ->
                    val expanded = expandedVolumes[volume.name] ?: false
                    item(key = "vol_${volume.name}") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(ArchiveDesign.panelRadius))
                                .background(colors.glassBg)
                                .border(0.7.dp, colors.outline, RoundedCornerShape(ArchiveDesign.panelRadius))
                                .clickable {
                                    expandedVolumes[volume.name] = !expanded
                                }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = volume.name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${volume.chapters.size} 章",
                                fontSize = 11.5.sp,
                                color = colors.muted,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = colors.muted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (expanded) {
                        items(volume.chapters, key = { "ch_${volume.name}_${it.cid}_${it.index}" }) { chapter ->
                            val isCurrent = isSaved && savedBook?.currentChapterIndex == chapter.index
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                            onStartRead(book, volumes, chapter.index)
                                        }
                                        .padding(horizontal = 6.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = chapter.title,
                                        fontSize = 14.sp,
                                        color = if (isCurrent) colors.accent else colors.ink,
                                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isCurrent) {
                                        Text(
                                            text = "上次读到",
                                            fontSize = 11.sp,
                                            color = colors.accent,
                                        )
                                    }
                                }
                                HorizontalDivider(thickness = 0.6.dp, color = colors.divider)
                            }
                        }
                    }
                }
            }
        }

        // 悬浮渐隐顶栏
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        0f to colors.pageStart.copy(alpha = 0.96f),
                        0.72f to colors.pageStart.copy(alpha = 0.84f),
                        1f to colors.pageStart.copy(alpha = 0f),
                    ),
                )
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ArchiveGlassIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    onClick = onBack,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = book.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.ink,
                    )
                    ArchiveCode(text = ArchiveDesign.fileCode(book.id))
                }
            }
        }
    }
}
