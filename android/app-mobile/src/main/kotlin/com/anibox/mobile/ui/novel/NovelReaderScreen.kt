package com.anibox.mobile.ui.novel

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import kotlinx.coroutines.launch

/**
 * 1:1 复刻 Wenku8_Flutter `ReaderPage` 沉浸式轻小说正文阅读器：
 * - 真实加载线上章节正文与高清插图，或本地 TXT / EPUB 章节
 * - 点击中央唤出/隐藏顶底悬浮栏
 * - 支持目录切换、上一章/下一章、字号与行距调节、阅读纸色切换、自动同步阅读进度回书架
 */
@Composable
fun NovelReaderScreen(
    book: ArchiveNovel,
    volumes: List<NovelVolume>,
    initialChapterIndex: Int,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val archiveColors = rememberArchiveColors()
    val scope = rememberCoroutineScope()

    val archiveState by NovelLibraryStore.state.collectAsState()
    val sourceState by NovelSourceEngine.state.collectAsState()
    val prefs = archiveState.readerPrefs

    val flatChapters = remember(volumes) { volumes.flatMap { it.chapters } }
    var chapterIndex by remember(book.id, initialChapterIndex) {
        mutableIntStateOf(initialChapterIndex.coerceIn(0, (flatChapters.size - 1).coerceAtLeast(0)))
    }
    var content by remember { mutableStateOf<NovelChapterContent?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showChrome by remember { mutableStateOf(false) }
    var showTocDialog by remember { mutableStateOf(false) }
    var showAppearanceDialog by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    val paperBg = if (prefs.paperTheme == ReaderPaperTheme.SYSTEM) archiveColors.pageStart else prefs.paperTheme.bgColor
    val paperInk = if (prefs.paperTheme == ReaderPaperTheme.SYSTEM) archiveColors.ink else prefs.paperTheme.textColor
    val paperMuted = if (prefs.paperTheme == ReaderPaperTheme.SYSTEM) archiveColors.muted else prefs.paperTheme.mutedColor

    val currentChapter = flatChapters.getOrNull(chapterIndex)

    fun loadChapter(idx: Int) {
        val ch = flatChapters.getOrNull(idx)
        if (ch == null) {
            loading = false
            errorMsg = "未找到对应章节"
            return
        }
        scope.launch {
            loading = true
            errorMsg = null
            try {
                NovelSourceEngine.fetchChapterContent(sourceState.activeSource, book, ch)
                    .onSuccess { loaded ->
                        content = loaded
                        NovelLibraryStore.updateReadingProgress(
                            context = context,
                            book = book,
                            chapterIndex = idx,
                            chapterTitle = ch.title,
                            totalChapters = flatChapters.size,
                        )
                    }
                    .onFailure { err ->
                        errorMsg = err.message ?: "章节正文加载失败"
                    }
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(book.id, chapterIndex) {
        loadChapter(chapterIndex)
    }

    // 切章并渲染出新正文后（LazyColumn 已挂载）再滚回顶部，避免在 loading=true 时调用 scrollToItem 死等首次布局
    LaunchedEffect(content, loading) {
        if (!loading && content != null) {
            listState.scrollToItem(0)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(paperBg),
    ) {
        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = archiveColors.accent,
                    )
                    Text(
                        text = currentChapter?.title ?: "正在加载正文",
                        fontSize = 13.sp,
                        color = paperMuted,
                    )
                }
            }
        } else if (errorMsg != null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(32.dp),
                ) {
                    Text(errorMsg.orEmpty(), fontSize = 14.sp, color = paperMuted)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(archiveColors.glassBg)
                            .border(0.8.dp, archiveColors.outline, RoundedCornerShape(999.dp))
                            .clickable { loadChapter(chapterIndex) }
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = archiveColors.ink, modifier = Modifier.size(16.dp))
                            Text("重新加载", fontSize = 13.sp, color = archiveColors.ink)
                        }
                    }
                }
            }
        } else {
            val data = content
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { showChrome = !showChrome },
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 56.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy((prefs.fontSizeSp * 0.62f).dp),
            ) {
                item(key = "chapter_heading") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ArchiveCode(
                            text = "${currentChapter?.volumeName.orEmpty()}  ${chapterIndex + 1} / ${flatChapters.size}",
                            color = paperMuted,
                        )
                        Text(
                            text = data?.title ?: currentChapter?.title.orEmpty(),
                            fontSize = (prefs.fontSizeSp + 4f).sp,
                            lineHeight = ((prefs.fontSizeSp + 4f) * 1.35f).sp,
                            fontWeight = FontWeight.Bold,
                            color = paperInk,
                        )
                    }
                }

                if (data != null) {
                    items(data.paragraphs.indices.toList(), key = { "p_$it" }) { idx ->
                        Text(
                            text = "　　${data.paragraphs[idx]}",
                            fontSize = prefs.fontSizeSp.sp,
                            lineHeight = (prefs.fontSizeSp * prefs.lineHeightMultiplier).sp,
                            color = paperInk,
                        )
                    }

                    if (data.images.isNotEmpty()) {
                        items(data.images, key = { it }) { imgUrl ->
                            var illBmp by remember(imgUrl) { mutableStateOf<android.graphics.Bitmap?>(null) }
                            LaunchedEffect(imgUrl) {
                                illBmp = NovelSourceEngine.loadBitmap(imgUrl)
                            }
                            val bmp = illBmp
                            if (bmp != null && !bmp.isRecycled) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "插图",
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp)),
                                )
                            }
                        }
                    }
                }

                // 章末快速翻章按钮
                item(key = "chapter_footer_nav") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (chapterIndex > 0) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(archiveColors.glassBg)
                                    .border(0.8.dp, archiveColors.outline, RoundedCornerShape(999.dp))
                                    .clickable {
                                        AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                        chapterIndex -= 1
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("上一章", fontSize = 13.5.sp, color = archiveColors.ink)
                            }
                        }
                        if (chapterIndex < flatChapters.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(archiveColors.accent)
                                    .clickable {
                                        AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                        chapterIndex += 1
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("下一章", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                        }
                    }
                }
            }
        }

        // 顶部悬浮栏
        AnimatedVisibility(
            visible = showChrome,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(archiveColors.surface.copy(alpha = 0.96f))
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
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
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = archiveColors.ink,
                    )
                    Text(
                        text = currentChapter?.title.orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 11.5.sp,
                        color = archiveColors.muted,
                    )
                }
            }
        }

        // 底部悬浮控制栏
        AnimatedVisibility(
            visible = showChrome,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(archiveColors.surface.copy(alpha = 0.96f))
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ArchiveGlassIconButton(
                    icon = Icons.Rounded.ChevronLeft,
                    contentDescription = "上一章",
                    onClick = {
                        if (chapterIndex > 0) {
                            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                            chapterIndex -= 1
                        }
                    },
                )
                ArchiveGlassIconButton(
                    icon = Icons.AutoMirrored.Rounded.List,
                    contentDescription = "目录",
                    onClick = { showTocDialog = true },
                )
                ArchiveGlassIconButton(
                    icon = Icons.Rounded.Tune,
                    contentDescription = "排版与纸色",
                    onClick = { showAppearanceDialog = true },
                )
                ArchiveGlassIconButton(
                    icon = Icons.Rounded.ChevronRight,
                    contentDescription = "下一章",
                    onClick = {
                        if (chapterIndex < flatChapters.lastIndex) {
                            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                            chapterIndex += 1
                        }
                    },
                )
            }
        }
    }

    if (showTocDialog) {
        Dialog(onDismissRequest = { showTocDialog = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(archiveColors.surface)
                    .border(0.8.dp, archiveColors.outline, RoundedCornerShape(14.dp))
                    .padding(18.dp),
            ) {
                ArchiveSection(title = "章节目录", code = "${chapterIndex + 1} / ${flatChapters.size}")
                Spacer(modifier = Modifier.height(10.dp))
                LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                    items(flatChapters, key = { "${it.cid}_${it.index}" }) { ch ->
                        val active = ch.index == chapterIndex
                        Column {
                            Text(
                                text = ch.title,
                                fontSize = 13.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                color = if (active) archiveColors.accent else archiveColors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        chapterIndex = ch.index
                                        showTocDialog = false
                                        showChrome = false
                                    }
                                    .padding(vertical = 11.dp),
                            )
                            HorizontalDivider(thickness = 0.5.dp, color = archiveColors.divider)
                        }
                    }
                }
            }
        }
    }

    if (showAppearanceDialog) {
        Dialog(onDismissRequest = { showAppearanceDialog = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(archiveColors.surface)
                    .border(0.8.dp, archiveColors.outline, RoundedCornerShape(14.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ArchiveSection(title = "阅读排版", code = "READER / APPEARANCE")

                // 字号调节
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("字号  ${prefs.fontSizeSp.toInt()}sp", fontSize = 13.5.sp, color = archiveColors.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(archiveColors.glassBg)
                                .border(0.8.dp, archiveColors.outline, RoundedCornerShape(999.dp))
                                .clickable {
                                    NovelLibraryStore.updateReaderPrefs(context) {
                                        it.copy(fontSizeSp = (it.fontSizeSp - 1f).coerceAtLeast(14f))
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) { Text("A-", fontSize = 13.sp, color = archiveColors.ink) }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(archiveColors.glassBg)
                                .border(0.8.dp, archiveColors.outline, RoundedCornerShape(999.dp))
                                .clickable {
                                    NovelLibraryStore.updateReaderPrefs(context) {
                                        it.copy(fontSizeSp = (it.fontSizeSp + 1f).coerceAtMost(26f))
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) { Text("A+", fontSize = 13.sp, color = archiveColors.ink) }
                    }
                }

                // 纸色选择
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReaderPaperTheme.entries.forEach { theme ->
                        val selected = prefs.paperTheme == theme
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) archiveColors.accent.copy(alpha = 0.16f) else archiveColors.glassBg)
                                .border(
                                    width = if (selected) 1.2.dp else 0.7.dp,
                                    color = if (selected) archiveColors.accent else archiveColors.outline,
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    NovelLibraryStore.updateReaderPrefs(context) { it.copy(paperTheme = theme) }
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = theme.label.take(2),
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) archiveColors.accent else archiveColors.ink,
                            )
                        }
                    }
                }
            }
        }
    }
}
