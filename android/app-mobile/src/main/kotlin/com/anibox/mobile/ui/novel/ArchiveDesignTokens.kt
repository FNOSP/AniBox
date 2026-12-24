package com.anibox.mobile.ui.novel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.R
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 1:1 复刻 Wenku8_Flutter `archive_design.dart` 与 `app_palette.dart` 视觉 Token。
 */
object ArchiveDesign {
    val background = Color(0xFFF4F3EF)
    val surface = Color(0xFFFDFCFA)
    val milk = Color(0xFFFEFDF8)
    val seed = Color(0xFF607D71)

    val darkBackground = Color(0xFF191919)
    val darkSurface = Color(0xFF242424)
    val darkRaised = Color(0xFF2D2D2D)
    val darkRaisedHigh = Color(0xFF3A3A3A)
    val darkOutline = Color(0xFF3C3C3C)
    val darkInk = Color(0xFFF2F2F2)
    val darkMuted = Color(0xFFB7B7B7)

    val lightInk = Color(0xFF1C1D1B)
    val lightMuted = Color(0xFF5D615E)
    val lightOutline = Color(0x1F1C1D1B)

    val panelRadius = 4.dp
    val coverRadius = 3.dp

    fun fileCode(id: Int): String = "WK-${id.toString().padLeft(5, '0')}"

    private fun String.padLeft(length: Int, ch: Char): String =
        if (this.length >= length) this else ch.toString().repeat(length - this.length) + this
}

data class ArchiveColors(
    val isDark: Boolean,
    val pageStart: Color,
    val pageEnd: Color,
    val surface: Color,
    val raised: Color,
    val ink: Color,
    val muted: Color,
    val outline: Color,
    val divider: Color,
    val accent: Color,
    val glassBg: Color,
)

@Composable
fun rememberArchiveColors(): ArchiveColors {
    val p = AniBoxColors.palette
    return remember(p) {
        if (p.isDark) {
            ArchiveColors(
                isDark = true,
                pageStart = p.bgTop,
                pageEnd = p.bgBottom,
                surface = p.bg1,
                raised = p.bg2,
                ink = p.text0,
                muted = p.text1,
                outline = p.border,
                divider = p.divider,
                accent = p.accent,
                glassBg = p.glassFill,
            )
        } else {
            ArchiveColors(
                isDark = false,
                pageStart = p.bgTop,
                pageEnd = p.bgBottom,
                surface = p.bg1,
                raised = p.bg2,
                ink = p.text0,
                muted = p.text1,
                outline = p.border,
                divider = p.divider,
                accent = p.primary,
                glassBg = p.glassFill,
            )
        }
    }
}

/**
 * 1:1 复刻 `archive_design.dart` 中的 `ArchiveCode`（等宽档案编号）。
 */
@Composable
fun ArchiveCode(
    text: String,
    color: Color? = null,
    modifier: Modifier = Modifier,
) {
    val colors = rememberArchiveColors()
    Text(
        text = text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        fontFamily = FontFamily.Monospace,
        fontSize = 9.5.sp,
        lineHeight = 13.sp,
        letterSpacing = 1.05.sp,
        fontWeight = FontWeight.Medium,
        color = color ?: colors.muted,
        modifier = modifier,
    )
}

/**
 * 1:1 复刻 `archive_design.dart` 中的 `ArchiveMasthead`（顶栏主标题 + 档案地址）。
 */
@Composable
fun ArchiveMasthead(
    title: String,
    code: String,
    brand: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = rememberArchiveColors()
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (brand) {
            Image(
                painter = painterResource(id = R.mipmap.ic_launcher),
                contentDescription = null,
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(5.dp)),
            )
            Spacer(modifier = Modifier.width(10.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                maxLines = 1,
                fontSize = 23.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.7).sp,
                color = colors.ink,
            )
            ArchiveCode(text = code)
        }
    }
}

/**
 * 1:1 复刻 `archive_design.dart` 中的 `ArchiveSection`（档案编号 + 0.6dp 细线 + 3dp 实心定位方块 + 18sp 粗标题）。
 */
@Composable
fun ArchiveSection(
    title: String,
    code: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
) {
    val colors = rememberArchiveColors()
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArchiveCode(text = code)
            Spacer(modifier = Modifier.width(9.dp))
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                thickness = 0.6.dp,
                color = colors.outline,
            )
            Spacer(modifier = Modifier.width(5.dp))
            Box(
                modifier = Modifier
                    .size(3.dp)
                    .background(colors.ink),
            )
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = title,
            fontSize = 18.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.3).sp,
            color = colors.ink,
        )
        if (subtitle.isNotEmpty()) {
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = subtitle,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = colors.muted,
            )
        }
    }
}

/**
 * 1:1 复刻 `GlassIconButton`（轻薄磨砂圆形图标按钮）。
 */
