package com.anibox.mobile.ui.novel

import android.app.Activity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 1:1 复刻 Wenku8_Flutter `ReaderPage` 沉浸式轻小说正文阅读器：
 * - 全套 `NovelMotion` / `ReaderChromeLayer` / `ReaderPageTurnHost`（6 种翻页动效 + 3 档速度）
 * - 上下滚动模式 + 横排分页翻页模式
 * - 顶部悬浮玻璃条 + 底部双层液态玻璃控制区（进度条胶囊 + 6 键主 Dock：目录 / 书签 / 外观 / 操作 / 查找 / 夜读）
 * - 三区点击翻页（常规 / 右手 / 左手 / 两侧皆下一页）+ 水平拖拽翻页 + 自动匀速滚动
 * - 重复章节标题检测（`reader_chapter_heading.dart`）、章内搜索高亮、实时时间电量状态栏、插图全屏查看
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
    val appDark = isSystemInDarkTheme()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    LaunchedEffect(Unit) {
        WenkuReaderStore.ensureLoaded(context)
    }

    val readerPrefs by WenkuReaderStore.prefs.collectAsState()
    val allBookmarks by WenkuReaderStore.bookmarks.collectAsState()
    val bookBookmarks = remember(allBookmarks, book.id) { allBookmarks.filter { it.bookId == book.id } }
    val sourceState by NovelSourceEngine.state.collectAsState()

    val flatChapters = remember(volumes) { volumes.flatMap { it.chapters } }
    var chapterIndex by remember(book.id, initialChapterIndex) {
        mutableIntStateOf(initialChapterIndex.coerceIn(0, (flatChapters.size - 1).coerceAtLeast(0)))
    }
    var content by remember { mutableStateOf<NovelChapterContent?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var showChrome by remember { mutableStateOf(false) }
    var showCatalogue by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showAppearance by remember { mutableStateOf(false) }
    var showOperations by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var findMatchIdx by remember { mutableIntStateOf(0) }
    var fullscreenImageUrl by remember { mutableStateOf<String?>(null) }

    // 分页状态（横排翻页模式）
    var pageIndex by remember(chapterIndex) { mutableIntStateOf(0) }
    var pageTurnDirection by remember { mutableIntStateOf(1) }

    // 自动滚动状态
    var autoScrolling by remember { mutableStateOf(false) }
    var autoScrollPaused by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    // 1:1 复刻 `reader_preferences.dart` 配色公式
    val isDarkPaper = readerPrefs.isDarkPaper(appDark)
    val paperBg = readerPrefs.background(appDark)
    val articleInk = readerPrefs.foreground(appDark)
    val controlInk = readerPrefs.controlForeground(appDark)
    val mutedInk = readerPrefs.raisedSurface(appDark, 0.58f)
    val surfaceRaised = readerPrefs.raisedSurface(appDark, if (isDarkPaper) 0.12f else 0.08f)
    val borderColor = readerPrefs.raisedSurface(appDark, 0.18f)
    val glassBg = readerPrefs.glassTint(appDark)

    // 隐藏系统状态栏联动（1:1 对齐 `hideSystemStatus`）
    DisposableEffect(readerPrefs.hideSystemStatus, showChrome) {
        val window = (context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (readerPrefs.hideSystemStatus && !showChrome) {
                controller.hide(WindowInsetsCompat.Type.statusBars())
            } else {
                controller.show(WindowInsetsCompat.Type.statusBars())
            }
        }
        onDispose {
            controller?.show(WindowInsetsCompat.Type.statusBars())
        }
    }

    val currentChapter = flatChapters.getOrNull(chapterIndex)

    fun loadChapter(idx: Int, jumpToLastPage: Boolean = false) {
        val ch = flatChapters.getOrNull(idx)
        if (ch == null) {
            loading = false
            errorMsg = "未找到对应章节"
            return
        }
        scope.launch {
            loading = true
            errorMsg = null
            autoScrolling = false
            autoScrollPaused = false
            try {
                NovelSourceEngine.fetchChapterContent(sourceState.activeSource, book, ch)
                    .onSuccess { loaded ->
                        content = loaded
                        pageIndex = if (jumpToLastPage) Int.MAX_VALUE else 0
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

    LaunchedEffect(content, loading) {
        if (!loading && content != null && !readerPrefs.mode.paginated) {
            listState.scrollToItem(0)
        }
    }

    // 1:1 复刻 `reader_chapter_heading.dart` 去重逻辑
    val hasLeadingTitle = remember(content, currentChapter?.title) {
        val paragraphs = content?.paragraphs.orEmpty()
        val wanted = (currentChapter?.title ?: "").replace(Regex("[\\s\u00a0\u3000\ufeff]+"), " ").trim().lowercase()
        val firstNonEmpty = paragraphs.firstOrNull { it.isNotBlank() }
            ?.replace(Regex("[\\s\u00a0\u3000\ufeff]+"), " ")
            ?.trim()
            ?.lowercase()
        wanted.isNotEmpty() && firstNonEmpty == wanted
    }

    // 章内查找匹配段索引
    val findMatches = remember(content, findQuery) {
        val q = findQuery.trim()
        if (q.isEmpty()) emptyList()
        else content?.paragraphs.orEmpty().mapIndexedNotNull { idx, p ->
            if (p.contains(q, ignoreCase = true)) idx else null
        }
    }
    LaunchedEffect(findMatches) {
        findMatchIdx = 0
    }

    // 自动匀速滚动协程（滚动模式）
    LaunchedEffect(autoScrolling, readerPrefs.autoScrollSpeed, readerPrefs.mode, loading) {
        if (!autoScrolling || loading || readerPrefs.mode.paginated) return@LaunchedEffect
        val pxPerFrame = with(density) { readerPrefs.autoScrollSpeed.dp.toPx() } / 60f
        while (autoScrolling) {
            val consumed = listState.scrollBy(pxPerFrame)
            if (consumed < 0.1f && !listState.canScrollForward) {
                autoScrolling = false
                if (chapterIndex + 1 < flatChapters.size) {
                    chapterIndex++
                }
                break
            }
            delay(16L)
        }
    }

    val scrollProgress by remember {
        derivedStateOf {
            val total = (content?.paragraphs?.size ?: 0).coerceAtLeast(1)
            (listState.firstVisibleItemIndex.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(paperBg),
    ) {
        val viewportWidthDp = maxWidth.value
        val viewportHeightDp = maxHeight.value

        // 横排分页切分（按视口宽高、字号、行距、页边距与段距动态分页）
        val pages = remember(
            content,
            viewportWidthDp,
            viewportHeightDp,
            readerPrefs.fontSizePt,
            readerPrefs.lineHeight,
            readerPrefs.marginLeft,
            readerPrefs.marginRight,
            readerPrefs.marginTop,
            readerPrefs.marginBottom,
            readerPrefs.paragraphGap,
            readerPrefs.indent,
        ) {
            paginateParagraphs(
                paragraphs = content?.paragraphs.orEmpty(),
                viewportWidthDp = viewportWidthDp,
                viewportHeightDp = viewportHeightDp,
                prefs = readerPrefs,
            )
        }

        val clampedPageIndex = pageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        LaunchedEffect(pages.size, pageIndex) {
            if (pageIndex > (pages.size - 1).coerceAtLeast(0)) {
                pageIndex = (pages.size - 1).coerceAtLeast(0)
            }
        }

        // 自动翻页协程（分页模式）
        LaunchedEffect(autoScrolling, readerPrefs.autoScrollSpeed, readerPrefs.mode, clampedPageIndex, pages.size, loading) {
            if (!autoScrolling || loading || !readerPrefs.mode.paginated) return@LaunchedEffect
            val waitMs = ((100f - readerPrefs.autoScrollSpeed).coerceIn(12f, 90f) * 140L).toLong()
            delay(waitMs)
            if (!autoScrolling) return@LaunchedEffect
            if (clampedPageIndex + 1 < pages.size) {
                pageTurnDirection = 1
                pageIndex = clampedPageIndex + 1
            } else if (chapterIndex + 1 < flatChapters.size) {
                pageTurnDirection = 1
                chapterIndex++
            } else {
                autoScrolling = false
            }
        }

        fun turnNextPage() {
            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
            if (readerPrefs.mode.paginated) {
                if (clampedPageIndex + 1 < pages.size) {
                    pageTurnDirection = 1
                    pageIndex = clampedPageIndex + 1
                } else if (chapterIndex + 1 < flatChapters.size) {
                    pageTurnDirection = 1
                    chapterIndex++
                }
            } else {
                scope.launch {
                    val step = with(density) { (viewportHeightDp * 0.82f).dp.toPx() }
                    listState.scrollBy(step)
                }
            }
        }

        fun turnPrevPage() {
            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
            if (readerPrefs.mode.paginated) {
                if (clampedPageIndex > 0) {
                    pageTurnDirection = -1
                    pageIndex = clampedPageIndex - 1
                } else if (chapterIndex > 0) {
                    pageTurnDirection = -1
                    chapterIndex--
                    loadChapter(chapterIndex, jumpToLastPage = true)
                }
            } else {
                scope.launch {
                    val step = with(density) { (viewportHeightDp * 0.82f).dp.toPx() }
                    listState.scrollBy(-step)
                }
            }
        }

        fun handleTapAt(xRatio: Float) {
            if (autoScrolling) {
                autoScrolling = false
                autoScrollPaused = true
                showChrome = true
                return
            }
            if (showChrome) {
                showChrome = false
                return
            }
            if (!readerPrefs.tapPaging) {
                showChrome = true
                return
            }
            // 1:1 对齐 `ReaderTapLayout`（常规 / 右手 / 左手）与 `tapBothSidesNext`
            val action = when (readerPrefs.tapLayout) {
                ReaderTapLayout.STANDARD -> when {
                    xRatio < 0.30f -> if (readerPrefs.tapBothSidesNext) "next" else "prev"
                    xRatio > 0.70f -> "next"
                    else -> "chrome"
                }
                ReaderTapLayout.RIGHT_HAND -> when {
                    xRatio < 0.25f -> "chrome"
                    xRatio < 0.45f -> if (readerPrefs.tapBothSidesNext) "next" else "prev"
                    else -> "next"
                }
                ReaderTapLayout.LEFT_HAND -> when {
                    xRatio > 0.75f -> "chrome"
                    xRatio > 0.55f -> if (readerPrefs.tapBothSidesNext) "next" else "prev"
                    else -> "next"
                }
            }
            when (action) {
                "prev" -> turnPrevPage()
                "next" -> turnNextPage()
                else -> {
                    AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                    showChrome = !showChrome
                }
            }
        }

        val activeProgressFraction = if (readerPrefs.mode.paginated) {
            if (pages.size <= 1) 1f else clampedPageIndex.toFloat() / (pages.size - 1).toFloat()
        } else {
            scrollProgress
        }

        val progressStatusText = if (readerPrefs.mode.paginated) {
            "${clampedPageIndex + 1}/${pages.size.coerceAtLeast(1)}"
        } else {
            "${(activeProgressFraction * 100f).roundToInt()}%"
        }

        // 1. 正文区（加载态 / 错误态 / 滚动或分页正文）
        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = controlInk,
                    )
                    Text(
                        text = currentChapter?.title ?: "正在加载正文",
                        fontSize = 13.sp,
                        color = mutedInk,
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
                    Text(errorMsg.orEmpty(), fontSize = 14.sp, color = mutedInk)
                    JellyTapSurface(onClick = { loadChapter(chapterIndex) }) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(surfaceRaised)
                                .border(0.8.dp, borderColor, RoundedCornerShape(999.dp))
                                .padding(horizontal = 18.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = controlInk, modifier = Modifier.size(16.dp))
                            Text("重新加载", fontSize = 13.sp, color = controlInk)
                        }
                    }
                }
            }
        } else {
            val data = content
            val dragModifier = if (readerPrefs.mode.paginated) {
                var dragSum by remember { mutableFloatStateOf(0f) }
                Modifier.pointerInput(clampedPageIndex, pages.size, chapterIndex) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragSum = 0f },
                        onHorizontalDrag = { _, dragAmount -> dragSum += dragAmount },
                        onDragEnd = {
                            if (dragSum < -56f) turnNextPage()
                            else if (dragSum > 56f) turnPrevPage()
                            dragSum = 0f
                        },
                    )
                }
            } else {
                Modifier
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(readerPrefs.tapPaging, readerPrefs.tapLayout, readerPrefs.tapBothSidesNext, showChrome, autoScrolling) {
                        detectTapGestures { offset ->
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            handleTapAt(offset.x / w)
                        }
                    }
                    .then(dragModifier),
            ) {
                if (readerPrefs.mode.paginated) {
                    // 横排分页模式 + 全套 6 种翻页动效
                    ReaderPageTurnHost(
                        pageIndex = clampedPageIndex,
                        direction = pageTurnDirection,
                        effect = readerPrefs.pageEffect,
                        speed = readerPrefs.pageSpeed,
                        paperColor = paperBg,
                    ) { pIdx, staggerProgress, isOutgoing ->
                        val pageParas = pages.getOrNull(pIdx).orEmpty()
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .padding(
                                    start = readerPrefs.marginLeft.dp,
                                    end = readerPrefs.marginRight.dp,
                                    top = (readerPrefs.marginTop + 26f).dp,
                                    bottom = (readerPrefs.marginBottom + 28f).dp,
                                ),
                        ) {
                            if (pIdx == 0 && !hasLeadingTitle) {
                                Text(
                                    text = data?.title ?: currentChapter?.title.orEmpty(),
                                    fontSize = (readerPrefs.fontSizePt + 4f).sp,
                                    lineHeight = ((readerPrefs.fontSizePt + 4f) * 1.35f).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = articleInk,
                                    modifier = Modifier.padding(bottom = 18.dp),
                                )
                            }
                            pageParas.forEachIndexed { idx, para ->
                                val shiftFrac = if (readerPrefs.pageEffect == ReaderPageEffect.STAGGERED) {
                                    staggeredParagraphShiftFraction(
                                        index = idx,
                                        count = pageParas.size,
                                        progress = staggerProgress,
                                        outgoing = isOutgoing,
                                        direction = pageTurnDirection,
                                    )
                                } else 0f
                                ReaderParagraphText(
                                    text = para,
                                    prefs = readerPrefs,
                                    inkColor = articleInk,
                                    highlightQuery = if (showFind) findQuery else "",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .graphicsLayer {
                                            if (shiftFrac != 0f) translationX = size.width * shiftFrac
                                        }
                                        .padding(bottom = readerPrefs.paragraphGap.dp),
                                )
                            }
                        }
                    }
                } else {
                    // 上下滚动模式
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding(),
                        contentPadding = PaddingValues(
                            start = readerPrefs.marginLeft.dp,
                            end = readerPrefs.marginRight.dp,
                            top = (readerPrefs.marginTop + 32f).dp,
                            bottom = (readerPrefs.marginBottom + 76f).dp,
                        ),
                    ) {
                        if (!hasLeadingTitle) {
                            item(key = "reader_chapter_title") {
                                ArchiveRevealBox(visible = true, travelY = (-6).dp) {
                                    Text(
                                        text = data?.title ?: currentChapter?.title.orEmpty(),
                                        fontSize = (readerPrefs.fontSizePt + 4f).sp,
                                        lineHeight = ((readerPrefs.fontSizePt + 4f) * 1.35f).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = articleInk,
                                        modifier = Modifier.padding(bottom = 22.dp),
                                    )
                                }
                            }
                        }

                        itemsIndexed(
                            items = data?.paragraphs.orEmpty(),
                            key = { idx, _ -> "p_${chapterIndex}_$idx" },
                        ) { _, paragraph ->
                            ReaderParagraphText(
                                text = paragraph,
                                prefs = readerPrefs,
                                inkColor = articleInk,
                                highlightQuery = if (showFind) findQuery else "",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = readerPrefs.paragraphGap.dp),
                            )
                        }

                        itemsIndexed(
                            items = data?.images.orEmpty(),
                            key = { idx, url -> "img_${idx}_$url" },
                        ) { _, imgUrl ->
                            ReaderIllustrationCard(
                                url = imgUrl,
                                borderColor = borderColor,
                                mutedColor = mutedInk,
                                onClick = { fullscreenImageUrl = imgUrl },
                            )
                        }

                        item(key = "reader_chapter_footer") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 24.dp, bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (chapterIndex > 0) {
                                    JellyTapSurface(
                                        onClick = { chapterIndex-- },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(surfaceRaised)
                                                .border(0.8.dp, borderColor, RoundedCornerShape(14.dp))
                                                .padding(vertical = 13.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text("上一章", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = controlInk)
                                        }
                                    }
                                }
                                if (chapterIndex + 1 < flatChapters.size) {
                                    JellyTapSurface(
                                        onClick = { chapterIndex++ },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(controlInk)
                                                .padding(vertical = 13.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                "下一章",
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = paperBg,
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

        // 2. 阅读底部极简状态栏（时间 / 电量 / 章名 / 进度，控制栏隐藏时显示）
        if (readerPrefs.showStatusInfo && !showChrome && !loading) {
            ReaderStatusFooterBar(
                chapterTitle = currentChapter?.title.orEmpty(),
                chapterNumber = chapterIndex + 1,
                progressText = progressStatusText,
                inkColor = articleInk,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding(),
            )
        }

        // 3. 顶部悬浮液态玻璃条
        ReaderTopGlassBar(
            visible = showChrome && !showFind,
            bookTitle = book.title,
            chapterTitle = currentChapter?.title.orEmpty(),
            glassBg = glassBg,
            borderColor = borderColor,
            inkColor = controlInk,
            mutedColor = mutedInk,
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // 4. 章内查找悬浮条
        if (showFind) {
            ReaderFindBar(
                query = findQuery,
                matchCount = findMatches.size,
                currentMatchIndex = findMatchIdx,
                glassBg = glassBg,
                borderColor = borderColor,
                inkColor = controlInk,
                mutedColor = mutedInk,
                onQueryChange = { findQuery = it },
                onPrevMatch = {
                    if (findMatches.isNotEmpty()) {
                        findMatchIdx = (findMatchIdx - 1 + findMatches.size) % findMatches.size
                        val paraIdx = findMatches[findMatchIdx]
                        if (!readerPrefs.mode.paginated) {
                            scope.launch { listState.animateScrollToItem(paraIdx) }
                        }
                    }
                },
                onNextMatch = {
                    if (findMatches.isNotEmpty()) {
                        findMatchIdx = (findMatchIdx + 1) % findMatches.size
                        val paraIdx = findMatches[findMatchIdx]
                        if (!readerPrefs.mode.paginated) {
                            scope.launch { listState.animateScrollToItem(paraIdx) }
                        }
                    }
                },
                onClose = {
                    showFind = false
                    findQuery = ""
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding(),
            )
        }

        // 5. 底部双层液态玻璃控制区（进度胶囊 + 6 键主 Dock）
        ReaderBottomLiquidDock(
            visible = showChrome,
            chapterLabel = "第${chapterIndex + 1}章",
            progressFraction = activeProgressFraction,
            canPrevious = chapterIndex > 0,
            canNext = chapterIndex + 1 < flatChapters.size,
            isDarkPaper = isDarkPaper,
            autoScrollPaused = autoScrollPaused,
            isPaginated = readerPrefs.mode.paginated,
            glassBg = glassBg,
            borderColor = borderColor,
            inkColor = controlInk,
            mutedColor = mutedInk,
            onPreviousChapter = {
                if (chapterIndex > 0) chapterIndex--
            },
            onNextChapter = {
                if (chapterIndex + 1 < flatChapters.size) chapterIndex++
            },
            onSeekCommit = { frac ->
                if (readerPrefs.mode.paginated) {
                    val target = ((pages.size - 1).coerceAtLeast(0) * frac).roundToInt()
                    pageTurnDirection = if (target >= clampedPageIndex) 1 else -1
                    pageIndex = target
                } else {
                    val total = (content?.paragraphs?.size ?: 1).coerceAtLeast(1)
                    val targetItem = ((total - 1) * frac).roundToInt().coerceIn(0, total - 1)
                    scope.launch { listState.scrollToItem(targetItem) }
                }
            },
            onResumeAutoScroll = {
                autoScrollPaused = false
                autoScrolling = true
                showChrome = false
            },
            onOpenCatalogue = { showCatalogue = true },
            onOpenBookmarks = { showBookmarks = true },
            onOpenAppearance = { showAppearance = true },
            onOpenOperations = { showOperations = true },
            onOpenFind = {
                showChrome = false
                showFind = true
            },
            onToggleNight = {
                AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                WenkuReaderStore.updatePrefs(context) { cur ->
                    val nextPaper = if (cur.isDarkPaper(appDark)) ReaderPaper.MILK else ReaderPaper.NIGHT
                    cur.copy(paper = nextPaper)
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    // ---- 全部功能抽屉 ----

    if (showCatalogue) {
        ReaderCatalogueSheet(
            chapters = flatChapters,
            currentChapterIndex = chapterIndex,
            reversed = readerPrefs.catalogueReversed,
            glassBg = glassBg,
            surfaceRaised = surfaceRaised,
            borderColor = borderColor,
            inkColor = controlInk,
            mutedColor = mutedInk,
            onToggleReversed = {
                WenkuReaderStore.updatePrefs(context) { it.copy(catalogueReversed = !it.catalogueReversed) }
            },
            onSelectChapter = { idx ->
                chapterIndex = idx
                showChrome = false
            },
            onDismiss = { showCatalogue = false },
        )
    }

    if (showAppearance) {
        ReaderAppearanceSheet(
            prefs = readerPrefs,
            isDarkPaper = isDarkPaper,
            glassBg = glassBg,
            surfaceRaised = surfaceRaised,
            borderColor = borderColor,
            inkColor = controlInk,
            mutedColor = mutedInk,
            onUpdatePrefs = { transform -> WenkuReaderStore.updatePrefs(context, transform) },
            onDismiss = { showAppearance = false },
        )
    }

    if (showOperations) {
        ReaderOperationsSheet(
            prefs = readerPrefs,
            autoScrolling = autoScrolling,
            glassBg = glassBg,
            surfaceRaised = surfaceRaised,
            borderColor = borderColor,
            inkColor = controlInk,
            mutedColor = mutedInk,
            onUpdatePrefs = { transform -> WenkuReaderStore.updatePrefs(context, transform) },
            onToggleAutoScroll = {
                autoScrolling = !autoScrolling
                autoScrollPaused = false
                if (autoScrolling) showChrome = false
            },
            onDismiss = { showOperations = false },
        )
    }

    if (showBookmarks) {
        ReaderBookmarksSheet(
            bookmarks = bookBookmarks,
            glassBg = glassBg,
            surfaceRaised = surfaceRaised,
            borderColor = borderColor,
            inkColor = controlInk,
            mutedColor = mutedInk,
            onAddCurrentBookmark = {
                val excerpt = content?.paragraphs?.getOrNull(listState.firstVisibleItemIndex.coerceAtLeast(0))
                    ?: content?.paragraphs?.firstOrNull()
                    ?: ""
                WenkuReaderStore.addBookmark(
                    context = context,
                    bookId = book.id,
                    chapterIndex = chapterIndex,
                    chapterTitle = currentChapter?.title ?: "第${chapterIndex + 1}章",
                    excerpt = excerpt,
                )
            },
            onJumpBookmark = { mark ->
                chapterIndex = mark.chapterIndex.coerceIn(0, (flatChapters.size - 1).coerceAtLeast(0))
                showChrome = false
            },
            onRemoveBookmark = { id -> WenkuReaderStore.removeBookmark(context, id) },
            onDismiss = { showBookmarks = false },
        )
    }

    if (fullscreenImageUrl != null) {
        Dialog(
            onDismissRequest = { fullscreenImageUrl = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.92f))
                    .clickable { fullscreenImageUrl = null },
                contentAlignment = Alignment.Center,
            ) {
                val bmp = rememberNovelBitmap(fullscreenImageUrl)
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "插图全屏",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(16.dp),
                    )
                } else {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
private fun ReaderParagraphText(
    text: String,
    prefs: WenkuReaderPreferences,
    inkColor: Color,
    highlightQuery: String,
    modifier: Modifier = Modifier,
) {
    val display = if (prefs.indent) "\u3000\u3000$text" else text
    val annotated = remember(display, highlightQuery) {
        if (highlightQuery.isBlank()) {
            null
        } else {
            buildAnnotatedString {
                var start = 0
                val lower = display.lowercase()
                val q = highlightQuery.lowercase()
                while (true) {
                    val idx = lower.indexOf(q, start)
                    if (idx < 0) {
                        append(display.substring(start))
                        break
                    }
                    if (idx > start) append(display.substring(start, idx))
                    withStyle(SpanStyle(background = Color(0x66F5B700), fontWeight = FontWeight.Bold)) {
                        append(display.substring(idx, idx + q.length))
                    }
                    start = idx + q.length
                }
            }
        }
    }

    val textAlign = if (prefs.justify) TextAlign.Justify else TextAlign.Start
    if (annotated != null) {
        Text(
            text = annotated,
            fontSize = prefs.fontSizePt.sp,
            lineHeight = (prefs.fontSizePt * prefs.lineHeight).sp,
            letterSpacing = prefs.letterSpacing.sp,
            fontWeight = prefs.textWeight.fontWeight,
            color = inkColor,
            textAlign = textAlign,
            modifier = modifier,
        )
    } else {
        Text(
            text = display,
            fontSize = prefs.fontSizePt.sp,
            lineHeight = (prefs.fontSizePt * prefs.lineHeight).sp,
            letterSpacing = prefs.letterSpacing.sp,
            fontWeight = prefs.textWeight.fontWeight,
            color = inkColor,
            textAlign = textAlign,
            modifier = modifier,
        )
    }
}

@Composable
private fun rememberNovelBitmap(url: String?): android.graphics.Bitmap? {
    var bitmap by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(url) {
        bitmap = if (url.isNullOrBlank()) null else NovelSourceEngine.loadBitmap(url)
    }
    return bitmap
}

@Composable
private fun ReaderIllustrationCard(
    url: String,
    borderColor: Color,
    mutedColor: Color,
    onClick: () -> Unit,
) {
    val bmp = rememberNovelBitmap(url)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.04f))
            .border(0.6.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "章节插图",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 560.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("正在加载插图…", fontSize = 12.sp, color = mutedColor)
            }
        }
    }
}

/**
 * 横排分页切分器：根据视口宽高、字号、行距、页边距与段距把段落切成多页，超长段落按字符预算自动切分。
 */
private fun paginateParagraphs(
    paragraphs: List<String>,
    viewportWidthDp: Float,
    viewportHeightDp: Float,
    prefs: WenkuReaderPreferences,
): List<List<String>> {
    if (paragraphs.isEmpty()) return listOf(emptyList())
    val availW = (viewportWidthDp - prefs.marginLeft - prefs.marginRight).coerceAtLeast(120f)
    val availH = (viewportHeightDp - prefs.marginTop - prefs.marginBottom - 108f).coerceAtLeast(180f)
    val charW = (prefs.fontSizePt + prefs.letterSpacing).coerceAtLeast(8f)
    val charsPerLine = max(8, (availW / charW).toInt())
    val lineH = (prefs.fontSizePt * prefs.lineHeight).coerceAtLeast(16f)

    val pages = mutableListOf<List<String>>()
    var current = mutableListOf<String>()
    var usedH = 44f // 首页给章节标题预留

    fun flush() {
        if (current.isNotEmpty()) {
            pages.add(current)
            current = mutableListOf()
            usedH = 0f
        }
    }

    for (raw in paragraphs) {
        val text = raw.trim()
        if (text.isEmpty()) continue
        val effectiveLen = text.length + if (prefs.indent) 2 else 0
        val lines = max(1, ceil(effectiveLen.toDouble() / charsPerLine.toDouble()).toInt())
        val paraH = lines * lineH + prefs.paragraphGap

        if (paraH > availH) {
            // 超长段按单页可容纳行数拆分
            val maxLinesPerPage = max(3, ((availH - prefs.paragraphGap) / lineH).toInt())
            val maxChars = maxLinesPerPage * charsPerLine
            var offset = 0
            while (offset < text.length) {
                if (usedH > availH * 0.4f) flush()
                val end = (offset + maxChars).coerceAtMost(text.length)
                current.add(text.substring(offset, end))
                flush()
                offset = end
            }
        } else {
            if (usedH + paraH > availH && current.isNotEmpty()) {
                flush()
            }
            current.add(text)
            usedH += paraH
        }
    }
    flush()
    return if (pages.isEmpty()) listOf(emptyList()) else pages
}
