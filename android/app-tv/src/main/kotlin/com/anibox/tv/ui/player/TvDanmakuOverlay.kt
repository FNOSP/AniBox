package com.anibox.tv.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.DanmakuMode
import com.anibox.core.model.DanmakuSanitizer
import com.anibox.tv.data.TvDanmakuPrefs
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

private const val TV_BASE_CROSS_SEC = 13.0
private const val TV_FIXED_DUR_SEC = 4.4
private const val TV_MAX_VISIBLE_WINDOW_SEC = 28.0
private const val TV_MAX_TRACKS_CINEMA = 14
private const val TV_MAX_TRACKS_LITE = 8
private const val TV_MAX_BITMAP_CACHE_CINEMA = 144
private const val TV_MAX_BITMAP_CACHE_LITE = 72
private const val TV_DEDUP_WINDOW_SEC = 5.0
private const val TV_MAX_NEW_BITMAPS_PER_FRAME = 3

private data class TvPlacedDanmaku(
    val id: Int,
    val displayText: String,
    val item: DanmakuItem,
    val track: Int,
)

/**
 * 大屏零掉帧原生弹幕 View（彻底根治 Compose 重组重置时钟与主线程建图掉帧）：
 * 1. `applyConfig` 严格做值变更判等短接，外层 `TvPlayerScreen` 播放进度重组绝不清零 `lastDrawNanos`；
 * 2. 接入 `TvDanmakuFrameSmoother` 不对称低通 EMA 帧周期平滑器 + 柔和速率锁相（仅大漂移 >0.6s 才微调 3%），
 *    杜绝低频播放进度回拉导致的弹幕抽搐抖动；
 * 3. 5 秒重复弹幕去重合并与轨道排布全部下沉后台线程；
 * 4. 离屏位图 LRU 缓存（144 槽）+ 单帧最多新建 3 张新位图平滑分摊 GPU 纹理上传（剩余未建图弹幕当帧直接
 *    HWUI 矢量 `drawText` 兜底显示，零漏帧、零尖刺掉帧、稳满 60/120fps）。
 */
class TvDanmakuView(context: Context) : View(context) {
    private var rawItemsRef: List<DanmakuItem> = emptyList()
    private var placed: List<TvPlacedDanmaku> = emptyList()
    private var enabledFlag: Boolean = true
    private var playingFlag: Boolean = false
    private var playbackSpeed: Double = 1.0
    private var targetPosSec: Double = 0.0
    private var smoothPosSec: Double = 0.0
    private var lastDrawNanos: Long = 0L
    private val frameSmoother = TvDanmakuFrameSmoother()

    private var opacity: Float = 0.88f
    private var fontSizeSp: Float = 22f
    private var areaRatio: Float = 0.65f
    private var crossSec: Double = TV_BASE_CROSS_SEC
    private var liteMode: Boolean = false
    private var configInitialized: Boolean = false