@Composable
fun ArchiveGlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    active: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = rememberArchiveColors()
    Box(
        modifier = modifier
            .size(38.dp)
            .glasmioPressScale(0.92f)
            .clip(CircleShape)
            .background(if (active) colors.accent.copy(alpha = 0.16f) else colors.glassBg)
            .border(
                width = 0.8.dp,
                color = if (active) colors.accent.copy(alpha = 0.5f) else colors.outline,
                shape = CircleShape,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) colors.accent else colors.ink,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * 1:1 复刻 `BookCollectionRegionToolbar` + `LibraryToolbar`（区块标题 + 分类下拉按钮 + 数量 + 筛选 + 视图切换）。
 */
@Composable
fun ArchiveRegionToolbar(
    title: String,
    category: String,
    count: Int,
    activeFilters: Int = 0,
    onCategory: () -> Unit,
    onFilter: () -> Unit,
    onView: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberArchiveColors()
    Column(modifier = modifier.fillMaxWidth()) {
        ArchiveSection(
            title = title,
            code = "COLLECTION / REGION",
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier
                        .glasmioPressScale(0.97f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(colors.glassBg)
                        .border(0.8.dp, colors.outline, RoundedCornerShape(999.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onCategory,
                        )
                        .padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        tint = colors.ink,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = category,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colors.muted,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Text(
                text = if (activeFilters > 0) "筛选 $count 本" else "$count 本",
                fontSize = 12.sp,
                color = colors.muted,
            )
            Spacer(modifier = Modifier.width(8.dp))
            ArchiveGlassIconButton(
                icon = Icons.Rounded.FilterList,
                contentDescription = "筛选",
                active = activeFilters > 0,
                onClick = onFilter,
            )
            Spacer(modifier = Modifier.width(6.dp))
            ArchiveGlassIconButton(
                icon = Icons.Rounded.ViewAgenda,
                contentDescription = "视图",
                onClick = onView,
            )
        }
    }
}

/**
 * 1:1 复刻 Wenku8_Flutter `archive_design.dart:332-409 ArchiveBackdrop`：
 * 顶部 240dp 区域的两片极淡斜切磨砂平面 + 48dp 工程坐标方格纸 + 左右 24dp 十字准星。
 */
@Composable
fun ArchiveBackdrop(
    modifier: Modifier = Modifier,
) {
    val colors = rememberArchiveColors()
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val density = LocalDensity.current
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(statusTopDp + 340.dp),
    ) {
        val top = with(density) { statusTopDp.toPx() }
        val bottom = size.height
        val dark = colors.isDark
        val filmBase = Color.White

        val plane1 = Path().apply {
            moveTo(size.width * 0.42f, top)
            lineTo(size.width, top)
            lineTo(size.width, bottom * 0.82f)
            lineTo(size.width * 0.78f, bottom * 0.82f)
            close()
        }
        drawPath(plane1, color = filmBase.copy(alpha = if (dark) 0.018f else 0.42f))

        val plane2 = Path().apply {
            moveTo(size.width * 0.60f, top + with(density) { 18.dp.toPx() })
            lineTo(size.width, top + with(density) { 18.dp.toPx() })
            lineTo(size.width, bottom)
            lineTo(size.width * 0.92f, bottom)
            close()
        }
        drawPath(plane2, color = filmBase.copy(alpha = if (dark) 0.012f else 0.28f))

        val step = with(density) { 48.dp.toPx() }
        val margin = with(density) { 24.dp.toPx() }
        val stroke = with(density) { 0.6.dp.toPx() }
        val gridColor = colors.ink.copy(alpha = if (dark) 0.05f else 0.045f)

        var x = margin
        while (x < size.width) {
            drawLine(gridColor, Offset(x, 0f), Offset(x, bottom), strokeWidth = stroke)
            x += step
        }
        var y = top + with(density) { 4.dp.toPx() }
        while (y < bottom) {
            drawLine(gridColor, Offset(margin, y), Offset(size.width - margin, y), strokeWidth = stroke)
            y += step
        }

        // 左右 24dp 处 `+` 十字准星
        val crossColor = colors.ink.copy(alpha = 0.15f)
        val crossY = top + with(density) { 60.dp.toPx() }
        val arm = with(density) { 3.dp.toPx() }
        for (cx in listOf(margin, size.width - margin)) {
            drawLine(crossColor, Offset(cx - arm, crossY), Offset(cx + arm, crossY), strokeWidth = stroke)
            drawLine(crossColor, Offset(cx, crossY - arm), Offset(cx, crossY + arm), strokeWidth = stroke)
        }
    }
}

/**
 * 1:1 复刻 Wenku8_Flutter `library_toolbar.dart`（无大标题的发现页极简工具栏：左侧分类名 + 数量 + 筛选/视图图标）。
 */
@Composable
fun ArchiveLibraryToolbar(
    category: String,
    count: Int,
    activeFilters: Int = 0,
    onCategory: () -> Unit,
    onFilter: () -> Unit,
    onView: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = rememberArchiveColors()
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .glasmioPressScale(0.97f)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onCategory,
                )
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = category,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = colors.muted,
                modifier = Modifier.size(16.dp),
            )
        }

        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = if (activeFilters > 0) "筛选 $count 本" else "$count 本",
            fontSize = 12.sp,
            color = colors.muted,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onFilter,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = "筛选与榜单",
                tint = if (activeFilters > 0) colors.accent else colors.ink,
                modifier = Modifier.size(18.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onView,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.ViewAgenda,
                contentDescription = "视图切换",
                tint = colors.ink,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}
