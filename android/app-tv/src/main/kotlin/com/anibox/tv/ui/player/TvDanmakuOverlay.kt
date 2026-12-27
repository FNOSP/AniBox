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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.DanmakuMode
import com.anibox.tv.data.TvDanmakuPrefs
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.ceil

private const val TV_BASE_CROSS_SEC = 13.0
private const val TV_FIXED_DUR_SEC = 4.2
private const val TV_MAX_TRACKS_CINEMA = 14
private const val TV_MAX_TRACKS_LITE = 8
private const val TV_MAX_BITMAP_CACHE_CINEMA = 84
private const val TV_MAX_BITMAP_CACHE_LITE = 48

private data class TvPlacedDanmaku(
    val id: Int,
    val item: DanmakuItem,
    val track: Int,
)

/**
 * 大屏高性能原生弹幕 View（离屏位图缓存 + 零焦点消费 + 浮点推进），保证 4K 电视盒稳定 60fps。
 */
class TvDanmakuView(context: Context) : View(context) {
    private var rawItems: List<DanmakuItem> = emptyList()
    private var placed: List<TvPlacedDanmaku> = emptyList()
    private var enabledFlag: Boolean = true
    private var playingFlag: Boolean = false
    private var playbackSpeed: Double = 1.0
    private var targetPosSec: Double = 0.0
    private var smoothPosSec: Double = 0.0
    private var lastDrawNanos: Long = 0L

    private var opacity: Float = 0.88f
    private var fontSizeSp: Float = 20f
    private var areaRatio: Float = 0.65f
    private var crossSec: Double = TV_BASE_CROSS_SEC
    private var liteMode: Boolean = false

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
        color = Color.argb(220, 0, 0, 0)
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

    fun applyItems(items: List<DanmakuItem>) {
        if (rawItems === items) return
        rawItems = items
        bitmapCache.evictAll()
        relayout()
        invalidate()
    }

    fun applyConfig(prefs: TvDanmakuPrefs, isPlaying: Boolean, speed: Double, lite: Boolean = false) {
        val styleChanged = fontSizeSp != prefs.fontSizeSp || areaRatio != prefs.areaRatio || liteMode != lite
        enabledFlag = prefs.enabled
        opacity = prefs.opacity.coerceIn(0.2f, 1f)
        fontSizeSp = prefs.fontSizeSp.coerceIn(14f, 34f)
        areaRatio = prefs.areaRatio.coerceIn(0.25f, 1f)
        crossSec = (TV_BASE_CROSS_SEC / prefs.speedFactor.coerceIn(0.6f, 1.8f)).coerceIn(6.0, 20.0)
        playingFlag = isPlaying
        playbackSpeed = speed.coerceIn(0.25, 4.0)
        liteMode = lite
        if (lite) {
            bitmapCache.trimToSize(TV_MAX_BITMAP_CACHE_LITE)
        }
        if (styleChanged) {
            bitmapCache.evictAll()
            relayout()
        }
        lastDrawNanos = 0L
        invalidate()
    }

    fun syncPosition(posSec: Double) {
        targetPosSec = posSec
        if (!playingFlag || abs(posSec - smoothPosSec) > 1.8) {
            smoothPosSec = posSec
            if (enabledFlag && placed.isNotEmpty()) invalidate()
        }
    }

    private fun relayout() {
        val maxTracks = if (liteMode) TV_MAX_TRACKS_LITE else TV_MAX_TRACKS_CINEMA
        val sorted = rawItems.sortedBy { it.timeSec }
        val scrollTrackEnd = DoubleArray(maxTracks) { -999.0 }
        val topTrackEnd = DoubleArray(maxTracks) { -999.0 }
        val bottomTrackEnd = DoubleArray(maxTracks) { -999.0 }
        val out = ArrayList<TvPlacedDanmaku>(sorted.size)
        var nextId = 1

        for (item in sorted) {
            val text = item.text.trim()
            if (text.isEmpty()) continue
            val t = item.timeSec
            val track = when (item.mode) {
                DanmakuMode.TOP -> pickTrack(topTrackEnd, t, TV_FIXED_DUR_SEC)
                DanmakuMode.BOTTOM -> pickTrack(bottomTrackEnd, t, TV_FIXED_DUR_SEC)
                DanmakuMode.SCROLL -> pickTrack(scrollTrackEnd, t, crossSec * 0.24)
            }
            if (track >= 0) {
                out.add(TvPlacedDanmaku(nextId++, item, track))
            }
        }
        placed = out
    }

