package com.anibox.mobile.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.DanmakuMode
import com.anibox.core.model.DanmakuSanitizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

private const val BASE_SCREEN_CROSS_SEC = 12.0
private const val DEFAULT_FIXED_DURATION_SEC = 4.5
private const val MAX_VISIBLE_WINDOW_SEC = 28.0
private const val MAX_SCROLL_TRACKS = 16
private const val MAX_BITMAP_CACHE_ITEMS = 96
private const val DEDUP_WINDOW_SEC = 5.0

private data class NativePositionedDanmaku(
    val id: Int,
    val displayText: String,
    val item: DanmakuItem,
    val track: Int,
)

/**
 * 原生 Android 弹幕视图（对标 Predidit/canvas_danmaku + 全量自定义项）：
 * - 离屏预栅格化为 Bitmap（LRU 缓存），纯黑描边 + 填充（支持无描边/细/标准/粗），不用模糊阴影；
 * - 开启 FILTER_BITMAP_FLAG 双线性滤波 + 浮点坐标推进；
 * - 支持不透明度、字号、滚动速度、显示区域、类型过滤、5 秒去重合并、跟随倍速、时间偏移、防重叠/海量模式。
 */
class DanmakuView(context: Context) : View(context) {

    private var rawItemsRef: List<DanmakuItem> = emptyList()
    private var placed: List<NativePositionedDanmaku> = emptyList()
    private var screenCrossSec: Double = BASE_SCREEN_CROSS_SEC

    private var danmakuEnabled: Boolean = true
    private var isPlaying: Boolean = false
    private var playbackSpeed: Double = 1.0
    private var targetPosSec: Double = 0.0
    private var smoothPosSec: Double = 0.0
    private var lastDrawNanos: Long = 0L
    private val frameTimeSmoother = DanmakuFrameTimeSmoother()

    private var opacity: Float = 0.92f
    private var fontSizeSp: Float = 17f
    private var areaRatio: Float = 0.75f
    private var strokeWidthFactor: Float = 0.085f
    private var showScroll: Boolean = true
    private var showTop: Boolean = true
    private var showBottom: Boolean = true
    private var dedupEnabled: Boolean = true
    private var followSpeed: Boolean = true
    private var timeOffsetSec: Double = 0.0
    private var massiveMode: Boolean = false
    private var blockColor: Boolean = false

    private var lastTextSizePx: Float = -1f
    private var lastStrokeFactor: Float = -1f
    private val layoutGeneration = AtomicLong(0L)

    private val bitmapCache = LruCache<Int, Bitmap>(MAX_BITMAP_CACHE_ITEMS)
    private val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mediumTypeface
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mediumTypeface
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(215, 0, 0, 0)
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        setWillNotDraw(false)
        // 直接在硬件加速主画布上 drawBitmap 缓存文字位图，省去全屏 LAYER_TYPE_HARDWARE 的 ~10MB 离屏纹理开销
        setLayerType(LAYER_TYPE_NONE, null)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** 弹幕层纯展示，绝不消费任何触摸事件，避免在画中画（PiP）小窗下干扰系统控制按钮 */
    override fun dispatchTouchEvent(event: MotionEvent?): Boolean = false

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    fun setPipRenderMode(inPip: Boolean) {
        if (layerType != LAYER_TYPE_NONE) {
            setLayerType(LAYER_TYPE_NONE, null)
        }
    }

    /**
     * 仅同步播放进度时间戳（绕过 Compose 重组，由 StateFlow 直接推送）：
     * - 播放中只更新校准锚点，漂移超过 1.8s 时才瞬移对齐；
     * - 暂停态仅当时间发生显著变化（如拖动进度条）时重绘，避免静止帧空刷。
     */
    fun syncPosition(positionSec: Double) {
        val prevTarget = targetPosSec
        targetPosSec = positionSec
        if (!isPlaying) {
            if (abs(positionSec - smoothPosSec) > 0.05 || abs(positionSec - prevTarget) > 0.05) {
                smoothPosSec = positionSec
                if (danmakuEnabled && placed.isNotEmpty()) {
                    postInvalidateOnAnimation()
                }
            }
        } else if (abs(positionSec - smoothPosSec) > 1.8) {
            smoothPosSec = positionSec
            if (danmakuEnabled && placed.isNotEmpty()) {
                postInvalidateOnAnimation()
            }
        }
    }