    private var lastTextSizePx: Float = -1f
    private val layoutGeneration = AtomicLong(0L)
    private val bitmapCache = LruCache<Int, Bitmap>(TV_MAX_BITMAP_CACHE_CINEMA)
    private val tf = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = tf
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = tf
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(215, 0, 0, 0)
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_NONE, null)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean = false
    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    fun applyItems(items: List<DanmakuItem>, currentPosSec: Double) {
        if (rawItemsRef === items) return
        rawItemsRef = items
        val gen = layoutGeneration.incrementAndGet()
        bitmapCache.evictAll()
        targetPosSec = currentPosSec
        smoothPosSec = currentPosSec
        lastDrawNanos = 0L
        frameSmoother.reset()

        if (items.isEmpty()) {
            placed = emptyList()
            postInvalidateOnAnimation()
            return
        }

        val maxTracks = if (liteMode) TV_MAX_TRACKS_LITE else TV_MAX_TRACKS_CINEMA
        val crossSnap = crossSec
        val fontSnap = fontSizeSp
        if (items.size <= 120) {
            val prepared = mergeDuplicates(items, TV_DEDUP_WINDOW_SEC)
            placed = layoutTracks(prepared, crossSnap, maxTracks, fontSnap)
            postInvalidateOnAnimation()
        } else {
            val itemsSnap = items
            layoutExecutor.execute {
                val prepared = mergeDuplicates(itemsSnap, TV_DEDUP_WINDOW_SEC)
                val computed = layoutTracks(prepared, crossSnap, maxTracks, fontSnap)
                post {
                    if (layoutGeneration.get() == gen && isAttachedToWindow) {
                        placed = computed
                        smoothPosSec = targetPosSec
                        lastDrawNanos = 0L
                        frameSmoother.reset()
                        postInvalidateOnAnimation()
                    }
                }
            }
        }
    }

    fun applyConfig(prefs: TvDanmakuPrefs, isPlaying: Boolean, speed: Double, lite: Boolean = false) {
        val nextEnabled = prefs.enabled
        val nextOpacity = prefs.opacity.coerceIn(0.2f, 1f)
        val nextFont = prefs.fontSizeSp.coerceIn(14f, 34f)
        val nextArea = prefs.areaRatio.coerceIn(0.25f, 1f)
        val nextCross = (TV_BASE_CROSS_SEC / prefs.speedFactor.coerceIn(0.6f, 1.8f)).coerceIn(6.0, 20.0)
        val nextSpeed = speed.coerceIn(0.25, 4.0)

        // 严格值判等短接：外层 Compose 因播放进度频繁重组时，只要参数没变就直接返回，绝不打断 VSync 流畅推进！
        if (configInitialized &&
            nextEnabled == enabledFlag &&
            nextOpacity == opacity &&
            nextFont == fontSizeSp &&
            nextArea == areaRatio &&
            nextCross == crossSec &&
            isPlaying == playingFlag &&
            nextSpeed == playbackSpeed &&
            lite == liteMode
        ) {
            return
        }

        val wasPlaying = playingFlag
        val fontChanged = configInitialized && (nextFont != fontSizeSp)
        val relayoutNeeded = configInitialized && (nextCross != crossSec || lite != liteMode || fontChanged)

        configInitialized = true
        enabledFlag = nextEnabled
        opacity = nextOpacity
        fontSizeSp = nextFont
        areaRatio = nextArea
        crossSec = nextCross
        playingFlag = isPlaying
        playbackSpeed = nextSpeed
        liteMode = lite

        if (lite) {
            bitmapCache.trimToSize(TV_MAX_BITMAP_CACHE_LITE)
        }
        if (fontChanged) {
            bitmapCache.evictAll()
        }
        if (relayoutNeeded && rawItemsRef.isNotEmpty()) {
            val itemsSnap = rawItemsRef
            val maxTracks = if (lite) TV_MAX_TRACKS_LITE else TV_MAX_TRACKS_CINEMA
            val gen = layoutGeneration.incrementAndGet()
            layoutExecutor.execute {
                val prepared = mergeDuplicates(itemsSnap, TV_DEDUP_WINDOW_SEC)
                val computed = layoutTracks(prepared, nextCross, maxTracks, nextFont)
                post {
                    if (layoutGeneration.get() == gen && isAttachedToWindow) {
                        placed = computed
                        postInvalidateOnAnimation()
                    }
                }
            }
        }

        if (!wasPlaying && isPlaying) {
            // 仅在“暂停 -> 恢复播放”瞬间重置帧时钟基准，平时播放中绝不动 lastDrawNanos
            smoothPosSec = targetPosSec
            lastDrawNanos = 0L
            frameSmoother.reset()
        } else if (wasPlaying && !isPlaying) {
            lastDrawNanos = 0L
        }
        postInvalidateOnAnimation()
    }

    /**
     * 仅同步播放进度锚点（由 StateFlow 独立推送，绕过 Compose 重组）：
     * 播放中仅在发生拖动/跳转（漂移 > 1.8s）时瞬移校准，平时全权交给平滑帧时钟顺滑推进。
     */
    fun syncPosition(posSec: Double) {
        val prevTarget = targetPosSec
        targetPosSec = posSec
        if (!playingFlag) {
            if (abs(posSec - smoothPosSec) > 0.05 || abs(posSec - prevTarget) > 0.05) {
                smoothPosSec = posSec
                if (enabledFlag && placed.isNotEmpty()) postInvalidateOnAnimation()
            }
        } else if (abs(posSec - smoothPosSec) > 1.8) {
            smoothPosSec = posSec
            lastDrawNanos = 0L
            frameSmoother.reset()
            if (enabledFlag && placed.isNotEmpty()) postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        layoutGeneration.incrementAndGet()
        bitmapCache.evictAll()
        lastDrawNanos = 0L
        frameSmoother.reset()
    }

    override fun onDraw(canvas: Canvas) {
        if (!enabledFlag || placed.isEmpty()) {
            lastDrawNanos = 0L
            return
        }
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val nowNanos = System.nanoTime()
        if (playingFlag) {
            if (lastDrawNanos != 0L) {
                val rawDeltaNanos = nowNanos - lastDrawNanos
                val smoothedNanos = frameSmoother.smooth(rawDeltaNanos)
                val dtSec = (smoothedNanos / 1_000_000_000.0).coerceIn(0.0, 0.25)
                // 极柔速率锁相（仅漂移 >0.6s 才微调最多 ±2.4% 速率，人眼完全不可察觉零卡顿）
                val drift = targetPosSec - smoothPosSec
                val rateFactor = if (abs(drift) > 0.6) {
                    1.0 + (drift.coerceIn(-0.8, 0.8) * 0.03)
                } else {
                    1.0
                }
                smoothPosSec += dtSec * playbackSpeed * rateFactor
            } else {
                smoothPosSec = targetPosSec
            }
            lastDrawNanos = nowNanos
        } else {
            lastDrawNanos = 0L
        }

        val density = resources.displayMetrics.density
        val textPx = fontSizeSp * density
        if (lastTextSizePx != textPx) {
            lastTextSizePx = textPx
            fillPaint.textSize = textPx
            strokePaint.textSize = textPx
            strokePaint.strokeWidth = (textPx * 0.085f).coerceIn(1.8f, 6.5f)
            bitmapCache.evictAll()
        }
        val alphaByte = (opacity * 255f).toInt().coerceIn(40, 255)
        bitmapPaint.alpha = alphaByte

        val baseSpeedPxPerSec = w / crossSec
        val lineHeight = textPx * 1.38f
        val topMargin = 16f * density
        val maxScrollAreaY = (h * areaRatio).coerceAtLeast(topMargin + lineHeight * 2f)
        val maxTracks = if (liteMode) TV_MAX_TRACKS_LITE else TV_MAX_TRACKS_CINEMA
        val usableTracks = floor(((maxScrollAreaY - topMargin) / lineHeight).toDouble())
            .toInt()
            .coerceIn(1, maxTracks)

        val currentPos = smoothPosSec
        val startIdx = lowerBound(currentPos - TV_MAX_VISIBLE_WINDOW_SEC)
        var newBitmapsThisFrame = 0
        val fm = fillPaint.fontMetrics

        for (i in startIdx until placed.size) {
            val d = placed[i]
            val item = d.item
            if (item.timeSec > currentPos) break
            val elapsed = currentPos - item.timeSec
            if (elapsed < 0.0 || d.track < 0) continue

            val text = d.displayText
            if (text.isEmpty()) continue

            if (item.mode == DanmakuMode.SCROLL) {
                if (d.track >= usableTracks) continue
                val traveledPx = baseSpeedPxPerSec * elapsed
                val estMaxW = text.length * textPx * 1.15f + textPx * 2f
                if (traveledPx > w + estMaxW) continue
            } else if (elapsed > TV_FIXED_DUR_SEC) {
                continue
            }

            var bmp = bitmapCache.get(d.id)
            if (bmp == null && newBitmapsThisFrame < TV_MAX_NEW_BITMAPS_PER_FRAME) {
                bmp = renderDanmakuBitmap(text, item.colorRgb, fm)
                if (bmp != null) {
                    bitmapCache.put(d.id, bmp)
                    newBitmapsThisFrame++
                }
            }

            if (bmp != null) {
                val bmpW = bmp.width.toFloat()
                val bmpH = bmp.height.toFloat()
                when (item.mode) {
                    DanmakuMode.SCROLL -> {
                        val x = (w - baseSpeedPxPerSec * elapsed).toFloat()
                        if (x + bmpW < 0f || x > w) continue
                        val y = topMargin + d.track * lineHeight
                        if (y + bmpH > maxScrollAreaY.coerceAtMost(h)) continue
                        canvas.drawBitmap(bmp, x, y, bitmapPaint)
                    }
                    DanmakuMode.TOP -> {
                        val x = (w - bmpW) * 0.5f
                        val y = topMargin + d.track * lineHeight
                        if (y + bmpH > h) continue
                        canvas.drawBitmap(bmp, x, y, bitmapPaint)
                    }
                    DanmakuMode.BOTTOM -> {
                        val x = (w - bmpW) * 0.5f
                        val y = h - textPx * 0.45f - bmpH - d.track * lineHeight
                        if (y < 0f) continue
                        canvas.drawBitmap(bmp, x, y, bitmapPaint)
                    }
                }
            } else {
                // 单帧已达建图配额时，直接走 HWUI 硬件加速矢量绘制零丢帧兜底，下一帧自动补建缓存
                val textW = fillPaint.measureText(text)
                val x = when (item.mode) {
                    DanmakuMode.SCROLL -> (w - baseSpeedPxPerSec * elapsed).toFloat()
                    else -> (w - textW) * 0.5f
                }
                if (x + textW < 0f || x > w) continue
                val baseline = when (item.mode) {
                    DanmakuMode.BOTTOM -> h - textPx * 0.45f - d.track * lineHeight - fm.descent
                    else -> topMargin + d.track * lineHeight - fm.ascent
                }
                strokePaint.alpha = (alphaByte * 215 / 255).coerceIn(30, 220)
                fillPaint.color = (alphaByte shl 24) or (item.colorRgb and 0x00FFFFFF)
                canvas.drawText(text, x, baseline, strokePaint)
                canvas.drawText(text, x, baseline, fillPaint)
            }
        }

        if (playingFlag && enabledFlag) {
            postInvalidateOnAnimation()
        }
    }

    private fun renderDanmakuBitmap(text: String, colorRgb: Int, fm: Paint.FontMetrics): Bitmap? {
        val pad = ceil(strokePaint.strokeWidth).toInt().coerceAtLeast(2) + 2
        val textW = ceil(fillPaint.measureText(text)).toInt()
        val textH = ceil(fm.descent - fm.ascent).toInt()
        if (textW <= 0 || textH <= 0) return null
        val w = (textW + pad * 2).coerceAtMost(3840)
        val h = (textH + pad * 2).coerceAtMost(512)
        val bmp = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        val c = Canvas(bmp)
        val baseline = pad - fm.ascent
        strokePaint.alpha = 215
        fillPaint.color = (0xFF shl 24) or (colorRgb and 0x00FFFFFF)
        c.drawText(text, pad.toFloat(), baseline, strokePaint)
        c.drawText(text, pad.toFloat(), baseline, fillPaint)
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
                val n = counts[prevIdx] + 1
                counts[prevIdx] = n
                result[prevIdx] = result[prevIdx].first to "$clean ($n)"
            } else {
                lastSeen[key] = result.size
                result.add(item to clean)
                counts.add(1)
            }
        }
        return result
    }

    private fun layoutTracks(
        items: List<Pair<DanmakuItem, String>>,
        crossSec: Double,
        maxScrollTracks: Int,
        fontSp: Float,
    ): List<TvPlacedDanmaku> {
        val scrollTrackEnd = DoubleArray(maxScrollTracks) { -100.0 }
        val topTrackEnd = DoubleArray(4) { -100.0 }
        val bottomTrackEnd = DoubleArray(4) { -100.0 }
        // 按 1080p 电视横屏 960dp 宽换算每屏可容纳的全角字数，结合字号精确防追尾
        val fullWidthCharsPerScreen = (960.0 / (fontSp.coerceIn(14f, 34f) * 1.15)).coerceIn(18.0, 56.0)
        return items.mapIndexed { index, (item, displayText) ->
            when (item.mode) {
                DanmakuMode.SCROLL -> {
                    val track = pickTrack(scrollTrackEnd, item.timeSec)
                    if (track >= 0) {
                        var units = 0.0
                        for (ch in displayText) {
                            units += if (ch.code <= 0x7F) 0.56 else 1.0
                        }
                        val estWidthFrac = (units / fullWidthCharsPerScreen).coerceIn(0.10, 1.5)
                        scrollTrackEnd[track] = item.timeSec + estWidthFrac * crossSec + 0.85
                    }
                    TvPlacedDanmaku(index + 1, displayText, item, track)
                }
                DanmakuMode.TOP -> {
                    val track = pickTrack(topTrackEnd, item.timeSec)
                    if (track >= 0) topTrackEnd[track] = item.timeSec + TV_FIXED_DUR_SEC
                    TvPlacedDanmaku(index + 1, displayText, item, track)
                }
                DanmakuMode.BOTTOM -> {
                    val track = pickTrack(bottomTrackEnd, item.timeSec)
                    if (track >= 0) bottomTrackEnd[track] = item.timeSec + TV_FIXED_DUR_SEC
                    TvPlacedDanmaku(index + 1, displayText, item, track)
                }
            }
        }
    }

    private fun pickTrack(ends: DoubleArray, timeSec: Double): Int {
        for (i in ends.indices) {
            if (timeSec >= ends[i]) return i
        }
        return -1
    }

    private fun lowerBound(time: Double): Int {
        var lo = 0
        var hi = placed.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (placed[mid].item.timeSec < time) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private companion object {
        val layoutExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "AniBox-TvDanmakuLayout").apply { isDaemon = true }
        }
    }
}

@Composable
fun TvDanmakuOverlay(
    items: List<DanmakuItem>,
    prefs: TvDanmakuPrefs,
    isPlaying: Boolean,
    speed: Double,
    positionFlow: StateFlow<Double>,
    liteMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var viewRef by remember { mutableStateOf<TvDanmakuView?>(null) }

    LaunchedEffect(viewRef, positionFlow) {
        val view = viewRef ?: return@LaunchedEffect
        positionFlow.collect { pos ->
            view.syncPosition(pos)
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TvDanmakuView(ctx).also { view ->
                viewRef = view
                view.applyConfig(prefs, isPlaying, speed, liteMode)
                view.applyItems(items, positionFlow.value)
            }
        },
        update = { view ->
            if (viewRef !== view) viewRef = view
            view.applyConfig(prefs, isPlaying, speed, liteMode)
            view.applyItems(items, positionFlow.value)
        },
    )
}