    private fun pickTrack(ends: DoubleArray, now: Double, hold: Double): Int {
        for (i in ends.indices) {
            if (ends[i] <= now) {
                ends[i] = now + hold
                return i
            }
        }
        return -1
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!enabledFlag || placed.isEmpty() || width <= 0 || height <= 0) return

        val nowNanos = System.nanoTime()
        if (playingFlag) {
            if (lastDrawNanos > 0L) {
                val dt = ((nowNanos - lastDrawNanos) / 1_000_000_000.0).coerceIn(0.0, 0.08)
                smoothPosSec += dt * playbackSpeed
                val drift = targetPosSec - smoothPosSec
                if (abs(drift) > 1.6) {
                    smoothPosSec = targetPosSec
                } else {
                    smoothPosSec += drift * 0.14
                }
            } else {
                smoothPosSec = targetPosSec
            }
            lastDrawNanos = nowNanos
        } else {
            lastDrawNanos = 0L
        }

        val density = resources.displayMetrics.density
        val textPx = fontSizeSp * density
        val lineHeight = textPx * 1.38f
        val maxTracks = if (liteMode) TV_MAX_TRACKS_LITE else TV_MAX_TRACKS_CINEMA
        val maxUsableHeight = height * areaRatio
        val usableTracks = (maxUsableHeight / lineHeight).toInt().coerceIn(2, maxTracks)
        val topPad = 14f * density

        fillPaint.textSize = textPx
        strokePaint.textSize = textPx
        strokePaint.strokeWidth = (textPx * 0.09f).coerceAtLeast(2f)
        bitmapPaint.alpha = (opacity * 255f).toInt().coerceIn(40, 255)

        val now = smoothPosSec
        val windowStart = now - crossSec - 1.0
        val startIdx = lowerBound(windowStart)
        val drawStartNanos = System.nanoTime()
        val maxDrawBudgetNanos = if (liteMode) 8_000_000L else 14_000_000L

        for (i in startIdx until placed.size) {
            val d = placed[i]
            if (d.item.timeSec > now + 0.1) break
            if (d.track >= usableTracks) continue
            if (System.nanoTime() - drawStartNanos > maxDrawBudgetNanos) break
            val elapsed = now - d.item.timeSec
            val dur = if (d.item.mode == DanmakuMode.SCROLL) crossSec else TV_FIXED_DUR_SEC
            if (elapsed < 0.0 || elapsed > dur) continue

            val bmp = obtainBitmap(d, textPx) ?: continue
            val y = when (d.item.mode) {
                DanmakuMode.BOTTOM -> (height - topPad - (d.track + 1) * lineHeight).coerceAtLeast(topPad)
                else -> topPad + d.track * lineHeight
            }
            val x = when (d.item.mode) {
                DanmakuMode.SCROLL -> {
                    val progress = (elapsed / dur).toFloat()
                    width.toFloat() - (width + bmp.width) * progress
                }
                else -> (width - bmp.width) * 0.5f
            }
            canvas.drawBitmap(bmp, x, y, bitmapPaint)
        }

        if (playingFlag) {
            postInvalidateOnAnimation()
        }
    }

    private fun obtainBitmap(d: TvPlacedDanmaku, textPx: Float): Bitmap? {
        bitmapCache.get(d.id)?.let { return it }
        val text = d.item.text
        val pad = ceil(strokePaint.strokeWidth * 1.6f).toInt().coerceAtLeast(3)
        val fm = fillPaint.fontMetrics
        val textW = ceil(fillPaint.measureText(text)).toInt().coerceAtLeast(1)
        val textH = ceil(fm.descent - fm.ascent).toInt().coerceAtLeast(textPx.toInt())
        val w = (textW + pad * 2).coerceAtMost(width.coerceAtLeast(1280))
        val h = textH + pad * 2
        val bmp = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        val c = Canvas(bmp)
        val baseline = pad - fm.ascent
        fillPaint.color = (0xFF000000.toInt() or (d.item.colorRgb and 0x00FFFFFF))
        c.drawText(text, pad.toFloat(), baseline, strokePaint)
        c.drawText(text, pad.toFloat(), baseline, fillPaint)
        bitmapCache.put(d.id, bmp)
        return bmp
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
    val holder = remember { arrayOfNulls<TvDanmakuView>(1) }

    LaunchedEffect(positionFlow) {
        positionFlow.collect { pos ->
            holder[0]?.syncPosition(pos)
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TvDanmakuView(ctx).also { view ->
                holder[0] = view
                view.applyItems(items)
                view.applyConfig(prefs, isPlaying, speed, liteMode)
            }
        },
        update = { view ->
            holder[0] = view
            view.applyItems(items)
            view.applyConfig(prefs, isPlaying, speed, liteMode)
        },
    )
}