    fun updateData(
        items: List<DanmakuItem>,
        positionSec: Double,
        playing: Boolean,
        speed: Double,
        enabled: Boolean,
        opacity: Float,
        fontSizeSp: Float,
        scrollDurationSec: Double,
        areaRatio: Float,
        strokeWidthFactor: Float,
        showScroll: Boolean,
        showTop: Boolean,
        showBottom: Boolean,
        dedupEnabled: Boolean,
        followSpeed: Boolean,
        timeOffsetSec: Double,
        massiveMode: Boolean,
        blockColor: Boolean = false,
    ) {
        val crossSec = scrollDurationSec.coerceIn(6.0, 18.0)
        val clampedArea = areaRatio.coerceIn(0.25f, 1.0f)
        val clampedStroke = strokeWidthFactor.coerceIn(0f, 0.14f)

        val relayoutNeeded = (items !== rawItemsRef) ||
            (crossSec != screenCrossSec) ||
            (dedupEnabled != this.dedupEnabled) ||
            (massiveMode != this.massiveMode)

        val colorModeChanged = blockColor != this.blockColor
        val visualChanged = (enabled != danmakuEnabled) ||
            (opacity != this.opacity) ||
            (fontSizeSp != this.fontSizeSp) ||
            (clampedArea != this.areaRatio) ||
            (clampedStroke != this.strokeWidthFactor) ||
            (showScroll != this.showScroll) ||
            (showTop != this.showTop) ||
            (showBottom != this.showBottom) ||
            (timeOffsetSec != this.timeOffsetSec) ||
            colorModeChanged

        val wasPlaying = isPlaying
        val prevTargetPos = targetPosSec
        danmakuEnabled = enabled
        isPlaying = playing
        playbackSpeed = speed.coerceIn(0.25, 4.0)
        targetPosSec = positionSec
        this.opacity = opacity.coerceIn(0.2f, 1f)
        this.fontSizeSp = fontSizeSp.coerceIn(12f, 26f)
        this.areaRatio = clampedArea
        this.strokeWidthFactor = clampedStroke
        this.showScroll = showScroll
        this.showTop = showTop
        this.showBottom = showBottom
        this.dedupEnabled = dedupEnabled
        this.followSpeed = followSpeed
        this.timeOffsetSec = timeOffsetSec.coerceIn(-10.0, 10.0)
        this.massiveMode = massiveMode
        this.blockColor = blockColor
        if (colorModeChanged) {
            bitmapCache.evictAll()
        }

        if (relayoutNeeded) {
            rawItemsRef = items
            screenCrossSec = crossSec
            val gen = layoutGeneration.incrementAndGet()
            bitmapCache.evictAll()
            smoothPosSec = positionSec
            lastDrawNanos = 0L
            if (items.size <= 160) {
                // 小弹幕集同步完成避免首帧闪空
                val prepared = if (dedupEnabled) {
                    mergeDuplicates(items, DEDUP_WINDOW_SEC)
                } else {
                    items.sortedBy { it.timeSec }
                        .map { it to DanmakuSanitizer.sanitizeText(it.text) }
                        .filter { it.second.isNotEmpty() }
                }
                placed = layoutTracks(prepared, crossSec, massiveMode)
            } else {
                // 大弹幕池（数千~上万条）在后台线程排序去重与轨道排布，彻底消除切入主线程卡顿
                val itemsSnapshot = items
                val dedupSnap = dedupEnabled
                val massiveSnap = massiveMode
                layoutExecutor.execute {
                    val prepared = if (dedupSnap) {
                        mergeDuplicates(itemsSnapshot, DEDUP_WINDOW_SEC)
                    } else {
                        itemsSnapshot.sortedBy { it.timeSec }
                            .map { it to DanmakuSanitizer.sanitizeText(it.text) }
                            .filter { it.second.isNotEmpty() }
                    }
                    val computed = layoutTracks(prepared, crossSec, massiveSnap)
                    post {
                        if (layoutGeneration.get() == gen && isAttachedToWindow) {
                            placed = computed
                            smoothPosSec = targetPosSec
                            lastDrawNanos = 0L
                            postInvalidateOnAnimation()
                        }
                    }
                }
            }
        }

        if (!playing || abs(positionSec - smoothPosSec) > 1.8) {
            smoothPosSec = positionSec
        }

        val posChangedWhilePaused = !playing && abs(positionSec - prevTargetPos) > 0.05
        if (relayoutNeeded || visualChanged || (!wasPlaying && playing) || posChangedWhilePaused) {
            if (!wasPlaying && playing) {
                lastDrawNanos = 0L
            }
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        layoutGeneration.incrementAndGet()
        bitmapCache.evictAll()
        lastDrawNanos = 0L
        frameTimeSmoother.reset()
    }

    override fun onDraw(canvas: Canvas) {
        if (!danmakuEnabled || placed.isEmpty()) {
            lastDrawNanos = 0L
            return
        }
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val nowNanos = System.nanoTime()
        if (isPlaying) {
            if (lastDrawNanos != 0L) {
                val rawDeltaNanos = nowNanos - lastDrawNanos
                val smoothedNanos = frameTimeSmoother.smooth(rawDeltaNanos)
                val dtSec = (smoothedNanos / 1_000_000_000.0).coerceIn(0.0, 0.25)
                val drift = targetPosSec - smoothPosSec
                val rateFactor = if (abs(drift) > 0.6) {
                    1.0 + (drift.coerceIn(-0.8, 0.8) * 0.03)
                } else {
                    1.0
                }
                val speedMultiplier = if (followSpeed) playbackSpeed else 1.0
                smoothPosSec += dtSec * speedMultiplier * rateFactor
            }
            lastDrawNanos = nowNanos
        } else {
            lastDrawNanos = 0L
        }

        val density = resources.displayMetrics.density
        val textSizePx = fontSizeSp * density
        if (lastTextSizePx != textSizePx || lastStrokeFactor != strokeWidthFactor) {
            lastTextSizePx = textSizePx
            lastStrokeFactor = strokeWidthFactor
            fillPaint.textSize = textSizePx
            strokePaint.textSize = textSizePx
            strokePaint.strokeWidth = if (strokeWidthFactor <= 0.001f) {
                0f
            } else {
                (textSizePx * strokeWidthFactor).coerceIn(1.5f, 7.0f)
            }
            bitmapCache.evictAll()
        }
        bitmapPaint.alpha = (opacity * 255f).toInt()

        val baseSpeedPxPerSec = w / screenCrossSec
        val lineHeight = textSizePx * 1.38f
        val topMargin = textSizePx * 0.35f
        val maxScrollAreaY = (h * areaRatio).coerceAtLeast(topMargin + lineHeight * 2f)
        val maxTrackCount = floor(((maxScrollAreaY - topMargin) / lineHeight).toDouble())
            .toInt()
            .coerceIn(1, MAX_SCROLL_TRACKS)

        val currentPos = smoothPosSec + timeOffsetSec
        val startIdx = lowerBound(placed, currentPos - MAX_VISIBLE_WINDOW_SEC)

        for (i in startIdx until placed.size) {
            val entry = placed[i]
            val item = entry.item
            if (item.timeSec > currentPos) break
            val elapsed = currentPos - item.timeSec
            if (elapsed < 0.0) continue

            // 按弹幕类型开关过滤
            when (item.mode) {
                DanmakuMode.SCROLL -> if (!showScroll) continue
                DanmakuMode.TOP -> if (!showTop) continue
                DanmakuMode.BOTTOM -> if (!showBottom) continue
            }

            // 区域裁剪：滚动弹幕超出选定显示区域则不绘制
            if (item.mode == DanmakuMode.SCROLL && entry.track >= maxTrackCount) continue
            if (entry.track < 0) continue

            val text = entry.displayText
            if (text.isEmpty()) continue

            if (item.mode != DanmakuMode.SCROLL && elapsed > DEFAULT_FIXED_DURATION_SEC) continue
            if (item.mode == DanmakuMode.SCROLL) {
                val traveledPx = baseSpeedPxPerSec * elapsed
                val maxPossibleBmpW = text.length * textSizePx * 1.15f + textSizePx * 2f
                if (traveledPx > w + maxPossibleBmpW) continue
            }

            val bmp = bitmapCache.get(entry.id) ?: renderDanmakuBitmap(
                text = text,
                colorRgb = item.colorRgb,
            )?.also { bitmapCache.put(entry.id, it) } ?: continue

            val bmpW = bmp.width.toFloat()
            val bmpH = bmp.height.toFloat()

            when (item.mode) {
                DanmakuMode.SCROLL -> {
                    val x = (w - baseSpeedPxPerSec * elapsed).toFloat()
                    if (x + bmpW < 0f || x > w) continue
                    val y = topMargin + entry.track * lineHeight
                    if (y + bmpH > maxScrollAreaY.coerceAtMost(h)) continue
                    canvas.drawBitmap(bmp, x, y, bitmapPaint)
                }

                DanmakuMode.TOP -> {
                    val x = (w - bmpW) / 2f
                    val y = topMargin + entry.track * lineHeight
                    if (y + bmpH > h) continue
                    canvas.drawBitmap(bmp, x, y, bitmapPaint)
                }

                DanmakuMode.BOTTOM -> {
                    val x = (w - bmpW) / 2f
                    val y = h - textSizePx * 0.45f - bmpH - entry.track * lineHeight
                    if (y < 0f) continue
                    canvas.drawBitmap(bmp, x, y, bitmapPaint)
                }
            }
        }

        if (isPlaying && danmakuEnabled) {
            postInvalidateOnAnimation()
        }
    }

    private fun renderDanmakuBitmap(text: String, colorRgb: Int): Bitmap? {
        val fm = fillPaint.fontMetrics
        val hasStroke = strokeWidthFactor > 0.001f && strokePaint.strokeWidth > 0f
        val strokePad = if (hasStroke) {
            ceil(strokePaint.strokeWidth).toInt().coerceAtLeast(2) + 2
        } else {
            2
        }
        val textW = ceil(fillPaint.measureText(text)).toInt()
        val textH = ceil(fm.descent - fm.ascent).toInt()
        if (textW <= 0 || textH <= 0) return null

        val bmpW = (textW + strokePad * 2).coerceAtMost(4096)
        val bmpH = (textH + strokePad * 2).coerceAtMost(512)
        val bmp = runCatching {
            Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null

        val c = Canvas(bmp)
        val baseline = strokePad - fm.ascent
        val rgb = if (blockColor) 0xFFFFFF else (colorRgb and 0xFFFFFF)
        fillPaint.color = (0xFF shl 24) or rgb
        if (hasStroke) {
            c.drawText(text, strokePad.toFloat(), baseline, strokePaint)
        }
        c.drawText(text, strokePad.toFloat(), baseline, fillPaint)
        return bmp
    }

    private fun mergeDuplicates(
        items: List<DanmakuItem>,
        windowSec: Double,
    ): List<Pair<DanmakuItem, String>> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedBy { it.timeSec }
        val result = ArrayList<Pair<DanmakuItem, String>>(sorted.size)
        val lastSeen = HashMap<String, Int>()
        val counts = ArrayList<Int>(sorted.size)

        for (item in sorted) {
            val clean = DanmakuSanitizer.sanitizeText(item.text)
            if (clean.isEmpty()) continue
            val key = "${item.mode.ordinal}|$clean"
            val prevIdx = lastSeen[key]
            if (prevIdx != null && (item.timeSec - result[prevIdx].first.timeSec) <= windowSec) {
                val newCount = counts[prevIdx] + 1
                counts[prevIdx] = newCount
                result[prevIdx] = result[prevIdx].first to "$clean ($newCount)"
            } else {
                lastSeen[key] = result.size
                result.add(item to clean)
                counts.add(1)
            }
        }
        return result
    }

    private fun lowerBound(list: List<NativePositionedDanmaku>, targetTime: Double): Int {
        var lo = 0
        var hi = list.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].item.timeSec < targetTime) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun layoutTracks(
        items: List<Pair<DanmakuItem, String>>,
        crossSec: Double,
        allowOverlap: Boolean,
    ): List<NativePositionedDanmaku> {
        val scrollTrackEnd = DoubleArray(MAX_SCROLL_TRACKS) { -100.0 }
        val topTrackEnd = DoubleArray(4) { -100.0 }
        val bottomTrackEnd = DoubleArray(4) { -100.0 }

        return items.mapIndexed { index, (item, displayText) ->
            when (item.mode) {
                DanmakuMode.SCROLL -> {
                    val track = pickTrack(scrollTrackEnd, item.timeSec, startIndex = 0, allowOverlap = allowOverlap)
                    if (track >= 0) {
                        val estWidthFraction = (displayText.length / 26.0).coerceIn(0.08, 1.4)
                        scrollTrackEnd[track] = item.timeSec + estWidthFraction * crossSec + 0.65
                    }
                    NativePositionedDanmaku(index, displayText, item, track)
                }

                DanmakuMode.TOP -> {
                    val track = pickTrack(topTrackEnd, item.timeSec, startIndex = 0, allowOverlap = allowOverlap)
                    if (track >= 0) {
                        topTrackEnd[track] = item.timeSec + DEFAULT_FIXED_DURATION_SEC
                    }
                    NativePositionedDanmaku(index, displayText, item, track)
                }

                DanmakuMode.BOTTOM -> {
                    val track = pickTrack(bottomTrackEnd, item.timeSec, startIndex = 0, allowOverlap = allowOverlap)
                    if (track >= 0) {
                        bottomTrackEnd[track] = item.timeSec + DEFAULT_FIXED_DURATION_SEC
                    }
                    NativePositionedDanmaku(index, displayText, item, track)
                }
            }
        }
    }

    private fun pickTrack(
        trackEnd: DoubleArray,
        timeSec: Double,
        startIndex: Int,
        allowOverlap: Boolean,
    ): Int {
        for (i in startIndex until trackEnd.size) {
            if (timeSec >= trackEnd[i]) return i
        }
        return if (allowOverlap) {
            (startIndex until trackEnd.size).minBy { trackEnd[it] }
        } else {
            -1
        }
    }

    private companion object {
        val layoutExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "AniBox-DanmakuLayout").apply { isDaemon = true }
        }
    }
}
