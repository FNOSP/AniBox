package com.anibox.mobile.ui.novel

import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path as NativePath
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMade
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1:1 复刻 Wenku8_Flutter `archive_shelf_geometry.dart`（所有比例常数原样搬运）。
 */
object ArchiveShelfGeometry {
    const val MAX_VIEWPORT_WIDTH = 520f
    const val DEPTH_X = 0.66f
    const val DEPTH_Y = -0.30f
    const val ROW_STEP = 2.5f
    const val WAVE_RADIUS = 1.48f

    fun spineFor(width: Float): Float = (width * 0.043f).coerceIn(14f, 18f)
    fun pitchFor(width: Float): Float = spineFor(width) + 11f
    fun coverFor(width: Float): Float = (width * 0.32f).coerceIn(100f, 128f)
    fun bodyHeight(cover: Float): Float = (cover - 20f) * 166f / 118f + 54f
    fun footprint(spine: Float, cover: Float): Float = spine + cover * DEPTH_X
    fun pullDistance(cover: Float): Float = cover * 0.84f
    fun baseY(cover: Float, height: Float): Float = -cover * DEPTH_Y + height * 0.60f + 12f
    fun rowHeight(cover: Float, height: Float): Float = baseY(cover, height) + height + 60f

    fun railY(distance: Float): Float {
        val d = distance.coerceIn(-7f, 7f)
        return d * ROW_STEP + d * d * 0.45f
    }

    fun weight(distance: Float): Float {
        val d = abs(distance)
        if (d >= WAVE_RADIUS) return 0f
        val v = cos(d / WAVE_RADIUS * (PI / 2.0)).toFloat()
        return v * v
    }

    fun originX(cover: Float, weight: Float): Float {
        val pull = pullDistance(cover) * weight * (1.24f - 0.24f * weight)
        return -pull * DEPTH_X
    }

    fun originY(cover: Float, height: Float, weight: Float): Float {
        val pull = pullDistance(cover) * weight * (1.24f - 0.24f * weight)
        val lift = weight * weight * (3f - 2f * weight)
        return baseY(cover, height) - pull * DEPTH_Y - height * 0.60f * lift
    }
}

/**
 * 1:1 复刻 Wenku8_Flutter `archive_spine_title.dart` 的竖排书脊分段算法：
 * 连续 ASCII 拉丁词保持整体并旋转 90° 竖排，中文字符逐字竖排，最多取 7 段，超出加 `…`。
 */
internal fun archiveSpineRuns(title: String): List<String> {
    val runs = mutableListOf<String>()
    val latin = StringBuilder()
    fun flush() {
        val trimmed = latin.toString().trim()
        if (trimmed.isNotEmpty()) runs.add(trimmed)
        latin.clear()
    }
    for (ch in title) {
        if (ch.code in 0x20..0x7E) {
            latin.append(ch)
        } else {
            flush()
            runs.add(ch.toString())
        }
    }
    flush()
    return runs
}

private fun isAsciiRun(run: String): Boolean = run.isNotEmpty() && run.all { it.code in 0x20..0x7E }

private fun floorMod(a: Int, m: Int): Int {
    if (m <= 0) return 0
    val r = a % m
    return if (r < 0) r + m else r
}

/**
 * 1:1 复刻 Wenku8_Flutter `archive_wave.dart` (`ArchiveFileCarousel` + `ArchiveShelfSceneRender` + `ArchiveBoxDepthRender`)：
 * - 真实三维仿射共顶点立书（正面封面 `scaleX=0.66, skewY=-0.30` + 顶面纸页 + 书脊 `skewY=0.10` + 地面投影）
 * - 连续横向拖拽与惯性波浪抽出，自动弹性吸附到整本，跨档触觉震动
 * - 循环填满左右边缘，还原原项目满屏书列遮挡关系
 * - 底部 17sp 书名 + 作者状态 + `↗` 图标 + `< 01 / 10 >` 极简翻页器
 */
