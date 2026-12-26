package com.anibox.mobile.ui.novel

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 1:1 复刻 `NovelCover`（3dp 硬朗书封圆角 + 真实网络封面加载 + 书脊细光兜底）。
 */
@Composable
fun ArchiveNovelCover(
    book: ArchiveNovel,
    modifier: Modifier = Modifier,
) = ArchiveBookCover(book = book, modifier = modifier)

@Composable
fun ArchiveBookCover(
    book: ArchiveNovel,
    modifier: Modifier = Modifier,
) {
    var bitmap by remember(book.coverUrl) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(book.coverUrl) {
        bitmap = NovelSourceEngine.loadBitmap(book.coverUrl)
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(ArchiveDesign.coverRadius))
            .background(Brush.linearGradient(listOf(book.colors.first, book.colors.second)))
            .border(0.6.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(ArchiveDesign.coverRadius)),
    ) {
        Box(
            modifier = Modifier
                .padding(start = 4.dp)
                .width(1.dp)
                .fillMaxHeight()
                .background(Color.White.copy(alpha = 0.26f)),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = book.genre.take(4),
                fontSize = 8.5.sp,
                color = Color.White.copy(alpha = 0.78f),
                maxLines = 1,
            )
            Text(
                text = book.title,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = book.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * 1:1 复刻 `pages.dart:1785` 的 `NovelRow`：
 * - 上下内边距 13dp + 底部细分隔线
 * - 左侧 56×76dp 封面 + 15dp 间距
 * - 右侧 WK 档案号 + 4dp + 15sp SemiBold 书名 + 7dp + 12sp 作者 + 尾部按钮/箭头
 */
@Composable
fun ArchiveNovelRow(
    book: ArchiveNovel,
    saved: Boolean,
    showBookmarkAction: Boolean = false,
    progressText: String? = null,
    onToggleSave: (() -> Unit)? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberArchiveColors()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .glasmioPressScale(0.985f)
                .clickable(onClick = onClick)
                .padding(vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArchiveBookCover(
                book = book,
                modifier = Modifier
                    .width(56.dp)
                    .height(76.dp),
            )
            Spacer(modifier = Modifier.width(15.dp))
            Column(modifier = Modifier.weight(1f)) {
                ArchiveCode(text = ArchiveDesign.fileCode(book.id))
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = book.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(7.dp))
                Text(
                    text = progressText ?: book.author,
                    fontSize = 12.sp,
                    color = if (progressText != null) colors.accent else colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (showBookmarkAction && onToggleSave != null) {
                ArchiveGlassIconButton(
                    icon = if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                    contentDescription = if (saved) "移出书架" else "加入书架",
                    active = saved,
                    onClick = onToggleSave,
                    modifier = Modifier.size(34.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.muted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        HorizontalDivider(thickness = 0.6.dp, color = colors.divider)
    }
}

/**
 * 1:1 复刻 `book_collection_grid.dart` 的 `BookGridTile`（封面比例 30:41，10dp + 14sp 标题 + 4dp + 12sp 作者）。
 */
@Composable
fun ArchiveBookGridTile(
    book: ArchiveNovel,
    progressText: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberArchiveColors()
    Column(
        modifier = modifier
            .glasmioPressScale(0.96f)
            .clickable(onClick = onClick),
    ) {
        ArchiveBookCover(
            book = book,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(30f / 41f),
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = book.title,
            fontSize = 14.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = progressText ?: book.author,
            fontSize = 12.sp,
            color = if (progressText != null) colors.accent else colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 档案风格选项弹窗（用于榜单/分类/筛选/视图模式切换，零黑块、纸张典藏质感）。
 */
@Composable
fun <T> ArchiveOptionDialog(
    title: String,
    code: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = rememberArchiveColors()
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(colors.raised)
                .border(0.8.dp, colors.outline, RoundedCornerShape(16.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ArchiveSection(title = title, code = code)
            Spacer(modifier = Modifier.height(4.dp))
            options.forEach { (value, label) ->
                val isSelected = value == selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isSelected) colors.accent.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable {
                            onSelect(value)
                            onDismiss()
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = label,
                        fontSize = 14.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) colors.accent else colors.ink,
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}