@Composable
fun ArchiveWaveShelf(
    books: List<ArchiveNovel>,
    onOpenBook: (ArchiveNovel) -> Unit,
    repeatFill: Boolean = true,
    showChrome: Boolean = true,
    modifier: Modifier = Modifier,
) {
    if (books.isEmpty()) return
    val colors = rememberArchiveColors()
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val count = books.size
    val latestBooks by rememberUpdatedState(books)
    val latestOnOpenBook by rememberUpdatedState(onOpenBook)
    val focusAnim = remember(count) { Animatable(0f) }
    var lastDetent by remember(count) { mutableIntStateOf(0) }

    val logicalFocus = focusAnim.value
    val activeIndex = floorMod(logicalFocus.roundToInt(), count)
    val activeBook = books[activeIndex]

    LaunchedEffect(logicalFocus.roundToInt()) {
        val crossed = logicalFocus.roundToInt()
        if (crossed != lastDetent) {
            lastDetent = crossed
            AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
        }
    }

    fun animateToIndex(target: Int) {
        val clamped = if (repeatFill || count < 2) target else target.coerceIn(0, count - 1)
        scope.launch {
            focusAnim.animateTo(
                targetValue = clamped.toFloat(),
                animationSpec = spring(
                    dampingRatio = 0.86f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        }
    }

    // 预构建 Android Paint 对象避免每帧分配
    val paints = remember(colors.isDark) { ShelfNativePaints(colors) }

    // 异步加载每本书的真实高清封面 Bitmap，加载完自动刷新 3D 书架贴图
    val coverBitmaps = remember { mutableStateMapOf<Int, Bitmap>() }
    LaunchedEffect(books.map { it.id to it.coverUrl }) {
        books.forEach { book ->
            val url = book.coverUrl
            if (!url.isNullOrBlank() && !coverBitmaps.containsKey(book.id)) {
                launch {
                    val bmp = NovelSourceEngine.loadBitmap(url)
                    if (bmp != null && !bmp.isRecycled) {
                        coverBitmaps[book.id] = bmp
                    }
                }
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val widthDp = min(maxWidth.value, ArchiveShelfGeometry.MAX_VIEWPORT_WIDTH)
        val spineDp = ArchiveShelfGeometry.spineFor(widthDp)
        val pitchDp = ArchiveShelfGeometry.pitchFor(widthDp)
        val coverDp = ArchiveShelfGeometry.coverFor(widthDp)
        val bodyHeightDp = ArchiveShelfGeometry.bodyHeight(coverDp)
        val rowHeightDp = ArchiveShelfGeometry.rowHeight(coverDp, bodyHeightDp)
        val footprintDp = ArchiveShelfGeometry.footprint(spineDp, coverDp)
        val pullDistDp = ArchiveShelfGeometry.pullDistance(coverDp)
        val baseYDp = ArchiveShelfGeometry.baseY(coverDp, bodyHeightDp)

        val dpPx = density.density
        val viewportPx = widthDp * dpPx
        val spinePx = spineDp * dpPx
        val pitchPx = pitchDp * dpPx
        val coverPx = coverDp * dpPx
        val heightPx = bodyHeightDp * dpPx
        val footprintPx = footprintDp * dpPx
        val pullDistPx = pullDistDp * dpPx
        val baseYPx = baseYDp * dpPx

        val edgeSlots = remember(widthDp, spineDp, coverDp, pitchDp) {
            ceil((widthDp / 2f + footprintDp + pullDistDp * ArchiveShelfGeometry.DEPTH_X) / pitchDp).toInt() + 2
        }
        val poolCount = if (count < 2 || !repeatFill) count else count + edgeSlots * 2
        val wrappedFocus = if (count < 2) {
            0f
        } else if (repeatFill) {
            val mod = ((logicalFocus % count) + count) % count
            edgeSlots + mod
        } else {
            logicalFocus.coerceIn(0f, (count - 1).toFloat())
        }

        val startXPx = viewportPx / 2f - footprintPx / 2f + pullDistPx * ArchiveShelfGeometry.DEPTH_X

        Column(
            modifier = Modifier
                .width(widthDp.dp)
                .align(Alignment.Center),
            horizontalAlignment = Alignment.Start,
        ) {
            // 3D 立体波浪书架画布
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(rowHeightDp.dp)
                    .pointerInput(count, repeatFill, pitchPx) {
                        var velocityAccum = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { velocityAccum = 0f },
                            onDragEnd = {
                                val projected = focusAnim.value + velocityAccum * 0.16f
                                val target = projected.roundToInt()
                                animateToIndex(target)
                            },
                            onDragCancel = {
                                animateToIndex(focusAnim.value.roundToInt())
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                val deltaFocus = -dragAmount / pitchPx
                                velocityAccum = velocityAccum * 0.6f + deltaFocus * 4.5f
                                val next = focusAnim.value + deltaFocus
                                val clamped = if (repeatFill || count < 2) {
                                    next
                                } else {
                                    next.coerceIn(0f, (count - 1).toFloat())
                                }
                                scope.launch { focusAnim.snapTo(clamped) }
                            },
                        )
                    }
                    .pointerInput(count, repeatFill, widthDp, spineDp, coverDp, pitchDp, edgeSlots, poolCount) {
                        detectTapGestures { tap ->
                            val curBooks = latestBooks
                            if (curBooks.isEmpty()) return@detectTapGestures
                            val curCount = curBooks.size
                            val curFocus = focusAnim.value
                            val curWrappedFocus = if (curCount < 2) {
                                0f
                            } else if (repeatFill) {
                                val mod = ((curFocus % curCount) + curCount) % curCount
                                edgeSlots + mod
                            } else {
                                curFocus.coerceIn(0f, (curCount - 1).toFloat())
                            }

                            // 从右到左逆序命中检测，与绘制遮挡顺序严格一致
                            val hitSlot = hitTestShelfSlot(
                                tapX = tap.x,
                                tapY = tap.y,
                                poolCount = poolCount,
                                wrappedFocus = curWrappedFocus,
                                startXPx = startXPx,
                                pitchPx = pitchPx,
                                spinePx = spinePx,
                                coverPx = coverPx,
                                heightPx = heightPx,
                                dpPx = dpPx,
                                coverDp = coverDp,
                                bodyHeightDp = bodyHeightDp,
                            )
                            if (hitSlot != null) {
                                val dist = abs(curWrappedFocus - hitSlot)
                                if (dist < 0.25f) {
                                    AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                                    val bookIdx = if (curCount < 2) 0 else if (repeatFill) floorMod(hitSlot - edgeSlots, curCount) else hitSlot.coerceIn(0, curCount - 1)
                                    latestOnOpenBook(curBooks[bookIdx])
                                } else {
                                    val logicalTarget = if (curCount < 2) {
                                        0
                                    } else if (repeatFill) {
                                        (curFocus + (hitSlot - curWrappedFocus)).roundToInt()
                                    } else {
                                        hitSlot.coerceIn(0, curCount - 1)
                                    }
                                    animateToIndex(logicalTarget)
                                }
                            }
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawIntoCanvas { canvas ->
                        val nc = canvas.nativeCanvas
                        nc.save()
                        nc.clipRect(0f, 0f, size.width, size.height)

                        // 计算当前可见槽位
                        val visibleSlots = ArrayList<Int>(24)
                        for (slot in 0 until poolCount) {
                            val d = slot - wrappedFocus
                            val slotX = startXPx + d * pitchPx
                            val w = ArchiveShelfGeometry.weight(d)
                            val ox = ArchiveShelfGeometry.originX(coverDp, w) * dpPx
                            val leftBound = slotX + ox
                            val rightBound = leftBound + footprintPx
                            if (rightBound >= -24f && leftBound <= size.width + 24f) {
                                visibleSlots.add(slot)
                            }
                        }

                        // 1. 先绘制所有可见书本的地面阴影 (_floor)
                        paints.drawAllFloors(
                            nc = nc,
                            visibleSlots = visibleSlots,
                            wrappedFocus = wrappedFocus,
                            startXPx = startXPx,
                            pitchPx = pitchPx,
                            spinePx = spinePx,
                            coverPx = coverPx,
                            baseYPx = baseYPx,
                            heightPx = heightPx,
                            dpPx = dpPx,
                        )

                        // 2. 按 slot 从左到右依次绘制每本 3D 实体书（固定遮挡顺序，绝不破面）
                        for (slot in visibleSlots) {
                            val bookIdx = if (count < 2) 0
                            else if (repeatFill) floorMod(slot - edgeSlots, count)
                            else slot.coerceIn(0, count - 1)
                            val book = books[bookIdx]
                            val number = bookIdx + 1
                            val d = slot - wrappedFocus
                            val slotX = startXPx + d * pitchPx
                            val slotY = ArchiveShelfGeometry.railY(d) * dpPx
                            val w = ArchiveShelfGeometry.weight(d)
                            val ox = ArchiveShelfGeometry.originX(coverDp, w) * dpPx
                            val oy = ArchiveShelfGeometry.originY(coverDp, bodyHeightDp, w) * dpPx

                            paints.drawBookVolume(
                                nc = nc,
                                book = book,
                                number = number,
                                showChrome = showChrome,
                                slotX = slotX,
                                slotY = slotY,
                                originX = ox,
                                originY = oy,
                                spinePx = spinePx,
                                coverPx = coverPx,
                                heightPx = heightPx,
                                dpPx = dpPx,
                                coverBitmap = coverBitmaps[book.id],
                            )
                        }

                        nc.restore()
                    }
                }
            }

            // 下方焦点书信息区（1:1 复刻 archive_wave.dart:335-420）
            if (showChrome) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            AniBoxHaptics.trigger(context, HapticEvent.TAP, view)
                            onOpenBook(activeBook)
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeBook.title,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 17.sp,
                            lineHeight = 23.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.ink,
                        )
                        Text(
                            text = "${activeBook.author}  ${if (activeBook.isComplete) "已完结" else "连载中"}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = colors.muted,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.CallMade,
                        contentDescription = "打开书籍",
                        tint = colors.ink,
                        modifier = Modifier.size(20.dp),
                    )
                }

                // 极简右下角分页控制（<  01 / 10  >）
                if (count > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End,
                    ) {
                        val canPrev = repeatFill || activeIndex > 0
                        val canNext = repeatFill || activeIndex < count - 1
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clickable(
                                    enabled = canPrev,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    animateToIndex(focusAnim.value.roundToInt() - 1)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ChevronLeft,
                                contentDescription = "上一份档案",
                                tint = if (canPrev) colors.ink else colors.muted.copy(alpha = 0.35f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        ArchiveCode(
                            text = "${(activeIndex + 1).toString().padStart(2, '0')} / ${count.toString().padStart(2, '0')}",
                            color = colors.muted,
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clickable(
                                    enabled = canNext,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    animateToIndex(focusAnim.value.roundToInt() + 1)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = "下一份档案",
                                tint = if (canNext) colors.ink else colors.muted.copy(alpha = 0.35f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun hitTestShelfSlot(
    tapX: Float,
    tapY: Float,
    poolCount: Int,
    wrappedFocus: Float,
    startXPx: Float,
    pitchPx: Float,
    spinePx: Float,
    coverPx: Float,
    heightPx: Float,
    dpPx: Float,
    coverDp: Float,
    bodyHeightDp: Float,
): Int? {
    val inv = Matrix()
    val m = Matrix()
    val pt = FloatArray(2)
    for (slot in (poolCount - 1) downTo 0) {
        val d = slot - wrappedFocus
        val slotX = startXPx + d * pitchPx
        val slotY = ArchiveShelfGeometry.railY(d) * dpPx
        val w = ArchiveShelfGeometry.weight(d)
        val ox = ArchiveShelfGeometry.originX(coverDp, w) * dpPx
        val oy = ArchiveShelfGeometry.originY(coverDp, bodyHeightDp, w) * dpPx

        val lx = tapX - slotX
        val ly = tapY - slotY

        // 书脊面命中
        m.setValues(
            floatArrayOf(
                1f, 0f, ox,
                0.10f, 1f, oy,
                0f, 0f, 1f,
            ),
        )
        if (m.invert(inv)) {
            pt[0] = lx; pt[1] = ly
            inv.mapPoints(pt)
            if (pt[0] in 0f..spinePx && pt[1] in 0f..heightPx) return slot
        }

        // 正面封面面命中
        m.setValues(
            floatArrayOf(
                ArchiveShelfGeometry.DEPTH_X, 0f, ox + spinePx,
                ArchiveShelfGeometry.DEPTH_Y, 1f, oy + spinePx * 0.10f,
                0f, 0f, 1f,
            ),
        )
        if (m.invert(inv)) {
            pt[0] = lx; pt[1] = ly
            inv.mapPoints(pt)
            if (pt[0] in 0f..coverPx && pt[1] in 0f..heightPx) return slot
        }
    }
    return null
}

/**
 * 1:1 复刻 `ArchiveBoxDepthRender` + `ArchiveShelfSceneRender._floor` 的原生 Canvas 渲染器。
 */
private class ShelfNativePaints(private val colors: ArchiveColors) {
    private val isDark = colors.isDark
    private val spineFillColor = if (isDark) Color(0xFF1F2D46).toArgb() else Color(0xFFF2F6FC).toArgb()
    private val coverFillColor = if (isDark) Color(0xFF172236).toArgb() else Color(0xFFFFFFFF).toArgb()
    private val borderColor = if (isDark) Color(0x38FFFFFF).toArgb() else Color(0x24151B26).toArgb()
    private val inkColor = colors.ink.toArgb()
    private val mutedColor = colors.muted.toArgb()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = borderColor
    }
    private val capFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val capStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = (if (isDark) Color(0x38FFFFFF) else Color(0x303E63DD)).toArgb()
    }
    private val floorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val codeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        color = mutedColor
        letterSpacing = 0.09f
    }
    private val spineTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = inkColor
        textAlign = Paint.Align.CENTER
    }
    private val holeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = mutedColor
    }
    private val coverArtTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = Color.White.toArgb()
    }
    private val coverArtSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        color = Color(0xCCFFFFFF).toArgb()
    }

    private val matrix = Matrix()
    private val path = NativePath()
    private val rect = RectF()

    fun drawAllFloors(
        nc: NativeCanvas,
        visibleSlots: List<Int>,
        wrappedFocus: Float,
        startXPx: Float,
        pitchPx: Float,
        spinePx: Float,
        coverPx: Float,
        baseYPx: Float,
        heightPx: Float,
        dpPx: Float,
    ) {
        val dx = coverPx * ArchiveShelfGeometry.DEPTH_X
        val dy = coverPx * ArchiveShelfGeometry.DEPTH_Y
        val tailX = -10f * dpPx
        val tailY = 10f * dpPx
        val frontX = spinePx
        val frontY = 1.4f * dpPx

        path.reset()
        path.moveTo(0f, 0f)
        path.lineTo(frontX, frontY)
        path.lineTo(frontX + dx, frontY + dy)
        path.lineTo(dx, dy)
        path.lineTo(dx + tailX, dy + tailY)
        path.lineTo(tailX, tailY)
        path.close()

        val ink = if (isDark) Color(0xFF9DB4E0) else Color(0xFF3E527A)
        path.computeBounds(rect, true)
        floorPaint.shader = LinearGradient(
            rect.right, rect.top, rect.left, rect.bottom,
            ink.copy(alpha = if (isDark) 0.14f else 0.10f).toArgb(),
            ink.copy(alpha = 0f).toArgb(),
            Shader.TileMode.CLAMP,
        )

        for (slot in visibleSlots) {
            val d = slot - wrappedFocus
            val slotX = startXPx + d * pitchPx
            val slotY = ArchiveShelfGeometry.railY(d) * dpPx
            nc.save()
            nc.translate(slotX, slotY + baseYPx + heightPx)
            nc.drawPath(path, floorPaint)
            nc.restore()
        }
    }

    fun drawBookVolume(
        nc: NativeCanvas,
        book: ArchiveNovel,
        number: Int,
        showChrome: Boolean,
        slotX: Float,
        slotY: Float,
        originX: Float,
        originY: Float,
        spinePx: Float,
        coverPx: Float,
        heightPx: Float,
        dpPx: Float,
        coverBitmap: Bitmap?,
    ) {
        nc.save()
        nc.translate(slotX, slotY)

        // 1. 正面封面面 (_coverTransform)
        nc.save()
        matrix.setValues(
            floatArrayOf(
                ArchiveShelfGeometry.DEPTH_X, 0f, originX + spinePx,
                ArchiveShelfGeometry.DEPTH_Y, 1f, originY + spinePx * 0.10f,
                0f, 0f, 1f,
            ),
        )
        nc.concat(matrix)
        drawCoverFace(nc, book, number, showChrome, coverPx, heightPx, dpPx, coverBitmap)
        nc.restore()

        // 2. 顶面 (_topPath)
        val frontX = spinePx
        val frontY = spinePx * 0.10f
        val depthX = coverPx * ArchiveShelfGeometry.DEPTH_X
        val depthY = coverPx * ArchiveShelfGeometry.DEPTH_Y
        path.reset()
        path.moveTo(originX, originY)
        path.lineTo(originX + frontX, originY + frontY)
        path.lineTo(originX + frontX + depthX, originY + frontY + depthY)
        path.lineTo(originX + depthX, originY + depthY)
        path.close()
        path.computeBounds(rect, true)
        capFillPaint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            (if (isDark) Color(0xFF2B3D5E) else Color(0xFFDDE7F6)).toArgb(),
            (if (isDark) Color(0xFF1F2D46) else Color(0xFFFFFFFF)).toArgb(),
            Shader.TileMode.CLAMP,
        )
        capStrokePaint.strokeWidth = 0.5f * dpPx
        nc.drawPath(path, capFillPaint)
        nc.drawPath(path, capStrokePaint)

        // 3. 书脊面 (_base)
        nc.save()
        matrix.setValues(
            floatArrayOf(
                1f, 0f, originX,
                0.10f, 1f, originY,
                0f, 0f, 1f,
            ),
        )
        nc.concat(matrix)
        drawSpineFace(nc, book, number, spinePx, heightPx, dpPx)
        nc.restore()

        nc.restore()
    }

    private fun drawCoverFace(
        nc: NativeCanvas,
        book: ArchiveNovel,
        number: Int,
        showChrome: Boolean,
        coverPx: Float,
        heightPx: Float,
        dpPx: Float,
        coverBitmap: Bitmap?,
    ) {
        // 纸质正面底板
        fillPaint.shader = null
        fillPaint.color = coverFillColor
        nc.drawRect(0f, 0f, coverPx, heightPx, fillPaint)

        // 外框细线
        strokePaint.strokeWidth = 0.7f * dpPx
        nc.drawRect(0f, 0f, coverPx, heightPx, strokePaint)

        val padH = 10f * dpPx
        val padTop = 9f * dpPx
        val padBottom = 8f * dpPx

        // 左上角 NO.001
        codeTextPaint.textSize = 9.5f * dpPx
        codeTextPaint.textAlign = Paint.Align.LEFT
        val codeBaseline = padTop + 9.5f * dpPx
        nc.drawText("NO.${number.toString().padStart(3, '0')}", padH, codeBaseline, codeTextPaint)

        // 封面画幅区域
        val artLeft = padH
        val artTop = codeBaseline + 7f * dpPx
        val artWidth = coverPx - padH * 2f
        val artBottom = if (showChrome) heightPx - padBottom - 15f * dpPx else heightPx - padBottom
        val artRect = RectF(artLeft, artTop, artLeft + artWidth, artBottom.coerceAtLeast(artTop + 20f))

        if (coverBitmap != null && !coverBitmap.isRecycled) {
            nc.save()
            nc.clipRect(artRect)
            nc.drawBitmap(coverBitmap, null, artRect, null)
            nc.restore()
        } else {
            // 精致轻小说插画感渐层书封 + 装帧纹样
            fillPaint.shader = LinearGradient(
                artRect.left, artRect.top, artRect.right, artRect.bottom,
                book.colors.first.toArgb(),
                book.colors.second.toArgb(),
                Shader.TileMode.CLAMP,
            )
            nc.drawRoundRect(artRect, 2.5f * dpPx, 2.5f * dpPx, fillPaint)
            fillPaint.shader = null

            // 封面高光带与装饰线
            fillPaint.color = Color(0x22FFFFFF).toArgb()
            nc.drawRect(artRect.left, artRect.top + artRect.height() * 0.14f, artRect.right, artRect.top + artRect.height() * 0.155f, fillPaint)
            fillPaint.color = Color(0x18FFFFFF).toArgb()
            nc.drawCircle(artRect.right - artRect.width() * 0.22f, artRect.top + artRect.height() * 0.30f, artRect.width() * 0.28f, fillPaint)

            // 封面左上角文库名 + 底部书名排版
            nc.save()
            nc.clipRect(artRect)
            coverArtSubPaint.textSize = 7.5f * dpPx
            nc.drawText(book.genre.take(10), artRect.left + 6f * dpPx, artRect.top + 13f * dpPx, coverArtSubPaint)

            // 底部压暗渐变承托白色书名
            fillPaint.shader = LinearGradient(
                0f, artRect.bottom - artRect.height() * 0.48f, 0f, artRect.bottom,
                Color.Transparent.toArgb(),
                Color(0x99000000).toArgb(),
                Shader.TileMode.CLAMP,
            )
            nc.drawRect(artRect.left, artRect.bottom - artRect.height() * 0.48f, artRect.right, artRect.bottom, fillPaint)
            fillPaint.shader = null

            coverArtTitlePaint.textSize = 10.5f * dpPx
            val line1 = book.title.take(7)
            val line2 = if (book.title.length > 7) book.title.drop(7).take(7) else ""
            if (line2.isNotEmpty()) {
                nc.drawText(line1, artRect.left + 6f * dpPx, artRect.bottom - 18f * dpPx, coverArtTitlePaint)
                nc.drawText(line2, artRect.left + 6f * dpPx, artRect.bottom - 6.5f * dpPx, coverArtTitlePaint)
            } else {
                nc.drawText(line1, artRect.left + 6f * dpPx, artRect.bottom - 8f * dpPx, coverArtTitlePaint)
            }
            nc.restore()
        }

        // 底部 WK-xxxxx 档案号
        if (showChrome) {
            codeTextPaint.textSize = 9.0f * dpPx
            codeTextPaint.textAlign = Paint.Align.CENTER
            nc.drawText(
                ArchiveDesign.fileCode(book.id),
                coverPx / 2f,
                heightPx - padBottom,
                codeTextPaint,
            )
        }
    }

    private fun drawSpineFace(
        nc: NativeCanvas,
        book: ArchiveNovel,
        number: Int,
        spinePx: Float,
        heightPx: Float,
        dpPx: Float,
    ) {
        fillPaint.shader = null
        fillPaint.color = spineFillColor
        nc.drawRect(0f, 0f, spinePx, heightPx, fillPaint)

        strokePaint.strokeWidth = 0.7f * dpPx
        nc.drawRect(0f, 0f, spinePx, heightPx, strokePaint)

        val cx = spinePx / 2f
        val topPad = 9f * dpPx
        val bottomPad = 9f * dpPx

        // 顶部两位序号 (01, 02...)
        codeTextPaint.textSize = 8.5f * dpPx
        codeTextPaint.textAlign = Paint.Align.CENTER
        val numBaseline = topPad + 8.5f * dpPx
        nc.drawText(number.toString().padStart(2, '0'), cx, numBaseline, codeTextPaint)

        // 底部档案小圆孔 ○
        val holeRadius = 2.8f * dpPx
        val holeCy = heightPx - bottomPad - holeRadius
        holeStrokePaint.strokeWidth = 0.8f * dpPx
        nc.drawCircle(cx, holeCy, holeRadius, holeStrokePaint)

        // 中间竖排书脊书名（1:1 复刻 archive_spine_title.dart）
        val titleTop = numBaseline + 10f * dpPx
        val titleBottom = holeCy - holeRadius - 8f * dpPx
        val availableH = (titleBottom - titleTop).coerceAtLeast(16f)

        val runs = archiveSpineRuns(book.title)
        val displayRuns = runs.take(7)
        val hasMore = runs.size > 7
        val fontSize = (9.0f * dpPx).coerceAtMost(spinePx * 0.68f)
        spineTitlePaint.textSize = fontSize

        // 估算总高度并垂直居中，超出时自动微缩以贴合 FittedBox.scaleDown
        val lineStep = fontSize * 1.12f
        var totalH = 0f
        val runHeights = FloatArray(displayRuns.size) { i ->
            val r = displayRuns[i]
            val h = if (isAsciiRun(r)) {
                val clipped = if (r.length > 18) r.take(17) + "…" else r
                spineTitlePaint.measureText(clipped) + 2f * dpPx
            } else {
                lineStep
            }
            totalH += h
            h
        }
        if (hasMore) totalH += lineStep

        val scale = if (totalH > availableH && totalH > 0f) availableH / totalH else 1f
        val scaledTotalH = totalH * scale
        var cursorY = titleTop + (availableH - scaledTotalH) / 2f

        nc.save()
        nc.clipRect(1f, titleTop, spinePx - 1f, titleBottom)
        for (i in displayRuns.indices) {
            val r = displayRuns[i]
            val rh = runHeights[i] * scale
            if (isAsciiRun(r)) {
                val clipped = if (r.length > 18) r.take(17) + "…" else r
                nc.save()
                nc.translate(cx, cursorY + rh / 2f)
                nc.rotate(90f)
                nc.scale(scale, scale)
                spineTitlePaint.textAlign = Paint.Align.CENTER
                val fm = spineTitlePaint.fontMetrics
                nc.drawText(clipped, 0f, -(fm.ascent + fm.descent) / 2f, spineTitlePaint)
                nc.restore()
            } else {
                nc.save()
                nc.translate(cx, cursorY + rh / 2f)
                nc.scale(scale, scale)
                spineTitlePaint.textAlign = Paint.Align.CENTER
                val fm = spineTitlePaint.fontMetrics
                nc.drawText(r, 0f, -(fm.ascent + fm.descent) / 2f, spineTitlePaint)
                nc.restore()
            }
            cursorY += rh
        }
        if (hasMore) {
            nc.save()
            nc.translate(cx, cursorY + (lineStep * scale) / 2f)
            nc.scale(scale, scale)
            spineTitlePaint.textAlign = Paint.Align.CENTER
            val fm = spineTitlePaint.fontMetrics
            nc.drawText("…", 0f, -(fm.ascent + fm.descent) / 2f, spineTitlePaint)
            nc.restore()
        }
        nc.restore()
    }
}
